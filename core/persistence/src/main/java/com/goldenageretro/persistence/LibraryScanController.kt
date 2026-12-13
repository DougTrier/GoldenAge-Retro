/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Truthful foreground Library scan state; completed staging is never reconciliation or publication. */
sealed interface LibraryScanStatus {
    /** No durable work was found; this says nothing about earlier scan completion. */
    data object Idle : LibraryScanStatus

    /** Another foreground action owns the shared store; no new action was queued. */
    data object Busy : LibraryScanStatus

    /** Optional background work could not be admitted; no provider error or scan completion is inferred. */
    data object BackgroundBusy : LibraryScanStatus

    /** At least one requested root could not start; staging is not complete. */
    data object NotStarted : LibraryScanStatus

    /** A local operation failed; existing library content remains unchanged. */
    data object Failed : LibraryScanStatus

    /** There is no currently available selected folder to start. */
    data object NoAvailableFolders : LibraryScanStatus

    /** A durable retry is not eligible yet; the user may explicitly try again later. */
    data object WaitingForProvider : LibraryScanStatus

    /** An owned folder entry blocked this attempt; only its bounded display label is carried, never a path. */
    data class EntryUnavailable(val entryLabel: String) : LibraryScanStatus {
        override fun toString(): String = "EntryUnavailable"
    }

    /** Stop was requested; an uncooperative provider may still be quiescing below this boundary. */
    data object Stopped : LibraryScanStatus

    /** The exact persisted read grant was unavailable for the selected root. */
    data object AccessUnavailable : LibraryScanStatus

    /** Durable frontier staging completed, but no library reconciliation or publication has occurred. */
    data object Staged : LibraryScanStatus

    /** Descriptor batches exhausted, including explicit unresolved items; no game-list publication. */
    data object DescriptorChecksFinished : LibraryScanStatus

    /** All source observations accounted for; classification and game-list publication are still pending. */
    data object PreparationFinished : LibraryScanStatus

    /** Terminal action with explicit unavailable/failed scope; no library publication is inferred. */
    data object StagedPartial : LibraryScanStatus

    /**
     * The actual pinned head was read after publication; counts describe that snapshot. [reviewCount] is what Needs
     * review lists for it (IMPLEMENTATION-BASELINE-46).
     */
    data class Published(val completeScope: Boolean, val gameCount: Long,
        val unavailableCount: Long, val reviewCount: Long) : LibraryScanStatus

    /** The head commit was acknowledged, but its pinned view could not be confirmed yet. */
    data object UpdatedViewPending : LibraryScanStatus

    /** Publication may have committed; inspect the library before claiming unchanged content. */
    data object PublicationUncertain : LibraryScanStatus

    /** Recreation found durable work; Recover reports it but does not dispatch it. */
    data object RecoveryAvailable : LibraryScanStatus

    /** The current durable-store generation changed; no scan result is inferred. */
    data object StoreChanged : LibraryScanStatus

    /** A targeted walk cannot publish new folder choices for systems it did not visit. */
    data object FolderScopeChanged : LibraryScanStatus

    /**
     * Every folder listing and every user decision match the published library exactly, so nothing was rebuilt
     * (IMPLEMENTATION-BASELINE-32). Counts are the published library's own.
     */
    data class UpToDate(val gameCount: Long, val unavailableCount: Long, val reviewCount: Long) : LibraryScanStatus
}

/** Test seam for the existing stateless one-event session boundary. */
internal interface LibraryScanEventSource {
    suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult
}

/**
 * Foreground owner for an explicit Library scan action. It binds saved generation requests and
 * delivers only the immediate next core event while that action remains visible. It stores no
 * permit or continuation, creates no timer/service/worker, and never resumes after return.
 */
class LibraryScanController private constructor(
    private val actionMutex: Mutex,
    private val actionsFactory: suspend () -> LibraryScanActions,
    private val descriptorFactory: (suspend () -> LibraryDescriptorWork)?,
    private val preparationFactory: (suspend () -> LibraryPreparationWork)?,
    private val publicationFactory: (suspend () -> LibraryPublicationWork)?,
    private val formatEvidenceFactory: (suspend () -> FormatEvidenceWork)?,
    private val sourceFactory: suspend () -> LibraryScanEventSource,
    private val basisFactory: (suspend () -> PublicationBasisStore)? = null,
    private val coverage: (suspend () -> Unit)? = null,
    private val rates: (suspend (UUID, Map<String, Long>) -> Unit)? = null,
    private val retirement: (suspend (stop: () -> Boolean) -> ScanRetirement.Run)? = null,
    private val warpScannerFactory: (() -> PartitionedLibraryScanner)? = null,
    private val headerEnrichmentFactory: (() -> BackgroundHeaderEnrichment)? = null,
) {
    private val sourceMutex = Mutex()
    private val metadataMutex = Mutex()
    private val generationsMutex = Mutex()
    private val stopRequested = AtomicBoolean(false)
    /** Stop pressed by the person, as opposed to the controller ending its own action; ends retirement early. */
    private val stopPressed = AtomicBoolean(false)
    @Volatile private var freshRequested = false
    private val descriptorWork = AtomicReference<LibraryDescriptorWork?>(null)
    private val preparationWork = AtomicReference<LibraryPreparationWork?>(null)
    private val publicationWork = AtomicReference<LibraryPublicationWork?>(null)
    private val formatEvidenceWork = AtomicReference<FormatEvidenceWork?>(null)
    private val activeWarpScanner = AtomicReference<PartitionedLibraryScanner?>(null)
    private val activeHeaderEnrichment = AtomicReference<BackgroundHeaderEnrichment?>(null)
    private val maintenanceStopped = AtomicBoolean(false)
    /** Telemetry from the most recent Project Warp Speed scan, or null if none has run yet. */
    @Volatile internal var lastWarpMetrics: WarpScanMetrics? = null
        private set
    @Volatile internal var lastError: Throwable? = null
        private set
    private var source: LibraryScanEventSource? = null
    private var actions: LibraryScanActions? = null
    private var currentAction: ScanActionSnapshot? = null
    private var ownedActionId: UUID? = null
    private val knownGenerations = linkedMapOf<UUID, String>()

    /**
     * Whether the last stopped scan kept prepared results that the next scan carries, so Continue has something to pick up
     * (INV-176). Null when it cannot be read; the stopped state then keeps its ordinary wording.
     */
    suspend fun stoppedWorkKept(): Boolean? = metadataMutex.withLock { actionSource().stoppedWorkKept() }

    /** Reports durable recovery state only. It never starts or dispatches a directory. */
    suspend fun recover(): LibraryScanStatus = exclusiveAction {
        val snapshot = recoverSnapshot(eventSource())
        if (snapshot == ScanAdmissionSnapshotResult.StoreChanged) return@exclusiveAction LibraryScanStatus.StoreChanged
        val saved = metadataMutex.withLock {
            actionSource().active().also {
                if (it is ScanActionMembershipResult.Found) { currentAction = it.action; ownedActionId = it.action.actionId }
            }
        }
        when (saved) {
            ScanActionMembershipResult.StoreChanged -> LibraryScanStatus.StoreChanged
            // A finished scan keeps the slot until the next one begins; only an unfinished one can be continued.
            is ScanActionMembershipResult.Found ->
                if (metadataMutex.withLock { actionSource().published(saved.action) }) LibraryScanStatus.Idle else LibraryScanStatus.RecoveryAvailable
            ScanActionMembershipResult.Missing -> if ((snapshot as ScanAdmissionSnapshotResult.Available).checkpoints.isEmpty())
                LibraryScanStatus.Idle else LibraryScanStatus.RecoveryAvailable
            else -> LibraryScanStatus.Failed
        }
    }

    /**
     * Seals all selected root membership before starting available roots in bounded pages, then serially
     * drives only the one-directory continuation the core returns. Retry delay ends this action;
     * it is never awaited or scheduled here.
     */
    suspend fun scanGames(fresh: Boolean = false): LibraryScanStatus = scanGames(fresh) { true }

    /** Stop may have arrived between the foreground owner's first check and controller initialization. */
    suspend fun scanGames(fresh: Boolean, stillRequested: () -> Boolean): LibraryScanStatus = exclusiveAction {
        stopRequested.set(false)
        stopPressed.set(false)
        if (!stillRequested()) return@exclusiveAction LibraryScanStatus.Stopped
        freshRequested = fresh
        // Which selected folders lie inside others is re-proved before the folders are captured (baseline 34).
        coverage?.invoke()
        ScanTrace.detailStart()
        try {
            val warpFactory = warpScannerFactory
            if (warpFactory != null) {
                stopBackgroundMaintenance()
                val scanner = warpFactory()
                activeWarpScanner.set(scanner)
                return@exclusiveAction try {
                    if (stopRequested.get()) scanner.stop()
                    val outcome = scanner.scanAll(fresh = fresh)
                    lastWarpMetrics = outcome.metrics
                    outcome.status
                } finally {
                    activeWarpScanner.compareAndSet(scanner, null)
                    if (!stopRequested.get()) maintenanceStopped.set(false)
                }
            }
            val result = scanSelectedRoots()
            if (result in setOf(LibraryScanStatus.NotStarted, LibraryScanStatus.AccessUnavailable,
                    LibraryScanStatus.Stopped, LibraryScanStatus.Failed, LibraryScanStatus.BackgroundBusy,
                    LibraryScanStatus.StoreChanged) || result is LibraryScanStatus.UpToDate) {
                val stopped = endAction()
                if (stopped != LibraryScanStatus.Stopped) return@exclusiveAction stopped
            }
            if (result is LibraryScanStatus.Published || result is LibraryScanStatus.UpToDate) retireOldScans()
            result
        } finally {
            // A stopped/cancelled initialization or Start may have registered work after the
            // first Stop snapshot. Fence it before releasing action ownership to a new caller.
            try {
                if (stopRequested.get() || !currentCoroutineContext().isActive) endAction()
            } finally {
                ScanTrace.detailEnd()
            }
        }
    }

    /**
     * Dedicated single-platform rescan (Project Warp Speed).
     * Walks and commits ONLY the SQLite partition(s) belonging to [platformId], skipping every other
     * platform without touching them. Falls back to [scanGames] when no partitioned scanner is attached.
     */
    suspend fun scanPlatform(platformId: String): LibraryScanStatus = scanPlatform(platformId) { true }

    /** Check after clearing the previous action's flags, before accessing any folders or provider. */
    suspend fun scanPlatform(platformId: String, stillRequested: () -> Boolean): LibraryScanStatus = exclusiveAction {
        stopRequested.set(false)
        stopPressed.set(false)
        if (!stillRequested()) return@exclusiveAction LibraryScanStatus.Stopped
        freshRequested = false
        val warpFactory = warpScannerFactory ?: return@exclusiveAction scanSelectedRoots()
        coverage?.invoke()
        stopBackgroundMaintenance()
        val scanner = warpFactory()
        activeWarpScanner.set(scanner)
        try {
            if (stopRequested.get()) scanner.stop()
            val outcome = scanner.scanPlatform(platformId)
            lastWarpMetrics = outcome.metrics
            outcome.status
        } finally {
            activeWarpScanner.compareAndSet(scanner, null)
            if (!stopRequested.get()) maintenanceStopped.set(false)
        }
    }

    /** Stops any in-flight background retirement or deferred header enrichment before a foreground scan or Stop. */
    fun stopBackgroundMaintenance() {
        maintenanceStopped.set(true)
        activeHeaderEnrichment.getAndSet(null)?.stop()
    }

    /**
     * Non-blocking background maintenance (old-generation retirement + deferred cartridge header verification).
     * Stops cooperatively if [stop], [stopBackgroundMaintenance], or a new foreground scan begins.
     */
    suspend fun runBackgroundMaintenance(maxHeaderGames: Int = Int.MAX_VALUE) {
        if (activeWarpScanner.get() != null) return
        maintenanceStopped.set(false)
        val retire = retirement
        if (retire != null && !maintenanceStopped.get()) {
            ScanTrace.began("retirement")
            lastRetirement = try {
                Result.success(retire { maintenanceStopped.get() || stopPressed.get() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            ScanTrace.ended("retirement", lastRetirement.toString())
        }
        if (maintenanceStopped.get() || activeWarpScanner.get() != null) return
        enrichDeferredHeaders(maxHeaderGames)
    }

    /**
     * Non-blocking background cartridge header verification for games published with deferred headers.
     * Yields cooperatively and stops immediately if [stop] or a new foreground scan begins.
     */
    suspend fun enrichDeferredHeaders(maxGames: Int = Int.MAX_VALUE): Int {
        if (maintenanceStopped.get() || activeWarpScanner.get() != null) return 0
        val factory = headerEnrichmentFactory ?: return 0
        val worker = factory()
        activeHeaderEnrichment.getAndSet(worker)?.stop()
        if (maintenanceStopped.get() || activeWarpScanner.get() != null) {
            worker.stop()
            activeHeaderEnrichment.compareAndSet(worker, null)
            return 0
        }
        return try {
            worker.runOnce(maxGames).inspected
        } finally {
            activeHeaderEnrichment.compareAndSet(worker, null)
        }
    }

    private suspend fun scanSelectedRoots(): LibraryScanStatus {
        // Stage wall times for this device's measured rates (baseline 36); recorded only after a full scan publishes.
        val clock = android.os.SystemClock::elapsedRealtime
        val started = clock()
        val times = linkedMapOf<String, Long>()
        var mark = started
        fun lap(stage: String) { val now = clock(); times[stage] = now - mark; mark = now }
        var fullScan = false
        val events = eventSource()
        ScanTrace.began("staging")
        if (recoverSnapshot(events) == ScanAdmissionSnapshotResult.StoreChanged) { ScanTrace.ended("recover-snapshot", "StoreChanged"); return LibraryScanStatus.StoreChanged }
        prepareAction(events)
        // Start fresh scan: recorded with the action before any work, so it holds after process death too (baseline 35).
        if (freshRequested && !metadataMutex.withLock { actionSource().markFresh(checkNotNull(currentAction)) }) return LibraryScanStatus.NotStarted
        while (!stopRequested.get()) {
            val requested = page("requested").members
            if (requested.isNotEmpty()) {
                val requests = recoverMembers(requested)
                when (start(requests, events)) {
                    StartPageResult.StoreChanged -> { ScanTrace.ended("start", "StoreChanged"); return LibraryScanStatus.StoreChanged }
                    StartPageResult.Stopped -> return LibraryScanStatus.Stopped
                    StartPageResult.NotStarted -> return LibraryScanStatus.NotStarted
                    StartPageResult.Continue -> Unit
                }
                if (requests.isNotEmpty()) {
                    val result = drive(events)
                    if(result==LibraryScanStatus.AccessUnavailable && recoverTerminalAccessFailure()) continue
                    if (result != LibraryScanStatus.Staged) { ScanTrace.ended("drive", result); return result }
                    // Empty is only a scheduler observation. A missing/nonterminal member
                    // cannot become completed by looping, skipping it, or inventing a UUID.
                    if (recoverMembers(page("requested").members).isNotEmpty()) return LibraryScanStatus.NotStarted
                }
                continue
            }
            val captured = page("captured").members
            if (captured.isNotEmpty()) {
                for (member in captured) when (progress { it.request(checkNotNull(currentAction), member.rootId) }) {
                    is ScanActionProgressResult.Requested, is ScanActionProgressResult.Recorded -> Unit
                    else -> return LibraryScanStatus.NotStarted
                }
                continue
            }
            val barrier = progress { it.barrier(checkNotNull(currentAction)) } as? ScanActionProgressResult.Barrier
                ?: return LibraryScanStatus.NotStarted
            if (publicationFactory == null && page("completed").members.isEmpty() &&
                page("failed").members.isEmpty()) return LibraryScanStatus.NoAvailableFolders
            if (publicationFactory == null && !barrier.completeScope) return LibraryScanStatus.StagedPartial
            // Rescan fast path: a provably unchanged library is confirmed without rebuilding (baseline 32).
            val basis = basisFactory?.invoke()
            lap("walk")
            ScanTrace.report("walk")
            if (basis != null && barrier.completeScope) {
                ScanTrace.began("fast-path")
                when (val fast = basis.check(checkNotNull(currentAction).actionId)) {
                    is FastPathResult.UpToDate -> {
                        ScanTrace.ended("fast-path", "UpToDate")
                        return LibraryScanStatus.UpToDate(fast.gameCount, fast.unavailableCount, fast.reviewCount)
                    }
                    is FastPathResult.Rebuild -> {
                        ScanTrace.ended("fast-path", fast.reason)
                        fullScan = fast.reason == FastPathRefusal.NoHead || fast.reason == FastPathRefusal.Fresh
                    }
                }
            }
            mark = clock()
            val before = basis?.digest()
            ScanTrace.began("descriptors")
            val descriptors = checkDescriptors()
            if (descriptors != LibraryScanStatus.DescriptorChecksFinished) { ScanTrace.ended("descriptors", descriptors); return descriptors }
            lap("descriptors")
            // Evidence and registry writes advance the projection evidence epoch, so they must precede preparation.
            ScanTrace.began("format-evidence")
            val (formatStop, needsEvidenceRetry) = gatherFormatEvidence()
            if (formatStop != null) {
                ScanTrace.ended("format-evidence", formatStop)
                return formatStop
            }
            lap("evidence")
            ScanTrace.report("before-preparation")
            ScanTrace.began("preparation")
            val preparation = prepareObservations()
            lap("preparation")
            ScanTrace.report("preparation")
            if (preparation != LibraryScanStatus.PreparationFinished) ScanTrace.ended("preparation", preparation)
            if (preparation == LibraryScanStatus.PreparationFinished) ScanTrace.began("publication")
            return if (preparation == LibraryScanStatus.PreparationFinished) publishLibrary().also {
                ScanTrace.ended("publication", it)
                ScanTrace.report("publication")
                lap("publication")
                if (it is LibraryScanStatus.Published && it.completeScope && fullScan)
                    rates?.invoke(checkNotNull(currentAction).actionId, times)
                if (it is LibraryScanStatus.Published && basis != null && before != null) {
                    val recorded = basis.record(checkNotNull(currentAction).actionId, before, needsEvidenceRetry)
                    ScanTrace.ended("basis", if (recorded) "recorded" else "not-recorded")
                }
            }
                else preparation
        }
        return LibraryScanStatus.Stopped
    }

    /**
     * What the last retirement of old scans did, or why it failed (INV-198); null before any. A failure rolls its step
     * back and never changes the scan's own result; it is kept here, never hidden.
     */
    @Volatile internal var lastRetirement: Result<ScanRetirement.Run>? = null
        private set

    /** Old scans nothing uses are retired after a scan that published or found the library up to date (baseline 76). */
    private suspend fun retireOldScans() {
        val retire = retirement ?: return
        ScanTrace.began("retirement")
        lastRetirement = try { Result.success(retire { stopPressed.get() }) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { Result.failure(failure) }
        ScanTrace.ended("retirement", lastRetirement.toString())
    }

    private suspend fun checkDescriptors(): LibraryScanStatus {
        val factory = descriptorFactory ?: return LibraryScanStatus.Staged
        checkRunning()
        val action = checkNotNull(currentAction)
        val work = factory()
        descriptorWork.set(work)
        return try {
            if (stopRequested.get()) work.close()
            checkRunning()
            work.run(action).also { checkRunning() }
        } finally { descriptorWork.compareAndSet(work, null); work.close() }
    }

    private suspend fun gatherFormatEvidence(): Pair<LibraryScanStatus?, Boolean> {
        val factory = formatEvidenceFactory ?: return null to false
        checkRunning()
        val action = checkNotNull(currentAction)
        val work = factory()
        formatEvidenceWork.set(work)
        return try {
            if (stopRequested.get()) work.close()
            checkRunning()
            val stop = work.run(action)
            checkRunning()
            stop to work.needsRetry
        } finally { formatEvidenceWork.compareAndSet(work, null); work.close() }
    }

    private suspend fun prepareObservations(): LibraryScanStatus {
        val factory = preparationFactory ?: return LibraryScanStatus.DescriptorChecksFinished
        checkRunning()
        val action = checkNotNull(currentAction)
        val work = factory()
        preparationWork.set(work)
        return try {
            if (stopRequested.get()) work.close()
            checkRunning()
            work.run(action).also { checkRunning() }
        } finally { preparationWork.compareAndSet(work, null); work.close() }
    }

    private suspend fun publishLibrary(): LibraryScanStatus {
        val factory = publicationFactory ?: return LibraryScanStatus.PreparationFinished
        checkRunning()
        val work = factory()
        publicationWork.set(work)
        return try {
            if (stopRequested.get()) work.close()
            checkRunning()
            work.run(checkNotNull(currentAction))
        } finally { publicationWork.compareAndSet(work, null); work.close() }
    }

    private suspend fun prepareAction(events: LibraryScanEventSource) {
        // One bounded recapture is allowed if the selected registry changed. Continued churn
        // ends this explicit action instead of creating an automatic retry loop.
        repeat(2) { attempt ->
            try {
                metadataMutex.withLock {
                    val owner = actionSource()
                    val saved = owner.active()
                    currentAction = when (saved) {
                        is ScanActionMembershipResult.Found -> saved.action
                        ScanActionMembershipResult.Missing -> null
                        else -> throw ActionRefused(membershipStatus(saved))
                    }
                    ownedActionId = currentAction?.actionId
                    if (currentAction?.phase in setOf("ready", "partial", "stopped")) stopSavedActionLocked(owner)
                    if (currentAction == null) {
                        // Remember the intended ID before the non-cancellable writer can commit
                        // a begin whose reply is then lost to foreground cancellation.
                        val id = UUID.randomUUID()
                        ownedActionId = id
                        currentAction = membershipFound(owner.begin(id))
                    }
                    while (checkNotNull(currentAction).phase == "collecting") {
                        checkRunning()
                        currentAction = membershipFound(owner.capture(checkNotNull(currentAction)))
                    }
                }
                page("captured") // Verify a retained sealed action's epoch even when the core queue is empty.
                // Point lookups bind every recovered core generation without materializing
                // all action members, including when a legacy queue predates this action.
                for ((generation, rootId) in generationsMutex.withLock { knownGenerations.toMap() }) {
                    val member = (progress { it.inspect(checkNotNull(currentAction), rootId) } as? ScanActionProgressResult.Recorded)?.member
                    if (member?.requestedGenerationId != generation || member.phase != "requested") {
                        if (!fenceOne(events, generation)) throw ActionRefused(LibraryScanStatus.WaitingForProvider)
                    }
                }
                return
            } catch (refused: ActionRefused) {
                if (!refused.recapture || attempt != 0) throw refused
                for (generation in knownGenerationSnapshot()) if (!fenceOne(events, generation)) {
                    throw ActionRefused(LibraryScanStatus.WaitingForProvider)
                }
                metadataMutex.withLock { stopSavedActionLocked(actionSource()) }
            }
        }
    }

    private suspend fun recoverMembers(members: List<ScanActionMember>): List<ScanGenerationRequest> {
        val requests = mutableListOf<ScanGenerationRequest>()
        for (member in members) {
            checkRunning()
            when (progress { it.recover(checkNotNull(currentAction), member.rootId) }) {
                is ScanActionProgressResult.Recorded -> member.requestedGenerationId?.let { forgetGeneration(it) }
                is ScanActionProgressResult.Waiting -> {
                    val result = progress { it.request(checkNotNull(currentAction), member.rootId) } as? ScanActionProgressResult.Requested
                        ?: throw ActionRefused(LibraryScanStatus.NotStarted)
                    requests += result.request
                }
                ScanActionProgressResult.Ineligible -> {
                    if (progress { it.fail(checkNotNull(currentAction), member) } !is ScanActionProgressResult.Recorded) {
                        throw ActionRefused(LibraryScanStatus.NotStarted)
                    }
                    member.requestedGenerationId?.let { forgetGeneration(it) }
                }
                else -> throw ActionRefused(LibraryScanStatus.NotStarted)
            }
        }
        return requests
    }

    /** Continue this explicit action only after an exact requested member becomes a verified terminal failure. */
    private suspend fun recoverTerminalAccessFailure(): Boolean {
        val requested=page("requested").members
        recoverMembers(requested)
        for(member in requested) {
            val result=progress { it.inspect(checkNotNull(currentAction),member.rootId) }
            if(result is ScanActionProgressResult.Recorded && result.member.phase=="failed" &&
                result.member.requestedGenerationId==member.requestedGenerationId) return true
        }
        return false
    }

    private suspend fun page(phase: String): ScanActionProgressResult.Page =
        progress { it.page(checkNotNull(currentAction), phase) } as? ScanActionProgressResult.Page
            ?: throw ActionRefused(LibraryScanStatus.NotStarted)

    private suspend fun progress(block: suspend (LibraryScanActions) -> ScanActionProgressResult): ScanActionProgressResult = metadataMutex.withLock {
        checkRunning()
        val result = block(actionSource())
        currentAction = when (result) {
            is ScanActionProgressResult.Requested -> result.action
            is ScanActionProgressResult.Recorded -> result.action
            is ScanActionProgressResult.Page -> result.action
            is ScanActionProgressResult.Barrier -> result.action
            is ScanActionProgressResult.Waiting -> result.action
            ScanActionProgressResult.RegistryChanged -> throw ActionRefused(LibraryScanStatus.StoreChanged, recapture = true)
            ScanActionProgressResult.StoreChanged -> throw ActionRefused(LibraryScanStatus.StoreChanged)
            is ScanActionProgressResult.Changed, ScanActionProgressResult.Cancelled -> throw ActionRefused(LibraryScanStatus.Stopped)
            else -> currentAction
        }
        result
    }

    private suspend fun actionSource(): LibraryScanActions = actions ?: actionsFactory().also { actions = it }

    private fun membershipFound(result: ScanActionMembershipResult): ScanActionSnapshot = when (result) {
        is ScanActionMembershipResult.Found -> result.action
        ScanActionMembershipResult.RegistryChanged -> throw ActionRefused(LibraryScanStatus.StoreChanged, recapture = true)
        else -> throw ActionRefused(membershipStatus(result))
    }

    private fun membershipStatus(result: ScanActionMembershipResult): LibraryScanStatus = when (result) {
        ScanActionMembershipResult.StoreChanged, ScanActionMembershipResult.RegistryChanged -> LibraryScanStatus.StoreChanged
        is ScanActionMembershipResult.Busy -> LibraryScanStatus.Busy
        ScanActionMembershipResult.Cancelled, is ScanActionMembershipResult.Changed -> LibraryScanStatus.Stopped
        else -> LibraryScanStatus.Failed
    }

    private fun checkRunning() { if (stopRequested.get()) throw ActionRefused(LibraryScanStatus.Stopped) }
    private class ActionRefused(val status: LibraryScanStatus, val recapture: Boolean = false) : IllegalStateException()

    /** UI actions must never wait in a queue and silently start after Stop or departure. */
    private suspend fun exclusiveAction(action: suspend () -> LibraryScanStatus): LibraryScanStatus {
        if (!actionMutex.tryLock()) return LibraryScanStatus.Busy
        return try {
            action()
        } catch (refused: ActionRefused) {
            endAction()
            refused.status
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // This public presentation boundary contains store failures, never translates them
            // to completed/empty state, and fences any work admitted before the failure.
            lastError = failure
            ScanTrace.ended("exception", failure.javaClass.simpleName + ": " + failure.message?.take(300))
            endAction()
            LibraryScanStatus.Failed
        } finally {
            actionMutex.unlock()
        }
    }

    /** Requests exact cancellation without waiting for provider quiescence or a retry delay. */
    suspend fun stop(): LibraryScanStatus {
        stopPressed.set(true)
        return endAction()
    }

    /** Ends the current action; [stop] is the person's Stop, this also the controller's own ending of an action. */
    private suspend fun endAction(): LibraryScanStatus = withContext(NonCancellable) {
        stopRequested.set(true)
        stopBackgroundMaintenance()
        activeWarpScanner.get()?.stop()
        descriptorWork.get()?.close()
        formatEvidenceWork.get()?.close()
        preparationWork.get()?.close()
        publicationWork.get()?.close()
        var status: LibraryScanStatus = LibraryScanStatus.Stopped
        for (generation in knownGenerationSnapshot()) {
            try {
                val events = source ?: throw ActionRefused(LibraryScanStatus.Failed)
                fenceOne(events, generation)
            } catch (refused: ActionRefused) { status = refused.status }
            catch (_: Exception) { status = LibraryScanStatus.Failed }
        }
        try { metadataMutex.withLock { actions?.let { stopSavedActionLocked(it) } } }
        catch (refused: ActionRefused) { status = refused.status }
        catch (_: Exception) { status = LibraryScanStatus.Failed }
        status
    }

    private suspend fun fenceOne(events: LibraryScanEventSource, generation: UUID): Boolean =
        when ((events.handle(ScanSessionEvent.Stop(generation)) as ScanSessionEventResult.Stopped).result) {
            ScanScheduleStopResult.StoreChanged -> throw ActionRefused(LibraryScanStatus.StoreChanged)
            ScanScheduleStopResult.Refused -> throw ActionRefused(LibraryScanStatus.Failed)
            ScanScheduleStopResult.CancellingActive -> false
            ScanScheduleStopResult.CancelledQueued, ScanScheduleStopResult.Missing -> { forgetGeneration(generation); true }
        }

    private suspend fun stopSavedActionLocked(owner: LibraryScanActions) {
        val id = ownedActionId ?: return
        when (val active = owner.read(id)) {
            is ScanActionMembershipResult.Found -> {
                var result = owner.stop(active.action)
                if (result is ScanActionMembershipResult.Changed) result = owner.stop(result.action)
                membershipFound(result)
            }
            ScanActionMembershipResult.Missing -> Unit
            else -> throw ActionRefused(membershipStatus(active))
        }
        currentAction = null
    }

    private suspend fun start(requests: List<ScanGenerationRequest>, events: LibraryScanEventSource): StartPageResult {
        for (request in requests) {
            if (stopRequested.get()) return StartPageResult.Stopped
            rememberGeneration(request.generationId, request.rootId)
            when (val result = (events.handle(ScanSessionEvent.Start(request)) as ScanSessionEventResult.Started).result) {
                ScanScheduleStartResult.StoreChanged -> {
                    return StartPageResult.StoreChanged
                }
                ScanScheduleStartResult.OrphanFenced,
                is ScanScheduleStartResult.AdmissionRefused -> {
                    return StartPageResult.NotStarted
                }
                is ScanScheduleStartResult.StageRefused -> {
                    return StartPageResult.NotStarted
                }
                ScanScheduleStartResult.Started,
                ScanScheduleStartResult.AlreadyStarted -> {
                    // An accepted replacement proves earlier generations for this root are
                    // terminal. Do not accumulate their IDs across repeated explicit retries.
                    generationsMutex.withLock {
                        knownGenerations.entries.removeAll { it.value == request.rootId && it.key != request.generationId }
                    }
                    if (stopRequested.get()) events.handle(ScanSessionEvent.Stop(request.generationId))
                }
            }
        }
        return if (stopRequested.get()) StartPageResult.Stopped else StartPageResult.Continue
    }

    private suspend fun drive(events: LibraryScanEventSource): LibraryScanStatus {
        var next: ScanSessionEvent = ScanSessionEvent.Wake(ScanSessionWakeSource.ForegroundCaller)
        while (!stopRequested.get()) {
            ScanPacing.pace()
            val dispatch = events.handle(next) as ScanSessionEventResult.Dispatch
            if (stopRequested.get()) return LibraryScanStatus.Stopped
            when (val entry = dispatch.result) {
                is ScanEntryDispatchResult.BackgroundBusy -> return LibraryScanStatus.BackgroundBusy
                is ScanEntryDispatchResult.CompletedRoot -> {
                    if (progress { it.acknowledge(checkNotNull(currentAction), entry.receipt) } !is ScanActionProgressResult.Recorded) {
                        return LibraryScanStatus.Stopped
                    }
                    forgetGeneration(entry.receipt.generationId)
                    next = ScanSessionEvent.Wake(ScanSessionWakeSource.ForegroundCaller)
                }
                is ScanEntryDispatchResult.ReceiptRefused -> return when (entry.result) {
                    ScanPublicationAdmissionResult.StoreChanged -> LibraryScanStatus.StoreChanged
                    else -> LibraryScanStatus.Stopped
                }
                is ScanEntryDispatchResult.Admission -> return when (entry.result) {
                    ScanScheduleAcquireResult.Empty -> LibraryScanStatus.Staged
                    ScanScheduleAcquireResult.Waiting -> LibraryScanStatus.WaitingForProvider
                    ScanScheduleAcquireResult.StoreChanged -> LibraryScanStatus.StoreChanged
                    ScanScheduleAcquireResult.ChargeRefused -> LibraryScanStatus.Stopped
                    ScanScheduleAcquireResult.Acquired -> LibraryScanStatus.StoreChanged
                }
                is ScanEntryDispatchResult.Directory -> when (entry.result) {
                    ScanDirectoryAdapterResult.DirectoryComplete,
                    ScanDirectoryAdapterResult.FrontierAtCapacity -> next = entry.continuation?.let {
                        ScanSessionEvent.Continue(ScanSessionWakeSource.ForegroundCaller, it)
                    } ?: return LibraryScanStatus.StoreChanged
                    ScanDirectoryAdapterResult.Retrying,
                    ScanDirectoryAdapterResult.TimedOut -> return entry.entryLabel?.let {
                        LibraryScanStatus.EntryUnavailable(it)
                    }
                        ?: LibraryScanStatus.WaitingForProvider
                    ScanDirectoryAdapterResult.GrantUnavailable -> return LibraryScanStatus.AccessUnavailable
                    ScanDirectoryAdapterResult.Cancelled,
                    ScanDirectoryAdapterResult.Fenced,
                    ScanDirectoryAdapterResult.InvalidPermit -> return LibraryScanStatus.Stopped
                    ScanDirectoryAdapterResult.StoreChanged -> return LibraryScanStatus.StoreChanged
                    ScanDirectoryAdapterResult.FrontierEmpty,
                    ScanDirectoryAdapterResult.AlreadyRunning -> return LibraryScanStatus.Stopped
                }
                is ScanEntryDispatchResult.Root -> when (entry.result) {
                    ScanRootFinishResult.Completed -> return LibraryScanStatus.Stopped // A completion without its receipt is not actionable.
                    ScanRootFinishResult.Incomplete -> next = entry.continuation?.let {
                        ScanSessionEvent.Continue(ScanSessionWakeSource.ForegroundCaller, it)
                    } ?: return LibraryScanStatus.StoreChanged
                    ScanRootFinishResult.GrantUnavailable -> return LibraryScanStatus.AccessUnavailable
                    ScanRootFinishResult.Fenced,
                    ScanRootFinishResult.InvalidPermit -> return LibraryScanStatus.Stopped
                    ScanRootFinishResult.StoreChanged -> return LibraryScanStatus.StoreChanged
                }
            }
        }
        return LibraryScanStatus.Stopped
    }

    private suspend fun recoverSnapshot(events: LibraryScanEventSource): ScanAdmissionSnapshotResult {
        val result = events.handle(ScanSessionEvent.Recover) as ScanSessionEventResult.Recovery
        if (result.result is ScanAdmissionSnapshotResult.Available) {
            generationsMutex.withLock {
                knownGenerations.clear()
                result.result.checkpoints.forEach { knownGenerations[it.generationId] = it.rootId }
            }
        }
        return result.result
    }

    private suspend fun eventSource(): LibraryScanEventSource = sourceMutex.withLock {
        source ?: sourceFactory().also { source = it }
    }

    private suspend fun rememberGeneration(generationId: UUID, rootId: String) = generationsMutex.withLock {
        knownGenerations[generationId] = rootId
    }

    private suspend fun forgetGeneration(generationId: UUID) = generationsMutex.withLock {
        knownGenerations -= generationId
    }

    private suspend fun knownGenerationSnapshot(): List<UUID> = generationsMutex.withLock {
        knownGenerations.keys.toList()
    }

    private enum class StartPageResult { Continue, Stopped, StoreChanged, NotStarted }

    companion object {
        private const val STORE_NAME = "goldenage-retro.db"

        /** Opens the foreground controller against the same app-private durable store as picker state. */
        fun open(context: Context, leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE): LibraryScanController {
            val appContext = context.applicationContext
            val store = DurableStore.open(appContext, STORE_NAME)
            return LibraryScanController(store.scanForegroundGate, { StoreLibraryScanActions.open(store) }, {
                val profile = { LibraryFolderSelection.currentProfile(appContext) }
                val reader = DescriptorReaderAndroidAuthority.forStore(store, appContext.contentResolver, profile,
                    DescriptorReaderStreamBinding(android.os.SystemClock::elapsedRealtime))
                val verifier = RootScopeAndroidAuthority.forStore(store, appContext.contentResolver, profile)
                DescriptorActionBatch.forStore(store, DescriptorReaderForegroundBinding(reader::bindForPlanner), verifier)
            }, {
                LibraryPreparationCoordinator.forStore(store, RootScopeAndroidAuthority.forStore(store,
                    appContext.contentResolver) { LibraryFolderSelection.currentProfile(appContext) })
            }, { LibraryPublicationCoordinator.forStore(store, leftOut) }, {
                FormatEvidenceCoordinator.forStore(store, AndroidFormatPrefixSource.forStore(store, appContext.contentResolver) {
                    LibraryFolderSelection.currentProfile(appContext)
                }, ScanTrace.formatInspectionWorkers(appContext.cacheDir), ScanTrace.formatWriteGroup(appContext.cacheDir),
                    ScanTrace.formatWriteBudget(appContext.cacheDir))
            }, sourceFactory = {
                ScanSessionEventCoordinator.open(store, AndroidPersistedSafGrants(appContext.contentResolver),
                    SafChildReader(appContext.contentResolver, OwnedGameStorage.authority(appContext)))
            }, basisFactory = { PublicationBasisStore.forStore(store) }, coverage = {
                // Before a scan captures its folders: a lost grant (INV-420), then a folder that cannot be read now (INV-428).
                LibraryFolderScopes(store, AndroidLibraryFolderProvider(appContext.contentResolver),
                    AndroidFolderReachability(appContext.contentResolver)) {
                    rootReadAccess(appContext.contentResolver, it)
                }.refreshCoverage()
            }, rates = { action, times -> store.assetTransaction { ScanRates.record(this, action.toString(), times) } },
                retirement = { stop -> ScanRetirement.run(store, stop = stop) },
                warpScannerFactory = {
                    PartitionedLibraryScanner(
                        store = store,
                        grants = AndroidPersistedSafGrants(appContext.contentResolver),
                        reader = SafChildReader(appContext.contentResolver, OwnedGameStorage.authority(appContext)),
                        bytesReader = ContentResolverPartitionBytesReader(appContext.contentResolver),
                        leftOut = leftOut,
                    )
                },
                headerEnrichmentFactory = {
                    BackgroundHeaderEnrichment(store, ContentResolverPartitionBytesReader(appContext.contentResolver))
                })
        }

        internal fun forWarpTesting(
            store: DurableStore,
            grants: PersistedSafGrants,
            reader: SafChildReader,
            bytesReader: PartitionBytesReader?,
            localeTag: String = java.util.Locale.getDefault().toLanguageTag(),
            leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE,
        ): LibraryScanController = LibraryScanController(
            actionMutex = store.scanForegroundGate,
            actionsFactory = { StoreLibraryScanActions.open(store) },
            descriptorFactory = null,
            preparationFactory = null,
            publicationFactory = null,
            formatEvidenceFactory = null,
            sourceFactory = { ScanSessionEventCoordinator.open(store, grants, reader) },
            warpScannerFactory = {
                PartitionedLibraryScanner(
                    store = store,
                    grants = grants,
                    reader = reader,
                    bytesReader = bytesReader,
                    localeTag = localeTag,
                    leftOut = leftOut,
                )
            },
            headerEnrichmentFactory = bytesReader
                ?.let { BackgroundHeaderEnrichment(store, it) }
                ?.let { worker -> { worker } },
        )

        internal fun forTesting(store: DurableStore,
            actionsFactory: suspend () -> LibraryScanActions = { StoreLibraryScanActions.open(store) },
            descriptorFactory: (suspend () -> LibraryDescriptorWork)? = null,
            preparationFactory: (suspend () -> LibraryPreparationWork)? = null,
            publicationFactory: (suspend () -> LibraryPublicationWork)? = null,
            formatEvidenceFactory: (suspend () -> FormatEvidenceWork)? = null,
            basisFactory: (suspend () -> PublicationBasisStore)? = null,
            coverage: (suspend () -> Unit)? = null,
            rates: (suspend (UUID, Map<String, Long>) -> Unit)? = { action, times ->
                store.assetTransaction { ScanRates.record(this, action.toString(), times) } },
            retirement: (suspend (stop: () -> Boolean) -> ScanRetirement.Run)? = null,
            sourceFactory: suspend () -> LibraryScanEventSource): LibraryScanController =
            LibraryScanController(store.scanForegroundGate, actionsFactory, descriptorFactory,
                preparationFactory, publicationFactory, formatEvidenceFactory, sourceFactory, basisFactory, coverage, rates, retirement)
    }
}
