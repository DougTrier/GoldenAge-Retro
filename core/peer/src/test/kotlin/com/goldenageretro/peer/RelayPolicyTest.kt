/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.RetryPolicy
import com.goldenageretro.peer.relay.TokenBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The relay pool's decisions in virtual time, exactly (IMPLEMENTATION-BASELINE-69; INV-246, INV-249, INV-265): no clock,
 * no sleep, no socket. The pool's real-socket tests then only check that it follows these rules.
 */
class RelayPolicyTest {
    private fun policy(luck: Double = 0.0) = RetryPolicy(baseMs = 1_000, maxMs = 300_000, stableMs = 30_000) { luck }

    /** A busy or refusing relay: 500 ms, 1 s, 2 s, 4 s … never faster, capped at 2.5 minutes before jitter. */
    @Test fun failuresDoubleTheWaitUpToTheCap() {
        val p = policy(luck = 0.0)
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 128_000L, 150_000L, 150_000L),
            List(11) { p.connectFailed() })
        assertEquals(11, p.failuresInARow)
    }

    @Test fun jitterSpreadsTheWaitAcrossItsUpperHalf() {
        assertEquals(999L, policy(luck = 0.999).connectFailed())
        val low = policy(luck = 0.0).also { repeat(4) { _ -> it.connectFailed() } }.connectFailed()
        val high = policy(luck = 0.999).also { repeat(4) { _ -> it.connectFailed() } }.connectFailed()
        assertEquals(8_000L, low)
        assertTrue("two devices with different luck wait differently: $low, $high", high in 8_001..15_999)
    }

    /** A relay that accepts and drops at once never resets the count: it keeps backing off. */
    @Test fun aFlappingRelayKeepsBackingOff() {
        val p = policy()
        var now = 0L
        val waits = List(6) { p.connected(now); now += 50; p.disconnected(now).also { now += it } }
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L), waits)
    }

    /** A connection that held 30 seconds is recovery: the next failure starts again from the shortest wait. */
    @Test fun onlyAConnectionThatHeldResetsTheCount() {
        val p = policy()
        repeat(5) { p.connectFailed() }
        p.connected(1_000)
        assertEquals("held 29.999 s: not yet (the sixth failure in a row)", 16_000L, p.disconnected(1_000 + 29_999))
        p.connected(100_000)
        assertEquals("held 30 s: reset", 500L, p.disconnected(130_000))
        assertEquals(1, p.failuresInARow)
    }

    /** The CPU budget: a burst of up to 500 ms at once, then 100 ms a second, never more than the burst saved up. */
    @Test fun theBucketHoldsABurstAndRefillsAtItsRate() {
        var nanos = 0L
        val ms = 1_000_000L
        val b = TokenBucket(refillMsPerSecond = 100, burstMs = 500) { nanos }
        repeat(5) { assertTrue("check $it inside the burst", b.mayProceed()); b.spent(100 * ms) }
        assertTrue("the burst is used up", !b.mayProceed())
        nanos += 500_000_000 // half a second: 50 ms back
        assertTrue(b.mayProceed()); b.spent(50 * ms)
        assertTrue(!b.mayProceed())
        nanos += 3_600_000_000_000 // an hour idle
        repeat(5) { assertTrue(b.mayProceed()); b.spent(100 * ms) }
        assertTrue("never more than the burst saved up", !b.mayProceed())
    }

    /** One check may overdraw by itself; the debt is repaid before the next may start. */
    @Test fun anOverdrawIsRepaidBeforeTheNextCheck() {
        var nanos = 0L
        val b = TokenBucket(refillMsPerSecond = 100, burstMs = 500) { nanos }
        assertTrue(b.mayProceed()); b.spent(900_000_000) // 900 ms: 400 ms in debt
        nanos += 3_999_000_000
        assertTrue("399.9 ms repaid of 400", !b.mayProceed())
        nanos += 2_000_000
        assertTrue(b.mayProceed())
    }
}
