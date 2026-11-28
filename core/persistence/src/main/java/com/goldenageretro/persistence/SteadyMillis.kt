/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * A time of day that follows no clock change made while the process runs (IMPLEMENTATION-BASELINE-530; INV-322;
 * SUSTAINED-ABUSE-CONTRACT.md AV-11): the wall clock as it read at first use, advanced from then on only by the monotonic
 * clock [elapsed]. The device's clock set forward never ages anything early and set back never stamps anything in the past;
 * a change made while the process was not running is taken at its first use. Callers keep it at or above a time already
 * kept (the high-water mark) with [now]'s floor.
 */
internal class SteadyMillis(private val wall: () -> Long, private val elapsed: () -> Long) {
    private var base = 0L
    private var since = 0L
    private var started = false

    /** Now, never below [kept]: a time already written is never undercut, so nothing kept looks older than it is. */
    @Synchronized fun now(kept: Long = 0): Long {
        if (!started) { base = wall(); since = elapsed(); started = true }
        return maxOf(base + (elapsed() - since), kept)
    }
}
