/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Additive receive-provenance proof against owned loopback WebSocket relays (baseline698). */
class RelayPoolOriginTest {
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 500, stableMs = 1_000,
        connectTimeoutMs = 400, idleTimeoutMs = 2_000, pingEveryMs = 300)
    private val key = Bip340.newSecretKey()
    private val room = "origin-" + System.nanoTime()
    private val filter = mapOf("kinds" to listOf(20001), "#t" to listOf(room))
    private fun event(text: String) = NostrEvent.signed(key, System.currentTimeMillis() / 1000, 20001,
        listOf(listOf("t", room)), text)
    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < end) { "$what did not happen" }
            Thread.sleep(10)
        }
    }
    private fun connected(pool: RelayPool) = pool.status().all { it.state == RelayPool.State.CONNECTED }

    @Test fun selectedReqAndCloseReachOnlyTheirConfiguredRelay() {
        TestRelay().use { a -> TestRelay().use { b ->
            RelayPool(listOf(a.uri, b.uri), { _, _ -> }, fast).use { pool ->
                waitFor("both connections") { connected(pool) }
                pool.subscribeFrom("selected", filter, a.uri) { _, _ -> }
                // A legacy REQ is a wire-order barrier on both sockets, not a timing-only absence assertion.
                pool.subscribe("barrier", filter)
                waitFor("REQ barriers") { "barrier" in a.requests && "barrier" in b.requests }
                assertTrue("selected REQ on exact relay", "selected" in a.requests)
                assertFalse("no selected REQ on other relay", "selected" in b.requests)
                pool.unsubscribe("selected")
                pool.unsubscribe("barrier")
                waitFor("CLOSE barriers") { "barrier" in a.closeRequests && "barrier" in b.closeRequests }
                assertTrue("selected CLOSE on exact relay", "selected" in a.closeRequests)
                assertFalse("no selected CLOSE on other relay", "selected" in b.closeRequests)
            }
        } }
    }

    @Test fun anOrdinaryFirstCopyCannotSuppressTheSelectedCopy() {
        TestRelay().use { a -> TestRelay().use { b ->
            val ordinary = CopyOnWriteArrayList<String>()
            val selected = CopyOnWriteArrayList<Pair<RelayPool.Origin, String>>()
            RelayPool(listOf(a.uri, b.uri), { _, e -> ordinary += e.id }, fast).use { pool ->
                pool.subscribe("ordinary", filter)
                pool.subscribeFrom("selected", filter, a.uri) { origin, e -> selected += origin to e.id }
                waitFor("subscriptions") { "ordinary" in b.requests && "selected" in a.requests }
                val e = event("same event, independent namespaces")
                b.unsolicited("ordinary", e.toMap())
                waitFor("ordinary copy first") { ordinary.size == 1 }
                assertTrue(pool.hasSeen(e.id))
                a.unsolicited("selected", e.toMap())
                waitFor("selected copy") { selected.size == 1 }
                a.unsolicited("selected", e.toMap())
                val barrier = event("after the duplicate")
                a.unsolicited("selected", barrier.toMap())
                waitFor("selected duplicate barrier") { selected.size == 2 }
                assertEquals(listOf(e.id, barrier.id), selected.map { it.second })
                assertEquals(a.uri, selected.first().first.relay)
                assertTrue(selected.first().first.generation > 0)
            }
        } }
    }

    @Test fun anUnsolicitedWrongOriginSpendsNoVerificationOrSeenEntry() {
        TestRelay().use { a -> TestRelay().use { b ->
            val selected = CopyOnWriteArrayList<String>()
            val ordinary = CopyOnWriteArrayList<String>()
            RelayPool(listOf(a.uri, b.uri), { _, e -> ordinary += e.id }, fast).use { pool ->
                pool.subscribeFrom("selected", filter, a.uri) { _, e -> selected += e.id }
                pool.subscribe("barrier", filter)
                waitFor("subscriptions") { "selected" in a.requests && "barrier" in b.requests }
                val e = event("valid event at forbidden origin")
                val beforePongs = b.pongReplies.get()
                b.unsolicited("selected", e.toMap())
                b.unsolicited("selected", mapOf("id" to "malformed"))
                b.pingClients()
                waitFor("wrong-origin frames passed by reader") { b.pongReplies.get() > beforePongs }
                assertTrue(selected.isEmpty())
                assertTrue(ordinary.isEmpty())
                assertEquals("wrong origin spent no signature work", 0L, pool.verifyNanos.get())
                assertEquals("wrong origin remembered nothing", 0, pool.seenCount)
                assertFalse(pool.hasSeen(e.id))
                assertEquals("wrong-origin malformed event was not parsed", 0L, pool.refused.get())
                a.unsolicited("selected", e.toMap())
                waitFor("eligible selected copy") { selected == listOf(e.id) }
                assertEquals("no wrong-origin parse refusal", 0L, pool.refused.get())
                assertEquals("only selected namespace", 1, pool.seenCount)
                assertFalse("selected-only id is not legacy seen", pool.hasSeen(e.id))
            }
        } }
    }

    @Test fun replacementRegistrationHasANewDedupNamespaceAndCallback() {
        TestRelay().use { relay ->
            val first = CopyOnWriteArrayList<String>()
            val replacement = CopyOnWriteArrayList<String>()
            RelayPool(listOf(relay.uri), { _, _ -> }, fast).use { pool ->
                pool.subscribeFrom("selected", filter, relay.uri) { _, e -> first += e.id }
                waitFor("first registration") { "selected" in relay.requests }
                val e = event("may be delivered to a new registration")
                relay.stored += e.toMap()
                relay.unsolicited("selected", e.toMap())
                waitFor("first callback") { first.size == 1 }
                pool.subscribeFrom("selected", filter, relay.uri) { _, value -> replacement += value.id }
                waitFor("replacement replay") { replacement.size == 1 }
                assertEquals(listOf(e.id), first.toList())
                assertEquals(listOf(e.id), replacement.toList())
                assertEquals("independent registration entries", 2, pool.seenCount)
                pool.unsubscribe("selected")
                assertFalse(pool.hasSeen(e.id))
            }
        }
    }

    @Test fun verificationStartedForAnOldRegistrationCannotCallItsReplacement() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val enabled = java.util.concurrent.atomic.AtomicBoolean(false)
        val kinds = object : AbstractList<Int>() {
            override val size: Int get() = 1
            override fun get(index: Int): Int {
                if (enabled.get() && Thread.currentThread().name.startsWith("relay ") &&
                    Thread.currentThread().stackTrace.any { it.methodName == "matches" }) {
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "test gate expired" }
                }
                return 20001
            }
        }
        val heldFilter = mapOf("kinds" to kinds, "#t" to listOf(room))
        TestRelay().use { relay ->
            val old = CopyOnWriteArrayList<String>()
            val replacement = CopyOnWriteArrayList<String>()
            RelayPool(listOf(relay.uri), { _, _ -> }, fast).use { pool ->
                try {
                    pool.subscribeFrom("selected", heldFilter, relay.uri) { _, e -> old += e.id }
                    waitFor("initial REQ") { "selected" in relay.requests }
                    enabled.set(true)
                    val e = event("paused before signature work")
                    relay.stored += e.toMap()
                    relay.unsolicited("selected", e.toMap())
                    assertTrue("reader entered old filter", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    pool.subscribeFrom("selected", filter, relay.uri) { _, value -> replacement += value.id }
                    release.countDown()
                    waitFor("replacement's replay") { replacement.size == 1 }
                    val pongs = relay.pongReplies.get()
                    relay.pingClients()
                    waitFor("reader settled") { relay.pongReplies.get() > pongs }
                    assertTrue("old verification is no longer admitted", old.isEmpty())
                    assertEquals(listOf(e.id), replacement.toList())
                    assertEquals("old verifier did not create a tombstone", 1, pool.seenCount)
                } finally { release.countDown() }
            }
        }
    }

    @Test fun aReconnectCarriesANewActualConnectionGeneration() {
        TestRelay().use { relay ->
            val got = CopyOnWriteArrayList<Pair<RelayPool.Origin, String>>()
            RelayPool(listOf(relay.uri), { _, _ -> }, fast).use { pool ->
                pool.subscribeFrom("selected", filter, relay.uri) { origin, e -> got += origin to e.id }
                waitFor("first subscription") { relay.requests.count { it == "selected" } >= 1 }
                relay.unsolicited("selected", event("before reconnect").toMap())
                waitFor("first event") { got.size == 1 }
                val requestsBefore = relay.requests.count { it == "selected" }
                relay.dropAll()
                waitFor("reconnected subscription") {
                    relay.requests.count { it == "selected" } > requestsBefore && connected(pool)
                }
                relay.unsolicited("selected", event("after reconnect").toMap())
                waitFor("second event") { got.size == 2 }
                assertEquals(relay.uri, got[0].first.relay)
                assertEquals(relay.uri, got[1].first.relay)
                assertTrue("generation is never reused", got[1].first.generation > got[0].first.generation)
            }
        }
    }

    @Test fun verificationFromARetiredSocketCannotReachTheSelectedCallback() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val enabled = java.util.concurrent.atomic.AtomicBoolean(false)
        val kinds = object : AbstractList<Int>() {
            override val size: Int get() = 1
            override fun get(index: Int): Int {
                if (enabled.get() && Thread.currentThread().name.startsWith("relay ") &&
                    Thread.currentThread().stackTrace.any { it.methodName == "matches" }) {
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "test gate expired" }
                }
                return 20001
            }
        }
        val heldFilter = mapOf("kinds" to kinds, "#t" to listOf(room))
        TestRelay().use { relay ->
            val got = CopyOnWriteArrayList<String>()
            RelayPool(listOf(relay.uri), { _, _ -> }, fast).use { pool ->
                try {
                    pool.subscribeFrom("selected", heldFilter, relay.uri) { _, e -> got += e.id }
                    waitFor("initial REQ") { "selected" in relay.requests }
                    enabled.set(true)
                    val stale = event("retired while verifier pending")
                    relay.unsolicited("selected", stale.toMap())
                    assertTrue("old reader paused", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    val beforeRequests = relay.requests.count { it == "selected" }
                    pool.networkChanged()
                    enabled.set(false)
                    release.countDown()
                    waitFor("replacement socket REQ") {
                        relay.requests.count { it == "selected" } > beforeRequests && connected(pool)
                    }
                    val fresh = event("current socket")
                    relay.unsolicited("selected", fresh.toMap())
                    waitFor("current socket callback") { fresh.id in got }
                    assertEquals("retired generation never delivered", listOf(fresh.id), got.toList())
                    assertFalse(pool.hasSeen(stale.id))
                    assertEquals("no retired seen entry", 1, pool.seenCount)
                } finally { enabled.set(false); release.countDown() }
            }
        }
    }

    @Test fun legacyAndSelectedSeenEntriesShareOneTotalBound() {
        TestRelay().use { relay ->
            val ordinary = CopyOnWriteArrayList<String>()
            val selected = CopyOnWriteArrayList<String>()
            val settings = fast.copy(seenCapacity = 5, verifyMsPerSecond = 100_000, verifyBurstMs = 100_000)
            RelayPool(listOf(relay.uri), { _, e -> ordinary += e.id }, settings).use { pool ->
                pool.subscribe("ordinary", filter)
                pool.subscribeFrom("selected", filter, relay.uri) { _, e -> selected += e.id }
                waitFor("both subscriptions") { relay.requests.containsAll(listOf("ordinary", "selected")) }
                repeat(8) { n ->
                    val e = event("bounded$n")
                    relay.unsolicited("ordinary", e.toMap())
                    relay.unsolicited("selected", e.toMap())
                    waitFor("two independent deliveries $n") { ordinary.size == n + 1 && selected.size == n + 1 }
                    assertTrue("one combined capacity", pool.seenCount <= 5)
                }
                assertEquals(8, ordinary.size)
                assertEquals(8, selected.size)
                assertEquals(5, pool.seenCount)
            }
        }
    }

    @Test fun unconfiguredUrisAreRefusedAndUnavailableConfiguredRelaysDoNotFallback() {
        TestRelay(TestRelay.Mode.BUSY).use { busy -> TestRelay().use { healthy ->
            val got = CopyOnWriteArrayList<String>()
            RelayPool(listOf(busy.uri, healthy.uri), { _, _ -> }, fast).use { pool ->
                val differentPath = URI(busy.uri.toASCIIString() + "not-configured")
                try {
                    pool.subscribeFrom("wrong", filter, differentPath) { _, _ -> }
                    throw AssertionError("unconfigured URI accepted")
                } catch (_: IllegalArgumentException) { }
                pool.subscribeFrom("selected", filter, busy.uri) { _, e -> got += e.id }
                pool.subscribe("barrier", filter)
                waitFor("healthy registration barrier") { "barrier" in healthy.requests }
                assertFalse("no fallback REQ", "selected" in healthy.requests)
                val beforePongs = healthy.pongReplies.get()
                healthy.unsolicited("selected", event("wrong fallback").toMap())
                healthy.pingClients()
                waitFor("wrong fallback passed reader") { healthy.pongReplies.get() > beforePongs }
                assertTrue(got.isEmpty())
                assertEquals(0, pool.seenCount)
            }
        } }
    }

    @Test fun ordinaryPublishStillCountsActualWritesAndSelectedSubscriptionsShareTheCap() {
        TestRelay().use { a -> TestRelay().use { b ->
            RelayPool(listOf(a.uri, b.uri), { _, _ -> }, fast).use { pool ->
                waitFor("both connections") { connected(pool) }
                assertEquals("old publish writes both", 2, pool.publish(event("ordinary publication")))
                waitFor("both relays stored publication") { a.stored.size == 1 && b.stored.size == 1 }
                repeat(RelayPool.MAX_SUBSCRIPTIONS) { i -> pool.subscribeFrom("s$i", filter, a.uri) { _, _ -> } }
                try {
                    pool.subscribe("over-cap", filter)
                    throw AssertionError("mixed subscription cap exceeded")
                } catch (_: IllegalArgumentException) { }
                pool.subscribeFrom("s0", filter, b.uri) { _, _ -> }
                pool.subscribe("s0", filter) // replacement at the cap remains allowed, including legacy transition.
            }
        } }
    }
}
