/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.Candidates
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The addresses an approved friend may try (IMPLEMENTATION-BASELINE-66; INV-256). */
class CandidatesTest {
    @Test fun candidateListsAreStrictAndBounded() {
        val a = InetSocketAddress(InetAddress.getByName("192.168.1.20"), 5000)
        val enc = Candidates.encode(listOf(a))
        assertEquals(listOf(a), Candidates.decode(enc))
        assertEquals("trailing byte", null, Candidates.decode(enc + 0))
        assertEquals("truncated", null, Candidates.decode(enc.copyOf(enc.size - 1)))
        assertEquals("unknown family", null, Candidates.decode(byteArrayOf(1, 5) + ByteArray(6)))
        val nineValid = byteArrayOf(9) + (1..9).map { byteArrayOf(4, 10, 0, 0, it.toByte(), 0x13, 0x88.toByte()) }.reduce(ByteArray::plus)
        assertEquals("more than eight, each one valid", null, Candidates.decode(nineValid))
        try { Candidates.encode(List(9) { a }); throw AssertionError("encoded nine") } catch (_: IllegalArgumentException) { }
        val r = Random(66)
        repeat(20_000) { Candidates.decode(ByteArray(r.nextInt(0, 80)).also(r::nextBytes)) }
    }

    /** Never a traffic cannon, never this device's own services (RFC 7675's lesson). */
    @Test fun unusableAddressesAreNeverTried() {
        fun ok(host: String, port: Int = 5000, loop: Boolean = false) = Candidates.usable(InetAddress.getByName(host), port, loop)
        assertTrue(ok("192.168.1.20")); assertTrue(ok("8.8.8.8")); assertTrue(ok("2001:db8::1"))
        assertTrue("unspecified", !ok("0.0.0.0")); assertTrue("unspecified v6", !ok("::"))
        assertTrue("multicast", !ok("224.0.0.251")); assertTrue("multicast v6", !ok("ff02::1"))
        assertTrue("broadcast", !ok("255.255.255.255")); assertTrue("LAN broadcast", !ok("192.168.1.255"))
        assertTrue("this device", !ok("127.0.0.1")); assertTrue("this device v6", !ok("::1"))
        assertTrue("loopback only when a test allows it", ok("127.0.0.1", loop = true))
        assertTrue("link-local v6", !ok("fe80::1"))
        assertTrue("port 0", !ok("192.168.1.20", 0))
        val listed = Candidates.decode(Candidates.encode(listOf(
            InetSocketAddress(InetAddress.getByName("255.255.255.255"), 9), InetSocketAddress(InetAddress.getByName("10.0.0.5"), 7000))))
        assertEquals("unusable ones dropped, the rest kept", listOf(InetSocketAddress(InetAddress.getByName("10.0.0.5"), 7000)), listed)
    }
}
