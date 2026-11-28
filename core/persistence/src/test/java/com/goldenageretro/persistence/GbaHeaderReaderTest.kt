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

/** DOC-18.03 fixture classes for the GBA reader: valid, truncated, misleading header, unsupported variant. */
class GbaHeaderReaderTest {
    private val oneMiB = 1024L * 1024L

    private fun header(title: String = "TESTGAME", unit: Int = 0, fixed: Int = 0x96): ByteArray {
        val bytes = ByteArray(GbaHeaderReader.REQUIRED_PREFIX_BYTES)
        bytes[3] = 0xEA.toByte()
        title.forEachIndexed { index, c -> bytes[0xA0 + index] = c.code.toByte() }
        bytes[0xB2] = fixed.toByte(); bytes[0xB3] = unit.toByte()
        bytes[0xBD] = GbaHeaderReader.complement(bytes).toByte()
        return bytes
    }

    private fun read(prefix: ByteArray, length: Long = 4 * oneMiB) = GbaHeaderReader.read(prefix, length)

    @Test
    fun `the complement matches values derived by hand, not by running it`() {
        // A header of zeros except the fixed 96h: 0 - 96h - 19h = -AFh, which is 51h in eight bits.
        val bytes = ByteArray(GbaHeaderReader.REQUIRED_PREFIX_BYTES); bytes[0xB2] = 0x96.toByte()
        assertEquals(0x51, GbaHeaderReader.complement(bytes))
        // All zeros: 0 - 19h = -19h, which is E7h.
        assertEquals(0xE7, GbaHeaderReader.complement(ByteArray(GbaHeaderReader.REQUIRED_PREFIX_BYTES)))
    }

    @Test
    fun `a consistent header validates, resolves and beats a misleading name`() {
        val result = read(header())
        assertEquals(Status.Validated, result.status); assertEquals(listOf("gameboy-advance"), result.platformIds)
        for (name in listOf("game.gba", "pretends.nes")) {
            val decision = AutomaticClassification.classify(Evidence(name, validated = listOf(result)))
            assertEquals(name, ClassificationProposalOutcome.Resolved, decision.outcome)
            assertEquals(name, "gameboy-advance", decision.selectedPlatformId)
        }
        assertEquals(Status.Validated, read(header(), 32 * oneMiB).status)
        assertEquals(Status.Validated, read(header(), 0xC0).status)
    }

    @Test
    fun `truncated prefixes and files shorter than the header are invalid structure`() {
        for (size in listOf(0, 4, 0xBF)) assertEquals("size $size", Status.InvalidStructure, read(header().copyOf(size)).status)
        assertEquals(Status.InvalidStructure, read(header(), 0xBF).status)
    }

    @Test
    fun `stale complement, missing fixed byte, no branch or oversize file are refused`() {
        val tampered = header(); tampered[0xA0] = 'X'.code.toByte()
        assertEquals(Status.InvalidStructure, read(tampered).status)
        assertEquals(Status.InvalidStructure, read(header(fixed = 0x00)).status)
        val noBranch = header(); noBranch[3] = 0
        assertEquals(Status.InvalidStructure, read(noBranch).status)
        assertEquals(Status.InvalidStructure, read(header(), 32 * oneMiB + 1).status)
        assertEquals(Status.InvalidStructure, read(ByteArray(GbaHeaderReader.REQUIRED_PREFIX_BYTES)).status)
    }

    @Test
    fun `a nonzero unit code is unsupported, not guessed`() {
        val result = read(header(unit = 0x01))
        assertEquals(Status.UnsupportedVersion, result.status); assertTrue(result.platformIds.isEmpty())
    }
}
