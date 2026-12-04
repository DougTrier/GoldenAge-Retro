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
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Installed capability is independent of the recorded native engine failure; this never starts the emulator. */
class NesoidEditionFixtureTest {
    @Test fun anInstalledPublicInterfaceIsNotHiddenBecauseItsNativeEngineFailed() {
        assumeTrue("explicit installed-edition metadata operator",
            InstrumentationRegistry.getArguments().getString("edition-mode") == "operator")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val route = EmulatorRoutes.ALL.single { it.id == "nesoid.path" }
        assertTrue(EmulatorAvailability(context).entryPoint(route))
        assertTrue(EmulatorRoutes.installedSystem(context, "nes").any { it.id == route.id })
    }
}
