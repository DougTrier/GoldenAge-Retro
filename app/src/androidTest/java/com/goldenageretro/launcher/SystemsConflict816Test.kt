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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsStatus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Controlled competing public editor, actual stale Main UI and explicit disposition; no private state injection. */
@RunWith(AndroidJUnit4::class)
class SystemsConflict816Test {
    @get:Rule val ui816 = createAndroidComposeRule<MainActivity>()
    private val instrumentation816 = InstrumentationRegistry.getInstrumentation()
    private val context816 get() = instrumentation816.targetContext
    private var touch816: Boolean? = null

    @Before fun require816() {
        assertEquals("com.goldenageretro.launcher.proof", context816.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("systems816-mode"))
        ui816.waitUntil(20_000) { library816() }
        touch816 = ui816.runOnIdle { ui816.activity.window.decorView.isInTouchMode }
        instrumentation816.setInTouchMode(false); instrumentation816.waitForIdleSync()
    }

    @After fun restore816() { touch816?.let { instrumentation816.setInTouchMode(it) } }
    private fun text816(id816: Int) = context816.getString(id816)
    private fun button816(id816: Int) = hasText(text816(id816), ignoreCase = true) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun shown816(id816: Int) =
        ui816.onAllNodes(hasText(text816(id816), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
    private fun library816() = ui816.onAllNodes(hasText(text816(R.string.library)) and isSelected() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size == 1
    private fun identity816(id816: Int) = SemanticsMatcher("observed node identity") { it.id == id816 }
    private fun focus816(id816: Int) {
        val target816 = button816(id816) and isFocused()
        ui816.waitUntil(5_000) { ui816.onAllNodes(target816).fetchSemanticsNodes().size == 1 }
        ui816.onNode(target816).assertIsDisplayed()
    }

    private fun event816(code816: Int, action816: Int, down816: Long, flags816: Int = 0, meta816: Int = 0) {
        val source816 = when (code816) {
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER -> InputDevice.SOURCE_DPAD
            KeyEvent.KEYCODE_TAB -> InputDevice.SOURCE_KEYBOARD
            else -> InputDevice.SOURCE_GAMEPAD
        }
        instrumentation816.sendKeySync(KeyEvent(down816, SystemClock.uptimeMillis(), action816, code816, 0, meta816,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags816, source816))
        instrumentation816.waitForIdleSync(); ui816.waitForIdle()
    }

    private fun press816(code816: Int, meta816: Int = 0) {
        val down816 = SystemClock.uptimeMillis()
        event816(code816, KeyEvent.ACTION_DOWN, down816, meta816 = meta816)
        event816(code816, KeyEvent.ACTION_UP, down816, meta816 = meta816)
    }

    private fun open816(): Int {
        press816(KeyEvent.KEYCODE_BUTTON_START)
        ui816.waitUntil(5_000) { shown816(R.string.quick_title) }
        focus816(R.string.reel_title); press816(KeyEvent.KEYCODE_BUTTON_A)
        ui816.waitUntil(15_000) { !shown816(R.string.quick_title) && shown816(R.string.reel_spin) }
        focus816(R.string.reel_spin)
        val spin816 = ui816.onNode(button816(R.string.reel_spin)).fetchSemanticsNode().boundsInRoot
        val systems816 = ui816.onNode(button816(R.string.reels_systems)).fetchSemanticsNode().boundsInRoot
        val direction816 = when {
            systems816.bottom <= spin816.top -> KeyEvent.KEYCODE_DPAD_UP
            systems816.top >= spin816.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
            systems816.center.x > spin816.center.x -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> KeyEvent.KEYCODE_DPAD_LEFT
        }
        // INV-880: every button of the machine's deck draws its whole label, on a phone held upright too.
        listOf(R.string.reel_spin, R.string.reels_systems, R.string.reel_close).forEach { whole816(it) }
        press816(direction816); focus816(R.string.reels_systems)
        val oldClose816 = ui816.onNode(button816(R.string.reel_close)).fetchSemanticsNode().id
        press816(KeyEvent.KEYCODE_BUTTON_A)
        ui816.waitUntil(10_000) { shown816(R.string.reels_title) }
        val new816 = ui816.onAllNodes(button816(R.string.reel_close)).fetchSemanticsNodes()
            .filter { it.id != oldClose816 }
        assertEquals("one actual newly composed Systems Close", 1, new816.size)
        val close816 = new816.single().id
        ui816.waitUntil(5_000) {
            ui816.onAllNodes(identity816(close816) and isFocused()).fetchSemanticsNodes().size == 1
        }
        ui816.onNode(identity816(close816)).assertIsDisplayed()
        return close816
    }

    /** The button's label laid out without overflow: a squeezed button clips its text, which a click would not show. */
    private fun whole816(id816: Int) {
        val layouts816 = mutableListOf<TextLayoutResult>()
        ui816.onNode(button816(id816)).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            ?.invoke(layouts816)
        assertTrue("${text816(id816)} has its label laid out", layouts816.isNotEmpty())
        // The label's own width against the width it was given (a pixel's rounding allowed): a squeezed button narrows
        // the text's box below the label, which Compose's overflow flag also reports for half a pixel of rounding.
        layouts816.forEach {
            val needs816 = it.multiParagraph.intrinsics.maxIntrinsicWidth
            assertTrue("${text816(id816)} draws its whole label: needs $needs816 px, given ${it.size}, lines " +
                "${it.lineCount}", needs816 <= it.size.width + 1f && it.lineCount == 1 && !it.didOverflowHeight)
        }
    }

    private fun row816(system816: String) = hasText(ReelLabels.platform(system816)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private fun state816(system816: String, on816: Boolean) = row816(system816) and
        SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState,
            if (on816) ToggleableState.On else ToggleableState.Off) and
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            text816(if (on816) R.string.reels_switch_on else R.string.reels_switch_off))

    private fun expected816(nes816: Boolean, mega816: Boolean) {
        ui816.waitUntil(10_000) {
            ui816.onAllNodes(state816("nes", nes816)).fetchSemanticsNodes().size == 1 &&
                ui816.onAllNodes(state816("mega-drive", mega816)).fetchSemanticsNodes().size == 1 &&
                !shown816(R.string.reels_keeping)
        }
        assertEquals(2, ui816.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .fetchSemanticsNodes().size)
        ui816.onNode(state816("nes", nes816)).assertIsDisplayed()
        ui816.onNode(state816("mega-drive", mega816)).assertIsDisplayed()
        assertTrue(!shown816(R.string.reels_retry) && !shown816(R.string.reels_switches_unreadable))
    }

    private fun navigate816(system816: String) {
        val matcher816 = row816(system816) and isFocused()
        repeat(3) {
            if (ui816.onAllNodes(matcher816).fetchSemanticsNodes().size == 1) return
            press816(KeyEvent.KEYCODE_TAB)
        }
        assertEquals("bounded real Tab navigation reaches " + system816, 1,
            ui816.onAllNodes(matcher816).fetchSemanticsNodes().size)
    }

    private fun newer816(on816: Boolean) = runBlocking {
        val opened816 = ReelSystemsEditor.open(context816)
        check(opened816 is ReelSystemsOpen.Opened)
        val writer816 = opened816.editor
        try {
            writer816.switch("nes", on816)
            val answer816 = withTimeout(10_000) { writer816.state.first { it.status != ReelSystemsStatus.Pending } }
            assertEquals(ReelSystemsStatus.Kept, answer816.status)
            assertEquals(if (on816) emptySet<String>() else setOf("nes"), answer816.durable)
        } finally { writer816.close() }
    }

    private fun durable816(off816: Set<String>) = runBlocking {
        val opened816 = ReelSystemsEditor.open(context816)
        check(opened816 is ReelSystemsOpen.Opened)
        try {
            assertEquals(ReelSystemsStatus.Kept, opened816.editor.state.value.status)
            assertEquals(off816, opened816.editor.state.value.durable)
            assertEquals(off816, opened816.editor.state.value.off)
        } finally { opened816.editor.close() }
    }

    private fun failed816(nes816: Boolean) {
        ui816.waitUntil(10_000) { shown816(R.string.reels_failed_conflict) && !shown816(R.string.reels_keeping) }
        ui816.onNode(hasText(text816(R.string.reels_failed_conflict))).assertIsDisplayed()
        ui816.onNode(state816("nes", nes816)).assertExists()
        ui816.onNode(state816("mega-drive", false)).assertIsDisplayed()
        ui816.onNode(button816(R.string.reels_retry)).assertIsDisplayed()
        ui816.onNode(button816(R.string.reels_use_saved)).assertIsDisplayed()
        assertTrue(!shown816(R.string.reels_switches_unreadable))
    }

    private fun action816(id816: Int) {
        val target816 = button816(id816) and isFocused()
        repeat(6) {
            if (ui816.onAllNodes(target816).fetchSemanticsNodes().size == 1) {
                press816(KeyEvent.KEYCODE_BUTTON_A); return
            }
            press816(KeyEvent.KEYCODE_TAB)
        }
        assertTrue("actual labelled action must be controller reachable", false)
    }

    @Test fun aControllerConflictCanUseSavedWithoutOverwritingNewerChoice() {
        open816(); expected816(nes816 = true, mega816 = true)
        newer816(on816 = false); durable816(setOf("nes"))
        navigate816("mega-drive"); press816(KeyEvent.KEYCODE_BUTTON_A)
        failed816(nes816 = true); durable816(setOf("nes"))
        action816(R.string.reels_retry); failed816(nes816 = true)
        action816(R.string.reels_use_saved)
        expected816(nes816 = false, mega816 = true); durable816(setOf("nes"))
    }

    @Test fun bColdDispositionAndTouchConflictUseOnlyTheNewerSavedChoice() {
        open816(); expected816(nes816 = false, mega816 = true); durable816(setOf("nes"))
        newer816(on816 = true); durable816(emptySet())
        ui816.onNode(row816("mega-drive")).performTouchInput { click() }
        failed816(nes816 = false); durable816(emptySet())
        ui816.onNode(button816(R.string.reels_use_saved)).performTouchInput { click() }
        expected816(nes816 = true, mega816 = true); durable816(emptySet())
    }

    @Test fun cColdRestartDoesNotResurrectTheDiscardedFailedIntent() {
        open816(); expected816(nes816 = true, mega816 = true); durable816(emptySet())
        assertTrue(!shown816(R.string.reels_failed_conflict))
    }
}
