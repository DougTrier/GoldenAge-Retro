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

import com.goldenageretro.bbs.BbsDialer.Status
import com.goldenageretro.bbs.ConnectPacing
import com.goldenageretro.bbs.ConnectPacing.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-302, INV-213: the paced call's presentation on the Connect screen. */
class PacedCallStateTest {
    private val call = PacedCallState()

    private fun pacing(start: Long = 0) = ConnectPacing(3_000, 20_000, soundsOn = true, start = start)

    @Test
    fun aDialInTheFrontIsPacedAndShowsDialling() {
        val paced = pacing()
        call.dialed(paced, call.dialStarted(), inFront = true)
        assertSame(paced, call.pacing)
        assertEquals(Phase.DIALING, call.phase)
        assertTrue(call.pacingShown)
        assertEquals("the dial tone shows looking, never connected", Status.LOOKING, call.shown(Status.CONNECTED))
    }

    @Test
    fun aDialThatFinishesAfterLeavingTheFrontStartsSkipped() {
        val started = call.dialStarted()
        call.leftTheFront()
        call.dialed(pacing(), started, inFront = true)
        assertEquals("never paced over a game", Phase.DONE, call.phase)
        assertEquals(Status.CONNECTED, call.shown(Status.CONNECTED))
    }

    @Test
    fun aDialThatFinishesOutOfTheFrontStartsSkipped() {
        call.dialed(pacing(), call.dialStarted(), inFront = false)
        assertEquals(Phase.DONE, call.phase)
        assertFalse(call.pacingShown)
    }

    @Test
    fun aSkipShowsTheRealStateAtOnce() {
        call.dialed(pacing(), call.dialStarted(), inFront = true)
        call.skip()
        assertEquals(Phase.DONE, call.phase)
        assertEquals(Phase.DONE, call.pacing?.phase)
        assertEquals(Status.CONNECTED, call.shown(Status.CONNECTED))
    }

    @Test
    fun leavingTheFrontSkips() {
        call.dialed(pacing(), call.dialStarted(), inFront = true)
        call.leftTheFront()
        assertEquals(Phase.DONE, call.phase)
        assertEquals(Status.WAITING, call.shown(Status.WAITING))
    }

    @Test
    fun eachPollFollowsTheRealCall() {
        call.dialed(pacing(), call.dialStarted(), inFront = true)
        call.follow(Status.LOOKING, 1_000)
        assertEquals(Phase.DIALING, call.phase)
        call.follow(Status.CONNECTED, 3_000)
        assertEquals(Phase.HANDSHAKE, call.phase)
        assertEquals("connecting while the connection sound plays", Status.CONNECTING, call.shown(Status.CONNECTED))
        call.follow(Status.CONNECTED, 23_000)
        assertEquals(Phase.DONE, call.phase)
        assertEquals(Status.CONNECTED, call.shown(Status.CONNECTED))
    }

    @Test
    fun noCallEndsThePacing() {
        call.dialed(pacing(), call.dialStarted(), inFront = true)
        call.follow(null, 1_000)
        assertNull(call.pacing)
        assertEquals(Phase.DONE, call.phase)
    }

    @Test
    fun withNothingPacedTheRealStateShows() {
        call.follow(Status.WAITING, 5_000)
        assertNull(call.pacing)
        assertEquals(Status.WAITING, call.shown(Status.WAITING))
    }
}
