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
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ordered operator-only normal-app phases on the separately prepared tiny synthetic library; no game launches. */
@RunWith(AndroidJUnit4::class)
class SystemsSwitch815Test {
    @get:Rule val ui815 = createAndroidComposeRule<MainActivity>()
    private val instrumentation815 = InstrumentationRegistry.getInstrumentation()
    private val context815 get() = instrumentation815.targetContext
    private var touch815: Boolean? = null

    @Before fun require815() {
        assertEquals("com.goldenageretro.launcher.proof", context815.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("systems815-mode"))
        ui815.waitUntil(20_000) { library815() }
        touch815 = ui815.runOnIdle { ui815.activity.window.decorView.isInTouchMode }
        instrumentation815.setInTouchMode(false); instrumentation815.waitForIdleSync()
    }

    @After fun restore815() { touch815?.let { instrumentation815.setInTouchMode(it) } }
    private fun text815(id815: Int) = context815.getString(id815)
    private fun button815(id815: Int) = hasText(text815(id815), ignoreCase = true) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun shown815(id815: Int) =
        ui815.onAllNodes(hasText(text815(id815), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
    private fun library815() = ui815.onAllNodes(hasText(text815(R.string.library)) and isSelected() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size == 1
    private fun identity815(id815: Int) = SemanticsMatcher("observed node identity") { it.id == id815 }
    private fun focus815(id815: Int) {
        val target815 = button815(id815) and isFocused()
        ui815.waitUntil(5_000) { ui815.onAllNodes(target815).fetchSemanticsNodes().size == 1 }
        ui815.onNode(target815).assertIsDisplayed()
    }

    private fun event815(code815: Int, action815: Int, down815: Long, flags815: Int = 0, meta815: Int = 0) {
        val source815 = when (code815) {
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER -> InputDevice.SOURCE_DPAD
            KeyEvent.KEYCODE_TAB -> InputDevice.SOURCE_KEYBOARD
            else -> InputDevice.SOURCE_GAMEPAD
        }
        instrumentation815.sendKeySync(KeyEvent(down815, SystemClock.uptimeMillis(), action815, code815, 0, meta815,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags815, source815))
        instrumentation815.waitForIdleSync(); ui815.waitForIdle()
    }

    private fun press815(code815: Int, meta815: Int = 0) {
        val down815 = SystemClock.uptimeMillis()
        event815(code815, KeyEvent.ACTION_DOWN, down815, meta815 = meta815)
        event815(code815, KeyEvent.ACTION_UP, down815, meta815 = meta815)
    }

    private fun open815(): Int {
        press815(KeyEvent.KEYCODE_BUTTON_START)
        ui815.waitUntil(5_000) { shown815(R.string.quick_title) }
        focus815(R.string.reel_title); press815(KeyEvent.KEYCODE_BUTTON_A)
        ui815.waitUntil(15_000) { !shown815(R.string.quick_title) && shown815(R.string.reel_spin) }
        focus815(R.string.reel_spin)
        val spin815 = ui815.onNode(button815(R.string.reel_spin)).fetchSemanticsNode().boundsInRoot
        val systems815 = ui815.onNode(button815(R.string.reels_systems)).fetchSemanticsNode().boundsInRoot
        val direction815 = when {
            systems815.bottom <= spin815.top -> KeyEvent.KEYCODE_DPAD_UP
            systems815.top >= spin815.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
            systems815.center.x > spin815.center.x -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> KeyEvent.KEYCODE_DPAD_LEFT
        }
        press815(direction815); focus815(R.string.reels_systems)
        val oldClose815 = ui815.onNode(button815(R.string.reel_close)).fetchSemanticsNode().id
        press815(KeyEvent.KEYCODE_BUTTON_A)
        ui815.waitUntil(10_000) { shown815(R.string.reels_title) }
        val new815 = ui815.onAllNodes(button815(R.string.reel_close)).fetchSemanticsNodes()
            .filter { it.id != oldClose815 }
        assertEquals("one actual newly composed Systems Close", 1, new815.size)
        val close815 = new815.single().id
        ui815.waitUntil(5_000) {
            ui815.onAllNodes(identity815(close815) and isFocused()).fetchSemanticsNodes().size == 1
        }
        ui815.onNode(identity815(close815)).assertIsDisplayed()
        return close815
    }

    private fun returned815() {
        ui815.waitUntil(5_000) { !shown815(R.string.reels_title) && shown815(R.string.reel_spin) && library815() }
        focus815(R.string.reels_systems)
    }


    private fun row815(system815: String) = hasText(ReelLabels.platform(system815)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private fun state815(system815: String, on815: Boolean) = row815(system815) and
        SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState,
            if (on815) ToggleableState.On else ToggleableState.Off) and
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            text815(if (on815) R.string.reels_switch_on else R.string.reels_switch_off))

    private fun expected815(nes815: Boolean, mega815: Boolean) {
        ui815.waitUntil(10_000) {
            ui815.onAllNodes(state815("nes", nes815)).fetchSemanticsNodes().size == 1 &&
                ui815.onAllNodes(state815("mega-drive", mega815)).fetchSemanticsNodes().size == 1 &&
                !shown815(R.string.reels_keeping)
        }
        assertEquals(2, ui815.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .fetchSemanticsNodes().size)
        ui815.onNode(state815("nes", nes815)).assertIsDisplayed()
        ui815.onNode(state815("mega-drive", mega815)).assertIsDisplayed()
        assertTrue(!shown815(R.string.reels_retry) && !shown815(R.string.reels_switches_unreadable))
    }

    private fun navigate815(system815: String) {
        val matcher815 = row815(system815) and isFocused()
        repeat(3) {
            if (ui815.onAllNodes(matcher815).fetchSemanticsNodes().size == 1) return
            press815(KeyEvent.KEYCODE_TAB)
        }
        assertEquals("bounded real Tab navigation reaches " + system815, 1,
            ui815.onAllNodes(matcher815).fetchSemanticsNodes().size)
    }

    private fun reopen815() {
        press815(KeyEvent.KEYCODE_BACK); returned815(); press815(KeyEvent.KEYCODE_BUTTON_A)
        ui815.waitUntil(5_000) { shown815(R.string.reels_title) }
    }

    @Test fun aControllerSwitchesKeepWithoutSaveAndCancellationIsInert() {
        println("SYSTEMS815_PHASE_A pid=" + android.os.Process.myPid())
        open815(); expected815(nes815 = true, mega815 = true); navigate815("nes")
        val down815 = SystemClock.uptimeMillis()
        event815(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down815)
        expected815(nes815 = true, mega815 = true)
        event815(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, down815, KeyEvent.FLAG_CANCELED)
        expected815(nes815 = true, mega815 = true)
        press815(KeyEvent.KEYCODE_BUTTON_A); expected815(nes815 = false, mega815 = true)
        navigate815("mega-drive"); press815(KeyEvent.KEYCODE_BUTTON_A)
        expected815(nes815 = false, mega815 = false); reopen815()
        expected815(nes815 = false, mega815 = false)
    }

    @Test fun bColdChoicesSurviveAndTouchEditSurvivesActivityRecreation() {
        println("SYSTEMS815_PHASE_B pid=" + android.os.Process.myPid())
        open815(); expected815(nes815 = false, mega815 = false)
        ui815.onNode(row815("nes")).performTouchInput { click() }
        expected815(nes815 = true, mega815 = false)
        press815(KeyEvent.KEYCODE_BACK); returned815(); press815(KeyEvent.KEYCODE_BACK)
        ui815.waitUntil(5_000) { !shown815(R.string.reel_spin) && library815() }
        ui815.activityRule.scenario.recreate()
        ui815.waitUntil(15_000) { library815() }
        instrumentation815.setInTouchMode(false); instrumentation815.waitForIdleSync()
        open815(); expected815(nes815 = true, mega815 = false)
    }

    @Test fun cColdTouchChoiceAndCenterRestoreAreKept() {
        println("SYSTEMS815_PHASE_C pid=" + android.os.Process.myPid())
        open815(); expected815(nes815 = true, mega815 = false)
        navigate815("mega-drive"); press815(KeyEvent.KEYCODE_DPAD_CENTER)
        expected815(nes815 = true, mega815 = true); reopen815()
        expected815(nes815 = true, mega815 = true)
    }
}
