/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The slot machine's sounds (baseline 677): made in the app, played only once loaded (INV-576), ticks capped (INV-577). */
class SlotSoundsTest {
    @Test fun aSoundPlaysOnlyAfterItsLoadReportedSuccess() {
        // SoundPool loads asynchronously; a play before the load completes plays nothing and only returns 0.
        val gate = SoundGate()
        assertFalse("nothing before its load completes", gate.admits(3))
        gate.loaded(3, status = 1)
        assertFalse("a failed load never plays", gate.admits(3))
        gate.loaded(3, status = 0)
        assertTrue(gate.admits(3))
        assertFalse("an unknown sound never plays", gate.admits(null))
    }

    @Test fun reelTicksAreCappedSoRapidPlaysCannotExhaustTheAudioTracks() {
        // Four reels can ask for about a hundred ticks a second; the limiter admits one per gap.
        val limiter = TickLimiter(gapMs = 28)
        val admitted = (0L until 1_000L step 10).count { limiter.admits(it) }
        assertTrue("at most about 36 a second, asked for 100: $admitted", admitted <= 1_000 / 28 + 1)
        assertTrue("still ticking: $admitted", admitted >= 25)
    }

    @Test fun everyCueIsAValidUnclippedWav() {
        for (cue in SlotCue.entries) {
            val samples = SlotSynth.samples(cue)
            assertTrue("$cue has sound", samples.isNotEmpty() && samples.any { it != 0f })
            assertEquals("$cue peaks below full scale, never clipping", SlotSynth.PEAK, samples.maxOf { kotlin.math.abs(it) }, 1e-4f)
            val wav = ByteBuffer.wrap(SlotSynth.wav(samples)).order(ByteOrder.LITTLE_ENDIAN)
            val tag = ByteArray(4)
            wav.get(tag); assertEquals("RIFF", String(tag, Charsets.US_ASCII))
            assertEquals(wav.capacity() - 8, wav.int)
            wav.get(tag); assertEquals("WAVE", String(tag, Charsets.US_ASCII))
            wav.position(22)
            assertEquals("mono", 1, wav.short.toInt())
            assertEquals(SlotSynth.RATE, wav.int)
            wav.position(34)
            assertEquals("16-bit", 16, wav.short.toInt())
            wav.position(40)
            assertEquals("the data is every sample", samples.size * 2, wav.int)
        }
    }

    @Test fun theCuesAreShortEnoughToFeelMechanical() {
        assertTrue("a tick is a click, not a tone", SlotSynth.samples(SlotCue.Tick).size < SlotSynth.RATE / 50)
        assertTrue("a reel's stop is under a fifth of a second", SlotSynth.samples(SlotCue.Clunk).size < SlotSynth.RATE / 5)
        assertTrue("the landing chime is about a second", SlotSynth.samples(SlotCue.Chime).size <= SlotSynth.RATE)
    }
}
