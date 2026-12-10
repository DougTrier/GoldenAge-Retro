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
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The relay pool against real local relays that behave and misbehave (IMPLEMENTATION-BASELINE-63; INV-246, INV-249, INV-250). */
class RelayPoolTest {
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 400,
        idleTimeoutMs = 1_500, pingEveryMs = 300, seenCapacity = 4_096)
    private val key = Bip340.newSecretKey()
    private val room = "room-" + System.nanoTime()
    private val filter = mapOf("kinds" to listOf(20001), "#t" to listOf(room))

    private fun event(content: String, kind: Int = 20001, tag: String = room) =
        NostrEvent.signed(key, System.currentTimeMillis() / 1000, kind, listOf(listOf("t", tag)), content)

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000L
        while (!condition()) { check(System.nanoTime() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun connected(pool: RelayPool, n: Int = pool.status().size) =
        pool.status().count { it.state == RelayPool.State.CONNECTED } >= n

    private fun pool(vararg relays: TestRelay, settings: RelayPool.Settings = fast, got: MutableList<NostrEvent> = CopyOnWriteArrayList()) =
        RelayPool(relays.map { it.uri }, { _, e -> got += e }, settings)

    @Test fun aRelayEndingAnActiveSubscriptionReconnectsAndRestoresDelivery() {
        TestRelay().use { relay ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(relay, got = got).use { subscriber ->
                subscriber.subscribe("s", filter)
                waitUntil(5_000, "initial subscription") {
                    relay.requests.count { it == "s" } == 1 && relay.clientPingFrames.get() > 0
                }
                relay.endSubscription("s")
                waitUntil(5_000, "subscription restored on a new connection") {
                    relay.connections.get() >= 2 && relay.requests.count { it == "s" } >= 2 && connected(subscriber)
                }
                pool(relay).use { publisher ->
                    waitUntil(5_000, "publisher") { connected(publisher) }
                    val message = event("after subscription recovery")
                    publisher.publish(message)
                    waitUntil(5_000, "delivery after recovery") { got.any { it.id == message.id } }
                }
            }
        }
    }

    @Test fun malformedAndUnrelatedSubscriptionClosuresDoNotRestartTheConnection() {
        TestRelay(spamBeforeAnswer = { listOf(
            """["CLOSED",null,"error: malformed"]""",
            """["CLOSED",4,"error: malformed"]""",
            """["CLOSED","other","error: unrelated"]""",
        ) }).use { relay ->
            val message = event("still subscribed")
            relay.stored += message.toMap()
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(relay, got = got).use { subscriber ->
                subscriber.subscribe("s", filter)
                waitUntil(5_000, "event through the original subscription") { got.any { it.id == message.id } }
                waitUntil(5_000, "healthy original socket") { relay.clientPingFrames.get() >= 2 }
                assertEquals(1, relay.connections.get())
                assertTrue(connected(subscriber))
            }
        }
    }

    @Test fun aPermanentSubscriptionRefusalDoesNotSpinReconnects() {
        TestRelay().use { relay ->
            pool(relay).use { subscriber ->
                subscriber.subscribe("s", filter)
                waitUntil(5_000, "initial subscription") {
                    relay.requests.contains("s") && relay.clientPingFrames.get() > 0
                }
                relay.endSubscription("s", "blocked: subscription is not permitted")
                waitUntil(5_000, "refusal recorded") {
                    subscriber.status().single().lastProblem?.contains("blocked:") == true
                }
                val pings = relay.clientPingFrames.get()
                waitUntil(5_000, "socket stays healthy without reconnect churn") {
                    relay.clientPingFrames.get() >= pings + 2
                }
                assertEquals(1, relay.connections.get())
            }
        }
    }

    @Test fun eachVerifiedEventArrivesOnceThroughSeveralRelays() {
        TestRelay().use { a -> TestRelay().use { b ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(a, b, got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "subscriber connected") { connected(sub) }
                pool(a, b).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    val e = event("hello")
                    assertEquals("written to both relays", 2, pub.publish(e))
                    waitUntil(5_000, "delivered") { got.isNotEmpty() }
                    Thread.sleep(300)
                    assertEquals("once, though two relays carried it", listOf(e.id), got.map { it.id })
                }
            }
        } }
    }

    /** A hostile relay answering first with a forged copy of a genuine id must not cost the genuine event (nostr-tools #560). */
    @Test fun aForgedCopyNeverSuppressesTheGenuineEvent() {
        val genuine = event("real")
        val forged = genuine.toMap().toMutableMap().apply { put("sig", "0".repeat(128)) }
        TestRelay().use { hostile -> TestRelay(answerDelayMs = 400).use { honest ->
            hostile.stored += forged
            honest.stored += genuine.toMap()
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(hostile, honest, got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "the genuine event") { got.isNotEmpty() }
                assertEquals(genuine.id, got.single().id)
                assertTrue("the forgery was refused", sub.refused.get() >= 1)
            }
        } }
    }

    /** A relay's word is not taken for the filter: events that do not match the subscription are refused (INV-219). */
    @Test fun eventsOutsideTheFilterAreRefused() {
        TestRelay(ignoreFilters = true).use { r ->
            r.stored += event("other kind", kind = 1).toMap()
            r.stored += event("other room", tag = "elsewhere").toMap()
            val wanted = event("wanted")
            r.stored += wanted.toMap()
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(r, got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "the matching event") { got.isNotEmpty() }
                Thread.sleep(200)
                assertEquals(listOf(wanted.id), got.map { it.id })
                assertEquals(2L, sub.refused.get())
            }
        }
    }

    /** A busy relay (HTTP 503) is retried with growing waits, never in a tight loop, while the others carry on (INV-246). */
    @Test fun aBusyRelayIsRetriedWithGrowingWaits() {
        TestRelay(TestRelay.Mode.BUSY).use { busy -> TestRelay().use { ok ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(busy, ok, got = got).use { sub ->
                sub.subscribe("s", filter)
                // No timing window (INV-265): the waits themselves are proven exactly in RelayPolicyTest; here the pool must
                // count every busy answer as a failure, in a row, and keep the reason.
                waitUntil(15_000, "three busy answers") { sub.status().first { it.relay == busy.uri }.failuresInARow >= 3 }
                val status = sub.status().first { it.relay == busy.uri }
                assertTrue("every attempt a failure, none forgotten: $status", status.failuresInARow.toLong() >= status.attempts - 1)
                assertTrue("the reason is kept: ${status.lastProblem}", status.lastProblem!!.contains("HTTP 503"))
                assertTrue("the healthy relay is connected", connected(sub, 1))
            }
        } }
    }

    /**
     * The pool waits exactly what the policy decides: each retry of a busy relay waits at least half its doubling delay, never
     * less — so it can never retry in a tight loop. The waiter records instead of sleeping: exact, and no real time passes.
     */
    @Test fun thePoolWaitsWhatThePolicyDecides() {
        val waits = CopyOnWriteArrayList<Pair<Int, Long>>()
        val slept = CopyOnWriteArrayList<Long>()
        TestRelay(TestRelay.Mode.BUSY).use { busy ->
            RelayPool(listOf(busy.uri), { _, _ -> }, fast, onRetry = { _, failures, wait -> waits += failures to wait },
                waiter = { ms -> slept += ms }).use {
                waitUntil(15_000, "four retries") { slept.size >= 4 }
            }
        }
        assertEquals("the pool waited exactly what it decided", waits.take(4).map { it.second }, slept.take(4))
        waits.take(4).forEachIndexed { i, (failures, wait) ->
            assertEquals("failures count one by one", i + 1, failures)
            val d = minOf(fast.maxBackoffMs, fast.baseBackoffMs shl i)
            assertTrue("retry ${i + 1} waits $wait, within [${d / 2}, $d)", wait in d / 2 until d)
        }
    }

    /**
     * INV-222 (IMPLEMENTATION-BASELINE-530): a retry waits on the monotonic clock it was given, never the wall clock. The
     * wait here is a minute or two; only the given clock moves past it, and the retry follows at once, while the wall
     * clock (which a person may set back an hour at this very moment) has barely moved.
     */
    @Test fun aRetryWaitFollowsTheMonotonicClockNotTheWallClock() {
        val monotonic = java.util.concurrent.atomic.AtomicLong(5_000)
        val long = fast.copy(baseBackoffMs = 120_000, maxBackoffMs = 120_000)
        TestRelay(TestRelay.Mode.BUSY).use { busy ->
            RelayPool(listOf(busy.uri), { _, _ -> }, long, elapsed = monotonic::get).use { pool ->
                waitUntil(5_000, "the first busy answer") { pool.status().single().failuresInARow == 1 }
                Thread.sleep(1_500)
                assertEquals("the wait holds while the monotonic clock stands", 1L, pool.status().single().attempts)
                monotonic.addAndGet(120_000)
                waitUntil(5_000, "the retry once the monotonic clock passed the wait") { pool.status().single().attempts >= 2 }
            }
        }
    }

    /**
     * INV-222: whether a connection held long enough to count as recovery is measured on the monotonic clock too. Each
     * connection here drops after 50 ms of real time, but each reading of the given clock is two seconds after the last, so
     * every connection held past [RelayPool.Settings.stableMs] by it and the backoff never grows.
     */
    @Test fun whetherAConnectionHeldIsMeasuredOnTheMonotonicClock() {
        val monotonic = java.util.concurrent.atomic.AtomicLong(0)
        TestRelay(TestRelay.Mode.DROP, dropAfterMs = 50).use { flapping ->
            RelayPool(listOf(flapping.uri), { _, _ -> }, fast, elapsed = { monotonic.addAndGet(2_000) }).use { pool ->
                waitUntil(15_000, "four connections") { pool.status().single().attempts >= 4 }
                val status = pool.status().single()
                assertTrue("each held by the monotonic clock, so none counts as flapping: $status", status.failuresInARow <= 1)
            }
        }
    }

    /** A relay that accepts and drops at once does not reset the backoff: only a connection that held does (INV-246). */
    @Test fun aFlappingRelayKeepsBackingOff() {
        TestRelay(TestRelay.Mode.DROP, dropAfterMs = 50).use { flapping ->
            pool(flapping).use { sub ->
                // A connection that drops after 50 ms never counts as recovery: the failures keep counting, never reset.
                waitUntil(15_000, "three short-lived connections") { sub.status().single().failuresInARow >= 3 }
                val status = sub.status().single()
                assertTrue("no reset between them: $status", status.failuresInARow.toLong() >= status.attempts - 1)
            }
        }
    }

    /** After a relay restarts, the subscription is sent again and keeps working (the "quietly stops" failure). */
    @Test fun aSubscriptionSurvivesAReconnect() {
        TestRelay().use { r ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(r, got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(sub) }
                r.dropAll()
                waitUntil(5_000, "reconnected") { sub.status().single().attempts >= 2 && connected(sub) }
                waitUntil(5_000, "resubscribed") { r.requests.count { it == "s" } >= 2 }
                pool(r).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    pub.publish(event("after the restart"))
                    waitUntil(5_000, "delivered after the reconnect") { got.isNotEmpty() }
                }
            }
        }
    }

    @Test fun unsubscribingSendsCloseAndStopsDelivery() {
        TestRelay().use { r ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(r, got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(sub) }
                sub.unsubscribe("s")
                waitUntil(5_000, "CLOSE reached the relay") { r.closeRequests.contains("s") }
                pool(r).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    pub.publish(event("too late"))
                    Thread.sleep(500)
                    assertTrue("nothing after unsubscribing", got.isEmpty())
                }
            }
        }
    }

    /** Each failed connect closes its socket (nostr-tools #550 leaked one per timeout). */
    @Test fun aFailedConnectLeavesNoSocketOpen() {
        TestRelay(TestRelay.Mode.SILENT).use { r ->
            pool(r).use { sub ->
                waitUntil(5_000, "three timed-out attempts") { sub.status().single().attempts >= 3 }
                waitUntil(3_000, "their sockets closed") { r.clientClosedSockets.get() >= 2 }
            }
        }
    }

    /** A relay that stops answering (not even pongs) is noticed and replaced by a new connection. */
    @Test fun aSilentlyDeadConnectionIsNoticed() {
        TestRelay(TestRelay.Mode.MUTE).use { r ->
            pool(r).use { sub ->
                waitUntil(6_000, "a second connection") { sub.status().single().attempts >= 2 }
            }
        }
    }

    /** A healthy but idle connection is kept alive by pings and never torn down. */
    @Test fun aHealthyIdleConnectionStaysUp() {
        TestRelay().use { r ->
            pool(r).use { sub ->
                waitUntil(5_000, "connected") { connected(sub) }
                Thread.sleep(3_500)
                assertEquals("one connection all along", 1L, sub.status().single().attempts)
                assertTrue(connected(sub))
            }
        }
    }

    @Test fun rememberedIdsAreBounded() {
        TestRelay().use { r ->
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(r, settings = fast.copy(seenCapacity = 10, verifyMsPerSecond = 100_000), got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(sub) }
                pool(r).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    repeat(30) { pub.publish(event("n$it")) }
                    waitUntil(5_000, "all 30") { got.size == 30 }
                }
                assertTrue("at most 10 ids kept: ${sub.seenCount}", sub.seenCount <= 10)
            }
        }
    }

    /**
     * The worst neighbour: before the one real event, a relay sends thousands of hostile messages. The connection
     * survives, nothing hostile is delivered, and the real event arrives exactly once.
     */
    @Test fun aSpammingRelayCannotBreakOrPoisonTheSubscription() {
        val genuine = event("the real one")
        val attacker = Bip340.newSecretKey()
        val junk: (String) -> List<String> = { sub ->
            val forged = com.goldenageretro.peer.relay.Json.write(listOf("EVENT", sub, genuine.toMap() + ("sig" to "1".repeat(128))))
            val wrongKind = NostrEvent.signed(attacker, 1, 1, listOf(listOf("t", room)), "spam")
            List(4_000) { i ->
                when (i % 8) {
                    0 -> "{not json" + "[".repeat(i % 50)
                    1 -> """["EVENT","someone-elses-subscription",${com.goldenageretro.peer.relay.Json.write(genuine.toMap())}]"""
                    2 -> forged
                    3 -> com.goldenageretro.peer.relay.Json.write(listOf("EVENT", sub, wrongKind.toMap()))
                    4 -> """["NOTICE","${"x".repeat(20_000)}"]"""
                    5 -> """["EVENT","$sub",{"id":"${"f".repeat(64)}","kind":20001}]"""
                    6 -> """["CLOSED","other","nope"]"""
                    else -> """["UNKNOWN",1,2,3]"""
                }
            } + listOf(com.goldenageretro.peer.relay.Json.write(listOf("EVENT", sub, genuine.toMap())))
        }
        // The spam relay also carries the real event at the end of its junk; an honest relay carries it too, a little later.
        TestRelay(spamBeforeAnswer = junk).use { spam -> TestRelay(answerDelayMs = 500).use { honest ->
            honest.stored += genuine.toMap()
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(spam, honest, got = got).use { sub ->
                val start = System.currentTimeMillis()
                sub.subscribe("s", filter)
                waitUntil(60_000, "the real event despite the spam") { got.isNotEmpty() }
                Thread.sleep(500)
                assertEquals(listOf(genuine.id), got.map { it.id })
                assertEquals("the spam relay is still on its first connection", 1L, sub.status().first { it.relay == spam.uri }.attempts)
                assertTrue("junk refused by the cheap checks: ${sub.refused.get()}", sub.refused.get() >= 500)
            }
        } }
    }

    /**
     * Thousands of distinct, validly signed events (an attacker's own keys) cost at most the signature-checking time budget
     * per second — a check costs over 30 ms on the Odin — and a genuine event still gets through afterwards (INV-249).
     */
    @Test fun aFloodOfValidlySignedEventsCostsOnlyTheBudget() {
        TestRelay().use { r ->
            val got = java.util.concurrent.atomic.AtomicInteger()
            RelayPool(listOf(r.uri), { _, _ -> got.incrementAndGet() }, fast.copy(verifyMsPerSecond = 50)).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(sub) }
                val flood = List(2_000) { event("flood $it") }
                pool(r, settings = fast.copy(verifyMsPerSecond = 100_000)).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    val start = System.currentTimeMillis()
                    flood.forEach { pub.publish(it) }
                    waitUntil(90_000, "the flood handled") { got.get() + sub.throttled.get() >= 2_000 }
                    assertTrue("the rest dropped unchecked", sub.throttled.get() > 0)
                    Thread.sleep(1_100)
                    val after = event("after the flood")
                    pub.publish(after)
                    waitUntil(5_000, "a genuine event after the flood") { sub.hasSeen(after.id) }
                    assertEquals("the flood never cost the connection", 1L, sub.status().single().attempts)
                }
            }
        }
    }

    /**
     * Validly signed events outside the filter are refused by the cheap check and never spend the signature budget, so
     * they cannot be used to crowd out a genuine event on the same relay (found by forced red: the order was untested).
     */
    @Test fun eventsOutsideTheFilterNeverSpendTheSignatureBudget() {
        val attacker = Bip340.newSecretKey()
        val genuine = event("genuine")
        TestRelay(ignoreFilters = true).use { r ->
            repeat(200) { r.stored += NostrEvent.signed(attacker, 1, 1, listOf(listOf("t", room)), "off-filter $it").toMap() }
            r.stored += genuine.toMap()
            val got = CopyOnWriteArrayList<NostrEvent>()
            pool(r, settings = fast.copy(verifyMsPerSecond = 50), got = got).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "the genuine event") { got.isNotEmpty() }
                assertEquals(genuine.id, got.single().id)
                assertEquals("no signature check spent on them", 0L, sub.throttled.get())
                assertEquals(200L, sub.refused.get())
            }
        }
    }

    /** Thousands of distinct delivered events cannot grow remembered ids past the bound. */
    @Test fun aFloodOfValidEventsKeepsMemoryBounded() {
        TestRelay().use { r ->
            val got = java.util.concurrent.atomic.AtomicInteger()
            RelayPool(listOf(r.uri), { _, _ -> got.incrementAndGet() }, fast.copy(seenCapacity = 100, verifyMsPerSecond = 100_000)).use { sub ->
                sub.subscribe("s", filter)
                waitUntil(5_000, "connected") { connected(sub) }
                pool(r).use { pub ->
                    waitUntil(5_000, "publisher connected") { connected(pub) }
                    repeat(500) { pub.publish(event("flood $it")) }
                    waitUntil(30_000, "all delivered") { got.get() == 500 }
                }
                assertTrue("ids kept: ${sub.seenCount}", sub.seenCount <= 100)
            }
        }
    }

    @Test fun filtersAreCheckedByTheirOwnRules() {
        val e = event("x")
        assertTrue(RelayPool.matches(filter, e))
        assertTrue(!RelayPool.matches(mapOf("kinds" to listOf(1)), e))
        assertTrue(!RelayPool.matches(mapOf("#t" to listOf("other")), e))
        assertTrue(RelayPool.matches(mapOf("authors" to listOf(e.pubkey), "since" to e.createdAt, "until" to e.createdAt, "limit" to 5), e))
        assertTrue(!RelayPool.matches(mapOf("since" to e.createdAt + 1), e))
        assertTrue(!RelayPool.matches(mapOf("ids" to listOf("0".repeat(64))), e))
        assertTrue("an unknown condition matches nothing", !RelayPool.matches(mapOf("search" to "x"), e))
    }

    @Test fun backoffDoublesIsCappedAndIsSpreadOut() {
        fun at(f: Int, r: Double) = RelayPool.backoffMs(f, 1_000, 300_000, r)
        assertEquals("at least half of 1 s", 500L, at(1, 0.0))
        assertEquals(999L, at(1, 0.999))
        assertEquals("doubles", 1_000L, at(2, 0.0))
        assertEquals("capped at 5 minutes", 150_000L, at(40, 0.0))
        assertTrue("never past the cap", at(40, 0.9999) < 300_000L)
        assertTrue("two devices with different luck wait differently", at(5, 0.1) != at(5, 0.9))
    }

    @Test fun subscriptionsAreCapped() {
        TestRelay().use { r ->
            pool(r).use { sub ->
                repeat(RelayPool.MAX_SUBSCRIPTIONS) { sub.subscribe("s$it", filter) }
                sub.subscribe("s0", filter) // replacing one is fine
                try { sub.subscribe("one too many", filter); throw AssertionError("cap passed") } catch (_: IllegalArgumentException) { }
            }
        }
    }
    /** A real publisher crosses the fixture's stored/live cut without reconnect or republishing. */
    @Test(timeout = 30_000)
    fun anEventPublishedAfterStoredSnapshotReachesItsSubscriber() {
        val subscription = "handoff"
        val snapshotTaken = java.util.concurrent.CountDownLatch(1)
        val releaseSnapshot = java.util.concurrent.CountDownLatch(1)
        val hookExited = java.util.concurrent.CountDownLatch(1)
        val delivered = java.util.concurrent.CountDownLatch(1)
        val hooks = java.util.concurrent.atomic.AtomicInteger()
        val hookFailure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val received = CopyOnWriteArrayList<Pair<String, NostrEvent>>()
        val e = event("snapshot-handoff")
        check(e.signatureValid()) { "716 prerequisite: genuine signed event" }
        val relay = TestRelay(afterStoredSnapshot = { id ->
            try {
                check(id == subscription && hooks.incrementAndGet() == 1) { "716 prerequisite: one exact snapshot hook" }
                snapshotTaken.countDown()
                check(releaseSnapshot.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "716 prerequisite: snapshot gate release" }
            } catch (failure: Throwable) {
                hookFailure.compareAndSet(null, failure)
                throw failure
            } finally {
                hookExited.countDown()
            }
        })
        var publisher: com.goldenageretro.peer.relay.WebSocket? = null
        var subscriber: RelayPool? = null
        var primary: Throwable? = null
        try {
            val pub = com.goldenageretro.peer.relay.WebSocket.connect(relay.uri, timeoutMs = 1_000, idleTimeoutMs = 5_000)
            publisher = pub
            val sub = RelayPool(listOf(relay.uri), { id, value ->
                received += id to value
                delivered.countDown()
            }, RelayPool.Settings(connectTimeoutMs = 1_000, idleTimeoutMs = 60_000, pingEveryMs = 25_000))
            subscriber = sub
            sub.subscribe(subscription, filter)
            check(snapshotTaken.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "716 prerequisite: snapshot was taken" }
            check(hookFailure.get() == null && hooks.get() == 1) { "716 prerequisite: snapshot hook healthy" }
            check(relay.stored.isEmpty()) { "716 prerequisite: empty stored snapshot" }
            check(relay.connections.get() == 2 && relay.requests.toList() == listOf(subscription)) {
                "716 prerequisite: exactly two connections and one REQ before publication"
            }
            try {
                pub.sendText(com.goldenageretro.peer.relay.Json.write(listOf("EVENT", e.toMap())))
                val answer = pub.receive()
                check(answer is com.goldenageretro.peer.relay.WebSocket.Message.Text) { "716 prerequisite: publisher ACK text" }
                val ack = com.goldenageretro.peer.relay.Json.parse(answer.text) as? List<*>
                check(ack != null && ack.size == 4 && ack[0] == "OK" && ack[1] == e.id && ack[2] == true && ack[3] is String) {
                    "716 prerequisite: actual accepted publisher ACK"
                }
                check(relay.stored.size == 1 && relay.stored.single()["id"] == e.id) {
                    "716 prerequisite: exact event stored while snapshot held"
                }
                check(hookExited.count == 1L) { "716 prerequisite: snapshot hook remained held through storage and ACK" }
            } finally {
                releaseSnapshot.countDown()
            }
            check(hookExited.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "716 prerequisite: actual snapshot hook exit" }
            check(hookFailure.get() == null) { "716 prerequisite: snapshot hook failed: ${hookFailure.get()}" }
            val arrived = delivered.await(5, java.util.concurrent.TimeUnit.SECONDS)
            check(relay.connections.get() == 2 && relay.requests.toList() == listOf(subscription) && hooks.get() == 1) {
                "716 prerequisite: no reconnect, repeat REQ or repeat snapshot rescue"
            }
            assertTrue("event published after stored snapshot must be delivered", arrived)
            assertEquals(listOf(subscription to e.id), received.map { it.first to it.second.id })
            assertEquals(e.toMap(), received.single().second.toMap())
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            // Release even setup failures before either client's close can wait for the relay handler.
            releaseSnapshot.countDown()
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (failure: Throwable) {
                    val previous = cleanupFailure
                    if (previous == null) cleanupFailure = failure else previous.addSuppressed(failure)
                }
            }
            cleanup { subscriber?.close() }
            cleanup { publisher?.close() }
            cleanup { relay.close() }
            cleanup { check(relay.awaitOwnedThreads(2_000)) { "716 cleanup: relay-owned threads not retired" } }
            val failure = cleanupFailure
            if (failure != null) {
                val original = primary
                if (original == null) throw failure else original.addSuppressed(failure)
            }
        }
    }

}
