/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hold to clear (IMPLEMENTATION-BASELINE-37). Doug chose "Hold to confirm + Undo" for the destructive clear, and his
 * attack-vector rule says button mashing must never add up to a confirmation (AV-02).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HoldToConfirmTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000_000)
    private val confirmed = AtomicInteger()

    private fun show() {
        ui.activityRule.scenario.onActivity { it.setContent {
            Column { HoldToConfirm("Hold to clear", theme, clock = { now.get() }) { confirmed.incrementAndGet() } }
        } }
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasText("Hold to clear")).fetchSemanticsNodes().isNotEmpty() }
    }
    private val button get() = ui.onNodeWithText("Hold to clear")
    /** Runs the hold loop's 16 ms samples on the test's frame clock so it observes the controlled time. */
    private fun settle() { ui.mainClock.advanceTimeBy(96) }

    @Test fun aTapOrTenFastTapsNeverConfirm() {
        show()
        repeat(10) {
            button.performTouchInput { down(center) }
            settle(); now.addAndGet(150); settle()
            button.performTouchInput { up() }
            settle()
        }
        assertEquals("1.5 s of taps never adds up to a hold", 0, confirmed.get())
    }

    @Test fun aTwoSecondHoldConfirmsOnceAndKeepingItHeldNeverRepeats() {
        show()
        button.performTouchInput { down(center) }
        settle(); now.addAndGet(2_000); settle()
        assertEquals(1, confirmed.get())
        now.addAndGet(5_000); settle()
        assertEquals("a held finger confirms once", 1, confirmed.get())
        button.performTouchInput { up() }
    }

    @Test fun releasingEarlyCancels() {
        show()
        button.performTouchInput { down(center) }
        settle(); now.addAndGet(1_900); settle()
        button.performTouchInput { up() }
        settle(); now.addAndGet(500); settle()
        assertEquals(0, confirmed.get())
    }

    @Test fun holdingTheControllerConfirmKeyConfirms() {
        show()
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        button.performKeyInput { keyDown(Key.Enter) }
        settle(); now.addAndGet(2_000); settle()
        assertEquals(1, confirmed.get())
        button.performKeyInput { keyUp(Key.Enter) }
    }
}
