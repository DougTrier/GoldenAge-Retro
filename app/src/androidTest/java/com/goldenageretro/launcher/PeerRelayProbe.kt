/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two real devices meeting through public Nostr relays (IMPLEMENTATION-BASELINE-64; Doug approved posting test events).
 * Run only by the two-device script: the listener (`-e role listen -e topic T`) subscribes and reports ready; the poster
 * (`-e role post -e topic T`) posts one ephemeral, throwaway-signed "test" event on that topic; the listener reports the
 * id it received. The script checks that the two ids match.
 */
@RunWith(AndroidJUnit4::class)
class PeerRelayProbe {
    private val args = InstrumentationRegistry.getArguments()
    private val relays = listOf(URI("wss://nos.lol/"), URI("wss://relay.primal.net/"), URI("wss://relay.damus.io/"))

    @Test fun relay() {
        val role = args.getString("role")
        assumeTrue("two-device script only", role != null)
        val topic = args.getString("topic")!!
        val filter = mapOf("kinds" to listOf(KIND), "#t" to listOf(topic))
        if (role == "listen") {
            val got = CopyOnWriteArrayList<NostrEvent>()
            RelayPool(relays, { _, e -> got += e }).use { pool ->
                pool.subscribe("probe", filter)
                waitUntil(30_000, "two relays") { pool.connected() >= 2 }
                Thread.sleep(1_000)
                report("ready", "relays=${pool.connected()}")
                waitUntil(90_000, "the other device's event") { got.isNotEmpty() }
                Thread.sleep(2_000)
                report("received", "id=${got.first().id} count=${got.size} refused=${pool.refused.get()}")
                assertEquals("exactly once", 1, got.size)
            }
        } else {
            RelayPool(relays, { _, _ -> }).use { pool ->
                waitUntil(30_000, "two relays") { pool.connected() >= 2 }
                val event = NostrEvent.signed(Bip340.newSecretKey(), System.currentTimeMillis() / 1000, KIND, listOf(listOf("t", topic)), "test")
                val written = pool.publish(event)
                report("posted", "id=${event.id} relays=$written")
                Thread.sleep(3_000) // let the relays take it before the connections close
            }
        }
    }

    private fun RelayPool.connected() = status().count { it.state == RelayPool.State.CONNECTED }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    private fun report(key: String, value: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })

    private companion object { const val KIND = 21_059 }
}
