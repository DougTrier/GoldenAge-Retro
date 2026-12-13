/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.UUID

// Direct publication goes from creation (1) to published (2) in one transaction. Paged v2
// advances the revision through several stages and has different retained-entry semantics.
private const val DIRECT_PUBLISHED_REVISION = 2L

internal fun LibraryProjectionBuildRow.isDirectPartialPublication(): Boolean =
    projectionVersion == 2L && phase == "published" && buildRevision == DIRECT_PUBLISHED_REVISION && completeScope == 0L

/** Reads the rows just materialized in this writer. Partial scopes can select an earlier origin. */
internal enum class PartitionedEntries(val from: String, build: String, val unavailable: String) {
    CURRENT("FROM library_projection_entry e ", "e.buildId", "0"),
    SELECTED(
        "FROM library_projection_selection s " +
            "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId ",
        "s.buildId", "s.unavailable",
    );

    val whereBuild = "WHERE $build = ?"
    val visible = "$whereBuild AND e.disposition NOT IN ('suppressed', 'ignored')"
}

/**
 * Phases 1 & 2 of [PartitionedLibraryScanner]: persists dirty/removed scan partitions and materializes
 * `library_projection_*` heads atomically before handing off to [PartitionedBrowseSqlPublisher].
 */
internal object PartitionedLibraryCommitter {

    suspend fun commitAndPublish(
        db: PooledConnection,
        meta: StoreMeta,
        claimedActionId: String,
        allRoots: List<PartitionRootSpec>,
        priorGenByRootId: Map<String, String>,
        completedInputs: List<RootPublishInput>,
        unavailableRootIds: Set<String>,
        titles: LibraryBrowseTitles,
        prepared: PartitionTitlePreparation? = null,
        fullScan: Boolean = false,
        identities: PartitionIdentityPreparation? = null,
    ): PartitionCommitOutcome {
        val nowMillis = System.currentTimeMillis()
        val arrivalEpoch = maxOf(1L, ProjectionEvidenceEpoch.current(db) ?: 1L)

        // 1. Update scan_platform_partition + scan_partition_game + scan_partition_descriptor_edge
        upsertDirtyPartitions(db, completedInputs, nowMillis, arrivalEpoch, identities)

        // 2. Materialize live library_projection_* + library_browse_* heads atomically
        val priorProjectionHead = db.usePrepared(
            "SELECT buildId, revision FROM library_projection_head WHERE sourceKind = 'local_library'"
        ) { st -> if (st.step()) st.getText(0) to st.getLong(1) else null }

        val priorBrowseHead = db.usePrepared(
            "SELECT h.browseId, h.revision, b.localeTag, b.sortVersion, b.normalizerVersion " +
                "FROM library_browse_head h JOIN library_browse_build b ON b.browseId = h.browseId " +
                "WHERE h.scopeKind = 'local_library'"
        ) { st ->
            if (st.step()) {
                PriorBrowseHead(
                    browseId = st.getText(0),
                    revision = st.getLong(1),
                    sameSortConfig = st.getText(2) == titles.locale.toLanguageTag() &&
                        st.getText(3) == titles.sortVersion &&
                        st.getLong(4) == titles.normalizerVersion,
                )
            } else null
        }

        // Retire any other lingering activeSlot on scan_action / library_projection_build / library_browse_build
        retireLingeringActiveSlots(db, claimedActionId)

        val registryRevision = db.usePrepared("SELECT revision FROM library_root_registry WHERE id = 1") { st ->
            if (st.step()) st.getLong(0) else 0L
        }
        val nextScanSequence = maxOf(
            1L,
            db.usePrepared("SELECT nextSequence FROM scan_admission_meta WHERE id = 1") { st ->
                if (st.step()) st.getLong(0) else 1L
            },
        )
        val completeScope = unavailableRootIds.isEmpty()

        val actionId = claimedActionId
        val prepAttemptId = UUID.randomUUID().toString()
        val buildId = UUID.randomUUID().toString()
        val priorBuildId = priorProjectionHead?.first
        val priorHeadRevision = priorProjectionHead?.second ?: 0L
        val nextProjectionHeadRevision = priorHeadRevision + 1L

        val rootGenByRootId = recordScanActionAndRootGenerations(
            db = db,
            actionId = actionId,
            registryRevision = registryRevision,
            allRoots = allRoots,
            priorGenByRootId = priorGenByRootId,
            completedInputs = completedInputs,
            unavailableRootIds = unavailableRootIds,
        )

        materializeProjectionBuildAndEntries(
            db = db,
            meta = meta,
            actionId = actionId,
            prepAttemptId = prepAttemptId,
            buildId = buildId,
            registryRevision = registryRevision,
            nextScanSequence = nextScanSequence,
            priorBuildId = priorBuildId,
            priorHeadRevision = priorHeadRevision,
            allRoots = allRoots,
            rootGenByRootId = rootGenByRootId,
            unavailableRootIds = unavailableRootIds,
            completeScope = completeScope,
        )

        val direct = fullScan && completeScope && allRoots.isNotEmpty() && completedInputs.size == allRoots.size &&
            completedInputs.indices.all { i ->
                val walk = completedInputs[i].complete
                !walk.targeted && walk.root == allRoots[i] && walk.unchangedPartitionKeys.isEmpty()
            }
        val entries = if (direct) PartitionedEntries.CURRENT else PartitionedEntries.SELECTED
        val counts = writeProjectionCountsAndHead(
            db = db,
            buildId = buildId,
            entries = entries,
            priorProjectionHead = priorProjectionHead,
            nextProjectionHeadRevision = nextProjectionHeadRevision,
        )

        return PartitionedBrowseSqlPublisher.publishBrowseAndUnified(
            db = db,
            meta = meta,
            buildId = buildId,
            nextProjectionHeadRevision = nextProjectionHeadRevision,
            priorBrowseHead = priorBrowseHead,
            titles = titles,
            entryCount = counts.entryCount,
            visibleCount = counts.visibleCount,
            unavailableCount = counts.unavailableCount,
            unclassifiedCount = counts.unclassifiedCount,
            completeScope = completeScope,
            prepared = prepared,
            entries = entries,
        )
    }

    private data class ProjectionPublishCounts(
        val entryCount: Long,
        val visibleCount: Long,
        val unavailableCount: Long,
        val unclassifiedCount: Long,
    )

    private suspend fun retireLingeringActiveSlots(db: PooledConnection, claimedActionId: String) {
        db.usePrepared(
            "UPDATE scan_action SET phase = 'abandoned', activeSlot = NULL, " +
                "actionRevision = actionRevision + 1 WHERE activeSlot IS NOT NULL AND actionId != ?"
        ) { st ->
            st.bindText(1, claimedActionId)
            st.step()
        }
        val projClockBeforeAbandon = LibraryProjectionEpoch.current(db) ?: 0L
        db.usePrepared(
            "UPDATE library_projection_build SET phase = 'abandoned', activeSlot = NULL, " +
                "buildRevision = buildRevision + 1, outputRevision = ? WHERE activeSlot IS NOT NULL"
        ) { st ->
            st.bindLong(1, projClockBeforeAbandon + 1L)
            st.step()
        }
        val browseClockBeforeAbandon = LibraryBrowseEpoch.current(db) ?: 0L
        db.usePrepared(
            "UPDATE library_browse_build SET phase = 'abandoned', activeSlot = NULL, " +
                "buildRevision = buildRevision + 1, outputRevision = ? WHERE activeSlot IS NOT NULL"
        ) { st ->
            st.bindLong(1, browseClockBeforeAbandon + 1L)
            st.step()
        }
    }

    private suspend fun recordScanActionAndRootGenerations(
        db: PooledConnection,
        actionId: String,
        registryRevision: Long,
        allRoots: List<PartitionRootSpec>,
        priorGenByRootId: Map<String, String>,
        completedInputs: List<RootPublishInput>,
        unavailableRootIds: Set<String>,
    ): Map<String, Pair<String, Long>> {
        val claimedExists = db.usePrepared("SELECT 1 FROM scan_action WHERE actionId = ?") { st ->
            st.bindText(1, actionId)
            st.step()
        }
        if (claimedExists) {
            db.usePrepared(
                "UPDATE scan_action SET registryRevision = ?, phase = 'ready', activeSlot = NULL, " +
                    "actionRevision = actionRevision + 1 WHERE actionId = ?"
            ) { st ->
                st.bindLong(1, registryRevision)
                st.bindText(2, actionId)
                st.step()
            }
        } else {
            db.usePrepared(
                "INSERT INTO scan_action(actionId, registryRevision, phase, afterRootId, actionRevision, activeSlot) " +
                    "VALUES (?, ?, 'ready', NULL, 1, NULL)"
            ) { st ->
                st.bindText(1, actionId)
                st.bindLong(2, registryRevision)
                st.step()
            }
        }

        val completedByRootId = completedInputs.associateBy { it.complete.root.rootId }
        val rootGenByRootId = HashMap<String, Pair<String, Long>>()
        for (root in allRoots) {
            if (root.rootId in unavailableRootIds) {
                db.usePrepared(
                    "INSERT INTO scan_action_root(actionId, rootId, availabilityRevision, availability, phase, " +
                        "requestedGenerationId, receiptRevision) " +
                        "VALUES (?, ?, ?, 'unavailable', 'failed', NULL, NULL)"
                ) { st ->
                    st.bindText(1, actionId)
                    st.bindText(2, root.rootId)
                    st.bindLong(3, root.availabilityRevision)
                    st.step()
                }
                continue
            }
            val genId = UUID.randomUUID().toString()
            val nextReceiptRev = db.usePrepared(
                "SELECT receiptRevision FROM scan_publication_receipt WHERE rootId = ?"
            ) { st ->
                st.bindText(1, root.rootId)
                if (st.step()) st.getLong(0) + 1L else 1L
            }
            rootGenByRootId[root.rootId] = genId to nextReceiptRev
            writeRootGenerationAndObservations(
                db = db,
                actionId = actionId,
                root = root,
                genId = genId,
                nextReceiptRev = nextReceiptRev,
                rootInput = completedByRootId[root.rootId],
                priorGen = priorGenByRootId[root.rootId],
            )
        }
        return rootGenByRootId
    }

    private suspend fun writeRootGenerationAndObservations(
        db: PooledConnection,
        actionId: String,
        root: PartitionRootSpec,
        genId: String,
        nextReceiptRev: Long,
        rootInput: RootPublishInput?,
        priorGen: String?,
    ) {
        db.usePrepared(
            "INSERT INTO scan_generation(" +
                "generationId, rootId, rootAvailabilityRevision, state, attempt, rootGrantUri, " +
                "rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId, cleanupRevision, cleanupCursor" +
                ") VALUES (?, ?, ?, 'complete_staged', 1, ?, ?, ?, ?, 0, NULL)"
        ) { st ->
            st.bindText(1, genId)
            st.bindText(2, root.rootId)
            st.bindLong(3, root.availabilityRevision)
            st.bindText(4, root.grantUri.toString())
            st.bindText(5, root.androidProfile)
            st.bindText(6, root.providerAuthority)
            st.bindText(7, root.treeDocumentId)
            st.step()
        }
        LibraryFolderScopeQueries.freeze(db, genId, root.rootId)
        db.usePrepared(
            "INSERT INTO scan_action_root(actionId, rootId, availabilityRevision, availability, phase, " +
                "requestedGenerationId, receiptRevision) " +
                "VALUES (?, ?, ?, 'available', 'completed', ?, ?)"
        ) { st ->
            st.bindText(1, actionId)
            st.bindText(2, root.rootId)
            st.bindLong(3, root.availabilityRevision)
            st.bindText(4, genId)
            st.bindLong(5, nextReceiptRev)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO scan_publication_receipt(rootId, generationId, rootAvailabilityRevision, " +
                "receiptRevision) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT(rootId) DO UPDATE SET generationId=excluded.generationId, " +
                "rootAvailabilityRevision=excluded.rootAvailabilityRevision, " +
                "receiptRevision=excluded.receiptRevision"
        ) { st ->
            st.bindText(1, root.rootId)
            st.bindText(2, genId)
            st.bindLong(3, root.availabilityRevision)
            st.bindLong(4, nextReceiptRev)
            st.step()
        }

        val resolvedName = rootInput?.complete?.resolvedRootDisplayName ?: root.rootDisplayName
        val rootLabel = resolvedName?.takeIf { it.isNotEmpty() && it.length <= ScanRootLabels.MAX_LENGTH }
        if (rootLabel != null) {
            ScanRootLabels.record(db, genId, rootLabel)
        }
        // A complete reclassification already supplies every live directory, including empty ones.
        // Carrying prior rows here would also carry deleted folders into every future generation.
        val complete = rootInput?.complete
        val classified = rootInput?.classifiedPartitions.orEmpty()
        val replacesDirectories = complete != null && !complete.targeted && complete.unchangedPartitionKeys.isEmpty() &&
            classified.size == complete.dirtyPartitions.size &&
            classified.indices.all { classified[it].walked === complete.dirtyPartitions[it] }
        if (priorGen != null && !replacesDirectories) {
            db.usePrepared(
                "INSERT OR IGNORE INTO scan_observation(" +
                    "generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                    "lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion" +
                    ") SELECT ?, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                    "lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion " +
                    "FROM scan_observation " +
                    "WHERE generationId = ? AND mimeType = 'vnd.android.document/directory'"
            ) { st ->
                st.bindText(1, genId)
                st.bindText(2, priorGen)
                st.step()
            }
            for (partition in classified) {
                if (partition.games.isNotEmpty()) {
                    discardReplacedDirectories(db, genId, root, partition.walked.partitionKey)
                }
            }
        }
        val dirtyDirs = classified.flatMap { it.walked.directories }.filter { it.documentId != root.treeDocumentId }
        for (chunk in dirtyDirs.chunked(200)) {
            val placeholders = chunk.joinToString(",") {
                "(?,?,?,'vnd.android.document/directory',?,0,?,?,NULL,'')"
            }
            db.usePrepared(
                "INSERT OR REPLACE INTO scan_observation(" +
                    "generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                    "lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion" +
                    ") VALUES $placeholders"
            ) { st ->
                chunk.forEachIndexed { idx, dir ->
                    val b = idx * 6
                    st.bindText(b + 1, genId)
                    st.bindText(b + 2, dir.documentId)
                    if (dir.parentDocumentId == null) st.bindNull(b + 3)
                    else st.bindText(b + 3, dir.parentDocumentId)
                    st.bindText(b + 4, dir.displayName)
                    st.bindLong(b + 5, dir.lastModifiedMillis)
                    st.bindLong(b + 6, dir.flags)
                }
                st.step()
            }
        }
        db.usePrepared(
            "INSERT OR IGNORE INTO scan_observation(" +
                "generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                "lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion" +
                ") SELECT ?, folderDocumentId, ?, 'vnd.android.document/directory', folderDisplayName, 0, 0, " +
                "0, NULL, '' " +
                "FROM scan_platform_partition WHERE rootId = ? AND folderDocumentId != ? AND partitionKey != " +
                "'__root__'"
        ) { st ->
            st.bindText(1, genId)
            st.bindText(2, root.treeDocumentId)
            st.bindText(3, root.rootId)
            st.bindText(4, root.treeDocumentId)
            st.step()
        }
        db.usePrepared(
            "INSERT OR IGNORE INTO scan_observation(" +
                "generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                "lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion" +
                ") SELECT ?, documentId, parentDocumentId, mimeType, displayName, sizeBytes, " +
                "lastModifiedMillis, flags, NULL, '' " +
                "FROM scan_partition_game WHERE rootId = ?"
        ) { st ->
            st.bindText(1, genId)
            st.bindText(2, root.rootId)
            st.step()
        }
    }

    /**
     * Only inherited directories exist in this generation so far. A path-based provider can reuse the same
     * document ID for a file. Drive the lookup from the refreshed partition, then probe the new generation by
     * primary key. An ambiguous parent or a still-registered platform folder keeps its directory evidence.
     */
    private suspend fun discardReplacedDirectories(
        db: PooledConnection,
        genId: String,
        root: PartitionRootSpec,
        partitionKey: String,
    ) {
        db.usePrepared(
            "DELETE FROM scan_observation WHERE rowid IN (" +
                "SELECT d.rowid FROM scan_partition_game g CROSS JOIN scan_observation d " +
                "WHERE g.rootId=? AND g.partitionKey=? AND d.generationId=? AND d.documentId=g.documentId " +
                "AND d.parentDocumentId=g.parentDocumentId AND d.mimeType='vnd.android.document/directory' " +
                "AND g.mimeType IS NOT 'vnd.android.document/directory' AND g.documentId<>? " +
                "AND NOT EXISTS (SELECT 1 FROM scan_platform_partition p " +
                "WHERE p.rootId=g.rootId AND p.partitionKey=d.documentId))"
        ) { st ->
            st.bindText(1, root.rootId)
            st.bindText(2, partitionKey)
            st.bindText(3, genId)
            st.bindText(4, root.treeDocumentId)
            st.step()
        }
    }

    private suspend fun materializeProjectionBuildAndEntries(
        db: PooledConnection,
        meta: StoreMeta,
        actionId: String,
        prepAttemptId: String,
        buildId: String,
        registryRevision: Long,
        nextScanSequence: Long,
        priorBuildId: String?,
        priorHeadRevision: Long,
        allRoots: List<PartitionRootSpec>,
        rootGenByRootId: Map<String, Pair<String, Long>>,
        unavailableRootIds: Set<String>,
        completeScope: Boolean,
    ) {
        val sourceEvidenceRevision = ProjectionEvidenceEpoch.current(db) ?: 0L
        val initialProjClock = LibraryProjectionEpoch.current(db) ?: 0L
        db.usePrepared(
            "INSERT INTO library_projection_build(" +
                "buildId, ownerGeneration, actionId, preparationAttemptId, actionRevision, registryRevision, " +
                "nextScanSequence, sourceEvidenceRevision, preparationRevision, priorBuildId, priorHeadRevision, " +
                "buildRevision, outputRevision, phase, activeSlot, afterRootId, afterDocumentId, afterGameId, " +
                "currentGameId, afterOrdinal, rootCount, inputCount, entryCount, coverageCount, reviewCount, " +
                "processedCount, completeScope, projectionVersion" +
                ") VALUES (?,?,?,?,1,?,?,?,1,?,?,1,?,'counts',1,NULL,NULL,NULL,NULL,NULL,?,0,0,0,0,0,?,2)"
        ) { st ->
            st.bindText(1, buildId)
            st.bindText(2, meta.generation)
            st.bindText(3, actionId)
            st.bindText(4, prepAttemptId)
            st.bindLong(5, registryRevision)
            st.bindLong(6, nextScanSequence)
            st.bindLong(7, sourceEvidenceRevision)
            if (priorBuildId == null) st.bindNull(8) else st.bindText(8, priorBuildId)
            st.bindLong(9, priorHeadRevision)
            st.bindLong(10, initialProjClock + 1L)
            st.bindLong(11, allRoots.size.toLong())
            st.bindLong(12, if (completeScope) 1L else 0L)
            st.step()
        }

        for (root in allRoots) {
            val genPair = rootGenByRootId[root.rootId]
            if (genPair == null) {
                db.usePrepared(
                    "INSERT INTO library_projection_root(buildId, rootId, generationId, availabilityRevision, " +
                        "receiptRevision, availability, disposition) " +
                        "VALUES (?, ?, NULL, ?, NULL, 'unavailable', 'retain')"
                ) { st ->
                    st.bindText(1, buildId)
                    st.bindText(2, root.rootId)
                    st.bindLong(3, root.availabilityRevision)
                    st.step()
                }
                continue
            }
            val (genId, receiptRev) = genPair
            db.usePrepared(
                "INSERT INTO library_projection_root(buildId, rootId, generationId, availabilityRevision, " +
                    "receiptRevision, availability, disposition) " +
                    "VALUES (?, ?, ?, ?, ?, 'available', 'replace')"
            ) { st ->
                st.bindText(1, buildId)
                st.bindText(2, root.rootId)
                st.bindText(3, genId)
                st.bindLong(4, root.availabilityRevision)
                st.bindLong(5, receiptRev)
                st.step()
            }
            db.usePrepared(
                "INSERT OR IGNORE INTO library_projection_input(" +
                    "buildId, rootId, documentId, generationId, rootAvailabilityRevision, receiptRevision, kind, " +
                    "reason, gameId, ownerRootId" +
                    ") SELECT ?, rootId, documentId, ?, ?, ?, 'bound', NULL, gameId, rootId " +
                    "FROM scan_partition_game WHERE rootId = ? AND disposition != 'suppressed'"
            ) { st ->
                st.bindText(1, buildId)
                st.bindText(2, genId)
                st.bindLong(3, root.availabilityRevision)
                st.bindLong(4, receiptRev)
                st.bindText(5, root.rootId)
                st.step()
            }
            db.usePrepared(
                "INSERT OR IGNORE INTO library_projection_entry(" +
                    "buildId, gameId, rootId, documentId, generationId, candidateGameId, disposition, " +
                    "classification, platformId, mappingId, mappingRevision, unavailable, reason" +
                    ") SELECT ?, gameId, rootId, documentId, ?, NULL, disposition, classification, platformId, " +
                    "mappingId, mappingRevision, 0, reason " +
                    "FROM scan_partition_game WHERE rootId = ? AND disposition != 'suppressed'"
            ) { st ->
                st.bindText(1, buildId)
                st.bindText(2, genId)
                st.bindText(3, root.rootId)
                st.step()
            }
        }

        db.usePrepared(
            "INSERT INTO library_projection_selection(" +
                "buildId, gameId, originBuildId, mode, reason, unavailable, pending, afterNeighborId" +
                ") SELECT buildId, gameId, buildId, 'current', NULL, 0, 0, NULL " +
                "FROM library_projection_entry WHERE buildId = ?"
        ) { st ->
            st.bindText(1, buildId)
            st.step()
        }

        if (priorBuildId != null && unavailableRootIds.isNotEmpty()) {
            val marks = unavailableRootIds.joinToString(",") { "?" }
            db.usePrepared(
                "INSERT OR IGNORE INTO library_projection_selection(" +
                    "buildId, gameId, originBuildId, mode, reason, unavailable, pending, afterNeighborId" +
                    ") SELECT ?, s.gameId, s.originBuildId, 'retained', 'SourceUnavailable', 1, 0, NULL " +
                    "FROM library_projection_selection s " +
                    "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId " +
                    "WHERE s.buildId = ? AND e.rootId IN ($marks)"
            ) { st ->
                st.bindText(1, buildId)
                st.bindText(2, priorBuildId)
                unavailableRootIds.forEachIndexed { idx, rid -> st.bindText(idx + 3, rid) }
                st.step()
            }
        }
    }

    // The selection INSERT runs last for a complete scan. The selection PK and entry FK make this a
    // one-to-one mapping when every selection points at this build and the two cardinalities match.
    private suspend fun currentSelectionCount(db: PooledConnection, buildId: String): Long =
        db.usePrepared(
            "SELECT changes(), (SELECT COUNT(*) FROM library_projection_entry WHERE buildId = ?), COUNT(*), " +
                "COUNT(CASE WHEN originBuildId IS NOT buildId OR mode IS NOT 'current' OR unavailable IS NOT 0 " +
                "THEN 1 END) FROM library_projection_selection WHERE buildId = ?"
        ) { st ->
            st.bindText(1, buildId)
            st.bindText(2, buildId)
            check(st.step())
            val count = st.getLong(2)
            check(st.getLong(0) == count && st.getLong(1) == count && st.getLong(3) == 0L) {
                "Full scan selection does not match its projection"
            }
            count
        }

    private suspend fun writeProjectionCountsAndHead(
        db: PooledConnection,
        buildId: String,
        entries: PartitionedEntries,
        priorProjectionHead: Pair<String, Long>?,
        nextProjectionHeadRevision: Long,
    ): ProjectionPublishCounts {
        val entryCount = if (entries == PartitionedEntries.CURRENT) currentSelectionCount(db, buildId)
        else PartitionedBrowseSqlPublisher.queryLong(
            db, "SELECT COUNT(*) FROM library_projection_selection WHERE buildId = ?", buildId,
        )
        val inputCount = PartitionedBrowseSqlPublisher.queryLong(
            db, "SELECT COUNT(*) FROM library_projection_input WHERE buildId = ?", buildId,
        )
        val coverageCount = 0L

        val visibleAll = db.usePrepared(
            "SELECT COUNT(*), COALESCE(SUM(CASE WHEN ${entries.unavailable} = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN e.platformId IS NULL THEN 1 ELSE 0 END), 0) " +
                entries.from + entries.visible
        ) { st ->
            st.bindText(1, buildId)
            check(st.step())
            longArrayOf(st.getLong(0), st.getLong(1), st.getLong(2))
        }
        val visibleCount = visibleAll[0]
        val unavailableCount = visibleAll[1]
        val unclassifiedCount = visibleAll[2]

        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
                "unclassifiedCount, reviewObservationCount) VALUES (?, 'all', '', ?, ?, ?, 0)"
        ) { st ->
            st.bindText(1, buildId)
            st.bindLong(2, visibleCount)
            st.bindLong(3, unavailableCount)
            st.bindLong(4, unclassifiedCount)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
                "unclassifiedCount, reviewObservationCount) VALUES (?, 'review', '', 0, 0, 0, 0)"
        ) { st ->
            st.bindText(1, buildId)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
                "unclassifiedCount, reviewObservationCount) " +
                "SELECT ?, 'platform', e.platformId, COUNT(*), " +
                "COALESCE(SUM(CASE WHEN ${entries.unavailable} = 1 THEN 1 ELSE 0 END), 0), 0, 0 " +
                entries.from + entries.visible + " AND e.platformId IS NOT NULL GROUP BY e.platformId"
        ) { st ->
            st.bindText(1, buildId)
            st.bindText(2, buildId)
            st.step()
        }

        val projClockBeforePublish = LibraryProjectionEpoch.current(db) ?: 0L
        db.usePrepared(
            "UPDATE library_projection_build SET phase = 'published', activeSlot = NULL, " +
                "buildRevision = $DIRECT_PUBLISHED_REVISION, outputRevision = ?, inputCount = ?, entryCount = ?, " +
                "coverageCount = ?, processedCount = ? WHERE " +
                "buildId = ?"
        ) { st ->
            st.bindLong(1, projClockBeforePublish + 2L)
            st.bindLong(2, inputCount)
            st.bindLong(3, entryCount)
            st.bindLong(4, coverageCount)
            st.bindLong(5, entryCount)
            st.bindText(6, buildId)
            st.step()
        }
        if (priorProjectionHead == null) {
            db.usePrepared(
                "INSERT INTO library_projection_head(sourceKind, buildId, revision) VALUES ('local_library', ?, ?)"
            ) { st ->
                st.bindText(1, buildId)
                st.bindLong(2, nextProjectionHeadRevision)
                st.step()
            }
        } else {
            db.usePrepared(
                "UPDATE library_projection_head SET buildId = ?, revision = ? WHERE sourceKind = 'local_library'"
            ) { st ->
                st.bindText(1, buildId)
                st.bindLong(2, nextProjectionHeadRevision)
                st.step()
            }
        }
        return ProjectionPublishCounts(
            entryCount = entryCount,
            visibleCount = visibleCount,
            unavailableCount = unavailableCount,
            unclassifiedCount = unclassifiedCount,
        )
    }

    private suspend fun upsertDirtyPartitions(
        db: PooledConnection,
        completedInputs: List<RootPublishInput>,
        nowMillis: Long,
        arrivalEpoch: Long,
        identities: PartitionIdentityPreparation?,
    ) {
        for (input in completedInputs) {
            val root = input.complete.root
            for (removedKey in input.complete.removedPartitionKeys) {
                db.usePrepared("DELETE FROM scan_platform_partition WHERE rootId = ? AND partitionKey = ?") { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, removedKey)
                    st.step()
                }
            }
            if (input.classifiedPartitions.isEmpty()) continue

            val existingGameIds = HashMap<String, String>()
            db.usePrepared(
                "SELECT entryDocumentId, gameId FROM local_library_source_identity WHERE androidProfile = ? AND " +
                    "providerAuthority = ? " +
                    "UNION ALL " +
                    "SELECT entryDocumentId, gameId FROM local_library_identity WHERE androidProfile = ? AND " +
                    "providerAuthority = ?"
            ) { st ->
                st.bindText(1, root.androidProfile)
                st.bindText(2, root.providerAuthority)
                st.bindText(3, root.androidProfile)
                st.bindText(4, root.providerAuthority)
                while (st.step()) {
                    existingGameIds[st.getText(0)] = st.getText(1)
                }
            }

            for (classified in input.classifiedPartitions) {
                val w = classified.walked
                db.usePrepared(
                    "INSERT INTO scan_platform_partition(" +
                        "rootId, partitionKey, folderDocumentId, folderDisplayName, detectedPlatformId, " +
                        "folderMtimeMillis, fileCount, fingerprint, descriptorCount, rulesVersion, status, " +
                        "lastScannedMillis" +
                        ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?) " +
                        "ON CONFLICT(rootId, partitionKey) DO UPDATE SET " +
                        "folderDocumentId=excluded.folderDocumentId, folderDisplayName=excluded.folderDisplayName, " +
                        "detectedPlatformId=excluded.detectedPlatformId, " +
                        "folderMtimeMillis=excluded.folderMtimeMillis, " +
                        "fileCount=excluded.fileCount, fingerprint=excluded.fingerprint, " +
                        "descriptorCount=excluded.descriptorCount, " +
                        "rulesVersion=excluded.rulesVersion, status=excluded.status, " +
                        "lastScannedMillis=excluded.lastScannedMillis"
                ) { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, w.partitionKey)
                    st.bindText(3, w.folderDocumentId)
                    st.bindText(4, w.folderDisplayName)
                    if (w.detectedPlatformId == null) st.bindNull(5) else st.bindText(5, w.detectedPlatformId)
                    st.bindLong(6, w.folderMtimeMillis)
                    st.bindLong(7, w.files.size.toLong())
                    st.bindText(8, w.fingerprint)
                    st.bindLong(9, w.descriptorCount)
                    st.bindLong(10, PartitionedFolderWalker.rulesVersion(w.descriptorCount))
                    st.bindText(11, "ready")
                    st.bindLong(12, nowMillis)
                    st.step()
                }

                db.usePrepared(
                    "DELETE FROM scan_partition_descriptor_edge WHERE rootId = ? AND partitionKey = ?"
                ) { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, w.partitionKey)
                    st.step()
                }

                val newBindings = mutableListOf<PartitionIdentityCandidate>()
                val partitionGameRows = ArrayList<Pair<String, ClassifiedPartitionFile>>(classified.games.size)
                for (g in classified.games) {
                    val f = g.file
                    val gameId = existingGameIds[f.documentId] ?: run {
                        val candidate = identities?.take(root.rootId, f.documentId)
                            ?: PartitionIdentityCandidate.create(root.rootId, f.documentId)
                        newBindings += candidate
                        existingGameIds[f.documentId] = candidate.gameId
                        candidate.gameId
                    }
                    partitionGameRows += gameId to g
                }

                for (chunk in newBindings.chunked(400)) {
                    val giPlaceholders = chunk.joinToString(",") { "(?,'local_library',NULL,1,0)" }
                    db.usePrepared(
                        "INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) " +
                            "VALUES $giPlaceholders"
                    ) { st ->
                        chunk.forEachIndexed { idx, binding -> st.bindText(idx + 1, binding.gameId) }
                        st.step()
                    }
                    // Numbered slots are shared across rows. SQLite allocates each anonymous
                    // placeholder after the highest slot seen, including on later rows.
                    val arrPlaceholders = chunk.joinToString(",") { "(?1,?)" }
                    db.usePrepared(
                        "INSERT INTO game_library_arrival(firstArrivalEpoch, gameId) VALUES $arrPlaceholders"
                    ) { st ->
                        st.bindLong(1, arrivalEpoch)
                        chunk.forEachIndexed { idx, binding -> st.bindText(idx + 2, binding.gameId) }
                        st.step()
                    }
                    val srcPlaceholders = chunk.joinToString(",") { "(?1,?2,?,?,?,?,1)" }
                    db.usePrepared(
                        "INSERT INTO local_library_source_identity(" +
                            "androidProfile, providerAuthority, entryDocumentId, gameId, origin, originDigest, " +
                            "bindingRevision" +
                            ") VALUES $srcPlaceholders"
                    ) { st ->
                        st.bindText(1, root.androidProfile)
                        st.bindText(2, root.providerAuthority)
                        chunk.forEachIndexed { idx, binding ->
                            val base = idx * 4
                            st.bindText(base + 3, binding.documentId)
                            st.bindText(base + 4, binding.gameId)
                            st.bindBlob(base + 5, binding.origin)
                            st.bindText(base + 6, binding.digest)
                        }
                        st.step()
                    }
                }

                PartitionGameWriter.replace(db, root.rootId, w.partitionKey, partitionGameRows)

                for (edge in classified.descriptorEdges) {
                    db.usePrepared(
                        "INSERT INTO scan_partition_descriptor_edge(" +
                            "rootId, partitionKey, parentDocumentId, ordinal, targetDocumentId, role, qualified" +
                            ") VALUES (?,?,?,?,?,?,?)"
                    ) { st ->
                        st.bindText(1, edge.rootId)
                        st.bindText(2, edge.partitionKey)
                        st.bindText(3, edge.parentDocumentId)
                        st.bindLong(4, edge.ordinal)
                        if (edge.targetDocumentId == null) st.bindNull(5) else st.bindText(5, edge.targetDocumentId)
                        st.bindText(6, edge.role)
                        st.bindLong(7, edge.qualified)
                        st.step()
                    }
                }
            }
        }
    }
}
