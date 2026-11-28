/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.view.ViewTreeObserver
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Help-only delivery claims outlive a rendered holder, never its authority to act. Main thread; memory only. */
internal class HelpResourceBackInput {
    private data class PhysicalKey(val device: Int, val source: Int, val code: Int)
    private val claims = mutableMapOf<PhysicalKey, OwnedPress>()

    fun key(event: KeyEvent, eligible: Boolean, press: OwnedPress): Boolean {
        if (!isBack(event.keyCode)) return false
        val physical = PhysicalKey(event.deviceId, event.source, event.keyCode)
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> down(event, physical, eligible, press)
            KeyEvent.ACTION_UP -> claims.remove(physical)?.backKey(event) ?: eligible
            else -> eligible || physical in claims
        }
    }

    private fun down(event: KeyEvent, physical: PhysicalKey, eligible: Boolean, press: OwnedPress): Boolean {
        val claimed = claims[physical]
        return when {
            event.repeatCount != 0 -> claimed?.backKey(event) ?: eligible
            !eligible -> {
                claimed?.retire()
                claimed != null
            }
            else -> {
                claimed?.retire()
                if (claimed == null && claims.size >= MAX_CLAIMS) {
                    press.retire()
                    true
                } else {
                    claims[physical] = press
                    press.backKey(event)
                }
            }
        }
    }

    fun retire() {
        claims.values.forEach { it.retire() }
        claims.clear()
    }

    private fun isBack(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> true
        else -> false
    }

    companion object {
        private const val MAX_CLAIMS = 16
    }
}

/** Existing input-loss boundaries retire both arms and delivery claims; no listener survives its own observer. */
@Composable
internal fun rememberHelpResourceBackInput(): HelpResourceBackInput {
    val host = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current as? MainActivity
    val input = remember(host, lifecycle, activity) { HelpResourceBackInput() }
    DisposableEffect(input, host, lifecycle, activity) {
        val canceled: () -> Unit = input::retire
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) input.retire() }
        val state = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) input.retire()
        }
        val observer = host.viewTreeObserver
        activity?.canceledPresses?.add(canceled)
        observer.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(state)
        onDispose {
            input.retire()
            activity?.canceledPresses?.remove(canceled)
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(state)
        }
    }
    return input
}
