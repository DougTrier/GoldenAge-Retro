/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.storage.ContentHashWork
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChange
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ScanProgressReader
import com.goldenageretro.persistence.UnifiedLibraryLeftOut
import com.goldenageretro.persistence.UnifiedLibraryStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Folder actions and the heading must describe the same scan, including during a queued handoff. */
internal data class FolderScanState(val owner: String? = null, val result: ScanSession.Finished? = null) {
    init { require(owner == null || result == null) }

    fun visibleResult(dismissedToken: String?): ScanSession.Finished? =
        result?.takeUnless { dismissedToken != null && dismissedToken == it.token }
}

/** One admission decision for manual starts, review choices and the handoff at completion (INV-797). */
internal class ScanAdmission {
    private val state = MutableStateFlow(false)
    private val folderState = MutableStateFlow(FolderScanState())
    val folders: StateFlow<FolderScanState> = folderState
    private val stopping = Mutex()
    @Volatile private var stopped: String? = null
    val running: StateFlow<Boolean> = state
    @Volatile var owner: String? = null
        private set
    @Volatile var queued = false
        private set

    @Synchronized fun claim(choice: Boolean): String? {
        if (owner != null) {
            if (choice) queued = true
            return null
        }
        val token = java.util.UUID.randomUUID().toString()
        owner = token
        folderState.value = FolderScanState(owner = token)
        state.value = true
        return token
    }

    /** Reserve a full rescan before a competing platform scan can take the slot. */
    @Synchronized fun release(token: String, completed: ScanSession.Finished? = null): String? {
        check(owner == token)
        val next = if (queued) java.util.UUID.randomUUID().toString() else null
        queued = false
        owner = next
        // An interrupted submission can leave the previous finish in the shared event stream.
        folderState.value = FolderScanState(next, completed?.takeIf { next == null && it.token == token })
        state.value = next != null
        return next
    }

    /** Mark the request on the caller's thread, before slow controller creation or Stop dispatch. */
    @Synchronized fun requestStop(token: String): Boolean {
        if (owner != token) return false
        stopped = token
        return true
    }

    fun stillRequested(token: String) = owner == token && stopped != token

    /** A successor may already own the foreground service while an earlier controller stop is draining. */
    suspend fun mayEnterController(token: String): Boolean = stopping.withLock { stillRequested(token) }

    /** Recheck after dispatch. Keep the successor outside the shared controller until Stop has returned. */
    suspend fun stopIfOwned(token: String, stop: suspend () -> Unit) = stopping.withLock {
        if (requestStop(token)) stop()
    }
}

/**
 * The one scan of this app process (IMPLEMENTATION-BASELINE-38). It outlives the Library page, so browsing Settings or
 * the Manual, or switching to a game, never stops a scan (INV-45 as amended). It never starts one by itself: after
 * process death nothing resumes, and the Library offers Continue.
 */
internal object ScanSession {
    /** A finished scan's outcome and the files it saw, for the Library's closing message. */
    data class Finished(val status: LibraryScanStatus, val files: Long?, val sequence: Long,
        val resetCheckpoint: LibraryChangeStamp? = null, val platformId: String? = null, val token: String? = null,
        val unified: UnifiedLibraryStamp? = null, val stoppedWorkKept: Boolean? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var controller: LibraryScanController? = null
    private val admission = ScanAdmission()
    private val finishedState = MutableStateFlow<Finished?>(null)
    val running: StateFlow<Boolean> = admission.running
    val folders: StateFlow<FolderScanState> = admission.folders
    val owner: String? get() = admission.owner
    val finished: StateFlow<Finished?> = finishedState
    /** Room may deliver a newly published head before this scan has posted its finish. */
    @Volatile var activePlatform: String? = null
        private set
    /**
     * This process's own token (baseline 250): a [Finished.sequence] saved with it is compared only in the same process,
     * since the sequence starts again after process death. Never persisted beyond a page's saved state.
     */
    val process: String = java.util.UUID.randomUUID().toString()
    /** Starts that began a scan; a start while one runs is not counted (the attack tests compare it with finishes). */
    internal val accepted = java.util.concurrent.atomic.AtomicLong()
    /** The most scans ever in flight at once; the one-scan rule holds only while this stays at 1. */
    internal val peak = java.util.concurrent.atomic.AtomicInteger()
    private val inFlight = java.util.concurrent.atomic.AtomicInteger()

    @Synchronized fun controller(context: Context): LibraryScanController {
        val app = context.applicationContext
        return controller ?: LibraryScanController.open(app, UnifiedLibraryLeftOut.perPublication {
            AndroidGameList.unifiedLeftOut(app)
        }).also { controller = it }
    }

    private val maintenanceJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)

    /**
     * A scan for a choice just made (INV-797): starts one, or, while one runs, exactly one more right after it, so a
     * choice made while a scan was already reading is applied too. Several requests during one scan make one more.
     */
    fun request(context: Context) {
        val app = context.applicationContext
        val token = admission.claim(choice = true) ?: return
        submit(app, token)
    }

    /** Returns the token of this submission, or null if another scan already owns the service. */
    fun start(context: Context, fresh: Boolean): String? = launchScan(context, fresh = fresh)

    /** Dedicated single-platform rescan (Project Warp Speed); skips every other platform partition. */
    fun startPlatform(context: Context, platformId: String): String? = launchScan(context, platformId)

    private fun launchScan(context: Context, platformId: String? = null, fresh: Boolean = false): String? {
        val app = context.applicationContext
        val token = admission.claim(choice = false) ?: return null
        submit(app, token, platformId, fresh)
        return token
    }

    private fun submit(app: Context, token: String, platformId: String? = null, fresh: Boolean = false) {
        try {
            maintenanceJob.getAndSet(null)?.cancel()
            controller?.stopBackgroundMaintenance()
            ScanService.start(app, token)
        } catch (failure: Throwable) {
            // Submission can fail before a coroutine exists to release this process's scan token.
            admission.release(token)?.let { next -> scope.launch { submit(app, next) } }
            throw failure
        }
        activePlatform = platformId
        accepted.incrementAndGet()
        scope.launch {
            peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            try {
                val status = when {
                    !admission.mayEnterController(token) -> LibraryScanStatus.Stopped
                    platformId != null -> controller(app).scanPlatform(platformId) { admission.stillRequested(token) }
                    else -> controller(app).scanGames(fresh) { admission.stillRequested(token) }
                }
                val successful = status is LibraryScanStatus.Published || status is LibraryScanStatus.UpToDate
                val files = if (successful) finishRead { ScanProgressReader.open(app).lastScanFiles() } else null
                // Capture BEFORE the finish/reset event, independently of UI search scope. This is a reset checkpoint,
                // not evidence that the scan authored every component. Later commits still differ from it (252).
                val platformCheck = if (platformId != null && status is LibraryScanStatus.UpToDate) {
                    finishRead { LibraryShelf.open(app).platformScanCheckpoint() }
                } else null
                val checkpoint = platformCheck?.local ?: if (successful) finishRead {
                    (LibraryShelf.open(app).changeStamp() as? LibraryChangeRead.Current)?.stamp
                } else null
                // Resolve Continue eligibility before making the stopped scan actionable (INV-176).
                val kept = if (status == LibraryScanStatus.Stopped) finishRead {
                    controller(app).stoppedWorkKept()
                } else null
                finishedState.value = Finished(
                    status, files, (finishedState.value?.sequence ?: 0) + 1, checkpoint, platformId, token,
                    platformCheck?.unified, kept,
                )
                // The pass after a scan, on its own job; in 1.33.0.0 it only signals the finish (Games stored twice is
                // off, Doug, 2026-11-25), and gathers no proofs.
                if (successful) {
                    if (status is LibraryScanStatus.Published) {
                        GameArt.shared(app).onLibraryChanged()
                        // INV-ONB-10: Start hands-free background Free Box Art (Libretro) once after first full scan.
                        com.goldenageretro.launcher.setup.FirstRunAutoSetup.onScanFinished(app, platformId, status)
                    }
                    ContentHashWork.start(app)
                    // Non-blocking background maintenance after the user is already browsing (cancelled if a new scan
                    // or Stop starts)
                    if (!admission.queued) {
                        val job = scope.launch(Dispatchers.IO) {
                            try {
                                ensureActive()
                                controller(app).runBackgroundMaintenance()
                                ensureActive()
                                // Pre-warm typed search index & artwork titles (no live ROM hashing!)
                                val warmed = LibraryEffectiveGenreSearchInput.readUnified(
                                    app, LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false,
                                )
                                ensureActive()
                                if (warmed != null) {
                                    GameArt.shared(app).searchTitles(warmed.games.map { it.gameId.toString() })
                                }
                            } catch (_: CancellationException) {
                            } catch (_: Exception) {
                            }
                        }
                        maintenanceJob.getAndSet(job)?.cancel()
                    }
                }
            } finally {
                inFlight.decrementAndGet()
                activePlatform = null
                // A choice made while this scan ran is applied by one more (INV-797).
                admission.release(token, finishedState.value)?.let { next -> submit(app, next) }
            }
        }
    }

    /**
     * Called by the content-hash pass when it ends (INV-873). In 1.33.0.0 that pass moves no proof clock, so the finish
     * stands as published; what follows is for the proof pass kept for a later update. The finish's reset checkpoint
     * was read before that pass moved the alias proof clock, so a Library first shown after it would reset to the
     * older stamp and then, half a second later, read its page again for proofs its own read already had, closing
     * whatever was opened between. When
     * only that clock moved, the same finish is published again with the newer stamp: a Library that already took this
     * finish ignores it (same sequence) and re-reads for the new proofs as INV-852 says; one that takes it now reads its
     * page after this stamp. A newer finish, or any other movement, keeps what was published.
     */
    suspend fun proofsSettled(context: Context) {
        val app = context.applicationContext
        settle(finishedState) { finishRead { (LibraryShelf.open(app).changeStamp() as? LibraryChangeRead.Current)?.stamp } }
    }

    internal suspend fun settle(state: MutableStateFlow<Finished?>, read: suspend () -> LibraryChangeStamp?) {
        val done = state.value ?: return
        val reset = done.resetCheckpoint ?: return
        val now = read() ?: return
        if (proofsOnlyMoved(now, reset)) state.compareAndSet(done, done.copy(resetCheckpoint = now, unified = null))
    }

    /**
     * [now] moved [base]'s alias proof clock forward and nothing else a Library compares or orders resets by: the same
     * generation, head, choices, folders, membership and browse clock (INV-873).
     */
    internal fun proofsOnlyMoved(now: LibraryChangeStamp, base: LibraryChangeStamp): Boolean =
        now.aliasClock > base.aliasClock && now.browseClock == base.browseClock &&
            now.copy(aliasClock = base.aliasClock).against(base) == LibraryChange.Unchanged

    /** Optional completion details may be nullable. Cancellation and fatal failures never become a successful finish. */
    private suspend fun <T> finishRead(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    /** Stop keeps what the scan finished (baseline 35); the result arrives through [finished]. */
    fun stop(context: Context, expected: String? = owner) {
        if (expected != owner) return
        if (expected == null) {
            maintenanceJob.getAndSet(null)?.cancel()
            controller?.stopBackgroundMaintenance()
            return
        }
        if (!admission.requestStop(expected)) return
        val app = context.applicationContext
        scope.launch {
            admission.stopIfOwned(expected) {
                maintenanceJob.getAndSet(null)?.cancel()
                controller(app).stop()
            }
        }
    }
}
