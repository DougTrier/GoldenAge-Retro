/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * The controller question's explicit "Not now" pair (baseline 292; INV-19/20/117/118/321). While a question owns the
 * application's input, a dismissal is accepted only as a fresh, uncanceled, non-repeated press of one allowed command
 * key, made after the prompt was actually drawn ([visible]) and after the question opened, followed by that exact
 * device/key/press's own uncanceled release. An old, held, pre-visible, canceled, orphan or mismatched key never
 * dismisses, and nothing here learns a layout or forwards a key. There is no timer or inferred release.
 *
 * Pure, caller-owned, single-thread (Main) state: no Android API, coroutine or storage. [retire] ends it for good;
 * after its one accepted dismissal it is retired too.
 */
class ControllerQuestionDismiss(private val openedAt: Long, keyCodes: Set<Int>) {
    private val allowed: Set<Int> = keyCodes.toSet()

    init {
        require(openedAt >= 0) { "opening time must be nonnegative" }
        require(allowed.size in 1..MAX_KEYS) { "between 1 and $MAX_KEYS command keys" }
        require(allowed.all { it > 0 }) { "command key codes must be positive" }
    }

    private var shown = false
    private var retired = false
    /** The one fresh command press being tracked; [candidateDevice] is -1 when none. */
    private var candidateDevice = NONE
    private var candidateKey = NONE
    private var candidateDownTime = 0L

    /** The prompt has actually been drawn; a later fresh press may dismiss. No effect once retired. */
    fun visible() {
        if (!retired) shown = true
    }

    /** Ends all dismissal authority permanently; a later [visible] or event cannot revive it. */
    fun retire() {
        retired = true
        shown = false
        clear()
    }

    /** Clears a tracked press only when it belongs to [deviceId] (a removed or changed device); nothing else changes. */
    fun invalidate(deviceId: Int) {
        if (candidateDevice != NONE && candidateDevice == deviceId) clear()
    }

    /**
     * One key event. Returns true exactly once, on the tracked press's own matching uncanceled release, after which
     * the gate is retired; every other event returns false.
     */
    fun event(deviceId: Int, keyCode: Int, action: Int, downTime: Long, repeatCount: Int, canceled: Boolean): Boolean {
        if (retired) return false
        if (deviceId < 0 || downTime < 0 || repeatCount < 0 || action != DOWN && action != UP) {
            clear()
            return false
        }
        if (action == DOWN) {
            pressed(deviceId, keyCode, downTime, repeatCount, canceled)
            return false
        }
        // Another device's release can neither complete nor clear this device's press.
        if (candidateDevice != NONE && deviceId != candidateDevice) return false
        val dismisses = candidateDevice == deviceId && keyCode == candidateKey && downTime == candidateDownTime &&
            !canceled
        clear()
        if (dismisses) retire()
        return dismisses
    }

    /** A repeat of the tracked press keeps it; any other press clears it, then may start a fresh one. */
    private fun pressed(deviceId: Int, keyCode: Int, downTime: Long, repeatCount: Int, canceled: Boolean) {
        if (deviceId == candidateDevice && keyCode == candidateKey && downTime == candidateDownTime &&
            repeatCount > 0 && !canceled) return
        clear()
        if (shown && keyCode in allowed && downTime > openedAt && repeatCount == 0 && !canceled) {
            candidateDevice = deviceId
            candidateKey = keyCode
            candidateDownTime = downTime
        }
    }

    private fun clear() {
        candidateDevice = NONE
        candidateKey = NONE
        candidateDownTime = 0L
    }

    companion object {
        /** Android KeyEvent.ACTION_DOWN and ACTION_UP; no other action can dismiss. */
        const val DOWN = 0
        const val UP = 1
        const val MAX_KEYS = 8
        private const val NONE = -1
    }
}
