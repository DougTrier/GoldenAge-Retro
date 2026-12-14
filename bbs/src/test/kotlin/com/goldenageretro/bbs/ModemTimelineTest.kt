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

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModemTimelineTest {

    @Test fun synthesizedRelayRingAndDropRespectPeakAndDeterminism() {
        val relay = BbsSounds.relayClick()
        val ring = BbsSounds.incomingRing(1)
        val drop = BbsSounds.carrierDrop()

        assertTrue("relayClick deterministic", relay.contentEquals(BbsSounds.relayClick()))
        assertTrue("incomingRing deterministic", ring.contentEquals(BbsSounds.incomingRing(1)))
        assertTrue("carrierDrop deterministic", drop.contentEquals(BbsSounds.carrierDrop()))

        for ((name, samples) in listOf("relay" to relay, "ring" to ring, "drop" to drop)) {
            val peak = samples.maxOf { abs(it.toInt()) } / 32_768.0
            assertTrue("$name peak $peak must be within INV-273 bounds [0.05..0.25]", peak in 0.05..0.251)
        }
    }

    @Test fun dialChoreographyMatchesMeasuredDialToneAndElevenDtmfDigits() {
        val offHook = ModemChoreography.evaluate(
            pacingPhase = ConnectPacing.Phase.DIALING,
            phaseElapsedMs = 50L,
            realCallStatus = BbsDialer.Status.LOOKING,
            hostOnline = false,
            autoAnswerEnabled = false,
            incomingWaitingCount = 0,
            connectedGuests = 0,
            realTxActive = false,
            realRxActive = false,
            showRealActivity = true,
            profile = ModemTimingProfile.AUTHENTIC,
            destination = "555-0199",
        )
        assertEquals(ModemPhase.OFF_HOOK, offHook.phase)
        assertTrue(offHook.leds.oh)
        assertFalse(offHook.leds.cd)
        assertFalse(offHook.leds.sd)

        val dialTone = ModemChoreography.evaluate(
            ConnectPacing.Phase.DIALING, 400L, BbsDialer.Status.LOOKING,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC, "555-0199",
        )
        assertEquals("DIAL TONE", dialTone.statusText)
        assertFalse(dialTone.leds.sd)

        val dtmfDigit = ModemChoreography.evaluate(
            ConnectPacing.Phase.DIALING, 1_150L, BbsDialer.Status.LOOKING,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC, "555-0199",
        )
        assertEquals(ModemPhase.DIALING, dtmfDigit.phase)
        assertTrue("DTMF burst must pulse SD", dtmfDigit.leds.sd)
        assertFalse("Carrier detect must stay dark while dialing", dtmfDigit.leds.cd)

        val dtmfGap = ModemChoreography.evaluate(
            ConnectPacing.Phase.DIALING, 1_260L, BbsDialer.Status.LOOKING,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC, "555-0199",
        )
        assertFalse("Gap between DTMF digits drops SD dark", dtmfGap.leds.sd)
    }

    @Test fun handshakeTurnaroundSilenceDropsActivityAndNeverFakesCarrierDetect() {
        val answer = ModemChoreography.evaluate(
            ConnectPacing.Phase.HANDSHAKE, 300L, BbsDialer.Status.CONNECTED,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC,
        )
        assertEquals(ModemPhase.REMOTE_ANSWER, answer.phase)
        assertTrue(answer.leds.rd)
        assertFalse(answer.leds.cd)

        // Measured 1.0s silent turnaround in bbs_handshake.ogg (2680..3680 ms)
        val turnaroundSilence = ModemChoreography.evaluate(
            ConnectPacing.Phase.HANDSHAKE, 3_100L, BbsDialer.Status.CONNECTED,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC,
        )
        assertFalse("RD dark during measured 1s turnaround silence", turnaroundSilence.leds.rd)
        assertFalse("SD dark during measured 1s turnaround silence", turnaroundSilence.leds.sd)
        assertFalse("CD dark during handshake", turnaroundSilence.leds.cd)

        // Carrier cue WITHOUT authoritative network CONNECTED must NOT light CD!
        val unauthenticatedEnd = ModemChoreography.evaluate(
            ConnectPacing.Phase.HANDSHAKE, 20_000L, BbsDialer.Status.CONNECTING,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC,
        )
        assertEquals(ModemPhase.AUTHENTICATING, unauthenticatedEnd.phase)
        assertFalse("CRITICAL: CD must never illuminate before real network CONNECTED", unauthenticatedEnd.leds.cd)
        assertFalse(unauthenticatedEnd.connected)

        // Carrier cue WITH authoritative network CONNECTED illuminates CD!
        val authenticatedEnd = ModemChoreography.evaluate(
            ConnectPacing.Phase.HANDSHAKE, 20_000L, BbsDialer.Status.CONNECTED,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC,
        )
        assertEquals(ModemPhase.CONNECTED, authenticatedEnd.phase)
        assertTrue(authenticatedEnd.leds.cd)
        assertTrue(authenticatedEnd.connected)
    }

    @Test fun realNetworkFailureImmediatelyInterruptsHandshakeAndExtinguishesCarrier() {
        val failed = ModemChoreography.evaluate(
            ConnectPacing.Phase.HANDSHAKE, 5_000L, BbsDialer.Status.NOT_THE_SAME_BBS,
            false, false, 0, 0, false, false, true, ModemTimingProfile.AUTHENTIC,
        )
        assertEquals(ModemPhase.FAILED, failed.phase)
        assertEquals("KEY MISMATCH", failed.statusText)
        assertFalse(failed.leds.cd)
        assertFalse(failed.leds.oh)
        assertFalse(failed.leds.rd)
        assertFalse(failed.leds.sd)
    }

    @Test fun instantProfileShowsLiveConnectedTrafficImmediately() {
        val live = ModemChoreography.evaluate(
            ConnectPacing.Phase.DIALING, 100L, BbsDialer.Status.CONNECTED,
            false, false, 0, 0, realTxActive = true, realRxActive = false, showRealActivity = true,
            profile = ModemTimingProfile.INSTANT,
        )
        assertEquals(ModemPhase.CONNECTED, live.phase)
        assertTrue(live.leds.cd)
        assertTrue(live.leds.sd)
        assertFalse(live.leds.rd)
    }

    @Test fun incomingRingCadencePulsesOnAndOffAndTrafficMeterExpiresCleanly() {
        val ringOn = ModemChoreography.evaluate(
            null, 400L, null, hostOnline = true, autoAnswerEnabled = false,
            incomingWaitingCount = 1, connectedGuests = 0,
            realTxActive = false, realRxActive = false, showRealActivity = true,
            profile = ModemTimingProfile.AUTHENTIC,
        )
        assertEquals(ModemPhase.INCOMING_RING, ringOn.phase)
        assertTrue(ringOn.ringPulse)
        assertFalse(ringOn.leds.cd)

        val ringOff = ModemChoreography.evaluate(
            null, 2_500L, null, hostOnline = true, autoAnswerEnabled = false,
            incomingWaitingCount = 1, connectedGuests = 0,
            realTxActive = false, realRxActive = false, showRealActivity = true,
            profile = ModemTimingProfile.AUTHENTIC,
        )
        assertFalse(ringOff.ringPulse)

        ModemTrafficMeter.clearActivity()
        ModemTrafficMeter.noteTx(1_000L)
        assertTrue(ModemTrafficMeter.isTxActive(1_050L))
        assertFalse(ModemTrafficMeter.isTxActive(1_300L))
        ModemTrafficMeter.noteRx(2_000L)
        assertTrue(ModemTrafficMeter.isRxActive(2_100L))
        ModemTrafficMeter.clearActivity()
        assertFalse(ModemTrafficMeter.isRxActive(2_100L))
    }

    @Test
    fun localHotlineAudioPlaybackDrivesRdFromVoiceWithoutFakingCarrierDetect() {
        val speaking = ModemChoreography.evaluate(
            pacingPhase = ConnectPacing.Phase.DONE,
            phaseElapsedMs = 900L,
            realCallStatus = BbsDialer.Status.CONNECTING,
            hostOnline = false,
            autoAnswerEnabled = false,
            incomingWaitingCount = 0,
            connectedGuests = 0,
            realTxActive = false,
            realRxActive = true,
            showRealActivity = true,
            profile = ModemTimingProfile.AUTHENTIC,
            destination = "ABUSE HOTLINE · 800-555-0199",
            localAudioRxActive = true,
        )
        assertEquals("RECEIVING MESSAGE...", speaking.statusText)
        assertTrue(speaking.activeCall)
        assertFalse(speaking.connected)
        assertFalse("Local hotline playback must never fake CD", speaking.leds.cd)
        assertTrue(speaking.leds.oh)
        assertTrue("RD must light while voice speech window is active", speaking.leds.rd)
        assertFalse("SD must stay dark while receiving hotline audio", speaking.leds.sd)

        val silentPause = ModemChoreography.evaluate(
            pacingPhase = ConnectPacing.Phase.DONE,
            phaseElapsedMs = 1_100L,
            realCallStatus = BbsDialer.Status.CONNECTING,
            hostOnline = false,
            autoAnswerEnabled = false,
            incomingWaitingCount = 0,
            connectedGuests = 0,
            realTxActive = false,
            realRxActive = false,
            showRealActivity = true,
            profile = ModemTimingProfile.AUTHENTIC,
            destination = "ABUSE HOTLINE · 800-555-0199",
            localAudioRxActive = true,
        )
        assertEquals("RECEIVING MESSAGE...", silentPause.statusText)
        assertFalse(silentPause.leds.cd)
        assertTrue(silentPause.leds.oh)
        assertFalse("RD must drop dark during silent speech pauses", silentPause.leds.rd)
        assertFalse(silentPause.leds.sd)
    }
}
