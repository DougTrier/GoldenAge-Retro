/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome

/**
 * One game's scrape on its view (Doug, 2026-09-28: "the ability to just scrape that one game from the card"; baseline
 * 260 C3, INV-657, INV-659): the step under way, how far a big file has been read, what the last lookup or fetch came
 * to, whether a lookup found the game while another window owned input, and the chooser offered. Memory only; the
 * screen keeps which lookup owns the work and puts an offer back after a rebuild.
 */
internal class GameScrapeState {
    /** The step under way (asking ScreenScraper, or fetching), as its line's text, or null when nothing runs. */
    @get:StringRes
    var working by mutableStateOf<Int?>(null)
        private set

    /** How much of a big game file has been read for its fingerprints, or null. */
    var readPercent by mutableStateOf<Int?>(null)
        private set

    /** What the last lookup or fetch came to, or null. */
    var outcome by mutableStateOf<ScrapeOutcome?>(null)
        private set

    /** A lookup found the game while another window owned input, so no chooser was put over it. */
    var setAside by mutableStateOf(false)
        private set

    /** What ScreenScraper has for the game, shown in the chooser until the person picks, or null. */
    var offer by mutableStateOf<ScrapeLookup.Found?>(null)
        private set

    /** A lookup begins: asking, with no older outcome or set-aside note. */
    fun lookupStarted() {
        working = R.string.scrape_asking
        outcome = null
        setAside = false
    }

    /** The lookup has read [percent] of a big file. */
    fun reading(percent: Int) {
        readPercent = percent
    }

    /** The lookup found the game: the chooser opens only when the view [ownsInput], else it is set aside. */
    fun found(found: ScrapeLookup.Found, ownsInput: Boolean): Boolean {
        if (ownsInput) offer = found else setAside = true
        return ownsInput
    }

    /** The lookup stopped with [result]. */
    fun stopped(result: ScrapeOutcome) {
        outcome = result
    }

    /** Nothing runs any more. */
    fun idle() {
        working = null
        readPercent = null
    }

    /** A fetch begins from the chooser: it closes, and the line says it is working. */
    fun fetchStarted() {
        offer = null
        working = R.string.scrape_working
        setAside = false
    }

    /** A fetch still runs (seen again after a rebuild): the line says so, unless another step is shown. */
    fun fetchRunning() {
        if (working == null) working = R.string.scrape_working
    }

    /** A fetch ended with [result], when it left one. */
    fun fetchDone(result: ScrapeOutcome?) {
        result?.let { outcome = it }
        idle()
    }

    /** The chooser for [found] closes, if it is still the one offered. */
    fun cancel(found: ScrapeLookup.Found) {
        if (offer === found) offer = null
    }

    /** A rebuilt view puts back the chooser that was open, unless one is open already. */
    fun restore(held: ScrapeLookup.Found) {
        if (offer == null) offer = held
    }

    /** Which line the view shows for the scrape, in order: reading, a step under way, set aside, the outcome. */
    fun line(): ScrapeLine? {
        val percent = readPercent
        val step = working
        val result = outcome
        return when {
            step == R.string.scrape_asking && percent != null && percent < 100 -> ScrapeLine.Reading(percent)
            step != null -> ScrapeLine.Working(step)
            setAside -> ScrapeLine.SetAside
            result == null -> null
            else -> ScrapeLine.Result(result)
        }
    }
}

/** The scrape's line on the game view. */
internal sealed interface ScrapeLine {
    /** A big file is being read: [percent] done. */
    data class Reading(val percent: Int) : ScrapeLine

    /** A step is under way; [text] says which. */
    data class Working(@StringRes val text: Int) : ScrapeLine

    /** A lookup found the game while another window owned input. */
    data object SetAside : ScrapeLine

    /** What the last lookup or fetch came to. */
    data class Result(val outcome: ScrapeOutcome) : ScrapeLine
}
