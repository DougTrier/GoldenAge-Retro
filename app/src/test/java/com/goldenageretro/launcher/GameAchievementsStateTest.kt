/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.keys.RaGameOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869: one game view's RetroAchievements progress, asked only on a press (IMP-26.06). */
class GameAchievementsStateTest {
    private val achievements = GameAchievementsState()

    @Test
    fun nothingIsSaidBeforeAnyPress() {
        assertNull(achievements.line())
        assertTrue(achievements.canAsk)
    }

    @Test
    fun anAskSaysSoForgetsTheOlderAnswerAndAllowsNoSecond() {
        achievements.finished(RaGameOutcome.NotFound)
        achievements.started()
        assertNull("the older answer is forgotten", achievements.outcome)
        assertEquals(AchievementsLine.Text(R.string.ra_game_asking), achievements.line())
        assertFalse("one ask at a time", achievements.canAsk)
    }

    @Test
    fun progressIsShownAndAGameWithNoneSaysSo() {
        achievements.started()
        achievements.finished(RaGameOutcome.Progress(achieved = 3, total = 12))
        assertFalse(achievements.asking)
        assertTrue(achievements.canAsk)
        assertEquals(AchievementsLine.Progress(3, 12), achievements.line())
        achievements.finished(RaGameOutcome.Progress(achieved = 0, total = 0))
        assertEquals(AchievementsLine.Text(R.string.ra_game_none), achievements.line())
    }

    @Test
    fun eachReasonForNoProgressHasItsOwnLine() {
        val lines = mapOf(
            RaGameOutcome.NotSignedIn to R.string.ra_game_not_signed_in,
            RaGameOutcome.NoSystem to R.string.ra_game_no_system,
            RaGameOutcome.NotFound to R.string.ra_game_not_found,
            RaGameOutcome.WrongKey to R.string.ra_wrong_key,
            RaGameOutcome.Unavailable to R.string.ra_unavailable,
        )
        for ((answer, text) in lines) {
            achievements.finished(answer)
            assertEquals("$answer", AchievementsLine.Text(text), achievements.line())
        }
    }
}
