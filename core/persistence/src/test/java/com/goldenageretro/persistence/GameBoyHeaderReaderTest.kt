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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The four fixture classes DOC-18.03 requires of any implemented reader: valid, truncated,
 * misleading-header and unsupported-version.
 *
 * Fixtures are built here rather than shipped as files. The header is entirely arithmetic, so a
 * constructed one is the real thing, and building it means each test states exactly which byte it
 * is varying — a checked-in binary would hide that.
 */
class GameBoyHeaderReaderTest {

    /** A cartridge whose header is internally consistent, with the checksum computed, not copied. */
    private fun cartridge(
        colourFlag: Int = 0x00,
        cartridgeType: Int = 0x00,
        romSizeCode: Int = 0x00,
        ramSizeCode: Int = 0x00,
        title: String = "TESTROM",
    ): ByteArray {
        val prefix = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
        for ((index, character) in title.withIndex()) prefix[0x134 + index] = character.code.toByte()
        prefix[0x143] = colourFlag.toByte()
        prefix[0x147] = cartridgeType.toByte()
        prefix[0x148] = romSizeCode.toByte()
        prefix[0x149] = ramSizeCode.toByte()
        prefix[0x14D] = GameBoyHeaderReader.headerChecksum(prefix).toByte()
        return prefix
    }

    private fun lengthFor(romSizeCode: Int) = 32L * 1024L shl romSizeCode

    private fun read(prefix: ByteArray, length: Long = lengthFor(0)) =
        GameBoyHeaderReader.read(prefix, length)

    // --- Valid ----------------------------------------------------------------------------

    @Test
    fun `a consistent header validates and names the original machine`() {
        val result = read(cartridge())
        assertEquals(Status.Validated, result.status)
        assertEquals(listOf("gameboy"), result.platformIds)
        assertEquals(GameBoyHeaderReader.READER_ID, result.readerId)
        assertEquals(GameBoyHeaderReader.READER_VERSION, result.readerVersion)
    }

    @Test
    fun `a colour-only cartridge narrows to one platform`() {
        val result = read(cartridge(colourFlag = 0xC0))
        assertEquals(Status.Validated, result.status)
        assertEquals(listOf("gameboy-color"), result.platformIds)
    }

    @Test
    fun `a colour-enhanced cartridge reports both machines because it runs on both`() {
        // The honest answer, and the classifier then leaves it at Needs platform rather than
        // picking the newer machine. A reader that narrowed here would be guessing.
        val result = read(cartridge(colourFlag = 0x80))
        assertEquals(Status.Validated, result.status)
        assertEquals(listOf("gameboy", "gameboy-color"), result.platformIds)

        val decision = AutomaticClassification.classify(
            Evidence("game.gb", validated = listOf(result)))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
        assertNull(decision.selectedPlatformId)
    }

    @Test
    fun `larger declared sizes validate when the file length agrees`() {
        for (code in 0x00..0x08) {
            val result = read(cartridge(romSizeCode = code), lengthFor(code))
            assertEquals("rom size code $code", Status.Validated, result.status)
        }
    }

    // --- Truncated ------------------------------------------------------------------------

    @Test
    fun `a file shorter than the header is invalid structure, not a verdict about the game`() {
        for (size in listOf(0, 1, 0x100, GameBoyHeaderReader.REQUIRED_PREFIX_BYTES - 1)) {
            val result = read(cartridge().copyOf(size))
            assertEquals("size $size", Status.InvalidStructure, result.status)
            assertTrue(result.platformIds.isEmpty())
        }
    }

    // --- Misleading header ------------------------------------------------------------------

    @Test
    fun `a header whose checksum does not match its own bytes is refused`() {
        // The check that makes this evidence rather than pattern-matching: the title changes and
        // the stale checksum no longer describes the header.
        val tampered = cartridge()
        tampered[0x134] = 'X'.code.toByte()
        assertEquals(Status.InvalidStructure, read(tampered).status)
    }

    @Test
    fun `a valid header on a file of the wrong size is refused`() {
        // A header transplanted onto another file. The declared ROM size and the real length
        // disagree, and nothing about the header itself would reveal that.
        val result = read(cartridge(romSizeCode = 0x02), lengthFor(0x05))
        assertEquals(Status.InvalidStructure, result.status)
    }

    @Test
    fun `arbitrary bytes do not pass as a cartridge`() {
        // Two shapes a scanner really meets: an empty region and a text file.
        assertEquals(Status.InvalidStructure,
            read(ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)).status)
        val text = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES) { 'A'.code.toByte() }
        assertEquals(Status.InvalidStructure, read(text).status)
    }

    // --- Unsupported version -----------------------------------------------------------------

    @Test
    fun `an unassigned cartridge type is unsupported rather than guessed at`() {
        // 0x04 and 0x07 sit inside otherwise-contiguous runs of assigned codes, which is exactly
        // where a range-based table is tempted to swallow them.
        for (type in listOf(0x04, 0x07, 0x0A, 0x0E, 0x14, 0x18, 0x21, 0x40, 0xFB)) {
            assertEquals("type $type", Status.UnsupportedVersion,
                read(cartridge(cartridgeType = type)).status)
        }
    }

    @Test
    fun `every assigned cartridge type validates`() {
        // The complementary list, transcribed from the pinned reference rather than the ranges,
        // so a range edit that drops an assigned code fails here.
        val assigned = listOf(0x00, 0x01, 0x02, 0x03, 0x05, 0x06, 0x08, 0x09, 0x0B, 0x0C, 0x0D,
            0x0F, 0x10, 0x11, 0x12, 0x13, 0x19, 0x1A, 0x1B, 0x1C, 0x1D, 0x1E, 0x20, 0x22,
            0xFC, 0xFD, 0xFE, 0xFF)
        for (type in assigned) {
            assertEquals("type $type", Status.Validated, read(cartridge(cartridgeType = type)).status)
        }
        for (type in 0x00..0xFF) {
            if (type !in assigned) {
                assertEquals("type $type", Status.UnsupportedVersion,
                    read(cartridge(cartridgeType = type)).status)
            }
        }
    }

    @Test
    fun `an undocumented colour flag with bit 7 set is unsupported, not the original machine`() {
        for (flag in listOf(0x81, 0x84, 0x88, 0xC8, 0xFF)) {
            val result = read(cartridge(colourFlag = flag))
            assertEquals("flag $flag", Status.UnsupportedVersion, result.status)
            assertTrue(result.platformIds.isEmpty())
        }
    }

    @Test
    fun `an unofficial rom size code is unsupported`() {
        for (code in listOf(0x09, 0x52, 0x53, 0x54, 0xFF)) {
            assertEquals("code $code", Status.UnsupportedVersion,
                read(cartridge(romSizeCode = code)).status)
        }
    }

    @Test
    fun `an unknown ram size code is unsupported`() {
        for (code in listOf(0x06, 0x10, 0xFF)) {
            assertEquals("code $code", Status.UnsupportedVersion,
                read(cartridge(ramSizeCode = code)).status)
        }
    }

    // --- Bounds and integration ---------------------------------------------------------------

    @Test
    fun `the reader never looks past the header it declares`() {
        // DOC-18.03 budgets 256 KiB and 16 range reads per candidate; this is one read of 336
        // bytes. Passing exactly that many must be enough, or the declared bound is a fiction.
        assertEquals(0x150, GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
        val exact = cartridge().copyOf(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
        assertEquals(Status.Validated, read(exact).status)
    }

    @Test
    fun `validated evidence finally lets a cartridge resolve`() {
        // The gap this reader closes. Before it existed the ValidatedReader path was reachable
        // only for descriptors, so every cartridge correctly but uselessly needed a platform.
        val decision = AutomaticClassification.classify(
            Evidence("anything.gb", validated = listOf(read(cartridge(colourFlag = 0xC0)))))
        assertEquals(ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("gameboy-color", decision.selectedPlatformId)
        assertEquals(ClassificationEvidenceSource.ValidatedReader, decision.source)
    }

    @Test
    fun `a misleading name still cannot beat the header`() {
        val decision = AutomaticClassification.classify(
            Evidence("pretends.nes", validated = listOf(read(cartridge(colourFlag = 0xC0)))))
        assertEquals("gameboy-color", decision.selectedPlatformId)
    }

    @Test
    fun `the checksum algorithm matches a value derived by hand, not by running it`() {
        // Closes a circularity in every other test here. The fixtures compute their checksum
        // with the same function under test, so a wrong algorithm would satisfy all of them
        // consistently. This pins one value worked out on paper instead: the checksummed span
        // is 0x134..0x14C inclusive, which is 25 bytes, and for an all-zero header each step
        // subtracts the byte and one more. That is -25, and -25 in eight bits is 231, or 0xE7.
        //
        // If the span or the arithmetic is ever wrong, this fails while the rest stay green.
        val zeroed = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
        assertEquals(25, 0x14C - 0x134 + 1)
        assertEquals(0xE7, GameBoyHeaderReader.headerChecksum(zeroed))

        // And one more, so a single hand-checked point cannot be matched by accident: a header
        // that is all zero except one byte of value 1 subtracts one extra, giving 0xE6.
        val nudged = ByteArray(GameBoyHeaderReader.REQUIRED_PREFIX_BYTES)
        nudged[0x134] = 1
        assertEquals(0xE6, GameBoyHeaderReader.headerChecksum(nudged))
    }

    @Test
    fun `the checksum is a real function of the header, not a constant`() {
        val first = cartridge(title = "ALPHA")
        val second = cartridge(title = "BETA")
        assertNotEquals(GameBoyHeaderReader.headerChecksum(first),
            GameBoyHeaderReader.headerChecksum(second))
        assertTrue(GameBoyHeaderReader.headerChecksum(first) in 0..0xFF)
    }
}
