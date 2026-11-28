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
import com.goldenageretro.launcher.keys.RaGameOutcome

/**
 * One game view's RetroAchievements progress (IMP-26.06), asked only on a press: whether it is asking, and what the
 * last answer was. One ask at a time; a new ask forgets the older answer. Memory only, kept per game; the screen runs
 * the lookup and hands back its answer only while the view still shows the game it asked for.
 */
internal class GameAchievementsState {
    /** A lookup is under way. */
    var asking by mutableStateOf(false)
        private set

    /** The last lookup's answer, or null before any or while one asks. */
    var outcome by mutableStateOf<RaGameOutcome?>(null)
        private set

    /** True when a press may ask: no lookup is under way. */
    val canAsk: Boolean get() = !asking

    /** A lookup begins: the older answer is forgotten. */
    fun started() {
        asking = true
        outcome = null
    }

    /** The lookup answered [answer]. */
    fun finished(answer: RaGameOutcome) {
        outcome = answer
        asking = false
    }

    /** The view's line: asking, the progress, or why there is none; null before any press. */
    fun line(): AchievementsLine? {
        if (asking) return AchievementsLine.Text(R.string.ra_game_asking)
        return when (val answer = outcome) {
            null -> null
            is RaGameOutcome.Progress ->
                if (answer.total > 0) AchievementsLine.Progress(answer.achieved, answer.total)
                else AchievementsLine.Text(R.string.ra_game_none)
            RaGameOutcome.NotSignedIn -> AchievementsLine.Text(R.string.ra_game_not_signed_in)
            RaGameOutcome.NoSystem -> AchievementsLine.Text(R.string.ra_game_no_system)
            RaGameOutcome.NotFound -> AchievementsLine.Text(R.string.ra_game_not_found)
            RaGameOutcome.WrongKey -> AchievementsLine.Text(R.string.ra_wrong_key)
            RaGameOutcome.Unavailable -> AchievementsLine.Text(R.string.ra_unavailable)
        }
    }
}

/** The achievements line on the game view. */
internal sealed interface AchievementsLine {
    /** [achieved] of the game's [total] achievements. */
    data class Progress(val achieved: Int, val total: Int) : AchievementsLine

    /** A fixed line: asking, none, or why there is no progress. */
    data class Text(@StringRes val text: Int) : AchievementsLine
}
