/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * INV-ONB-10: Hands-free first-run post-scan orchestrator (Android 11–17+, zero new permissions).
 *
 * Immediately after the very first full ROM scan publishes games, automatically starts
 * non-blocking background Free Box Art (Libretro) once so covers populate live while the user
 * browses or plays. Strictly offline-safe (INV-47): network unavailability pauses cleanly via
 * [FreeArtBatch] with zero blocking dialogs.
 */
internal object FirstRunAutoSetup {
    private const val PREFS_NAME = "goldenage_first_run_auto_setup"
    private const val KEY_AUTO_ART_STARTED = "auto_free_art_started_v1"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun shouldTriggerAutoFreeArt(
        platformScopedScan: Boolean,
        status: LibraryScanStatus,
        alreadyTriggered: Boolean,
        freeArtRunning: Boolean,
    ): Boolean = !platformScopedScan &&
        !alreadyTriggered &&
        !freeArtRunning &&
        status is LibraryScanStatus.Published &&
        status.gameCount > 0L

    fun onScanFinished(context: Context, platformId: String?, status: LibraryScanStatus) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val already = prefs.getBoolean(KEY_AUTO_ART_STARTED, false)
        val running = FreeArtBatch.progress.value?.running == true
        if (!shouldTriggerAutoFreeArt(platformId != null, status, already, running)) return
        prefs.edit().putBoolean(KEY_AUTO_ART_STARTED, true).apply()
        scope.launch {
            try {
                val games = LibraryShelf.every(app, LibraryBrowseScope.LIBRARY_VISIBLE, null)
                if (games.isNotEmpty()) {
                    val label = app.getString(R.string.browser_all_platforms)
                    FreeArtBatch.start(app, games, label)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Offline or storage busy: leave library untouched and never surface an error modal.
            }
        }
    }
}
