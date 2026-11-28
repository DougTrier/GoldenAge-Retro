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

package com.goldenageretro.bbs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.ConnectPacing.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The call sounds as this device decodes and plays them (IMPLEMENTATION-BASELINE-87; INV-213, INV-273, INV-303): the
 * recorded dial and connection are whole and never louder than a quarter of full scale, and every sound starts, is
 * replaced and stops with nothing left playing.
 */
@RunWith(AndroidJUnit4::class)
class CallSoundsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun theRecordedCallIsWholeAndNeverLouderThanAQuarterOfFullScale() {
        val sounds = CallSounds(context)
        try {
            // The pacing's lengths are the recordings' own (INV-302).
            assertEquals("the dial tone and keypad", CallSounds.DIAL_MS.toDouble(), sounds.dialMs.toDouble(), 60.0)
            assertEquals("the dial-up connection", CallSounds.HANDSHAKE_MS.toDouble(), sounds.handshakeMs.toDouble(), 60.0)
            for (phase in listOf(Phase.DIALING, Phase.RINGING, Phase.HANDSHAKE, Phase.BUSY)) {
                val peak = sounds.peak(phase)
                assertTrue("$phase peaks at $peak", peak in 0.05..0.25)
            }
        } finally {
            sounds.release()
        }
    }

    /**
     * INV-308: the recorded dial and connection are as loud as the generated ringing, within 4 dB, where each is loudest.
     * Doug, 2026-09-29: "The Audio volume for the phone ringing is good but the modem connection is barely audible".
     */
    @Test fun theModemIsAsLoudAsTheRinging() {
        val sounds = CallSounds(context)
        try {
            val ring = sounds.loudness(Phase.RINGING)
            for (phase in listOf(Phase.DIALING, Phase.HANDSHAKE)) {
                val db = 20 * kotlin.math.log10(sounds.loudness(phase) / ring)
                assertTrue("$phase is ${"%.1f".format(db)} dB from the ringing", kotlin.math.abs(db) <= 4.0)
            }
        } finally {
            sounds.release()
        }
    }

    /**
     * INV-555: the call plays at the media volume, never the system or ringer volume a handheld keeps at 0 or on vibrate.
     * Doug, 2026-10-14: "I am not hearing the Audio sounds".
     */
    @Test fun theCallPlaysAtTheMediaVolume() {
        val usage = CallSounds.attributes().usage
        assertEquals("game audio, which follows the media volume", android.media.AudioAttributes.USAGE_GAME, usage)
        val media = android.media.AudioManager.STREAM_MUSIC
        assertEquals("routed to the media stream", media, CallSounds.attributes().volumeControlStream)
    }

    @Test fun eachSoundReplacesTheLastAndStoppingLeavesNothingPlaying() {
        val sounds = CallSounds(context)
        try {
            for (phase in listOf(Phase.DIALING, Phase.RINGING, Phase.HANDSHAKE, Phase.BUSY)) {
                sounds.play(phase)
                assertEquals(phase, CallSounds.nowPlaying)
            }
            sounds.play(Phase.DONE)
            assertEquals("done plays nothing", null, CallSounds.nowPlaying)
            sounds.play(Phase.RINGING)
            sounds.release()
            assertEquals("released: nothing playing", null, CallSounds.nowPlaying)
        } finally {
            sounds.release()
        }
    }
}
