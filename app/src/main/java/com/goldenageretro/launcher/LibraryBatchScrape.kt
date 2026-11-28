/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The Library's scrape of many games (IMP-09, baselines 266 and 276): the chooser offered for a platform's games [O]
 * (the screen's `BatchScrapeOffer`), the platform it was offered for, kept in [platform] as the screen's saved state so
 * a rebuilt view reads the games again and offers the same chooser once more (INV-659); the chooser offered for a
 * captured selection [C] (`CapturedScrapeOffer`); and whether the running scrape's progress panel is open. Memory only
 * apart from [platform].
 */
internal class LibraryBatchScrape<O : Any, C : Any>(private val platform: MutableState<String?>) {
    /** The chooser offered for a platform's games, or null. */
    var offered by mutableStateOf<O?>(null)
        private set

    /** The chooser offered for a captured selection, or null. */
    var captured by mutableStateOf<C?>(null)
        private set

    /** The running scrape's progress panel is open. */
    var progressShown by mutableStateOf(false)
        private set

    /** The platform whose chooser is offered, kept across a rebuild, or null. */
    val offeredFor: String? get() = platform.value

    /** After a rebuild with no menu open ([menuOpen] false): the platform whose menu opens to read its games again. */
    fun reopensMenu(menuOpen: Boolean): String? = platform.value?.takeIf { offered == null && !menuOpen }

    /** True when [id]'s games, read again after a rebuild, should be offered once more. */
    fun reopens(id: String): Boolean = platform.value == id && offered == null

    /** [games] of platform [id] are offered. */
    fun offer(games: O, id: String) {
        offered = games
        platform.value = id
    }

    /** The platform's chooser closes, chosen from or not: nothing is offered again after a rebuild. */
    fun closeOffer() {
        offered = null
        platform.value = null
    }

    /** A captured selection's chooser is offered. */
    fun offerCaptured(selection: C) {
        captured = selection
    }

    /** The captured selection's chooser [selection] closes, if it is still the one offered. */
    fun closeCaptured(selection: C) {
        if (captured === selection) captured = null
    }

    /** The captured selection's chooser goes, whichever it is (it was chosen from, or selecting ended). */
    fun dropCaptured() {
        captured = null
    }

    /** A scrape started: its progress panel opens. */
    fun started() {
        progressShown = true
    }

    /** The progress panel closes (Keep browsing, or Close); the scrape runs on. */
    fun hideProgress() {
        progressShown = false
    }
}
