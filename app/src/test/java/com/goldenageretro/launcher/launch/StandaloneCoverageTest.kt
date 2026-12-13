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

/** Missing standalone editions must not be mistaken for a requirement to install RetroArch. */
class StandaloneCoverageTest {
    @Test fun watermelonAndSeedlessAreDiscoverableAsStandaloneDsEmulators() {
        val routes = EmulatorRoutes.forSystem("nintendo-ds")
        val watermelon = routes.singleOrNull { it.packageName == "me.magnum.melondualds" }
        val seedless = routes.singleOrNull { it.packageName == "com.seedlessds.app" }
        assertTrue("WatermelonDS must be discoverable without a RetroArch core", watermelon != null)
        assertTrue("SeedlessDS must be discoverable without a RetroArch core", seedless != null)
        requireNotNull(watermelon)
        requireNotNull(seedless)
        assertEquals("me.magnum.melonds.ui.emulator.EmulatorActivity", watermelon.activity)
        assertEquals(Handoff.ExtraLink("me.magnum.melondualds.LAUNCH_ROM", "uri"),
            watermelon.handoff)
        assertEquals("com.seedlessds.app.emu.EmulatorActivity", seedless.activity)
        assertEquals(Handoff.ViewData(clearTask = true), seedless.handoff)
        assertEquals(setOf("nintendo-ds"), watermelon.systems)
        assertEquals(setOf("nintendo-ds"), seedless.systems)
        assertEquals(FormatAnswer.Supported, watermelon.formats.answer("nds"))
        assertEquals(FormatAnswer.Supported, seedless.formats.answer("nds"))
    }

    @Test fun joey64HasItsOwnContentUriContract() {
        val routes = EmulatorRoutes.forSystem("nintendo-64")
        val joey = routes.singleOrNull { it.packageName == "com.joeysretro.joey64" }
        assertTrue("Joey64 must be discoverable without adding a RetroArch core", joey != null)
        requireNotNull(joey)
        assertEquals("com.joeysretro.joey64.MainActivity", joey.activity)
        assertEquals(setOf("nintendo-64", "nintendo-64dd"), joey.systems)
        assertEquals(Handoff.ViewData(), joey.handoff)
        for (format in listOf("z64", "n64", "v64", "zip", "7z", "ndd", "d64")) {
            assertEquals(format, FormatAnswer.Supported, joey.formats.answer(format))
        }
    }

    @Test fun commonStandaloneEditionsAreRegisteredForTheirOwnPlatforms() {
        val expected = mapOf(
            "nintendo-64" to setOf("org.mupen64plusae.v3.fzurita.pro", "org.mupen64plusae.v3.fzurita.amazon"),
            "psp" to setOf("org.ppsspp.ppssppgold"),
            "nintendo-3ds" to setOf("org.citra.citra_emu", "org.citra.citra_emu.canary", "io.github.lime3ds.android"),
            "nintendo-ds" to setOf("me.magnum.melonds.nightly", "me.magnum.melonds.dev"),
            "wii-u" to setOf("info.cemu.cemu", "dev.cidix.cidemu"),
            "super-nintendo" to setOf("com.explusalpha.Snes9xPlus"),
        )
        for ((system, packages) in expected) {
            val registered = EmulatorRoutes.forSystem(system).map { it.packageName }.toSet()
            assertTrue("$system is missing ${packages - registered}", registered.containsAll(packages))
        }
    }

    @Test fun dolphinFallbackKeepsTheSavedIdAndUsesOnlyACheckedEntryPoint() {
        val tv = EmulatorRoutes.forSystem("gamecube").single { it.id == "dolphin.autostart" }
        val main = StandaloneEditions.resolve(tv) { it.activity.endsWith(".main.MainActivity") }
        assertEquals(tv.id, main.id)
        assertEquals(tv.packageName, main.packageName)
        assertEquals("org.dolphinemu.dolphinemu.ui.main.MainActivity", main.activity)
        assertEquals(tv, StandaloneEditions.resolve(tv) { true })
        assertEquals("no usable alternative cannot establish availability", tv,
            StandaloneEditions.resolve(tv) { false })
    }

    @Test fun onlyTheConfirmedAzaharBuildRequiresCciUnderTheFormerLimePackage() {
        val lime = EmulatorRoutes.forSystem("nintendo-3ds").single { it.id == "lime3ds.view" }
        val alternate = StandaloneEditions.resolve(lime) { it.activity.startsWith("org.citra.") }
        val installed = StandaloneEditions.withInstalledFormats(alternate) { "2123.1" }
        assertEquals(FormatAnswer.Unsupported, installed.formats.answer("3ds"))
        assertEquals(FormatAnswer.Supported, installed.formats.answer("cci"))
        assertTrue(installed.formats.refusesEncrypted)
        assertEquals(alternate.id, installed.id)
        assertEquals(alternate.handoff, installed.handoff)
        assertEquals(alternate, StandaloneEditions.withInstalledFormats(alternate) { null })
        assertEquals(alternate, StandaloneEditions.withInstalledFormats(alternate) { "2127.1-googleplay" })
        assertEquals(lime, StandaloneEditions.withInstalledFormats(lime) { error("Not the Azahar activity") })
        val other = alternate.copy(packageName = "other.emulator")
        assertEquals(other, StandaloneEditions.withInstalledFormats(other) { error("Not the same package") })
    }

    @Test fun unknownPackagesNeverAcquireAnotherEmulatorsProtocol() {
        val route = EmulatorRoute("example", "org.example.emulator", "org.example.emulator.Main", setOf("nintendo-64"))
        var queried = false
        assertEquals(route, StandaloneEditions.resolve(route) { queried = true; true })
        assertEquals(false, queried)
    }
}
