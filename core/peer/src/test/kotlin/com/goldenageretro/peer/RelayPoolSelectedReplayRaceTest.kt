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
import com.goldenageretro.peer.relay.WebSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Test-first702 selected-only wire ordering. No production hook, extra caller thread, public relay or retry. */
class RelayPoolSelectedReplayRaceTest {
    @Test(timeout = 12_000) fun capturedReplayCannotRecreateSubscriptionAfterCompletedUnsubscribe() =
        race(replace = false)

    @Test(timeout = 12_000) fun capturedReplayCannotOverwriteNewerCompletedRegistration() =
        race(replace = true)

    /** Allow initial argument validation; arm the nested JSON gate before releasing the owned connector. */
    private class GatedKind : AbstractList<Int>() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var armed = false
        override val size: Int get() = 1
        override fun get(index: Int): Int {
            check(index == 0)
            if (armed) {
                entered.countDown()
                check(release.await(6, TimeUnit.SECONDS)) { "fixture old-filter encoding gate not released" }
            }
            return 20001
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition()) { assertTrue(what, System.nanoTime() < deadline); Thread.sleep(5) }
    }

    private fun race(replace: Boolean) {
        val relay = TestRelay()
        val old = GatedKind()
        val factoryEntered = CountDownLatch(1)
        val factoryRelease = CountDownLatch(1)
        val fence = NostrEvent.signed(Bip340.newSecretKey(), 1_800_000_000, 29999, emptyList(), "702 replay ordering fence")
        val pool = RelayPool(listOf(relay.uri), { _, _ -> fail("no global subscription") },
            RelayPool.Settings(baseBackoffMs = 1_000, maxBackoffMs = 1_000, connectTimeoutMs = 500,
                idleTimeoutMs = 3_000, pingEveryMs = 100),
            selectedEndpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, true)),
            selectedConnector = {
                factoryEntered.countDown()
                check(factoryRelease.await(3, TimeUnit.SECONDS)) { "fixture selected factory gate not released" }
                WebSocket.connectSelected(relay.uri, 500, 3_000)
            })
        var primary: Throwable? = null
        try {
            assertTrue("owned selected factory entered", factoryEntered.await(1, TimeUnit.SECONDS))
            // Permit initial selected-control argument validation before arming the replay-only gate.
            pool.subscribeFrom("race", mapOf("kinds" to old), relay.uri) { _, _ -> fail("fence kind matches neither filter") }
            assertEquals(1L, old.entered.count)
            old.armed = true // Initial argument validation may read it; only captured setup replay is held.
            factoryRelease.countDown()
            assertTrue("replay captured old registration and reached JSON outside writer", old.entered.await(2, TimeUnit.SECONDS))
            assertNull("initial replay has not completed", pool.selectedHandle())
            assertTrue("no old REQ reached server before release", relay.requests.isEmpty())

            if (replace) {
                // These selected CLOSE and new REQ actual writes must complete while old encoding is gated.
                pool.subscribeFrom("race", mapOf("kinds" to listOf(20002)), relay.uri) { _, _ -> fail("fence kind matches neither filter") }
                waitFor("server processed newer REQ") { relay.requests.count { it == "race" } == 1 }
                assertEquals(listOf("race"), relay.closeRequests.toList())
            } else {
                pool.unsubscribe("race")
                waitFor("server processed completed unsubscribe CLOSE") { "race" in relay.closeRequests }
                assertTrue(relay.requests.isEmpty())
            }

            old.release.countDown()
            waitFor("setup replay returned") { pool.selectedHandle() != null }
            assertEquals("fence was actually written", 1, pool.publish(fence))
            // TestRelay reads a socket serially. Seeing this EVENT proves it consumed every preceding replay/control frame.
            waitFor("actual server consumed post-replay fence") { relay.stored.any { it["id"] == fence.id } }
            assertEquals("one owned connection, no recovery replacing the witnessed ordering", 1, relay.connections.get())
            if (replace) {
                assertEquals("selected replay must not overwrite a newer completed registration", 1,
                    relay.requests.count { it == "race" })
            } else {
                assertEquals("selected replay must not recreate a subscription after completed CLOSE", 0,
                    relay.requests.count { it == "race" })
            }
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            // Release both fixture-owned gates before retirement, including intended-red execution.
            factoryRelease.countDown(); old.release.countDown()
            var cleanup: Throwable? = null
            try {
                pool.close()
                assertEquals("selected resources/owner retired after race", RelayPool.SelectedLifetime.RETIRED,
                    pool.awaitSelectedRetirement()!!.lifetime)
            } catch (problem: Throwable) { cleanup = problem }
            try { relay.close(); assertTrue("owned server accept/workers retired", relay.awaitOwnedThreads()) }
            catch (problem: Throwable) { if (cleanup == null) cleanup = problem else cleanup.addSuppressed(problem) }
            val original = primary
            cleanup?.let { problem -> if (original == null) throw problem else original.addSuppressed(problem) }
        }
    }
}
