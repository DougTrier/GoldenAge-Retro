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
import java.security.MessageDigest
import java.util.UUID

/** Classified partitions ready for atomic commit under one scanned root. */
internal data class RootPublishInput(
    val complete: PartitionRootWalkOutcome.Complete,
    val classifiedPartitions: List<ClassifiedPartition>,
)

/** Outcome of one atomic partitioned library commit transaction. */
internal data class PartitionCommitOutcome(
    val published: LibraryScanStatus.Published,
    val needsProviderUnifiedRebuild: Boolean,
)

internal data class PriorBrowseHead(
    val browseId: String,
    val revision: Long,
    val sameSortConfig: Boolean,
)

internal data class PendingBrowseRow(
    val gameId: String,
    val originBuildId: String,
    val sourceGenerationId: String,
    val sourceDocumentId: String,
    val platformId: String?,
    val classification: String,
    val unavailable: Long,
    val displayName: String?,
)

/**
 * Pure-SQL Phases 3 & 4 of [PartitionedLibraryScanner]: publishes `library_browse_*` (reusing ICU sort keys
 * for unchanged titles) and `unified_library_*` when no external provider targets exist.
 */
internal object PartitionedBrowseSqlPublisher {

    suspend fun publishBrowseAndUnified(
        db: PooledConnection,
        meta: StoreMeta,
        buildId: String,
        nextProjectionHeadRevision: Long,
        priorBrowseHead: PriorBrowseHead?,
        titles: LibraryBrowseTitles,
        entryCount: Long,
        visibleCount: Long,
        unavailableCount: Long,
        unclassifiedCount: Long,
        completeScope: Boolean,
        prepared: PartitionTitlePreparation?,
        entries: PartitionedEntries,
    ): PartitionCommitOutcome {
        // 3. Publish live library_browse_build + library_browse_entry + library_browse_choice_count +
        // library_browse_head
        val browseId = UUID.randomUUID().toString()
        val nextBrowseHeadRevision = (priorBrowseHead?.revision ?: 0L) + 1L
        val initialBrowseClock = LibraryBrowseEpoch.current(db) ?: 0L
        val userStateEpoch = LibraryGameStateEpoch.current(db) ?: 0L

        insertBrowseBuildRow(db, browseId, meta, buildId, nextProjectionHeadRevision, titles, initialBrowseClock)
        populateBrowseEntries(db, browseId, buildId, priorBrowseHead, titles, visibleCount, prepared, entries)
        populateBrowseChoiceCounts(db, browseId, userStateEpoch)
        finalizeBrowseHead(
            db = db,
            browseId = browseId,
            buildId = buildId,
            priorBrowseHead = priorBrowseHead,
            nextBrowseHeadRevision = nextBrowseHeadRevision,
            entryCount = entryCount,
            visibleCount = visibleCount,
            unavailableCount = unavailableCount,
            unclassifiedCount = unclassifiedCount,
        )

        // 4. Only start a SQL-only publication in a vacant slot. A live or interrupted paged build
        // requires the same ownership and exact restart checks even if the last provider was removed.
        val needsPagedPublisher = db.usePrepared("SELECT 1 FROM game_provider_target LIMIT 1") { it.step() } ||
            UnifiedLibraryQueries.active(db) != null
        if (!needsPagedPublisher) {
            publishUnifiedSql(db, meta, browseId, nextBrowseHeadRevision, titles)
        }

        val accurateReviewCount = LibraryProjectionCounts.needsReview(db, buildId, includeRetained = !completeScope)
        return PartitionCommitOutcome(
            published = LibraryScanStatus.Published(
                completeScope = completeScope,
                gameCount = visibleCount,
                unavailableCount = unavailableCount,
                reviewCount = accurateReviewCount,
            ),
            needsProviderUnifiedRebuild = needsPagedPublisher,
        )
    }

    private suspend fun insertBrowseBuildRow(
        db: PooledConnection,
        browseId: String,
        meta: StoreMeta,
        buildId: String,
        nextProjectionHeadRevision: Long,
        titles: LibraryBrowseTitles,
        initialBrowseClock: Long,
    ) {
        db.usePrepared(
            "INSERT INTO library_browse_build(" +
                "browseId, ownerGeneration, sourceBuildId, sourceHeadRevision, localeTag, sortVersion, " +
                "normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, " +
                "scannedCount, visibleCount, unavailableCount, unclassifiedCount" +
                ") VALUES (?,?,?,?,?,?,?,'building',1,NULL,1,?,0,0,0,0)"
        ) { st ->
            st.bindText(1, browseId)
            st.bindText(2, meta.generation)
            st.bindText(3, buildId)
            st.bindLong(4, nextProjectionHeadRevision)
            st.bindText(5, titles.locale.toLanguageTag())
            st.bindText(6, titles.sortVersion)
            st.bindLong(7, titles.normalizerVersion)
            st.bindLong(8, initialBrowseClock + 1L)
            st.step()
        }
    }

    private suspend fun populateBrowseEntries(
        db: PooledConnection,
        browseId: String,
        buildId: String,
        priorBrowseHead: PriorBrowseHead?,
        titles: LibraryBrowseTitles,
        visibleCount: Long,
        prepared: PartitionTitlePreparation?,
        entries: PartitionedEntries,
    ) {
        if (priorBrowseHead != null && priorBrowseHead.sameSortConfig) {
            db.usePrepared(
                "INSERT INTO library_browse_entry(" +
                    "browseId, gameId, originBuildId, sourceGenerationId, sourceDocumentId, platformId, " +
                    "classification, unavailable, displayTitle, titleOrigin, normalizedTitle, alphaGroup, " +
                    "unknownOrder, sortKey" +
                    ") SELECT ?, e.gameId, e.buildId, e.generationId, e.documentId, e.platformId, " +
                    "e.classification, ${entries.unavailable}, prev.displayTitle, prev.titleOrigin, " +
                    "prev.normalizedTitle, prev.alphaGroup, prev.unknownOrder, prev.sortKey " + entries.from +
                    "JOIN scan_observation o ON o.generationId = e.generationId AND o.documentId = e.documentId " +
                    "JOIN library_browse_entry prev ON prev.browseId = ? AND prev.gameId = e.gameId " +
                    "AND prev.sourceDocumentId = e.documentId AND prev.displayTitle = o.displayName " +
                    entries.visible
            ) { st ->
                st.bindText(1, browseId)
                st.bindText(2, priorBrowseHead.browseId)
                st.bindText(3, buildId)
                st.step()
            }
            // Read this INSERT's direct row count on the same writer before any other DML. Each copied
            // game is unique and belongs to the visible selection counted in this transaction. Only the
            // presentation fields are reused. The current projection supplies the source and availability.
            val copied = db.usePrepared("SELECT changes()") { st ->
                check(st.step())
                st.getLong(0)
            }
            if (copied == visibleCount) return
        }
        val pendingBrowseRows = mutableListOf<PendingBrowseRow>()
        db.usePrepared(
            "SELECT e.gameId, e.buildId, e.generationId, e.documentId, e.platformId, e.classification, " +
                "${entries.unavailable}, o.displayName " + entries.from +
                "JOIN scan_observation o ON o.generationId = e.generationId AND o.documentId = e.documentId " +
                "LEFT JOIN library_browse_entry existing ON existing.browseId = ? AND existing.gameId = e.gameId " +
                entries.visible + " AND existing.gameId IS NULL"
        ) { st ->
            st.bindText(1, browseId)
            st.bindText(2, buildId)
            while (st.step()) {
                pendingBrowseRows += PendingBrowseRow(
                    gameId = st.getText(0),
                    originBuildId = st.getText(1),
                    sourceGenerationId = st.getText(2),
                    sourceDocumentId = st.getText(3),
                    platformId = if (st.isNull(4)) null else st.getText(4),
                    classification = st.getText(5),
                    unavailable = st.getLong(6),
                    displayName = if (st.isNull(7)) null else st.getText(7),
                )
            }
        }
        insertPendingRows(db, browseId, pendingBrowseRows, titles, prepared)
    }

    /** Reuse one statement for every full batch and prepare a smaller one only for a partial tail. */
    suspend fun insertPendingRows(
        db: PooledConnection,
        browseId: String,
        rows: List<PendingBrowseRow>,
        titles: LibraryBrowseTitles,
        prepared: PartitionTitlePreparation?,
    ) {
        var start = 0
        while (start < rows.size) {
            val count = minOf(150, rows.size - start)
            val placeholders = List(count) { "(?,?,?,?,?,?,?,?,?,?,?,?,?,?)" }.joinToString(",")
            db.usePrepared(
                "INSERT INTO library_browse_entry(" +
                    "browseId, gameId, originBuildId, sourceGenerationId, sourceDocumentId, platformId, " +
                    "classification, unavailable, displayTitle, titleOrigin, normalizedTitle, alphaGroup, " +
                    "unknownOrder, sortKey" +
                    ") VALUES $placeholders"
            ) { st ->
                while (rows.size - start >= count) {
                    // reset() retains bindings. Replace every field, including all nullable values.
                    repeat(count) { idx ->
                        val row = rows[start + idx]
                        val t = prepared?.lookup(titles, row.displayName)
                            ?: titles.source(boundUtf8Title(row.displayName))
                        val b = idx * 14
                        st.bindText(b + 1, browseId)
                        st.bindText(b + 2, row.gameId)
                        st.bindText(b + 3, row.originBuildId)
                        st.bindText(b + 4, row.sourceGenerationId)
                        st.bindText(b + 5, row.sourceDocumentId)
                        if (row.platformId == null) st.bindNull(b + 6) else st.bindText(b + 6, row.platformId)
                        st.bindText(b + 7, row.classification)
                        st.bindLong(b + 8, row.unavailable)
                        if (t.display == null) st.bindNull(b + 9) else st.bindText(b + 9, t.display)
                        st.bindText(b + 10, t.origin)
                        if (t.normalized == null) st.bindNull(b + 11) else st.bindText(b + 11, t.normalized)
                        if (t.alphaGroup == null) st.bindNull(b + 12) else st.bindText(b + 12, t.alphaGroup)
                        st.bindLong(b + 13, t.unknownOrder)
                        if (t.sortKey == null) st.bindNull(b + 14) else st.bindBlob(b + 14, t.sortKey)
                    }
                    st.step()
                    st.reset()
                    start += count
                }
            }
        }
    }

    private suspend fun populateBrowseChoiceCounts(
        db: PooledConnection,
        browseId: String,
        userStateEpoch: Long,
    ) {
        db.usePrepared(
            "INSERT INTO library_browse_choice_count(" +
                "browseId, scopeKind, scopeId, choiceEpoch, sourceCount, sourceUnavailable, sourceUnclassified, " +
                "favoriteCount, favoriteUnavailable, favoriteUnclassified, hiddenCount, hiddenUnavailable, " +
                "hiddenUnclassified, " +
                "favoriteHiddenCount, favoriteHiddenUnavailable, favoriteHiddenUnclassified" +
                ") SELECT ?, 'all', '', ?, COUNT(*), " +
                "COALESCE(SUM(CASE WHEN e.unavailable = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN e.platformId IS NULL THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND e.platformId IS NULL THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.hidden = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.hidden = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.hidden = 1 AND e.platformId IS NULL THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND s.hidden = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND s.hidden = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), " +
                "0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND s.hidden = 1 AND e.platformId IS NULL THEN 1 ELSE 0 " +
                "END), 0) " +
                "FROM library_browse_entry e LEFT JOIN library_game_state s ON s.gameId = e.gameId " +
                "WHERE e.browseId = ?"
        ) { st ->
            st.bindText(1, browseId)
            st.bindLong(2, userStateEpoch)
            st.bindText(3, browseId)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO library_browse_choice_count(" +
                "browseId, scopeKind, scopeId, choiceEpoch, sourceCount, sourceUnavailable, sourceUnclassified, " +
                "favoriteCount, favoriteUnavailable, favoriteUnclassified, hiddenCount, hiddenUnavailable, " +
                "hiddenUnclassified, " +
                "favoriteHiddenCount, favoriteHiddenUnavailable, favoriteHiddenUnclassified" +
                ") SELECT ?, 'platform', e.platformId, ?, COUNT(*), " +
                "COALESCE(SUM(CASE WHEN e.unavailable = 1 THEN 1 ELSE 0 END), 0), 0, " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), 0), 0, " +
                "COALESCE(SUM(CASE WHEN s.hidden = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.hidden = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), 0), 0, " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND s.hidden = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN s.favorite = 1 AND s.hidden = 1 AND e.unavailable = 1 THEN 1 ELSE 0 END), " +
                "0), 0 " +
                "FROM library_browse_entry e LEFT JOIN library_game_state s ON s.gameId = e.gameId " +
                "WHERE e.browseId = ? AND e.platformId IS NOT NULL GROUP BY e.platformId"
        ) { st ->
            st.bindText(1, browseId)
            st.bindLong(2, userStateEpoch)
            st.bindText(3, browseId)
            st.step()
        }
    }

    private suspend fun finalizeBrowseHead(
        db: PooledConnection,
        browseId: String,
        buildId: String,
        priorBrowseHead: PriorBrowseHead?,
        nextBrowseHeadRevision: Long,
        entryCount: Long,
        visibleCount: Long,
        unavailableCount: Long,
        unclassifiedCount: Long,
    ) {
        val browseClockBeforePublish = LibraryBrowseEpoch.current(db) ?: 0L
        val lastGameId = db.usePrepared(
            "SELECT gameId FROM library_projection_selection WHERE buildId = ? ORDER BY gameId DESC LIMIT 1"
        ) { st ->
            st.bindText(1, buildId)
            if (st.step()) st.getText(0) else null
        }
        db.usePrepared(
            "UPDATE library_browse_build SET phase = 'published', activeSlot = NULL, afterGameId = ?, " +
                "buildRevision = 2, outputRevision = ?, scannedCount = ?, visibleCount = ?, " +
                "unavailableCount = ?, unclassifiedCount = ? WHERE browseId = ?"
        ) { st ->
            if (lastGameId == null) st.bindNull(1) else st.bindText(1, lastGameId)
            st.bindLong(2, browseClockBeforePublish + 2L)
            st.bindLong(3, entryCount)
            st.bindLong(4, visibleCount)
            st.bindLong(5, unavailableCount)
            st.bindLong(6, unclassifiedCount)
            st.bindText(7, browseId)
            st.step()
        }
        if (priorBrowseHead == null) {
            db.usePrepared(
                "INSERT INTO library_browse_head(scopeKind, browseId, revision) VALUES ('local_library', ?, ?)"
            ) { st ->
                st.bindText(1, browseId)
                st.bindLong(2, nextBrowseHeadRevision)
                st.step()
            }
        } else {
            db.usePrepared(
                "UPDATE library_browse_head SET browseId = ?, revision = ? WHERE scopeKind = 'local_library'"
            ) { st ->
                st.bindText(1, browseId)
                st.bindLong(2, nextBrowseHeadRevision)
                st.step()
            }
        }
    }

    private suspend fun publishUnifiedSql(
        db: PooledConnection,
        meta: StoreMeta,
        browseId: String,
        nextBrowseHeadRevision: Long,
        titles: LibraryBrowseTitles,
    ) {
        val browseClockAfterPublish = LibraryBrowseEpoch.current(db) ?: 0L
        val membershipRevision = (LibraryMembershipEpoch.current(db) as? MembershipClock.Valid)?.revision ?: 0L
        val priorUnifiedHead = db.usePrepared(
            "SELECT indexId, revision FROM unified_library_head WHERE scopeKind = 'unified_library'"
        ) { st -> if (st.step()) st.getText(0) to st.getLong(1) else null }

        val indexId = UUID.randomUUID().toString()
        val nextUnifiedHeadRev = (priorUnifiedHead?.second ?: 0L) + 1L
        val initialUnifiedClock = UnifiedLibraryEpoch.current(db) ?: 0L
        db.usePrepared(
            "INSERT INTO unified_library_build(" +
                "indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, " +
                "sourceBrowseHeadRevision, " +
                "sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, " +
                "activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, " +
                "providerOnlyCount, providerKindCount" +
                ") VALUES (?,?,?,?,?,?,?,?,?,?,?,'building',1,NULL,1,?,0,0,0,0)"
        ) { st ->
            st.bindText(1, indexId)
            st.bindText(2, meta.generation)
            st.bindLong(3, meta.epoch)
            st.bindLong(4, meta.revision)
            st.bindText(5, browseId)
            st.bindLong(6, nextBrowseHeadRevision)
            st.bindLong(7, browseClockAfterPublish)
            st.bindLong(8, membershipRevision)
            st.bindText(9, titles.locale.toLanguageTag())
            st.bindText(10, titles.sortVersion)
            st.bindLong(11, titles.normalizerVersion)
            st.bindLong(12, initialUnifiedClock + 1L)
            st.step()
        }

        db.usePrepared(
            "INSERT INTO unified_library_entry(" +
                "indexId, gameId, identityLinkRevision, origin, originBuildId, sourceGenerationId, " +
                "sourceDocumentId, " +
                "firstSeenMillis, providerKindCount, platformId, classification, unavailable, displayTitle, " +
                "titleOrigin, normalizedTitle, alphaGroup, unknownOrder, sortKey" +
                ") SELECT ?, e.gameId, gi.linkRevision, 'local', e.originBuildId, e.sourceGenerationId, " +
                "e.sourceDocumentId, " +
                "b.firstSeenMillis, 0, e.platformId, e.classification, e.unavailable, e.displayTitle, " +
                "e.titleOrigin, e.normalizedTitle, e.alphaGroup, e.unknownOrder, e.sortKey " +
                "FROM library_browse_entry e " +
                "JOIN game_identity gi ON gi.gameId = e.gameId " +
                "LEFT JOIN game_library_birth b ON b.gameId = e.gameId " +
                "WHERE e.browseId = ? AND gi.canonicalGameId IS NULL AND gi.tombstoned = 0"
        ) { st ->
            st.bindText(1, indexId)
            st.bindText(2, browseId)
            st.step()
        }

        val unifiedLocalCount = queryLong(
            db,
            "SELECT COUNT(*) FROM unified_library_entry WHERE indexId = ?",
            indexId,
        )
        val lastUnifiedGameId = db.usePrepared(
            "SELECT gameId FROM unified_library_entry WHERE indexId = ? ORDER BY gameId DESC LIMIT 1"
        ) { st ->
            st.bindText(1, indexId)
            if (st.step()) st.getText(0) else null
        }
        val unifiedClockBeforePublish = UnifiedLibraryEpoch.current(db) ?: 0L
        db.usePrepared(
            "UPDATE unified_library_build SET phase = 'published', activeSlot = NULL, afterGameId = ?, " +
                "buildRevision = 2, outputRevision = ?, gameCount = ?, localCount = ?, " +
                "providerOnlyCount = 0, providerKindCount = 0 WHERE indexId = ?"
        ) { st ->
            if (lastUnifiedGameId == null) st.bindNull(1) else st.bindText(1, lastUnifiedGameId)
            st.bindLong(2, unifiedClockBeforePublish + 2L)
            st.bindLong(3, unifiedLocalCount)
            st.bindLong(4, unifiedLocalCount)
            st.bindText(5, indexId)
            st.step()
        }
        if (priorUnifiedHead == null) {
            db.usePrepared(
                "INSERT INTO unified_library_head(scopeKind, indexId, revision) VALUES ('unified_library', ?, ?)"
            ) { st ->
                st.bindText(1, indexId)
                st.bindLong(2, nextUnifiedHeadRev)
                st.step()
            }
        } else {
            db.usePrepared(
                "UPDATE unified_library_head SET indexId = ?, revision = ? WHERE scopeKind = 'unified_library'"
            ) { st ->
                st.bindText(1, indexId)
                st.bindLong(2, nextUnifiedHeadRev)
                st.step()
            }
        }
    }

    /** Ensures exotic multi-byte UTF-8 filenames stay within 4,096 UTF-8 bytes without throwing. */
    fun boundUtf8Title(name: String?): String? {
        if (name == null) return null
        val maxBytes = 4_096
        val bytes = name.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return name
        // bytes[maxBytes] is the first excluded byte. Back up only if it splits a code point.
        var end = maxBytes
        while ((bytes[end].toInt() and 0xc0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    suspend fun queryLong(db: PooledConnection, sql: String, arg: String): Long =
        db.usePrepared(sql) { st ->
            st.bindText(1, arg)
            if (st.step()) st.getLong(0) else 0L
        }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}
