/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `ControllerPress` on its own (INV-321, INV-326; IMPLEMENTATION-BASELINE-93). A real unplugged pad (ControllerLossTest)
 * reaches the long-hold path only when Android delivers its release as an ordinary one, which depends on timing, and an
 * injected event cannot come from a gone device (Android rewrites its device id). So the path is driven here directly,
 * with a controller that is gone or still there.
 */
@RunWith(AndroidJUnit4::class)
class ControllerPressTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val sent = mutableListOf<String>()
    private val told = mutableListOf<String>()

    private fun key(action: Int, code: Int, held: Long, flags: Int = 0, source: Int = InputDevice.SOURCE_GAMEPAD) =
        KeyEvent(1_000L, 1_000L + held, action, code, 0, 0, PAD, 0, flags, source)

    private fun press(gone: Boolean): ControllerPress =
        ControllerPress(Handler(Looper.getMainLooper()), { told += it.keyCode.toString() }, { gone })

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun send(guard: ControllerPress, event: KeyEvent) = onMain { guard.dispatch(event) { sent += it.action.toString() + " " + it.keyCode; true } }

    @Test fun aLongHoldLetGoFromAGoneControllerEndsHoldsAtOnceAndPressesNothing() {
        val guard = press(gone = true)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, ControllerPress.LONG_MS + 100))
        assertEquals("holds were not told at once", listOf(KeyEvent.KEYCODE_DPAD_CENTER.toString()), told.toList())
        Thread.sleep(ControllerPress.SETTLE_MS + 200); instrumentation.waitForIdleSync()
        assertEquals("the gone controller's release pressed", listOf(KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER), sent.toList())
    }

    @Test fun aLongHoldLetGoFromAControllerStillThereEndsHoldsAtOnceAndPressesAfterTheWait() {
        val guard = press(gone = false)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, ControllerPress.LONG_MS + 100))
        assertEquals(listOf(KeyEvent.KEYCODE_DPAD_CENTER.toString()), told.toList())
        assertEquals("pressed before the wait", 1, sent.size)
        Thread.sleep(ControllerPress.SETTLE_MS + 200); instrumentation.waitForIdleSync()
        assertEquals(listOf(KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_UP.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER), sent.toList())
    }

    @Test fun aKeyArrivingDuringTheWaitSettlesThePressFirstSoOrderIsKept() {
        val guard = press(gone = false)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, ControllerPress.LONG_MS + 100))
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0))
        assertEquals(listOf(KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_UP.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_DOWN), sent.toList())
    }

    @Test fun aShortPressIsNeverDelayedAndACancelledReleaseNeverPresses() {
        val guard = press(gone = false)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 80))
        assertEquals("a short press waited", 2, sent.size)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, source = InputDevice.SOURCE_KEYBOARD))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 80, KeyEvent.FLAG_CANCELED, InputDevice.SOURCE_KEYBOARD))
        assertEquals("a cancelled release reached the screen", 3, sent.size)
        assertEquals("a cancelled release did not end the holds",
            listOf(KeyEvent.KEYCODE_ENTER.toString()), told.toList())
    }

    /**
     * RG556 (Unisoc T820, 2026-11-25): Android retires its fallback centre key with a cancelled release of the same key
     * from the same controller 3–5 ms after the ordinary one, then reports the controller removed. That echo must not
     * settle the waiting press; forced red: before this rule it delivered the press while the controller still existed.
     */
    @Test fun theSamePressesCancelledEchoDoesNotDeliverTheWaitingPressOfAControllerAboutToGo() {
        val gone = java.util.concurrent.atomic.AtomicBoolean(false)
        val guard = ControllerPress(Handler(Looper.getMainLooper()), { told += it.keyCode.toString() }, { gone.get() })
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, ControllerPress.LONG_MS + 100))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, ControllerPress.LONG_MS + 104,
            KeyEvent.FLAG_CANCELED or KeyEvent.FLAG_FALLBACK))
        assertEquals("the echo delivered the waiting press", 1, sent.size)
        assertEquals("the echo did not end the holds as a cancelled release",
            listOf(KeyEvent.KEYCODE_DPAD_CENTER.toString(), KeyEvent.KEYCODE_DPAD_CENTER.toString()), told.toList())
        gone.set(true) // Android reports the controller removed (about 25 ms later on the RG556)
        Thread.sleep(ControllerPress.SETTLE_MS + 200); instrumentation.waitForIdleSync()
        assertEquals("a controller lost mid-hold pressed", listOf(KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER), sent.toList())
    }

    @Test fun theSamePressesCancelledEchoFromAControllerStillThereStillPressesOnceAfterTheWait() {
        val guard = press(gone = false)
        send(guard, key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, ControllerPress.LONG_MS + 100))
        send(guard, key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, ControllerPress.LONG_MS + 104,
            KeyEvent.FLAG_CANCELED or KeyEvent.FLAG_FALLBACK))
        Thread.sleep(ControllerPress.SETTLE_MS + 200); instrumentation.waitForIdleSync()
        assertEquals(listOf(KeyEvent.ACTION_DOWN.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.ACTION_UP.toString() + " " + KeyEvent.KEYCODE_DPAD_CENTER), sent.toList())
    }

    private companion object {
        const val PAD = 42
    }
}
