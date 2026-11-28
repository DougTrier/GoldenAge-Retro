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
import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.Session
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.VersionRange
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.peer.noise.NnHandshake
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two real devices on one Wi-Fi (IMPLEMENTATION-BASELINE-60). Run only by the two-device script, which starts the BBS
 * side (`-e role bbs`), reads the addresses it reports, and starts the caller (`-e role caller -e bbs <addresses>`).
 * The handshake travels on the same UDP socket here, standing in for the relays; everything after it is the product's
 * [DirectConnection]: hole punching, path validation, the reliable layer. [TOTAL] bytes of seeded data go caller → BBS,
 * every byte checked, then the BBS answers with a chat message carrying the digest.
 */
@RunWith(AndroidJUnit4::class)
class PeerLanProbe {
    private val args = InstrumentationRegistry.getArguments()
    private val versions = VersionRange(1, 1)

    @Test fun lan() {
        val role = args.getString("role")
        assumeTrue("two-device script only", role != null)
        DatagramSocket(0).use { socket -> if (role == "bbs") bbs(socket) else caller(socket) }
    }

    private fun bbs(socket: DatagramSocket) {
        val candidates = DirectConnection.hostCandidates(socket)
        report("candidates", candidates.joinToString(",") { "${it.address.hostAddress}:${it.port}" })
        val responder = PeerHandshake.Responder(SoftwareIdentity(), versions)
        var answered: Pair<ByteArray, ByteArray>? = null
        var session: Session? = null
        var caller: InetSocketAddress? = null
        val deadline = System.currentTimeMillis() + 120_000
        while (session == null) {
            check(System.currentTimeMillis() < deadline) { "no caller within 2 minutes" }
            val (kind, body, from) = receiveHandshake(socket) ?: continue
            when (kind) {
                1 -> {
                    val reply = answered?.takeIf { it.first.contentEquals(body) }?.second ?: responder.receive(body) ?: continue
                    answered = body to reply
                    sendHandshake(socket, 2, reply, from)
                }
                3 -> when (val outcome = responder.finish(body)) {
                    is HandshakeOutcome.Verified -> { session = outcome.session; caller = from }
                    is HandshakeOutcome.Failed -> error("handshake failed: ${outcome.reason}")
                }
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0
        var firstAt = 0L
        var mismatch = -1
        val connection = DirectConnection(socket, session, System::currentTimeMillis) { channel, message ->
            if (channel == ReliableLink.BULK) {
                if (received == 0) firstAt = System.currentTimeMillis()
                if (mismatch < 0 && !message.contentEquals(expected(received))) mismatch = received
                digest.update(message)
                received++
            }
        }
        connection.addCandidates(listOf(caller!!))
        val end = System.currentTimeMillis() + 180_000
        while (received < COUNT && System.currentTimeMillis() < end && connection.state != DirectConnection.State.DEAD) connection.pump(5)
        val ms = System.currentTimeMillis() - firstAt
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        connection.link.send(ReliableLink.CHAT, "done $hex".toByteArray())
        // Stay long enough for the answer and its acknowledgements to get through.
        val linger = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < linger) connection.pump(5)
        report("result", "received=$received/$COUNT ms=$ms kbps=${if (ms > 0) TOTAL * 8L / ms else 0} " +
            "dropped=${connection.dropped} packets=${connection.link.packetsSent} state=${connection.state} mismatch=$mismatch")
        assertEquals("every message arrived", COUNT, received)
        assertEquals("every byte as sent", -1, mismatch)
    }

    private fun caller(socket: DatagramSocket) {
        val bbs = args.getString("bbs")!!.split(",").map {
            val i = it.lastIndexOf(':')
            InetSocketAddress(InetAddress.getByName(it.substring(0, i)), it.substring(i + 1).toInt())
        }
        val initiator = PeerHandshake.Initiator(SoftwareIdentity(), versions)
        val first = initiator.start()
        var outcome: HandshakeOutcome? = null
        var from: InetSocketAddress? = null
        val deadline = System.currentTimeMillis() + 30_000
        var lastSend = 0L
        while (outcome == null) {
            check(System.currentTimeMillis() < deadline) { "the BBS did not answer within 30 s" }
            if (System.currentTimeMillis() - lastSend >= 250) { lastSend = System.currentTimeMillis(); bbs.forEach { sendHandshake(socket, 1, first, it) } }
            val (kind, body, sender) = receiveHandshake(socket) ?: continue
            if (kind == 2) { outcome = initiator.receive(body); from = sender }
        }
        val verified = outcome as? HandshakeOutcome.Verified ?: error("handshake failed: $outcome")
        // The last handshake message several times: UDP may lose one, and the BBS ignores repeats once finished.
        repeat(5) { sendHandshake(socket, 3, verified.finalMessage!!, from!!); Thread.sleep(40) }

        var answer: String? = null
        val connection = DirectConnection(socket, verified.session, System::currentTimeMillis) { channel, message ->
            if (channel == ReliableLink.CHAT) answer = String(message)
        }
        connection.addCandidates(bbs)
        var queued = 0
        val started = System.currentTimeMillis()
        val end = started + 180_000
        while (answer == null && System.currentTimeMillis() < end && connection.state.let { it != DirectConnection.State.DEAD && it != DirectConnection.State.UNREACHABLE }) {
            connection.pump(5)
            if (connection.state == DirectConnection.State.CONNECTED) {
                while (queued < COUNT && connection.link.send(ReliableLink.BULK, expected(queued))) queued++
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        repeat(COUNT) { digest.update(expected(it)) }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        report("result", "sent=$queued/$COUNT ms=${System.currentTimeMillis() - started} state=${connection.state} " +
            "packets=${connection.link.packetsSent} dropped=${connection.dropped} answer=${answer == "done $hex"}")
        assertTrue("connected directly", connection.remote != null)
        assertEquals("the BBS received exactly what was sent", "done $hex", answer)
    }

    private fun expected(i: Int): ByteArray = Random(SEED + i).nextBytes(ReliableLink.MAX_MESSAGE)

    private fun sendHandshake(socket: DatagramSocket, kind: Int, body: ByteArray, to: InetSocketAddress) {
        val bytes = byteArrayOf(HANDSHAKE, kind.toByte()) + body
        runCatching { socket.send(DatagramPacket(bytes, bytes.size, to)) }
    }

    private fun receiveHandshake(socket: DatagramSocket): Triple<Int, ByteArray, InetSocketAddress>? {
        val buffer = ByteArray(NnHandshake.MAX_MESSAGE + 2)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.soTimeout = 50
        try { socket.receive(packet) } catch (_: SocketTimeoutException) { return null }
        if (packet.length < 3 || buffer[0] != HANDSHAKE) return null
        return Triple(buffer[1].toInt(), buffer.copyOfRange(2, packet.length), packet.socketAddress as InetSocketAddress)
    }

    private fun report(key: String, value: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })

    private companion object {
        const val HANDSHAKE: Byte = 0x48
        const val SEED = 60
        const val COUNT = 128
        const val TOTAL = COUNT.toLong() * ReliableLink.MAX_MESSAGE
    }
}
