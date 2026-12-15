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
import kotlin.math.abs

/** A turntable speed, and equally the speed a record was mastered for. */
enum class Rpm(val perMinute: Double) {
    RPM_33(100.0 / 3.0),
    RPM_45(45.0),
}

/** The physical relationships a real deck obeys; pure arithmetic, shared by the engine and its tests. */
object VinylMath {
    /** Frames in one cached PCM chunk; must match `kChunkFrames` in vinyl_engine.h. */
    const val CHUNK_FRAMES: Int = 16384
    const val CHUNK_SHIFT: Int = 14
    /** Bytes one cached chunk occupies: stereo 16-bit. */
    const val CHUNK_BYTES: Long = CHUNK_FRAMES * 4L
    const val MAX_RATE: Double = 4.0
    const val MAX_SCRATCH_RATE: Double = 8.0

    /** Authentic Vinyl Mode: a 33⅓ record on a 45 platter plays 1.35x; a 45 on a 33⅓ platter 0.74074x. */
    fun authenticRate(record: Rpm, platter: Rpm): Double = platter.perMinute / record.perMinute

    /** One revolution of a record is this much recorded audio: 1.8 s at 33⅓, 1.333 s at 45. */
    fun secondsPerTurn(record: Rpm): Double = 60.0 / record.perMinute

    fun framesPerTurn(record: Rpm, sampleRate: Int): Double = secondsPerTurn(record) * sampleRate

    fun chunkOf(frame: Long): Int = (frame shr CHUNK_SHIFT).toInt()

    fun chunkCount(frames: Long): Int = ((frames + CHUNK_FRAMES - 1) shr CHUNK_SHIFT).toInt()

    /** The shortest signed arc from [from] to [to], in (-pi, pi]; a finger crossing 0/2pi does not jump a turn. */
    fun shortestArc(from: Double, to: Double): Double {
        var delta = (to - from) % (2 * PI)
        if (delta > PI) delta -= 2 * PI
        if (delta <= -PI) delta += 2 * PI
        return delta
    }
}

/** Where the hand wants the record ([frame]) and how fast it is moving it ([rate], signed, 1.0 = normal speed). */
class ScratchTarget(val frame: Double, val rate: Double)

/**
 * Turns a finger's angle around the spindle into a position on the recording.
 *
 * The audio is addressed absolutely, by accumulated rotation, so the cursor cannot drift from the hand
 * however long a scratch lasts. Angles grow clockwise, the direction a record plays.
 */
class ScratchTracker(private val framesPerTurn: Double, private val sampleRate: Int) {
    private var angle = 0.0
    private var frame = 0.0
    private var timeNanos = 0L
    private var rate = 0.0

    fun begin(angleRadians: Double, positionFrames: Double, nowNanos: Long) {
        angle = angleRadians
        frame = positionFrames
        timeNanos = nowNanos
        rate = 0.0
    }

    /**
     * A new finger sample. [steady] is false when the finger is too close to the spindle for its angle to
     * mean anything; the record is then simply held where it is.
     */
    fun move(angleRadians: Double, nowNanos: Long, steady: Boolean = true): ScratchTarget {
        val elapsed = (nowNanos - timeNanos) / 1e9
        if (!steady) {
            angle = angleRadians
            timeNanos = nowNanos
            rate = 0.0
            return ScratchTarget(frame, 0.0)
        }
        val moved = VinylMath.shortestArc(angle, angleRadians) / (2 * PI) * framesPerTurn
        angle = angleRadians
        frame += moved
        if (elapsed > 0.0) {
            val instant = (moved / sampleRate / elapsed).coerceIn(-VinylMath.MAX_SCRATCH_RATE, VinylMath.MAX_SCRATCH_RATE)
            // After a pause the old velocity says nothing; otherwise blend lightly to tame touch jitter.
            rate = if (elapsed > STALE_SECONDS) instant else 0.5 * rate + 0.5 * instant
            if (abs(rate) < 1e-4) rate = 0.0
            timeNanos = nowNanos
        }
        return ScratchTarget(frame, rate)
    }

    private companion object { const val STALE_SECONDS = 0.05 }
}
