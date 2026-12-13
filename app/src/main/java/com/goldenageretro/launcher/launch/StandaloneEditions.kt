/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Intent

/**
 * Additional standalone editions, using each project's public frontend interface. Package and activity names are
 * separate: a fork often keeps its upstream activity namespace. Sources and qualification limits are recorded in
 * docs/EMULATORS.md. Never infer a protocol from an app's display name, or target an unrelated renamed package.
 */
internal object StandaloneEditions {
    private val n64 = RouteFormats(setOf("n64", "v64", "z64", "zip", "7z"))
    private val psp = RouteFormats(setOf("iso", "cso", "chd", "pbp", "elf", "prx"), setOf("7z", "rar"))
    private val ds = RouteFormats(setOf("nds", "zip", "7z"))
    private val citra = RouteFormats(setOf("3ds", "3dsx", "cci", "cxi", "app", "axf", "elf"))
    private val cemu = RouteFormats(setOf("wua", "wuhb", "wud", "wux", "iso", "rpx", "elf"), RouteFormats.ARCHIVES)
    private val ps2 = RouteFormats(setOf("iso", "chd", "cso", "zso", "gz", "bin", "mdf", "img", "nrg", "dump", "elf"),
        RouteFormats.ARCHIVES)
    private val dolphin = RouteFormats(setOf("gcm", "tgc", "bin", "iso", "ciso", "gcz", "wbfs", "wia", "rvz", "nfs",
        "wad", "dol", "elf", "json", "dff", "m3u"), RouteFormats.ARCHIVES)

    private fun mupen(id: String, pkg: String) = EmulatorRoute(id, pkg,
        "paulscode.android.mupen64plusae.SplashActivity", setOf("nintendo-64"), Handoff.ViewData(path = true), n64)

    private fun citra(id: String, pkg: String, activity: String) = EmulatorRoute(id, pkg, activity,
        setOf("nintendo-3ds"), Handoff.ViewData(clearTask = true), citra)

    private fun melon(id: String, pkg: String) = EmulatorRoute(id, pkg,
        "me.magnum.melonds.ui.emulator.EmulatorActivity", setOf("nintendo-ds"),
        Handoff.ExtraLink("$pkg.LAUNCH_ROM", "uri", clearTask = true), ds)

    private fun cemu(id: String, pkg: String) = EmulatorRoute(id, pkg, "info.cemu.cemu.emulation.EmulationActivity",
        setOf("wii-u"), Handoff.ViewData(clearTask = true, clipData = true, titleDirectory = true), cemu)

    private fun dolphin(id: String, pkg: String, path: Boolean) = EmulatorRoute(id, pkg,
        "org.dolphinemu.dolphinemu.ui.main.MainActivity", setOf("gamecube", "wii"),
        Handoff.ExtraLink(Intent.ACTION_VIEW, "AutoStartFile", path = path), dolphin)

    private fun imagine(id: String, pkg: String, systems: Set<String>, formats: Set<String>) = EmulatorRoute(id, pkg,
        "com.imagine.BaseActivity", systems, Handoff.ViewData(mimeType = "application/zip"), RouteFormats(formats))

    /** Append after existing routes: no saved ID is renamed or reassigned. Availability is checked separately. */
    val routes = listOf(
        EmulatorRoute("joey64.view", "com.joeysretro.joey64", "com.joeysretro.joey64.MainActivity",
            setOf("nintendo-64", "nintendo-64dd"),
            formats = RouteFormats(n64.supported + setOf("ndd", "d64"))),
        mupen("mupen64plusae-pro.view", "org.mupen64plusae.v3.fzurita.pro"),
        mupen("mupen64plusae-amazon.view", "org.mupen64plusae.v3.fzurita.amazon"),
        mupen("mupen64plusae-alpha.view", "org.mupen64plusae.v3.alpha"),
        EmulatorRoute("ppsspp-gold.view", "org.ppsspp.ppssppgold", "org.ppsspp.ppsspp.PpssppActivity",
            setOf("psp"), formats = psp),
        EmulatorRoute("ppsspp-legacy.view", "org.ppsspp.ppsspplegacy", "org.ppsspp.ppsspp.PpssppActivity",
            setOf("psp"), formats = psp),
        citra("citra-nightly.view", "org.citra.citra_emu", "org.citra.citra_emu.activities.EmulationActivity"),
        citra("citra-canary.view", "org.citra.citra_emu.canary", "org.citra.citra_emu.activities.EmulationActivity"),
        citra("lime3ds.view", "io.github.lime3ds.android", "io.github.lime3ds.android.activities.EmulationActivity"),
        citra("borked3ds.view", "io.github.borked3ds.android",
            "io.github.borked3ds.android.activities.EmulationActivity"),
        citra("mandarine.view", "io.github.mandarine3ds.mandarine",
            "io.github.mandarine3ds.mandarine.activities.EmulationActivity"),
        melon("melonds-nightly.launch", "me.magnum.melonds.nightly"),
        melon("melonds-dual.launch", "me.magnum.melonds.dev"),
        // Its singleTask activity resumes the same ROM and confirms a different one in onNewIntent.
        // Clearing its task bypasses that handler and failed a warm second-ROM load on Thor with 0.8.0.
        EmulatorRoute("watermelonds.launch", "me.magnum.melondualds",
            "me.magnum.melonds.ui.emulator.EmulatorActivity", setOf("nintendo-ds"),
            Handoff.ExtraLink("me.magnum.melondualds.LAUNCH_ROM", "uri"), ds),
        EmulatorRoute("seedlessds.view", "com.seedlessds.app", "com.seedlessds.app.emu.EmulatorActivity",
            setOf("nintendo-ds"), Handoff.ViewData(clearTask = true),
            RouteFormats(setOf("nds", "srl", "dsi", "ids", "zip", "7z", "rar"))),
        cemu("cemu.view", "info.cemu.cemu"),
        cemu("cemu-debug.view", "info.cemu.cemu.debug"),
        cemu("cidemu.view", "dev.cidix.cidemu"),
        EmulatorRoute("armsx2-legacy.view", "come.nanodata.armsx2", "kr.co.iefriends.pcsx2.MainActivity",
            setOf("playstation-2"), Handoff.ViewData(clearTask = true), ps2),
        EmulatorRoute("armsx2-nightly.view", "come.nanodata.armsx2.debug",
            "kr.co.iefriends.pcsx2.activities.MainActivity",
            setOf("playstation-2"), Handoff.ViewData(clearTask = true), ps2),
        EmulatorRoute("play-ps2.view", "com.virtualapplications.play", "com.virtualapplications.play.MainActivity",
            setOf("playstation-2"), Handoff.ViewData(clearTask = true),
            formats = RouteFormats(setOf("iso", "bin", "cso", "isz", "elf", "chd"))),
        dolphin("dolphin-mmjr.view", "org.dolphinemu.mmjr", path = false),
        dolphin("dolphin-mmjr3.view", "org.dolphinemu.mmjr3", path = false),
        dolphin("dolphin-mmjr2.view", "org.mm.jr", path = true),
        dolphin("dolphin-mmj.view", "org.mm.j", path = true),
        dolphin("dolphin-ishiiruka.view", "org.dolphin.ishiirukadark", path = true),
        imagine("snes9x-ex.view", "com.explusalpha.Snes9xPlus", setOf("super-nintendo"), setOf("smc", "sfc",
            "zip", "7z")),
        imagine("nes-emu.view", "com.explusalpha.NesEmu", setOf("nes", "famicom-disk"), setOf("nes", "unf",
            "unif", "fds", "zip", "7z")),
        imagine("gba-emu.view", "com.explusalpha.GbaEmu", setOf("gameboy-advance"), setOf("gba", "zip", "7z")),
        imagine("gbc-emu.view", "com.explusalpha.GbcEmu", setOf("gameboy", "gameboy-color"), setOf("gb", "gbc",
            "zip", "7z")),
        imagine("md-emu.view", "com.explusalpha.MdEmu",
            setOf("mega-drive", "master-system", "game-gear", "sega-cd", "sg-1000"),
            setOf("gen", "bin", "md", "smd", "sms", "gg", "sg", "cue", "iso", "chd", "zip", "7z")),
        imagine("2600-emu.view", "com.explusalpha.A2600Emu", setOf("atari-2600"), setOf("a26", "bin", "zip", "7z")),
        imagine("msx-emu.view", "com.explusalpha.MsxEmu", setOf("msx", "colecovision", "sg-1000"),
            setOf("rom", "mx1", "mx2", "dsk", "cas", "col", "sg", "zip", "7z")),
        imagine("ngp-emu.view", "com.explusalpha.NgpEmu", setOf("neo-geo-pocket", "neo-geo-pocket-color"),
            setOf("ngp", "ngc", "npc", "zip", "7z")),
        imagine("saturn-emu.view", "com.explusalpha.SaturnEmu", setOf("saturn"), setOf("cue", "ccd", "chd", "m3u")),
        imagine("neo-emu.view", "com.explusalpha.NeoEmu", setOf("arcade"), setOf("zip")),
    )

    /** The RG DS bundles Azahar under the former Lime package. Its 2123.1 frontend rejected .3ds but
     * launched the byte-identical unencrypted .cci. Never infer this from a mutable application label. */
    fun withInstalledFormats(route: EmulatorRoute, version: (String) -> String?): EmulatorRoute {
        if (route.id != "lime3ds.view" || route.packageName != "io.github.lime3ds.android" ||
            route.activity != "org.citra.citra_emu.activities.EmulationActivity" ||
            version(route.packageName) != "2123.1") return route
        return route.copy(formats = route.formats.copy(
            supported = route.formats.supported - "3ds",
            unsupported = route.formats.unsupported + "3ds",
            refusesEncrypted = true,
        ))
    }

    /**
     * Some editions retain the same package while changing the exported entry point. Prefer the existing contract;
     * only use an explicitly reviewed alternative when that exact activity passes the same availability checks.
     * Selection changes no ID, saved choice or package. Revalidation still detects an installation/contract change.
     */
    fun resolve(route: EmulatorRoute, usable: (EmulatorRoute) -> Boolean): EmulatorRoute {
        val alternative = when (route.id) {
            "dolphin.autostart", "dolphin-handheld.autostart" -> route.copy(
                activity = "org.dolphinemu.dolphinemu.ui.main.MainActivity",
                handoff = Handoff.ExtraLink(Intent.ACTION_MAIN, "AutoStartFile", path = true))
            "citra-nightly.view" -> route.copy(activity = "org.citra.citra_emu.ui.EmulationActivity",
                handoff = Handoff.ExtraLink(Intent.ACTION_VIEW, "GamePath", path = true, clearTask = true))
            "lime3ds.view" -> route.copy(activity = "org.citra.citra_emu.activities.EmulationActivity")
            "armsx2-legacy.view", "armsx2-nightly.view" -> route.copy(activity = "com.armsx2.MainActivity")
            else -> return route
        }
        if (usable(route)) return route
        return if (usable(alternative)) alternative else route
    }
}
