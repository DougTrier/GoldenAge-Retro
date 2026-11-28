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
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.Candidates
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Sealed
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * From the SYSOP's approval to a working connection (IMPLEMENTATION-BASELINE-66; INV-227, INV-233, INV-256, INV-257):
 * the addresses travel as AFTER frames through the desk and the caller (the relay path), then real sockets punch through;
 * when they cannot, the slow lane carries chat and refuses files.
 */
class MeetTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    /** Real handshake/waits; deterministic already-queued junk only while pending is set. */
    private inner class QueuedSocket : DatagramSocket(0, loopback) {
        var pending: Int? = null
        var foreignPort = 0
        var receiveCalls = 0
        override fun receive(packet: DatagramPacket) {
            receiveCalls++
            val left = pending ?: return super.receive(packet)
            if (left == 0) throw SocketTimeoutException("empty deterministic ingress")
            check(packet.data.size - packet.offset >= 64)
            packet.data.fill(7, packet.offset, packet.offset + 64)
            packet.length = 64
            packet.address = loopback
            packet.port = foreignPort
            pending = left - 1
        }
    }
    private val sysop = SoftwareIdentity()
    private val sealKeys = P256Dh.generateKeyPair()
    private val number = BbsNumber.of(PeerIdentity.fingerprintOf(sysop.publicKey))
    private val topic = Announcement.topicOf(number)
    private val desk = BbsDesk(sysop, sealKeys, TrustStore(System::currentTimeMillis), System::currentTimeMillis)
    private val announced = Announcement.check(Announcement.create(sysop, sealKeys.public, System.currentTimeMillis() / 1000, 600,
        Bip340.newSecretKey()), number, System.currentTimeMillis() / 1000, null) as Announcement.Check.Valid

    private var approvedFingerprint: ByteArray? = null

    /** A first call, answered by the SYSOP's approval: the caller's call and the desk's admission. */
    private fun approvedCall(): Pair<BbsCall, BbsDesk.Admission> {
        val friend = SoftwareIdentity()
        approvedFingerprint = PeerIdentity.fingerprintOf(friend.publicKey)
        val call = BbsCall(friend, announced, topic, "Mike", System::currentTimeMillis)
        var toBbs = listOf(call.start())
        while (toBbs.isNotEmpty()) toBbs = toBbs.flatMap { desk.receive(it.sealed) }.mapNotNull { call.receive(it.sealed) }
        desk.approve(PeerIdentity.fingerprintOf(friend.publicKey), TrustStore.Length.DAY).forEach { call.receive(it.sealed) }
        assertEquals(BbsCall.State.APPROVED, call.state)
        return call to desk.takeAdmitted().single()
    }

    /** Both sides of a connection, their signals carried through the desk and the call as AFTER frames. */
    private inner class Pair2(punchLimitMs: Long = 15_000, bbsAddresses: (DatagramSocket) -> List<InetSocketAddress>,
                              val onBbs: (ByteArray) -> Unit = {}, val onCaller: (ByteArray) -> Unit = {},
                              val onBbsChannel: ((Int, ByteArray) -> Unit)? = null, val onCallerChannel: ((Int, ByteArray) -> Unit)? = null,
                              callerAddresses: (DatagramSocket) -> List<InetSocketAddress>,
                              val callerSocket: DatagramSocket = DatagramSocket(0, loopback)) {
        private val approved = approvedCall()
        val call = approved.first
        val admission = approved.second
        val bbsSocket = DatagramSocket(0, loopback)
        val toCaller = ArrayDeque<BbsDesk.Outgoing>()
        val toBbs = ArrayDeque<BbsDesk.Outgoing>()
        val gotByBbs = CopyOnWriteArrayList<ByteArray>()
        val gotByCaller = CopyOnWriteArrayList<ByteArray>()
        /** Virtual time for the connection's timers (INV-265): each step is 10 ms; the sockets are real, which is the point. */
        var now = 0L
        val bbs = Rendezvous(admission.session, bbsSocket, { now }, { ch, m -> gotByBbs += m; onBbsChannel?.invoke(ch, m) ?: onBbs(m) },
            { p -> toCaller += desk.sendAfter(admission, p) }, punchLimitMs, allowLoopback = true)
        val caller = Rendezvous(call.takeSession()!!, callerSocket, { now }, { ch, m -> gotByCaller += m; onCallerChannel?.invoke(ch, m) ?: onCaller(m) },
            { p -> toBbs += call.sendAfter(p) }, punchLimitMs, allowLoopback = true)

        init {
            bbs.start(bbsAddresses(bbsSocket))
            caller.start(callerAddresses(callerSocket))
        }

        /** One round: relay deliveries both ways, then each side's socket and timers. */
        fun step() {
            while (toCaller.isNotEmpty()) { call.receive(toCaller.removeFirst().sealed); while (true) caller.onSignal(call.pollAfter() ?: break) }
            while (toBbs.isNotEmpty()) { desk.receive(toBbs.removeFirst().sealed); while (true) bbs.onSignal(admission.poll() ?: break) }
            bbs.pump(2); caller.pump(2)
            now += 10
        }

        /** Steps until [done], at most [ms] of virtual time. */
        fun runUntil(ms: Long, what: String, done: () -> Boolean) {
            val end = now + ms
            while (!done()) { check(now < end) { "$what did not happen: bbs ${bbs.state}, caller ${caller.state}" }; step() }
        }

        fun close() { bbs.end(); caller.end(); bbsSocket.close(); callerSocket.close() }
    }

    private fun own(s: DatagramSocket) = listOf(InetSocketAddress(loopback, s.localPort))

    @Test fun afterApprovalTheTwoConnectDirectlyAndMoveDataBothWays() {
        val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own)
        try {
            p.runUntil(10_000, "a direct connection") { p.bbs.state == Rendezvous.State.DIRECT && p.caller.state == Rendezvous.State.DIRECT }
            val file = List(4) { Random(it).nextBytes(ReliableLink.MAX_MESSAGE) }
            var queued = 0
            assertTrue(p.bbs.send(ReliableLink.CHAT, "welcome to the BBS".toByteArray()))
            p.runUntil(30_000, "the file and the chat") {
                while (queued < file.size && p.caller.send(ReliableLink.BULK, file[queued])) queued++
                p.gotByBbs.size == file.size && p.gotByCaller.isNotEmpty()
            }
            file.indices.forEach { assertArrayEquals(file[it], p.gotByBbs[it]) }
            assertEquals("welcome to the BBS", String(p.gotByCaller.first()))
        } finally { p.close() }
    }

    /**
     * Baseline 548: a turn takes what the socket holds, but never more than its bound, so a flood (here 600 datagrams of
     * junk from a stranger) never holds the owner's loop; and on an empty socket it waits one short wait, never spins.
     */
    @Test fun aTurnTakesWhatTheSocketHoldsUpToItsBoundAndNeverSpinsOnNothing() {
        QueuedSocket().use { ingress ->
            val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own, callerSocket = ingress)
            try {
                p.runUntil(10_000, "a direct connection") { p.bbs.state == Rendezvous.State.DIRECT && p.caller.state == Rendezvous.State.DIRECT }
                // Whatever the BBS sent last is taken first; the BBS is not pumped again, so nothing else arrives.
                var leftover = p.caller.drain(256)
                while (leftover > 0) leftover = p.caller.drain(256)
                DatagramSocket(0, loopback).use { stranger ->
                    ingress.foreignPort = stranger.localPort
                    ingress.pending = 600
                }
                val calls = ingress.receiveCalls
                assertEquals("a full turn stops at its bound", 256, p.caller.drain(256))
                assertEquals("no receive beyond the first turn's bound", 256, ingress.receiveCalls - calls)
                assertEquals(256, p.caller.drain(256))
                assertEquals("the rest", 88, p.caller.drain(256))
                val beforeEmpty = ingress.receiveCalls
                assertEquals(0, p.caller.drain(256))
                assertEquals("empty ingress is checked once", 1, ingress.receiveCalls - beforeEmpty)
                ingress.pending = null
                val started = System.nanoTime()
                assertEquals("nothing left", 0, p.caller.drain(256))
                val ms = (System.nanoTime() - started) / 1_000_000
                assertTrue("an empty socket costs one short wait: $ms ms", ms < 200)
                assertEquals("the call goes on", Rendezvous.State.DIRECT, p.caller.state)
            } finally { p.close() }
        }
    }

    /** No direct path: the slow lane through the relays carries chat both ways and refuses files (INV-233). */
    @Test fun withoutADirectPathChatContinuesOnTheSlowLaneAndFilesAreRefused() {
        DatagramSocket(0, loopback).use { silent ->
            val nowhere = { _: DatagramSocket -> listOf(InetSocketAddress(loopback, silent.localPort)) }
            val p = Pair2(punchLimitMs = 1_500, bbsAddresses = nowhere, callerAddresses = nowhere)
            try {
                p.runUntil(10_000, "the slow lane") {
                    p.bbs.state == Rendezvous.State.SLOW_LANE && p.caller.state == Rendezvous.State.SLOW_LANE
                }
                assertTrue(p.caller.send(ReliableLink.CHAT, "hi from the slow lane".toByteArray()))
                assertTrue(p.bbs.send(ReliableLink.CHAT, "hi back".toByteArray()))
                assertTrue("files need a direct connection", !p.caller.send(ReliableLink.BULK, ByteArray(100)))
                p.runUntil(10_000, "chat both ways") { p.gotByBbs.isNotEmpty() && p.gotByCaller.isNotEmpty() }
                assertEquals("hi from the slow lane", String(p.gotByBbs.single()))
                assertEquals("hi back", String(p.gotByCaller.single()))
            } finally { p.close() }
        }
    }

    /** INV-227: before approval, AFTER frames are dropped at the desk and ignored by the caller. */
    @Test fun nothingAfterApprovalHappensBeforeIt() {
        val waiting = BbsCall(SoftwareIdentity(), announced, topic, "x", System::currentTimeMillis)
        var toBbs = listOf(waiting.start())
        while (toBbs.isNotEmpty()) toBbs = toBbs.flatMap { desk.receive(it.sealed) }.mapNotNull { waiting.receive(it.sealed) }
        assertEquals(BbsCall.State.WAITING, waiting.state)
        val before = desk.dropped
        val after = CallFrame.After(waiting.callId, ByteArray(40))
        assertTrue(desk.receive(Sealed.seal(sealKeys.public, CallFrame.encode(after), CallFrame.TO_BBS)).isEmpty())
        assertEquals("dropped", before + 1, desk.dropped)
        assertTrue("nothing admitted", desk.takeAdmitted().isEmpty())
        try { waiting.sendAfter(ByteArray(1)); throw AssertionError("a waiting caller sent an AFTER frame") } catch (_: IllegalStateException) { }
        assertEquals("no session handed over while waiting", null, waiting.takeSession())
    }

    @Test fun signalsNotFromTheSessionAndOverTheLimitsAreRefused() {
        val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own)
        try {
            p.bbs.onSignal(ByteArray(60))
            assertEquals("not from this session", 1L, p.bbs.refused)
            p.runUntil(5_000, "direct") { p.bbs.state == Rendezvous.State.DIRECT && p.caller.state == Rendezvous.State.DIRECT }
        } finally { p.close() }
    }

    /** A caller ignores AFTER frames until it is approved. */
    @Test fun aWaitingCallerIgnoresAfterFrames() {
        val waiting = BbsCall(SoftwareIdentity(), announced, topic, "x", System::currentTimeMillis)
        var toBbs = listOf(waiting.start())
        while (toBbs.isNotEmpty()) toBbs = toBbs.flatMap { desk.receive(it.sealed) }.mapNotNull { waiting.receive(it.sealed) }
        waiting.receive(Sealed.seal(waiting.replyPublicKey, CallFrame.encode(CallFrame.After(waiting.callId, ByteArray(40))), CallFrame.TO_CALLER))
        assertEquals(null, waiting.pollAfter())
    }

    /** AFTER packets queue per call, at most MAX_INBOX; a released call accepts none. */
    @Test fun afterPacketsAreBoundedAndEndWithTheConnection() {
        val (call, admission) = approvedCall()
        val before = desk.dropped
        repeat(BbsDesk.Admission.MAX_INBOX + 10) { desk.receive(call.sendAfter(ByteArray(30)).sealed) }
        assertEquals("the extra ten dropped", before + 10, desk.dropped)
        var n = 0; while (admission.poll() != null) n++
        assertEquals(BbsDesk.Admission.MAX_INBOX, n)
        desk.release(admission)
        desk.receive(call.sendAfter(ByteArray(30)).sealed)
        assertEquals("nothing accepted after release", null, admission.poll())
    }

    /** Ending a connection wipes the call's session keys (INV-221). */
    @Test fun endingAConnectionWipesItsKeys() {
        val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own)
        p.close()
        val closed = { r: Rendezvous -> Rendezvous::class.java.getDeclaredField("session").apply { isAccessible = true }.get(r) as Session }
        assertTrue(closed(p.bbs).closed && closed(p.caller).closed)
    }


    /**
     * The whole thing on real sockets: first call, approval, addresses, the direct connection, then the BBS session over it
     * — welcome, chat both ways and a board post (IMPLEMENTATION-BASELINE-67).
     */
    @Test fun aWholeBbsSessionRunsOverTheDirectConnection() {
        lateinit var pair: Pair2
        val clock = { pair.now } // the host runs on the same virtual clock as the connection (INV-265)
        val host = BbsHost("Doug's BBS", "Welcome!", desk.trust, BoardStore(clock), clock)
        val board = host.createBoard("General", isPrivate = false)
        val guest = BbsGuest()
        val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own,
            onBbs = { m -> host.receive(approvedFingerprint!!, m) }, onCaller = { m -> guest.receive(m) })
        pair = p
        try {
            p.runUntil(10_000, "direct") { p.bbs.state == Rendezvous.State.DIRECT && p.caller.state == Rendezvous.State.DIRECT }
            val channel = object : BbsHost.Channel {
                override fun send(message: ByteArray) = p.bbs.send(com.goldenageretro.peer.link.ReliableLink.CHAT, message)
                override fun close() { p.bbs.end() }
            }
            assertTrue(host.join(approvedFingerprint!!, p.admission.name, channel))
            p.runUntil(10_000, "the welcome") { guest.state == BbsGuest.State.IN }
            assertEquals("Doug's BBS", guest.bbsName)
            assertEquals(listOf("General"), guest.boards.map { it.name })
            p.caller.send(com.goldenageretro.peer.link.ReliableLink.CHAT, guest.chat("hello over UDP"))
            p.runUntil(10_000, "the chat echoed") { guest.chat.isNotEmpty() }
            assertEquals("hello over UDP", host.chatLog().single().text)
            val then = p.now
            p.runUntil(2_000, "a virtual second for the chat limit") { p.now >= then + 1_000 }
            p.caller.send(com.goldenageretro.peer.link.ReliableLink.CHAT, guest.post(board.id, "first post"))
            p.runUntil(10_000, "the post") { guest.posts[board.id]?.isNotEmpty() == true }
            assertEquals("first post", host.boards.posts(board.id).single().text)
        } finally { p.close() }
    }

    /** A published file over the real direct connection: listed, downloaded in chunks, checked, saved (IMPLEMENTATION-BASELINE-68). */
    @Test fun aFileMovesOverTheDirectConnection() {
        val clock = System::currentTimeMillis
        val folder = java.nio.file.Files.createTempDirectory("goldenage-bbs").toFile()
        try {
            val areas = FileAreas()
            val host = BbsHost("Doug's BBS", "Welcome!", desk.trust, BoardStore(clock), clock, areas)
            val area = areas.createArea("Games", isPrivate = false)
            val bytes = kotlin.random.Random(12).nextBytes(700_000)
            val source = java.io.File(folder, "source.bin").also { it.writeBytes(bytes) }
            val entry = areas.publish(area.id, "Mario Golf.z64", FileAreas.LocalFile(source),
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            val guest = BbsGuest(FileInbox(java.io.File(folder, "downloads")))
            val bulk = com.goldenageretro.peer.link.ReliableLink.BULK
            val chatChannel = com.goldenageretro.peer.link.ReliableLink.CHAT
            val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own,
                onBbs = { m -> host.receive(approvedFingerprint!!, m) }, onCaller = { m -> guest.receive(m) },
                onBbsChannel = { ch, m -> if (ch == bulk) host.receiveBulk(approvedFingerprint!!, m) else host.receive(approvedFingerprint!!, m) },
                onCallerChannel = { ch, m -> if (ch == bulk) guest.receiveBulk(m) else guest.receive(m) })
            try {
                p.runUntil(10_000, "direct") { p.bbs.state == Rendezvous.State.DIRECT && p.caller.state == Rendezvous.State.DIRECT }
                val channel = object : BbsHost.Channel {
                    override fun send(message: ByteArray) = p.bbs.send(chatChannel, message)
                    override fun sendBulk(message: ByteArray) = p.bbs.send(bulk, message)
                    override val canSendFiles get() = p.bbs.state == Rendezvous.State.DIRECT
                    override fun close() { p.bbs.end() }
                }
                assertTrue(host.join(approvedFingerprint!!, "Mike", channel))
                p.runUntil(10_000, "the welcome") { guest.state == BbsGuest.State.IN }
                p.caller.send(chatChannel, guest.download(entry.id))
                p.runUntil(30_000, "the file") { host.pump(); guest.downloaded.isNotEmpty() }
                assertEquals("Mario Golf.z64", guest.downloaded.single().name)
                org.junit.Assert.assertArrayEquals(bytes, guest.downloaded.single().readBytes())
            } finally { p.close() }
        } finally { folder.deleteRecursively() }
    }

    @Test fun candidateMessagesPerConnectionAreBounded() {
        val p = Pair2(bbsAddresses = ::own, callerAddresses = ::own)
        try {
            val extra = { p.caller.start(own(p.callerSocket)) }
            repeat(Rendezvous.MAX_CANDIDATE_MESSAGES + 3) { extra() }
            p.runUntil(5_000, "all delivered") { p.toBbs.isEmpty() }
            assertTrue("beyond eight candidate messages refused: ${p.bbs.refused}", p.bbs.refused >= 3)
        } finally { p.close() }
    }
}
