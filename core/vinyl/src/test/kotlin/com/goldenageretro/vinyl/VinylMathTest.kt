/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylMathTest {
    @Test fun `a 33 record on a 45 platter plays at 1_35 and a 45 on a 33 platter at 0_74074`() {
        assertEquals(1.35, VinylMath.authenticRate(Rpm.RPM_33, Rpm.RPM_45), 1e-12)
        assertEquals(0.740740740, VinylMath.authenticRate(Rpm.RPM_45, Rpm.RPM_33), 1e-9)
        assertEquals(1.0, VinylMath.authenticRate(Rpm.RPM_33, Rpm.RPM_33), 0.0)
        assertEquals(1.0, VinylMath.authenticRate(Rpm.RPM_45, Rpm.RPM_45), 0.0)
    }

    @Test fun `one revolution is 1_8 seconds of a 33 record and 1_333 seconds of a 45`() {
        assertEquals(1.8, VinylMath.secondsPerTurn(Rpm.RPM_33), 1e-12)
        assertEquals(1.3333333333, VinylMath.secondsPerTurn(Rpm.RPM_45), 1e-9)
        assertEquals(79380.0, VinylMath.framesPerTurn(Rpm.RPM_33, 44100), 1e-6)
        assertEquals(64000.0, VinylMath.framesPerTurn(Rpm.RPM_45, 48000), 1e-6)
    }

    @Test fun `chunk arithmetic matches the native chunk size`() {
        assertEquals(1 shl VinylMath.CHUNK_SHIFT, VinylMath.CHUNK_FRAMES)
        assertEquals(0, VinylMath.chunkOf(16383))
        assertEquals(1, VinylMath.chunkOf(16384))
        assertEquals(1, VinylMath.chunkCount(1))
        assertEquals(1, VinylMath.chunkCount(16384))
        assertEquals(2, VinylMath.chunkCount(16385))
        assertEquals(65536L, VinylMath.CHUNK_BYTES)
    }

    @Test fun `the shortest arc never jumps a turn when the finger crosses the zero angle`() {
        assertEquals(0.2, VinylMath.shortestArc(2 * PI - 0.1, 0.1), 1e-12)
        assertEquals(-0.2, VinylMath.shortestArc(0.1, 2 * PI - 0.1), 1e-12)
        assertEquals(0.2, VinylMath.shortestArc(PI - 0.1, -PI + 0.1), 1e-12)
        assertEquals(1.0, VinylMath.shortestArc(0.0, 1.0 + 6 * PI), 1e-9)
    }

    @Test fun `a full clockwise turn of a 33 record advances exactly 1_8 seconds of audio`() {
        val tracker = ScratchTracker(VinylMath.framesPerTurn(Rpm.RPM_33, 44100), 44100)
        tracker.begin(0.0, 1000.0, 0L)
        var target = ScratchTarget(0.0, 0.0)
        // 1.8 s for one turn is the record's own speed, so the hand's rate must read 1.0.
        for (step in 1..180) target = tracker.move((2 * PI * step / 180) % (2 * PI), step * 10_000_000L)
        assertEquals(1000.0 + 79380.0, target.frame, 1e-6)
        assertEquals(1.0, target.rate, 1e-6)
    }

    @Test fun `rapid direction changes follow the hand and a still finger holds the record`() {
        val tracker = ScratchTracker(VinylMath.framesPerTurn(Rpm.RPM_33, 48000), 48000)
        tracker.begin(1.0, 50_000.0, 0L)
        val forward = tracker.move(1.3, 8_000_000L)
        assertTrue(forward.frame > 50_000.0 && forward.rate > 0)
        val back = tracker.move(0.7, 16_000_000L)
        assertTrue(back.frame < forward.frame)
        val still = tracker.move(0.7, 24_000_000L)
        assertEquals(back.frame, still.frame, 0.0)
        val held = tracker.move(0.7, 200_000_000L)
        assertEquals(0.0, held.rate, 0.0)
        assertEquals(back.frame, held.frame, 0.0)
    }

    @Test fun `the reported hand speed is bounded and a touch on the spindle moves nothing`() {
        val tracker = ScratchTracker(VinylMath.framesPerTurn(Rpm.RPM_33, 48000), 48000)
        tracker.begin(0.0, 10_000.0, 0L)
        val flick = tracker.move(3.0, 1_000_000L)
        assertTrue(flick.rate <= VinylMath.MAX_SCRATCH_RATE)
        val centre = tracker.move(-2.0, 2_000_000L, steady = false)
        assertEquals(flick.frame, centre.frame, 0.0)
        assertEquals(0.0, centre.rate, 0.0)
        // The unsteady sample re-bases the angle, so the next steady one moves only by its own arc.
        val next = tracker.move(-1.9, 3_000_000L)
        assertEquals(flick.frame + 0.1 / (2 * PI) * 86400.0, next.frame, 1e-6)
    }
}
