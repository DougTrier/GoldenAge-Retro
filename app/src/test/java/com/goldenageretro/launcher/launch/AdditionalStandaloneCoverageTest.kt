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
            "c64" to setOf("com.explusalpha.C64Emu", "de.rainerhock.eightbitwonders", "com.omnidroid"),
            "vic-20" to setOf("de.rainerhock.eightbitwonders"),
            "commodore-pet" to setOf("de.rainerhock.eightbitwonders"),
            "atari-lynx" to setOf("com.explusalpha.LynxEmu", "com.omnidroid"),
            "atari-2600" to setOf("com.explusalpha.A2600Emu", "com.phobos.emulator", "com.omnidroid"),
            "atari-5200" to setOf("com.omnidroid"),
            "atari-7800" to setOf("com.omnidroid"),
            "atari-8bit" to setOf("com.omnidroid"),
            "atari-jaguar" to setOf("com.omnidroid"),
            "wonderswan" to setOf("com.explusalpha.SwanEmu", "com.phobos.emulator", "com.omnidroid"),
            "wonderswan-color" to setOf("com.explusalpha.SwanEmu", "com.phobos.emulator", "com.omnidroid"),
            "pc-engine" to setOf("com.PceEmu", "com.phobos.emulator", "com.omnidroid"),
            "pc-engine-cd" to setOf("com.PceEmu", "com.phobos.emulator", "com.omnidroid"),
            "supergrafx" to setOf("com.PceEmu", "com.phobos.emulator"),
            "colecovision" to setOf("com.fms.colem", "com.explusalpha.MsxEmu", "com.phobos.emulator",
                "com.omnidroid"),
            "msx" to setOf("com.fms.fmsx", "com.explusalpha.MsxEmu", "com.phobos.emulator", "com.omnidroid"),
            "zx-spectrum" to setOf("com.fms.speccy", "app.usp", "de.rainerhock.eightbitwonders",
                "com.phobos.emulator"),
            "nintendo-64" to setOf("io.github.gopher64.gopher64", "org.mupen64plusae.super64bit.free",
                "com.phobos.emulator", "com.omnidroid"),
            "nintendo-64dd" to setOf("com.joeysretro.joey64", "com.phobos.emulator"),
            "arcade" to setOf("com.seleuco.mame4d2024", "com.seleuco.mame4droid", "com.omnidroid"),
            "nes" to setOf("com.fms.ines", "com.portableandroid.classicboyLite", "com.androidemu.nes",
                "com.phobos.emulator", "com.omnidroid", "io.github.nixxou.zaxnes"),
            "famicom-disk" to setOf("com.explusalpha.NesEmu", "com.fms.ines", "com.phobos.emulator"),
            "gameboy" to setOf("com.fms.vgb", "com.fastemulator.gbcfree", "it.dbtecno.pizzaboy",
                "com.sky.SkyEmu", "com.phobos.emulator", "com.omnidroid"),
            "gameboy-color" to setOf("com.fms.vgb", "com.fastemulator.gbcfree", "it.dbtecno.pizzaboy",
                "com.sky.SkyEmu", "com.phobos.emulator", "com.omnidroid"),
            "gameboy-advance" to setOf("com.fastemulator.gbafree", "it.dbtecno.pizzaboygba", "com.sky.SkyEmu",
                "com.hydra.noods", "com.phobos.emulator", "com.omnidroid"),
            "sg-1000" to setOf("com.explusalpha.MdEmu", "com.explusalpha.MsxEmu", "com.phobos.emulator",
                "com.omnidroid"),
            "master-system" to setOf("com.explusalpha.MdEmu", "com.phobos.emulator", "com.omnidroid",
                "it.dbtecno.pizzaboyscbasic"),
            "game-gear" to setOf("com.explusalpha.MdEmu", "com.phobos.emulator", "com.omnidroid",
                "it.dbtecno.pizzaboyscbasic"),
            "mega-drive" to setOf("com.explusalpha.MdEmu", "com.phobos.emulator", "com.omnidroid",
                "it.dbtecno.pizzaboyscbasic"),
            "sega-cd" to setOf("com.explusalpha.MdEmu", "com.phobos.emulator", "com.omnidroid"),
            "sega-32x" to setOf("com.phobos.emulator", "com.omnidroid"),
            "naomi" to setOf("com.flycast.emulator"),
            "atomiswave" to setOf("com.flycast.emulator"),
            "neo-geo-cd" to setOf("com.phobos.emulator"),
            "neo-geo-pocket" to setOf("com.explusalpha.NgpEmu", "com.phobos.emulator", "com.omnidroid"),
            "neo-geo-pocket-color" to setOf("com.explusalpha.NgpEmu", "com.phobos.emulator", "com.omnidroid"),
            "3do" to setOf("com.omnidroid"),
            "cd-i" to setOf("com.omnidroid"),
            "apple-ii" to setOf("com.omnidroid"),
            "dos" to setOf("com.omnidroid"),
            "v-smile" to setOf("com.dsmile.emulator", "com.vsmileemu.android"),
            "xbox" to setOf("com.rfandango.haku_x"),
            "virtual-boy" to setOf("com.simongellis.vvb"),
            "arcadia-2001" to setOf("com.amigan.droidarcadia"),
            "nintendo-3ds" to setOf("io.github.azaharplus.android", "com.panda3ds.pandroid",
                "com.antutu.ABenchMark", "com.omnidroid"),
            "nintendo-ds" to setOf("com.hydra.noods", "com.sky.SkyEmu", "com.omnidroid"),
            "atari-st" to setOf("com.RetroSoft.Hataroid"),
            "saturn" to setOf("org.devmiyax.yabasanshioro2", "com.omnidroid"),
            "tic-80" to setOf("com.nesbox.tic"),
            "playstation-2" to setOf("xyz.aethersx2.android", "com.sbro.emucorex", "com.sbro.emucorex.v064",
                "com.omnidroid"),
            "super-nintendo" to setOf("com.emulator.box.aio", "com.explusalpha.Snes9x",
                "com.phobos.emulator", "com.omnidroid"),
            "playstation" to setOf("com.emulator.box.aio", "com.nanodata.armsx", "com.phobos.emulator",
                "com.omnidroid", "com.sbro.emucorer", "com.sbro.emucorer.parallel022"),
            "psp" to setOf("com.phobos.emulator", "com.omnidroid", "com.sbro.emucorea",
                "com.sbro.emucorea.parallel023"),
            "playstation-3" to setOf("com.armsx3", "aenu.aps3e", "com.omnidroid"),
            "xbox-360" to setOf("xendroid.compose", "emu.x360mobile.com", "xendroid.compose.fork"),
            "switch" to setOf("dev.igawa6.edenduo", "com.omnidroid"),
            "sega-model-2" to setOf("io.github.keisho_emu.keisho"),
            "sega-model-3" to setOf("io.github.keisho_emu.keisho"),
            "amiga" to setOf("atua.anddev.uae4arm", "com.blitterstudio.amiberry"),
            "amiga-cd32" to setOf("com.blitterstudio.amiberry"),
            "cdtv" to setOf("com.blitterstudio.amiberry"),
            "flash" to setOf("rs.ruffle", "io.navivani.swiff", "com.issess.flashplayer"),
            "scummvm" to setOf("org.scummvm.scummvm"),
            "j2me" to setOf("ru.playsoftware.j2meloader", "ru.woesss.j2meloader"),
            "symbian" to setOf("com.github.eka2l1", "com.github.eka2l1.dualstick"),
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

    @Test fun backupFallbacksAndMultiSystemDisambiguationKeepExactPublicContracts() {
        val phobos = EmulatorRoutes.forSystem("master-system").single { it.packageName == "com.phobos.emulator" }
        val phobosHandoff = phobos.handoff as Handoff.ExtraLink
        assertEquals("system", phobosHandoff.systemExtra)
        assertEquals("fds", phobosHandoff.systemNames["famicom-disk"])
        assertEquals("n64dd", phobosHandoff.systemNames["nintendo-64dd"])

        val omnidroid = EmulatorRoutes.forSystem("atari-7800").single { it.packageName == "com.omnidroid" }
        val omnidroidHandoff = omnidroid.handoff as Handoff.ViewData
        assertEquals("SYSTEM", omnidroidHandoff.systemExtra)
        assertEquals("atari7800", omnidroidHandoff.systemNames["atari-7800"])
        assertEquals("pce", omnidroidHandoff.systemNames["pc-engine"])
        assertEquals("sms", omnidroidHandoff.systemNames["master-system"])
        assertEquals("dos", omnidroidHandoff.systemNames["dos"])
        assertEquals(omnidroid.systems, omnidroidHandoff.systemNames.keys)

        val amiberry = EmulatorRoutes.forSystem("amiga").single { it.packageName == "com.blitterstudio.amiberry" }
        assertEquals("amiberry.view", amiberry.id)
        assertEquals("com.blitterstudio.amiberry.ui.MainActivity", amiberry.activity)
        assertEquals(setOf("amiga", "amiga-cd32", "cdtv"), amiberry.systems)
        assertEquals(FormatAnswer.Supported, amiberry.formats.answer("adf"))
        assertEquals(FormatAnswer.Supported, amiberry.formats.answer("lha"))
        assertEquals(FormatAnswer.Supported, amiberry.formats.answer("chd"))

        val swiff = EmulatorRoutes.forSystem("flash").single { it.packageName == "io.navivani.swiff" }
        assertEquals("swiff.view", swiff.id)
        assertEquals("application/x-shockwave-flash", (swiff.handoff as Handoff.ViewData).mimeType)

        val ekaDual = EmulatorRoutes.forSystem("symbian").single { it.packageName == "com.github.eka2l1.dualstick" }
        assertEquals("eka2l1-dualstick.file", ekaDual.id)
        assertEquals("com.github.eka2l1.emu.EmulatorActivity", ekaDual.activity)
        assertEquals("json", (ekaDual.handoff as Handoff.ViewData).requiredExtension)
        for (extension in listOf("sis", "sisx", "blz")) {
            assertEquals(FormatAnswer.Unsupported, ekaDual.formats.answer(extension))
        }

        val vsmile = EmulatorRoutes.forSystem("v-smile").single { it.packageName == "com.vsmileemu.android" }
        assertEquals("vsmileemu.view", vsmile.id)
        assertEquals("com.vsmileemu.android.MainActivity", vsmile.activity)
        assertEquals(FormatAnswer.Supported, vsmile.formats.answer("bin"))

        val pizzaSc = EmulatorRoutes.forSystem("master-system")
            .single { it.packageName == "it.dbtecno.pizzaboyscbasic" }
        assertEquals("pizzaboy-sc-basic.uri", pizzaSc.id)
        assertEquals("rom_uri", (pizzaSc.handoff as Handoff.ExtraLink).extra)

        val swfPlayer = EmulatorRoutes.forSystem("flash").single { it.packageName == "com.issess.flashplayer" }
        assertEquals("swf-player-free.view", swfPlayer.id)
        assertEquals("com.issess.flashplayer.player.FlashPlayerActivity", swfPlayer.activity)
    }
}
