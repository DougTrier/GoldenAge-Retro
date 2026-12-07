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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What each emulator route can open (IMPLEMENTATION-BASELINE-498, INV-395, INV-396). The answer is three-valued: an
 * extension a route documents is supported, one documented or observed to fail is unsupported, and every other type is
 * unknown, never promoted to either side.
 */
class EmulatorFormatsTest {
    private fun route(id: String) = EmulatorRoutes.ALL.single { it.id == id }

    @Test fun theExtensionIsTheLastOneOfTheDocumentsFileName() {
        assertEquals("7z", RouteFormats.extension("1234-ABCD:Roms/gc/Game.7z"))
        assertEquals("iso", RouteFormats.extension("primary:Roms/PSP/Star Racer.ISO"))
        assertEquals("iso", RouteFormats.extension("primary:Roms/gc/Game.nkit.iso"))
        assertEquals("7z", RouteFormats.extension("primary:Game.7Z"))
        for (none in listOf("primary:Roms/README", "primary:Roms/.hidden", "primary:Roms/game.", "primary:Roms/a.b/c",
                "primary:Game.toolongext", "primary:Game.i-o", "primary:")) {
            assertNull(none, RouteFormats.extension(none))
        }
    }

    @Test fun anAnswerIsSupportedUnsupportedOrUnknownAndNeverGuessed() {
        val dolphin = route("dolphin.autostart").formats
        assertEquals(FormatAnswer.Unsupported, dolphin.answer("7z"))
        assertEquals(FormatAnswer.Supported, dolphin.answer("rvz"))
        assertEquals(FormatAnswer.Unknown, dolphin.answer("nkit"))
        assertEquals(FormatAnswer.Unknown, dolphin.answer(null))
        assertEquals(FormatAnswer.Unknown, RouteFormats.UNKNOWN.answer("7z"))
    }

    @Test fun noFormatIsBothSupportedAndUnsupported() {
        assertThrows(IllegalArgumentException::class.java) { RouteFormats(setOf("zip"), setOf("zip")) }
        assertThrows(IllegalArgumentException::class.java) { RouteFormats(setOf(".iso")) }
        assertThrows(IllegalArgumentException::class.java) { RouteFormats(setOf("ISO")) }
    }

    @Test fun everyStandaloneRouteRecordsItsFormatsAndRetroArchFollowsItsCore() {
        for (route in EmulatorRoutes.ALL) {
            val handoff = route.handoff
            if (handoff is Handoff.RetroArchCore) {
                // Baseline 502: a core decides, so every route through one core answers alike, in either RetroArch.
                val first = EmulatorRoutes.ALL.first { (it.handoff as? Handoff.RetroArchCore)?.core == handoff.core }
                assertEquals("${route.id}: as its core ${handoff.core}", first.formats, route.formats)
            } else {
                assertTrue("${route.id} records what it opens", route.formats.supported.isNotEmpty())
            }
        }
    }

    /**
     * INV-406 (baseline 499): forks and successors share activity class names (Citra, Azahar, yuzu, Eden), so each
     * route names exactly the package it was researched and proven with. A new package is a reviewed edit here.
     */
    @Test fun everyStandaloneRouteNamesAReviewedPackageOfItsOwn() {
        val standalone = EmulatorRoutes.ALL.filter { it.handoff !is Handoff.RetroArchCore }
        assertEquals(setOf("org.ppsspp.ppsspp", "com.dsemu.drastic", "org.mupen64plusae.v3.fzurita", "org.yuzu.yuzu_emu",
            "com.github.stenzek.duckstation", "com.armsx2", "io.recompiled.redream", "com.flycast.emulator",
            "org.dolphinemu.dolphinemu", "org.dolphinemu.handheld", "app.gamenative", "org.azahar_emu.azahar",
            "me.magnum.melonds", "org.vita3k.emulator", "org.devmiyax.yabasanshioro2.pro", "dev.eden.eden_emulator",
            "com.izzy2lost.x1box", "org.citra.emu",
            "com.joeysretro.joey64", "org.mupen64plusae.v3.fzurita.pro",
            "org.mupen64plusae.v3.fzurita.amazon", "org.mupen64plusae.v3.alpha",
            "org.ppsspp.ppssppgold", "org.ppsspp.ppsspplegacy",
            "org.citra.citra_emu", "org.citra.citra_emu.canary", "io.github.lime3ds.android",
            "io.github.borked3ds.android", "io.github.mandarine3ds.mandarine",
            "me.magnum.melonds.nightly", "me.magnum.melonds.dev",
            "me.magnum.melondualds", "com.seedlessds.app",
            "info.cemu.cemu", "info.cemu.cemu.debug", "dev.cidix.cidemu",
            "come.nanodata.armsx2", "come.nanodata.armsx2.debug", "com.virtualapplications.play",
            "org.dolphinemu.mmjr", "org.dolphinemu.mmjr3", "org.mm.jr", "org.mm.j",
            "org.dolphin.ishiirukadark", "com.explusalpha.Snes9xPlus", "com.explusalpha.NesEmu",
            "com.explusalpha.GbaEmu", "com.explusalpha.GbcEmu", "com.explusalpha.MdEmu",
            "com.explusalpha.A2600Emu", "com.explusalpha.MsxEmu", "com.explusalpha.NgpEmu",
            "com.explusalpha.SaturnEmu", "com.explusalpha.NeoEmu",
            "com.explusalpha.C64Emu", "com.explusalpha.LynxEmu", "com.explusalpha.SwanEmu",
            "com.PceEmu", "com.fms.colem", "com.fms.fmsx",
            "com.fms.speccy", "com.fms.ines", "com.fms.vgb", "com.androidemu.nes", "com.github.eka2l1",
            "io.github.gopher64.gopher64", "io.github.kyannon.gbads",
            "com.seleuco.mame4d2024", "com.seleuco.mame4droid",
            "com.dsmile.emulator", "com.rfandango.haku_x", "com.simongellis.vvb",
            "com.sky.SkyEmu", "com.amigan.droidarcadia", "io.github.azaharplus.android",
            "com.nesbox.tic", "com.fastemulator.gbafree", "com.fastemulator.gbcfree",
            "it.dbtecno.pizzaboygba", "it.dbtecno.pizzaboy", "com.hydra.noods",
            "com.RetroSoft.Hataroid", "org.devmiyax.yabasanshioro2", "xyz.aethersx2.android",
            "com.emulator.box.aio", "com.explusalpha.Snes9x", "com.armsx3", "xendroid.compose",
            "org.mupen64plusae.super64bit.free", "com.portableandroid.classicboyLite", "org.scummvm.scummvm",
            "aenu.aps3e", "app.usp", "com.panda3ds.pandroid",
            "ru.playsoftware.j2meloader", "ru.woesss.j2meloader", "com.antutu.ABenchMark",
            "de.rainerhock.eightbitwonders",
            "emu.x360mobile.com", "xendroid.compose.fork", "com.nanodata.armsx", "com.phobos.emulator",
            "com.omnidroid", "io.github.keisho_emu.keisho", "dev.igawa6.edenduo",
            "com.sbro.emucorea", "com.sbro.emucorea.parallel023",
            "com.sbro.emucorer", "com.sbro.emucorer.parallel022",
            "com.sbro.emucorex", "com.sbro.emucorex.v064",
            "rs.ruffle", "atua.anddev.uae4arm", "io.github.nixxou.zaxnes",
            "com.blitterstudio.amiberry", "io.navivani.swiff",
            "com.github.eka2l1.dualstick", "com.vsmileemu.android",
            "it.dbtecno.pizzaboyscbasic", "com.issess.flashplayer"),
            standalone.map { it.packageName }.toSet())
        val choices = standalone.flatMap { route -> route.systems.map { system -> system to route.packageName } }
        assertEquals("one standalone choice per package and platform", choices.size, choices.distinct().size)
        assertEquals("route IDs are unique", EmulatorRoutes.ALL.size, EmulatorRoutes.ALL.map { it.id }.distinct().size)
    }

    /** The Odin run of 2026-10-10 and the published sources, as recorded in baseline 498. */
    @Test fun theRecordedFindingsHold() {
        for (id in listOf("dolphin.autostart", "dolphin-handheld.autostart", "yuzu.view", "armsx2.view")) {
            for (archive in RouteFormats.ARCHIVES) {
                assertEquals("$id cannot open .$archive", FormatAnswer.Unsupported, route(id).formats.answer(archive))
            }
        }
        assertEquals(FormatAnswer.Unsupported, route("duckstation.boot").formats.answer("7z"))
        assertEquals("DuckStation's zip is undocumented", FormatAnswer.Unknown, route("duckstation.boot").formats.answer("zip"))
        assertEquals(FormatAnswer.Supported, route("mupen64plusae.view").formats.answer("7z"))
        assertEquals(FormatAnswer.Supported, route("mupen64plusae.view").formats.answer("zip"))
        assertEquals("PPSSPP's zip depends on its version", FormatAnswer.Unknown, route("ppsspp.view").formats.answer("zip"))
        assertEquals("sources disagree on DraStic's archives", FormatAnswer.Unknown, route("drastic.view").formats.answer("7z"))
        assertEquals("DraStic opened a .zip on the Odin", FormatAnswer.Supported, route("drastic.view").formats.answer("zip"))
    }
}
