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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The one scan of this app process (IMPLEMENTATION-BASELINE-38). It outlives the Library page, so browsing Settings or
 * the Manual, or switching to a game, never stops a scan (INV-45 as amended). It never starts one by itself: after
 * process death nothing resumes, and the Library offers Continue.
 */
internal object ScanSession {
    /** A finished scan's outcome and the files it saw, for the Library's closing message. */
    data class Finished(val status: LibraryScanStatus, val files: Long?, val sequence: Long,
        val resetCheckpoint: LibraryChangeStamp? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var controller: LibraryScanController? = null
    private val runningState = MutableStateFlow(false)
    private val finishedState = MutableStateFlow<Finished?>(null)
    val running: StateFlow<Boolean> = runningState
    val finished: StateFlow<Finished?> = finishedState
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

    @Synchronized fun controller(context: Context): LibraryScanController =
        controller ?: LibraryScanController.open(context.applicationContext,
            com.goldenageretro.launcher.apps.AndroidGameList.unifiedLeftOut(context)).also { controller = it }

    private val again = java.util.concurrent.atomic.AtomicBoolean(false)
    private val maintenanceJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)

    /**
     * A scan for a choice just made (INV-797): starts one, or, while one runs, exactly one more right after it, so a
     * choice made while a scan was already reading is applied too. Several requests during one scan make one more.
     */
    fun request(context: Context) {
        if (!runningState.value) { start(context, fresh = false); if (runningState.value) return }
        again.set(true)
        if (!runningState.value && again.getAndSet(false)) start(context, fresh = false)
    }

    /** Starts one scan with its foreground service; a second start while one runs does nothing. */
    fun start(context: Context, fresh: Boolean) {
        launchScan(context) { app -> controller(app).scanGames(fresh) }
    }

    /** Dedicated single-platform rescan (Project Warp Speed); skips every other platform partition. */
    fun startPlatform(context: Context, platformId: String) {
        launchScan(context) { app -> controller(app).scanPlatform(platformId) }
    }

    private fun launchScan(context: Context, run: suspend (Context) -> LibraryScanStatus) {
        val app = context.applicationContext
        if (!runningState.compareAndSet(expect = false, update = true)) return
        maintenanceJob.getAndSet(null)?.cancel()
        controller?.stopBackgroundMaintenance()
        try {
            ScanService.start(app)
        } catch (failure: Throwable) {
            // Submission can fail before a coroutine exists to release this process's scan token.
            runningState.value = false
            throw failure
        }
        accepted.incrementAndGet()
        scope.launch {
            peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            try {
                val status = run(app)
                val successful = status is LibraryScanStatus.Published || status is LibraryScanStatus.UpToDate
                val files = if (successful) finishRead { ScanProgressReader.open(app).lastScanFiles() } else null
                // Capture BEFORE the finish/reset event, independently of UI search scope. This is a reset checkpoint,
                // not evidence that the scan authored every component. Later commits still differ from it (252).
                val checkpoint = if (successful) finishRead {
                    (LibraryShelf.open(app).changeStamp() as? LibraryChangeRead.Current)?.stamp
                } else null
                finishedState.value = Finished(status, files, (finishedState.value?.sequence ?: 0) + 1, checkpoint)
                // The pass after a scan, on its own job; in 1.33.0.0 it only signals the finish (Games stored twice is
                // off, Doug, 2026-11-25), and gathers no proofs.
                if (successful) {
                    if (status is LibraryScanStatus.Published) {
                        GameArt.shared(app).onLibraryChanged()
                    }
                    ContentHashWork.start(app)
                    // Non-blocking background maintenance after the user is already browsing (cancelled if a new scan
                    // or Stop starts)
                    if (!again.get()) {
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
                runningState.value = false
                ScanService.stop(app)
                // A choice made while this scan ran is applied by one more (INV-797).
                if (again.getAndSet(false)) start(app, fresh = false)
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
        if (proofsOnlyMoved(now, reset)) state.compareAndSet(done, done.copy(resetCheckpoint = now))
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
    fun stop(context: Context) {
        val app = context.applicationContext
        maintenanceJob.getAndSet(null)?.cancel()
        controller?.stopBackgroundMaintenance()
        scope.launch { controller(app).stop() }
    }
}
