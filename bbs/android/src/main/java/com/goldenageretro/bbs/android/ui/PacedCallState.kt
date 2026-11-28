/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.bbs.BbsDialer.Status
import com.goldenageretro.bbs.ConnectPacing

/**
 * The paced call on the Connect screen (baseline 87, INV-302, INV-213): the pacing of what the caller sees and hears,
 * its current phase, and how often the screen has left the front. Only the presentation is paced; the real call
 * underneath is never held. Any skip, and leaving the front, shows the real state at once. Memory only.
 */
internal class PacedCallState {
    /** The pacing of the call being dialled, or null. */
    var pacing by mutableStateOf<ConnectPacing?>(null)
        private set

    /** The phase whose sound plays and whose status shows; DONE when nothing is paced. */
    var phase by mutableStateOf(ConnectPacing.Phase.DONE)
        private set

    /** Advances every time the screen leaves the front, so a dial that finishes after it starts skipped. */
    private var leftFront by mutableIntStateOf(0)

    /** True while the pacing is showing something other than the real state. */
    val pacingShown: Boolean get() = phase != ConnectPacing.Phase.DONE

    /** A button or touch: the sound stops and the real state shows at once. */
    fun skip() {
        pacing?.skip()
        phase = ConnectPacing.Phase.DONE
    }

    /** The screen left the front (paused or stopped): never over a game, so the pacing skips. */
    fun leftTheFront() {
        leftFront++
        skip()
    }

    /** One poll of the real call: no call ends the pacing; otherwise the pacing advances with [real] at [now]. */
    fun follow(real: Status?, now: Long) {
        val paced = pacing
        if (real == null) {
            pacing = null
            phase = ConnectPacing.Phase.DONE
        } else if (paced != null) {
            phase = paced.update(real, now)
        }
    }

    /** A dial begins: the mark [dialed] compares against. */
    fun dialStarted(): Int = leftFront

    /** A dial begun at [startedAt] connected with [paced]; skipped if the front was left or is not [inFront]. */
    fun dialed(paced: ConnectPacing, startedAt: Int, inFront: Boolean) {
        if (startedAt != leftFront || !inFront) paced.skip()
        pacing = paced
        phase = paced.phase
    }

    /** What the screen shows for the real call's [real] status: the paced status while pacing, else [real]. */
    fun shown(real: Status): Status = pacing?.takeIf { phase != ConnectPacing.Phase.DONE }?.shown(real) ?: real
}
