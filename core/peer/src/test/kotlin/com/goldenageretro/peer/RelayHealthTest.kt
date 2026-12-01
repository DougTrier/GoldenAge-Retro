/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.RelayPool
import org.junit.Assert.*
import org.junit.Test

class RelayHealthTest {
    @Test fun serverRefusalReportsAreCountedWithoutLoggingTheirContentOrChangingTheConnection() {
        val secret = "do not log server text"
        TestRelay(spamBeforeAnswer = { listOf(Json.write(listOf("OK", "0".repeat(64), false,
            "rate-limited: $secret"))) }).use { relay ->
            RelayPool(listOf(relay.uri), { _, _ -> }).use { pool ->
                pool.subscribe("health", mapOf("kinds" to listOf(21059)))
                val until = System.currentTimeMillis() + 5_000
                while (pool.health().single().rateLimitReports == 0L) {
                    check(System.currentTimeMillis() < until) { "refusal report not observed" }; Thread.sleep(10)
                }
                val before = pool.health().single()
                assertEquals(RelayPool.State.CONNECTED, before.state)
                assertEquals(1L, before.refusalReports)
                assertEquals(1L, before.rateLimitReports)
                assertFalse(before.toString().contains(secret))
                assertFalse(before.toString().contains("127.0.0.1"))
                relay.endSubscription("health", "blocked: $secret")
                while (pool.health().single().subscriptionClosures == 0L) {
                    check(System.currentTimeMillis() < until) { "closure report not observed" }; Thread.sleep(10)
                }
                assertEquals("permanent refusal does not cause reconnect churn", before.attempts,
                    pool.health().single().attempts)
                assertFalse(pool.health().toString().contains(secret))
            }
        }
    }
}
