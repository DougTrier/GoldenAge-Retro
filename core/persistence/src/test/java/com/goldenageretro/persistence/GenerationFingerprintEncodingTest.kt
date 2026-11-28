/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The historical fingerprint value framing (baseline 138; INV-36–41/89/90/166): each value is a four-byte big-endian
 * length (-1 for NULL) followed by its UTF-8 bytes, refused past its byte bound before any of it is digested. Every
 * expected byte sequence is written out here and hashed by an independent MessageDigest.
 */
class GenerationFingerprintEncodingTest {
    private fun sha() = MessageDigest.getInstance("SHA-256")

    /** The digest of exactly [bytes]. */
    private fun expected(vararg bytes: Int): ByteArray =
        sha().apply { update(ByteArray(bytes.size) { bytes[it].toByte() }) }.digest()

    /** The digest after encoding [values] in order with the default bound. */
    private fun encoded(vararg values: String?): ByteArray = sha().also { digest ->
        values.forEach { GenerationFingerprintEncoding.text(digest, it) }
    }.digest()

    private fun string(vararg codePoints: Int): String =
        codePoints.joinToString("") { String(Character.toChars(it)) }

    @Test fun `NULL is the length -1 and no payload`() {
        assertArrayEquals(expected(0xff, 0xff, 0xff, 0xff), encoded(null))
    }

    @Test fun `an empty value is a zero length and no payload`() {
        assertArrayEquals(expected(0, 0, 0, 0), encoded(""))
        assertFalse(expected(0, 0, 0, 0).contentEquals(encoded(null)))
    }

    @Test fun `non-ASCII text is its exact UTF-8 bytes after their count`() {
        val text = string(0xe9, 0x2713)
        assertArrayEquals(expected(0, 0, 0, 5, 0xc3, 0xa9, 0xe2, 0x9c, 0x93), encoded(text))
    }

    @Test fun `an embedded NUL keeps every byte after it`() {
        val nul = Char(0)
        assertArrayEquals(expected(0, 0, 0, 3, 0x61, 0x00, 0x62), encoded("a${nul}b"))
        assertFalse(encoded("a${nul}b").contentEquals(encoded("a${nul}c")))
        assertFalse(encoded("a${nul}b").contentEquals(encoded("a")))
    }

    @Test fun `exactly the default 16 KiB is accepted`() {
        val bytes = IntArray(4 + 16 * 1024) { if (it < 4) intArrayOf(0, 0, 0x40, 0)[it] else 0x78 }
        assertArrayEquals(expected(*bytes), encoded("x".repeat(16 * 1024)))
    }

    @Test fun `one byte past the default 16 KiB is refused with nothing digested`() {
        val digest = sha()
        val failure = runCatching { GenerationFingerprintEncoding.text(digest, "x".repeat(16 * 1024 + 1)) }
            .exceptionOrNull()
        assertTrue("$failure", failure is DatabaseRecoveryRequired)
        assertEquals("Unbounded field in migration source", failure?.message)
        assertArrayEquals("nothing of it was digested", expected(), digest.digest())
    }

    @Test fun `an explicit bound counts UTF-8 bytes and refuses one more without a partial update`() {
        val two = string(0xe9, 0xe9)
        val digest = sha()
        GenerationFingerprintEncoding.text(digest, two, limit = 4)
        val failure = runCatching { GenerationFingerprintEncoding.text(digest, two + "x", limit = 4) }.exceptionOrNull()
        assertTrue("$failure", failure is DatabaseRecoveryRequired)
        assertEquals("Unbounded field in migration source", failure?.message)
        assertArrayEquals("only the accepted value", expected(0, 0, 0, 4, 0xc3, 0xa9, 0xc3, 0xa9), digest.digest())
    }

    @Test fun `values follow one another in order, each framed, so splits never collide`() {
        assertArrayEquals(expected(0, 0, 0, 2, 0x61, 0x62, 0, 0, 0, 1, 0x63), encoded("ab", "c"))
        assertFalse(encoded("ab", "c").contentEquals(encoded("a", "bc")))
        assertFalse(encoded("ab", "c").contentEquals(encoded("c", "ab")))
        assertFalse(encoded("", null).contentEquals(encoded(null, "")))
    }
}
