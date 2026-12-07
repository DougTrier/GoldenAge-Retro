/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.room.PooledConnection
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/** Telemetry captured for each Project Warp Speed partitioned scan. */
internal data class WarpScanMetrics(
    val totalMs: Long,
    val walkMs: Long,
    val classifyMs: Long,
    val publishMs: Long,
    val dirtyPartitions: Int,
    val unchangedPartitions: Int,
    val removedPartitions: Int,
    val childQueries: Int,
    val eagerFileOpens: Int,
    val targeted: Boolean,
)

/** Result of one Project Warp Speed partitioned scan run. */
internal data class WarpScanOutcome(
    val status: LibraryScanStatus,
    val metrics: WarpScanMetrics,
)

/**
 * Dynamic Per-Platform Partitioned SQLite WAL Scanner & Bulk Publisher (Project Warp Speed).
 *
 * Replaces the slow 5-stage per-row staging/preparation/7-phase publication loop with:
 *  1. Parallel per-platform SAF walking via [PartitionedFolderWalker] (1 partition per top-level
 *     folder + `"__root__"` for loose files; new platforms are auto-detected dynamically).
 *  2. In-memory per-partition classification via [PartitionClassifier] (exact manual mappings,
 *     non-game filtering, scoped `.cue`/`.m3u`/`.gdi` descriptor suppression, and deferred
 *     unambiguous cartridge header reads).
 *  3. One atomic bulk SQLite WAL transaction ([DurableStore.bulkScanTransaction]) that persists
 *     only changed partitions and materializes the exact `library_projection_*` + `library_browse_*`
 *     heads expected by all 25 existing readers (`LibraryBrowseReader`, Search, Launch, Collections,
 *     Favorites, Unified Library, Needs Review), copying unchanged partition rows and ICU sort keys
 *     in pure SQL.
 */
internal class PartitionedLibraryScanner(
    private val store: DurableStore,
    private val grants: PersistedSafGrants,
    private val reader: SafChildReader,
    private val bytesReader: PartitionBytesReader?,
    private val localeTag: String = Locale.getDefault().toLanguageTag(),
    private val parallelWorkers: Int = PartitionedFolderWalker.DEFAULT_PARALLEL_WORKERS,
    private val deferUnambiguousHeaders: Boolean = true,
    private val leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE,
) {
    private val walker = PartitionedFolderWalker(grants, reader, parallelWorkers)
    private val stopped = AtomicBoolean(false)
    private val activeSignals = CopyOnWriteArrayList<CancellationSignal>()

    fun stop() {
        stopped.set(true)
        for (sig in activeSignals) {
            try {
                sig.cancel()
            } catch (_: Exception) {
            }
        }
    }

    /** Full or incremental global scan across all registered library roots. */
    suspend fun scanAll(
        fresh: Boolean = false,
        fastMtimeSkip: Boolean = false,
    ): WarpScanOutcome = runScan(
        fresh = fresh,
        targetPlatformId = null,
        targetRootPartitions = null,
        fastMtimeSkip = fastMtimeSkip,
    )

    /**
     * Dedicated single-platform rescan ("Rescan NES", "Rescan PS1", etc.).
     * Walks and updates ONLY partitions belonging to [platformId] (plus `"__root__"` if loose files
     * exist for that platform), leaving every other platform untouched with zero SAF calls.
     */
    suspend fun scanPlatform(platformId: String): WarpScanOutcome = runScan(
        fresh = false,
        targetPlatformId = platformId,
        targetRootPartitions = null,
        fastMtimeSkip = false,
    )

    /** Targeted rescan of specific partition keys within one root. */
    suspend fun scanPartitions(rootId: String, partitionKeys: Set<String>): WarpScanOutcome = runScan(
        fresh = false,
        targetPlatformId = null,
        targetRootPartitions = mapOf(rootId to partitionKeys),
        fastMtimeSkip = false,
    )

    private suspend fun runScan(
        fresh: Boolean,
        targetPlatformId: String?,
        targetRootPartitions: Map<String, Set<String>>?,
        fastMtimeSkip: Boolean,
    ): WarpScanOutcome {
        stopped.set(false)
        activeSignals.clear()
        val totalStart = SystemClock.elapsedRealtime()
        val targeted = targetPlatformId != null || targetRootPartitions != null
        val activeActionId = UUID.randomUUID().toString()
        var activeActionClaimed = false
        var activeActionFinalized = false

        try {
            // Phase 1: Snapshot registered roots, platforms, manual mappings, checklist scope, existing partitions,
            // and claim active scan_action slot so LibraryClear safely sees ScanActive during Phases 1-3.
            val pre = store.assetTransaction { meta ->
                loadPreScanState(
                    db = this,
                    meta = meta,
                    localeTag = localeTag,
                    targetPlatformId = targetPlatformId,
                    targetRootPartitions = targetRootPartitions,
                    claimActionId = activeActionId,
                )
            }
            activeActionClaimed = pre.claimedActiveSlot
            if (stopped.get()) return stoppedOutcome(totalStart, targeted)
            if (pre.roots.isEmpty()) {
                return WarpScanOutcome(
                    LibraryScanStatus.NoAvailableFolders,
                    WarpScanMetrics(SystemClock.elapsedRealtime() - totalStart, 0, 0, 0, 0, 0, 0, 0, 0, targeted),
                )
            }

            // If targeting a specific platform that has no known partitions yet, fall back to a global walk
            // so a newly dropped folder for that platform is still discovered automatically.
            val effectiveTargets: Map<String, Set<String>>? = when {
                targetRootPartitions != null -> targetRootPartitions
                targetPlatformId != null -> pre.platformTargets.takeIf { it.isNotEmpty() }
                else -> null
            }

            // Force rebuild if fresh was requested, published library was cleared, or any evidence/registry/checklist
            // changed since the prior published projection (manual mappings, Needs Review, root removal, checklist).
            val effectiveFresh = fresh || pre.upToDateCounts == null || pre.stateInvalidated

            // Phase 2: Parallel multi-root & per-platform SAF walk sharing one global permit pool
            val walkStart = SystemClock.elapsedRealtime()
            val sharedPermits = Semaphore(parallelWorkers.coerceAtLeast(1))
            val rawWalks = coroutineScope {
                pre.roots.map { root ->
                    async(Dispatchers.IO) {
                        if (stopped.get()) return@async PartitionRootWalkOutcome.Stopped
                        val existingForRoot = pre.existingPartitions[root.rootId].orEmpty()
                        val rootTargets = effectiveTargets?.let { map ->
                            val keys = map[root.rootId]
                            if (keys.isNullOrEmpty()) {
                                return@async PartitionRootWalkOutcome.Complete(
                                    root = root,
                                    resolvedRootDisplayName = root.rootDisplayName,
                                    dirtyPartitions = emptyList(),
                                    unchangedPartitionKeys = existingForRoot.keys,
                                    removedPartitionKeys = emptySet(),
                                    childQueries = 0,
                                    targeted = true,
                                )
                            }
                            keys
                        }
                        val rootMappings = pre.manualMappingsByRoot[root.rootId]
                        val protectedDirs = rootMappings?.mappedDocumentIds.orEmpty()
                        val mappingsDigest = rootMappings?.digest ?: ""
                        val includedTop = pre.includedByRoot[root.rootId]
                        val sig = CancellationSignal()
                        activeSignals.add(sig)
                        if (stopped.get()) {
                            sig.cancel()
                            return@async PartitionRootWalkOutcome.Stopped
                        }
                        try {
                            walker.walkRoot(
                                root = root,
                                existingPartitions = existingForRoot,
                                fresh = effectiveFresh,
                                targetPartitionKeys = rootTargets,
                                includedTopDocIds = includedTop,
                                fastMtimeSkip = fastMtimeSkip,
                                sharedPermits = sharedPermits,
                                protectedDirDocIds = protectedDirs,
                                manualMappingsDigest = mappingsDigest,
                                externalSignal = sig,
                                isStopped = stopped::get,
                            )
                        } finally {
                            activeSignals.remove(sig)
                        }
                    }
                }.awaitAll()
            }
            val rootWalks = ArrayList<PartitionRootWalkOutcome>(rawWalks.size)
            for (outcome in rawWalks) {
                when (outcome) {
                    is PartitionRootWalkOutcome.EntryUnavailable -> {
                        return WarpScanOutcome(
                            LibraryScanStatus.EntryUnavailable(outcome.entryLabel),
                            WarpScanMetrics(
                                SystemClock.elapsedRealtime() - totalStart,
                                SystemClock.elapsedRealtime() - walkStart,
                                0, 0, 0, 0, 0, 0, 0, targeted,
                            ),
                        )
                    }
                    PartitionRootWalkOutcome.Stopped -> return stoppedOutcome(totalStart, targeted)
                    else -> rootWalks += outcome
                }
            }
            val walkMs = SystemClock.elapsedRealtime() - walkStart

            val completedRoots = rootWalks.filterIsInstance<PartitionRootWalkOutcome.Complete>()
            val unavailableRoots = rootWalks.filter { it !is PartitionRootWalkOutcome.Complete }
            if (completedRoots.isEmpty()) {
                val status = if (rootWalks.all { it is PartitionRootWalkOutcome.AccessUnavailable }) {
                    LibraryScanStatus.AccessUnavailable
                } else {
                    LibraryScanStatus.WaitingForProvider
                }
                return WarpScanOutcome(
                    status,
                    WarpScanMetrics(SystemClock.elapsedRealtime() - totalStart, walkMs, 0, 0, 0, 0, 0, 0, 0, targeted),
                )
            }

            val totalQueries = completedRoots.sumOf { it.childQueries }
            val totalDirty = completedRoots.sumOf { it.dirtyPartitions.size }
            val totalUnchanged = completedRoots.sumOf { it.unchangedPartitionKeys.size }
            val totalRemoved = completedRoots.sumOf { it.removedPartitionKeys.size }

            // Fast UpToDate short-circuit: 0 dirty/new/removed partitions + existing matching published browse head
            // AND zero manual-mapping/registry/checklist changes!
            if (!effectiveFresh && unavailableRoots.isEmpty() && totalDirty == 0 && totalRemoved == 0) {
                val counts = requireNotNull(pre.upToDateCounts)
                val metrics = WarpScanMetrics(
                    totalMs = SystemClock.elapsedRealtime() - totalStart,
                    walkMs = walkMs,
                    classifyMs = 0L,
                    publishMs = 0L,
                    dirtyPartitions = 0,
                    unchangedPartitions = totalUnchanged,
                    removedPartitions = 0,
                    childQueries = totalQueries,
                    eagerFileOpens = 0,
                    targeted = targeted,
                )
                logMetrics("up_to_date", metrics)
                return WarpScanOutcome(
                    LibraryScanStatus.UpToDate(
                        gameCount = counts.gameCount,
                        unavailableCount = counts.unavailableCount,
                        reviewCount = counts.reviewCount,
                    ),
                    metrics,
                )
            }

            // Phase 3: Parallel per-partition in-memory classification + scoped descriptor resolution
            val classifyStart = SystemClock.elapsedRealtime()
            val classifiedByRoot = try {
                coroutineScope {
                    completedRoots.map { complete ->
                        val mappings = pre.manualMappingsByRoot[complete.root.rootId]
                            ?: PartitionManualMappingIndex.EMPTY
                        val classifiedPartitions = complete.dirtyPartitions.map { walked ->
                            async(Dispatchers.Default) {
                                PartitionClassifier.classify(
                                    root = complete.root,
                                    walked = walked,
                                    registeredPlatforms = pre.registeredPlatforms,
                                    manualMappings = mappings,
                                    bytesReader = bytesReader,
                                    deferUnambiguousHeaders = deferUnambiguousHeaders,
                                    isStopped = stopped::get,
                                )
                            }
                        }.awaitAll()
                        RootPublishInput(
                            complete = complete,
                            classifiedPartitions = classifiedPartitions,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                if (stopped.get()) return stoppedOutcome(totalStart, targeted)
                throw cancelled
            }
            val classifyMs = SystemClock.elapsedRealtime() - classifyStart
            val totalOpens = classifiedByRoot.sumOf { r -> r.classifiedPartitions.sumOf { it.eagerFileOpens } }

            if (stopped.get()) return stoppedOutcome(totalStart, targeted)

            // Phase 4: Single atomic bulk SQLite WAL commit (NORMAL -> COMMIT -> FULL + PASSIVE checkpoint)
            val publishStart = SystemClock.elapsedRealtime()
            val unavailableRootIds = unavailableRoots.mapNotNull {
                when (it) {
                    is PartitionRootWalkOutcome.AccessUnavailable -> it.root.rootId
                    is PartitionRootWalkOutcome.ProviderUnavailable -> it.root.rootId
                    else -> null
                }
            }.toSet()
            val titles = LibraryBrowseTitles(localeTag)
            val commitOutcome = store.bulkScanTransaction { meta ->
                if (meta.generation != pre.storeGeneration) {
                    return@bulkScanTransaction null
                }
                commitAndPublish(
                    db = this,
                    meta = meta,
                    claimedActionId = activeActionId,
                    allRoots = pre.roots,
                    priorGenByRootId = pre.priorGenByRootId,
                    completedInputs = classifiedByRoot,
                    unavailableRootIds = unavailableRootIds,
                    titles = titles,
                )
            }
            if (commitOutcome == null) {
                return WarpScanOutcome(
                    LibraryScanStatus.StoreChanged,
                    WarpScanMetrics(
                        SystemClock.elapsedRealtime() - totalStart,
                        walkMs, classifyMs, 0, totalDirty, totalUnchanged, totalRemoved,
                        totalQueries, totalOpens, targeted,
                    ),
                )
            }
            activeActionFinalized = true
            // If external game providers (Steam/Moonlight/Android apps) exist, refresh the merged unified index too.
            if (commitOutcome.needsProviderUnifiedRebuild) {
                var unifiedRes = UnifiedLibraryPublicationProgress.leavingOut(store, localeTag, leftOut).publish()
                if (unifiedRes is UnifiedLibraryPublication.RestartRequired) {
                    unifiedRes = UnifiedLibraryPublicationProgress.leavingOut(store, localeTag, leftOut)
                        .publish(UnifiedLibraryRestart(unifiedRes.activeId, unifiedRes.revision))
                }
            }
            val publishMs = SystemClock.elapsedRealtime() - publishStart

            val metrics = WarpScanMetrics(
                totalMs = SystemClock.elapsedRealtime() - totalStart,
                walkMs = walkMs,
                classifyMs = classifyMs,
                publishMs = publishMs,
                dirtyPartitions = totalDirty,
                unchangedPartitions = totalUnchanged,
                removedPartitions = totalRemoved,
                childQueries = totalQueries,
                eagerFileOpens = totalOpens,
                targeted = targeted,
            )
            logMetrics("published", metrics)
            return WarpScanOutcome(
                status = commitOutcome.published,
                metrics = metrics,
            )
        } finally {
            activeSignals.clear()
            if (activeActionClaimed && !activeActionFinalized) {
                withContext(NonCancellable) {
                    try {
                        store.assetTransaction {
                            usePrepared(
                                "UPDATE scan_action SET phase = ?, activeSlot = NULL, " +
                                    "actionRevision = actionRevision + 1 WHERE actionId = ? AND activeSlot IS NOT NULL"
                            ) { st ->
                                st.bindText(1, if (stopped.get()) "stopped" else "abandoned")
                                st.bindText(2, activeActionId)
                                st.step()
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun logMetrics(outcome: String, m: WarpScanMetrics) {
        try {
            Log.i(
                "GoldenageScan",
                "warp=$outcome totalMs=${m.totalMs} walkMs=${m.walkMs} classifyMs=${m.classifyMs} " +
                    "publishMs=${m.publishMs} dirty=${m.dirtyPartitions} unchanged=${m.unchangedPartitions} " +
                    "removed=${m.removedPartitions} queries=${m.childQueries} opens=${m.eagerFileOpens} " +
                    "targeted=${m.targeted}",
            )
        } catch (_: RuntimeException) {
            // Unit tests without Android Log mock
        }
    }

    private fun stoppedOutcome(totalStart: Long, targeted: Boolean) = WarpScanOutcome(
        LibraryScanStatus.Stopped,
        WarpScanMetrics(SystemClock.elapsedRealtime() - totalStart, 0, 0, 0, 0, 0, 0, 0, 0, targeted),
    )

    private data class UpToDateCounts(
        val gameCount: Long,
        val unavailableCount: Long,
        val reviewCount: Long,
    )

    private data class PreScanState(
        val storeGeneration: String,
        val claimedActiveSlot: Boolean,
        val roots: List<PartitionRootSpec>,
        val priorGenByRootId: Map<String, String>,
        val includedByRoot: Map<String, Set<String>>,
        val registeredPlatforms: Set<String>,
        val existingPartitions: Map<String, Map<String, ScanPlatformPartitionRow>>,
        val manualMappingsByRoot: Map<String, PartitionManualMappingIndex>,
        val platformTargets: Map<String, Set<String>>,
        val upToDateCounts: UpToDateCounts?,
        val stateInvalidated: Boolean,
    )

    private data class RootPublishInput(
        val complete: PartitionRootWalkOutcome.Complete,
        val classifiedPartitions: List<ClassifiedPartition>,
    )

    private suspend fun loadPreScanState(
        db: PooledConnection,
        meta: StoreMeta,
        localeTag: String,
        targetPlatformId: String?,
        targetRootPartitions: Map<String, Set<String>>?,
        claimActionId: String,
    ): PreScanState {
        // 1. Load registered available roots with persisted grants + prior generation IDs & root display labels
        val priorGenByRootId = HashMap<String, String>()
        val rootLabels = HashMap<String, String>()
        db.usePrepared(
            "SELECT r.rootId, r.generationId, l.displayName FROM scan_publication_receipt r " +
                "LEFT JOIN scan_root_label l ON l.generationId = r.generationId"
        ) { st ->
            while (st.step()) {
                val rid = st.getText(0)
                priorGenByRootId[rid] = st.getText(1)
                if (!st.isNull(2)) rootLabels[rid] = st.getText(2)
            }
        }
        val roots = mutableListOf<PartitionRootSpec>()
        db.usePrepared(
            "SELECT r.rootId, r.grantUri, r.androidProfile, r.providerAuthority, r.treeDocumentId, " +
                "r.availabilityRevision " +
                "FROM library_root r " +
                "WHERE r.grantUri IS NOT NULL AND r.androidProfile IS NOT NULL AND r.providerAuthority IS NOT NULL " +
                "AND r.treeDocumentId IS NOT NULL AND r.availability = 'available' " +
                "ORDER BY r.rootId"
        ) { st ->
            while (st.step()) {
                val rootId = st.getText(0)
                val grantUri = try { Uri.parse(st.getText(1)) } catch (_: Exception) { continue }
                roots += PartitionRootSpec(
                    rootId = rootId,
                    grantUri = grantUri,
                    androidProfile = st.getText(2),
                    providerAuthority = st.getText(3),
                    treeDocumentId = st.getText(4),
                    rootDisplayName = rootLabels[rootId],
                    availabilityRevision = st.getLong(5),
                )
            }
        }

        val currentRegistryRevision = db.usePrepared("SELECT revision FROM library_root_registry WHERE id = 1") { st ->
            if (st.step()) st.getLong(0) else 0L
        }

        var claimed = false
        if (roots.isNotEmpty()) {
            db.usePrepared(
                "UPDATE scan_action SET phase = 'abandoned', activeSlot = NULL, " +
                    "actionRevision = actionRevision + 1 WHERE activeSlot IS NOT NULL"
            ) { it.step() }
            db.usePrepared(
                "INSERT INTO scan_action(actionId, registryRevision, phase, afterRootId, actionRevision, activeSlot) " +
                    "VALUES (?, ?, 'running', NULL, 1, 1)"
            ) { st ->
                st.bindText(1, claimActionId)
                st.bindLong(2, currentRegistryRevision)
                st.step()
            }
            claimed = true
        }

        // 1b. Load Folder Checklist ticks (library_root_include)
        val includedByRoot = HashMap<String, MutableSet<String>>()
        db.usePrepared("SELECT rootId, documentId FROM library_root_include") { st ->
            while (st.step()) {
                includedByRoot.getOrPut(st.getText(0)) { LinkedHashSet() }.add(st.getText(1))
            }
        }

        // 2. Ensure shipped platform registry is installed, then read registered platforms
        val platforms = HashSet<String>()
        db.usePrepared("SELECT platformId FROM platform") { st ->
            while (st.step()) platforms += st.getText(0)
        }
        if (platforms.size < PlatformRegistry.PLATFORM_IDS.size) {
            PlatformRegistry.install(db)
            platforms.clear()
            db.usePrepared("SELECT platformId FROM platform") { st ->
                while (st.step()) platforms += st.getText(0)
            }
        }

        // 3. Existing partitions per root
        val existing = HashMap<String, MutableMap<String, ScanPlatformPartitionRow>>()
        db.usePrepared(
            "SELECT rootId, partitionKey, folderDocumentId, folderDisplayName, detectedPlatformId, " +
                "folderMtimeMillis, fileCount, fingerprint, descriptorCount, rulesVersion, status, lastScannedMillis " +
                "FROM scan_platform_partition"
        ) { st ->
            while (st.step()) {
                val row = ScanPlatformPartitionRow(
                    rootId = st.getText(0),
                    partitionKey = st.getText(1),
                    folderDocumentId = st.getText(2),
                    folderDisplayName = st.getText(3),
                    detectedPlatformId = if (st.isNull(4)) null else st.getText(4),
                    folderMtimeMillis = st.getLong(5),
                    fileCount = st.getLong(6),
                    fingerprint = st.getText(7),
                    descriptorCount = st.getLong(8),
                    rulesVersion = st.getLong(9),
                    status = st.getText(10),
                    lastScannedMillis = st.getLong(11),
                )
                existing.getOrPut(row.rootId) { LinkedHashMap() }[row.partitionKey] = row
            }
        }

        // 4. Active manual mappings per root (latest revision per mappingId where cleared = 0)
        val mappingsByRoot = HashMap<String, MutableList<ActiveManualMapping>>()
        db.usePrepared(
            "SELECT m.sourceRootId, m.mappingId, r.mappingRevision, m.scopeKind, m.ancestorDocumentId, " +
            "m.extension, r.selectedPlatformId " +
                "FROM manual_mapping m " +
                "JOIN manual_mapping_revision r ON r.mappingId = m.mappingId " +
                "WHERE r.mappingRevision = (SELECT MAX(r2.mappingRevision) FROM manual_mapping_revision r2 WHERE " +
                "r2.mappingId = m.mappingId) " +
                "AND r.cleared = 0 AND r.selectedPlatformId IS NOT NULL"
        ) { st ->
            while (st.step()) {
                val rootId = st.getText(0)
                mappingsByRoot.getOrPut(rootId) { mutableListOf() }.add(
                    ActiveManualMapping(
                        mappingId = st.getText(1),
                        mappingRevision = st.getLong(2),
                        scopeKind = st.getText(3),
                        ancestorDocumentId = if (st.isNull(4)) null else st.getText(4),
                        extension = if (st.isNull(5)) null else st.getText(5),
                        selectedPlatformId = st.getText(6),
                    )
                )
            }
        }

        // 5. Resolve targeted platform -> partition keys (checks detectedPlatformId AND actual games in partition)
        val platformTargets = HashMap<String, MutableSet<String>>()
        if (targetPlatformId != null && targetRootPartitions == null) {
            for ((rootId, parts) in existing) {
                for ((key, row) in parts) {
                    if (row.detectedPlatformId == targetPlatformId) {
                        platformTargets.getOrPut(rootId) { LinkedHashSet() }.add(key)
                    }
                }
            }
            db.usePrepared(
                "SELECT DISTINCT rootId, partitionKey FROM scan_partition_game WHERE platformId = ?"
            ) { st ->
                st.bindText(1, targetPlatformId)
                while (st.step()) {
                    platformTargets.getOrPut(st.getText(0)) { LinkedHashSet() }.add(st.getText(1))
                }
            }
        }

        // 6. Check if an up-to-date published head already exists for this exact store generation, locale,
        // manual-mapping evidence revision, root registry revision, and folder checklist ticks
        val upToDate = readExistingUpToDateCounts(
            db = db,
            ownerGeneration = meta.generation,
            localeTag = localeTag,
        )
        var stateInvalidated = false
        if (upToDate != null) {
            val priorRegistryRev = db.usePrepared(
                "SELECT p.registryRevision " +
                    "FROM library_projection_head h " +
                    "JOIN library_projection_build p ON p.buildId = h.buildId " +
                    "WHERE h.sourceKind = 'local_library'"
            ) { st -> if (st.step()) st.getLong(0) else null }
            if (priorRegistryRev == null || priorRegistryRev != currentRegistryRevision) {
                stateInvalidated = true
            } else {
                for (root in roots) {
                    val currentInc = includedByRoot[root.rootId]
                    val priorGen = priorGenByRootId[root.rootId]
                    val priorInc = if (priorGen != null) LibraryFolderScopeQueries.frozen(db, priorGen) else null
                    if (currentInc != priorInc) {
                        stateInvalidated = true
                        break
                    }
                }
            }
        }

        return PreScanState(
            storeGeneration = meta.generation,
            claimedActiveSlot = claimed,
            roots = roots,
            priorGenByRootId = priorGenByRootId,
            includedByRoot = includedByRoot,
            registeredPlatforms = platforms,
            existingPartitions = existing,
            manualMappingsByRoot = mappingsByRoot.mapValues { PartitionManualMappingIndex(it.value) },
            platformTargets = platformTargets,
            upToDateCounts = upToDate,
            stateInvalidated = stateInvalidated,
        )
    }

    private suspend fun readExistingUpToDateCounts(
        db: PooledConnection,
        ownerGeneration: String,
        localeTag: String,
    ): UpToDateCounts? {
        val titles = LibraryBrowseTitles(localeTag)
        val browseBuildId = db.usePrepared(
            "SELECT b.browseId, b.sourceBuildId, b.visibleCount, b.unavailableCount " +
                "FROM library_browse_head h " +
                "JOIN library_browse_build b ON b.browseId = h.browseId " +
                "WHERE h.scopeKind = 'local_library' AND b.phase = 'published' AND b.ownerGeneration = ? " +
                "AND b.localeTag = ? AND b.sortVersion = ? AND b.normalizerVersion = ?"
        ) { st ->
            st.bindText(1, ownerGeneration)
            st.bindText(2, titles.locale.toLanguageTag())
            st.bindText(3, titles.sortVersion)
            st.bindLong(4, titles.normalizerVersion)
            if (st.step()) Triple(st.getText(1), st.getLong(2), st.getLong(3)) else null
        } ?: return null

        val (sourceBuildId, visibleCount, unavailableCount) = browseBuildId
        val reviewCount = LibraryProjectionCounts.needsReview(db, sourceBuildId)
        return UpToDateCounts(visibleCount, unavailableCount, reviewCount)
    }

    private data class CommitOutcome(
        val published: LibraryScanStatus.Published,
        val needsProviderUnifiedRebuild: Boolean,
    )

    private suspend fun commitAndPublish(
        db: PooledConnection,
        meta: StoreMeta,
        claimedActionId: String,
        allRoots: List<PartitionRootSpec>,
        priorGenByRootId: Map<String, String>,
        completedInputs: List<RootPublishInput>,
        unavailableRootIds: Set<String>,
        titles: LibraryBrowseTitles,
    ): CommitOutcome {
        val nowMillis = System.currentTimeMillis()
        val arrivalEpoch = maxOf(1L, ProjectionEvidenceEpoch.current(db) ?: 1L)

        // 1. Update scan_platform_partition + scan_partition_game + scan_partition_descriptor_edge for ONLY
        // dirty/removed partitions
        for (input in completedInputs) {
            val root = input.complete.root
            // Delete removed partitions (ON DELETE CASCADE removes their games & descriptor edges)
            for (removedKey in input.complete.removedPartitionKeys) {
                db.usePrepared("DELETE FROM scan_platform_partition WHERE rootId = ? AND partitionKey = ?") { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, removedKey)
                    st.step()
                }
            }
            if (input.classifiedPartitions.isEmpty()) continue

            // Preload existing stable gameId bindings for this (androidProfile, providerAuthority) in ONE SQL pass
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
                // Upsert partition header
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
                    st.bindLong(10, PartitionedFolderWalker.PARTITION_ENGINE_RULES_VERSION)
                    st.bindText(11, "ready")
                    st.bindLong(12, nowMillis)
                    st.step()
                }

                // Clear old rows for ONLY this dirty partition
                db.usePrepared("DELETE FROM scan_partition_game WHERE rootId = ? AND partitionKey = ?") { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, w.partitionKey)
                    st.step()
                }
                db.usePrepared(
                    "DELETE FROM scan_partition_descriptor_edge WHERE rootId = ? AND partitionKey = ?"
                ) { st ->
                    st.bindText(1, root.rootId)
                    st.bindText(2, w.partitionKey)
                    st.step()
                }

                // Bind new stable gameIds and batch-insert classified rows for this partition
                val newBindings = mutableListOf<Triple<String, ByteArray, Pair<String, String>>>()
                val partitionGameRows = ArrayList<Pair<String, ClassifiedPartitionFile>>(classified.games.size)
                for (g in classified.games) {
                    val f = g.file
                    val gameId = existingGameIds[f.documentId] ?: run {
                        val freshId = UUID.randomUUID().toString()
                        val originBytes = "warp-v1\n${root.rootId}\n${f.documentId}".toByteArray(Charsets.UTF_8)
                        val originDigest = sha256Hex(originBytes)
                        newBindings += Triple(freshId, originBytes, f.documentId to originDigest)
                        existingGameIds[f.documentId] = freshId
                        freshId
                    }
                    partitionGameRows += gameId to g
                }

                // Multi-row batch INSERT into game_identity, game_library_arrival, local_library_source_identity
                for (chunk in newBindings.chunked(400)) {
                    val giPlaceholders = chunk.joinToString(",") { "(?,'local_library',NULL,1,0)" }
                    db.usePrepared(
                        "INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) " +
                            "VALUES $giPlaceholders"
                    ) { st ->
                        chunk.forEachIndexed { idx, (gid, _, _) -> st.bindText(idx + 1, gid) }
                        st.step()
                    }
                    val arrPlaceholders = chunk.joinToString(",") { "(?,?)" }
                    db.usePrepared(
                        "INSERT INTO game_library_arrival(gameId, firstArrivalEpoch) VALUES $arrPlaceholders"
                    ) { st ->
                        chunk.forEachIndexed { idx, (gid, _, _) ->
                            st.bindText(idx * 2 + 1, gid)
                            st.bindLong(idx * 2 + 2, arrivalEpoch)
                        }
                        st.step()
                    }
                    val srcPlaceholders = chunk.joinToString(",") { "(?,?,?,?,?,?,1)" }
                    db.usePrepared(
                        "INSERT INTO local_library_source_identity(" +
                            "androidProfile, providerAuthority, entryDocumentId, gameId, origin, originDigest, " +
                            "bindingRevision" +
                            ") VALUES $srcPlaceholders"
                    ) { st ->
                        chunk.forEachIndexed { idx, (gid, originBytes, docAndDigest) ->
                            val base = idx * 6
                            st.bindText(base + 1, root.androidProfile)
                            st.bindText(base + 2, root.providerAuthority)
                            st.bindText(base + 3, docAndDigest.first)
                            st.bindText(base + 4, gid)
                            st.bindBlob(base + 5, originBytes)
                            st.bindText(base + 6, docAndDigest.second)
                        }
                        st.step()
                    }
                }

                // Multi-row batch INSERT into scan_partition_game (100 rows * 20 cols = 2,000 params)
                for (chunk in partitionGameRows.chunked(100)) {
                    val placeholders = chunk.joinToString(",") { "(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)" }
                    db.usePrepared(
                        "INSERT INTO scan_partition_game(" +
                            "rootId, partitionKey, documentId, parentDocumentId, gameId, displayName, mimeType, " +
                            "sizeBytes, lastModifiedMillis, flags, platformId, classification, disposition, reason, " +
                            "mappingId, mappingRevision, suppressedByDocumentId, headerState, headerPlatformId, " +
                            "headerTitle" +
                            ") VALUES $placeholders"
                    ) { st ->
                        chunk.forEachIndexed { idx, (gameId, g) ->
                            val f = g.file
                            val b = idx * 20
                            st.bindText(b + 1, root.rootId)
                            st.bindText(b + 2, w.partitionKey)
                            st.bindText(b + 3, f.documentId)
                            if (f.parentDocumentId == null) st.bindNull(b + 4)
                            else st.bindText(b + 4, f.parentDocumentId)
                            st.bindText(b + 5, gameId)
                            st.bindText(b + 6, f.displayName)
                            if (f.mimeType == null) st.bindNull(b + 7) else st.bindText(b + 7, f.mimeType)
                            st.bindLong(b + 8, f.sizeBytes)
                            st.bindLong(b + 9, f.lastModifiedMillis)
                            st.bindLong(b + 10, f.flags)
                            if (g.platformId == null) st.bindNull(b + 11) else st.bindText(b + 11, g.platformId)
                            st.bindText(b + 12, g.classification)
                            st.bindText(b + 13, g.disposition)
                            if (g.reason == null) st.bindNull(b + 14) else st.bindText(b + 14, g.reason)
                            if (g.mappingId == null) st.bindNull(b + 15) else st.bindText(b + 15, g.mappingId)
                            if (g.mappingRevision == null) st.bindNull(b + 16)
                            else st.bindLong(b + 16, g.mappingRevision)
                            if (g.suppressedByDocumentId == null) st.bindNull(b + 17)
                            else st.bindText(b + 17, g.suppressedByDocumentId)
                            st.bindText(b + 18, g.headerState)
                            if (g.headerPlatformId == null) st.bindNull(b + 19)
                            else st.bindText(b + 19, g.headerPlatformId)
                            if (g.headerTitle == null) st.bindNull(b + 20) else st.bindText(b + 20, g.headerTitle)
                        }
                        st.step()
                    }
                }

                // Insert scoped descriptor edges for this partition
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
                PriorBrowse(
                    browseId = st.getText(0),
                    revision = st.getLong(1),
                    sameSortConfig = st.getText(2) == titles.locale.toLanguageTag() &&
                        st.getText(3) == titles.sortVersion &&
                        st.getLong(4) == titles.normalizerVersion,
                )
            } else null
        }

        // Retire any other lingering activeSlot on scan_action / library_projection_build / library_browse_build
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

        val registryRevision = db.usePrepared("SELECT revision FROM library_root_registry WHERE id = 1") { st ->
            if (st.step()) st.getLong(0) else 0L
        }
        val nextScanSequence = maxOf(
            1L,
            db.usePrepared("SELECT nextSequence FROM scan_admission_meta WHERE id = 1") { st ->
            if (st.step()) st.getLong(0) else 1L
        })
        val completeScope = unavailableRootIds.isEmpty()

        val actionId = claimedActionId
        val prepAttemptId = UUID.randomUUID().toString()
        val buildId = UUID.randomUUID().toString()
        val priorBuildId = priorProjectionHead?.first
        val priorHeadRevision = priorProjectionHead?.second ?: 0L
        val nextProjectionHeadRevision = priorHeadRevision + 1L

        // Finalize our claimed scan_action row (or insert if somehow absent)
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

        // Insert scan_generation + scan_observation + scan_action_root + scan_publication_receipt per available root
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

            val rootInput = completedByRootId[root.rootId]
            val resolvedName = rootInput?.complete?.resolvedRootDisplayName ?: root.rootDisplayName
            val rootLabel = resolvedName?.takeIf { it.isNotEmpty() && it.length <= ScanRootLabels.MAX_LENGTH }
            if (rootLabel != null) {
                ScanRootLabels.record(db, genId, rootLabel)
            }

            // Preserve nested directory hierarchy in scan_observation so LibraryFolderScopeQueries.UNTICKED_GAMES,
            // NeedsReviewService.folderNames(), and NeedsReviewService.ancestors() resolve at every depth.
            val priorGen = priorGenByRootId[root.rootId]
            if (priorGen != null) {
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
            }
            val dirtyDirs = rootInput?.classifiedPartitions
                ?.flatMap { it.walked.directories }
                ?.filter { it.documentId != root.treeDocumentId }
                .orEmpty()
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

            // Pure SQL bulk copy of all partition games for this root into scan_observation (< 10 ms for 5,000 rows!)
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

        // Read ProjectionEvidenceEpoch AFTER all scan_publication_receipt & local_library_source_identity writes
        // so subsequent unchanged rescans observe an exact match on sourceEvidenceRevision.
        val sourceEvidenceRevision = ProjectionEvidenceEpoch.current(db) ?: 0L

        // Insert provisional library_projection_build (activeSlot = 1, phase = 'counts')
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

        // Insert library_projection_root + bulk pure-SQL library_projection_input + library_projection_entry +
        // library_projection_selection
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

            // Bulk SQL: scan_partition_game -> library_projection_input (excluding suppressed disc tracks owned by
            // Warp Speed partitions)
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

            // Bulk SQL: scan_partition_game -> library_projection_entry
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

        // Bulk SQL: current entries -> library_projection_selection
        db.usePrepared(
            "INSERT INTO library_projection_selection(" +
                "buildId, gameId, originBuildId, mode, reason, unavailable, pending, afterNeighborId" +
                ") SELECT buildId, gameId, buildId, 'current', NULL, 0, 0, NULL " +
                "FROM library_projection_entry WHERE buildId = ?"
        ) { st ->
            st.bindText(1, buildId)
            st.step()
        }

        // Retain prior entries for any unavailable root (SD card ejected -> unavailable=1, mode='retained')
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

        // Compute exact projection totals in ONE SQL query
        val inputCount = queryLong(db, "SELECT COUNT(*) FROM library_projection_input WHERE buildId = ?", buildId)
        val entryCount = queryLong(db, "SELECT COUNT(*) FROM library_projection_selection WHERE buildId = ?", buildId)
        val coverageCount = 0L

        // Bulk SQL: library_projection_count ('all', 'review', and one 'platform' row per platformId)
        val visibleAll = db.usePrepared(
            "SELECT COUNT(*), COALESCE(SUM(CASE WHEN s.unavailable = 1 THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN e.platformId IS NULL THEN 1 ELSE 0 END), 0), " +
                "COALESCE(SUM(CASE WHEN e.disposition = 'review' OR s.mode != 'current' THEN 1 ELSE 0 END), 0) " +
                "FROM library_projection_selection s " +
                "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId " +
                "WHERE s.buildId = ? AND e.disposition NOT IN ('suppressed', 'ignored')"
        ) { st ->
            st.bindText(1, buildId)
            check(st.step())
            longArrayOf(st.getLong(0), st.getLong(1), st.getLong(2), st.getLong(3))
        }
        val visibleCount = visibleAll[0]
        val unavailableCount = visibleAll[1]
        val unclassifiedCount = visibleAll[2]
        val reviewEntryCount = visibleAll[3]

        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
            "unclassifiedCount, reviewObservationCount) " +
                "VALUES (?, 'all', '', ?, ?, ?, 0)"
        ) { st ->
            st.bindText(1, buildId)
            st.bindLong(2, visibleCount)
            st.bindLong(3, unavailableCount)
            st.bindLong(4, unclassifiedCount)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
            "unclassifiedCount, reviewObservationCount) " +
                "VALUES (?, 'review', '', 0, 0, 0, 0)"
        ) { st ->
            st.bindText(1, buildId)
            st.step()
        }
        db.usePrepared(
            "INSERT INTO library_projection_count(buildId, scopeKind, scopeId, entryCount, unavailableCount, " +
            "unclassifiedCount, reviewObservationCount) " +
                "SELECT ?, 'platform', e.platformId, COUNT(*), " +
                "COALESCE(SUM(CASE WHEN s.unavailable = 1 THEN 1 ELSE 0 END), 0), 0, 0 " +
                "FROM library_projection_selection s " +
                "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId " +
                "WHERE s.buildId = ? AND e.disposition NOT IN ('suppressed', 'ignored') AND e.platformId IS NOT NULL " +
                "GROUP BY e.platformId"
        ) { st ->
            st.bindText(1, buildId)
            st.bindText(2, buildId)
            st.step()
        }

        // Finalize library_projection_build + library_projection_head with exact clock alignment (+2: build update +
        // head upsert)
        val projClockBeforePublish = LibraryProjectionEpoch.current(db) ?: 0L
        db.usePrepared(
            "UPDATE library_projection_build SET phase = 'published', activeSlot = NULL, buildRevision = 2, " +
                "outputRevision = ?, inputCount = ?, entryCount = ?, coverageCount = ?, processedCount = ? WHERE " +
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

        // 3. Publish live library_browse_build + library_browse_entry + library_browse_choice_count +
        // library_browse_head
        val browseId = UUID.randomUUID().toString()
        val nextBrowseHeadRevision = (priorBrowseHead?.revision ?: 0L) + 1L
        val initialBrowseClock = LibraryBrowseEpoch.current(db) ?: 0L
        val userStateEpoch = LibraryGameStateEpoch.current(db) ?: 0L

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

        // Fast pure-SQL sort-key reuse for unchanged games when locale/sortVersion matches previous browse head!
        if (priorBrowseHead != null && priorBrowseHead.sameSortConfig) {
            db.usePrepared(
                "INSERT INTO library_browse_entry(" +
                    "browseId, gameId, originBuildId, sourceGenerationId, sourceDocumentId, platformId, " +
                    "classification, unavailable, displayTitle, titleOrigin, normalizedTitle, alphaGroup, " +
                    "unknownOrder, sortKey" +
                    ") SELECT ?, s.gameId, s.originBuildId, e.generationId, e.documentId, e.platformId, " +
                    "e.classification, s.unavailable, prev.displayTitle, prev.titleOrigin, prev.normalizedTitle, " +
                    "prev.alphaGroup, prev.unknownOrder, prev.sortKey " +
                    "FROM library_projection_selection s " +
                    "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId " +
                    "JOIN scan_observation o ON o.generationId = e.generationId AND o.documentId = e.documentId " +
                    "JOIN library_browse_entry prev ON prev.browseId = ? AND prev.gameId = s.gameId " +
                    "AND prev.sourceDocumentId = e.documentId AND prev.displayTitle = o.displayName " +
                    "WHERE s.buildId = ? AND e.disposition NOT IN ('suppressed', 'ignored')"
            ) { st ->
                st.bindText(1, browseId)
                st.bindText(2, priorBrowseHead.browseId)
                st.bindText(3, buildId)
                st.step()
            }
        }

        // Compute ICU sort keys ONLY for games not already copied from the prior browse head
        val pendingBrowseRows = mutableListOf<PendingBrowseRow>()
        db.usePrepared(
            "SELECT s.gameId, s.originBuildId, e.generationId, e.documentId, e.platformId, e.classification, " +
            "s.unavailable, o.displayName " +
                "FROM library_projection_selection s " +
                "JOIN library_projection_entry e ON e.buildId = s.originBuildId AND e.gameId = s.gameId " +
                "JOIN scan_observation o ON o.generationId = e.generationId AND o.documentId = e.documentId " +
                "LEFT JOIN library_browse_entry existing ON existing.browseId = ? AND existing.gameId = s.gameId " +
                "WHERE s.buildId = ? AND e.disposition NOT IN ('suppressed', 'ignored') AND existing.gameId IS NULL"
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
        // Multi-row batch INSERT into library_browse_entry (150 rows * 14 cols = 2,100 params)
        for (chunk in pendingBrowseRows.chunked(150)) {
            val placeholders = chunk.joinToString(",") { "(?,?,?,?,?,?,?,?,?,?,?,?,?,?)" }
            db.usePrepared(
                "INSERT INTO library_browse_entry(" +
                    "browseId, gameId, originBuildId, sourceGenerationId, sourceDocumentId, platformId, " +
                    "classification, unavailable, displayTitle, titleOrigin, normalizedTitle, alphaGroup, " +
                    "unknownOrder, sortKey" +
                    ") VALUES $placeholders"
            ) { st ->
                chunk.forEachIndexed { idx, row ->
                    val t = titles.source(boundUtf8Title(row.displayName))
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
            }
        }

        // Single pure-SQL GROUP BY to populate library_browse_choice_count (all + per-platform, including
        // Favorites/Hidden!)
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

        // Finalize library_browse_build + library_browse_head with exact clock alignment (+2: build update + head
        // upsert)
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

        // 4. Publish unified_library_* in pure SQL when no external provider targets exist (~10-15 ms for 5,000 games!)
        val hasProviderTargets = db.usePrepared("SELECT 1 FROM game_provider_target LIMIT 1") { it.step() }
        if (!hasProviderTargets) {
            val browseClockAfterPublish = LibraryBrowseEpoch.current(db) ?: 0L
            val membershipRevision = (LibraryMembershipEpoch.current(db) as? MembershipClock.Valid)?.revision ?: 0L
            val priorUnifiedHead = db.usePrepared(
                "SELECT indexId, revision FROM unified_library_head WHERE scopeKind = 'unified_library'"
            ) { st -> if (st.step()) st.getText(0) to st.getLong(1) else null }

            val unifiedClockBeforeAbandon = UnifiedLibraryEpoch.current(db) ?: 0L
            db.usePrepared(
                "UPDATE unified_library_build SET phase = 'abandoned', activeSlot = NULL, " +
                    "buildRevision = buildRevision + 1, outputRevision = ? WHERE activeSlot IS NOT NULL"
            ) { st ->
                st.bindLong(1, unifiedClockBeforeAbandon + 1L)
                st.step()
            }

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

        val accurateReviewCount = LibraryProjectionCounts.needsReview(db, buildId)
        return CommitOutcome(
            published = LibraryScanStatus.Published(
                completeScope = completeScope,
                gameCount = visibleCount,
                unavailableCount = unavailableCount,
                reviewCount = accurateReviewCount,
            ),
            needsProviderUnifiedRebuild = hasProviderTargets,
        )
    }

    /** Ensures exotic multi-byte UTF-8 filenames stay within 4,096 UTF-8 bytes without throwing. */
    private fun boundUtf8Title(name: String?): String? {
        if (name == null) return null
        val maxBytes = 4_096
        val bytes = name.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return name
        var end = name.length
        while (end > 0 && name.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes) {
            end = (end - 1).coerceAtLeast(0)
            if (end > 0 && Character.isHighSurrogate(name[end - 1])) end--
        }
        return name.substring(0, end)
    }

    private data class PriorBrowse(
        val browseId: String,
        val revision: Long,
        val sameSortConfig: Boolean,
    )

    private data class PendingBrowseRow(
        val gameId: String,
        val originBuildId: String,
        val sourceGenerationId: String,
        val sourceDocumentId: String,
        val platformId: String?,
        val classification: String,
        val unavailable: Long,
        val displayName: String?,
    )

    private suspend fun queryLong(db: PooledConnection, sql: String, arg: String): Long =
        db.usePrepared(sql) { st ->
            st.bindText(1, arg)
            if (st.step()) st.getLong(0) else 0L
        }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
