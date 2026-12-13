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
        // Controllers create one scanner per action. Stop may already have won before this call.
        val totalStart = SystemClock.elapsedRealtime()
        val targeted = targetPlatformId != null || targetRootPartitions != null
        val activeActionId = UUID.randomUUID().toString()
        if (stopped.get()) return stoppedOutcome(totalStart, targeted)
        var activeActionClaimed = false
        var activeActionFinalized = false

        try {
            // Phase 1: Snapshot registered roots, platforms, manual mappings, checklist scope, existing partitions,
            // and claim active scan_action slot so LibraryClear safely sees ScanActive during Phases 1-3.
            val pre = store.callerBoundTransaction { meta ->
                loadPreScanState(
                    db = this,
                    meta = meta,
                    localeTag = localeTag,
                    targetPlatformId = targetPlatformId,
                    targetRootPartitions = targetRootPartitions,
                    claimActionId = activeActionId,
                ).also { activeActionClaimed = it.claimedActiveSlot }
            }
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
            // A platform walk cannot prove recovery of an entire root. Keep other roots independently scannable.
            val priorUnavailable = pre.scope.published?.unavailable.orEmpty()
            val needsRecheck = targeted && priorUnavailable.isNotEmpty() &&
                (effectiveTargets == null || effectiveTargets.keys.any { it in priorUnavailable })
            if (needsRecheck || (effectiveTargets != null && pre.stateInvalidated)) {
                return changedOutcome(totalStart, targeted).copy(status = LibraryScanStatus.FolderScopeChanged)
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
            noSuccessfulWalk(effectiveTargets, completedRoots, unavailableRoots)?.let { status ->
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
            // Recovery changes the published availability even if every file fingerprint is identical.
            val recoveringRoots = effectiveTargets == null && priorUnavailable.isNotEmpty()
            if (!effectiveFresh && !recoveringRoots && unavailableRoots.isEmpty() &&
                totalDirty == 0 && totalRemoved == 0
            ) {
                return unchanged(pre, activeActionId, totalStart, walkMs, totalUnchanged, totalQueries, targeted)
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

            // Phase 4: Single atomic bulk SQLite WAL commit with FULL durability and a passive checkpoint.
            val publishStart = SystemClock.elapsedRealtime()
            val unavailableRootIds = unavailableRoots.mapNotNull {
                when (it) {
                    is PartitionRootWalkOutcome.AccessUnavailable -> it.root.rootId
                    is PartitionRootWalkOutcome.ProviderUnavailable -> it.root.rootId
                    else -> null
                }
            }.toSet() + if (effectiveTargets != null) priorUnavailable else emptySet()
            PartitionHistoryRetirement.beforePublication(store, activeActionId, stopped::get)
            if (stopped.get()) return stoppedOutcome(totalStart, targeted)
            val titles = LibraryBrowseTitles(localeTag)
            val prepared = if (pre.upToDateCounts == null) withContext(Dispatchers.Default) {
                val names = classifiedByRoot.asSequence().flatMap { it.classifiedPartitions }
                    .flatMap { it.games }.map {
                        if (it.disposition == "ignored" || it.disposition == "suppressed") null else it.file.displayName
                    }
                PartitionTitlePreparation.prepare(titles, names, stopped::get)
            } else null
            if (stopped.get()) return stoppedOutcome(totalStart, targeted)
            val coldFull = pre.upToDateCounts == null && pre.priorGenByRootId.isEmpty() &&
                !targeted && unavailableRootIds.isEmpty()
            val identities = if (coldFull) withContext(Dispatchers.Default) {
                val keys = classifiedByRoot.asSequence().flatMap { input ->
                    input.classifiedPartitions.asSequence().flatMap { it.games }
                        .map { input.complete.root.rootId to it.file.documentId }
                }
                PartitionIdentityPreparation.prepare(keys, stopped::get)
            } else null
            if (stopped.get()) return stoppedOutcome(totalStart, targeted)
            val commitOutcome = store.bulkScanTransaction(
                largeInitialScan = identities?.largeInitialScan == true,
            ) { meta ->
                if (!pre.scope.matches(this, meta, activeActionId) || stopped.get()) return@bulkScanTransaction null
                PartitionedLibraryCommitter.commitAndPublish(
                    db = this,
                    meta = meta,
                    claimedActionId = activeActionId,
                    allRoots = pre.roots,
                    priorGenByRootId = pre.priorGenByRootId,
                    completedInputs = classifiedByRoot,
                    unavailableRootIds = unavailableRootIds,
                    titles = titles,
                    prepared = prepared,
                    fullScan = effectiveFresh && !targeted,
                    identities = identities,
                )
            }
            if (commitOutcome == null) {
                return if (stopped.get()) stoppedOutcome(totalStart, targeted)
                else changedOutcome(totalStart, targeted)
            }
            activeActionFinalized = true
            val committedAt = SystemClock.elapsedRealtime()
            val ready = !commitOutcome.needsProviderUnifiedRebuild || refreshProviderIndex()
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
            logMetrics(if (ready) "published" else "view_pending", metrics, committedAt - publishStart)
            return WarpScanOutcome(
                status = if (ready) commitOutcome.published else LibraryScanStatus.UpdatedViewPending,
                metrics = metrics,
            )
        } finally {
            activeSignals.clear()
            if (activeActionClaimed && !activeActionFinalized) {
                releaseClaimedActionSlot(activeActionId)
            }
        }
    }

    /** Untargeted roots contribute retained rows to a publication, never a successful folder read. */
    private fun noSuccessfulWalk(
        targets: Map<String, Set<String>>?,
        completed: List<PartitionRootWalkOutcome.Complete>,
        unavailable: List<PartitionRootWalkOutcome>,
    ): LibraryScanStatus? = when {
        completed.any { targets == null || !targets[it.root.rootId].isNullOrEmpty() } -> null
        unavailable.isEmpty() -> LibraryScanStatus.FolderScopeChanged
        unavailable.all { it is PartitionRootWalkOutcome.AccessUnavailable } -> LibraryScanStatus.AccessUnavailable
        else -> LibraryScanStatus.WaitingForProvider
    }

    private suspend fun unchanged(
        pre: PreScanState,
        activeActionId: String,
        totalStart: Long,
        walkMs: Long,
        totalUnchanged: Int,
        totalQueries: Int,
        targeted: Boolean,
    ): WarpScanOutcome {
        val counts = requireNotNull(pre.upToDateCounts)
        val current = store.callerBoundTransaction { meta ->
            pre.scope.matches(this, meta, activeActionId) &&
                readExistingUpToDateCounts(this, meta, localeTag) == counts
        }
        if (stopped.get()) return stoppedOutcome(totalStart, targeted)
        if (!current) return changedOutcome(totalStart, targeted)
        val repairStart = SystemClock.elapsedRealtime()
        val ready = counts.repair == null || refreshProviderIndex(counts.repair)
        val repairMs = if (counts.repair != null) SystemClock.elapsedRealtime() - repairStart else 0L
        val metrics = WarpScanMetrics(
            totalMs = SystemClock.elapsedRealtime() - totalStart,
            walkMs = walkMs,
            classifyMs = 0L,
            publishMs = repairMs,
            dirtyPartitions = 0,
            unchangedPartitions = totalUnchanged,
            removedPartitions = 0,
            childQueries = totalQueries,
            eagerFileOpens = 0,
            targeted = targeted,
        )
        if (!ready) {
            if (stopped.get()) return stoppedOutcome(totalStart, targeted)
            logMetrics("view_pending", metrics)
            return WarpScanOutcome(LibraryScanStatus.UpdatedViewPending, metrics)
        }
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

    /** Only an explicit scan may restart an interrupted provider publication, using its exact revision. */
    private suspend fun refreshProviderIndex(repair: PartitionUnifiedRepair? = null): Boolean {
        if (stopped.get()) return false
        fun writer() = UnifiedLibraryPublicationProgress.forScan(store, localeTag, leftOut, stopped)
        val first = writer().publish(repair?.restart)
        // Only a newly committed local head needs to discover the candidate. An unchanged walk
        // already captured it. Never substitute a different candidate for the one it validated.
        val outcome = if (repair == null && first is UnifiedLibraryPublication.RestartRequired && !stopped.get()) {
            writer().publish(UnifiedLibraryRestart(first.activeId, first.revision))
        } else first
        return outcome is UnifiedLibraryPublication.Published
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
                    val includedTop = pre.scope.includedByRoot[root.rootId]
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
                            // An unchanged timestamp cannot prove the previously failed listing is readable.
                            fastMtimeSkip = fastMtimeSkip && root.rootId !in pre.scope.published?.unavailable.orEmpty(),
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
                        registeredPlatforms = pre.scope.platforms,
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

    private fun logMetrics(outcome: String, m: WarpScanMetrics, commitMs: Long = 0L) {
        try {
            Log.i(
                "GoldenageScan",
                "warp=$outcome totalMs=${m.totalMs} walkMs=${m.walkMs} classifyMs=${m.classifyMs} " +
                    "publishMs=${m.publishMs} dirty=${m.dirtyPartitions} unchanged=${m.unchangedPartitions} " +
                    "removed=${m.removedPartitions} queries=${m.childQueries} opens=${m.eagerFileOpens} " +
                    "targeted=${m.targeted} commitMs=$commitMs providerMs=${m.publishMs - commitMs}",
            )
        } catch (_: RuntimeException) {
            // Unit tests without Android Log mock
        }
    }

    private fun stoppedOutcome(totalStart: Long, targeted: Boolean) = WarpScanOutcome(
        LibraryScanStatus.Stopped,
        WarpScanMetrics(SystemClock.elapsedRealtime() - totalStart, 0, 0, 0, 0, 0, 0, 0, 0, targeted),
    )

    private fun changedOutcome(start: Long, targeted: Boolean) = WarpScanOutcome(
        LibraryScanStatus.StoreChanged,
        WarpScanMetrics(SystemClock.elapsedRealtime() - start, 0, 0, 0, 0, 0, 0, 0, 0, targeted),
    )

    private data class UpToDateCounts(
        val browseId: String,
        val repair: PartitionUnifiedRepair?,
        val gameCount: Long,
        val unavailableCount: Long,
        val reviewCount: Long,
    )

    private data class PreScanState(
        val scope: PartitionScanScope,
        val claimedActiveSlot: Boolean,
        val roots: List<PartitionRootSpec>,
        val priorGenByRootId: Map<String, String>,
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

        val currentRegistryRevision = checkNotNull(RootRegistryEpoch.current(db))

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

        val scope = PartitionScanScope.read(db, meta, currentRegistryRevision, installPlatforms = true)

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

        // Resolve targeted platform -> partition keys (checks detectedPlatformId AND actual games in partition)
        val platformTargets = resolvePlatformTargets(db, existing, targetPlatformId, targetRootPartitions)

        // A missing or differently localized browse head needs new sort keys. It says nothing about
        // whether unvisited partitions can safely be kept under the current checklist.
        val upToDate = readExistingUpToDateCounts(
            db = db,
            meta = meta,
            localeTag = localeTag,
        )
        val stateInvalidated = isPublishedStateInvalidated(db, scope, roots, priorGenByRootId)

        return PreScanState(
            scope = scope,
            claimedActiveSlot = claimed,
            roots = roots,
            priorGenByRootId = priorGenByRootId,
            existingPartitions = existing,
            manualMappingsByRoot = scope.mappingsByRoot.mapValues { PartitionManualMappingIndex(it.value) },
            platformTargets = platformTargets,
            upToDateCounts = upToDate,
            stateInvalidated = stateInvalidated,
        )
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
        scope: PartitionScanScope,
        roots: List<PartitionRootSpec>,
        priorGenByRootId: Map<String, String>,
    ): Boolean {
        val prior = scope.published ?: return true
        if (prior.registryRevision != scope.registryRevision) return true
        for (root in roots) {
            val currentInc = scope.includedByRoot[root.rootId]
            val priorGen = priorGenByRootId[root.rootId]
            val priorInc = if (priorGen != null) LibraryFolderScopeQueries.frozen(db, priorGen) else null
            if (currentInc != priorInc) return true
        }
        return false
    }

    private suspend fun readExistingUpToDateCounts(
        db: PooledConnection,
        meta: StoreMeta,
        localeTag: String,
    ): UpToDateCounts? {
        val titles = LibraryBrowseTitles(localeTag)
        return db.usePrepared(
            "SELECT b.browseId, b.sourceBuildId, b.visibleCount, b.unavailableCount " +
                "FROM library_browse_head h " +
                "JOIN library_browse_build b ON b.browseId = h.browseId " +
                "WHERE h.scopeKind = 'local_library' AND b.phase = 'published' AND b.ownerGeneration = ? " +
                "AND b.localeTag = ? AND b.sortVersion = ? AND b.normalizerVersion = ?"
        ) { st ->
            st.bindText(1, meta.generation)
            st.bindText(2, titles.locale.toLanguageTag())
            st.bindText(3, titles.sortVersion)
            st.bindLong(4, titles.normalizerVersion)
            if (st.step()) LocalHead(st.getText(0), st.getText(1), st.getLong(2), st.getLong(3)) else null
        }?.let { head ->
            // An interrupted provider publication may leave the previous unified list behind the local head.
            val retained = head.unavailableCount > 0L && LibraryProjectionQueries.read(
                db, LibraryProjectionQueries.uuid(head.sourceBuildId),
            )?.isDirectPartialPublication() == true
            val reviewCount = LibraryProjectionCounts.needsReview(db, head.sourceBuildId, includeRetained = retained)
            UpToDateCounts(head.browseId, PartitionUnifiedRepair.required(db, meta, head.browseId, titles),
                head.visibleCount, head.unavailableCount, reviewCount)
        }
    }

    private data class LocalHead(val browseId: String, val sourceBuildId: String, val visibleCount: Long,
        val unavailableCount: Long)
}
