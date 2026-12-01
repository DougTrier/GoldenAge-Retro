/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.PublicBbsRelays
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A real round trip through public Nostr relays (IMPLEMENTATION-BASELINE-64; Doug approved posting test events). One
 * pool posts, another receives. The event is an ephemeral kind (20000–29999: relays pass it on and do not store it),
 * signed with a throwaway key, tagged with a random topic, and says only "test".
 */
class RelayPoolLiveTest {
    @Test fun anEventGoesOutAndComesBackThroughPublicRelays() {
        assumeTrue("no network", runCatching { InetAddress.getByName("nos.lol") }.isSuccess)
        val topic = "goldenage-test-" + NostrEvent.hex(ByteArray(8).also(java.security.SecureRandom()::nextBytes))
        val got = CopyOnWriteArrayList<Pair<NostrEvent, Long>>()
        RelayPool(RELAYS, { _, e -> got += e to System.currentTimeMillis() }).use { sub ->
            sub.subscribe("live", mapOf("kinds" to listOf(KIND), "#t" to listOf(topic)))
            waitUntil(20_000, "the subscriber on two relays") { sub.initialAttemptsSettled() }
            Thread.sleep(1_000) // let the subscriptions register before posting
            RelayPool(RELAYS, { _, _ -> }).use { pub ->
                waitUntil(20_000, "the publisher on two relays") { pub.initialAttemptsSettled() }
                val event = NostrEvent.signed(Bip340.newSecretKey(), System.currentTimeMillis() / 1000, KIND, listOf(listOf("t", topic)), "test")
                val sentAt = System.currentTimeMillis()
                val relaysWritten = pub.publish(event)
                assertTrue("written to at least two relays: $relaysWritten", relaysWritten >= 2)
                waitUntil(20_000, "the event back through a public relay") { got.isNotEmpty() }
                Thread.sleep(2_000)
                assertEquals("delivered exactly once", listOf(event.id), got.map { it.first.id })
                val ms = got.first().second - sentAt
                println("ROUND_TRIP_MS=$ms via ${sub.status().filter { it.state == RelayPool.State.CONNECTED }.map { it.relay.host }}")
                runCatching { Class.forName("android.util.Log").getMethod("i", String::class.java, String::class.java)
                    .invoke(null, "GoldenageProbe", "ROUND_TRIP_MS=$ms") }
                assertEquals("nothing refused", 0L, sub.refused.get())
            }
        }
    }

    private fun RelayPool.initialAttemptsSettled(): Boolean {
        val states = status()
        return states.count { it.state == RelayPool.State.CONNECTED } >= 2 &&
            states.all { it.state == RelayPool.State.CONNECTED || it.failuresInARow > 0 }
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    companion object {
        const val KIND = 21_059
        val RELAYS = PublicBbsRelays.uris
    }
}
