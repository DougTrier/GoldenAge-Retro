/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The answer to voice search's network question (baseline 417): "Use the network" remembers the approval, which takes
 * a moment and can fail; "Not now" declines for this session. Either is taken only while the question owns the screen
 * (its own state shown, its window in front, the page resumed) and no remembering is under way, so one press never
 * answers twice and a late result never acts on a question that has gone. Memory only, per voice controller.
 */
internal class NetworkApprovalAnswer {
    /** The approval is being remembered. */
    var remembering by mutableStateOf(false)
        private set

    /** The last remembering failed; the question stays, saying so. */
    var failed by mutableStateOf(false)
        private set

    /** True when a press is an answer: the question [owns] the screen and nothing is being remembered. */
    fun canAnswer(owns: Boolean): Boolean = owns && !remembering

    /** "Use the network" pressed: true when remembering begins, with any older failure cleared. */
    fun approve(owns: Boolean): Boolean {
        if (!canAnswer(owns)) return false
        remembering = true
        failed = false
        return true
    }

    /**
     * Remembering came to [remembered]; true when the question should go. While the question no longer [owns] the
     * screen, nothing is decided here: the result does not act on what has replaced it.
     */
    fun remembered(remembered: Boolean, owns: Boolean): Boolean {
        if (!owns) return false
        if (!remembered) failed = true
        return remembered
    }

    /** Remembering is over, whatever came of it. */
    fun ended() {
        remembering = false
    }
}
