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
import android.util.Log
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToLog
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

/** Ordinary app and owned dialogs; real keys, no focus request, reflection, fake content or network action. */
@RunWith(AndroidJUnit4::class)
class QuickMenuNavigation811Test {
    @get:Rule val ui811 = createAndroidComposeRule<MainActivity>()
    private val instrumentation811 = InstrumentationRegistry.getInstrumentation()
    private val context811 get() = instrumentation811.targetContext
    private var touch811: Boolean? = null
    private val actions811 get() = listOf(R.string.reel_title, R.string.quick_voice, R.string.library, R.string.apps,
        R.string.manual, R.string.settings, R.string.capture_record, R.string.reel_close)

    @Before fun require811() {
        assertEquals("com.goldenageretro.launcher.proof", context811.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("quick811-mode"))
        ui811.waitUntil(20_000) {
            ui811.onAllNodes(tab811(R.string.library) and isSelected()).fetchSemanticsNodes().size == 1
        }
        touch811 = ui811.runOnIdle { ui811.activity.window.decorView.isInTouchMode }
        instrumentation811.setInTouchMode(false)
        instrumentation811.waitForIdleSync()
    }

    @After fun restore811() {
        touch811?.let { instrumentation811.setInTouchMode(it) }
    }

    private fun text811(id811: Int) = context811.getString(id811)
    private fun button811(id811: Int) = hasText(text811(id811)) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun tab811(id811: Int) = hasText(text811(id811)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun shown811(id811: Int) = ui811.onAllNodes(hasText(text811(id811))).fetchSemanticsNodes().isNotEmpty()
    private fun empty811() =
        ui811.onAllNodes(hasText(text811(R.string.reel_empty), ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
    private fun selected811(id811: Int) =
        ui811.onAllNodes(tab811(id811) and isSelected()).fetchSemanticsNodes().size == 1

    private fun event811(code811: Int, action811: Int, down811: Long) {
        val source811 = if (code811 in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_CENTER)) InputDevice.SOURCE_DPAD else InputDevice.SOURCE_GAMEPAD
        instrumentation811.sendKeySync(KeyEvent(down811, SystemClock.uptimeMillis(), action811, code811, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source811))
        instrumentation811.waitForIdleSync(); ui811.waitForIdle()
    }

    private fun press811(code811: Int) {
        val down811 = SystemClock.uptimeMillis()
        event811(code811, KeyEvent.ACTION_DOWN, down811)
        event811(code811, KeyEvent.ACTION_UP, down811)
    }

    private fun focus811(id811: Int) {
        val target811 = button811(id811) and isFocused()
        ui811.waitUntil(5_000) { ui811.onAllNodes(target811).fetchSemanticsNodes().size == 1 }
        ui811.onNode(target811).assertIsDisplayed()
    }

    private fun open811(code811: Int) {
        assertFalse(shown811(R.string.quick_title))
        press811(code811)
        ui811.waitUntil(5_000) { shown811(R.string.quick_title) }
        focus811(R.string.reel_title)
    }

    private fun close811() {
        press811(KeyEvent.KEYCODE_BACK)
        ui811.waitUntil(5_000) { !shown811(R.string.quick_title) }
    }

    @Test fun aInitialFocusAndEveryDirectionalMenuTargetAreVisible() {
        open811(KeyEvent.KEYCODE_BUTTON_START)
        for (id811 in actions811.drop(1)) { press811(KeyEvent.KEYCODE_DPAD_DOWN); focus811(id811) }
        for (id811 in actions811.dropLast(1).asReversed()) { press811(KeyEvent.KEYCODE_DPAD_UP); focus811(id811) }
        close811(); assertTrue(selected811(R.string.library))
    }

    @Test fun bControllerReleaseNavigatesToTheActualMainDestinations() {
        val destinations811 = listOf(R.string.apps to R.string.apps_title, R.string.manual to R.string.manual_title,
            R.string.settings to R.string.folders_tile_line, R.string.library to R.string.quick_scan_title)
        for ((index811, destination811) in destinations811.withIndex()) {
            open811(if (index811 % 2 == 0) KeyEvent.KEYCODE_BUTTON_START else KeyEvent.KEYCODE_MENU)
            val target811 = actions811.indexOf(destination811.first)
            for (step811 in 1..target811) { press811(KeyEvent.KEYCODE_DPAD_DOWN); focus811(actions811[step811]) }
            val key811 = if (index811 % 2 == 0) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_DPAD_CENTER
            val down811 = SystemClock.uptimeMillis()
            event811(key811, KeyEvent.ACTION_DOWN, down811)
            assertTrue("a held confirm must leave the menu open", shown811(R.string.quick_title))
            val held811 = SystemClock.uptimeMillis() - down811
            Log.i("Quick811", "release target=" + text811(destination811.first) + " held=$held811" +
                " device=" + InputDevice.getDevice(KeyCharacterMap.VIRTUAL_KEYBOARD))
            event811(key811, KeyEvent.ACTION_UP, down811)
            await811("destination " + text811(destination811.first)) {
                !shown811(R.string.quick_title) && selected811(destination811.first) && shown811(destination811.second)
            }
        }
    }

    @Test fun cStartAndMenuDismissLocallyFromEveryNormalHeaderPage() {
        val activity811 = ui811.activity; val task811 = activity811.taskId
        for (page811 in listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)) {
            ui811.onAllNodes(tab811(page811)).onFirst().performClick()
            ui811.waitUntil(10_000) { selected811(page811) }
            for (key811 in listOf(KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU)) {
                open811(key811); close811()
                assertTrue("modal Back preserves its underlying page", selected811(page811))
                assertSame(activity811, ui811.activity); assertEquals(task811, ui811.activity.taskId)
            }
        }
    }

    @Test fun dNormalRandomGameEntryIsEmptyAndBackReturnsWithoutPlay() {
        val activity811 = ui811.activity; val task811 = activity811.taskId
        open811(KeyEvent.KEYCODE_BUTTON_START)
        val down811 = SystemClock.uptimeMillis()
        event811(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down811)
        Log.i("Quick811", "release random held=" + (SystemClock.uptimeMillis() - down811) +
            " device=" + InputDevice.getDevice(KeyCharacterMap.VIRTUAL_KEYBOARD))
        event811(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP, down811)
        await811("random empty") { !shown811(R.string.quick_title) && empty811() }
        ui811.onNode(hasText(text811(R.string.reel_empty), ignoreCase = true)).assertIsDisplayed()
        val play811 = hasText(text811(R.string.reel_play), ignoreCase = true) and hasClickAction() and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        assertTrue(ui811.onAllNodes(play811).fetchSemanticsNodes().isEmpty())
        press811(KeyEvent.KEYCODE_BACK)
        ui811.waitUntil(5_000) { !empty811() && selected811(R.string.library) }
        assertSame(activity811, ui811.activity); assertEquals(task811, ui811.activity.taskId)
    }

    @Test fun eCancelledConfirmDoesNotSelectAndAFreshReleaseStillWorks() {
        open811(KeyEvent.KEYCODE_BUTTON_START)
        for (id811 in actions811.take(3).drop(1)) { press811(KeyEvent.KEYCODE_DPAD_DOWN); focus811(id811) }
        val down811 = SystemClock.uptimeMillis()
        event811(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN, down811)
        instrumentation811.sendKeySync(KeyEvent(down811, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_BUTTON_A, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_CANCELED,
            InputDevice.SOURCE_GAMEPAD))
        instrumentation811.waitForIdleSync(); ui811.waitForIdle()
        assertTrue("cancelled release leaves the menu open", shown811(R.string.quick_title))
        assertTrue(selected811(R.string.library)); focus811(R.string.library)
        press811(KeyEvent.KEYCODE_BUTTON_A)
        await811("fresh Library confirm") { !shown811(R.string.quick_title) && selected811(R.string.library) }
    }

    private fun await811(label811: String, condition811: () -> Boolean) {
        try { ui811.waitUntil(15_000, condition811) }
        catch (failed811: ComposeTimeoutException) {
            Log.i("Quick811", "timeout $label811 quick=" + shown811(R.string.quick_title) +
                " empty=" + shown811(R.string.reel_empty))
            val pages811 = listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)
            for (page811 in pages811) {
                Log.i("Quick811", "tab " + text811(page811) + " selected=" + selected811(page811))
            }
            val dialogs811 = ui811.onAllNodes(isDialog())
            if (dialogs811.fetchSemanticsNodes().isNotEmpty()) dialogs811.onFirst().printToLog("Quick811")
            throw failed811
        }
    }
}
