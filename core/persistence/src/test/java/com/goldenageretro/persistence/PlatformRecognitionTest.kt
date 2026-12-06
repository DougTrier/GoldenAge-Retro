/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformRecognitionTest {

    @Test fun `Symbian launch JSON belongs only to its explicit system folder`() {
        for (folder in listOf("symbian", "Nokia N-Gage", "eka2l1")) {
            assertEquals(recognised("symbian", PlatformEvidenceTier.FolderAndExtension),
                PlatformRecognition.decide("Frozen Bubble.json", listOf(folder, "Games")))
            assertNull(PlatformRecognition.nonGame("Frozen Bubble.json", listOf(folder, "Games")))
        }
        assertTrue(PlatformRecognition.decide("config.json", listOf("Downloads"))
            !is PlatformRecognitionResult.Recognised)
        assertTrue(PlatformRecognition.nonGame("config.json", listOf("Downloads")) != null)
        for (installer in listOf("Game.sis", "Game.sisx", "Game.blz")) {
            assertTrue(PlatformRecognition.decide(installer, listOf("symbian"))
                !is PlatformRecognitionResult.Recognised)
        }
        assertTrue("Recognition table revision must include the new system", PlatformTable.TABLE_VERSION > 7)
    }

    @Test fun `Peanuts Native packages belong only to explicit Switch folders`() {
        for (folder in listOf("switch", "Nintendo Switch", "peanutsnative")) {
            for (file in listOf("Title [0100000000010000].nup", "Title [0100000000010000].nutshell")) {
                assertEquals("$folder/$file", recognised("switch", PlatformEvidenceTier.FolderAndExtension),
                    PlatformRecognition.decide(file, listOf(folder, "Games")))
                assertNull("$folder/$file", PlatformRecognition.nonGame(file, listOf(folder, "Games")))
            }
        }
        for (unrelated in listOf("Downloads", "nes", "misc")) {
            for (file in listOf("Title.nup", "Title.nutshell")) {
                assertTrue("$unrelated/$file must not guess Switch",
                    PlatformRecognition.decide(file, listOf(unrelated)) !is PlatformRecognitionResult.Recognised)
            }
        }
        assertTrue("Recognition table revision must include Peanuts Native extensions", PlatformTable.TABLE_VERSION > 8)
    }

    private fun recognised(id: String, tier: PlatformEvidenceTier, mismatch: String? = null) =
        PlatformRecognitionResult.Recognised(id, tier, mismatch)

    @Test
    fun `the shipped table matches the approved document row by row`() {
        val doc = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/critical/PLATFORM-TABLE.md") }.first { it.isFile }.readText()
        val rows = doc.lines().filter { it.startsWith("| `") }.map { line ->
            val cells = line.trim('|').split("|").map { it.trim() }
            fun list(cell: String, sep: String) = if (cell == "—") emptyList() else cell.split(sep).map { it.trim() }
            PlatformEntry(cells[0].trim('`'), cells[1], cells[2], cells[3], list(cells[4], ","), list(cells[5], " "), list(cells[6], " "))
        }
        assertEquals(PlatformTable.ENTRIES.size, rows.size)
        assertEquals(rows, PlatformTable.ENTRIES)
    }

    /** INV-792: a GameCube multi-disc playlist in a GameCube folder is a GameCube game; elsewhere it is not guessed. */
    @Test
    fun `a playlist in a GameCube folder is a GameCube game 1122`() {
        assertEquals(recognised("gamecube", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("Resident Evil (USA).m3u", listOf("gc", "Games")))
        assertTrue("several systems use .m3u, so no folder, no system",
            PlatformRecognition.decide("Resident Evil (USA).m3u", listOf("Downloads")) !is PlatformRecognitionResult.Recognised)
    }

    @Test
    fun `every single-system extension belongs to exactly one system and never to another as shared`() {
        val single = PlatformTable.ENTRIES.flatMap { e -> e.singleSystemExtensions.map { it to e.platformId } }
        assertEquals(single.map { it.first }.distinct().size, single.size)
        val shared = PlatformTable.ENTRIES.flatMap { it.sharedExtensions }.toSet()
        assertTrue(single.none { it.first in shared })
        assertTrue((single.map { it.first } + shared).all { it.startsWith(".") && it == it.lowercase() })
    }

    @Test
    fun `a header reader outranks folder and extension`() {
        assertEquals(recognised("gameboy-color", PlatformEvidenceTier.Header),
            PlatformRecognition.decide("game.gb", listOf("gba"), readerPlatform = "gameboy-color"))
    }

    @Test
    fun `a single-system extension decides wherever the file is`() {
        assertEquals(recognised("nintendo-64", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("Mario.Z64", listOf("Downloads", "Roms")))
        assertEquals(recognised("mega-drive", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("sonic.gen", emptyList()))
        assertEquals(recognised("c64", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("game.t64", listOf("Downloads")))
    }

    /**
     * Revision 5 (Thor, 2026-10-29): a PS3 game folder's launch descriptor is that game, and the folder's own files are
     * its data. Forced red: before revision 5 the descriptor had no system and joined "Needs a system".
     */
    @Test
    fun `a Windows folder's frontend files are Windows games and only there`() {
        for (file in listOf("Hollow Knight.desktop", "Portal 2.steam", "Celeste.epic", "Gris.gog", "Fallout.amazon",
            "My Game.pcgame")) {
            assertEquals(file, recognised("windows", PlatformEvidenceTier.FolderAndExtension),
                PlatformRecognition.decide(file, listOf("windows", "ROMs")))
            assertTrue(file, PlatformRecognition.decide(file, listOf("Downloads")) !is PlatformRecognitionResult.Recognised)
        }
    }

    @Test
    fun `a PS3 folder descriptor is a PS3 game and the folder's files are its data`() {
        assertEquals(recognised("playstation-3", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("After Burner Climax (USA).ps3folder", listOf("ps3", "Games")))
        assertEquals(recognised("playstation-3", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("Dragon's Crown (USA).ps3folder", listOf("Downloads")))
        for ((file, folders) in listOf(
            "PARAM.SFO" to listOf("After Burner Climax (USA)", "ps3", "Games"),
            "data.psarc" to listOf("USRDIR", "After Burner Climax (USA)", "ps3", "Games"),
            "voice.adx" to listOf("adx", "USRDIR", "After Burner Climax (USA)", "ps3", "Games"),
            "EBOOT.BIN" to listOf("USRDIR", "After Burner Climax (USA)", "ps3", "Games"))) {
            assertEquals(file, NonGameGroup.GameData, PlatformRecognition.nonGame(file, folders))
        }
    }

    @Test
    fun `a single-system extension in another system's folder decides and reports the mismatch`() {
        assertEquals(recognised("gameboy-advance", PlatformEvidenceTier.SingleSystemExtension, mismatch = "gameboy"),
            PlatformRecognition.decide("zelda.gba", listOf("gb", "Roms")))
    }

    @Test
    fun `a shared extension is decided by its recognised system folder`() {
        assertEquals(recognised("playstation-2", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("game.iso", listOf("ps2")))
        assertEquals(recognised("arcade", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("sf2.zip", listOf("mame")))
    }

    @Test
    fun `a shared extension outside a recognised system folder is never assigned`() {
        val result = PlatformRecognition.decide("game.iso", listOf("Downloads"))
        result as PlatformRecognitionResult.NeedsPlatform
        assertTrue(result.candidates.containsAll(listOf("gamecube", "playstation-2", "psp")))
        assertEquals(result.candidates.sorted(), result.candidates)
    }

    @Test
    fun `a recognised folder whose system does not use the extension does not decide`() {
        assertTrue(PlatformRecognition.decide("game.cue", listOf("gba")) is PlatformRecognitionResult.NeedsPlatform)
    }

    @Test
    fun `the nearest recognised folder wins and the depth bound is respected`() {
        assertEquals(recognised("saturn", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("x.cue", listOf("Disc 1", "saturn", "psx")))
        val deep = List(PlatformRecognition.MAX_ANCESTOR_DEPTH) { "level$it" } + "psx"
        assertTrue(PlatformRecognition.decide("x.cue", deep) is PlatformRecognitionResult.NeedsPlatform)
    }

    @Test
    fun `folder names match exactly after normalisation and never by substring`() {
        assertEquals("super-nintendo", PlatformRecognition.folderPlatform("SNES"))
        assertEquals("super-nintendo", PlatformRecognition.folderPlatform("snes"))
        assertEquals("sg-1000", PlatformRecognition.folderPlatform("SG_1000"))
        assertEquals("sg-1000", PlatformRecognition.folderPlatform("sg-1000"))
        assertNull(PlatformRecognition.folderPlatform("snes-hacks"))
        // Table revision 4: the combined name Doug's own library uses; its .md games were read as text files.
        assertEquals("mega-drive", PlatformRecognition.folderPlatform("Genesis Mega Drive"))
        assertEquals("mega-drive", PlatformRecognition.folderPlatform("Mega Drive Genesis"))
        assertNull(PlatformRecognition.folderPlatform("my psx games"))
    }

    @Test
    fun `short and full folder names both match, with or without the maker`() {
        val expected = mapOf(
            "snes" to "super-nintendo", "Super Nintendo" to "super-nintendo", "Nintendo Super Nintendo" to "super-nintendo",
            "psx" to "playstation", "Sony PS1" to "playstation", "Play Station" to "playstation", "PlayStation" to "playstation",
            "genesis" to "mega-drive", "Sega Genesis" to "mega-drive", "Sega Mega Drive" to "mega-drive",
            "Nintendo Gameboy" to "gameboy", "Nintendo Game Boy Color" to "gameboy-color",
            "Nintendo Gameboy Advance" to "gameboy-advance", "Gameboy Advanced" to "gameboy-advance",
            "Nintendo Game Cube" to "gamecube", "Nintendo Wii" to "wii", "Nintendo 64" to "nintendo-64",
            "Nintendo Entertainment System" to "nes", "Nintendo DS" to "nintendo-ds",
            "Sega 32x" to "sega-32x", "Sega Game Gear" to "game-gear", "Sega Master System" to "master-system",
            "Sega Saturn" to "saturn", "Sega Dreamcast" to "dreamcast", "Sony PS2" to "playstation-2", "Sony PSP" to "psp",
        )
        for ((folder, platform) in expected) assertEquals(folder, platform, PlatformRecognition.folderPlatform(folder))
    }

    @Test
    fun `a maker prefix counts only for that maker's own systems`() {
        for (folder in listOf("Sony Genesis", "Sega Super Nintendo", "Nintendo PS1", "Nintendo", "Sega", "Various snes")) {
            assertNull(folder, PlatformRecognition.folderPlatform(folder))
        }
    }

    @Test
    fun `an archive in a recognised system folder belongs to that system, and outside one needs review`() {
        assertEquals(recognised("super-nintendo", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("game.zip", listOf("Nintendo Super Nintendo", "Roms")))
        assertEquals(recognised("gamecube", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("game.7z", listOf("Nintendo Game Cube")))
        assertTrue(PlatformRecognition.decide("game.zip", listOf("Downloads")) is PlatformRecognitionResult.NeedsPlatform)
    }

    @Test
    fun `hostile and oversized folder names never match`() {
        assertNull(PlatformRecognition.folderPlatform("p\u0000sx"))
        assertNull(PlatformRecognition.folderPlatform("\u202Epsx"))
        // The filter itself refuses control and bidirectional characters, not only the final lookup.
        for (bad in listOf("\u202Epsx", "ps\u2066x", "psx\u200F", "p\u0007sx")) assertNull(bad, PlatformRecognition.normaliseFolder(bad))
        assertNull(PlatformRecognition.folderPlatform("psx" + " ".repeat(PlatformRecognition.MAX_FOLDER_NAME_LENGTH)))
        assertNull(PlatformRecognition.folderPlatform(""))
    }

    @Test
    fun `files without a usable extension need a platform`() {
        for (name in listOf("README", ".hidden", "trailing.", "")) {
            assertEquals(name, PlatformRecognitionResult.NeedsPlatform(emptyList()), PlatformRecognition.decide(name, listOf("psx")))
        }
    }

    @Test
    fun `an extension ordinary files or a second system also use needs that system's folder`() {
        // Markdown and Visual Basic files are never games on their own (table revision 3).
        for (name in listOf("README.md", "Module.vb", "setup.exe", "doom2.wad", "game.cci", "game.lnx", "disc.cdi")) {
            assertTrue(name, PlatformRecognition.decide(name, listOf("Downloads")) is PlatformRecognitionResult.NeedsPlatform)
        }
        val wad = PlatformRecognition.decide("doom2.wad", emptyList()) as PlatformRecognitionResult.NeedsPlatform
        assertEquals(listOf("doom", "wii"), wad.candidates)
        assertEquals(recognised("doom", PlatformEvidenceTier.FolderAndExtension), PlatformRecognition.decide("doom2.wad", listOf("Doom")))
        assertEquals(recognised("wii", PlatformEvidenceTier.FolderAndExtension), PlatformRecognition.decide("channel.wad", listOf("wii")))
        assertEquals(recognised("mega-drive", PlatformEvidenceTier.FolderAndExtension), PlatformRecognition.decide("sonic.md", listOf("Sega Genesis")))
        assertEquals(recognised("atari-lynx", PlatformEvidenceTier.FolderAndExtension), PlatformRecognition.decide("game.lnx", listOf("lynx")))
        assertEquals(recognised("c64", PlatformEvidenceTier.FolderAndExtension), PlatformRecognition.decide("game.lnx", listOf("Commodore 64")))
    }

    @Test
    fun `systems beyond any one library are recognised by folder and format`() {
        val expected = mapOf(
            ("game.d64" to "Commodore 64") to "c64", ("game.d64" to "64dd") to "nintendo-64dd",
            ("game.tap" to "ZX Spectrum") to "zx-spectrum", ("game.z80" to "Downloads") to "zx-spectrum",
            ("game.adf" to "Amiga 1200") to "amiga", ("game.wux" to "Wii U") to "wii-u",
            ("game.xiso" to "Downloads") to "xbox", ("game.ch8" to "Downloads") to "chip-8",
            ("game.p8" to "pico8") to "pico-8", ("game.rpk" to "TI-99") to "ti-99", ("game.dsk" to "msx2") to "msx",
            ("game.a52" to "Downloads") to "atari-5200", ("game.sgx" to "supergrafx") to "supergrafx",
        )
        for ((file, platform) in expected) {
            val result = PlatformRecognition.decide(file.first, listOf(file.second))
            assertEquals(file.toString(), platform, (result as? PlatformRecognitionResult.Recognised)?.platformId)
        }
    }

    /** INV-811: SuperGrafx plays PC Engine HuCards, so a .pce in its folder is SuperGrafx; elsewhere .pce stays PC Engine. */
    @Test
    fun `a pce file in a SuperGrafx folder is SuperGrafx and stays PC Engine elsewhere 1131`() {
        assertEquals(recognised("supergrafx", PlatformEvidenceTier.FolderAndExtension),
            PlatformRecognition.decide("Daimakai Mura (Japan).pce", listOf("supergrafx")))
        assertEquals(recognised("pc-engine", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("Bonk's Adventure (U).pce", listOf("Downloads")))
        assertEquals(recognised("pc-engine", PlatformEvidenceTier.SingleSystemExtension),
            PlatformRecognition.decide("Bonk's Adventure (U).pce", listOf("tg16")))
        // Another system's folder that does not play .pce still only flags the mismatch.
        val inNes = PlatformRecognition.decide("Bonk.pce", listOf("nes")) as PlatformRecognitionResult.Recognised
        assertEquals("pc-engine", inNes.platformId); assertEquals("nes", inNes.mismatchFolderPlatform)
    }

    @Test
    fun `registry version 4 registers every table system and keeps earlier versions`() {
        assertEquals(4, PlatformRegistry.REGISTRY_VERSION)
        assertEquals(PlatformTable.ENTRIES.map { it.platformId }.toSet(), PlatformRegistry.PLATFORM_IDS.toSet())
        assertEquals(1, PlatformRegistry.INTRODUCED["nes"])
        assertEquals(2, PlatformRegistry.INTRODUCED["mega-drive"])
        assertEquals(3, PlatformRegistry.INTRODUCED["playstation"])
        assertEquals(4, PlatformRegistry.INTRODUCED["c64"])
        assertEquals(37, PlatformRegistry.INTRODUCED.values.count { it <= 3 })
        assertTrue("genesis" !in PlatformRegistry.PLATFORM_IDS)
    }
}
