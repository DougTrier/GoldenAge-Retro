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

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Baseline 1046 (stress, no happy path): whatever another device sends a BBS or its caller, each decoder answers with a
 * value, null or Malformed. It never throws, whatever the bytes, and never returns more data than it was given.
 */
class BbsDecoderFuzz1046Test {
    private val known = setOf("chat", "post", "hello", "file-offer")

    private fun noThrow(seed: Long, what: String, block: () -> Unit) {
        try { block() } catch (error: Throwable) { fail("seed $seed: $what threw ${error.javaClass.simpleName}: ${error.message}") }
    }

    @Test fun randomBytesNeverThrowFromAnyDecoder() {
        for (seed in 0L until 4_000L) {
            val random = Random(seed)
            val bytes = random.nextBytes(random.nextInt(0, if (seed % 10 == 0L) 70_000 else 600))
            noThrow(seed, "SessionProtocol.decode") { SessionProtocol.decode(bytes, known) }
            noThrow(seed, "Bulk.decode") {
                SessionProtocol.Bulk.decode(bytes)?.let { assertTrue(it.data.size <= SessionProtocol.Bulk.CHUNK) }
            }
            noThrow(seed, "CallFrame.decode") { CallFrame.decode(bytes) }
        }
    }

    @Test fun mutatedJsonMessagesAreDecodedOrMalformedNeverThrown() {
        val valid = SessionProtocol.encode("chat", mapOf("text" to "hello", "n" to 5, "list" to listOf(1, "a", null)))
        val pieces = listOf("{", "}", "[", "]", "\"", "\\", "\\u", "\\ud800", ":", ",", "1e999999", "-", "0x1",
            "99999999999999999999999999", "null", "true", "\u0000", "ÿ", "￿", "[".repeat(200))
        for (seed in 0L until 6_000L) {
            val random = Random(seed)
            val text = String(valid, Charsets.UTF_8).toMutableList()
            repeat(random.nextInt(1, 6)) {
                val at = random.nextInt(text.size + 1)
                when (random.nextInt(3)) {
                    0 -> if (text.isNotEmpty()) text.removeAt(random.nextInt(text.size))
                    1 -> text.addAll(at, pieces.random(random).toList())
                    else -> text.add(at, random.nextInt(32, 0x2FFF).toChar())
                }
            }
            val bytes = text.joinToString("").toByteArray(Charsets.UTF_8)
            noThrow(seed, "SessionProtocol.decode") { SessionProtocol.decode(bytes, known) }
        }
    }

    @Test fun mutatedBinaryFramesAreDecodedOrNullNeverThrown() {
        val frame = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.UPLOAD, "0123456789abcdef", 42, ByteArray(100) { it.toByte() }, 100)
        for (seed in 0L until 4_000L) {
            val random = Random(seed)
            val bytes = frame.copyOf(random.nextInt(0, frame.size + 30))
            repeat(random.nextInt(0, 6)) { if (bytes.isNotEmpty()) bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            noThrow(seed, "Bulk.decode") {
                SessionProtocol.Bulk.decode(bytes)?.let { assertEquals(bytes.size - SessionProtocol.Bulk.HEADER, it.data.size) }
            }
            noThrow(seed, "CallFrame.decode") { CallFrame.decode(bytes) }
        }
    }

    @Test fun hostileShapesHaveTheirNamedOutcome() {
        assertEquals(SessionProtocol.Decoded.Malformed, SessionProtocol.decode(ByteArray(0), known))
        assertEquals(SessionProtocol.Decoded.Malformed, SessionProtocol.decode("[".repeat(10_000).toByteArray(), known))
        assertEquals(SessionProtocol.Decoded.Malformed, SessionProtocol.decode(byteArrayOf(0xC3.toByte(), 0x28), known))
        assertEquals(SessionProtocol.Decoded.Malformed,
            SessionProtocol.decode(SessionProtocol.encodeUnchecked("chat", mapOf("text" to "x".repeat(SessionProtocol.MAX_BYTES))), known))
        assertTrue(SessionProtocol.decode(SessionProtocol.encode("never-heard-of"), known) is SessionProtocol.Decoded.Unknown)
        assertEquals(null, SessionProtocol.Bulk.decode(ByteArray(SessionProtocol.Bulk.HEADER + SessionProtocol.Bulk.CHUNK + 1) { 2 }))
        assertEquals(null, CallFrame.decode(ByteArray(0)))
    }
}
