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
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry

/** Bounded generated ASCII only; each actual mapped event rechecks the current proof input window. */
internal class ImageText1037(private val root: () -> View) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val held = mutableMapOf<Int, KeyEvent>()

    fun send(words: String) {
        require(words.length in 1..CHARS1037 && words.all { it.code in ASCII_LOW1037..ASCII_HIGH1037 })
        val events = checkNotNull(KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(words.toCharArray()))
        require(events.size in 1..EVENTS1037)
        for (event in events) {
            require(event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)
            inject(KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), event.repeatCount))
            if (event.action == KeyEvent.ACTION_DOWN) held[event.keyCode] = event else held.remove(event.keyCode)
        }
        check(held.isEmpty())
        instrumentation.waitForIdleSync()
    }

    fun cancelHeld() {
        for ((code, event) in held.toMap()) {
            inject(KeyEvent(event.downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0,
                event.metaState, event.deviceId, event.scanCode, KeyEvent.FLAG_CANCELED, event.source))
            held.remove(code)
        }
    }

    private fun inject(event: KeyEvent) {
        val view = root()
        instrumentation.runOnMainSync {
            val keyguard = checkNotNull(view.context.getSystemService(KeyguardManager::class.java))
            requireImageInput1035(view, keyguard.isKeyguardLocked)
        }
        check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "prerequisite: mapped text event refused" }
    }
}

private const val CHARS1037 = 64
private const val EVENTS1037 = 256
private const val ASCII_LOW1037 = 32
private const val ASCII_HIGH1037 = 126
