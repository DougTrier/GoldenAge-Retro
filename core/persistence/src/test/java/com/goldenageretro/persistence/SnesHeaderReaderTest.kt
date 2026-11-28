/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.AutomaticClassification.Evidence
import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DOC-18.03 fixture classes for the SNES reader: valid, truncated, misleading header, unsupported variant. */
class SnesHeaderReaderTest {
    private val kib = 1024L

    /**
     * A prefix holding one internal header. [romBytes] is the data size after any copier header; the
     * prefix is only what the reader is given, never the whole image.
     */
    private fun image(headerAt: Int, mode: Int, sizeCode: Int, copier: Boolean = false, checksum: Int = 0x1234,
        complement: Int = 0xFFFF - 0x1234, chipset: Int = 0): ByteArray {
        val bytes = ByteArray(SnesHeaderReader.REQUIRED_PREFIX_BYTES)
        val at = headerAt + if (copier) 512 else 0
        "TEST GAME".forEachIndexed { index, c -> bytes[at + index] = c.code.toByte() }
        bytes[at + 0x15] = mode.toByte(); bytes[at + 0x16] = chipset.toByte(); bytes[at + 0x17] = sizeCode.toByte()
        bytes[at + 0x1C] = (complement and 0xFF).toByte(); bytes[at + 0x1D] = (complement shr 8).toByte()
        bytes[at + 0x1E] = (checksum and 0xFF).toByte(); bytes[at + 0x1F] = (checksum shr 8).toByte()
        return bytes
    }

    private fun read(prefix: ByteArray, length: Long) = SnesHeaderReader.read(prefix, length)

    @Test
    fun `lorom, hirom and fast variants validate and resolve`() {
        for ((at, mode, size) in listOf(Triple(0x7FC0, 0x20, 8), Triple(0x7FC0, 0x30, 8), Triple(0xFFC0, 0x21, 9), Triple(0xFFC0, 0x31, 9))) {
            val length = 1024L shl size
            val result = read(image(at, mode, size), length)
            assertEquals("mode $mode", Status.Validated, result.status)
            assertEquals(listOf("super-nintendo"), result.platformIds)
        }
        val decision = AutomaticClassification.classify(Evidence("pretends.gba", validated = listOf(read(image(0x7FC0, 0x20, 8), 256 * kib))))
        assertEquals("super-nintendo", decision.selectedPlatformId)
    }

    @Test
    fun `a copier header is recognised only by the documented length rule`() {
        assertEquals(Status.Validated, read(image(0x7FC0, 0x20, 8, copier = true), 256 * kib + 512).status)
        // The same bytes without the length rule are looked for 512 bytes too early and not found.
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8, copier = true), 256 * kib).status)
    }

    @Test
    fun `declared size must be the smallest power of two holding the data, worked by hand`() {
        // Code 12 declares 1024 << 12 = 4 MiB. A 3 MiB image fits (over 2 MiB, at most 4 MiB); 2 MiB does not.
        assertEquals(Status.Validated, read(image(0xFFC0, 0x21, 12), 3 * 1024 * kib).status)
        assertEquals(Status.InvalidStructure, read(image(0xFFC0, 0x21, 12), 2 * 1024 * kib).status)
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8), 1024 * kib).status)
    }

    @Test
    fun `truncated images and prefixes find no header`() {
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8), 16 * kib).status)
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8).copyOf(0x7FC0), 256 * kib).status)
        assertEquals(Status.InvalidStructure, read(ByteArray(0), 256 * kib).status)
    }

    @Test
    fun `an inconsistent checksum pair, zeros or an odd length are not a header`() {
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8, complement = 0x0000), 256 * kib).status)
        assertEquals(Status.InvalidStructure, read(ByteArray(SnesHeaderReader.REQUIRED_PREFIX_BYTES), 256 * kib).status)
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x20, 8), 256 * kib + 100).status)
        // A HiROM mode byte at the LoROM location is a mismatch, not a header of another kind.
        assertEquals(Status.UnsupportedVersion, read(image(0x7FC0, 0x21, 8), 256 * kib).status)
    }

    @Test
    fun `coprocessor and exhirom modes and out-of-range size codes are unsupported, not guessed`() {
        for (mode in listOf(0x22, 0x23, 0x25, 0x35)) {
            val result = read(image(0x7FC0, mode, 8), 256 * kib)
            assertEquals("mode $mode", Status.UnsupportedVersion, result.status); assertTrue(result.platformIds.isEmpty())
        }
        assertEquals(Status.UnsupportedVersion, read(image(0x7FC0, 0x20, 14), 256 * kib).status)
    }

    /** Version 2 (INV-170): the documented SA-1 and S-DD1 carts found on the Flip 2, both speeds, at the LoROM location. */
    @Test
    fun `sa-1 and s-dd1 carts validate when the chipset agrees with the map mode`() {
        for ((mode, chipset) in listOf(0x23 to 0x35, 0x33 to 0x34, 0x22 to 0x43, 0x32 to 0x43)) {
            val result = read(image(0x7FC0, mode, 12, chipset = chipset), 4 * 1024 * kib)
            assertEquals("mode $mode chipset $chipset", Status.Validated, result.status)
            assertEquals(listOf("super-nintendo"), result.platformIds)
        }
        assertEquals(Status.Validated, read(image(0x7FC0, 0x23, 10, copier = true, chipset = 0x35), 1024 * kib + 512).status)
    }

    @Test
    fun `a coprocessor mode is refused when its chipset disagrees, at the hirom location, or with a wrong size`() {
        // No chipset, the other coprocessor's chipset, and an unrelated one.
        for ((mode, chipset) in listOf(0x23 to 0x00, 0x23 to 0x43, 0x32 to 0x35, 0x32 to 0x00, 0x22 to 0x15)) {
            assertEquals("mode $mode chipset $chipset", Status.UnsupportedVersion, read(image(0x7FC0, mode, 10, chipset = chipset), 1024 * kib).status)
        }
        assertEquals(Status.UnsupportedVersion, read(image(0xFFC0, 0x23, 10, chipset = 0x35), 1024 * kib).status)
        assertEquals(Status.InvalidStructure, read(image(0x7FC0, 0x23, 10, chipset = 0x35), 2560 * kib).status)
        // ExHiROM and SPC7110 stay refused even with a coprocessor chipset.
        for (mode in listOf(0x25, 0x35, 0x2A, 0x3A)) {
            assertEquals("mode $mode", Status.UnsupportedVersion, read(image(0x7FC0, mode, 10, chipset = 0xF5), 1024 * kib).status)
        }
    }
}
