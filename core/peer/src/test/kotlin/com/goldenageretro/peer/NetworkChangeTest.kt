/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.net.NetworkWatch
import com.goldenageretro.peer.net.NetworkWatch.Event.AVAILABLE
import com.goldenageretro.peer.net.NetworkWatch.Event.LOST
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.RetryPolicy
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device's network lost, regained and moved (IMPLEMENTATION-BASELINE-541; QA-09.16, AV-10): what the platform's reports
 * mean, driven here by a test-owned fake of Android's default-network callback, and what the relay pool does about them.
 */
class NetworkChangeTest {
    /** Stands in for Android's network objects: each connection of a network is a new one. */
    private class FakeNetwork(val name: String) { override fun toString() = name }

    private fun watch(): Pair<NetworkWatch, MutableList<NetworkWatch.Event>> {
        val watch = NetworkWatch()
        val heard = CopyOnWriteArrayList<NetworkWatch.Event>()
        watch.listen { heard += it }
        return watch to heard
    }

    // ---- what the reports mean ---------------------------------------------------------------------------------------

    @Test fun theFirstReportIsTheStartingPointNotAChange() {
        val (watch, heard) = watch()
        assertTrue("nothing known yet counts as online", watch.online)
        watch.available(FakeNetwork("wifi"))
        watch.initial(FakeNetwork("wifi"))
        assertEquals(emptyList<NetworkWatch.Event>(), heard)
        assertTrue(watch.online)
    }

    /** Android may report the new network first and the old one's loss afterwards: that is never "offline". */
    @Test fun aLateLossOfTheReplacedNetworkIsNotOffline() {
        val (watch, heard) = watch()
        val wifi = FakeNetwork("wifi")
        val mobile = FakeNetwork("mobile")
        watch.initial(wifi)
        watch.available(mobile)
        watch.lost(wifi)
        assertEquals(listOf(AVAILABLE), heard)
        assertTrue("still online on mobile", watch.online)
    }

    @Test fun aLossFirstThenTheNewNetworkIsLostThenAvailable() {
        val (watch, heard) = watch()
        val wifi = FakeNetwork("wifi")
        watch.initial(wifi)
        watch.lost(wifi)
        assertFalse(watch.online)
        watch.available(FakeNetwork("mobile"))
        assertEquals(listOf(LOST, AVAILABLE), heard)
        assertTrue(watch.online)
    }

    /** Airplane mode: the network goes, and the one that comes back is a new connection. */
    @Test fun airplaneModeIsLostThenAvailable() {
        val (watch, heard) = watch()
        val before = FakeNetwork("wifi#1")
        watch.initial(before)
        watch.lost(before)
        watch.lost(before)
        assertFalse(watch.online)
        watch.available(FakeNetwork("wifi#2"))
        assertEquals("one loss, one return", listOf(LOST, AVAILABLE), heard)
    }

    @Test fun startingWithNoNetworkIsToldAndAListenerAddedLaterHearsItAtOnce() {
        val (watch, heard) = watch()
        watch.initial(null)
        assertFalse(watch.online)
        assertEquals(listOf(LOST), heard)
        val late = CopyOnWriteArrayList<NetworkWatch.Event>()
        watch.listen { late += it }.use {
            assertEquals("told at once", listOf(LOST), late)
            watch.available(FakeNetwork("wifi"))
            assertEquals(listOf(LOST, AVAILABLE), late)
        }
    }

    @Test fun theSameNetworkReportedAgainIsNoChange() {
        val (watch, heard) = watch()
        val wifi = FakeNetwork("wifi")
        watch.initial(wifi)
        watch.available(wifi)
        watch.available(wifi)
        assertEquals(emptyList<NetworkWatch.Event>(), heard)
    }

    /** Reports from before a restart of the watcher never count afterwards; nothing is known until it reports again. */
    @Test fun aResetForgetsEverything() {
        val (watch, heard) = watch()
        watch.initial(null)
        watch.reset()
        assertTrue("unknown again: never claimed offline", watch.online)
        watch.initial(FakeNetwork("wifi"))
        assertEquals(listOf(LOST), heard)
    }

    @Test fun aListenerThatThrowsNeverStopsTheOthers() {
        val watch = NetworkWatch()
        val heard = CopyOnWriteArrayList<NetworkWatch.Event>()
        watch.listen { throw IllegalStateException("faulty listener") }
        watch.listen { heard += it }
        val wifi = FakeNetwork("wifi")
        watch.initial(wifi)
        watch.lost(wifi)
        assertEquals(listOf(LOST), heard)
    }

    @Test fun listenersAreBoundedAndClosingRemovesThem() {
        val watch = NetworkWatch()
        val handles = List(NetworkWatch.MAX_LISTENERS) { watch.listen { } }
        assertTrue(runCatching { watch.listen { } }.isFailure)
        handles.forEach { it.close() }
        assertEquals(0, watch.listening)
    }

    // ---- the relay pool's rule, in virtual time ------------------------------------------------------------------------

    /** A new network starts the backoff again, at most once per stable period: a flapping network never loops (INV-246). */
    @Test fun aNetworkChangeStartsTheBackoffAgainAtMostOncePerStablePeriod() {
        val p = RetryPolicy(baseMs = 1_000, maxMs = 300_000, stableMs = 30_000) { 0.0 }
        repeat(6) { p.connectFailed() }
        assertTrue(p.networkChanged(100_000))
        assertEquals(0, p.failuresInARow)
        assertEquals("the shortest wait again", 500L, p.connectFailed())
        assertFalse("a second change inside 30 s is not acted on", p.networkChanged(129_999))
        assertEquals("the backoff goes on growing", 1_000L, p.connectFailed())
        assertTrue(p.networkChanged(130_000))
    }

    // ---- the relay pool, against a real local relay --------------------------------------------------------------------

    /** Waits after a failure are long here (30 to 60 s), so only a network change can bring a quick retry. */
    private val slow = RelayPool.Settings(baseBackoffMs = 60_000, maxBackoffMs = 300_000, stableMs = 60_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 30_000, pingEveryMs = 10_000)

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun connected(pool: RelayPool) = pool.status().all { it.state == RelayPool.State.CONNECTED }

    @Test fun aRelayWaitingToRetryTriesAgainAtOnceWhenTheNetworkReturns() {
        TestRelay().use { relay ->
            RelayPool(listOf(relay.uri), { _, _ -> }, slow).use { pool ->
                waitUntil(5_000, "connected") { connected(pool) }
                relay.dropAll()
                waitUntil(5_000, "waiting to retry") { pool.status().single().state == RelayPool.State.WAITING }
                Thread.sleep(500)
                assertEquals("still waiting out its backoff", 1, relay.connections.get())
                pool.networkChanged()
                waitUntil(3_000, "reconnected at once") { relay.connections.get() == 2 && connected(pool) }
            }
        }
    }

    /** A connection made before the change is replaced on the new network, and its subscription goes on (INV-250). */
    @Test fun aConnectionMadeBeforeTheChangeIsReplacedAndTheSubscriptionGoesOn() {
        val key = Bip340.newSecretKey()
        val room = "room-" + System.nanoTime()
        val filter = mapOf("kinds" to listOf(20001), "#t" to listOf(room))
        TestRelay().use { relay ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            RelayPool(listOf(relay.uri), { _, e -> got += e }, slow).use { pool ->
                pool.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(pool) }
                pool.networkChanged()
                waitUntil(3_000, "replaced") { relay.connections.get() == 2 && connected(pool) }
                RelayPool(listOf(relay.uri), { _, _ -> }, slow).use { publisher ->
                    waitUntil(5_000, "publisher connected") { connected(publisher) }
                    publisher.publish(NostrEvent.signed(key, System.currentTimeMillis() / 1000, 20001, listOf(listOf("t", room)), "after"))
                    waitUntil(5_000, "delivered on the new connection") { got.any { it.content == "after" } }
                }
            }
        }
    }

    /**
     * The once-per-stable-period rule runs on the pool's own monotonic clock (baseline 530 with 541; INV-222, INV-246): a
     * second change inside the period is not acted on, and one after the given clock has passed it is, while the real time
     * between them is a second. Read from System.nanoTime() instead, the third change would be refused. The backoff (two to
     * four minutes) is longer than the period, so moving the clock by the period alone never ends the wait.
     */
    @Test fun aNetworkChangeIsRationedOnThePoolsMonotonicClock() {
        val monotonic = java.util.concurrent.atomic.AtomicLong(1_000_000)
        val longWaits = slow.copy(baseBackoffMs = 240_000, maxBackoffMs = 240_000)
        TestRelay(TestRelay.Mode.BUSY).use { busy ->
            RelayPool(listOf(busy.uri), { _, _ -> }, longWaits, elapsed = monotonic::get).use { pool ->
                waitUntil(5_000, "the first busy answer") { pool.status().single().failuresInARow == 1 }
                pool.networkChanged()
                waitUntil(3_000, "a retry at once") { pool.status().single().attempts == 2L }
                pool.networkChanged()
                Thread.sleep(1_000)
                assertEquals("a second change inside the period waits out the backoff", 2L, pool.status().single().attempts)
                monotonic.addAndGet(longWaits.stableMs)
                pool.networkChanged()
                waitUntil(3_000, "a retry once the given clock passed the period") { pool.status().single().attempts == 3L }
            }
        }
    }

    /** A network that flaps a hundred times costs each relay one extra attempt per stable period, never a loop (INV-246). */
    @Test fun aFlappingNetworkNeverMakesATightLoop() {
        TestRelay().use { ok -> TestRelay(TestRelay.Mode.BUSY).use { busy ->
            RelayPool(listOf(ok.uri, busy.uri), { _, _ -> }, slow).use { pool ->
                waitUntil(5_000, "the healthy relay connected and the busy one refused") {
                    pool.status().first { it.relay == ok.uri }.state == RelayPool.State.CONNECTED && busy.connections.get() >= 1
                }
                repeat(100) { pool.networkChanged(); Thread.sleep(10) }
                Thread.sleep(1_500)
                assertEquals("the healthy relay replaced once", 2, ok.connections.get())
                assertEquals("the busy relay tried once more", 2, busy.connections.get())
            }
        } }
    }
}
