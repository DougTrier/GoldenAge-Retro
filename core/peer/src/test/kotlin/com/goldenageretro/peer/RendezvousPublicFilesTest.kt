/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.PublicFileRoute
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.link.ReliableLink
import java.io.Closeable
import java.net.DatagramSocket
import java.util.ArrayDeque
import org.junit.Assert.*
import org.junit.Test

class RendezvousPublicFilesTest {
    private class Route : PublicFileRoute {
        override var ready = false
        override var failed = false
        override var retired = true
        var requests = 0
        var closed = false
        var crash = false
        val signals = ArrayDeque<ByteArray>()
        val received = mutableListOf<ByteArray>()
        val frames = ArrayDeque<PublicFileRoute.Frame>()
        val output = mutableListOf<PublicFileRoute.Frame>()
        override fun request() { requests++; retired = false }
        override fun receiveSignal(bytes: ByteArray) { received += bytes }
        override fun pollSignal(): ByteArray? = signals.poll()
        override fun pollFrame(): PublicFileRoute.Frame? = frames.poll()
        override fun offer(channel: Int, bytes: ByteArray): Boolean {
            if (crash) error("output failure")
            output += PublicFileRoute.Frame(channel,bytes); return true
        }
        override fun close() { closed = true; ready = false }
    }
    private class Fixture : Closeable {
        var now = 0L
        val routes = listOf(Route(),Route())
        val wires = listOf(ArrayDeque<ByteArray>(),ArrayDeque<ByteArray>())
        val sockets = listOf(DatagramSocket(),DatagramSocket())
        val chat = listOf(mutableListOf<ByteArray>(),mutableListOf<ByteArray>())
        val files = listOf(mutableListOf<ByteArray>(),mutableListOf<ByteArray>())
        val ends = listOf(mutableListOf<Rendezvous.FileEnd>(),mutableListOf<Rendezvous.FileEnd>())
        val sessions: List<Session>
        var receiveCredit = true
        var current = true
        val peers: List<Rendezvous>
        init {
            val a = PeerHandshake.Initiator(SoftwareIdentity(),VersionRange(1,1))
            val b = PeerHandshake.Responder(SoftwareIdentity(),VersionRange(1,1))
            val one = a.receive(checkNotNull(b.receive(a.start()))) as HandshakeOutcome.Verified
            val two = b.finish(checkNotNull(one.finalMessage)) as HandshakeOutcome.Verified
            sessions = listOf(one.session,two.session)
            peers = (0..1).map { side -> Rendezvous(sessions[side],sockets[side],{ now },
                { _,bytes -> chat[side] += bytes }, { wires[side].add(it) }, punchLimitMs=1,
                publicFiles=Rendezvous.PublicFiles(routes[side],{ _,bytes -> files[side] += bytes },{ ends[side] += it },{receiveCredit},{current})) }
        }
        fun flush() { repeat(32) {
            var moved = false
            for (side in 0..1) while (wires[side].isNotEmpty()) { peers[1-side].onSignal(wires[side].remove()); moved=true }
            if (!moved) return
        }; error("fixture bounded flush") }
        fun slow() { peers.forEach { it.start(emptyList()) }; flush(); now=10; peers.forEach { it.pump(1) }
            peers.forEach { assertEquals(Rendezvous.State.SLOW_LANE,it.state) }
            for (p in peers) assertTrue(p.send(ReliableLink.CHAT,byteArrayOf(9)))
            flush()
        }
        override fun close() { peers.forEach { it.end() }; sockets.forEach { it.close() } }
    }
    @Test fun explicitActionAndAuthenticatedParentRequiredBeforeSignalsOrFiles() = Fixture().use { f ->
        f.peers[0].requestPublicFiles(); assertEquals(0,f.routes[0].requests)
        f.slow(); assertTrue(f.routes.all { it.requests==0 })
        f.peers[0].requestPublicFiles(); assertEquals(1,f.routes[0].requests)
        val body = byteArrayOf(4,5,6); f.routes[0].signals.add(body)
        f.peers[0].pumpSelected(); val sealed = f.wires[0].removeFirst()
        assertFalse(sealed.contentEquals(body)); f.peers[1].onSignal(sealed)
        assertArrayEquals(body,f.routes[1].received.single())
        f.peers[1].onSignal(sealed); assertEquals("replay rejected",1,f.routes[1].received.size)
        f.peers[1].onSignal(byteArrayOf(5,4,5,6)); assertEquals(1,f.routes[1].received.size)
        f.routes.forEach { it.ready=true }
        assertEquals(PublicFileRoute.MAX_FILE_BYTES,f.peers[0].relayFileLimit)
        assertTrue(f.peers[0].sendFileBulk(ByteArray(8192)))
        assertFalse(f.peers[0].sendFileBulk(ByteArray(16385)))
        assertFalse(f.peers[0].send(ReliableLink.BULK,byteArrayOf(1)))
        assertEquals(1,f.routes[0].output.size)
    }
    @Test fun malformedFrameAndBackendFailureLatchFilesWhileChatSurvives() = Fixture().use { f ->
        f.slow(); f.routes.forEach { it.ready=true }
        f.routes[0].frames.add(PublicFileRoute.Frame(9,byteArrayOf(1)))
        f.peers[0].pumpSelected(); assertEquals(Rendezvous.FileEnd.PROTOCOL,f.peers[0].fileEnd)
        f.peers[0].requestPublicFiles(); assertEquals(0,f.routes[0].requests)
        f.routes[1].failed=true; f.peers[1].pumpSelected()
        assertEquals(Rendezvous.FileEnd.OUTPUT,f.peers[1].fileEnd)
        assertTrue(f.routes.all { it.closed }); assertTrue(f.sessions.none { it.closed })
        assertTrue(f.peers[0].send(ReliableLink.CHAT,byteArrayOf(7))); f.flush()
        assertArrayEquals(byteArrayOf(7),f.chat[1].last())
    }
    @Test fun revokedOwnerClosesOnlyFilesBeforeDelivery() = Fixture().use { f ->
        f.slow(); f.routes[0].ready=true; f.routes[0].frames.add(PublicFileRoute.Frame(1,byteArrayOf(3)))
        f.current=false; f.peers[0].pumpSelected()
        assertEquals(Rendezvous.FileEnd.OWNER_LOST,f.peers[0].fileEnd)
        assertTrue(f.routes[0].closed); assertTrue(f.files[0].isEmpty()); assertFalse(f.sessions[0].closed)
        assertTrue(f.peers[0].send(ReliableLink.CHAT,byteArrayOf(7))); f.flush()
        assertArrayEquals(byteArrayOf(7),f.chat[1].last())
    }
    @Test fun storageBackpressureLeavesFrameQueuedAndChatLive() = Fixture().use { f ->
        f.slow(); f.routes[0].ready=true
        f.routes[0].frames.add(PublicFileRoute.Frame(1,byteArrayOf(3)))
        f.receiveCredit=false; f.peers[0].pumpSelected()
        assertEquals(1,f.routes[0].frames.size); assertTrue(f.files[0].isEmpty())
        assertTrue(f.peers[1].send(ReliableLink.CHAT,byteArrayOf(8))); f.flush()
        assertArrayEquals(byteArrayOf(8),f.chat[0].last())
        f.receiveCredit=true; f.peers[0].pumpSelected()
        assertTrue(f.routes[0].frames.isEmpty()); assertArrayEquals(byteArrayOf(3),f.files[0].single())
    }
    @Test fun outputExceptionIsFileOnlyAndRetirementIsObserved() = Fixture().use { f ->
        f.slow(); f.routes[0].ready=true; f.routes[0].retired=false; f.routes[0].crash=true
        try { f.peers[0].sendFileControl(byteArrayOf(1)); fail("exception missing") } catch (_: IllegalStateException) { }
        assertEquals(Rendezvous.FileEnd.OUTPUT,f.peers[0].fileEnd)
        assertFalse(f.peers[0].publicFilesRetired); f.routes[0].retired=true; assertTrue(f.peers[0].publicFilesRetired)
        assertFalse(f.sessions[0].closed)
    }
}
