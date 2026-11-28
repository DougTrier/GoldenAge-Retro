/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.NnHandshake
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The official Noise vectors (cacophony, public domain; test/resources/vectors/cacophony) for Noise_NN_25519_AESGCM_SHA256:
 * every handshake message, the handshake hash and every transport message must match byte for byte. This proves the
 * CipherState, SymmetricState and NN state machine that the product runs over P-256.
 */
class NoiseVectorTest {
    // Json.parse gives every JSON object as a map with String keys.
    @Suppress("UNCHECKED_CAST")
    private val vectors = (Json.parse(resource("vectors/cacophony/cacophony.txt")) as Map<String, Any?>)["vectors"] as List<Map<String, Any?>>

    @Test fun everyNnAesGcmSha256VectorMatches() {
        // X25519 is only here to run the official vectors; Android has it from API 33 (the product uses P-256).
        org.junit.Assume.assumeTrue("this platform has no X25519", runCatching { javax.crypto.KeyAgreement.getInstance("XDH") }.isSuccess)
        val nn = vectors.filter { it["protocol_name"] == "Noise_NN_25519_AESGCM_SHA256" }
        assertTrue("the vectors are present", nn.isNotEmpty())
        nn.forEach(::run)
    }

    // Json.parse gives every JSON object as a map with String keys.
    @Suppress("UNCHECKED_CAST")
    private fun run(v: Map<String, Any?>) {
        val initiator = NnHandshake(X25519TestDh, true, hex(v["init_prologue"] as String),
            X25519TestDh.fromPrivate(hex(v["init_ephemeral"] as String)))
        val responder = NnHandshake(X25519TestDh, false, hex(v["resp_prologue"] as String),
            X25519TestDh.fromPrivate(hex(v["resp_ephemeral"] as String)))
        val messages = v["messages"] as List<Map<String, String>>
        val m0 = messages[0]
        val c0 = initiator.writeMessage1(hex(m0["payload"]!!))
        assertEquals("message 1", m0["ciphertext"], c0.hex())
        assertArrayEquals(hex(m0["payload"]!!), responder.readMessage1(c0))
        val m1 = messages[1]
        val c1 = responder.writeMessage2(hex(m1["payload"]!!))
        assertEquals("message 2", m1["ciphertext"], c1.hex())
        assertArrayEquals(hex(m1["payload"]!!), initiator.readMessage2(c1))
        assertEquals("handshake hash", v["handshake_hash"], initiator.handshakeHash.hex())
        assertEquals(v["handshake_hash"], responder.handshakeHash.hex())
        val (iSend, iRecv) = initiator.split()
        val (rSend, rRecv) = responder.split()
        for (i in 2 until messages.size) {
            val m = messages[i]
            val fromInitiator = i % 2 == 0
            val c = (if (fromInitiator) iSend else rSend).encryptWithAd(ByteArray(0), hex(m["payload"]!!))
            assertEquals("transport message $i", m["ciphertext"], c.hex())
            assertArrayEquals(hex(m["payload"]!!), (if (fromInitiator) rRecv else iRecv).decryptWithAd(ByteArray(0), c))
        }
    }
}
