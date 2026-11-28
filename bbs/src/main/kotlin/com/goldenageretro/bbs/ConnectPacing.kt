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

package com.goldenageretro.bbs

import com.goldenageretro.bbs.BbsDialer.Status

/**
 * Paces what a caller sees and hears so a call feels like dialling a BBS in the 1990s (IMPLEMENTATION-BASELINE-87;
 * INV-302). Doug: "Things are a lot faster today then they were back then so we have to pace the connection so they get
 * the full experience". The dial tone and keypad play first; the far phone rings while the call looks for the BBS and
 * waits for the SYSOP; once the real call is connected the dial-up connection plays through, and only then is the BBS
 * shown as connected. A call that fails ends in the busy signal.
 *
 * Only the presentation is paced: the real call runs underneath at its own speed and is never delayed, held or changed
 * (its timeouts, the SYSOP's approval and the grace time are untouched). Any button or touch skips straight to the real
 * state ([skip]); with the sounds off nothing is paced at all. Pure and clock-driven, so the same inputs always give the
 * same phases (INV-265).
 */
class ConnectPacing(private val dialMs: Long, private val handshakeMs: Long, soundsOn: Boolean, start: Long) {
    enum class Phase { DIALING, RINGING, HANDSHAKE, BUSY, DONE }

    var phase: Phase = if (soundsOn) Phase.DIALING else Phase.DONE
        private set
    private var phaseStart = start

    /** The person pressed a button or touched the screen: the sound stops and the real state shows at once. */
    fun skip() { phase = Phase.DONE }

    /** Advances with the real call's [real] status at [now]; returns the phase, whose sound the app plays. */
    fun update(real: Status, now: Long): Phase {
        when (phase) {
            Phase.DIALING -> if (now - phaseStart >= dialMs) to(after(real), now)
            Phase.RINGING -> if (real == Status.CONNECTED || failed(real)) to(after(real), now)
            // A call that drops while the connection sound plays shows at once: never a connection that is not there.
            Phase.HANDSHAKE -> if (real != Status.CONNECTED || now - phaseStart >= handshakeMs) to(Phase.DONE, now)
            Phase.BUSY -> if (now - phaseStart >= BUSY_MS) to(Phase.DONE, now)
            Phase.DONE -> Unit
        }
        return phase
    }

    /**
     * What the screen shows for [real]: dialling while the dial tone plays, the real status while it rings or is busy,
     * CONNECTING while the connection sound plays, and CONNECTED only once it is done (INV-302).
     */
    fun shown(real: Status): Status = when (phase) {
        Phase.DIALING -> Status.LOOKING
        Phase.HANDSHAKE -> Status.CONNECTING
        Phase.RINGING, Phase.BUSY, Phase.DONE -> real
    }

    /** Whether the dial tone is what the screen is showing (the page says "Dialing…"). */
    val dialing: Boolean get() = phase == Phase.DIALING

    private fun after(real: Status): Phase = when {
        real == Status.CONNECTED -> Phase.HANDSHAKE
        failed(real) -> Phase.BUSY
        else -> Phase.RINGING
    }

    private fun to(next: Phase, now: Long) { phase = next; phaseStart = now }

    companion object {
        /** The busy signal's length: four half-second beeps and gaps (BbsSounds.busy(4)). */
        const val BUSY_MS = 4_000L

        /** A call that did not get through: the busy signal, the one answer for off, full and blocked alike (INV-142). */
        fun failed(s: Status) = s == Status.NOT_FOUND || s == Status.FULL || s == Status.DECLINED || s == Status.UNAVAILABLE ||
            s == Status.NOT_THE_SAME_BBS || s == Status.ENDED
    }
}
