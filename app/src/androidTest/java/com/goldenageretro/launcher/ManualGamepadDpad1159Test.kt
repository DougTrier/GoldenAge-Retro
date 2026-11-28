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
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-848 on a handheld whose built-in controller is a gamepad with no D-pad source (the Odin: `KEYBOARD | GAMEPAD |
 * JOYSTICK`). Its key layout (`Vendor_2020_Product_0112.kl`) maps the D-pad's buttons to `DPAD_*` keys, so each press
 * here is that very route: a D-pad key from the controller's own device with its keyboard-and-gamepad source, down and up
 * with one down time, through Android's input pipeline. An injected event, never claimed as a physical press. Elsewhere
 * BLOCKED by name, never a pass.
 */
@RunWith(AndroidJUnit4::class)
class ManualGamepadDpad1159Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @After fun dispose() = manual.dispose()

    /** The built-in gamepad with D-pad keys that declares no D-pad source; BLOCKED, naming every device. */
    private fun pad(): InputDevice {
        val devices = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
        val pad = devices.firstOrNull {
            !it.isVirtual && it.supportsSource(InputDevice.SOURCE_GAMEPAD) &&
                !it.supportsSource(InputDevice.SOURCE_DPAD) && it.hasKeys(KeyEvent.KEYCODE_DPAD_DOWN)[0]
        }
        assertTrue("prerequisite BLOCKED unless this device has a gamepad with D-pad keys and no D-pad source (" +
            devices.joinToString { "${it.id} '${it.name}' virtual=${it.isVirtual} sources=0x${Integer.toHexString(it.sources)}" } +
            ")", pad != null)
        return checkNotNull(pad)
    }

    /** One D-pad down press as the pad sends it: its own device and keyboard-and-gamepad source, one down time. */
    private fun pressDown(pad: InputDevice) {
        val source = pad.sources and (InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_GAMEPAD)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val at = if (action == KeyEvent.ACTION_DOWN) down else SystemClock.uptimeMillis()
            val event = KeyEvent(down, at, action, KeyEvent.KEYCODE_DPAD_DOWN, 0, 0, pad.id, 0, 0, source)
            assertTrue("prerequisite: Android took the key", instrumentation.uiAutomation.injectInputEvent(event, true))
            if (action == KeyEvent.ACTION_DOWN) SystemClock.sleep(PRESS_MS)
        }
        ui.waitForIdle()
        SystemClock.sleep(SETTLE_MS)
        ui.waitForIdle()
    }

    private fun fieldFocused() = manual.field().config.getOrNull(SemanticsProperties.Focused) == true

    /** Measured, not designed: where the pad's D-pad down goes while the keyboard is up; the words are never lost. */
    @Test fun whileTypingThePadsDownIsMeasuredAndKeepsTheWords() {
        val pad = pad()
        manual.show()
        manual.type(WORDS)
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.await("typing opened the keyboard") { manual.keyboardUp() }
        assertTrue("prerequisite: the field has focus while typing", fieldFocused())
        pressDown(pad)
        val stayed = fieldFocused()
        Log.i(TAG, "INV-848 measured on '${pad.name}': D-pad down while typing left focus in the field = $stayed; " +
            "keyboard up = ${manual.keyboardUp()}")
        assertEquals("the words are kept", WORDS, manual.query())
        assertTrue("the results are still shown", manual.drawn(found(2)))
    }

    /**
     * The documented route (INV-307): Back puts the keyboard away and typing ends; the pad's D-pad then reaches a result
     * as a person presses it, the first press leaving touch mode as on any device, within [KEYS] presses.
     */
    @Test fun afterBackThePadsDownReachesAResult() {
        val pad = pad()
        manual.show()
        manual.type(WORDS)
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.await("typing opened the keyboard") { manual.keyboardUp() }
        manual.key(KeyEvent.KEYCODE_BACK)
        manual.await("Back put the keyboard away") { !manual.keyboardUp() }
        assertEquals("the words are kept", WORDS, manual.query())
        val target = ManualSearchHarness.title("manual.voice")
        try {
            var presses = 0
            while (presses < KEYS && !manual.focused(manual.row(target))) {
                pressDown(pad)
                presses++
            }
            Log.i(TAG, "INV-848 measured on '${pad.name}': after Back, the pad's D-pad down reached '$target' = " +
                "${manual.focused(manual.row(target))} in $presses presses")
            assertTrue("the pad's D-pad reaches the result within $KEYS presses", manual.focused(manual.row(target)))
            assertFalse("focus left the search field", fieldFocused())
        } finally {
            instrumentation.setInTouchMode(true)
            instrumentation.waitForIdleSync()
        }
    }

    private companion object {
        const val TAG = "ManualGamepadDpad1159"
        const val WORDS = "talk"
        const val PRESS_MS = 80L
        const val SETTLE_MS = 400L
        const val KEYS = 12
    }
}
