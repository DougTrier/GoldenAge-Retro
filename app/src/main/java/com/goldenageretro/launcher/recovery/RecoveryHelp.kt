/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.res.Resources
import com.goldenageretro.launcher.ManualCatalog
import com.goldenageretro.launcher.ManualSearchTopics
import com.goldenageretro.launcher.ManualTopic
import com.goldenageretro.launcher.R
import kotlin.coroutines.cancellation.CancellationException

/**
 * Offline help state for the minimal recovery shell (IMPLEMENTATION-BASELINE-260; INV-50).
 *
 * Safely loads the resource-only manual catalog without initializing databases, preferences,
 * network, or themes. Provides an always-compiled fallback topic if resource catalog creation fails.
 * Cancellation is rethrown first; fatal Errors propagate naturally.
 */
internal object RecoveryHelp {

    /** Fallback topic guaranteed to exist even if string catalog resources cannot be parsed. */
    val FALLBACK_TOPIC = ManualTopic(
        id = "recovery.fallback",
        title = "What is safe mode?",
        body = "Goldenage Retro entered safe mode because it had trouble starting normally. " +
            "Goldenage does not delete your game or save files to recover.\n\n" +
            "While in safe mode, you can:\n" +
            "• Choose 'Try Goldenage again' to attempt a normal start.\n" +
            "• Choose 'Change Home app' to select a different launcher so you can keep using your handheld.\n" +
            "• Open Android settings or App info to manage applications. Note: using Android to clear app data removes settings and caches.\n" +
            "• Open an installed application directly using 'Open an app'."
    )

    /**
     * Reads the bundled manual catalog off-main.
     * Returns the list of topics from [ManualCatalog.Ready], or a single fallback topic on failure.
     */
    fun loadTopics(resources: Resources): List<ManualTopic> {
        return try {
            when (val catalog = ManualSearchTopics.catalog(resources)) {
                is ManualCatalog.Ready -> catalog.index.topics
                is ManualCatalog.Invalid -> fallback(resources)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fallback(resources)
        }
    }

    private fun fallback(resources: Resources): List<ManualTopic> = listOf(FALLBACK_TOPIC.copy(
        title = safeString(resources, R.string.recovery_help_fallback_title, FALLBACK_TOPIC.title),
        body = safeString(resources, R.string.recovery_help_fallback_body, FALLBACK_TOPIC.body)
    ))
}
