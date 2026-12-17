/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import kotlin.math.abs
import kotlin.math.floor

/** A decoder reset starts the audio turn counter at zero. Keep the same physical disc at its last angle. */
internal class HopPlatterPhase {
    private var lastRaw: Double? = null
    private var offset = 0.0
    private var keepThroughLoad = false
    private var settledFrames = 0

    fun switchingTrack() {
        keepThroughLoad = lastRaw != null
        settledFrames = 0
    }

    fun replaceDisc() {
        lastRaw = null
        offset = 0.0
        keepThroughLoad = false
    }

    fun update(raw: Double, attached: Boolean, rate: Double, elapsedSeconds: Double) {
        if (!raw.isFinite()) return
        val previous = lastRaw
        lastRaw = raw
        if (!keepThroughLoad || previous == null) return
        val delta = raw - previous
        val bound = abs(rate) * elapsedSeconds.coerceIn(0.0, 0.12) + 0.012
        if (abs(delta) > bound || delta * rate < 0.0) {
            offset -= delta
            offset -= floor(offset)
        }
        if (attached && ++settledFrames >= 6) keepThroughLoad = false
    }

    fun degrees(turns: Double): Float {
        val adjusted = turns + offset
        return ((adjusted - floor(adjusted)) * 360.0).toFloat()
    }
}
