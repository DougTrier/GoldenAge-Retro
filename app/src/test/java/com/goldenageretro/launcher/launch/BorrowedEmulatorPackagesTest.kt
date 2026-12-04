/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.launcher.apps.GameApps
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A benchmark package name is neither an emulator identity nor permission to receive a ROM. */
class BorrowedEmulatorPackagesTest {
    private val reviewed = setOf("5ebda360d963001a31b3a062b6151f7d38345d8da49540e74895825ed0ca5e1a")

    @Test fun onlyTheReviewedSignerAndExactPublicComponentFormThisEdition() {
        assertTrue(BorrowedEmulatorPackages.matches("com.antutu.ABenchMark",
            "org.citra.emu.ui.EmulationActivity", reviewed))
        assertFalse(BorrowedEmulatorPackages.matches("com.antutu.ABenchMark",
            "com.antutu.ABenchMark.MainActivity", reviewed))
        assertFalse(BorrowedEmulatorPackages.matches("org.example.emulator",
            "org.citra.emu.ui.EmulationActivity", reviewed))
    }

    @Test fun packageAloneMissingOrChangedSignersNeverPass() {
        val pkg = "com.antutu.ABenchMark"
        val activity = "org.citra.emu.ui.EmulationActivity"
        assertFalse(BorrowedEmulatorPackages.matches(pkg, activity, emptySet()))
        assertFalse(BorrowedEmulatorPackages.matches(pkg, activity, setOf("0".repeat(64))))
        assertFalse(BorrowedEmulatorPackages.matches(pkg, activity, reviewed + "0".repeat(64)))
        assertFalse(BorrowedEmulatorPackages.matches(pkg, activity, reviewed.map { it.uppercase() }.toSet()))
    }

    @Test fun staticAppClassificationNeverCallsTheBenchmarkAnEmulator() {
        assertTrue(BorrowedEmulatorPackages.conditional("com.antutu.ABenchMark"))
        assertFalse(GameApps.isEmulator("com.antutu.ABenchMark"))
        assertFalse(BorrowedEmulatorPackages.conditional("org.citra.emu"))
        assertTrue(GameApps.isEmulator("org.citra.emu"))
    }
}
