/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real `libvinylJni.so`, driven through the exact render path the AAudio callback runs, with generated
 * waveforms whose every frame is identifiable. Nothing here is simulated: the samples compared are the
 * engine's own output.
 */
class EngineRenderTest {
    private val engines = mutableListOf<VinylEngine>()

    @After fun release() = engines.forEach { it.close() }

    private fun engine(pcm: ShortArray, sampleRate: Int = RATE, cacheBytes: Long = 8L * 1024 * 1024, chunks: IntRange? = null): VinylEngine {
        val engine = VinylEngine(cacheBytes).also { engines += it }
        val frames = pcm.size / 2
        assertTrue(engine.openTrack(sampleRate, frames.toLong()))
        for (chunk in chunks ?: (0 until VinylMath.chunkCount(frames.toLong()))) write(engine, pcm, chunk)
        engine.setInertia(0.0, 0.0)
        return engine
    }

    private fun write(engine: VinylEngine, pcm: ShortArray, chunk: Int, evict: Int = -1): Boolean {
        val start = chunk * VinylMath.CHUNK_FRAMES
        val count = minOf(VinylMath.CHUNK_FRAMES, pcm.size / 2 - start)
        return engine.writeChunk(chunk, pcm.copyOfRange(start * 2, (start + count) * 2), count, evict)
    }

    private fun render(engine: VinylEngine, frames: Int, outputRate: Int = RATE): FloatArray =
        FloatArray(frames * 2).also { assertTrue(engine.renderOffline(it, frames, outputRate)) }

    private fun f(sample: Short): Float = sample / 32768f

    @Test fun forwardPlaybackReturnsEverySourceSampleInOrderUntouched() {
        val engine = engine(TestSignals.ramp(60_000))
        engine.setMotor(true)
        val out = render(engine, 40_000)
        // The first 5 ms are the declick fade-in; after it the output is the source, bit for bit.
        for (n in FADE until 40_000) {
            assertEquals("left $n", f(TestSignals.rampLeft(n.toLong())), out[2 * n], 0f)
            assertEquals("right $n", f(TestSignals.rampRight(n.toLong())), out[2 * n + 1], 0f)
        }
        for (n in 1 until FADE) assertTrue(abs(out[2 * n]) <= abs(f(TestSignals.rampLeft(n.toLong()))))
        val state = engine.state()
        assertEquals(40_000.0, state.position, 0.0)
        assertEquals(1.0, state.rate, 0.0)
        assertEquals(0L, state.missFrames)
        assertEquals(0L, state.clippedSamples)
    }

    @Test fun reversePlaybackReturnsFramesInExactReverseOrderWithChannelsPreserved() {
        val engine = engine(TestSignals.ramp(60_000))
        engine.seekTo(50_000.0)
        engine.setRate(-1.0)
        engine.setMotor(true)
        val out = render(engine, 45_000)
        for (n in FADE until 45_000) {
            assertEquals("left $n", f(TestSignals.rampLeft(50_000L - n)), out[2 * n], 0f)
            assertEquals("right $n", f(TestSignals.rampRight(50_000L - n)), out[2 * n + 1], 0f)
        }
        assertEquals(5_000.0, engine.state().position, 0.0)
        assertEquals(-1.0, engine.state().rate, 0.0)
    }

    @Test fun reverseCrossesChunkBoundariesWithoutLosingOrRepeatingAFrame() {
        val engine = engine(TestSignals.ramp(4 * VinylMath.CHUNK_FRAMES))
        val start = 3L * VinylMath.CHUNK_FRAMES + 100
        engine.seekTo(start.toDouble())
        engine.setRate(-1.0)
        engine.setMotor(true)
        val frames = 2 * VinylMath.CHUNK_FRAMES + 500
        val out = render(engine, frames)
        for (n in FADE until frames) assertEquals("frame $n", f(TestSignals.rampRight(start - n)), out[2 * n + 1], 0f)
    }

    @Test fun theCursorClampsAtTheEndAndTheRecordPlaysBackwardFromThere() {
        val engine = engine(TestSignals.ramp(20_000))
        engine.seekTo(19_000.0)
        engine.setMotor(true)
        val out = render(engine, 4_000)
        var state = engine.state()
        assertEquals(19_999.0, state.position, 0.0)
        assertTrue(state.atEnd)
        assertEquals(0.0, state.rate, 0.0)
        for (n in 1_100 until 4_000) assertEquals("silence past the end", 0f, out[2 * n], 0f)
        // More rendering at the end stays put: no out-of-range read, no wraparound.
        render(engine, 4_000)
        assertEquals(19_999.0, engine.state().position, 0.0)
        engine.setRate(-1.0)
        val back = render(engine, 2_000)
        state = engine.state()
        assertFalse(state.atEnd)
        assertEquals(17_999.0, state.position, 0.0)
        assertEquals(f(TestSignals.rampLeft(19_999L - 1_000)), back[2 * 1_000], 0f)
    }

    @Test fun theCursorClampsAtTheStartInReverse() {
        val engine = engine(TestSignals.ramp(20_000))
        engine.seekTo(1_000.0)
        engine.setRate(-2.0)
        engine.setMotor(true)
        render(engine, 3_000)
        val state = engine.state()
        assertEquals(0.0, state.position, 0.0)
        assertTrue(state.atStart)
        assertEquals(0.0, state.rate, 0.0)
        engine.setRate(1.0)
        val out = render(engine, 2_000)
        assertFalse(engine.state().atStart)
        assertEquals(f(TestSignals.rampLeft(1_000)), out[2 * 1_000], 0f)
    }

    @Test fun signedRatesAdvanceTheCursorByExactlyTheirSpeed() {
        val engine = engine(TestSignals.sine(200_000, RATE, 440.0, 660.0))
        engine.seekTo(100_000.0)
        engine.setMotor(true)
        var expected = 100_000.0
        for (rate in doubleArrayOf(0.5, 2.0, 4.0, -4.0, -2.0, -0.5, 1.35, 0.7407407407407407)) {
            engine.setRate(rate)
            render(engine, 9_600)
            expected += rate * 9_600
            assertEquals("rate $rate", expected, engine.state().position, 1e-6)
            assertEquals(rate, engine.state().rate, 0.0)
        }
        engine.setRate(9.0)
        render(engine, 480)
        assertEquals("Commanded rates stop at 4x", VinylMath.MAX_RATE, engine.state().rate, 0.0)
    }

    @Test fun speedChangesPitchAsARecordDoesAndTheDigitalModePreservesIt() {
        val engine = engine(TestSignals.sine(300_000, RATE, 1000.0, 1000.0))
        engine.setMotor(true)
        engine.setRate(VinylMath.authenticRate(Rpm.RPM_33, Rpm.RPM_45))
        var out = render(engine, RATE)
        assertEquals(1350.0, TestSignals.frequency(out, 0, 4_800, RATE, RATE), 3.0)
        engine.setRate(VinylMath.authenticRate(Rpm.RPM_45, Rpm.RPM_33))
        out = render(engine, RATE)
        assertEquals(740.74, TestSignals.frequency(out, 1, 4_800, RATE, RATE), 3.0)
        // Digital Listening Mode: the same 1.35x through the record, the tone still at 1 kHz.
        engine.setKeepPitch(true)
        engine.setRate(1.35)
        val before = engine.state().position
        out = render(engine, RATE)
        assertEquals(1.35 * RATE, engine.state().position - before, 1e-6)
        assertEquals(1000.0, TestSignals.frequency(out, 0, 4_800, RATE, RATE), 25.0)
    }

    @Test fun aSourceAtAnotherSampleRatePlaysAtItsOwnPitchAndSpeed() {
        val engine = engine(TestSignals.sine(100_000, 44_100, 1000.0, 500.0), sampleRate = 44_100)
        engine.setMotor(true)
        val out = render(engine, RATE)
        assertEquals(44_100.0, engine.state().position, 1e-6)
        assertEquals(1000.0, TestSignals.frequency(out, 0, 4_800, RATE, RATE), 2.0)
        assertEquals(500.0, TestSignals.frequency(out, 1, 4_800, RATE, RATE), 2.0)
    }

    @Test fun thePlatterSpinsUpAndBrakesWithInertiaAndTurnsAtTheRecordsSpeed() {
        val engine = engine(TestSignals.sine(400_000, RATE, 440.0, 440.0))
        engine.setInertia(0.7, 0.9)
        engine.setRecordRpm(Rpm.RPM_33)
        engine.setMotor(true)
        var last = 0.0
        repeat(35) {
            render(engine, 480)
            val rate = engine.state().rate
            assertTrue("spin-up is monotonic", rate >= last)
            last = rate
        }
        assertEquals(0.5, last, 0.01)
        render(engine, 480 * 40)
        assertEquals(1.0, engine.state().rate, 0.0)
        val turns = engine.state().turns
        render(engine, RATE * 3)
        // 33 1/3 RPM is 5/9 of a turn each second.
        assertEquals(3 * 5.0 / 9.0, engine.state().turns - turns, 1e-9)
        engine.setMotor(false)
        render(engine, 480 * 45)
        assertEquals(0.5, engine.state().rate, 0.01)
        render(engine, 480 * 50)
        assertEquals(0.0, engine.state().rate, 0.0)
    }

    @Test fun pauseFreezesAnExactFrameAndPlaybackResumesFromIt() {
        val engine = engine(TestSignals.ramp(100_000))
        engine.setMotor(true)
        render(engine, 10_000)
        engine.setPaused(true)
        val fading = render(engine, 2_000)
        val frozen = engine.state().position
        assertTrue(engine.state().paused)
        assertEquals("The cursor rests on a whole frame", frozen, Math.floor(frozen), 0.0)
        assertEquals(0f, fading[2 * 1_999], 0f)
        render(engine, 10_000)
        assertEquals(frozen, engine.state().position, 0.0)
        engine.setPaused(false)
        val out = render(engine, 2_000)
        assertEquals(f(TestSignals.rampLeft(frozen.toLong() + 1_000)), out[2 * 1_000], 0f)
        assertEquals(frozen + 2_000, engine.state().position, 0.0)
    }

    @Test fun seekingLandsOnTheExactFrameWhetherPausedOrPlaying() {
        val engine = engine(TestSignals.ramp(100_000))
        engine.setPaused(true)
        engine.seekTo(12_345.0)
        render(engine, 480)
        assertEquals(12_345.0, engine.state().position, 0.0)
        engine.seekTo(1e12)
        render(engine, 480)
        assertEquals(99_999.0, engine.state().position, 0.0)
        engine.seekTo(-50.0)
        render(engine, 480)
        assertEquals(0.0, engine.state().position, 0.0)
        engine.setPaused(false)
        engine.setMotor(true)
        render(engine, 4_800)
        engine.seekTo(70_000.0)
        val out = render(engine, 4_800)
        // The seek happens once the old audio has faded out, then every frame is the new place in order.
        val landed = engine.state().position.toLong()
        assertEquals(f(TestSignals.rampRight(landed - 1)), out[2 * 4_799 + 1], 0f)
        assertTrue(landed in 74_000L..74_800L)
    }

    @Test fun aHeldRecordFollowsTheHandToTheFrameAndIsSilentWhenStill() {
        val engine = engine(TestSignals.sine(200_000, RATE, 440.0, 440.0))
        engine.setMotor(true)
        render(engine, 48_000)
        engine.touchBegin()
        engine.touchMove(60_000.0, 0.0)
        render(engine, 9_600)
        var state = engine.state()
        assertTrue(state.touching)
        assertEquals(60_000.0, state.position, 0.5)
        assertEquals(0.0, state.rate, 1e-3)
        val still = render(engine, 4_800)
        assertTrue("A stationary record makes no sound", still.all { abs(it) < 1e-4f })
        // Pulled backward past where it was: the cursor goes backward too.
        engine.touchMove(40_000.0, 0.0)
        render(engine, 9_600)
        assertEquals(40_000.0, engine.state().position, 0.5)
        // Released: the motor takes the record back up to speed.
        engine.touchEnd()
        render(engine, 4_800)
        state = engine.state()
        assertFalse(state.touching)
        assertEquals(1.0, state.rate, 0.0)
    }

    @Test fun scratchingThroughZeroSpeedNeverClicks() {
        val amplitude = 0.5
        val engine = engine(TestSignals.sine(400_000, RATE, 220.0, 220.0, amplitude))
        engine.setInertia(0.7, 0.9)
        engine.setMotor(true)
        render(engine, 48_000)
        engine.touchBegin()
        val tracker = ScratchTracker(VinylMath.framesPerTurn(Rpm.RPM_33, RATE), RATE)
        var now = 0L
        tracker.begin(0.0, engine.state().position, now)
        var previousLeft = Float.NaN
        var worst = 0f
        var reversals = 0
        var lastRate = 0.0
        // A hand rocking the record a tenth of a turn each way, four times a second, sampled at 120 Hz.
        for (step in 1..360) {
            now += 8_333_333L
            val angle = 0.6 * Math.sin(2 * Math.PI * 4.0 * step / 120.0)
            val target = tracker.move(angle, now)
            engine.touchMove(target.frame, target.rate)
            val out = render(engine, 400)
            for (n in 0 until 400) {
                if (!previousLeft.isNaN()) worst = maxOf(worst, abs(out[2 * n] - previousLeft))
                previousLeft = out[2 * n]
            }
            val rate = engine.state().rate
            if (rate * lastRate < 0) reversals++
            if (rate != 0.0) lastRate = rate
        }
        engine.touchEnd()
        for (block in 0 until 120) {
            val out = render(engine, 400)
            for (n in 0 until 400) { worst = maxOf(worst, abs(out[2 * n] - previousLeft)); previousLeft = out[2 * n] }
        }
        assertTrue("The record changed direction repeatedly ($reversals)", reversals >= 20)
        // The steepest a 220 Hz tone can legitimately be at the fastest hand speed; a click is far above it.
        val steepest = (amplitude * 2 * Math.PI * 220.0 * VinylMath.MAX_SCRATCH_RATE / RATE).toFloat()
        assertTrue("No sample-to-sample jump beyond the waveform itself ($worst > $steepest)", worst <= steepest * 1.1f)
        assertEquals(1.0, engine.state().rate, 0.0)
        assertEquals(0L, engine.state().missFrames)
    }

    @Test fun theMotorWaitsForUndecodedAudioAndResumesWithoutSkippingAFrame() {
        val pcm = TestSignals.marker(6 * VinylMath.CHUNK_FRAMES)
        // A four-slot cache holding chunks 0..3 of a six-chunk record.
        val engine = engine(pcm, cacheBytes = 4 * VinylMath.CHUNK_BYTES, chunks = 0..3)
        assertEquals(4, engine.slotCount)
        engine.setMotor(true)
        var expected = 0L
        fun play(frames: Int, direction: Int = 1) {
            val out = render(engine, frames)
            for (n in 0 until frames) {
                val gain = out[2 * n] / f(TestSignals.MARKER_LEFT)
                if (gain <= 0f) continue  // Stalled at the edge of decoded audio: nothing played, nothing consumed.
                assertEquals("frame $expected", TestSignals.markerRight(expected).toFloat(), out[2 * n + 1] / gain * 32768f, 1f)
                expected += direction
            }
        }
        play(5 * VinylMath.CHUNK_FRAMES)
        var state = engine.state()
        assertTrue("Waiting at the undecoded chunk", state.starved)
        assertEquals(expected.toDouble(), state.position, 0.0)
        assertTrue(expected > 4L * VinylMath.CHUNK_FRAMES - 600 && expected < 4L * VinylMath.CHUNK_FRAMES)
        assertFalse("A full cache refuses a chunk unless told what to give up", write(engine, pcm, 4))
        assertTrue(write(engine, pcm, 4, evict = 0))
        assertTrue(write(engine, pcm, 5, evict = 1))
        play(3 * VinylMath.CHUNK_FRAMES)
        state = engine.state()
        assertEquals(6.0 * VinylMath.CHUNK_FRAMES - 1, state.position, 0.0)
        assertTrue(state.atEnd)
        assertEquals("Nothing was ever read from an undecoded chunk", 0L, state.missFrames)
        // Backward into the two chunks that were given up: the motor waits again, then plays them in reverse order.
        engine.setRate(-1.0)
        play(4 * VinylMath.CHUNK_FRAMES, direction = -1)
        assertTrue(engine.state().starved)
        assertTrue(write(engine, pcm, 1, evict = 5))
        assertTrue(write(engine, pcm, 0, evict = 4))
        play(3 * VinylMath.CHUNK_FRAMES, direction = -1)
        assertEquals(0.0, engine.state().position, 0.0)
        assertEquals(0L, engine.state().missFrames)
    }

    @Test fun aHandMovingIntoUndecodedAudioHearsSilenceNotStaleData() {
        val pcm = TestSignals.marker(6 * VinylMath.CHUNK_FRAMES)
        val engine = engine(pcm, cacheBytes = 4 * VinylMath.CHUNK_BYTES, chunks = 0..3)
        engine.touchBegin()
        engine.touchMove(5.0 * VinylMath.CHUNK_FRAMES, 0.0)
        val out = render(engine, 48_000)
        assertEquals(5.0 * VinylMath.CHUNK_FRAMES, engine.state().position, 0.5)
        var entered = false
        for (n in 0 until 48_000) {
            val gain = out[2 * n] / f(TestSignals.MARKER_LEFT)
            if (gain > 0.5f) assertFalse("No audible audio after the decoded region ended", entered) else if (n > 2_000) entered = true
        }
        assertTrue(entered)
    }

    @Test fun vuMetersFollowEachChannelsRealLevelAndRestAtExactlyZero() {
        val engine = engine(TestSignals.sine(200_000, RATE, 1000.0, 0.0, 0.5))
        engine.setMotor(true)
        render(engine, 480)
        repeat(100) { render(engine, 480) }
        var state = engine.state()
        assertEquals("RMS of a 0.5 sine", 0.5 / Math.sqrt(2.0), state.vuLeft, 0.005)
        assertEquals("The silent channel does not move", 0.0, state.vuRight, 0.0)
        assertEquals(0.5, state.peakLeft, 0.001)
        assertEquals(0.0, state.peakRight, 0.0)
        engine.setPaused(true)
        repeat(30) { render(engine, 480) }
        val falling = engine.state().vuLeft
        assertTrue("The needle falls back, it does not drop", falling > 0.0 && falling < 0.2)
        repeat(1_500) { render(engine, 480) }
        state = engine.state()
        assertEquals(0.0, state.vuLeft, 0.0)
        assertEquals(0.0, state.peakLeft, 0.0)
    }

    @Test fun mechanicalEffectsMixOnTheirOwnChannelWithoutMovingTheMusic() {
        val engine = engine(TestSignals.ramp(50_000))
        assertTrue(engine.loadSfx(0, ShortArray(200).also { it[20] = 16384; it[21] = 16384 }, 1, RATE))
        assertFalse("A loaded slot is immutable", engine.loadSfx(0, ShortArray(8), 1, RATE))
        assertFalse(engine.loadSfx(99, ShortArray(8), 1, RATE))
        engine.setPaused(true)
        render(engine, 480)
        engine.triggerSfx(0, 1.0)
        var out = render(engine, 480)
        assertEquals(0.5f, out[2 * 20], 1e-6f)
        assertEquals(0.5f, out[2 * 20 + 1], 1e-6f)
        assertEquals(0f, out[2 * 19], 0f)
        assertEquals(0.0, engine.state().position, 0.0)
        engine.setGains(1.0, 0.25)
        engine.triggerSfx(0, 1.0)
        out = render(engine, 480)
        assertEquals(0.125f, out[2 * 20], 1e-6f)
        // With music playing the effect is added to it; with effects idle the music is untouched again.
        engine.setPaused(false)
        engine.setMotor(true)
        render(engine, 4_800)
        engine.triggerSfx(0, 1.0)
        val from = engine.state().position.toLong()
        out = render(engine, 480)
        assertEquals(f(TestSignals.rampLeft(from + 20)) + 0.125f, out[2 * 20], 1e-6f)
        assertEquals(f(TestSignals.rampLeft(from + 300)), out[2 * 300], 0f)
    }

    @Test fun surfaceNoiseOnlyExistsWhileTheRecordMovesUnderTheStylus() {
        val silence = ShortArray(2 * 200_000)
        val engine = engine(silence)
        engine.setCrackle(1.0)
        var out = render(engine, RATE)
        assertTrue("A stopped platter is silent", out.all { it == 0f })
        engine.setMotor(true)
        out = render(engine, RATE)
        val pops = out.count { abs(it) > 0.01f }
        assertTrue("Crackle is audible but sparse ($pops)", pops in 5..2_000)
        assertTrue(out.all { abs(it) <= 1f })
        engine.setStylusDown(false)
        render(engine, 4_800)
        assertTrue("A lifted stylus hears nothing", render(engine, RATE).all { it == 0f })
        engine.setStylusDown(true)
        engine.setCrackle(0.0)
        render(engine, 4_800)
        assertTrue(render(engine, RATE).all { it == 0f })
        // The generator is seeded, so two engines produce the same noise: qualification runs are repeatable.
        val first = engine(silence).also { it.setCrackle(0.7); it.setMotor(true) }
        val second = engine(silence).also { it.setCrackle(0.7); it.setMotor(true) }
        assertTrue(render(first, 24_000).contentEquals(render(second, 24_000)))
    }

    @Test fun anImpulseStaysOneFrameWideAndOnItsOwnSidesInBothDirections() {
        val engine = engine(TestSignals.impulse(40_000, 20_000))
        engine.setMotor(true)
        var out = render(engine, 30_000)
        for (n in 0 until 30_000) {
            assertEquals(if (n == 20_000) 32767 / 32768f else 0f, out[2 * n], 0f)
            assertEquals(if (n == 20_000) -32767 / 32768f else 0f, out[2 * n + 1], 0f)
        }
        engine.setRate(-1.0)
        out = render(engine, 20_000)
        assertEquals(32767 / 32768f, out[2 * 10_000], 0f)
        assertEquals(-32767 / 32768f, out[2 * 10_000 + 1], 0f)
        assertEquals(1, out.count { it > 0f })
        assertEquals(1, out.count { it < 0f })
    }

    @Test fun fastPlaybackOfASweepStaysBoundedAndDoesNotClip() {
        val engine = engine(TestSignals.chirp(400_000, RATE, 100.0, 12_000.0, 0.9))
        engine.setRate(4.0)
        engine.setMotor(true)
        val out = render(engine, 90_000)
        assertTrue(out.all { abs(it) <= 1f })
        assertEquals(0L, engine.state().clippedSamples)
        assertEquals(360_000.0, engine.state().position, 1e-6)
        // The averaging read keeps the top of the sweep (48 kHz after 4x) from folding back at full level.
        var tail = 0.0
        for (n in 80_000 until 90_000) tail += out[2 * n].toDouble() * out[2 * n]
        assertTrue("Out-of-band content is attenuated", Math.sqrt(tail / 10_000) < 0.45)
    }

    @Test fun enginesAreCreatedAndDestroyedRepeatedlyAndBadArgumentsAreRefused() {
        repeat(40) {
            VinylEngine(4 * VinylMath.CHUNK_BYTES).use { engine ->
                assertTrue(engine.openTrack(RATE, 100_000))
                assertTrue(engine.writeChunk(0, ShortArray(VinylMath.CHUNK_FRAMES * 2), VinylMath.CHUNK_FRAMES))
                assertTrue(engine.openTrack(44_100, 50_000))
                engine.setMotor(true)
                assertTrue(engine.renderOffline(FloatArray(960), 480, RATE))
            }
        }
        val engine = VinylEngine(4 * VinylMath.CHUNK_BYTES).also { engines += it }
        assertFalse(engine.openTrack(100, 1_000))
        assertFalse(engine.openTrack(RATE, 0))
        assertFalse("No track, no chunk", engine.writeChunk(0, ShortArray(16), 8))
        assertTrue(engine.openTrack(RATE, 20_000))
        assertFalse(engine.writeChunk(7, ShortArray(16), 8))
        assertFalse(engine.writeChunk(0, ShortArray(16), 9))
        assertFalse(engine.renderOffline(FloatArray(10), 480, RATE))
        engine.close()
        assertFalse("A closed engine refuses instead of crashing", engine.setMotor(true))
        assertFalse(engine.openTrack(RATE, 1_000))
    }

    private companion object {
        const val RATE = 48_000
        /** Frames after which the 5 ms declick fade-in has certainly finished. */
        const val FADE = 300
    }
}
