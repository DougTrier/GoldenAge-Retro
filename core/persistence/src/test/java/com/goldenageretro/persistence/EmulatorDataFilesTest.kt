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
import org.junit.Test

/** Emulator-created sidecars inside a game root must not become game cards or swallow real games. */
class EmulatorDataFilesTest {
    private val identity = "0".repeat(32)
    private val sdTitle = "n3ds/sdmc/Nintendo 3DS/$identity/$identity/title/00040000/00030700"
    private val nand = "n3ds/nand/data/$identity"

    private fun group(path: String): NonGameGroup? =
        PlatformRecognition.nonGame(path.substringAfterLast('/'),
            path.substringBeforeLast('/', "").split('/').reversed())

    @Test fun metadataSidecarsAreNotGamesButNamesContainingMetadataRemainPlayable() {
        assertEquals(NonGameGroup.GameData, group("$sdTitle/data/00000001.metadata"))
        assertEquals(NonGameGroup.GameData, group("Downloads/Archive.METADATA"))
        assertNull(group("n3ds/Archive.metadata.3ds"))
        assertNull(group("Downloads/metadata"))
    }

    @Test fun sdSaveArchivesAreIgnoredWithoutHidingInstalledTitleContent() {
        assertEquals(NonGameGroup.Save, group("$sdTitle/data/00000001/system2.dat"))
        assertEquals(NonGameGroup.Save, group("$sdTitle/data/00000001/profile"))
        assertNull(group("$sdTitle/content/00000000.app"))
        assertNull(group("n3ds/data/00000001/system2.dat"))
        assertNull(group(sdTitle.replace(identity, "not-an-identity") + "/data/00000001/profile"))
    }

    @Test fun nandSystemArchivesAreIgnoredWithoutHidingGamesInOtherNandFolders() {
        assertEquals(NonGameGroup.Save, group("$nand/sysdata/00010026/00000000/CEC/MBoxList____"))
        assertEquals(NonGameGroup.Save, group("$nand/extdata/00048000/F000000B/metadata"))
        assertEquals(NonGameGroup.Save, group("$nand/extdata/00048000/F000000B/user/gamecoin.dat"))
        assertNull(group("n3ds/nand/title/00040000/00030700/content/00000000.app"))
        assertNull(group("n3ds/nand/data/not-an-identity/sysdata/00010026/config"))
    }

    @Test fun shaderCacheAndSystemStateAreNotGamesButIdenticalNamesElsewhereRemainReviewable() {
        assertEquals(NonGameGroup.Shader, group("n3ds/shaders/opengl/transferable/0004000000030700.bin"))
        assertEquals(NonGameGroup.Shader, group("n3ds/shaders/opengl/precompiled/conventional/0004000000030700.BIN"))
        assertEquals(NonGameGroup.Configuration, group("n3ds/sysdata/play_time.bin"))
        assertEquals(NonGameGroup.Configuration, group("Nintendo 3DS/sysdata/mcu.dat"))
        assertNull(group("n3ds/0004000000030700.bin"))
        assertNull(group("n3ds/shaders/opengl/transferable/Game.bin"))
        assertNull(group("psx/sysdata/play_time.bin"))
        assertNull(group("n3ds/Game.3ds"))
        assertNull(group("Downloads/unknown-format"))
    }
    @Test fun sdSaveFilesDoNotDependOnTheUsersOuterFolderName() {
        for (parent in listOf("n3ds", "Games", "azahar")) {
            val title = "$parent/Nintendo 3DS/$identity/$identity/title/00040000/00030700"
            assertEquals(parent, NonGameGroup.Save, group("$title/data/00000001.bin"))
            assertNull(group("$title/content/00000000.app"))
        }
    }

    @Test fun untrustedOuterAncestorsLeaveStateReviewableRatherThanHidingIt() {
        for (outer in listOf("A".repeat(65), "---")) {
            assertNull(PlatformRecognition.nonGame("0004000000030700.bin",
                listOf("transferable", "opengl", "shaders", "n3ds", outer)))
            assertNull(PlatformRecognition.nonGame("play_time.bin", listOf("sysdata", "n3ds", outer)))
        }
    }

    @Test fun switchFirmwareNcaPacksAndKeysAreIgnoredWithoutHidingRealSwitchGames() {
        val fw = "Roms/8th Gen/Switch keys and Firmware/Firmware/Firmware.19.0.1"
        assertEquals(NonGameGroup.Bios, group("$fw/00b7c40c749108f42bdebad952179172.cnmt.nca"))
        assertEquals(NonGameGroup.Bios, group("$fw/0216bd3304abdc931246551f9bfa2020.nca"))
        assertEquals(NonGameGroup.Bios, group("switch/00b7c40c749108f42bdebad952179172.cnmt.nca"))
        assertEquals(NonGameGroup.Bios,
            group("switch/nand/system/Contents/registered/0216bd3304abdc931246551f9bfa2020.nca"))
        assertEquals(NonGameGroup.Bios, group("Roms/8th Gen/Switch keys and Firmware/prod.keys"))
        assertEquals(NonGameGroup.Bios, group("Roms/8th Gen/Switch keys and Firmware/title.keys"))
        assertNull(group("switch/Super Mario Wonder.nsp"))
        assertNull(group("switch/Zelda.xci"))
        assertNull(group("switch/Homebrew.nro"))
        assertNull(group("switch/0216bd3304abdc931246551f9bfa2020.nca"))
    }
}
