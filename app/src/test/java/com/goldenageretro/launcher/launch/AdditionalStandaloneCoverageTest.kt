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
            "nintendo-64" to setOf("io.github.gopher64.gopher64", "org.mupen64plusae.super64bit.free",
                "com.phobos.emulator", "com.omnidroid"),
            "arcade" to setOf("com.seleuco.mame4d2024", "com.seleuco.mame4droid"),
            "nes" to setOf("com.fms.ines", "com.portableandroid.classicboyLite", "com.androidemu.nes",
                "com.phobos.emulator", "com.omnidroid", "io.github.nixxou.zaxnes"),
            "gameboy" to setOf("com.fms.vgb", "com.fastemulator.gbcfree", "it.dbtecno.pizzaboy"),
            "gameboy-advance" to setOf("com.fastemulator.gbafree", "it.dbtecno.pizzaboygba", "com.sky.SkyEmu",
                "com.phobos.emulator"),
            "mega-drive" to setOf("com.phobos.emulator"),
            "v-smile" to setOf("com.dsmile.emulator"),
            "xbox" to setOf("com.rfandango.haku_x"),
            "virtual-boy" to setOf("com.simongellis.vvb"),
            "arcadia-2001" to setOf("com.amigan.droidarcadia"),
            "nintendo-3ds" to setOf("io.github.azaharplus.android", "com.panda3ds.pandroid", "com.antutu.ABenchMark"),
            "nintendo-ds" to setOf("com.hydra.noods"),
            "atari-st" to setOf("com.RetroSoft.Hataroid"),
            "saturn" to setOf("org.devmiyax.yabasanshioro2"),
            "tic-80" to setOf("com.nesbox.tic"),
            "playstation-2" to setOf("xyz.aethersx2.android", "com.sbro.emucorex", "com.sbro.emucorex.v064"),
            "super-nintendo" to setOf("com.emulator.box.aio", "com.explusalpha.Snes9x",
                "com.phobos.emulator", "com.omnidroid"),
            "playstation" to setOf("com.emulator.box.aio", "com.nanodata.armsx", "com.phobos.emulator",
                "com.omnidroid", "com.sbro.emucorer", "com.sbro.emucorer.parallel022"),
            "psp" to setOf("com.phobos.emulator", "com.sbro.emucorea", "com.sbro.emucorea.parallel023"),
            "playstation-3" to setOf("com.armsx3", "aenu.aps3e"),
            "xbox-360" to setOf("xendroid.compose", "emu.x360mobile.com", "xendroid.compose.fork"),
            "switch" to setOf("dev.igawa6.edenduo"),
            "sega-model-2" to setOf("io.github.keisho_emu.keisho"),
            "sega-model-3" to setOf("io.github.keisho_emu.keisho"),
            "amiga" to setOf("atua.anddev.uae4arm"),
            "flash" to setOf("rs.ruffle"),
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

    @Test fun build28VerifiedEditionsKeepExactPublicContractsAndExcludeUnroutablePsx2() {
        val x360 = EmulatorRoutes.forSystem("xbox-360").single { it.packageName == "emu.x360mobile.com" }
        assertEquals("x360-mobile.view", x360.id)
        assertEquals("jp.xenia.emulator.FrontendLaunchActivity", x360.activity)
        val x360Handoff = x360.handoff as Handoff.ViewData
        assertEquals(false, x360Handoff.path)
        assertEquals(true, x360Handoff.clipData)
        assertEquals(FormatAnswer.Supported, x360.formats.answer("xex"))

        val phobos = EmulatorRoutes.forSystem("nes").single { it.packageName == "com.phobos.emulator" }
        assertEquals("phobos.uri", phobos.id)
        val phobosHandoff = phobos.handoff as Handoff.ExtraLink
        assertEquals("android.intent.action.MAIN", phobosHandoff.action)
        assertEquals("uri", phobosHandoff.extra)
        assertEquals(false, phobosHandoff.path)

        val keisho = EmulatorRoutes.forSystem("sega-model-2").single { it.packageName == "io.github.keisho_emu.keisho" }
        assertEquals("keisho.view", keisho.id)
        assertEquals(setOf("sega-model-2", "sega-model-3"), keisho.systems)
        val keishoHandoff = keisho.handoff as Handoff.ViewData
        assertEquals(true, keishoHandoff.path)
        assertEquals(false, keishoHandoff.bare)

        val uae = EmulatorRoutes.forSystem("amiga").single { it.packageName == "atua.anddev.uae4arm" }
        assertEquals("uae4arm.uae", uae.id)
        val uaeHandoff = uae.handoff as Handoff.ViewData
        assertEquals("uae", uaeHandoff.requiredExtension)
        assertEquals(true, uaeHandoff.path)
        assertEquals(false, uaeHandoff.bare)

        val ruffle = EmulatorRoutes.forSystem("flash").single { it.packageName == "rs.ruffle" }
        assertEquals("ruffle.view", ruffle.id)
        assertEquals("application/x-shockwave-flash", (ruffle.handoff as Handoff.ViewData).mimeType)

        for (pkg in listOf("com.sbro.emucorex", "com.sbro.emucorex.v064")) {
            val emucorex = EmulatorRoutes.forSystem("playstation-2").single { it.packageName == pkg }
            assertEquals("com.sbro.emucorex.MainActivityDefault", emucorex.activity)
            val handoff = emucorex.handoff as Handoff.ExtraLink
            assertEquals("android.intent.action.MAIN", handoff.action)
            assertEquals("com.sbro.emucorex.extra.GAME_PATH", handoff.extra)
            assertEquals(false, handoff.path)
        }

        val edenDuo = EmulatorRoutes.forSystem("switch").single { it.packageName == "dev.igawa6.edenduo" }
        assertEquals("android.nfc.action.TECH_DISCOVERED", (edenDuo.handoff as Handoff.ViewData).action)

        assertTrue("PSX2 has no public launch route",
            EmulatorRoutes.ALL.none { it.packageName == "com.izzy2lost.psx2" })
    }
    @Test fun uae4armRequiresAConfigurationInsteadOfOfferingRawDisksOrArchives() {
        val route = EmulatorRoutes.forSystem("amiga").single { it.id == "uae4arm.uae" }
        assertEquals(FormatAnswer.Supported, route.formats.answer("uae"))
        for (extension in setOf("adf", "adz", "dms", "hdz", "ipf", "hdf", "lha", "rp9", "fdi") +
            RouteFormats.ARCHIVES) {
            assertEquals(extension, FormatAnswer.Unsupported, route.formats.answer(extension))
        }
    }

}
