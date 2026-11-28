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
import com.goldenageretro.bbs.ConnectPacing.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-302 (IMPLEMENTATION-BASELINE-87): the call is paced for the full experience, never faked, skippable, off with the sounds. */
class ConnectPacingTest {
    private val dial = 3_150L
    private val handshake = 20_220L

    @Test fun aFastCallStillDialsRingsAndConnectsInFullBeforeItShowsConnected() {
        val p = ConnectPacing(dial, handshake, soundsOn = true, start = 0)
        // The real call connects after 2 s, long before the sound would have.
        assertEquals(Phase.DIALING, p.update(Status.LOOKING, 1_000))
        assertEquals(Status.LOOKING, p.shown(Status.LOOKING))
        assertTrue(p.dialing)
        assertEquals(Phase.DIALING, p.update(Status.CONNECTED, 2_000))
        assertEquals("connected is not shown while dialling", Status.LOOKING, p.shown(Status.CONNECTED))
        assertEquals(Phase.HANDSHAKE, p.update(Status.CONNECTED, dial))
        assertEquals(Status.CONNECTING, p.shown(Status.CONNECTED))
        assertEquals(Phase.HANDSHAKE, p.update(Status.CONNECTED, dial + handshake - 1))
        assertEquals("not before the connection sound ends", Status.CONNECTING, p.shown(Status.CONNECTED))
        assertEquals(Phase.DONE, p.update(Status.CONNECTED, dial + handshake))
        assertEquals(Status.CONNECTED, p.shown(Status.CONNECTED))
    }

    @Test fun itRingsForAsLongAsTheSysopTakesAndTheWaitingChoicesStayOnScreen() {
        val p = ConnectPacing(dial, handshake, soundsOn = true, start = 0)
        p.update(Status.LOOKING, dial)
        assertEquals(Phase.RINGING, p.phase)
        assertEquals(Phase.RINGING, p.update(Status.WAITING, 120_000))
        assertEquals("the real waiting state (and its voice-mail choices) shows while it rings", Status.WAITING, p.shown(Status.WAITING))
        assertEquals(Phase.HANDSHAKE, p.update(Status.CONNECTED, 125_000))
        assertEquals(Phase.DONE, p.update(Status.CONNECTED, 125_000 + handshake))
    }

    @Test fun aCallThatFailsEndsInTheBusySignalThenShowsWhy() {
        for (failure in listOf(Status.FULL, Status.DECLINED, Status.NOT_FOUND, Status.UNAVAILABLE, Status.NOT_THE_SAME_BBS, Status.ENDED)) {
            val p = ConnectPacing(dial, handshake, soundsOn = true, start = 0)
            p.update(Status.LOOKING, dial)
            assertEquals(failure.name, Phase.BUSY, p.update(failure, dial + 500))
            assertEquals(failure, p.shown(failure))
            assertEquals(Phase.BUSY, p.update(failure, dial + 500 + ConnectPacing.BUSY_MS - 1))
            assertEquals(Phase.DONE, p.update(failure, dial + 500 + ConnectPacing.BUSY_MS))
        }
    }

    @Test fun aCallThatDropsDuringTheConnectionSoundShowsAtOnceNeverAFakeConnection() {
        val p = ConnectPacing(dial, handshake, soundsOn = true, start = 0)
        p.update(Status.CONNECTED, dial)
        assertEquals(Phase.HANDSHAKE, p.phase)
        assertEquals(Phase.DONE, p.update(Status.ENDED, dial + 1_000))
        assertEquals(Status.ENDED, p.shown(Status.ENDED))
    }

    @Test fun anyButtonSkipsToTheRealStateAndSoundsOffPacesNothing() {
        val p = ConnectPacing(dial, handshake, soundsOn = true, start = 0)
        p.update(Status.CONNECTED, 500)
        p.skip()
        assertEquals(Phase.DONE, p.update(Status.CONNECTED, 600))
        assertEquals(Status.CONNECTED, p.shown(Status.CONNECTED))
        val off = ConnectPacing(dial, handshake, soundsOn = false, start = 0)
        assertEquals(Phase.DONE, off.update(Status.LOOKING, 0))
        assertEquals(Status.CONNECTED, off.shown(Status.CONNECTED))
    }
}
