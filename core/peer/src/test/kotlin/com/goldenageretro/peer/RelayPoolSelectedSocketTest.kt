/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Actual owned loopback TCP/WS integration, never TLS, Android, public relay or BBS file-delivery qualification. */
class RelayPoolSelectedSocketTest {
    private val key = Bip340.newSecretKey()
    private val fast = RelayPool.Settings(baseBackoffMs = 20, maxBackoffMs = 40, stableMs = 100,
        connectTimeoutMs = 500, idleTimeoutMs = 2_000, pingEveryMs = 50)
    private fun event(text: String) = NostrEvent.signed(key, 1_800_000_000, 20001, emptyList(), text)
    private fun endpoint(relay: TestRelay) = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, true))
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!condition()) { assertTrue(what, System.nanoTime() < deadline); Thread.sleep(5) }
    }
    private fun live(pool: RelayPool): RelayPool.SelectedHandle {
        waitFor("selected connection ready") { pool.selectedHandle() != null }
        return checkNotNull(pool.selectedHandle())
    }
    private fun closeFixture(pool: RelayPool, vararg relays: TestRelay) {
        pool.close()
        assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.awaitSelectedRetirement()!!.lifetime)
        for (relay in relays) { relay.close(); assertTrue("owned loopback accept/workers retired", relay.awaitOwnedThreads()) }
    }

    @Test(timeout = 12_000) fun selectedOfferNeverBroadcastsButLegacyPublishStillCountsBothActualWrites() {
        val selected = TestRelay(); val other = TestRelay()
        val pool = RelayPool(listOf(selected.uri, other.uri), { _, _ -> }, fast, selectedEndpoint = endpoint(selected))
        try {
            val handle = live(pool)
            waitFor("both relays connected") { pool.status().all { it.state == RelayPool.State.CONNECTED } }
            val child = event("selected child")
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(handle, child, true))
            waitFor("selected child on actual socket") { selected.stored.any { it["id"] == child.id } }
            assertTrue("file output has no broadcast fallback", other.stored.none { it["id"] == child.id })
            val chat = event("ordinary publish")
            assertEquals(2, pool.publish(chat))
            waitFor("ordinary event reached both") { selected.stored.any { it["id"] == chat.id } && other.stored.any { it["id"] == chat.id } }
            waitFor("owned native pinger reached server") { selected.clientPingFrames.get() > 0 }
            selected.pingClients()
            waitFor("receive autoPONG reached server") { selected.pongReplies.get() > 0 }
        } finally { closeFixture(pool, selected, other) }
    }

    @Test(timeout = 12_000) fun reqCloseOriginAndNetworkReplacementStayOnTheSelectedGeneration() {
        val selected = TestRelay(); val other = TestRelay()
        val got = CopyOnWriteArrayList<Pair<RelayPool.Origin, NostrEvent>>()
        val global = CopyOnWriteArrayList<NostrEvent>()
        val pool = RelayPool(listOf(selected.uri, other.uri), { _, e -> global += e }, fast, selectedEndpoint = endpoint(selected))
        try {
            pool.subscribeFrom("owned", mapOf("kinds" to listOf(20001)), selected.uri) { origin, e -> got += origin to e }
            val old = live(pool)
            waitFor("selected REQ") { "owned" in selected.requests }
            assertTrue(other.requests.isEmpty())
            waitFor("both actual server connections registered") { selected.liveConnections == 1 && other.liveConnections == 1 }
            val child = event("origin")
            other.unsolicited("owned", child.toMap())
            selected.pingClients(); other.pingClients()
            waitFor("both read loops passed hostile event") { selected.pongReplies.get() > 0 && other.pongReplies.get() > 0 }
            assertTrue(got.isEmpty()); assertTrue(global.isEmpty())
            selected.unsolicited("owned", child.toMap())
            waitFor("selected provenance delivered") { got.size == 1 }
            assertEquals(selected.uri, got.single().first.relay)
            assertEquals(old.generation, got.single().first.generation)
            pool.networkChanged()
            waitFor("new selected generation") { pool.selectedHandle()?.generation?.let { it > old.generation } == true }
            val replacement = live(pool)
            assertEquals(RelayPool.SelectedOffer.UNAVAILABLE, pool.offerSelected(old, event("obsolete"), true))
            assertNotSame(old, replacement)
            waitFor("subscription replay after replacement") { selected.requests.count { it == "owned" } >= 2 }
            pool.unsubscribe("owned")
            waitFor("selected subscription CLOSE") { "owned" in selected.closeRequests }
            assertTrue(other.closeRequests.isEmpty())
        } finally { closeFixture(pool, selected, other) }
    }

    @Test(timeout = 12_000) fun validPeerCloseWritesOwnedCloseThenRetiresBeforeNormalBackoff() {
        val relay = TestRelay()
        val backoffEntered = java.util.concurrent.CountDownLatch(1)
        val backoffRelease = java.util.concurrent.CountDownLatch(1)
        val pool = RelayPool(listOf(relay.uri), { _, _ -> }, fast, selectedEndpoint = endpoint(relay), waiter = {
            backoffEntered.countDown(); backoffRelease.await(3, TimeUnit.SECONDS)
        })
        try {
            live(pool)
            // REQ observed by TestRelay is the fence that its live connection registry exists.
            pool.subscribe("fence", emptyMap())
            waitFor("server ready for valid Close") { "fence" in relay.requests }
            relay.closeClients()
            assertTrue(backoffEntered.await(2, TimeUnit.SECONDS))
            assertEquals(RelayPool.SelectedLifetime.RETIRED, pool.selectedStatus()!!.lifetime)
            assertFalse(pool.selectedStatus()!!.quarantined)
            assertNull(pool.selectedHandle())
            waitFor("actual owned Close response") { relay.clientCloseFrames.get() == 1 }
            assertTrue(pool.selectedStatus()!!.output!!.rawAbortSucceeded)
            assertEquals(com.goldenageretro.peer.relay.RelayWriter.Disposal.COMPLETE, pool.selectedStatus()!!.output!!.disposal)
        } finally { pool.close(); backoffRelease.countDown(); closeFixture(pool, relay) }
    }

    @Test(timeout = 12_000) fun actualReaderEofRetiresPingerAndSocketBeforeBackoff() {
        val relay = TestRelay()
        val retryEntered = java.util.concurrent.CountDownLatch(1)
        val retryRelease = java.util.concurrent.CountDownLatch(1)
        val pool = RelayPool(listOf(relay.uri), { _, _ -> }, fast, selectedEndpoint = endpoint(relay), waiter = {
            retryEntered.countDown(); retryRelease.await(3, TimeUnit.SECONDS)
        })
        try {
            live(pool); waitFor("actual server registered") { relay.liveConnections == 1 }
            relay.dropAll()
            assertTrue(retryEntered.await(2, TimeUnit.SECONDS))
            val status = pool.selectedStatus()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertNotNull(status.originalFailure)
            assertFalse(status.quarantined)
            assertTrue(checkNotNull(status.output).rawAbortSucceeded)
            assertEquals(com.goldenageretro.peer.relay.RelayWriter.Disposal.COMPLETE, checkNotNull(status.output).disposal)
            assertNull(pool.selectedHandle())
        } finally { pool.close(); retryRelease.countDown(); closeFixture(pool, relay) }
    }

    @Test(timeout = 12_000) fun actualIdleTimeoutRetiresSelectedPingerBeforeRetry() {
        val relay = TestRelay(TestRelay.Mode.MUTE)
        val retryEntered = java.util.concurrent.CountDownLatch(1)
        val retryRelease = java.util.concurrent.CountDownLatch(1)
        val pool = RelayPool(listOf(relay.uri), { _, _ -> }, fast.copy(idleTimeoutMs = 300), selectedEndpoint = endpoint(relay), waiter = {
            retryEntered.countDown(); retryRelease.await(3, TimeUnit.SECONDS)
        })
        try {
            live(pool)
            assertTrue(retryEntered.await(2, TimeUnit.SECONDS))
            val status = pool.selectedStatus()!!
            assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
            assertTrue(status.originalFailure is java.net.SocketTimeoutException)
            assertFalse(status.quarantined)
            assertTrue(checkNotNull(status.output).rawAbortSucceeded)
            assertEquals(com.goldenageretro.peer.relay.RelayWriter.Disposal.COMPLETE, checkNotNull(status.output).disposal)
            assertNull(pool.selectedHandle())
        } finally { pool.close(); retryRelease.countDown(); closeFixture(pool, relay) }
    }

    @Test(timeout = 12_000) fun endpointEmitterPacingSurvivesNetworkGenerationAndIndependentChildren() {
        val relay = TestRelay()
        val emitterStarts = CopyOnWriteArrayList<Long>()
        val pool = RelayPool(listOf(relay.uri), { _, _ -> }, fast, selectedEndpoint = endpoint(relay), elapsed = {
            val now = System.nanoTime() / 1_000_000
            if (Thread.currentThread().name.startsWith("goldenage-relay-writer-")) emitterStarts += now
            now
        })
        try {
            val first = live(pool)
            val childA = event("child A")
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(first, childA, true))
            waitFor("first emitter start") { emitterStarts.size == 1 }
            // Emitter start is not delivery; observe the first child before deliberately aborting its transport.
            waitFor("first exact child on actual relay before network replacement") { relay.stored.any { it["id"] == childA.id } }
            pool.networkChanged()
            waitFor("replacement live") { pool.selectedHandle()?.generation?.let { it > first.generation } == true }
            val second = live(pool)
            // The same endpoint slot, rather than either child or connection, owns the previous emitter start.
            if (System.nanoTime() / 1_000_000 - emitterStarts.single() < 1_000) assertFalse(pool.bulkReady(second))
            waitFor("one-second shared endpoint spacing") { pool.bulkReady(second) }
            assertEquals(RelayPool.SelectedOffer.ACCEPTED, pool.offerSelected(second, event("child B"), true))
            waitFor("second emitter start") { emitterStarts.size == 2 }
            assertTrue("emitter timestamps, not OS wire-arrival timestamps", emitterStarts[1] - emitterStarts[0] >= 1_000)
            waitFor("both children on actual socket") { relay.stored.size == 2 }
        } finally { closeFixture(pool, relay) }
    }
}
