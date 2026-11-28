/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.peer.net.Stun
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The STUN parser against RFC 5769's test vectors and hostile input, and one live query (IMPLEMENTATION-BASELINE-60). */
class StunTest {
    private val txn = hex("b7e7a701bc34d686fa87dfae")

    // RFC 5769 §2.2 and §2.3, byte for byte.
    private val ipv4 = hex("0101003c2112a442b7e7a701bc34d686fa87dfae8022000b7465737420766563746f7220" +
        "002000080001a147e112a643000800142b91f599fd9e90c38c7489f92af9ba53f06be7d780280004c07d4c96")
    private val ipv6 = hex("010100482112a442b7e7a701bc34d686fa87dfae8022000b7465737420766563746f7220" +
        "002000140002a1470113a9faa5d3f179bc25f4b5bed2b9d900080014a382954e4be67bf11784c97c8292c275bfe3ed4180280004c8fb0b4c")

    @Test fun rfc5769Ipv4() {
        assertEquals(InetSocketAddress(InetAddress.getByName("192.0.2.1"), 32853), Stun.mappedAddress(ipv4, txn))
    }

    @Test fun rfc5769Ipv6() {
        assertEquals(InetSocketAddress(InetAddress.getByName("2001:db8:1234:5678:11:2233:4455:6677"), 32853), Stun.mappedAddress(ipv6, txn))
    }

    @Test fun aWrongFingerprintTransactionOrLengthIsRefused() {
        assertNull("fingerprint", Stun.mappedAddress(ipv4.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }, txn))
        assertNull("another transaction", Stun.mappedAddress(ipv4, hex("000000000000000000000000")))
        assertNull("length field", Stun.mappedAddress(ipv4.copyOf().also { it[3] = 0x40 }, txn))
        assertNull("truncated", Stun.mappedAddress(ipv4.copyOf(ipv4.size - 4), txn))
        assertNull("an attribute longer than the message", Stun.mappedAddress(ipv4.copyOf().also { it[22] = 0x7f }, txn))
        assertNull("a request is not a response", Stun.mappedAddress(Stun.request(txn), txn))
        // Without a FINGERPRINT the length field is the only check on the framing (found by forced red 2026-09-28).
        val plain = response(txn, "10.0.0.1", 1111)
        assertEquals(InetSocketAddress(InetAddress.getByName("10.0.0.1"), 1111), Stun.mappedAddress(plain, txn))
        assertNull("length longer than the message", Stun.mappedAddress(plain.copyOf().also { it[3] = 16 }, txn))
        assertNull("length shorter than the message", Stun.mappedAddress(plain.copyOf().also { it[3] = 8 }, txn))
        assertNull("length not a multiple of 4", Stun.mappedAddress(plain.copyOf().also { it[3] = 11 }, txn))
    }

    @Test fun randomBytesNeverCrashTheParser() {
        val r = Random(5)
        repeat(20_000) {
            val junk = ByteArray(r.nextInt(0, 600)).also(r::nextBytes)
            if (junk.size >= 8 && r.nextBoolean()) { junk[0] = 1; junk[1] = 1; junk[4] = 0x21; junk[5] = 0x12; junk[6] = 0xa4.toByte(); junk[7] = 0x42 }
            Stun.mappedAddress(junk, txn)
        }
    }

    /** An answer for our transaction from anyone but the server we asked is ignored, even when it arrives first. */
    @Test fun onlyTheServerAskedIsBelieved() {
        val loopback = InetAddress.getLoopbackAddress()
        DatagramSocket(0, loopback).use { server ->
            DatagramSocket(0, loopback).use { impostor ->
                // A test thread must never throw: on Android an uncaught exception kills the whole test process.
                Thread {
                    runCatching {
                        val buf = ByteArray(600)
                        val p = DatagramPacket(buf, buf.size)
                        server.receive(p)
                        val txn = buf.copyOfRange(8, 20)
                        impostor.send(DatagramPacket(response(txn, "10.6.6.6", 6666), 32, p.socketAddress))
                        Thread.sleep(100)
                        server.send(DatagramPacket(response(txn, "10.0.0.1", 1111), 32, p.socketAddress))
                    }
                }.apply { isDaemon = true; start() }
                DatagramSocket(0, loopback).use { client ->
                    val mapped = DirectConnection.reflexiveCandidate(client, InetSocketAddress(loopback, server.localPort), 3_000)
                    assertEquals(InetSocketAddress(InetAddress.getByName("10.0.0.1"), 1111), mapped)
                }
            }
        }
    }

    /** A Binding success response carrying one XOR-MAPPED-ADDRESS for an IPv4 [ip]:[port]. */
    private fun response(txn: ByteArray, ip: String, port: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(Stun.MAGIC).put(txn)
        b.putShort(0x0020).putShort(8).put(0).put(1).putShort((port xor (Stun.MAGIC ushr 16)).toShort())
        b.putInt(java.nio.ByteBuffer.wrap(InetAddress.getByName(ip).address).int xor Stun.MAGIC)
        return b.array()
    }

    /** One real question to a public STUN server, over the same kind of socket the product uses. */
    @Test fun aPublicStunServerAnswers() {
        val server = runCatching { InetSocketAddress(InetAddress.getByName("stun.l.google.com"), 19302) }.getOrNull()
        assumeTrue("no network to resolve the STUN server", server != null && !server.isUnresolved)
        DatagramSocket().use { socket ->
            val mapped = DirectConnection.reflexiveCandidate(socket, server!!, 5_000)
            assertTrue("the server told us our public address", mapped != null && mapped.port > 0)
        }
    }
}
