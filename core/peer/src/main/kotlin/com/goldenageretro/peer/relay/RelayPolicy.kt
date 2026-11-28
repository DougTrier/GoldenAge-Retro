/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

/**
 * One relay's retry rule, decided on the times and luck it is given, so it can be tested exactly (IMPLEMENTATION-BASELINE-69;
 * INV-246, INV-265). Each failure — a refused connect, a busy answer, or a connection that did not hold — adds one to
 * [failuresInARow] and returns the wait before the next try ([RelayPool.backoffMs]: doubling, capped, with equal jitter).
 * Only a connection that stayed up [stableMs] resets the count, so a relay that accepts and drops at once keeps backing off;
 * so does a change of the device's network, at most once per [stableMs] ([networkChanged]).
 */
class RetryPolicy(private val baseMs: Long, private val maxMs: Long, private val stableMs: Long, private val luck: () -> Double) {
    var failuresInARow = 0
        private set
    private var connectedAt: Long? = null
    private var networkChangedAt: Long? = null

    /** A connect attempt failed (refused, timed out, or answered busy): the wait before the next. */
    @Synchronized fun connectFailed(): Long { connectedAt = null; failuresInARow++; return waitMs() }

    @Synchronized fun connected(now: Long) { connectedAt = now }

    /**
     * The device's network came back or moved to another (IMPLEMENTATION-BASELINE-541; QA-09.16): failures on the old network
     * say nothing about the new one, so the count starts again and the relay may try at once. True at most once per
     * [stableMs] ([now] on a monotonic clock), so a network that flaps never makes a tight loop (INV-246); false means keep
     * waiting as already decided.
     */
    @Synchronized fun networkChanged(now: Long): Boolean {
        networkChangedAt?.let { if (now - it < stableMs) return false }
        networkChangedAt = now
        failuresInARow = 0
        return true
    }

    /** The connection ended: the wait before reconnecting. A connection that held [stableMs] counts as recovery. */
    @Synchronized fun disconnected(now: Long): Long {
        val held = connectedAt?.let { now - it } ?: 0
        connectedAt = null
        if (held >= stableMs) failuresInARow = 0
        failuresInARow++
        return waitMs()
    }

    private fun waitMs() = RelayPool.backoffMs(failuresInARow, baseMs, maxMs, luck())
}

/**
 * A CPU-time budget as a token bucket (INV-249): it holds at most [burstMs] and refills at [refillMsPerSecond]; work may
 * start while any time is left, and what it spent is taken afterwards (so one piece of work may overdraw by itself). The
 * clock is given in nanoseconds so tests can run it in virtual time.
 */
class TokenBucket(private val refillMsPerSecond: Long, private val burstMs: Long, private val nanos: () -> Long) {
    private var tokensNanos = burstMs * 1_000_000
    private var refilledAt = nanos()

    fun mayProceed(): Boolean {
        val now = nanos()
        tokensNanos = minOf(burstMs * 1_000_000, tokensNanos + (now - refilledAt) * refillMsPerSecond / 1_000)
        refilledAt = now
        return tokensNanos > 0
    }

    fun spent(nanosSpent: Long) { tokensNanos -= nanosSpent }
}
