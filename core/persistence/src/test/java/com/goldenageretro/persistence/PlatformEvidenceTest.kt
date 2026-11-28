/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence
import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/critical/PLATFORM-EVIDENCE.md: registry binding, stored-evidence shape and reader selection. */
class PlatformEvidenceTest {

    @Test
    fun `every rule candidate is registered or an alias of a registered platform, never silently missing`() {
        val candidates = ClassificationRules.TABLE.flatMap { it.candidatePlatformIds }.toSet()
        for (platform in candidates) {
            assertTrue(platform, PlatformRegistry.canonical(platform) in PlatformRegistry.PLATFORM_IDS)
        }
        // An alias is a second name, never a second platform, and always names a registered one.
        assertTrue(PlatformRegistry.ALIASES.keys.none { it in PlatformRegistry.PLATFORM_IDS })
        assertTrue(PlatformRegistry.ALIASES.values.all { it in PlatformRegistry.PLATFORM_IDS })
        // Nothing is registered outside the approved shipped table: the registry is not a place to invent platforms.
        assertEquals(PlatformTable.ENTRIES.map { it.platformId }.toSet(), PlatformRegistry.PLATFORM_IDS.toSet())
    }

    @Test
    fun `genesis and mega drive are one platform introduced by registry version 2`() {
        assertEquals("mega-drive", PlatformRegistry.canonical("genesis"))
        assertEquals("mega-drive", PlatformRegistry.canonical("mega-drive"))
        assertEquals("unknown-console", PlatformRegistry.canonical("unknown-console"))
        assertEquals(2, PlatformRegistry.INTRODUCED["mega-drive"])
        assertTrue("genesis" !in PlatformRegistry.PLATFORM_IDS)
        // Earlier rows keep the version they were introduced with; a new registry never relabels them.
        val versionOne = listOf("gameboy", "gameboy-advance", "gameboy-color", "nes", "nintendo-64", "super-nintendo")
        assertTrue(versionOne.all { PlatformRegistry.INTRODUCED[it] == 1 })
        assertEquals(PlatformRegistry.REGISTRY_VERSION, PlatformRegistry.INTRODUCED.values.max())
    }

    @Test
    fun `registry ids are distinct, well formed and cover every platform a reader can prove`() {
        assertEquals(PlatformRegistry.PLATFORM_IDS.toSet().size, PlatformRegistry.PLATFORM_IDS.size)
        assertTrue(PlatformRegistry.PLATFORM_IDS.all(PlatformRegistry::wellFormed))
        for (reader in FormatReaders.BY_RULE.values) {
            val rule = ClassificationRules.TABLE.single { it.ruleId == reader.ruleId }
            assertTrue(rule.ruleId, rule.candidatePlatformIds.all { it in PlatformRegistry.PLATFORM_IDS })
        }
        // The Game Boy reader can prove both machines; both must be registered or a proof projects nowhere.
        assertTrue(listOf("gameboy", "gameboy-color").all { it in PlatformRegistry.PLATFORM_IDS })
    }

    @Test
    fun `hostile platform ids are not well formed`() {
        for (bad in listOf("", "GameBoy", "-gb", "gb|gbc", "gb gbc", "../gb", "x".repeat(65), "gb\u0000")) {
            assertTrue(bad, !PlatformRegistry.wellFormed(bad))
        }
    }

    @Test
    fun `validated evidence encodes sorted platforms and round trips`() {
        val encoded = SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", listOf("gameboy", "gameboy-color"), Status.Validated))
        assertEquals("Validated" to "gameboy|gameboy-color", encoded)
        assertEquals(Status.Validated to listOf("gameboy", "gameboy-color"),
            SourceFormatEvidenceCodec.decodePlatforms("Validated", "gameboy|gameboy-color"))
    }

    @Test
    fun `refusals are stored with no platforms, and transient outcomes are not stored at all`() {
        assertEquals("InvalidStructure" to "", SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", emptyList(), Status.InvalidStructure)))
        assertEquals("UnsupportedVersion" to "", SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", emptyList(), Status.UnsupportedVersion)))
        assertNull(SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", emptyList(), Status.Deferred)))
        assertNull(SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", listOf("gameboy"), Status.InvalidStructure)))
    }

    @Test
    fun `malformed platform lists are refused on encode and on decode`() {
        val bad = listOf(emptyList(), listOf("gameboy-color", "gameboy"), listOf("gameboy", "gameboy"),
            listOf("Game Boy"), (1..17).map { "p$it" }.sorted())
        for (platforms in bad) assertNull(platforms.toString(), SourceFormatEvidenceCodec.encode(ValidatedEvidence("r", "1", platforms, Status.Validated)))
        for ((status, text) in listOf("Validated" to "", "Validated" to "gameboy-color|gameboy", "Validated" to "gameboy|",
            "InvalidStructure" to "gameboy", "Deferred" to "", "validated" to "gameboy", "Resolved" to "gameboy")) {
            assertNull("$status/$text", SourceFormatEvidenceCodec.decodePlatforms(status, text))
        }
    }

    @Test
    fun `only rules with a pinned reader select one, by the longest known suffix`() {
        assertEquals("cartridge.gb", FormatReaders.forName("Tetris.GB")?.ruleId)
        assertEquals("cartridge.gbc", FormatReaders.forName("game.gbc")?.ruleId)
        assertEquals(NesHeaderReader.READER_ID, FormatReaders.forName("Game.NES")?.readerId)
        assertEquals(GbaHeaderReader.READER_ID, FormatReaders.forName("game.gba")?.readerId)
        assertEquals(SnesHeaderReader.READER_ID, FormatReaders.forName("game.smc")?.readerId)
        // N64 has no in-budget structural check beyond a byte-order prefix; Mega Drive awaits the alias decision.
        assertEquals(DiscImageReader.READER_ID, FormatReaders.forName("Game (USA).chd")?.readerId)
        assertEquals(DiscImageReader.READER_ID, FormatReaders.forName("game.iso")?.readerId)
        // A cue sheet has the cue reader, read through its first data track (INV-791).
        assertEquals(DiscImageReader.CUE_READER_ID, FormatReaders.forName("disc.cue")?.readerId)
        for (name in listOf("game.n64", "game.z64", "game.md", "game.zip", "gb", "", "notes.txt", null)) {
            assertNull(name.toString(), FormatReaders.forName(name))
        }
        val reader = FormatReaders.BY_RULE.getValue("cartridge.gb")
        assertEquals(GameBoyHeaderReader.READER_ID, reader.readerId)
        assertEquals(GameBoyHeaderReader.READER_VERSION, reader.readerVersion)
        assertTrue(reader.prefixBytes <= 256 * 1024)
    }
}
