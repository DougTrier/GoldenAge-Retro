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
import android.view.InputDevice
import android.view.KeyEvent

/**
 * What a controller's press means, decided once where every key enters Goldenage (INV-321; SUSTAINED-ABUSE-CONTRACT.md
 * AV-14). Found with a real virtual gamepad plugged in and pulled out mid-hold (ControllerLossTest, 2026-09-29):
 *
 * - **A pressed mid-hold.** A reached the screens only through Android's fallback centre key, and holding A pressed the
 *   focused button at its first auto-repeat, when Android retired that fallback with a cancelled release. A is now the
 *   confirm key itself (what the fallback meant), so a button presses when A is let go, never while it is held.
 * - **A cancelled release pressed.** Compose presses a button on a release Android cancelled (the window losing focus
 *   mid-press: the shade, a dialog, a prompt). Cancelled releases never reach the screens; every hold ends on them
 *   instead, through [withheld].
 * - **An unplugged controller pressed.** Linux releases a controller's held keys as ordinary key-ups just before Android
 *   removes it, so a release cannot tell letting go from a dead battery. A release after a long hold ends every hold at
 *   once; its press waits [SETTLE_MS] and is dropped if the controller has gone. Any key that arrives meanwhile settles it
 *   first, so presses never change order. A short press is never delayed.
 * - **The same press's own cancelled echo settled it early.** On the RG556 (Unisoc T820, 2026-11-25) Android retires
 *   its fallback centre key with a cancelled release of that same key from the same controller 3–5 ms after the
 *   ordinary one, and reports the controller removed about 20–30 ms later. Treating that echo as a new key delivered the
 *   waiting press before the removal could drop it. It is withheld like any cancelled release and leaves the wait alone:
 *   it is not a new key, so no order is at stake.
 */
internal class ControllerPress(
    private val handler: Handler,
    private val withheld: (KeyEvent) -> Unit,
    private val gone: (deviceId: Int) -> Boolean = { InputDevice.getDevice(it) == null },
) {
    private var pending: KeyEvent? = null
    private var deliver: ((KeyEvent) -> Boolean)? = null
    private val settle = Runnable { settlePending() }

    /** Delivers [event] (or what it means) through [send]; true when it was used, as Activity.dispatchKeyEvent answers. */
    fun dispatch(event: KeyEvent, send: (KeyEvent) -> Boolean): Boolean {
        val key = if (event.keyCode == KeyEvent.KEYCODE_BUTTON_A) event.withCode(KeyEvent.KEYCODE_DPAD_CENTER) else event
        if (isEchoOfPending(key)) { withheld(key); return true }
        settlePending()
        if (key.action != KeyEvent.ACTION_UP) return send(key)
        if (key.isCanceled) { withheld(key); return true }
        if (!key.fromController() || key.eventTime - key.downTime < LONG_MS) return send(key)
        // A long hold let go: every hold ends now; the press waits to learn whether the controller is still there.
        withheld(key)
        pending = key
        deliver = send
        handler.postDelayed(settle, SETTLE_MS)
        return true
    }

    /** A cancelled release of the waiting press's own key from its own controller: Android retiring that same press. */
    private fun isEchoOfPending(key: KeyEvent): Boolean {
        val waiting = pending ?: return false
        return key.action == KeyEvent.ACTION_UP && key.isCanceled && key.deviceId == waiting.deviceId &&
            key.keyCode == waiting.keyCode
    }

    private fun settlePending() {
        val key = pending ?: return
        val send = deliver
        pending = null
        deliver = null
        handler.removeCallbacks(settle)
        if (!gone(key.deviceId)) send?.invoke(key)
    }

    private fun KeyEvent.withCode(code: Int) =
        KeyEvent(downTime, eventTime, action, code, repeatCount, metaState, deviceId, scanCode, flags, source)

    private fun KeyEvent.fromController(): Boolean =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

    companion object {
        /** A hold at least this long, let go, waits to be sure its controller is still connected. */
        const val LONG_MS = 400L

        /** How long a long hold's press waits for Android to report its controller gone. */
        const val SETTLE_MS = 250L
    }
}
