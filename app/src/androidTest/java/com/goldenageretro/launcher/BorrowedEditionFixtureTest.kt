/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.apps.GameApps
import com.goldenageretro.launcher.launch.BorrowedEmulatorPackages
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Explicit owned-fixture metadata check; never launches, reinstalls or changes the native emulator. */
class BorrowedEditionFixtureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun requireFixtureOperator() {
        assumeTrue("explicit borrowed-edition metadata operator",
            InstrumentationRegistry.getArguments().getString("borrowed-mode") == "operator")
        check(context.packageName == "com.goldenageretro.launcher.proof")
    }

    @Test fun installedReviewedCitraIsRecognizedThroughItsCurrentMetadataOnly() {
        val route = EmulatorRoutes.ALL.single { it.id == "citra-antutu.gamepath" }
        assertTrue(BorrowedEmulatorPackages.allows(context, route))
        assertTrue(EmulatorAvailability(context).entryPoint(route))
        assertTrue(BorrowedEmulatorPackages.installed(context))
        assertTrue(EmulatorRoutes.installedSystem(context, "nintendo-3ds").any { it.id == route.id })
        assertTrue(BorrowedEmulatorPackages.PACKAGE in AndroidGameList.emulatorPackages(context))
        assertFalse(GameApps.isEmulator(BorrowedEmulatorPackages.PACKAGE))
    }
}
