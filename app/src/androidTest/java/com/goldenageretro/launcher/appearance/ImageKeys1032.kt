/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.app.KeyguardManager
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry

/** Real Android key injection only while the observed proof dialog owns display0 input. */
internal class ImageKeys1032(private val root: () -> View, private val settle: () -> Unit) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val held = mutableMapOf<Int, Long>()

    fun down(code: Int, repeats: Int = 0): Long {
        val time = if (repeats == 0) SystemClock.uptimeMillis() else checkNotNull(held[code])
        event(code, time, KeyEvent.ACTION_DOWN, repeats, 0)
        held[code] = time
        return time
    }

    fun up(code: Int, time: Long, canceled: Boolean = false) {
        event(code, time, KeyEvent.ACTION_UP, 0, if (canceled) KeyEvent.FLAG_CANCELED else 0)
        held.remove(code)
    }

    fun press(code: Int) { val time = down(code); up(code, time) }

    fun cancelHeld() {
        for ((code, time) in held.toMap()) up(code, time, canceled = true)
    }

    private fun event(code: Int, down: Long, action: Int, repeat: Int, flags: Int) {
        val view = root()
        instrumentation.runOnMainSync {
            val keyguard = checkNotNull(view.context.getSystemService(KeyguardManager::class.java))
            requireImageInput1035(view, keyguard.isKeyguardLocked)
        }
        val source = if (KeyEvent.isGamepadButton(code)) InputDevice.SOURCE_GAMEPAD else InputDevice.SOURCE_DPAD
        Log.i("ImageKeys1032", "code=$code action=$action repeat=$repeat flags=$flags down=$down")
        check(instrumentation.uiAutomation.injectInputEvent(KeyEvent(down, SystemClock.uptimeMillis(), action,
            code, repeat, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, source), true)) {
            "prerequisite: Android must accept Image1032 key injection"
        }
        instrumentation.waitForIdleSync()
        settle()
    }
}
