/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorSyntaxTest {
    private fun read(name: String, text: String) = DescriptorSyntaxReader.read(name, text.toByteArray())

    @Test fun cueAsciiIndentationPreservesQuotedFilenamesOriginalHashesAndLimits() {
        val plain = "FILE \" disc.bin \" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\n"
        val indented = plain.trimEnd().lines().joinToString("\n", postfix = "\n") { " \t$it\t " }
        assertEquals(read("disc.cue", plain), read("disc.cue", indented))
        val syntax = read("disc.cue", indented) as DescriptorSyntaxReadResult.Parsed
        assertEquals(listOf(" disc.bin "), syntax.syntax.locators)
        assertEquals(DescriptorSyntaxReadResult.UnsupportedFormat, read("disc.cue", " \tSESSION 2\t "))
        assertEquals(DescriptorSyntaxReadResult.UnsupportedFormat, read("disc.cue", "\u00a0" + plain))
        assertEquals(DescriptorSyntaxReadResult.LimitReached, read("disc.cue", " ".repeat(8193) + plain))
        val generation = UUID.randomUUID()
        val receipt = ScanPublicationReceipt("root", generation, 1, 1)
        val rows = listOf(ScanObservationRow(generation.toString(), "cue", "folder", null, "disc.cue", null, null, null),
            ScanObservationRow(generation.toString(), "bin", "folder", null, " disc.bin ", null, null, null))
        fun parsed(text: String) = (DescriptorRelationshipReader.read(DescriptorReadRequest(receipt, "cue", text.toByteArray(), rows))
            as DescriptorRelationshipReadResult.Parsed).declaration
        val first = parsed(plain); val second = parsed(indented)
        assertEquals(first.members, second.members)
        assertTrue(first.descriptorEvidenceHash != second.descriptorEvidenceHash)
        assertTrue(first.tracks.single().evidenceHash != second.tracks.single().evidenceHash)
        // Playlist whitespace remains part of its exact locator.
        assertEquals(listOf(" disc.bin "), (read("set.m3u", " disc.bin \n") as DescriptorSyntaxReadResult.Parsed).syntax.locators)
    }

    @Test fun allGrammarsExposeOnlyOrderedLocatorsAndTrackSlots() {
        val playlist = read("set.M3U8", "\uFEFF#EXTM3U\r\na/one.cue\r\nb/two.cue\r\n") as DescriptorSyntaxReadResult.Parsed
        assertEquals(listOf("a/one.cue", "b/two.cue"), playlist.syntax.locators)
        assertTrue(playlist.syntax.tracks.isEmpty())
        val cue = read("disc.cue", "FILE \"disc.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 02:00:00\n") as DescriptorSyntaxReadResult.Parsed
        assertEquals(listOf("disc.bin"), cue.syntax.locators)
        assertEquals(listOf(DescriptorSyntaxTrack(0, 1, "MODE1/2352", 0), DescriptorSyntaxTrack(0, 2, "AUDIO", 9000)), cue.syntax.tracks)
        val gdi = read("disc.gdi", GDI_TEXT) as DescriptorSyntaxReadResult.Parsed
        assertEquals(listOf("one.bin", "two.raw", "three.bin"), gdi.syntax.locators)
        assertEquals(listOf(0, 1, 2), gdi.syntax.tracks.map { it.memberOrdinal })
        assertEquals(listOf(0L, 756L, 45000L), gdi.syntax.tracks.map { it.frames })
    }

    /**
     * INV-790: a sheet as Redump writes a multi-track disc reads as one game; each track starts at its INDEX 01, so a
     * sheet accepted before keeps the same tracks. Found 2026-11-04: INDEX 00, REM, FLAGS and the rest were refused.
     */
    @Test fun aStandardMultiTrackSheetReadsAsOneDisc1120() {
        val redump = "REM GENRE Racing\nCATALOG 0000000000000\nPERFORMER \"Studio\"\nTITLE \"Racer (USA)\"\n" +
            "FILE \"Racer (USA) (Track 1).bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n" +
            "FILE \"Racer (USA) (Track 2).bin\" BINARY\n  TRACK 02 AUDIO\n    FLAGS DCP PRE\n    ISRC USABC1234567\n" +
            "    PREGAP 00:00:10\n    INDEX 00 00:00:00\n    INDEX 01 00:02:00\n    INDEX 02 00:03:00\n    POSTGAP 00:00:05\n" +
            "CDTEXTFILE \"Racer.cdt\"\n"
        val parsed = read("Racer (USA).cue", redump) as DescriptorSyntaxReadResult.Parsed
        assertEquals("CDTEXTFILE is never a member", listOf("Racer (USA) (Track 1).bin", "Racer (USA) (Track 2).bin"), parsed.syntax.locators)
        assertEquals(listOf(DescriptorSyntaxTrack(0, 1, "MODE2/2352", 0), DescriptorSyntaxTrack(1, 2, "AUDIO", 150)), parsed.syntax.tracks)
        val one = "FILE \"a.bin\" BINARY\nTRACK 01 AUDIO\n"
        for (bad in listOf(
            one + "INDEX 01 00:00:00\nINDEX 00 00:00:00\n",      // a pregap after the start
            one + "INDEX 02 00:00:00\nINDEX 01 00:00:00\n",      // INDEX 02 before INDEX 01
            one + "INDEX 01 00:00:00\nINDEX 01 00:01:00\n",      // the start twice
            one + "INDEX 00 00:00:00\n",                           // a pregap and no start
            one + "INDEX 4294567296 00:00:00\n",                   // libcue CVE-2023-43641: an index that wraps negative
            "FLAGS DCP\n" + one + "INDEX 01 00:00:00\n",         // a track's flags outside a track
            one + "PREGAP 00:00:00\nINDEX 01 00:00:00\nISRC short\n",
        )) assertTrue(bad, read("a.cue", bad) !is DescriptorSyntaxReadResult.Parsed)
        // The bounds INDEX always had apply to the new times too.
        assertTrue(read("a.cue", one + "PREGAP 00:60:00\nINDEX 01 00:00:00\n") !is DescriptorSyntaxReadResult.Parsed)
    }

    @Test fun unsafeDuplicateAndOverdeepLocatorsRefuseBeforeGraphReads() {
        for (locator in listOf("/absolute", "../escape", "a/./b", "a//b", "a\\b", "a\u0000b", "https://host/a", "content:opaque", "C:/drive", "a/b/c/d/e/f/g/h/i")) {
            assertEquals(locator, DescriptorSyntaxReadResult.ReferenceIneligible, read("set.m3u", locator))
        }
        assertEquals(DescriptorSyntaxReadResult.ReferenceIneligible, read("set.m3u", "a\na\n"))
        assertTrue(read("set.m3u", "a/b/c/d/e/f/g/h") is DescriptorSyntaxReadResult.Parsed)
    }

    @Test fun bytesLinesMembersAndMalformedUtf8RemainBounded() {
        assertEquals(DescriptorSyntaxReadResult.LimitReached, DescriptorSyntaxReader.read("set.m3u", ByteArray(1_048_577)))
        assertEquals(DescriptorSyntaxReadResult.LimitReached, read("set.m3u", "a".repeat(8193)))
        assertEquals(DescriptorSyntaxReadResult.LimitReached, read("set.m3u", (1..65).joinToString("\n") { "$it.bin" }))
        assertTrue(read("set.m3u", (1..64).joinToString("\n") { "$it.bin" }) is DescriptorSyntaxReadResult.Parsed)
        assertEquals(DescriptorSyntaxReadResult.InvalidStructure, DescriptorSyntaxReader.read("set.m3u", byteArrayOf(0xc3.toByte(), 0x28)))
        assertEquals(DescriptorSyntaxReadResult.InvalidStructure, read("set.m3u", "# only comment\n"))
        assertEquals(DescriptorSyntaxReadResult.UnsupportedFormat, read("set.txt", "one.bin"))
    }

    @Test fun cueAndGdiValidateEntireGrammarBeforeYieldingLocators() {
        for (text in listOf(
            "FILE \"one.bin\" BINARY\n", "FILE \"one.bin\" BINARY\nTRACK 01 AUDIO\n",
            "FILE \"one.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:60:00\n",
            "FILE \"one.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:75\n",
            "FILE \"one.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n",
        )) assertEquals(DescriptorSyntaxReadResult.InvalidStructure, read("set.cue", text))
        assertEquals(DescriptorSyntaxReadResult.UnsupportedFormat, read("set.cue", "SESSION 2\n"))
        assertEquals(DescriptorSyntaxReadResult.InvalidStructure, read("set.gdi", GDI_TEXT.replace("three.bin 0", "three.bin 1")))
        assertEquals(DescriptorSyntaxReadResult.InvalidStructure, read("set.gdi", GDI_TEXT.replace("45000", "45001")))
        assertEquals(DescriptorSyntaxReadResult.ReferenceIneligible, read("set.gdi", GDI_TEXT.replace("three.bin", "../three.bin")))
    }

    @Test fun finalResolutionRejectsSelfReferenceAndNonDirectoryAncestors() {
        val generation = UUID.randomUUID()
        val receipt = ScanPublicationReceipt("root", generation, 1, 1)
        fun row(id: String, parent: String?, name: String, mime: String? = null) =
            ScanObservationRow(generation.toString(), id, parent, mime, name, null, null, null)
        val descriptor = row("descriptor", "root-dir", "set.m3u")
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(
            DescriptorReadRequest(receipt, descriptor.documentId, "set.m3u".toByteArray(), listOf(descriptor)),
        ))
        val rows = listOf(descriptor, row("a", "root-dir", "a"), row("b", "a", "b.bin"))
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(
            DescriptorReadRequest(receipt, descriptor.documentId, "a/b.bin".toByteArray(), rows),
        ))
    }

    private companion object {
        const val GDI_TEXT = "3\n1 0 4 2352 one.bin 0\n2 756 0 2352 two.raw 0\n3 45000 4 2048 three.bin 0\n"
    }
}
