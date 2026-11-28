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

/** DOC-18.03 fixture classes for the iNES reader: valid, truncated, misleading header, unsupported variant. */
class NesHeaderReaderTest {

    private fun header(prg: Int = 2, chr: Int = 1, flags6: Int = 0, flags7: Int = 0, byte9: Int = 0,
        signature: ByteArray = byteArrayOf(0x4E, 0x45, 0x53, 0x1A)): ByteArray {
        val bytes = ByteArray(NesHeaderReader.REQUIRED_PREFIX_BYTES)
        signature.copyInto(bytes)
        bytes[4] = prg.toByte(); bytes[5] = chr.toByte(); bytes[6] = flags6.toByte(); bytes[7] = flags7.toByte(); bytes[9] = byte9.toByte()
        return bytes
    }

    private fun read(prefix: ByteArray, length: Long) = NesHeaderReader.read(prefix, length)

    // --- Valid ----------------------------------------------------------------------------

    @Test
    fun `the length arithmetic matches a value worked out by hand, not by running it`() {
        // 16-byte header + 2 x 16 KiB PRG + 1 x 8 KiB CHR = 16 + 32768 + 8192 = 40976, the size of a
        // standard NROM-256 dump. With the 512-byte trainer it is 41488. Any other length is refused.
        val result = read(header(), 40976)
        assertEquals(Status.Validated, result.status)
        assertEquals(listOf("nes"), result.platformIds)
        assertEquals(NesHeaderReader.READER_ID, result.readerId)
        assertEquals(Status.Validated, read(header(flags6 = 0x04), 41488).status)
        assertEquals(Status.InvalidStructure, read(header(flags6 = 0x04), 40976).status)
    }

    @Test
    fun `chr ram boards and mapper bits do not affect the platform`() {
        assertEquals(Status.Validated, read(header(prg = 8, chr = 0), 16L + 8 * 16384).status)
        // Mapper nybbles and mirroring/battery bits describe the board only.
        assertEquals(Status.Validated, read(header(flags6 = 0xF3, flags7 = 0xF0), 40976).status)
    }

    @Test
    fun `an unextended nes 2 point 0 header validates`() {
        assertEquals(Status.Validated, read(header(flags7 = 0x08), 40976).status)
    }

    @Test
    fun `validated evidence lets a nes cartridge resolve, and a misleading name cannot beat it`() {
        val evidence = read(header(), 40976)
        for (name in listOf("game.nes", "pretends.gb")) {
            val decision = AutomaticClassification.classify(Evidence(name, validated = listOf(evidence)))
            assertEquals(name, ClassificationProposalOutcome.Resolved, decision.outcome)
            assertEquals(name, "nes", decision.selectedPlatformId)
        }
    }

    // --- Truncated ------------------------------------------------------------------------

    @Test
    fun `a prefix shorter than the header is invalid structure`() {
        for (size in listOf(0, 3, 15)) {
            val result = read(header().copyOf(size), 40976)
            assertEquals("size $size", Status.InvalidStructure, result.status)
            assertTrue(result.platformIds.isEmpty())
        }
    }

    @Test
    fun `a truncated or padded file is refused by its length`() {
        for (length in listOf(16L, 40975L, 40977L, 40976L + 128)) {
            assertEquals("length $length", Status.InvalidStructure, read(header(), length).status)
        }
    }

    // --- Misleading header ---------------------------------------------------------------------

    @Test
    fun `a wrong signature is not a nes cartridge`() {
        for (signature in listOf(byteArrayOf(0x4E, 0x45, 0x53, 0x00), byteArrayOf(0x6E, 0x65, 0x73, 0x1A),
            byteArrayOf(0x46, 0x44, 0x53, 0x1A), ByteArray(4))) {
            assertEquals(Status.InvalidStructure, read(header(signature = signature), 40976).status)
        }
    }

    @Test
    fun `a header transplanted onto a file of another size is refused`() {
        assertEquals(Status.InvalidStructure, read(header(prg = 1, chr = 1), 40976).status)
    }

    // --- Unsupported variant ----------------------------------------------------------------------

    @Test
    fun `arcade flags, nes 2 point 0 size extensions and zero prg are unsupported, not guessed`() {
        assertEquals(Status.UnsupportedVersion, read(header(flags7 = 0x01), 40976).status)
        assertEquals(Status.UnsupportedVersion, read(header(flags7 = 0x02), 40976 + 8192 + 32).status)
        assertEquals(Status.UnsupportedVersion, read(header(flags7 = 0x08, byte9 = 0x01), 40976).status)
        assertEquals(Status.UnsupportedVersion, read(header(prg = 0), 16L + 8192).status)
        for (flags7 in listOf(0x01, 0x02)) assertTrue(read(header(flags7 = flags7), 40976).platformIds.isEmpty())
    }

    @Test
    fun `archaic garbage in the flags does not stop an otherwise consistent header`() {
        // Bits 3-2 of flags 7 = 1 is not NES 2.0; sizes still come only from bytes 4 and 5.
        assertEquals(Status.Validated, read(header(flags7 = 0x04), 40976).status)
    }
}
