/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.InstalledEmulators
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-798: each system's installed emulators, named once each by the device's own name for them; an emulator that is
 * not installed is not named. The installed set is given here, so no real installation decides the result.
 */
@RunWith(AndroidJUnit4::class)
class InstalledEmulators1123Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun eachSystemNamesItsInstalledEmulatorsOnce1123() {
        val installed = mapOf("org.ppsspp.ppsspp" to "PPSSPP", "com.retroarch.aarch64" to "RetroArch")
        val names = InstalledEmulators.bySystem(context, listOf("psp", "nes", "gamecube"), installed = { installed[it] },
            // Every route twice, as several cores or the person's own entries give one app more than one route.
            routes = { EmulatorRoutes.forSystem(it) + EmulatorRoutes.forSystem(it) })
        assertEquals(listOf("PPSSPP", "RetroArch"), names["psp"]!!.sorted())
        assertEquals("RetroArch is named once for its several routes", listOf("RetroArch"), names["nes"])
        assertEquals("Dolphin is not installed here", emptyList<String>(), names["gamecube"])
    }
}
