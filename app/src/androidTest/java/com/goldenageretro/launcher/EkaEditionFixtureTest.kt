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

/** Current ordinary PackageManager capability only; does not launch or configure the native emulator. */
class EkaEditionFixtureTest {
    @Test fun theInstalledNativeFileEntryIsAvailableForTheSymbianPlatform() {
        assumeTrue("explicit installed-edition metadata operator",
            InstrumentationRegistry.getArguments().getString("edition-mode") == "operator")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val route = EmulatorRoutes.ALL.single { it.id == "eka2l1.file" }
        assertTrue(EmulatorAvailability(context).entryPoint(route))
        assertTrue(EmulatorRoutes.installedSystem(context, "symbian").any { it.id == route.id })
    }
}
