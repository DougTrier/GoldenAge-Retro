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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal cabinet window, observed focus and raw Android Confirm; never spins or launches a game. */
@RunWith(AndroidJUnit4::class)
class CabinetConfirm812Test {
    @get:Rule val ui812 = createAndroidComposeRule<MainActivity>()
    private val instrumentation812 = InstrumentationRegistry.getInstrumentation()
    private val context812 get() = instrumentation812.targetContext
    private var touch812: Boolean? = null

    @Before fun require812() {
        assertEquals("com.goldenageretro.launcher.proof", context812.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("cabinet812-mode"))
        ui812.waitUntil(20_000) { library812() }
        touch812 = ui812.runOnIdle { ui812.activity.window.decorView.isInTouchMode }
        instrumentation812.setInTouchMode(false)
        instrumentation812.waitForIdleSync()
    }

    @After fun restore812() { touch812?.let { instrumentation812.setInTouchMode(it) } }

    private fun text812(id812: Int) = context812.getString(id812)
    private fun button812(id812: Int) = hasText(text812(id812), ignoreCase = true) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun shown812(id812: Int) =
        ui812.onAllNodes(hasText(text812(id812), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
    private fun library812() = ui812.onAllNodes(hasText(text812(R.string.library)) and isSelected() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size == 1
    private fun focused812(id812: Int) = ui812.onAllNodes(button812(id812) and isFocused())
        .fetchSemanticsNodes().size == 1

    private fun event812(code812: Int, action812: Int, down812: Long, flags812: Int = 0) {
        val source812 = if (code812 in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER)
            InputDevice.SOURCE_DPAD else InputDevice.SOURCE_GAMEPAD
        instrumentation812.sendKeySync(KeyEvent(down812, SystemClock.uptimeMillis(), action812, code812, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags812, source812))
        instrumentation812.waitForIdleSync(); ui812.waitForIdle()
    }

    private fun press812(code812: Int) {
        val down812 = SystemClock.uptimeMillis()
        event812(code812, KeyEvent.ACTION_DOWN, down812); event812(code812, KeyEvent.ACTION_UP, down812)
    }

    private fun focus812(id812: Int) {
        ui812.waitUntil(5_000) { focused812(id812) }
        ui812.onNode(button812(id812) and isFocused()).assertIsDisplayed()
    }

    private fun closeTarget812() {
        press812(KeyEvent.KEYCODE_BUTTON_START)
        ui812.waitUntil(5_000) { shown812(R.string.quick_title) }
        focus812(R.string.reel_title); press812(KeyEvent.KEYCODE_BUTTON_A)
        ui812.waitUntil(15_000) { !shown812(R.string.quick_title) && shown812(R.string.reel_empty) }
        focus812(R.string.reel_spin)
        // Toward Close wherever the deck put it: beside Spin and Systems, or wrapped under them on a narrow screen
        // (INV-880); still only bounded real directional presses.
        repeat(3) {
            if (focused812(R.string.reel_close)) return@repeat
            val at812 = ui812.onAllNodes(hasClickAction() and isFocused()).fetchSemanticsNodes().single().boundsInRoot
            val close812 = ui812.onNode(button812(R.string.reel_close)).fetchSemanticsNode().boundsInRoot
            press812(when {
                close812.top >= at812.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
                close812.bottom <= at812.top -> KeyEvent.KEYCODE_DPAD_UP
                close812.center.x > at812.center.x -> KeyEvent.KEYCODE_DPAD_RIGHT
                else -> KeyEvent.KEYCODE_DPAD_LEFT
            })
        }
        focus812(R.string.reel_close)
    }

    private fun closes812(code812: Int) {
        val activity812 = ui812.activity; val task812 = activity812.taskId
        closeTarget812()
        val down812 = SystemClock.uptimeMillis()
        event812(code812, KeyEvent.ACTION_DOWN, down812)
        assertTrue("holding Confirm leaves the cabinet open", shown812(R.string.reel_empty))
        event812(code812, KeyEvent.ACTION_UP, down812)
        ui812.waitUntil(10_000) { !shown812(R.string.reel_empty) && library812() }
        assertSame(activity812, ui812.activity); assertEquals(task812, ui812.activity.taskId)
    }

    @Test fun aRawAClosesTheFocusedCabinetOnlyOnRelease() = closes812(KeyEvent.KEYCODE_BUTTON_A)

    @Test fun bDpadCenterClosesTheFocusedCabinetOnlyOnRelease() = closes812(KeyEvent.KEYCODE_DPAD_CENTER)

    @Test fun cCancelledAStaysOpenAndAFreshReleaseCloses() {
        val activity812 = ui812.activity; val task812 = activity812.taskId
        closeTarget812()
        val down812 = SystemClock.uptimeMillis()
        event812(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down812)
        event812(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, down812, KeyEvent.FLAG_CANCELED)
        assertTrue(shown812(R.string.reel_empty)); focus812(R.string.reel_close)
        press812(KeyEvent.KEYCODE_BUTTON_A)
        ui812.waitUntil(10_000) { !shown812(R.string.reel_empty) && library812() }
        assertFalse(shown812(R.string.quick_title))
        assertSame(activity812, ui812.activity); assertEquals(task812, ui812.activity.taskId)
    }
}
