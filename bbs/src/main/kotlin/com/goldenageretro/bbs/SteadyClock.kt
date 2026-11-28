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

/**
 * The clock that times kept on the disk run on (IMPLEMENTATION-BASELINE-530; INV-222, INV-322; SUSTAINED-ABUSE-CONTRACT.md
 * AV-11): approvals, declines, missed calls, voice messages, posts and partial-file ages.
 *
 * It is the wall clock as it read when this clock was made, advanced from then on only by the monotonic clock [elapsed], and
 * never below a time already kept ([keepAtLeast], the saved high-water mark). So while Goldenage runs, the device's clock
 * set back never extends an approval, a cool-down or an age, and set forward never ages anything early; this clock neither
 * goes backwards nor stands still. A change made while Goldenage was not running is taken at the next start, never below
 * the mark.
 *
 * Waits inside one run (timeouts, retries, rate limits, grace) use [elapsed] itself, never this clock: [keepAtLeast] may
 * move it forward.
 */
class SteadyClock(private val wall: () -> Long, private val elapsed: () -> Long) : () -> Long {
    private var base = wall()
    private val since = elapsed()

    @Synchronized override fun invoke(): Long = base + (elapsed() - since)

    /** From now on never below [mark]: a time already kept is never undercut, so nothing kept is extended by a clock set back. */
    @Synchronized fun keepAtLeast(mark: Long) {
        val now = invoke()
        if (mark > now) base += mark - now
    }
}
