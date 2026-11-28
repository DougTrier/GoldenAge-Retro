/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.Sealed
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first call through real local relays, and what a relay operator could see of it (IMPLEMENTATION-BASELINE-65; INV-227). */
class BbsRelayTest {
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(20) }
    }

    private fun RelayPool.up() = status().all { it.state == RelayPool.State.CONNECTED }

    @Test fun aFirstCallThroughRelaysAndWhatTheRelaySaw() {
        TestRelay().use { relay ->
            val sysop = SoftwareIdentity()
            val sealKeys = P256Dh.generateKeyPair()
            val desk = BbsDesk(sysop, sealKeys, TrustStore(System::currentTimeMillis), System::currentTimeMillis)
            RelayedBbs(listOf(relay.uri), desk, sysop, sealKeys, fast).use { bbs ->
                waitUntil(5_000, "the BBS online") { bbs.pool.up() }
                assertEquals(1, bbs.announce())
                val mike = SoftwareIdentity()
                RelayedCaller(listOf(relay.uri), mike, "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(5_000, "the announcement found") { caller.announcements.isNotEmpty() }
                    assertTrue(caller.dial(bbs.number) is Announcement.Check.Valid)
                    try {
                        waitUntil(10_000, "waiting for the SYSOP") { caller.call?.state == BbsCall.State.WAITING }
                    } catch (e: IllegalStateException) {
                        val kinds = relay.stored.map { (it["kind"] as Long) to (it["tags"] as List<*>).size }
                        throw AssertionError("stuck at ${caller.call?.state}; relay stored $kinds; desk dropped ${bbs.desk.dropped}; " +
                            "bbs pool refused ${bbs.pool.refused.get()} throttled ${bbs.pool.throttled.get()} ${bbs.pool.status()}; " +
                            "caller pool refused ${caller.pool.refused.get()} throttled ${caller.pool.throttled.get()} ${caller.pool.status()}", e)
                    }
                    assertEquals("Mike", bbs.sysop { waiting().single().name })
                    bbs.publish(bbs.sysop { approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.DAY) })
                    waitUntil(10_000, "approved") { caller.call?.state == BbsCall.State.APPROVED }
                }
            }
            // What the relay operator holds: the announcement and sealed envelopes, nothing readable, nothing by size.
            val envelopes = relay.stored.mapNotNull { NostrEvent.parse(it) }.filter { it.kind == Envelope.KIND }
            assertTrue("at least hello, welcome, proof, waiting, approved: ${envelopes.size}", envelopes.size >= 5)
            for (e in envelopes) {
                val sealed = Envelope.sealedOf(e)!!
                assertTrue("a fixed size", (sealed.size - 66 - 16) in Sealed.SIZES)
                val text = String(Base64.getDecoder().decode(e.content), Charsets.ISO_8859_1)
                assertTrue("no name in the clear", !text.contains("Mike"))
                assertEquals("only a routing tag", listOf("t"), e.tags.map { it[0] })
            }
            val fromBbs = envelopes.filter { e -> e.tags.single()[1] != Announcement.topicOf(desk.let { PeerIdentity.fingerprintOf(sysop.publicKey) }.let(BbsNumber::of)) }
            assertEquals("each BBS envelope signed by its own throwaway key", fromBbs.size, fromBbs.map { it.pubkey }.toSet().size)
            val fromCaller = envelopes - fromBbs.toSet()
            assertEquals("the caller signs this call's envelopes with one throwaway key", 1, fromCaller.map { it.pubkey }.toSet().size)
        }
    }

    @Test fun aChangedBbsIdentityIsRefusedBeforeAnythingIsSent() {
        TestRelay().use { relay ->
            val sysop = SoftwareIdentity()
            val sealKeys = P256Dh.generateKeyPair()
            RelayedBbs(listOf(relay.uri), BbsDesk(sysop, sealKeys, TrustStore(System::currentTimeMillis), System::currentTimeMillis), sysop, sealKeys, fast).use { bbs ->
                waitUntil(5_000, "online") { bbs.pool.up() }
                bbs.announce()
                RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Mike", fast).use { caller ->
                    caller.lookUp(bbs.number)
                    waitUntil(5_000, "the announcement found") { caller.announcements.isNotEmpty() }
                    val otherBbs = PeerIdentity.fingerprintOf(SoftwareIdentity().publicKey)
                    assertEquals(Announcement.Check.Refused(Announcement.Refusal.IDENTITY_CHANGED), caller.dial(bbs.number, remembered = otherBbs))
                    assertEquals("nothing sent", null, caller.call)
                }
            }
        }
    }
}
