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
 * The "press the button marked Y" question's answer gate (baseline 291; INV-19/20/23/24/117/118/179/321). The press
 * that opened the question is never its answer: that exact device/key/down-time pair is swallowed until its own
 * release. Only a new, uncanceled, non-repeated X or Y press from the same device, made after the prompt was actually
 * drawn ([visible]) and after the opening press was released, followed by its own matching uncanceled release, answers
 * once with the physical key code pressed. Android's anomalous sequences (a new press without a release, canceled
 * releases, repeats) and other devices' keys never answer or replay anything. There is no wall-clock inference.
 *
 * Pure, caller-owned, single-thread (Main) state: no coroutine, timer, storage or Android API. [retire] ends it for
 * good; after its one answer it is retired too.
 */
class ControllerQuestionPress(private val deviceId: Int, private val triggerKey: Int,
    private val triggerDownTime: Long, private val xCode: Int, private val yCode: Int) {
    init {
        require(deviceId >= 0) { "device id must be nonnegative" }
        require(triggerDownTime >= 0) { "trigger down time must be nonnegative" }
        require(xCode > 0 && yCode > 0 && xCode != yCode) { "X and Y must be distinct positive codes" }
        require(triggerKey == xCode || triggerKey == yCode) { "the question opens only from X or Y" }
    }

    private var shown = false
    private var openingHeld = true
    private var retired = false
    /** The one fresh answer press being tracked, by key and down time; -1 when none. */
    private var candidateKey = NONE
    private var candidateDownTime = 0L

    /** The prompt has actually been drawn; a later fresh press may answer. No effect once retired. */
    fun visible() {
        if (!retired) shown = true
    }

    /** Ends the question permanently: nothing seen before or after can answer, and [visible] cannot revive it. */
    fun retire() {
        retired = true
        shown = false
        clear()
    }

    /**
     * One key event. Returns the answered physical X/Y code exactly once, on the verified answer's matching release;
     * every other event returns null and does nothing for the underlying screen.
     */
    fun event(deviceId: Int, keyCode: Int, action: Int, downTime: Long, repeatCount: Int, canceled: Boolean): Int? {
        if (retired || deviceId != this.deviceId) return null
        if (action != DOWN && action != UP || downTime < 0 || repeatCount < 0) {
            clear()
            return null
        }
        if (openingHeld && keyCode == triggerKey && downTime == triggerDownTime) {
            // The opening press and its repeats are swallowed; its release, even canceled, ends it.
            if (action == UP) openingHeld = false
            return null
        }
        return if (action == DOWN) {
            pressed(keyCode, downTime, repeatCount, canceled)
            null
        } else released(keyCode, downTime, canceled)
    }

    /** A repeat of the tracked press keeps it; any other press clears it, then may start a fresh one. */
    private fun pressed(keyCode: Int, downTime: Long, repeatCount: Int, canceled: Boolean) {
        if (keyCode == candidateKey && downTime == candidateDownTime && repeatCount > 0 && !canceled) return
        clear()
        val fresh = (keyCode == xCode || keyCode == yCode) && repeatCount == 0 && !canceled &&
            downTime > triggerDownTime
        if (fresh && shown && !openingHeld) {
            candidateKey = keyCode
            candidateDownTime = downTime
        }
    }

    /** Only the tracked press's own uncanceled release answers; any other release clears it. */
    private fun released(keyCode: Int, downTime: Long, canceled: Boolean): Int? {
        val answers = candidateKey != NONE && keyCode == candidateKey && downTime == candidateDownTime && !canceled
        clear()
        if (!answers) return null
        retire()
        return keyCode
    }

    private fun clear() {
        candidateKey = NONE
        candidateDownTime = 0L
    }

    companion object {
        /** Android KeyEvent.ACTION_DOWN and ACTION_UP; no other action can answer. */
        const val DOWN = 0
        const val UP = 1
        private const val NONE = -1
    }
}
