/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.persistence.RegisteredPlatforms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NewspaperConsoleArtTest {

    private fun assetsRoot(): File = SourceRule.directory(
        path = "src/main/assets",
        rule = "verify every console sprite path returned by NewspaperConsoleArt exists in bundled assets",
    )

    @Test
    fun mapsPlayStation3AndFlashAccuratelyNeverFallingBackToNes() {
        val nes = NewspaperConsoleArt.assetPathForPlatform("nes", "NES")
        val ps3 = NewspaperConsoleArt.assetPathForPlatform("playstation-3", "PlayStation 3")
        val flash = NewspaperConsoleArt.assetPathForPlatform("flash", "Adobe Flash")
        val snes = NewspaperConsoleArt.assetPathForPlatform("super-nintendo", "Super Nintendo")
        val n64 = NewspaperConsoleArt.assetPathForPlatform("nintendo-64", "Nintendo 64")
        val genesis = NewspaperConsoleArt.assetPathForPlatform("genesis", "Sega Genesis")
        val dreamcast = NewspaperConsoleArt.assetPathForPlatform("dreamcast", "Sega Dreamcast")

        assertEquals("time-machine/newspaper/consoles/nes.webp", nes)
        assertEquals("time-machine/newspaper/consoles/ps3.webp", ps3)
        assertEquals("time-machine/newspaper/consoles/snes.webp", snes)
        assertEquals("time-machine/newspaper/consoles/n64.webp", n64)
        assertEquals("time-machine/newspaper/consoles/genesis.webp", genesis)
        assertEquals("time-machine/newspaper/consoles/dreamcast.webp", dreamcast)
        assertEquals(TimeMachineAssetKeys.NP_ILLUS_CRT_TV, flash)
        assertNotEquals(nes, ps3)
        assertNotEquals(nes, flash)
        assertEquals(
            "time-machine/newspaper/consoles/arcade_modern.webp",
            NewspaperConsoleArt.assetPathForPlatform("sega-model-2"),
        )
        assertEquals(
            "time-machine/newspaper/consoles/arcade.webp",
            NewspaperConsoleArt.assetPathForPlatform("laserdisc"),
        )
        assertEquals(
            TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
            NewspaperConsoleArt.assetPathForPlatform("sharp-x68000"),
        )
    }

    @Test
    fun systemDisplayNameMatchingAvoidsSubstringCollisions() {
        val c = "time-machine/newspaper/consoles"
        assertEquals("$c/genesis.webp", NewspaperConsoleArt.assetPathForSystemName("Sega Genesis"))
        assertEquals("$c/genesis.webp", NewspaperConsoleArt.assetPathForSystemName("Sega Genesis Model 2"))
        assertEquals("$c/genesis.webp", NewspaperConsoleArt.assetPathForSystemName("Sega Genesis w/ Sonic"))
        assertEquals("$c/genesis.webp", NewspaperConsoleArt.assetPathForSystemName("Sega Genesis Mini"))
        assertEquals("$c/snes.webp", NewspaperConsoleArt.assetPathForSystemName("Super NES"))
        assertEquals("$c/nes.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Entertainment System"))
        assertEquals("$c/nes.webp", NewspaperConsoleArt.assetPathForSystemName("NES Action Set"))
        assertEquals("$c/psp.webp", NewspaperConsoleArt.assetPathForSystemName("PlayStation Portable"))
        assertEquals("$c/ps3_slim.webp", NewspaperConsoleArt.assetPathForSystemName("PS3 Slim"))
        assertEquals("$c/ps3.webp", NewspaperConsoleArt.assetPathForSystemName("PlayStation 3"))
        assertEquals("$c/switch_2.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Switch 2"))
        assertEquals("$c/switch_lite.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Switch Lite"))
        assertEquals("$c/switch.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Switch"))
        assertEquals("$c/wii_u.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Wii U"))
        assertEquals("$c/wii.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Wii"))
        assertEquals("$c/n3ds.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo 3DS"))
        assertEquals("$c/n2ds.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo 2DS"))
        assertEquals("$c/nds_lite.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo DS Lite"))
        assertEquals("$c/nds.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo DS"))
        assertEquals("$c/odyssey_2.webp", NewspaperConsoleArt.assetPathForSystemName("Magnavox Odyssey 2"))
        assertEquals("$c/odyssey_1972.webp", NewspaperConsoleArt.assetPathForSystemName("Magnavox Odyssey"))
        assertEquals("$c/super_famicom.webp", NewspaperConsoleArt.assetPathForSystemName("Super Famicom (JP)"))
        assertEquals("$c/famicom.webp", NewspaperConsoleArt.assetPathForSystemName("Famicom (Japan)"))
        assertEquals("$c/gba_sp.webp", NewspaperConsoleArt.assetPathForSystemName("Game Boy Advance SP"))
        assertEquals("$c/gba.webp", NewspaperConsoleArt.assetPathForSystemName("Game Boy Advance"))
        assertEquals("$c/gba.webp", NewspaperConsoleArt.assetPathForSystemName("GBA Micro"))
        assertEquals("$c/gameboy.webp", NewspaperConsoleArt.assetPathForSystemName("Nintendo Game Boy"))
        assertEquals("$c/n3ds.webp", NewspaperConsoleArt.assetPathForSystemName("Retroid Pocket Flip 2"))
    }

    @Test
    fun everyRegisteredPlatformResolvesToAnExistingAssetFile() {
        val root = assetsRoot()
        for (platformId in RegisteredPlatforms.ids) {
            val asset = NewspaperConsoleArt.assetPathForPlatform(platformId)
            val file = File(root, asset)
            assertTrue("Missing asset '$asset' for platformId='$platformId'", file.isFile && file.length() > 0L)
        }
    }

    @Test
    fun everyHistoricalYearShowcaseResolvesToExistingAssets() {
        val root = assetsRoot()
        for (year in 1958..2026) {
            val showcase = NewspaperConsoleArt.eraShowcaseForYear(year)
            assertTrue("Missing left asset ${showcase.leftAsset} for $year", File(root, showcase.leftAsset).isFile)
            assertTrue("Missing right asset ${showcase.rightAsset} for $year", File(root, showcase.rightAsset).isFile)
            assertTrue("Caption must include year $year", showcase.caption.contains(year.toString()))
        }
        val y2012 = NewspaperConsoleArt.eraShowcaseForYear(2012)
        assertEquals("time-machine/newspaper/consoles/ps_vita.webp", y2012.leftAsset)
        assertEquals("time-machine/newspaper/consoles/wii_u.webp", y2012.rightAsset)
    }

    @Test
    fun everyPopularSystemInYearAlmanacResolvesToAnExistingAssetFile() {
        val root = assetsRoot()
        val raw = SourceRule.structural(
            path = "src/main/assets/time-machine/year_almanac.json",
            rule = "verify every popularSystems entry in year_almanac.json resolves to a bundled console asset",
        )
        val blocks = Regex(""""popularSystems"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).findAll(raw)
        val nameRegex = Regex(""""name"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val seen = LinkedHashSet<String>()
        for (block in blocks) {
            for (m in nameRegex.findAll(block.groupValues[1])) {
                val name = m.groupValues[1].replace("\\\"", "\"").trim()
                if (name.isNotEmpty()) seen.add(name)
            }
        }
        assertTrue("Expected almanac popularSystems to be non-empty", seen.size >= 100)
        for (name in seen) {
            val asset = NewspaperConsoleArt.assetPathForSystemName(name)
            assertTrue("Missing asset '$asset' for system='$name'", File(root, asset).isFile)
        }
    }
}
