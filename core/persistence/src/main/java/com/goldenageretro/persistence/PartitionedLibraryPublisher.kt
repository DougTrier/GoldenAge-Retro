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
import android.util.Log
import androidx.room.PooledConnection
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
        var deferredCancel: CancellationException? = null
        for (sig in activeSignals) {
            try {
                sig.cancel()
            } catch (cancelled: CancellationException) {
                if (deferredCancel == null) deferredCancel = cancelled
            } catch (_: Exception) {
            }
        }
        if (deferredCancel != null) throw deferredCancel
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
            val rawWalks = walkRootsParallel(pre, effectiveTargets, effectiveFresh, fastMtimeSkip)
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
                classifyCompletedRoots(completedRoots, pre)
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
                PartitionedLibraryCommitter.commitAndPublish(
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
                releaseClaimedActionSlot(activeActionId)
            }
        }
    }

    private suspend fun walkRootsParallel(
        pre: PreScanState,
        effectiveTargets: Map<String, Set<String>>?,
        effectiveFresh: Boolean,
        fastMtimeSkip: Boolean,
    ): List<PartitionRootWalkOutcome> {
        val sharedPermits = Semaphore(parallelWorkers.coerceAtLeast(1))
        return coroutineScope {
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
    }

    private suspend fun classifyCompletedRoots(
        completedRoots: List<PartitionRootWalkOutcome.Complete>,
        pre: PreScanState,
    ): List<RootPublishInput> = coroutineScope {
        completedRoots.map { complete ->
            val mappings = pre.manualMappingsByRoot[complete.root.rootId] ?: PartitionManualMappingIndex.EMPTY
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
            RootPublishInput(complete = complete, classifiedPartitions = classifiedPartitions)
        }
    }

    private suspend fun releaseClaimedActionSlot(activeActionId: String) {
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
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
        val mappingsByRoot = loadActiveManualMappings(db)

        // 5. Resolve targeted platform -> partition keys (checks detectedPlatformId AND actual games in partition)
        val platformTargets = resolvePlatformTargets(db, existing, targetPlatformId, targetRootPartitions)

        // 6. Check if an up-to-date published head already exists for this exact store generation, locale,
        // manual-mapping evidence revision, root registry revision, and folder checklist ticks
        val upToDate = readExistingUpToDateCounts(
            db = db,
            ownerGeneration = meta.generation,
            localeTag = localeTag,
        )
        val stateInvalidated = if (upToDate != null) {
            isPublishedStateInvalidated(db, currentRegistryRevision, roots, includedByRoot, priorGenByRootId)
        } else false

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

    private suspend fun loadActiveManualMappings(db: PooledConnection): Map<String, List<ActiveManualMapping>> {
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
        return mappingsByRoot
    }

    private suspend fun resolvePlatformTargets(
        db: PooledConnection,
        existing: Map<String, Map<String, ScanPlatformPartitionRow>>,
        targetPlatformId: String?,
        targetRootPartitions: Map<String, Set<String>>?,
    ): Map<String, Set<String>> {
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
        return platformTargets
    }

    private suspend fun isPublishedStateInvalidated(
        db: PooledConnection,
        currentRegistryRevision: Long,
        roots: List<PartitionRootSpec>,
        includedByRoot: Map<String, Set<String>>,
        priorGenByRootId: Map<String, String>,
    ): Boolean {
        val priorRegistryRev = db.usePrepared(
            "SELECT p.registryRevision " +
                "FROM library_projection_head h " +
                "JOIN library_projection_build p ON p.buildId = h.buildId " +
                "WHERE h.sourceKind = 'local_library'"
        ) { st -> if (st.step()) st.getLong(0) else null }
        if (priorRegistryRev == null || priorRegistryRev != currentRegistryRevision) return true
        for (root in roots) {
            val currentInc = includedByRoot[root.rootId]
            val priorGen = priorGenByRootId[root.rootId]
            val priorInc = if (priorGen != null) LibraryFolderScopeQueries.frozen(db, priorGen) else null
            if (currentInc != priorInc) return true
        }
        return false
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

}
