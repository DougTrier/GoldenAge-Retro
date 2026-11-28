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
import com.goldenageretro.peer.net.DirectConnection
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real UDP sockets on this machine (IMPLEMENTATION-BASELINE-60; INV-220, INV-223, INV-227). */
class DirectConnectionTest {
    private val loopback = InetAddress.getLoopbackAddress()

    /** Runs one connection on its own thread; everything touching it happens there. */
    private class Driver(val connection: DirectConnection) {
        private val actions = ConcurrentLinkedQueue<() -> Unit>()
        private val running = AtomicBoolean(true)
        @Volatile var failure: Throwable? = null
        private val thread = Thread {
            try { while (running.get()) { while (true) (actions.poll() ?: break)(); connection.pump(5) } } catch (t: Throwable) { failure = t }
        }.apply { isDaemon = true; start() }
        fun post(action: () -> Unit) { check(failure == null) { "driver died: $failure" }; actions += action }
        /** Runs [action] on the driver's thread and waits for it. */
        fun run(action: () -> Unit) {
            val done = java.util.concurrent.CountDownLatch(1)
            post { try { action() } finally { done.countDown() } }
            if (!done.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw AssertionError("driver stuck or died", failure)
            failure?.let { throw AssertionError("driver died", it) }
        }
        fun stop() { running.set(false); thread.join(2_000); failure?.let { throw AssertionError("driver died", it) } }
    }

    private fun sessions(): Pair<Session, Session> {
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 1))
        val bbs = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 1))
        val c = caller.receive(bbs.receive(caller.start())!!) as HandshakeOutcome.Verified
        val b = bbs.finish(c.finalMessage!!) as HandshakeOutcome.Verified
        return c.session to b.session
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(10) }
    }

    @Test fun twoDevicesPunchThroughAndMoveDataBothWays() {
        DatagramSocket(0, loopback).use { silent ->
            val (sa, sb) = sessions()
            val socketA = DatagramSocket(0, loopback)
            val socketB = DatagramSocket(0, loopback)
            val gotA = ConcurrentLinkedQueue<Pair<Int, ByteArray>>()
            val gotB = ConcurrentLinkedQueue<Pair<Int, ByteArray>>()
            val a = DirectConnection(socketA, sa, System::currentTimeMillis) { ch, m -> gotA += ch to m }
            val b = DirectConnection(socketB, sb, System::currentTimeMillis) { ch, m -> gotB += ch to m }
            // Each side knows the other's real address, plus one that goes nowhere (a candidate that never answers).
            val nowhere = InetSocketAddress(loopback, silent.localPort)
            a.addCandidates(listOf(nowhere, InetSocketAddress(loopback, socketB.localPort)))
            b.addCandidates(listOf(nowhere, InetSocketAddress(loopback, socketA.localPort)))
            val da = Driver(a)
            val db = Driver(b)
            try {
                waitUntil(5_000, "both sides connected") {
                    a.state == DirectConnection.State.CONNECTED && b.state == DirectConnection.State.CONNECTED
                }
                assertEquals(socketB.localPort, a.remote!!.port)
                val bulk = List(32) { Random(it).nextBytes(ReliableLink.MAX_MESSAGE) }
                var queued = 0
                waitUntil(60_000, "2 MiB sent") {
                    da.run { while (queued < bulk.size && a.link.send(ReliableLink.BULK, bulk[queued])) queued++ }
                    queued == bulk.size
                }
                db.post { b.link.send(ReliableLink.CHAT, "got it?".toByteArray()) }
                waitUntil(60_000, "everything delivered") { gotB.size == bulk.size && gotA.isNotEmpty() }
                val received = gotB.map { it.second }
                bulk.indices.forEach { assertArrayEquals("message $it intact", bulk[it], received[it]) }
                assertEquals("got it?", String(gotA.first().second))
            } finally { da.stop(); db.stop(); socketA.close(); socketB.close() }
        }
    }

    /** The largest link packet, with the kind byte in front, is still one Session packet (found 2026-09-28: it was one byte over). */
    @Test fun aFullLinkPacketFitsOneSessionPacket() {
        assertTrue(ReliableLink.MAX_PACKET + ReliableLink.TRANSPORT_FRAMING <= Session.MAX_PLAINTEXT)
    }

    /**
     * A peer that never answers: punching gives up at exactly the limit, having challenged once every 200 ms from the first
     * pump. On a virtual clock (INV-265): exact, and it takes no real 15 seconds.
     */
    @Test fun aPeerThatNeverAnswersIsUnreachableWithinTheLimit() {
        DatagramSocket(0, loopback).use { silent ->
            val (sa, _) = sessions()
            var now = 0L
            DatagramSocket(0, loopback).use { socket ->
                val a = DirectConnection(socket, sa, { now }) { _, _ -> }
                a.addCandidates(listOf(InetSocketAddress(loopback, silent.localPort)))
                var pumps = 0
                while (a.state == DirectConnection.State.PUNCHING) {
                    a.pump(1)
                    now += 100
                    check(++pumps < 1_000) { "never gave up" }
                }
                assertEquals(DirectConnection.State.UNREACHABLE, a.state)
                assertEquals("gave up at exactly the limit", DirectConnection.PUNCH_LIMIT_MS, now - 100)
                assertEquals("one challenge per 200 ms, from the first pump",
                    DirectConnection.PUNCH_LIMIT_MS / DirectConnection.PUNCH_EVERY_MS, a.challengesSent)
            }
        }
    }

    /**
     * INV-222 (IMPLEMENTATION-BASELINE-530): asking the STUN server for this device's public address has its deadline on the
     * monotonic clock it is given. A stranger floods the socket the whole time, so only the deadline can end the question;
     * the given clock passes it at its second reading and the question ends at once, though the deadline is an hour by the
     * wall clock (which a person may set back while it waits).
     */
    @Test fun aStunQuestionEndsOnTheMonotonicClockEvenUnderAFlood() {
        DatagramSocket(0, loopback).use { silent -> DatagramSocket(0, loopback).use { socket -> DatagramSocket(0, loopback).use { stranger ->
            val flooding = AtomicBoolean(true)
            val flood = Thread {
                val junk = ByteArray(32)
                while (flooding.get()) {
                    runCatching { stranger.send(DatagramPacket(junk, junk.size, InetSocketAddress(loopback, socket.localPort))) }
                    Thread.sleep(2)
                }
            }.apply { isDaemon = true; start() }
            val readings = java.util.concurrent.atomic.AtomicInteger()
            val answer = java.util.concurrent.atomic.AtomicReference<Any?>("still asking")
            val asker = Thread {
                answer.set(DirectConnection.reflexiveCandidate(socket, InetSocketAddress(loopback, silent.localPort), 3_600_000,
                    elapsed = { if (readings.getAndIncrement() == 0) 0L else 3_600_000L }))
            }.apply { isDaemon = true; start() }
            asker.join(10_000)
            flooding.set(false); flood.join(2_000)
            assertTrue("ended without an answer, not an hour later", !asker.isAlive && answer.get() == null)
        } } }
    }

    /**
     * The answer to a challenge must come back from the very address challenged: behind a NAT that sends replies out from
     * another port, that address cannot receive our data, so it proves nothing (RFC 9000 §8.2 path validation).
     */
    @Test fun aResponseFromAnAddressThatWasNotChallengedProvesNothing() {
        val (sa, sb) = sessions()
        val socketA = DatagramSocket(0, loopback)
        val socketB = DatagramSocket(0, loopback)
        val forwardIn = DatagramSocket(0, loopback)   // A's candidate: forwards to B
        val towardB = DatagramSocket(0, loopback)     // what B sees and answers
        val replyOut = DatagramSocket(0, loopback)    // B's answers reach A from here, not from the challenged address
        val open = AtomicBoolean(true)
        fun relay(from: DatagramSocket, send: DatagramSocket, to: InetSocketAddress) = Thread {
            val buf = ByteArray(2048)
            while (open.get()) {
                val p = DatagramPacket(buf, buf.size)
                try { from.soTimeout = 50; from.receive(p) } catch (_: Exception) { continue }
                runCatching { send.send(DatagramPacket(buf.copyOf(p.length), p.length, to)) }
            }
        }.apply { isDaemon = true; start() }
        relay(forwardIn, towardB, InetSocketAddress(loopback, socketB.localPort))
        relay(towardB, replyOut, InetSocketAddress(loopback, socketA.localPort))
        var now = 0L // virtual for the timers (INV-265); the forwarding is real sockets, which is the point of this test
        val a = DirectConnection(socketA, sa, { now }) { _, _ -> }
        val b = DirectConnection(socketB, sb, { now }) { _, _ -> }
        a.addCandidates(listOf(InetSocketAddress(loopback, forwardIn.localPort)))
        try {
            repeat(50) { a.pump(5); b.pump(5); now += 100 }
            assertEquals("one challenge every 200 ms", 25L, a.challengesSent)
            assertEquals("B only answers", 0L, b.challengesSent)
            assertEquals("no path from an unchallenged address", null, a.remote)
            assertEquals(DirectConnection.State.PUNCHING, a.state)
        } finally { open.set(false); listOf(socketA, socketB, forwardIn, towardB, replyOut).forEach { it.close() } }
    }

    /** Authentic data from an address that has not answered a challenge is not delivered; the address is challenged (INV-220). */
    @Test fun authenticDataFromAnUnprovenAddressIsNotDelivered() {
        val (sa, sb) = sessions()
        val socketA = DatagramSocket(0, loopback)
        val got = ConcurrentLinkedQueue<ByteArray>()
        val a = DirectConnection(socketA, sa, System::currentTimeMillis) { _, m -> got += m }
        // A genuine link packet from B's session, sent from an address A never validated.
        var packet: ByteArray? = null
        val bLink = ReliableLink(System::currentTimeMillis, output = { packet = it }, deliver = { _, _ -> }, onDead = { })
        bLink.send(ReliableLink.CHAT, "hello".toByteArray())
        val sealed = byteArrayOf(DirectConnection.MARK) + sb.seal(byteArrayOf(0) + packet!!)
        DatagramSocket(0, loopback).use { b ->
            b.send(DatagramPacket(sealed, sealed.size, InetSocketAddress(loopback, socketA.localPort)))
            repeat(50) { a.pump(5) }
            assertTrue("nothing delivered from an unproven address", got.isEmpty())
            assertEquals("the address was challenged", 1L, a.challengesSent)
            assertEquals(null, a.remote)
        }
        socketA.close()
    }

    /**
     * A stranger flooding forgeries at a live link costs bounded work and never breaks it (INV-216, amended 2026-09-28). On a
     * virtual clock, single-threaded, the flood sent in small batches so no buffer can drop any (INV-265): exact counts.
     */
    @Test fun aFloodOfForgeriesNeitherBreaksTheLinkNorCostsUnboundedWork() {
        val (sa, sb) = sessions()
        var now = 0L
        val socketA = DatagramSocket(0, loopback)
        val socketB = DatagramSocket(0, loopback)
        val stranger = DatagramSocket(0, loopback)
        val gotA = ArrayList<ByteArray>()
        val a = DirectConnection(socketA, sa, { now }) { _, m -> gotA += m }
        val b = DirectConnection(socketB, sb, { now }) { _, _ -> }
        a.addCandidates(listOf(InetSocketAddress(loopback, socketB.localPort)))
        b.addCandidates(listOf(InetSocketAddress(loopback, socketA.localPort)))
        fun drain() { repeat(400) { a.pump(1); b.pump(1) } }
        try {
            var rounds = 0
            while (a.state != DirectConnection.State.CONNECTED || b.state != DirectConnection.State.CONNECTED) {
                a.pump(1); b.pump(1); now += 10; check(++rounds < 2_000) { "never connected" }
            }
            now = 10_000 // the start of a fresh virtual second for the check budget
            val junk = ByteArray(100).also { Random(9).nextBytes(it); it[0] = DirectConnection.MARK }
            val target = InetSocketAddress(loopback, socketA.localPort)
            repeat(20) { i -> check(b.link.send(ReliableLink.CHAT, "message $i".toByteArray())) }
            repeat(6) {
                repeat(250) { stranger.send(DatagramPacket(junk, junk.size, target)) }
                drain()
            }
            assertEquals("1,500 forgeries: 1,000 checked this second, 500 dropped unchecked", 500L, a.unchecked)
            now += 1_000 // the next second: the budget renews
            repeat(10) { stranger.send(DatagramPacket(junk, junk.size, target)) }
            drain()
            assertEquals("checked again, none dropped", 500L, a.unchecked)
            assertEquals(DirectConnection.State.CONNECTED, a.state)
            assertEquals((0 until 20).map { "message $it" }, gotA.map { String(it) })
        } finally { stranger.close(); socketA.close(); socketB.close() }
    }

    @Test fun candidatesAndOutstandingChallengesAreBounded() {
        val silent = ArrayList<DatagramSocket>()
        try {
            repeat(20) { silent += DatagramSocket(0, loopback) }
            val (sa, _) = sessions()
            var now = 0L // virtual (INV-265): exact counts
            DatagramSocket(0, loopback).use { socket ->
                val a = DirectConnection(socket, sa, { now }) { _, _ -> }
                a.addCandidates(silent.map { InetSocketAddress(loopback, it.localPort) })
                a.pump(1)
                assertEquals("one round challenges at most MAX_CANDIDATES",
                    DirectConnection.MAX_CANDIDATES.toLong(), a.challengesSent)
                repeat(9) {
                    now += DirectConnection.PUNCH_EVERY_MS
                    a.pump(1)
                    assertTrue(a.outstandingChallenges <= DirectConnection.MAX_CHALLENGES)
                }
                assertEquals("ten rounds of eight", 80L, a.challengesSent)
                assertEquals(DirectConnection.MAX_CHALLENGES, a.outstandingChallenges)
            }
        } finally { silent.forEach { it.close() } }
    }

    @Test fun aClosedSocketEndsTheConnectionInsteadOfThrowing() {
        val (sa, _) = sessions()
        val socket = DatagramSocket(0, loopback)
        val a = DirectConnection(socket, sa, System::currentTimeMillis) { _, _ -> }
        socket.close()
        a.pump(5)
        assertEquals(DirectConnection.State.DEAD, a.state)
    }

    @Test fun strangersDatagramsAreDroppedUnread() {
        val (sa, sb) = sessions()
        val socketA = DatagramSocket(0, loopback)
        val a = DirectConnection(socketA, sa, { 0L }) { _, _ -> } // time plays no part here
        DatagramSocket(0, loopback).use { stranger ->
            val r = Random(3)
            repeat(200) {
                val junk = ByteArray(r.nextInt(2, 1300)).also(r::nextBytes).also { if (r.nextBoolean()) it[0] = DirectConnection.MARK }
                stranger.send(DatagramPacket(junk, junk.size, InetSocketAddress(loopback, socketA.localPort)))
            }
            repeat(300) { a.pump(2) }
            assertEquals("every stranger's datagram dropped", 200L, a.dropped)
            assertEquals("a stranger never becomes the path", DirectConnection.State.PUNCHING, a.state)
        }
        socketA.close()
        check(sb.closed.not())
    }

    /**
     * The peer's address changes mid-transfer (a phone moving networks, or its NAT rebinding): replies keep going to the
     * proven address until the new one answers a challenge; before that, only challenge-sized packets reach it (INV-220).
     */
    @Test fun aChangedAddressIsUsedOnlyAfterItProvesItself() {
        val (sa, sb) = sessions()
        val socketA = DatagramSocket(0, loopback)
        val nat = FakeNat(InetSocketAddress(loopback, socketA.localPort))
        val socketB = DatagramSocket(0, loopback)
        val gotB = ConcurrentLinkedQueue<ByteArray>()
        val a = DirectConnection(socketA, sa, System::currentTimeMillis) { _, _ -> }
        val b = DirectConnection(socketB, sb, System::currentTimeMillis) { _, m -> gotB += m }
        nat.inside = InetSocketAddress(loopback, socketB.localPort)
        a.addCandidates(listOf(nat.outsideAddress()))
        b.addCandidates(listOf(nat.insideAddress()))
        val da = Driver(a)
        val db = Driver(b)
        try {
            waitUntil(5_000, "connected through the NAT") { a.state == DirectConnection.State.CONNECTED && b.state == DirectConnection.State.CONNECTED }
            val first = a.remote
            // B keeps sending; halfway, the NAT moves B to a new outside port and forgets the old one.
            val messages = List(40) { Random(100 + it).nextBytes(ReliableLink.MAX_MESSAGE / 2) }
            var queued = 0
            val switchAt = 20
            waitUntil(60_000, "all sent") {
                db.run { while (queued < messages.size && (queued < switchAt || nat.rebound) && b.link.send(ReliableLink.BULK, messages[queued])) queued++ }
                if (queued == switchAt && !nat.rebound) nat.rebind()
                queued == messages.size
            }
            waitUntil(60_000, "A moved to the new address") { a.remote != first }
            assertEquals("the new address is the NAT's new one", nat.outsideAddress(), a.remote)
            assertTrue("A challenged the new address", nat.challengesBeforeProof >= 1)
            assertTrue("before proving itself, the new address got only challenge-sized packets: ${nat.largestBeforeProof}",
                nat.largestBeforeProof <= CHALLENGE_SIZE)
        } finally { da.stop(); db.stop(); nat.close(); socketA.close(); socketB.close() }
    }

    /** A one-client NAT: B's traffic leaves from an outside port that [rebind] changes, forgetting the old mapping. */
    private class FakeNat(val server: InetSocketAddress) {
        @Volatile var inside: InetSocketAddress? = null
        private val insideSocket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        @Volatile private var outside = DatagramSocket(0, InetAddress.getLoopbackAddress())
        @Volatile var rebound = false
        @Volatile var provenAfterRebind = false
        @Volatile var largestBeforeProof = 0
        @Volatile var challengesBeforeProof = 0
        private val open = AtomicBoolean(true)
        private val workers = mutableListOf<Thread>()

        fun insideAddress() = InetSocketAddress(InetAddress.getLoopbackAddress(), insideSocket.localPort)
        fun outsideAddress() = InetSocketAddress(InetAddress.getLoopbackAddress(), outside.localPort)

        init {
            // B → A: whatever arrives inside leaves from the current outside port.
            workers += Thread {
                val buf = ByteArray(2048)
                while (open.get()) {
                    val p = DatagramPacket(buf, buf.size)
                    try { insideSocket.soTimeout = 50; insideSocket.receive(p) } catch (_: Exception) { continue }
                    // B's challenge-sized reply leaving through the new port is the moment that port proves itself.
                    if (rebound && p.length == CHALLENGE_SIZE) provenAfterRebind = true
                    try { outside.send(DatagramPacket(buf.copyOf(p.length), p.length, server)) } catch (_: Exception) { }
                }
            }
            startOutsideReader(outside)
            workers.forEach { it.isDaemon = true; it.start() }
        }

        private fun startOutsideReader(socket: DatagramSocket) {
            Thread {
                val buf = ByteArray(2048)
                while (open.get() && socket === outside) {
                    val p = DatagramPacket(buf, buf.size)
                    try { socket.soTimeout = 50; socket.receive(p) } catch (_: Exception) { continue }
                    // Only what reaches the new port counts: the old port's reader may still be finishing a packet A rightly
                    // sent to the old, proven address (a harness race seen on all three devices, 2026-09-28).
                    if (rebound && socket === outside && !provenAfterRebind) {
                        challengesBeforeProof++
                        largestBeforeProof = maxOf(largestBeforeProof, p.length)
                    }
                    inside?.let { runCatching { insideSocket.send(DatagramPacket(buf.copyOf(p.length), p.length, it)) } }
                }
            }.apply { isDaemon = true; start() }
        }

        fun rebind() {
            val old = outside
            outside = DatagramSocket(0, InetAddress.getLoopbackAddress())
            rebound = true
            startOutsideReader(outside)
            old.close()
        }

        fun close() { open.set(false); insideSocket.close(); outside.close() }
    }

    private companion object {
        /** A sealed challenge or response on the wire: mark, counter, kind, token, tag. */
        const val CHALLENGE_SIZE = 1 + 8 + 1 + 8 + 16
    }
}
