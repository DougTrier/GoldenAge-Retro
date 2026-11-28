/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Independent framing expectations; malformed data is rejected without platform access. */
class SecretEnvelopeTest {
    @Test fun canonicalEmptyRecordHasFixedBytes() {
        val actual = SecretEnvelope.encode(ByteArray(12) { it.toByte() }, ByteArray(16) { 0x55 })!!
        assertEquals(38, actual.size)
        assertArrayEquals(byteArrayOf(0x47, 0x52, 0x53, 0x45, 1, 12, 0, 0, 0, 16), actual.copyOf(10))
        val decoded = SecretEnvelope.decode(actual)!!
        assertArrayEquals(ByteArray(12) { it.toByte() }, decoded.iv)
        assertArrayEquals(ByteArray(16) { 0x55 }, decoded.ciphertext)
    }

    @Test fun maximumRoundTripAndOversizeRefusal() {
        val bytes = SecretEnvelope.encode(ByteArray(12), ByteArray(65_536) { 7 })!!
        assertEquals(65_558, bytes.size)
        assertEquals(65_536, SecretEnvelope.decode(bytes)!!.ciphertext.size)
        assertNull(SecretEnvelope.decode(bytes + 0))
        assertNull(SecretEnvelope.encode(ByteArray(12), ByteArray(65_537)))
    }

    @Test fun everyTruncationOfRecordIsRejected() {
        val bytes = SecretEnvelope.encode(ByteArray(12), ByteArray(37))!!
        for (length in 0 until bytes.size) assertNull("length=$length", SecretEnvelope.decode(bytes.copyOf(length)))
    }

    @Test fun unsignedOverflowAndMismatchedLengthsAreRejected() {
        val bytes = SecretEnvelope.encode(ByteArray(12), ByteArray(16))!!
        for (size in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 0, 15, 17, 65_537)) {
            val changed = bytes.copyOf()
            ByteBuffer.wrap(changed).putInt(6, size)
            assertNull("size=$size", SecretEnvelope.decode(changed))
        }
    }

    @Test fun badMagicVersionAndIvLengthAreRejected() {
        val bytes = SecretEnvelope.encode(ByteArray(12), ByteArray(16))!!
        for (index in 0..5) {
            val changed = bytes.copyOf()
            changed[index] = (changed[index].toInt() xor 0x7f).toByte()
            assertNull("index=$index", SecretEnvelope.decode(changed))
        }
    }

    @Test fun shortTagAndWrongIvCannotBeEncoded() {
        assertNull(SecretEnvelope.encode(ByteArray(11), ByteArray(16)))
        assertNull(SecretEnvelope.encode(ByteArray(13), ByteArray(16)))
        assertNull(SecretEnvelope.encode(ByteArray(12), ByteArray(15)))
    }

    @Test fun codecOwnsOutputCopies() {
        val iv = ByteArray(12) { 1 }
        val ciphertext = ByteArray(16) { 2 }
        val encoded = SecretEnvelope.encode(iv, ciphertext)!!
        iv.fill(9)
        ciphertext.fill(9)
        val parsed = SecretEnvelope.decode(encoded)!!
        encoded.fill(9)
        assertArrayEquals(ByteArray(12) { 1 }, parsed.iv)
        assertArrayEquals(ByteArray(16) { 2 }, parsed.ciphertext)
    }

    @Test fun aadMatchesIndependentWireVector() {
        val context = VaultContext(
            UUID(0x0102030405060708L, 0x1112131415161718L),
            UUID(0x2122232425262728L, 0x3132333435363738L),
            UUID(0x4142434445464748L, 0x5152535455565758L),
            0x6162636465666768L, SecretPurpose.RememberedPeer,
        )
        val expected = "47524141010201020304050607081112131415161718" +
            "21222324252627283132333435363738414243444546474851525354555657586162636465666768"
        assertEquals(expected, context.encode().joinToString("") { "%02x".format(it) })
        assertEquals(62, context.encode().size)
    }

    @Test fun nonpositiveRevisionCannotEnterAad() {
        for (revision in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                VaultContext(UUID(0, 1), UUID(0, 2), UUID(0, 3), revision, SecretPurpose.SecretDraft)
            }
        }
    }

    @Test fun reservationsAreUniqueOneShotAndRedacted() {
        val a = KeyReservation.fresh()
        val b = KeyReservation.fresh()
        assertNotEquals(a.key.id, b.key.id)
        assertTrue(a.consume())
        assertFalse(a.consume())
        assertEquals("KeyReservation", a.toString())
        assertEquals("GenerationKey", a.key.toString())
        assertEquals("CryptoSuccess", VaultCryptoResult.Success("synthetic-secret").toString())
    }
}
