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
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual empty Systems panel, raw keys, observed node identity; never edits switches or spins a reel. */
@RunWith(AndroidJUnit4::class)
class SystemsModal814Test {
    @get:Rule val ui814 = createAndroidComposeRule<MainActivity>()
    private val instrumentation814 = InstrumentationRegistry.getInstrumentation()
    private val context814 get() = instrumentation814.targetContext
    private var touch814: Boolean? = null

    @Before fun require814() {
        assertEquals("com.goldenageretro.launcher.proof", context814.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("systems814-mode"))
        ui814.waitUntil(20_000) { library814() }
        touch814 = ui814.runOnIdle { ui814.activity.window.decorView.isInTouchMode }
        instrumentation814.setInTouchMode(false); instrumentation814.waitForIdleSync()
    }

    @After fun restore814() { touch814?.let { instrumentation814.setInTouchMode(it) } }
    private fun text814(id814: Int) = context814.getString(id814)
    private fun button814(id814: Int) = hasText(text814(id814), ignoreCase = true) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun shown814(id814: Int) =
        ui814.onAllNodes(hasText(text814(id814), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
    private fun library814() = ui814.onAllNodes(hasText(text814(R.string.library)) and isSelected() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size == 1
    private fun identity814(id814: Int) = SemanticsMatcher("observed node identity") { it.id == id814 }
    private fun focus814(id814: Int) {
        val target814 = button814(id814) and isFocused()
        ui814.waitUntil(5_000) { ui814.onAllNodes(target814).fetchSemanticsNodes().size == 1 }
        ui814.onNode(target814).assertIsDisplayed()
    }

    private fun event814(code814: Int, action814: Int, down814: Long, flags814: Int = 0, meta814: Int = 0) {
        val source814 = when (code814) {
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER -> InputDevice.SOURCE_DPAD
            KeyEvent.KEYCODE_TAB -> InputDevice.SOURCE_KEYBOARD
            else -> InputDevice.SOURCE_GAMEPAD
        }
        instrumentation814.sendKeySync(KeyEvent(down814, SystemClock.uptimeMillis(), action814, code814, 0, meta814,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags814, source814))
        instrumentation814.waitForIdleSync(); ui814.waitForIdle()
    }

    private fun press814(code814: Int, meta814: Int = 0) {
        val down814 = SystemClock.uptimeMillis()
        event814(code814, KeyEvent.ACTION_DOWN, down814, meta814 = meta814)
        event814(code814, KeyEvent.ACTION_UP, down814, meta814 = meta814)
    }

    private fun open814(): Int {
        press814(KeyEvent.KEYCODE_BUTTON_START)
        ui814.waitUntil(5_000) { shown814(R.string.quick_title) }
        focus814(R.string.reel_title); press814(KeyEvent.KEYCODE_BUTTON_A)
        ui814.waitUntil(15_000) { !shown814(R.string.quick_title) && shown814(R.string.reel_empty) }
        focus814(R.string.reel_spin)
        val spin814 = ui814.onNode(button814(R.string.reel_spin)).fetchSemanticsNode().boundsInRoot
        val systems814 = ui814.onNode(button814(R.string.reels_systems)).fetchSemanticsNode().boundsInRoot
        val direction814 = when {
            systems814.bottom <= spin814.top -> KeyEvent.KEYCODE_DPAD_UP
            systems814.top >= spin814.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
            systems814.center.x > spin814.center.x -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> KeyEvent.KEYCODE_DPAD_LEFT
        }
        press814(direction814); focus814(R.string.reels_systems)
        val oldClose814 = ui814.onNode(button814(R.string.reel_close)).fetchSemanticsNode().id
        press814(KeyEvent.KEYCODE_BUTTON_A)
        ui814.waitUntil(10_000) { shown814(R.string.reels_title) }
        val new814 = ui814.onAllNodes(button814(R.string.reel_close)).fetchSemanticsNodes()
            .filter { it.id != oldClose814 }
        assertEquals("one actual newly composed Systems Close", 1, new814.size)
        val close814 = new814.single().id
        ui814.waitUntil(5_000) {
            ui814.onAllNodes(identity814(close814) and isFocused()).fetchSemanticsNodes().size == 1
        }
        ui814.onNode(identity814(close814)).assertIsDisplayed()
        return close814
    }

    private fun returned814() {
        ui814.waitUntil(5_000) { !shown814(R.string.reels_title) && shown814(R.string.reel_empty) && library814() }
        focus814(R.string.reels_systems)
    }

    @Test fun aAClosesOnlySystemsOnReleaseAndRestoresItsOpener() {
        val activity814 = ui814.activity; val task814 = activity814.taskId
        open814()
        val down814 = SystemClock.uptimeMillis()
        event814(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down814)
        assertTrue(shown814(R.string.reels_title))
        event814(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, down814)
        returned814(); assertSame(activity814, ui814.activity); assertEquals(task814, ui814.activity.taskId)
    }

    @Test fun bBackRestoresTheOpenerAndCanReopenWithoutTouch() {
        open814(); press814(KeyEvent.KEYCODE_BACK); returned814()
        press814(KeyEvent.KEYCODE_BUTTON_A)
        ui814.waitUntil(5_000) { shown814(R.string.reels_title) }
        press814(KeyEvent.KEYCODE_BACK); returned814()
    }

    @Test fun cDirectionalAndTabFocusCannotLeaveTheEmptyModal() {
        val close814 = open814()
        val moves814 = listOf(KeyEvent.KEYCODE_DPAD_UP to 0, KeyEvent.KEYCODE_DPAD_DOWN to 0,
            KeyEvent.KEYCODE_DPAD_LEFT to 0, KeyEvent.KEYCODE_DPAD_RIGHT to 0,
            KeyEvent.KEYCODE_TAB to 0, KeyEvent.KEYCODE_TAB to KeyEvent.META_SHIFT_ON)
        for ((key814, meta814) in moves814) {
            press814(key814, meta814)
            assertEquals("Systems focus after " + KeyEvent.keyCodeToString(key814), 1,
                ui814.onAllNodes(identity814(close814) and isFocused()).fetchSemanticsNodes().size)
            ui814.onNode(identity814(close814)).assertIsDisplayed()
            assertTrue(shown814(R.string.reels_title))
        }
    }

    @Test fun dCancelledAStaysInSystemsAndFreshCenterClosesLocally() {
        val close814 = open814(); val down814 = SystemClock.uptimeMillis()
        event814(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down814)
        event814(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, down814, KeyEvent.FLAG_CANCELED)
        assertTrue(shown814(R.string.reels_title))
        assertEquals(1, ui814.onAllNodes(identity814(close814) and isFocused()).fetchSemanticsNodes().size)
        press814(KeyEvent.KEYCODE_DPAD_CENTER); returned814()
    }
}
