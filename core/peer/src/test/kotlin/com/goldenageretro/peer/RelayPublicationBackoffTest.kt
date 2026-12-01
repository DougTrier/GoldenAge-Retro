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
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class RelayPublicationBackoffTest {
    private fun await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) { check(System.currentTimeMillis() < until) { what }; Thread.sleep(10) }
    }
    private fun event(text: String) = NostrEvent.signed(Bip340.newSecretKey(), System.currentTimeMillis() / 1000,
        21060, listOf(listOf("t", "backoff-test")), text)

    @Test fun aRateLimitedRelayPausesPublicationWhileOtherRelaysAndSubscriptionsKeepWorking() {
        TestRelay().use { limited -> TestRelay().use { healthy ->
            limited.eventRefusal = "rate-limited: slow down matey"
            val clock = AtomicLong()
            RelayPool(listOf(limited.uri, healthy.uri), { _, _ -> }, elapsed = clock::get).use { pool ->
                await("two connected relays") { pool.status().all { it.state == RelayPool.State.CONNECTED } }
                assertEquals(2, pool.publish(event("first")))
                await("explicit rate limit") { pool.health().first().rateLimitReports > 0 }
                clock.set(29_999)
                assertEquals("respect the refusal for at least30seconds; healthy relay still carries messages",
                    1, pool.publish(event("second")))
                pool.subscribe("during-limit", mapOf("kinds" to listOf(21060)))
                await("subscriptions are not paused") { limited.requests.contains("during-limit") }
                await("healthy relay still receives") { healthy.stored.size == 2 }
                assertEquals("no more EVENT attempts while limited", 1, limited.eventAttempts.get())
                assertEquals(RelayPool.State.CONNECTED, pool.status().first().state)
                limited.eventRefusal = null
                clock.set(300_001)
                assertEquals("retry after bounded backoff", 2, pool.publish(event("third")))
                await("limited relay recovers") { limited.stored.size == 1 && healthy.stored.size == 3 }
            }
        } }
    }

    @Test fun aMalformedRefusalDoesNotSuppressPublication() {
        TestRelay(spamBeforeAnswer = { listOf(Json.write(listOf("OK", "invalid-id", false,
            "rate-limited: malformed report"))) }).use { relay ->
            RelayPool(listOf(relay.uri), { _, _ -> }).use { pool ->
                pool.subscribe("s", mapOf("kinds" to listOf(21060)))
                await("report received") { pool.health().single().rateLimitReports > 0 }
                assertEquals(1, pool.publish(event("still published")))
                await("actual delivery") { relay.stored.size == 1 }
            }
        }
    }
}
