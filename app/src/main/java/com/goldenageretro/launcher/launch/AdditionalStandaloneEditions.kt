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
 * Public contracts reviewed separately for each edition. These append to the existing catalog, preserving saved IDs.
 * Exact versions, prerequisites and native Exit boundaries belong in docs/EMULATOR-VERSIONS.md. A registered contract
 * is not a claim that every game, emulator version or device has passed hardware qualification.
 */
internal object AdditionalStandaloneEditions {
    private fun view(id: String, pkg: String, activity: String, systems: Set<String>, formats: Set<String>,
        clearTask: Boolean = false, path: Boolean = false, mime: String = "application/octet-stream",
        clipData: Boolean = false) = EmulatorRoute(
        id, pkg, activity, systems, Handoff.ViewData(mimeType = mime, path = path, bare = path,
            clearTask = clearTask, clipData = clipData), RouteFormats(formats))

    private fun imagine(id: String, pkg: String, systems: Set<String>, formats: Set<String>) =
        view(id, pkg, "com.imagine.BaseActivity", systems, formats, mime = "application/zip")

    private fun fms(id: String, pkg: String, systems: Set<String>, formats: Set<String>) =
        view(id, pkg, "com.fms.emulib.MainActivity", systems, formats)

    private fun pizza(id: String, pkg: String, systems: Set<String>, formats: Set<String>) = EmulatorRoute(
        id, pkg, "$pkg.MainActivity", systems,
        Handoff.ExtraLink(Intent.ACTION_VIEW, "rom_uri", clearTask = true), RouteFormats(formats))

    val routes = listOf(
        // The v1.8 public launcher accepts a native ROM path and forwards warm requests to its game task.
        EmulatorRoute("gbads.rom", "io.github.kyannon.gbads", "io.github.kyannon.gbads.LauncherActivity",
            setOf("gameboy-advance"), Handoff.ExtraLink(Intent.ACTION_VIEW, "rom", path = true),
            RouteFormats(setOf("gba", "zip", "7z"))),
        imagine("c64-emu.view", "com.explusalpha.C64Emu", setOf("c64"), setOf("d64")),
        imagine("lynx-emu.view", "com.explusalpha.LynxEmu", setOf("atari-lynx"), setOf("lnx")),
        imagine("swan-emu.view", "com.explusalpha.SwanEmu", setOf("wonderswan", "wonderswan-color"),
            setOf("ws", "wsc")),
        imagine("pce-emu.view", "com.PceEmu", setOf("pc-engine", "pc-engine-cd", "supergrafx"), setOf("pce")),
        fms("colem.view", "com.fms.colem", setOf("colecovision"), setOf("col")),
        fms("fmsx.view", "com.fms.fmsx", setOf("msx"), setOf("rom")),
        fms("speccy.view", "com.fms.speccy", setOf("zx-spectrum"), setOf("tap")),
        fms("ines.view", "com.fms.ines", setOf("nes"), setOf("nes")),
        // Engine failures in a secondary Android profile do not erase this public path contract.
        view("nesoid.path", "com.androidemu.nes", "com.androidemu.nes.EmulatorActivity",
            setOf("nes"), setOf("nes"), path = true),
        fms("vgb.view", "com.fms.vgb", setOf("gameboy", "gameboy-color"), setOf("gb", "gbc")),
        view("gopher64.view", "io.github.gopher64.gopher64", "io.github.gopher64.gopher64.SlintActivity",
            setOf("nintendo-64"), setOf("n64")),
        // Their native Quit is the reliable boundary before another game; clearing an active task does not fix it.
        view("mame-current.view", "com.seleuco.mame4d2024", "com.seleuco.mame4droid.MAME4droid",
            setOf("arcade"), setOf("zip")),
        view("mame-0139.view", "com.seleuco.mame4droid", "com.seleuco.mame4droid.MAME4droid",
            setOf("arcade"), setOf("zip")),
        view("dsmile.view", "com.dsmile.emulator", "com.dsmile.emulator.ui.EmuActivity",
            setOf("v-smile"), setOf("bin")),
        view("hakux.view", "com.rfandango.haku_x", "com.rfandango.haku_x.LauncherActivity",
            setOf("xbox"), setOf("iso")),
        view("vvb.view", "com.simongellis.vvb", "com.simongellis.vvb.MainActivity",
            setOf("virtual-boy"), setOf("vb"), clearTask = true),
        view("skyemu.view", "com.sky.SkyEmu", "com.sky.SkyEmu.EnhancedNativeActivity",
            setOf("gameboy-advance"), setOf("gba"), clearTask = true),
        view("droidarcadia.view", "com.amigan.droidarcadia", "com.amigan.droidarcadia.MainActivity",
            setOf("arcadia-2001"), setOf("bin"), clearTask = true),
        view("azaharplus.view", "io.github.azaharplus.android", "org.citra.citra_emu.activities.EmulationActivity",
            setOf("nintendo-3ds"), setOf("3ds", "cci", "cxi", "3dsx"), clearTask = true, clipData = true),
        view("tic80.view", "com.nesbox.tic", "com.nesbox.tic.TIC", setOf("tic-80"), setOf("tic")),
        // Free editions have different package identities and accept device paths rather than content URIs.
        view("myboy-free.view", "com.fastemulator.gbafree", "com.fastemulator.gba.EmulatorActivity",
            setOf("gameboy-advance"), setOf("gba"), path = true),
        view("myoldboy-free.view", "com.fastemulator.gbcfree", "com.fastemulator.gbc.EmulatorActivity",
            setOf("gameboy", "gameboy-color"), setOf("gb", "gbc"), path = true),
        pizza("pizzaboy-a-basic.uri", "it.dbtecno.pizzaboygba", setOf("gameboy-advance"), setOf("gba")),
        pizza("pizzaboy-c-basic.uri", "it.dbtecno.pizzaboy", setOf("gameboy", "gameboy-color"), setOf("gb", "gbc")),
        EmulatorRoute("noods.path", "com.hydra.noods", "com.hydra.noods.FileBrowser", setOf("nintendo-ds"),
            Handoff.ExtraLink(Intent.ACTION_MAIN, "LaunchPath", path = true), RouteFormats(setOf("nds"))),
        EmulatorRoute("hataroid.floppy", "com.RetroSoft.Hataroid", "com.RetroSoft.Hataroid.HataroidActivity",
            setOf("atari-st"), Handoff.ExtraLink(Intent.ACTION_MAIN, "_argFloppyA", path = true),
            RouteFormats(setOf("ipf", "st", "msa"))),
        EmulatorRoute("yabasanshiro-free.uri", "org.devmiyax.yabasanshioro2", "org.uoyabause.android.Yabause",
            setOf("saturn"), Handoff.ExtraLink(Intent.ACTION_VIEW, "org.uoyabause.android.FileNameUri",
                clearTask = true), RouteFormats(setOf("chd"), RouteFormats.ARCHIVES)),
        EmulatorRoute("nethersx2.boot", "xyz.aethersx2.android", "xyz.aethersx2.android.EmulationActivity",
            setOf("playstation-2"), Handoff.ExtraLink(Intent.ACTION_MAIN, "bootPath",
                booleans = mapOf("resumeState" to false), clearTask = true),
            RouteFormats(setOf("iso", "chd", "cso", "zso", "bin", "elf"), RouteFormats.ARCHIVES)),
        // Different public activities and task policies belong to different platform routes in this one package.
        EmulatorRoute("emubox.snes", "com.emulator.box.aio", "com.emubox.s.sens.StartSnes", setOf("super-nintendo"),
            Handoff.ExtraLink(Intent.ACTION_VIEW, "GAMEPATH", path = true, clearTask = true,
                integers = mapOf("SAVESLOT" to 0)), RouteFormats(setOf("sfc", "smc"))),
        EmulatorRoute("emubox.psx", "com.emulator.box.aio", "com.emubox.p.ADGKraOz", setOf("playstation"),
            Handoff.ExtraLink(Intent.ACTION_VIEW, "GAMEPATH", path = true, integers = mapOf("SAVESLOT" to 0)),
            RouteFormats(setOf("bin"))),
        view("snes9x-legacy.view", "com.explusalpha.Snes9x", "com.imagine.BaseActivity",
            setOf("super-nintendo"), setOf("smc", "sfc"), mime = "application/zip"),
        view("armsx3.eboot", "com.armsx3", "com.armsx2.MainActivity", setOf("playstation-3"),
            setOf("bin"), path = true),
        view("xendroid.view", "xendroid.compose", "xendroid.compose.EmulatorHostActivity", setOf("xbox-360"),
            setOf("xex"), clearTask = true, clipData = true),
        view("super64plus.view", "org.mupen64plusae.super64bit.free",
            "paulscode.android.mupen64plusae.SplashActivity", setOf("nintendo-64"), setOf("n64"),
            clearTask = true, path = true),
        // The public entry asks for NES/FDS. This is a guided handoff, not automatic native core selection.
        view("classicboy.nes", "com.portableandroid.classicboyLite", "com.portableandroid.classicboyLite.EntryActivity",
            setOf("nes"), setOf("nes"), path = true),
        EmulatorRoute("scummvm.target", "org.scummvm.scummvm", "org.scummvm.scummvm.SplashActivity", setOf("scummvm"),
            Handoff.ScummVmTarget, RouteFormats(setOf("scummvm", "svm"))),
        EmulatorRoute("aps3e.directory", "aenu.aps3e", "aenu.aps3e.EmulatorActivity", setOf("playstation-3"),
            Handoff.ExtraLink("aenu.intent.action.APS3E", "game_dir", path = true, clearTask = true,
                ps3Directory = true),
            RouteFormats(setOf("bin"))),
        EmulatorRoute("citra-antutu.gamepath", "com.antutu.ABenchMark", "org.citra.emu.ui.EmulationActivity",
            setOf("nintendo-3ds"), Handoff.ExtraLink(Intent.ACTION_VIEW, "GamePath", path = true),
            RouteFormats(setOf("3ds", "cci", "cxi", "3dsx"))),
        // A native Run emulation confirmation remains part of this guided .8bw-package interface.
        EmulatorRoute("eightbitwonders.import", "de.rainerhock.eightbitwonders",
            "de.rainerhock.eightbitwonders.ImportFileActivity", setOf("zx-spectrum"),
            Handoff.ViewData(requiredExtension = "8bw"), RouteFormats(setOf("8bw"))),
        EmulatorRoute("j2me-loader.converted", "ru.playsoftware.j2meloader",
            "ru.playsoftware.j2meloader.config.ConfigActivity", setOf("j2me"), Handoff.ConvertedJavaDirectory,
            RouteFormats(setOf("jar"))),
        EmulatorRoute("jl-mod.converted", "ru.woesss.j2meloader",
            "ru.playsoftware.j2meloader.config.ConfigActivity", setOf("j2me"), Handoff.ConvertedJavaDirectory,
            RouteFormats(setOf("jar"))),
        // EKA2L1's own exported launch file identifies an installed native app and configured device.
        EmulatorRoute("eka2l1.file", "com.github.eka2l1", "com.github.eka2l1.emu.EmulatorActivity", setOf("symbian"),
            Handoff.ViewData(mimeType = "application/json", clipData = true, requiredExtension = "json"),
            RouteFormats(setOf("json"), setOf("sis", "sisx", "blz"))),
        EmulatorRoute("panda3ds.library", "com.panda3ds.pandroid", "com.panda3ds.pandroid.app.game.GameLauncher",
            setOf("nintendo-3ds"), Handoff.PandaLibraryTarget,
            RouteFormats(setOf("3ds", "3dsx", "cci", "cxi", "app", "ncch"))),
        EmulatorRoute("unrealspeccy.named", "app.usp", "app.usp.Main", setOf("zx-spectrum"),
            Handoff.ViewData(clearTask = true, clipData = true, namedDocument = true), RouteFormats(setOf("tap"))),
    )
}
