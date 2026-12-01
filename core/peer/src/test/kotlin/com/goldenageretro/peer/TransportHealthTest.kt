/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.Rendezvous
import java.net.DatagramSocket
import java.util.ArrayDeque
import org.junit.Assert.*
import org.junit.Test

/** Observations must not change consent, deliver content to the observer or interfere with cleanup. */
class TransportHealthTest {
    @Test fun linkHealthIsReadOnlyAndRetainsTheActualConsentFailure() {
        var now = 0L
        val packets = mutableListOf<ByteArray>()
        val link = ReliableLink({ now }, { packets += it }, { _, _ -> })
        now = 25_000
        link.tick()
        val first = link.health()
        repeat(10) { assertEquals(first, link.health()) }
        assertEquals(1L, first.probesSent)
        assertEquals(1, packets.size)
        now = 26_000
        link.tick()
        assertEquals(1L, link.health().probesLost)
        assertEquals(2L, link.health().probesSent)
        now = 30_001
        link.tick()
        assertTrue(link.dead)
        assertEquals(ReliableLink.EndReason.CONSENT, link.health().endReason)
        link.abort()
        assertEquals("cleanup retains the original cause", ReliableLink.EndReason.CONSENT, link.health().endReason)
        assertEquals(2, packets.size)
    }

    @Test fun samplingIsBoundedAndAThrowingObserverCannotBreakAWorkingCall() {
        val a = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 1))
        val b = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 1))
        val one = a.receive(checkNotNull(b.receive(a.start()))) as HandshakeOutcome.Verified
        val two = b.finish(checkNotNull(one.finalMessage)) as HandshakeOutcome.Verified
        val sessions = listOf(one.session, two.session)
        val wires = List(2) { ArrayDeque<ByteArray>() }
        val observations = List(2) { mutableListOf<Rendezvous.Health>() }
        val delivered = List(2) { mutableListOf<String>() }
        val sockets = List(2) { DatagramSocket() }
        var now = 100_000L
        val peers = (0..1).map { side -> Rendezvous(sessions[side], sockets[side], { now },
            { _, bytes -> delivered[side] += String(bytes) }, { wires[side].add(it) }, punchLimitMs = 1,
            onHealth = { observations[side] += it; if (side == 1) throw java.io.IOException("observer unavailable") }) }
        fun flush() { repeat(32) {
            var moved = false
            for (side in 0..1) while (wires[side].isNotEmpty()) {
                peers[1-side].onSignal(wires[side].removeFirst()); moved = true
            }
            if (!moved) return
        }; error("bounded test flush") }
        try {
            peers.forEach { it.start(emptyList()) }; flush()
            now += 10; peers.forEach { it.pump(1) }; flush()
            assertTrue(peers[0].send(ReliableLink.CHAT, "private test message".toByteArray())); flush()
            repeat(600) { now += 100; peers.forEach { it.pump(1) }; flush() }
            assertTrue(peers.all { it.state == Rendezvous.State.SLOW_LANE })
            assertEquals(listOf("private test message"), delivered[1])
            for (samples in observations) {
                assertTrue("at most one periodic observation per10seconds plus state changes", samples.size in 6..9)
                assertFalse(samples.joinToString().contains("private test message"))
                assertTrue(samples.last().link.received > 0)
            }
            assertNotEquals(observations[0].first().ordinal, observations[1].first().ordinal)
            // Model a stalled actor: record the pump gap and the unchanged consent decision.
            now += 31_000
            peers.forEach { it.pump(1) }
            assertTrue(peers.all { it.state == Rendezvous.State.ENDED })
            assertTrue(observations.all { it.last().maxPumpGapMs >= 31_000 })
            assertTrue(observations.all { it.last().link.endReason == ReliableLink.EndReason.CONSENT })
            peers.forEach { it.end() }
            assertTrue(sessions.all { it.closed })
        } finally { peers.forEach { it.end() }; sockets.forEach { it.close() } }
    }
}
