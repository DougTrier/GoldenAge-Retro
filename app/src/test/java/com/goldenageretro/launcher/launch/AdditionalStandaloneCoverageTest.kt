/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A usable native public interface must not disappear behind a RetroArch-only choice. */
class AdditionalStandaloneCoverageTest {
    @Test fun reviewedEditionsAreAvailableForTheirTestedPlatforms() {
        val expected = mapOf(
            "c64" to setOf("com.explusalpha.C64Emu"),
            "atari-lynx" to setOf("com.explusalpha.LynxEmu"),
            "wonderswan" to setOf("com.explusalpha.SwanEmu"),
            "pc-engine" to setOf("com.PceEmu"),
            "colecovision" to setOf("com.fms.colem"),
            "msx" to setOf("com.fms.fmsx"),
            "zx-spectrum" to setOf("com.fms.speccy", "app.usp", "de.rainerhock.eightbitwonders"),
            "nintendo-64" to setOf("io.github.gopher64.gopher64", "org.mupen64plusae.super64bit.free"),
            "arcade" to setOf("com.seleuco.mame4d2024", "com.seleuco.mame4droid"),
            "nes" to setOf("com.fms.ines", "com.portableandroid.classicboyLite", "com.androidemu.nes"),
            "gameboy" to setOf("com.fms.vgb", "com.fastemulator.gbcfree", "it.dbtecno.pizzaboy"),
            "gameboy-advance" to setOf("com.fastemulator.gbafree", "it.dbtecno.pizzaboygba", "com.sky.SkyEmu"),
            "v-smile" to setOf("com.dsmile.emulator"),
            "xbox" to setOf("com.rfandango.haku_x"),
            "virtual-boy" to setOf("com.simongellis.vvb"),
            "arcadia-2001" to setOf("com.amigan.droidarcadia"),
            "nintendo-3ds" to setOf("io.github.azaharplus.android", "com.panda3ds.pandroid", "com.antutu.ABenchMark"),
            "nintendo-ds" to setOf("com.hydra.noods"),
            "atari-st" to setOf("com.RetroSoft.Hataroid"),
            "saturn" to setOf("org.devmiyax.yabasanshioro2"),
            "tic-80" to setOf("com.nesbox.tic"),
            "playstation-2" to setOf("xyz.aethersx2.android"),
            "super-nintendo" to setOf("com.emulator.box.aio", "com.explusalpha.Snes9x"),
            "playstation" to setOf("com.emulator.box.aio"),
            "playstation-3" to setOf("com.armsx3", "aenu.aps3e"),
            "xbox-360" to setOf("xendroid.compose"),
            "scummvm" to setOf("org.scummvm.scummvm"),
            "j2me" to setOf("ru.playsoftware.j2meloader", "ru.woesss.j2meloader"),
            "symbian" to setOf("com.github.eka2l1"),
        )
        for ((platform, packages) in expected) {
            val actual = EmulatorRoutes.forSystem(platform).map { it.packageName }.toSet()
            assertTrue("$platform is missing ${packages - actual}", actual.containsAll(packages))
        }
    }

    @Test fun gbaDsUsesItsPublicRomEntryWithoutReplacingTheWarmGameTask() {
        val pkg = "io.github.kyannon.gbads"
        val route = EmulatorRoutes.forSystem("gameboy-advance").single { it.packageName == pkg }
        assertEquals("gbads.rom", route.id)
        assertEquals("io.github.kyannon.gbads.LauncherActivity", route.activity)
        val handoff = route.handoff as Handoff.ExtraLink
        assertEquals("android.intent.action.VIEW", handoff.action)
        assertEquals("rom", handoff.extra)
        assertEquals(true, handoff.path)
        assertEquals(false, handoff.clearTask)
        assertEquals(FormatAnswer.Supported, route.formats.answer("gba"))
        assertTrue("GBA DS uses two screens for GBA; it is not a Nintendo DS emulator",
            EmulatorRoutes.forSystem("nintendo-ds").none { it.packageName == pkg })
    }

    @Test fun eka2l1TakesItsNativeLaunchFileAndNeverTreatsAnInstallerAsAPlayableGame() {
        val route = EmulatorRoutes.forSystem("symbian").single { it.packageName == "com.github.eka2l1" }
        assertEquals("eka2l1.file", route.id)
        assertEquals("com.github.eka2l1.emu.EmulatorActivity", route.activity)
        val handoff = route.handoff as Handoff.ViewData
        assertEquals("application/json", handoff.mimeType)
        assertEquals("json", handoff.requiredExtension)
        assertEquals(true, handoff.clipData)
        assertEquals(false, handoff.path)
        assertEquals(false, handoff.clearTask)
        assertEquals(FormatAnswer.Supported, route.formats.answer("json"))
        for (extension in listOf("sis", "sisx", "blz")) {
            assertEquals(FormatAnswer.Unsupported, route.formats.answer(extension))
        }
    }

    @Test fun aNativeEngineFailureDoesNotRemoveNesoidsPublicPathContract() {
        val route = EmulatorRoutes.forSystem("nes").single { it.packageName == "com.androidemu.nes" }
        assertEquals("nesoid.path", route.id)
        assertEquals("com.androidemu.nes.EmulatorActivity", route.activity)
        val handoff = route.handoff as Handoff.ViewData
        assertEquals(true, handoff.path)
        assertEquals(true, handoff.bare)
        assertEquals(false, handoff.clearTask)
        assertEquals(FormatAnswer.Supported, route.formats.answer("nes"))
    }

    @Test fun emuBoxUsesOnlyItsOwnPublicActivityForEachPlatform() {
        val snes = EmulatorRoutes.forSystem("super-nintendo").single { it.packageName == "com.emulator.box.aio" }
        val psx = EmulatorRoutes.forSystem("playstation").single { it.packageName == "com.emulator.box.aio" }
        assertEquals("com.emubox.s.sens.StartSnes", snes.activity)
        assertEquals("com.emubox.p.ADGKraOz", psx.activity)
        assertEquals(true, (snes.handoff as Handoff.ExtraLink).clearTask)
        assertEquals(false, (psx.handoff as Handoff.ExtraLink).clearTask)
        assertEquals(mapOf("SAVESLOT" to 0), snes.handoff.integers)
        assertEquals(mapOf("SAVESLOT" to 0), psx.handoff.integers)
    }

    @Test fun mameAndGopherKeepTheirPublicActivitiesAndNativeExitBoundary() {
        for ((pkg, activity) in mapOf(
            "com.seleuco.mame4d2024" to "com.seleuco.mame4droid.MAME4droid",
            "com.seleuco.mame4droid" to "com.seleuco.mame4droid.MAME4droid",
            "io.github.gopher64.gopher64" to "io.github.gopher64.gopher64.SlintActivity",
        )) {
            val route = EmulatorRoutes.ALL.single { it.packageName == pkg }
            assertEquals(activity, route.activity)
            val handoff = route.handoff as Handoff.ViewData
            assertEquals(false, handoff.path)
            assertEquals(false, handoff.clearTask)
        }
    }
}
