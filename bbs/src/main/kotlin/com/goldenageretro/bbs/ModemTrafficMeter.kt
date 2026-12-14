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

import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free, zero-content-inspection transport activity meter for real Hayes Smartmodem RD/SD LEDs.
 *
 * Records only monotonic timestamps of real sent/received BBS frames (chat, boards, control, and file
 * transfers) without ever inspecting private payloads, and exposes bounded visual pulse windows so
 * brief chat bursts remain clearly visible while sustained file transfers glow smoothly.
 */
object ModemTrafficMeter {
    private const val PULSE_HOLD_MS = 165L

    private val lastTxMs = AtomicLong(Long.MIN_VALUE)
    private val lastRxMs = AtomicLong(Long.MIN_VALUE)
    private val totalTx = AtomicLong(0L)
    private val totalRx = AtomicLong(0L)

    @Volatile
    var elapsedClock: () -> Long = { System.nanoTime() / 1_000_000L }

    /** Records an authentic transmitted BBS frame. Safe from any worker thread. */
    fun noteTx(nowMs: Long = elapsedClock()) {
        lastTxMs.set(nowMs)
        totalTx.incrementAndGet()
    }

    /** Records an authentic received BBS frame. Safe from any worker thread. */
    fun noteRx(nowMs: Long = elapsedClock()) {
        lastRxMs.set(nowMs)
        totalRx.incrementAndGet()
    }

    /** True if genuine outbound traffic occurred within the bounded visual pulse hold window. */
    fun isTxActive(nowMs: Long = elapsedClock()): Boolean {
        val t = lastTxMs.get()
        return t != Long.MIN_VALUE && (nowMs - t) in 0L..PULSE_HOLD_MS
    }

    /** True if genuine inbound traffic occurred within the bounded visual pulse hold window. */
    fun isRxActive(nowMs: Long = elapsedClock()): Boolean {
        val r = lastRxMs.get()
        return r != Long.MIN_VALUE && (nowMs - r) in 0L..PULSE_HOLD_MS
    }

    fun txCount(): Long = totalTx.get()
    fun rxCount(): Long = totalRx.get()

    /** Resets transient pulse timestamps on hang-up or disconnect. */
    fun clearActivity() {
        lastTxMs.set(Long.MIN_VALUE)
        lastRxMs.set(Long.MIN_VALUE)
    }
}
