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
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read-only parser and actual admitted receive witnesses (baseline703). */
class ReliableLinkInspectionTest {
    private fun data(channel: Int = ReliableLink.CHAT, offset: Int = 0, total: Int = 1,
                     bytes: ByteArray = byteArrayOf(1)) = ByteBuffer.allocate(42 + bytes.size)
        .put(1).putLong(0).putLong(-1).putLong(0).put(channel.toByte()).putLong(0).putInt(offset).putInt(total).put(bytes).array()
    private fun ack() = ByteBuffer.allocate(25).put(2).putLong(-1).putLong(-1).putLong(0).array()
    private fun ping() = ByteBuffer.allocate(25).put(3).putLong(0).putLong(-1).putLong(0).array()

    @Test fun onlyAnAdmittedReceiveCanSetThePeerWitness() {
        var now = 10L
        val link = ReliableLink({ now }, {}, { _, _ -> }, admitChannel = { it == ReliableLink.CHAT },
            controlledOutput = { _, _ -> true })
        assertFalse(link.hasAuthenticatedReceive)
        link.send(ReliableLink.CHAT, byteArrayOf(1))
        assertFalse("local send is not received proof", link.hasAuthenticatedReceive)
        link.receive(byteArrayOf(1))
        assertFalse("malformed is not received proof", link.hasAuthenticatedReceive)
        link.receive(data(ReliableLink.BULK))
        assertFalse("denied channel is not received proof", link.hasAuthenticatedReceive)
        now = 20
        link.receive(ack())
        assertTrue(link.hasAuthenticatedReceive)
        assertEquals(20L, link.lastAuthenticatedAt)
    }

    @Test fun expiredControlledInputDoesNotInventAReceiveWitness() {
        var now = 0L
        val link = ReliableLink({ now }, {}, { _, _ -> }, controlledOutput = { _, _ -> true })
        now = 30_001
        link.receive(ack())
        assertTrue(link.dead)
        assertFalse(link.hasAuthenticatedReceive)
        assertEquals(0L, link.lastAuthenticatedAt)
    }

    @Test fun viewsExposeTheExistingDataAckAndPingParserFacts() {
        val packet = data(ReliableLink.BULK, total = ReliableLink.CHUNK + 5, bytes = ByteArray(ReliableLink.CHUNK))
        val view = checkNotNull(ReliableLink.inspect(packet))
        assertEquals(ReliableLink.PacketKind.DATA, view.kind)
        assertEquals(ReliableLink.BULK, view.channel)
        assertEquals(0L, view.message)
        assertEquals(0, view.offset)
        assertEquals(ReliableLink.CHUNK + 5, view.total)
        assertEquals(ReliableLink.PacketKind.ACK, ReliableLink.inspect(ack())!!.kind)
        assertNull(ReliableLink.inspect(ack())!!.channel)
        assertEquals(ReliableLink.PacketKind.PING, ReliableLink.inspect(ping())!!.kind)
    }

    @Test fun inspectionRejectsTheSameMalformedPacketShapes() {
        assertNull(ReliableLink.inspect(data(2)))
        assertNull(ReliableLink.inspect(data(offset = 1, total = 2)))
        assertNull(ReliableLink.inspect(data(total = ReliableLink.MAX_MESSAGE + 1, bytes = ByteArray(ReliableLink.CHUNK))))
        assertNull(ReliableLink.inspect(data(bytes = byteArrayOf())))
        assertNull(ReliableLink.inspect(ack() + 0))
        assertNull(ReliableLink.inspect(ping().copyOf(24)))
        assertNull(ReliableLink.inspect(byteArrayOf()))
    }

    @Test fun inspectionDoesNotMutateOrAuthenticateALinkAndViewsOwnNoPayloadArray() {
        var delivered = 0
        val link = ReliableLink({ 0 }, {}, { _, _ -> delivered++ })
        val packet = data()
        val view = checkNotNull(ReliableLink.inspect(packet))
        packet[25] = 2
        assertNull(ReliableLink.inspect(packet))
        assertEquals(ReliableLink.CHAT, view.channel)
        assertEquals(1, view.total)
        assertFalse(link.hasAuthenticatedReceive)
        assertEquals(0L, link.bufferedReceiveBytes)
        assertEquals(0L, link.packetsSent)
        assertEquals(0, delivered)
    }
}
