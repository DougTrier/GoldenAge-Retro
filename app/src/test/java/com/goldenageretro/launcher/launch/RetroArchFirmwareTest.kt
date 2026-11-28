/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.launcher.SourceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Baseline 1050 (INV-630): the BIOS files RetroArch cores declare they cannot start without, and only those. */
class RetroArchFirmwareTest {
    @Test fun onlyTheCoresThatDeclareABiosRequiredHaveOne() {
        assertEquals(listOf("saturn_bios.bin"), RetroArchFirmware.requirement("yabasanshiro")!!.files)
        assertEquals(listOf("PPSSPP/ppge_atlas.zim"), RetroArchFirmware.requirement("ppsspp")!!.files)
        val ps1 = RetroArchFirmware.requirement("swanstation")!!
        assertTrue("one of the five is enough", ps1.anyOf)
        assertEquals(setOf("scph5500.bin", "scph5501.bin", "scph5502.bin", "psxonpsp660.bin", "ps1_rom.bin"), ps1.files.toSet())
        // Every file these cores list is optional in their core-info: never named, never a refusal.
        for (core in listOf("pcsx_rearmed", "mgba", "gambatte", "genesis_plus_gx", "picodrive", "mednafen_pce_fast", "flycast",
                "melonds", "fceumm", "handy", "snes9x", "stella", "mupen64plus_next_gles3", "fbneo")) {
            assertNull("$core declares no BIOS required", RetroArchFirmware.requirement(core))
        }
    }

    /** INV-809: the IMP-32.23 cores that need a system file say so before launch, from their own core-info files. */
    @Test fun theAddedCoresThatNeedASystemFileAreNamed1129() {
        assertEquals(listOf("colecovision.rom"), RetroArchFirmware.requirement("gearcoleco")!!.files)
        val intv = RetroArchFirmware.requirement("freeintv")!!
        assertEquals(setOf("exec.bin", "grom.bin"), intv.files.toSet()); assertTrue("both are needed", !intv.anyOf)
        assertEquals(listOf("grom.bin"), RetroArchFirmware.missing(intv, setOf("exec.bin")))
        assertTrue(RetroArchFirmware.requirement("o2em")!!.anyOf)
        assertNull("one Odyssey 2 image is enough", RetroArchFirmware.missing(RetroArchFirmware.requirement("o2em")!!, setOf("o2rom.bin")))
        assertEquals(listOf("pcfx.rom"), RetroArchFirmware.requirement("mednafen_pcfx")!!.files)
        assertNull("either Kickstart starts a game", RetroArchFirmware.missing(RetroArchFirmware.requirement("puae")!!, setOf("kick40068.A1200")))
        assertTrue(RetroArchFirmware.requirement("bluemsx") != null)
        // Their core-info files list nothing required, or only optional files.
        for (core in listOf("a5200", "prosystem", "atari800", "virtualjaguar", "vecx", "opera", "mednafen_vb", "pokemini",
                "gearsystem", "mednafen_supergrafx", "neocd", "vice_x64sc", "fuse", "cap32", "dosbox_pure")) {
            assertNull("$core declares no system file required", RetroArchFirmware.requirement(core))
        }
    }

    @Test fun aRequirementIsMetByItsFileOrOneOfItsFilesInAnyCase() {
        val saturn = RetroArchFirmware.requirement("yabasanshiro")!!
        assertEquals(listOf("saturn_bios.bin"), RetroArchFirmware.missing(saturn, emptySet()))
        assertNull(RetroArchFirmware.missing(saturn, setOf("SATURN_BIOS.BIN")))
        val ps1 = RetroArchFirmware.requirement("swanstation")!!
        assertEquals("all five named when none is there", 5, RetroArchFirmware.missing(ps1, setOf("other.bin"))!!.size)
        assertNull("one is enough", RetroArchFirmware.missing(ps1, setOf("scph5501.bin")))
        assertNull(RetroArchFirmware.missing(RetroArchFirmware.requirement("ppsspp")!!, setOf("ppsspp/ppge_atlas.zim")))
    }

    /** A missing file is named, never where to get one (Doug, 2026-10-28). */
    @Test fun theMessagesNameTheFileAndNothingElse() {
        val strings = SourceRule.structural("src/main/res/values/resources-bios1050.xml",
            rule = "the messages name the file and nothing else")
        for (name in listOf("bios1050_missing", "bios1050_missing_one_of")) {
            val text = strings.substringAfter("name=\"$name\">").substringBefore("</string>")
            assertTrue("$name names the core and the file", text.contains("%1\$s") && text.contains("%2\$s"))
            for (word in listOf("http", "download", "get it", "website", "find it", "buy")) {
                assertTrue("$name never sources a BIOS: $word", !text.lowercase().contains(word))
            }
        }
        // Since phase 4 (Q10) the checks are their own typed step, prepare(), which launchTraced runs before the
        // durable record; a JVM seam for GameLauncher would let a behaviour test replace this.
        val launcher = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/launch/GameLauncher.kt",
            until = "a JVM seam for GameLauncher's preparation")
        // A function's body ends at its own closing brace, the first one at the class's member indent.
        val end = "\n    }\n"
        val preparation = launcher.substringAfter("private suspend fun prepare(").substringBefore(end)
        assertTrue("checked in the preparation", preparation.contains("RetroArchFirmware.requirement(core)"))
        val traced = launcher.substringAfter("private suspend fun launchTraced(").substringBefore(end)
        assertTrue("checked before anything is prepared",
            traced.indexOf("prepare(target, ") in 1 until traced.indexOf("launches.prepare(LaunchRequest("))
        assertTrue("an unread folder checks nothing", launcher.contains("biosFiles(needs.files) } ?: return@let"))
    }
}
