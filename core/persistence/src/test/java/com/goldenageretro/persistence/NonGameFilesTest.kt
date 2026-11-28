/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NonGameFilesTest {

    private fun ignored(name: String, vararg folders: String) = PlatformRecognition.nonGame(name, folders.toList())

    @Test
    fun `every group is recognised wherever the file is`() {
        val expected = mapOf(
            "cover.PNG" to NonGameGroup.Image, "README.md" to NonGameGroup.Document, "Game.srm" to NonGameGroup.Save,
            "Game.state3" to NonGameGroup.Save, "Game.st0" to NonGameGroup.Save, "Game.ds9" to NonGameGroup.Save,
            "crt.slangp" to NonGameGroup.Shader, "retroarch.cfg" to NonGameGroup.Configuration,
            "disc.sbi" to NonGameGroup.DiscSubchannel, "tune.sid" to NonGameGroup.Music, "intro.mp4" to NonGameGroup.Video,
            "setup.apk" to NonGameGroup.Installer, "list.m3u8" to NonGameGroup.Playlist, "link.url" to NonGameGroup.Shortcut,
        )
        for ((name, group) in expected) {
            assertEquals(name, group, ignored(name, "Downloads"))
            assertEquals(name, group, ignored(name, "snes", "Roms"))
        }
    }

    /** Doug, 2026-09-27: BIOS files were listed as games needing a system. */
    @Test
    fun `bios files are ignored by tag, by name and in a bios folder, even inside a system folder`() {
        assertEquals(NonGameGroup.Bios, ignored("[BIOS] Nintendo Game Boy Boot ROM (World) (Rev 1).gb", "gb", "Roms"))
        assertEquals(NonGameGroup.Bios, ignored("SCPH1001.BIN", "psx"))
        assertEquals(NonGameGroup.Bios, ignored("gba_bios.bin", "Downloads"))
        assertEquals(NonGameGroup.Bios, ignored("anything.bin", "BIOS", "Roms"))
        assertEquals(NonGameGroup.Bios, ignored("neogeo.zip", "arcade"))
        assertEquals("a game that merely mentions a BIOS stays a game", null, ignored("BIOS Fear (USA).nes", "nes"))
        assertEquals(null, ignored("Tetris (World).gb", "gb", "Roms"))
    }

    /**
     * INV-611, Thor 2026-10-25: PS3 games copied as folders put 24,170 of their own files under Needs a system. A game
     * folder's data and the PS3 marker files are game data; the games beside them, and a file merely named like the
     * folders, stay games.
     */
    @Test
    fun `a console game's own data folder and markers are game data, never games`() {
        // Disc layout: <game>/PS3_GAME/USRDIR/...; PSN layout: <game>/USRDIR/...; PSP: <game>/PSP_GAME/USRDIR/...
        assertEquals(NonGameGroup.GameData, ignored("EBOOT.BIN", "USRDIR", "PS3_GAME", "Game (USA)", "ps3", "Games"))
        assertEquals(NonGameGroup.GameData, ignored("stage01.xxx", "DataPS3", "USRDIR", "Game (USA)", "ps3"))
        assertEquals(NonGameGroup.GameData, ignored("intro.bik", "movies", "USRDIR", "Game", "ps3"))
        assertEquals(NonGameGroup.GameData, ignored("ICON0.PNG", "PS3_GAME", "Game", "ps3"))
        assertEquals(NonGameGroup.GameData, ignored("data.bin", "USRDIR", "PSP_GAME", "Game", "psp"))
        assertEquals(NonGameGroup.GameData, ignored("PS3UPDAT.PUP", "PS3_UPDATE", "Game"))
        assertEquals(NonGameGroup.GameData, ignored("TROPHY.TRP", "NPWR00000_00", "TROPDIR", "Game"))
        // The PS3 markers beside a game folder's data.
        for (name in listOf("PARAM.SFO", "PS3_DISC.SFB", "ICON1.PAM", "SND0.AT3", "PS3LOGO.DAT")) {
            assertEquals(name, NonGameGroup.GameData, ignored(name, "Game (USA)", "ps3", "Games"))
        }
        // Deepest real layout seen: eight folders up still reaches USRDIR.
        assertEquals(NonGameGroup.GameData,
            ignored("x.bin", "f", "e", "d", "c", "b", "a", "USRDIR", "PS3_GAME", "Game", "ps3", "Games"))
        assertEquals("a PS3 image beside them stays a game", null, ignored("Game (USA).iso", "ps3", "Games"))
        assertEquals("a disc's own .bin outside a game folder stays a game", null, ignored("Game (USA).bin", "psx"))
        assertEquals("a game merely named like the folder stays a game", null, ignored("USRDIR.nes", "nes"))
        assertEquals("another .dat stays reviewable", null, ignored("game.dat", "Downloads"))
    }

    @Test
    fun `operating system companions are ignored even inside a system folder`() {
        for (name in listOf("._Super Mario World.sfc", "._game.z64", ".DS_Store", "Thumbs.db", "desktop.ini")) {
            assertEquals(name, NonGameGroup.SystemFile, ignored(name, "snes"))
        }
    }

    /** Thor physical407: Android's marker is not a game or a command to hide sibling games. */
    @Test
    fun `Android media markers are ignored without swallowing lookalike games`() {
        for (name in listOf(".nomedia", ".NOMEDIA")) {
            assertEquals(name, NonGameGroup.SystemFile, ignored(name, "snes"))
            assertEquals(name, NonGameGroup.SystemFile, ignored(name, "Downloads"))
        }
        assertNull(ignored(".nomedia.nes", "nes"))
        assertNull(ignored(".nomedia-backup", "Downloads"))
        assertNull(ignored(".hidden", "Downloads"))
        assertNull(ignored("Kart.sfc", "snes"))
    }

    @Test
    fun `a system folder whose system natively uses the extension keeps the file a game`() {
        assertNull(ignored("cart.png", "pico8"))
        assertNull(ignored("tape.wav", "oric"))
        assertNull(ignored("sonic.md", "Sega Genesis"))
        // Another system's folder does not: a PNG in a SNES folder is still art.
        assertEquals(NonGameGroup.Image, ignored("cart.png", "snes"))
        assertEquals(NonGameGroup.Document, ignored("notes.md", "Downloads"))
    }

    @Test
    fun `games, descriptors, tracks and archives are never on the list`() {
        val single = PlatformTable.ENTRIES.flatMap { it.singleSystemExtensions }.toSet()
        assertTrue((NonGameFiles.EXTENSIONS.keys intersect single).toString(), (NonGameFiles.EXTENSIONS.keys intersect single).isEmpty())
        for (ext in listOf(".cue", ".gdi", ".m3u", ".ccd", ".mds", ".toc", ".bin", ".img", ".iso", ".chd", ".zip", ".7z", ".st", ".dat")) {
            assertNull(ext, NonGameFiles.EXTENSIONS[ext])
            assertNull(ext, ignored("game$ext", "Downloads"))
        }
        for (name in listOf("Super Mario World.sfc", "game.gb", "game.nes", "game.iso", "README")) assertNull(name, ignored(name))
    }

    @Test
    fun `hostile or oversized names are never ignored and stay reviewable`() {
        assertNull(ignored("cover${String(Character.toChars(0x202E))}.png"))
        assertNull(ignored("co\u0000ver.png"))
        assertNull(ignored("a".repeat(PlatformRecognition.MAX_FILE_NAME_LENGTH) + ".png"))
        assertNull(ignored(""))
    }
}
