/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-527 (baseline 610): the Menu/Start control opens Quick actions on its first press after a start, before anything on
 * the screen is focused. Found on the Odin, October 14: the first Start only moved focus onto a card, and no menu opened.
 */
@RunWith(AndroidJUnit4::class)
class QuickActionsFirstPressTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shown(label: String) = ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun press(code: Int) {
        val down = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
        instrumentation.sendKeySync(KeyEvent(down, down + 80, KeyEvent.ACTION_UP, code, 0))
        instrumentation.waitForIdleSync()
    }

    @Test fun theFirstStartAfterAStartOpensQuickActions() {
        val library = hasText(context.getString(R.string.library)) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        // The case found: nothing focused yet, so only the activity hears the key.
        val focusedBefore = ui.onAllNodes(isFocused()).fetchSemanticsNodes().size
        press(KeyEvent.KEYCODE_BUTTON_START)
        ui.waitUntil(5_000) { shown(context.getString(R.string.quick_title)) }
        assertTrue("Quick actions opened on the first Start ($focusedBefore focused before)", shown(context.getString(R.string.quick_title)))
        press(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !shown(context.getString(R.string.quick_title)) }
    }

    /**
     * Baseline 1101: after a touch (touch mode), Start opened Quick actions but the first A/Center did nothing, because the
     * first action could not take focus in touch mode; the second press opened Random game. Found by the emulator
     * capture run, November 2 (three of three after a tap).
     */
    @Test fun aTouchThenStartThenOnePressOpensRandomGame() {
        val library = hasText(context.getString(R.string.library)) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(library)[0].performClick()
        // performClick reaches the view directly and leaves the window out of touch mode; a finger on the screen puts
        // it there, as the adb tap that found this did.
        instrumentation.setInTouchMode(true)
        ui.waitForIdle()
        press(KeyEvent.KEYCODE_BUTTON_START)
        ui.waitUntil(5_000) { shown(context.getString(R.string.quick_title)) }
        // A person's A comes a moment after the menu shows; before the fix focus never landed here at all.
        val first = hasText(context.getString(R.string.reel_title)) and isFocused()
        val focused = runCatching { ui.waitUntil(2_000) { ui.onAllNodes(first).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        // The panel draws its Spin control in capitals ("SPIN").
        val spin = context.getString(R.string.reel_spin)
        val panel = { ui.onAllNodes(hasText(spin, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
        runCatching { ui.waitUntil(5_000) { panel() } }
        assertTrue("one press after a touch opens Random game (Random game focused first: $focused; menu still shown: " +
            "${shown(context.getString(R.string.quick_title))})", panel())
        press(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !panel() }
    }

    @Test fun menuDoesTheSame() {
        val library = hasText(context.getString(R.string.library)) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        press(KeyEvent.KEYCODE_MENU)
        ui.waitUntil(5_000) { shown(context.getString(R.string.quick_title)) }
        press(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !shown(context.getString(R.string.quick_title)) }
    }
}
