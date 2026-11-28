/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release names stay distinguishable (IMPLEMENTATION-BASELINE-282, INV-374; failure research: Daijishou 800, RomM 4413).
 * Labels below are constructed file names; none is presented as a real library entry. [Legacy] is a verbatim copy of the
 * pre-282 LibraryBrowser parser, kept here only as the compatibility reference.
 */
class GameTitlesReleaseTest {
    /** The pre-282 GameTitles, copied verbatim from LibraryBrowser at 8bce7fd3 for comparison. */
    private object Legacy {
        fun clean(label: String): String {
            val name = label.substringAfterLast('/').trim()
            val dot = name.lastIndexOf('.')
            val stem = if (dot > 0 && name.length - dot in 2..6 && name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(0, dot) else name
            return stem.replace('_', ' ').trim().ifEmpty { name }
        }

        fun split(label: String): Pair<String, String?> {
            val clean = clean(label)
            val at = Regex("""\s[(\[]""").find(clean)?.range?.first ?: return clean to null
            val name = clean.substring(0, at).trim().ifEmpty { return clean to null }
            val tag = Regex("""[(\[]([^)\]]+)[)\]]""").find(clean, at)?.groupValues?.get(1)?.trim()
            return name to tag
        }
    }

    /** Ordinary, hostile and boundary labels used for compatibility comparisons. */
    private val corpus = listOf(
        "Sonic the Hedgehog (USA).md", "007 - NightFire (USA, Europe) (En,Fr,De).iso", "[BIOS] PlayStation (USA) (v3.0).bin",
        "[BIOS] PlayStation.bin", "Super Mario World (USA) (Rev 1).sfc", "Super Mario World (USA) [h1].sfc",
        "Pokemon - Red Version (USA, Europe) (SGB Enhanced).gb", "Tetris (World) (Rev A) [!].gb", "Game (USA",
        "Game (USA]", "Game [USA)", "Game (USA (Beta))", "Game (USA) trailing words", "Game ( )", "Game ()", "Game_(Japan)_(Rev_2).zip",
        "roms/psx/Final Fantasy VII (USA) (Disc 1).chd", "ゼルダの伝説 (Japan).sfc", "ポケモン（日本）.gb", "Café (France).nes", "",
        " ", ".zip", "NoTags.gba", "Game(USA).nes", "Game\t(USA).nes", "Game\u00A0(USA).nes", "Game\u3000(USA).nes",
        "Mega Man X (USA) (Rev 1) (Hack) [T+Fre].sfc", "Doom (Europe) (En,Fr,De,Es,It) (Beta) (2001-05-01).zip", "a/b/c/",
        "Ys [Translated] (Japan).pce",
    )

    @Test fun cleanIsUnchanged() {
        corpus.forEach { assertEquals(it, Legacy.clean(it), GameTitles.clean(it)) }
        assertEquals("Sonic the Hedgehog (USA)", GameTitles.clean("Sonic the Hedgehog (USA).md"))
        assertEquals("Game (Japan) (Rev 2)", GameTitles.clean("Game_(Japan)_(Rev_2).zip"))
        assertEquals(".zip", GameTitles.clean(".zip"))
        assertEquals("archive.tar.gz7zxx", GameTitles.clean("archive.tar.gz7zxx"))
    }

    /** The name a card, chooser and details title show from a source label is exactly what it was. */
    @Test fun theNameIsUnchanged() {
        corpus.forEach { assertEquals(it, Legacy.split(it).first, GameTitles.split(it).first) }
        assertEquals("007 - NightFire", GameTitles.split("007 - NightFire (USA, Europe) (En,Fr,De).iso").first)
        assertEquals("a leading tag stays part of the name", "[BIOS] PlayStation", GameTitles.split("[BIOS] PlayStation (USA) (v3.0).bin").first)
        assertEquals("[BIOS] PlayStation", GameTitles.split("[BIOS] PlayStation.bin").first)
        assertEquals("a bracket with no space before it is part of the name", "Game(USA)", GameTitles.split("Game(USA).nes").first)
    }

    /** A single balanced tag displays exactly as before. */
    @Test fun aSingleBalancedTagIsUnchanged() {
        listOf("Sonic the Hedgehog (USA).md" to "USA", "[BIOS] PlayStation (USA).bin" to "USA", "Ys [Translated].pce" to "Translated",
            "Tetris [!].gb" to "!", "Game ( Europe ).nes" to "Europe", "ゼルダの伝説 (Japan).sfc" to "Japan", "Café (France).nes" to "France",
            "Game_(Rev_1).zip" to "Rev 1", "Game\t(USA).nes" to "USA").forEach { (label, tag) ->
            assertEquals(label, tag, GameTitles.split(label).second)
            assertEquals(label, Legacy.split(label), GameTitles.split(label))
        }
    }

    @Test fun labelsWithoutQualifiersHaveNone() {
        listOf("NoTags.gba", "[BIOS] PlayStation.bin", "Game(USA).nes", "ポケモン（日本）.gb", "", " ", ".zip").forEach {
            assertNull(it, GameTitles.split(it).second)
            assertEquals(it, Legacy.split(it), GameTitles.split(it))
        }
        assertEquals("full-width brackets are text, not delimiters", "ポケモン（日本）", GameTitles.split("ポケモン（日本）.gb").first)
        assertEquals("only the original whitespace set starts a tag", "Game\u00A0(USA)", GameTitles.split("Game\u00A0(USA).nes").first)
        assertEquals("Game\u3000(USA)", GameTitles.split("Game\u3000(USA).nes").first)
    }

    /** Forced red: dropping the second qualifier (the old behavior) hides region, revision, hack and language distinctions. */
    @Test fun everyQualifierAfterTheNameIsKept() {
        listOf(
            "007 - NightFire (USA, Europe) (En,Fr,De).iso" to "(USA, Europe) (En,Fr,De)",
            "Super Mario World (USA) (Rev 1).sfc" to "(USA) (Rev 1)",
            "Super Mario World (USA) [h1].sfc" to "(USA) [h1]",
            "Tetris (World) (Rev A) [!].gb" to "(World) (Rev A) [!]",
            "Mega Man X (USA) (Rev 1) (Hack) [T+Fre].sfc" to "(USA) (Rev 1) (Hack) [T+Fre]",
            "Doom (Europe) (En,Fr,De,Es,It) (Beta) (2001-05-01).zip" to "(Europe) (En,Fr,De,Es,It) (Beta) (2001-05-01)",
            "[BIOS] PlayStation (USA) (v3.0).bin" to "(USA) (v3.0)",
            "Game_(Japan)_(Rev_2).zip" to "(Japan) (Rev 2)",
            "Ys [Translated] (Japan).pce" to "[Translated] (Japan)",
        ).forEach { (label, qualifiers) ->
            assertEquals(label, qualifiers, GameTitles.split(label).second)
            assertNotEquals("$label: the legacy single tag loses a distinction", Legacy.split(label).second, GameTitles.split(label).second)
        }
    }

    /** Uncertain or malformed suffix text is kept as written, never guessed into a tag or dropped. */
    @Test fun malformedAndTrailingTextIsKeptVerbatim() {
        listOf(
            "Game (USA" to "(USA",
            "Game (USA]" to "(USA]",
            "Game [USA)" to "[USA)",
            "Game (USA (Beta))" to "(USA (Beta))",
            "Game (USA) trailing words" to "(USA) trailing words",
            "Game (USA)(Beta).nes" to "(USA)(Beta)",
            "Game ((USA)).nes" to "((USA))",
            "Game [a] ] (b.nes" to "[a] ] (b",
            "Game ( )" to "( )",
            "Game ()" to "()",
            "Game (USA) ).nes" to "(USA) )",
        ).forEach { (label, qualifiers) -> assertEquals(label, qualifiers, GameTitles.split(label).second) }
        assertNull("the legacy parser dropped an unclosed tag", Legacy.split("Game (USA").second)
    }

    /** A preferred or locked media title is used exactly: never cleaned, split, trimmed or replaced (RomM 4413). */
    @Test fun aPreferredTitleIsExact() {
        val label = "Final Fantasy VII (USA) (Disc 1).chd"
        listOf("Final Fantasy VII", "FINAL FANTASY VII (Disc 1)", "  Spaced  ", "", "Name_with_underscores.zip", "ファイナルファンタジーVII",
            "Locked (Japan) [h]").forEach { preferred ->
            val release = GameTitles.release(label, preferred)
            assertEquals(preferred, release.title)
            assertEquals("source qualifiers stay separately available", "(USA) (Disc 1)", release.qualifiers)
            assertEquals(label, release.sourceLabel)
        }
        assertEquals("no preferred title: the source name", "Final Fantasy VII", GameTitles.release(label).title)
        assertEquals(GameTitles.release(label), GameTitles.release(label, null))
    }

    @Test fun theSourceLabelIsTheOriginalBasenameOnly() {
        assertEquals("Final Fantasy VII (USA) (Disc 1).chd",
            GameTitles.release("roms/psx/Final Fantasy VII (USA) (Disc 1).chd").sourceLabel)
        assertEquals("Game_(Japan)_(Rev_2).zip", GameTitles.release("/storage/private/Game_(Japan)_(Rev_2).zip").sourceLabel)
        assertEquals("Game (USA).nes", GameTitles.release("C:\\Users\\someone\\Game (USA).nes").sourceLabel)
        assertEquals("c", GameTitles.release("a/b/c/").sourceLabel)
        assertEquals(" Spaced name .nes ", GameTitles.release("dir/ Spaced name .nes ").sourceLabel)
        assertEquals("", GameTitles.release("").sourceLabel)
        listOf("roms/psx/Game (USA).chd", "/storage/private/Game (USA).chd", "C:\\private\\Game (USA).chd").forEach {
            val source = GameTitles.release(it).sourceLabel
            assertTrue(it, '/' !in source && '\\' !in source)
        }
    }

    /** Distinct files whose names clean alike stay distinct through their source labels; nothing is merged or hashed. */
    @Test fun distinctFilesWithIdenticalNamesRemainDistinct() {
        val files = listOf("Game (USA).zip", "Game (USA).7z", "Game_(USA).zip", "a/Game (USA).zip", "Game (USA) (Rev 1).zip")
        val releases = files.map { GameTitles.release(it) }
        assertTrue(releases.all { it.title == "Game" })
        assertEquals("USA", releases[0].qualifiers)
        assertEquals(releases[0].qualifiers, releases[1].qualifiers)
        assertEquals(releases[0].qualifiers, releases[2].qualifiers)
        assertEquals("(USA) (Rev 1)", releases[4].qualifiers)
        assertNotEquals("a revision is visible in the qualifiers", releases[0].qualifiers, releases[4].qualifiers)
        assertEquals(listOf("Game (USA).zip", "Game (USA).7z", "Game_(USA).zip", "Game (USA).zip", "Game (USA) (Rev 1).zip"),
            releases.map { it.sourceLabel })
        assertEquals("same basename, different folders: identical presentation, so only the view ordinal can tell them apart",
            releases[0], releases[3])
        assertEquals("identical presentation, still separate entries", files.size, releases.size)
    }

    @Test fun theParserIsPureAndRepeatable() {
        corpus.forEach {
            assertEquals(it, GameTitles.release(it), GameTitles.release(it))
            assertEquals(it, GameTitles.split(it), GameTitles.release(it).let { r -> r.title to r.qualifiers })
        }
    }

    /** Large hostile labels finish in one linear pass and keep every character of their suffix. */
    @Test fun largeHostileLabelsAreBoundedAndComplete() {
        val brackets = "Game " + "(".repeat(100_000)
        assertEquals("Game", GameTitles.split(brackets).first)
        assertEquals("(".repeat(100_000), GameTitles.split(brackets).second)
        val tags = "Game" + " (T)".repeat(50_000)
        assertEquals("Game", GameTitles.split(tags).first)
        assertEquals(" (T)".repeat(50_000).trim(), GameTitles.split(tags).second)
        val mixed = "Game " + "([)]".repeat(25_000)
        assertEquals("([)]".repeat(25_000), GameTitles.split(mixed).second)
        val spaced = " ".repeat(100_000) + "x"
        assertEquals("x", GameTitles.split(spaced).first)
    }
}
