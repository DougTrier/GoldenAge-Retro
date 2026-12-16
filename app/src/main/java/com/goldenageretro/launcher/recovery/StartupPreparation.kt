/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.Context
import com.goldenageretro.hardware.StartupLevel
import com.goldenageretro.launcher.ScanSession
import com.goldenageretro.launcher.launch.ConvertedJavaGames
import com.goldenageretro.launcher.launch.RetroArchSystemFolder
import com.goldenageretro.persistence.KnownGoodGeneration
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.Theme
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One counted attempt, prepared behind the compiled shell (baseline260; INV-23). */
internal sealed interface PreparedStartup {
    data class Recovery(val guard: StartupGuard?) : PreparedStartup
    data class Ready(
        val guard: StartupGuard,
        val directory: File,
        val theme: Theme,
        val paused: Boolean,
        val folders: LibraryFolderSelection,
        val scans: LibraryScanController,
        val review: NeedsReviewService?,
    ) : PreparedStartup
}

/** One foreground start's admission token; stop retires unsent verification without interrupting an accepted writer. */
internal class StartupVerification {
    private val current = AtomicBoolean(true)
    fun retire() { current.set(false) }
    fun claim(): Boolean = current.compareAndSet(true, false)
}

/**
 * Serializes the counter, accepted restoration and verified-start acknowledgment before normal consumers open.
 * Only the accepted core restoration finishes after its screen leaves; no external activity is opened here.
 */
internal object StartupPreparation {
    private val lock = Mutex()
    private var prepared: PreparedStartup? = null
    private var verified: PreparedStartup.Ready? = null
    private val restoreInProgress = MutableStateFlow(false)
    val restoring = restoreInProgress.asStateFlow()

    suspend fun prepare(context: Context): PreparedStartup = withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            prepared?.let { return@withLock it }
            var guard: StartupGuard? = null
            try {
                val app = context.applicationContext
                val directory = app.noBackupFilesDir
                // A recording or play the last process could not finish leaves nothing heard behind, before any screen of
                // this process can record or play (INV-162, INV-323; baseline540). It never throws.
                com.goldenageretro.bbs.android.VoiceLeftovers.discard(app.cacheDir)
                // Leftovers of interrupted writes and an oversized temporary folder (IMP-14.02); never fails a start.
                try { com.goldenageretro.launcher.storage.StorageCare.sweep(app) } catch (_: Exception) { }
                guard = StartupGuard(directory)
                val level = StartupOnce.level ?: guard.begin().also { StartupOnce.level = it }
                if (level == StartupLevel.Minimal) return@withLock recovery(guard)
                if (level == StartupLevel.LastKnownGood && !StartupOnce.restored) {
                    // Core recovery owns atomic publication; keep its acknowledgment with that operation, never replay it.
                    val restored = withContext(NonCancellable) {
                        restoreInProgress.value = true
                        try {
                            val result = KnownGoodGeneration.rollBack(app, directory)
                            val accepted = result is KnownGoodGeneration.RollBack.Restored ||
                                result is KnownGoodGeneration.RollBack.CopyRestored ||
                                result == KnownGoodGeneration.RollBack.NothingOlder
                            StartupOnce.restored = accepted
                            if (!accepted) recovery(guard)
                            accepted
                        } finally {
                            restoreInProgress.value = false
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!restored) return@withLock recovery(guard)
                }
                currentCoroutineContext().ensureActive()
                // After three good starts of an update, its rollback copy is released before anything opens the store
                // (Doug, 2026-10-25; INV-612). Only on a normal start; it refuses on anything unsure and never fails a start.
                if (level == StartupLevel.Normal) KnownGoodGeneration.releaseWhenDue(app, directory)
                // The person's appearance (IMP-08.04) is read only on a normal start; a shedding start shows the bundled theme.
                if (level == StartupLevel.Normal) {
                    try { com.goldenageretro.launcher.appearance.Appearance.load(app) } catch (_: Exception) { }
                }
                val theme = StartupShedding.theme(level)
                val paused = StartupShedding.libraryPaused(level)
                val folders = LibraryFolderSelection.open(app) { uri ->
                    RetroArchSystemFolder.ownsReadGrant(app, uri) ||
                        ConvertedJavaGames.ownsReadGrant(app, uri) ||
                        com.goldenageretro.launcher.hop.HopCrate.ownsReadGrant(app, uri)
                }
                // Facades open lazily: read durable state before UI coroutines can encounter a migration failure.
                if (folders.readiness() == LibraryFolderReadiness.Unavailable) return@withLock recovery(guard)
                currentCoroutineContext().ensureActive()
                val scans = ScanSession.controller(app)
                val review = if (paused) null else NeedsReviewService.open(app)
                PreparedStartup.Ready(guard, directory, theme, paused, folders, scans, review).also { prepared = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recovery(guard)
            }
        }
    }

    /** An explicit retry is acknowledged before a new attempt can count or open anything. */
    suspend fun retry(context: Context, recovery: PreparedStartup.Recovery): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if (prepared != null && prepared !== recovery) return@withLock false
            val guard = recovery.guard ?: try {
                StartupGuard(context.applicationContext.noBackupFilesDir)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock false
            }
            if (!guard.oneMoreTry()) return@withLock false
            // The durable retry was accepted even if its activity stops before delivery; no automatic recreation.
            prepared = null
            verified = null
            StartupOnce.level = null
            true
        }
    }

    /**
     * Called only after the current normal frame, while in front; a stale attempt cannot clear a later failure counter.
     * The claim is taken at once, while the frame is still in front, and the health read then finishes even if the
     * person leaves (INV-629): on the Odin that read waited behind the Library's first load, and a Play pressed in the
     * meantime cancelled it, so every quick start counted as failed and a few in a row opened recovery (Oct 27 run).
     */
    suspend fun verified(context: Context, ready: PreparedStartup.Ready, owner: StartupVerification) = withContext(Dispatchers.IO) {
        if (!owner.claim()) return@withContext
        withContext(NonCancellable) { lock.withLock {
            if (prepared !== ready || verified === ready) return@withLock
            try {
                val healthy = ready.folders.readiness() != LibraryFolderReadiness.Unavailable
                if (healthy && prepared === ready && ready.guard.succeeded()) {
                    verified = ready
                    // A recorded verified start counts toward releasing the rollback copy an update kept (INV-612).
                    if (KnownGoodGeneration.record(context.applicationContext, ready.directory)) {
                        KnownGoodGeneration.countGoodStart(ready.directory)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A refused health/reset stays unverified. Marker recording can fail after an acknowledged reset;
                // do not claim a new known-good generation or repeat an external action in either case.
            }
        } }
    }

    suspend fun failed(ready: PreparedStartup.Ready): PreparedStartup.Recovery = withContext(Dispatchers.IO) {
        lock.withLock {
            if (prepared === ready) recovery(ready.guard)
            else prepared as? PreparedStartup.Recovery ?: PreparedStartup.Recovery(ready.guard)
        }
    }

    private fun recovery(guard: StartupGuard?): PreparedStartup.Recovery =
        PreparedStartup.Recovery(guard).also {
            StartupOnce.level = StartupLevel.Minimal
            prepared = it
        }
}
