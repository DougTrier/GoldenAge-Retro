/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-664 (baseline 1063): the encoder against ISO/IEC 18004's published values (Thonky's QR Code Tutorial). */
class QrCodeTest {
    /** Thonky, "Error Correction Coding": HELLO WORLD as 1-M, its ten error correction codewords. */
    @Test fun reedSolomonMatchesThePublishedExample() {
        val data = intArrayOf(32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17)
        assertArrayEquals(intArrayOf(196, 35, 39, 119, 235, 215, 231, 226, 93, 23), QrCode.remainder(data, QrCode.generator(10)))
    }

    /** Thonky, "Format and Version String Tables": level M, masks 0 to 7; and version 7's string. */
    @Test fun formatAndVersionBitsMatchThePublishedTables() {
        val published = listOf("101010000010010", "101000100100101", "101111001111100", "101101101001011",
            "100010111111001", "100000011001110", "100111110010111", "100101010100000")
        assertEquals(published, (0 until 8).map { Integer.toBinaryString(QrCode.formatBits(it)).padStart(15, '0') })
        assertEquals("000111110010010100", Integer.toBinaryString(QrCode.versionBits(7)).padStart(18, '0'))
    }

    /** Byte-mode capacity at level M, versions 1 to 10; one byte more needs the next version, past 213 none fits. */
    @Test fun eachVersionHoldsItsPublishedCapacity() {
        val capacity = listOf(14, 26, 42, 62, 84, 106, 122, 152, 180, 213)
        capacity.forEachIndexed { i, bytes ->
            assertEquals("$bytes bytes", i + 1, QrCode.encode("a".repeat(bytes))!!.version)
            if (i < 9) assertEquals("${bytes + 1} bytes", i + 2, QrCode.encode("a".repeat(bytes + 1))!!.version)
        }
        assertNull(QrCode.encode("a".repeat(214)))
    }

    /** The finder patterns, timing patterns and dark module a reader looks for first. */
    @Test fun aSymbolHasItsFixedPatterns() {
        val qr = QrCode.encode("http://192.168.1.23:41234/c/123456")!!
        val n = qr.size
        for ((cx, cy) in listOf(3 to 3, n - 4 to 3, 3 to n - 4)) {
            for (d in -3..3) {
                assertTrue(qr[cx + d, cy - 3]); assertTrue(qr[cx + d, cy + 3])
                assertTrue(qr[cx - 3, cy + d]); assertTrue(qr[cx + 3, cy + d])
            }
            for (d in -1..1) for (e in -1..1) assertTrue(qr[cx + d, cy + e])
        }
        for (i in 8 until n - 8) { assertEquals(i % 2 == 0, qr[i, 6]); assertEquals(i % 2 == 0, qr[6, i]) }
        assertTrue("dark module", qr[8, n - 8])
    }

    /** Pascal-QRCode #1: both copies of the format bits name the mask actually applied. */
    @Test fun bothFormatCopiesNameTheChosenMask() {
        for (text in listOf("A", "http://10.0.0.5:5000/c/000000", "x".repeat(150))) {
            val qr = QrCode.encode(text)!!
            val n = qr.size
            val bits = QrCode.formatBits(qr.mask)
            fun bit(i: Int) = (bits ushr i) and 1 != 0
            val first = (0..5).map { qr[8, it] } + listOf(qr[8, 7], qr[8, 8], qr[7, 8]) + (9 until 15).map { qr[14 - it, 8] }
            val second = (0 until 8).map { qr[n - 1 - it, 8] } + (8 until 15).map { qr[8, n - 15 + it] }
            assertEquals(text, (0 until 15).map(::bit), first)
            assertEquals(text, (0 until 15).map(::bit), second)
        }
    }
}
