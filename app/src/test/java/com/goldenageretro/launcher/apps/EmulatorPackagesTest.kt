/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-535 (baseline 615): the bundled emulator list is well formed, sourced, and never names a real game. */
class EmulatorPackagesTest {
    private val asset: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/assets/emulator-packages.txt") }.first { it.isFile }

    private val packages = asset.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    @Test fun everyLineIsAPackageNameAndTheSourceIsNamed() {
        val header = asset.readLines().takeWhile { it.startsWith("#") }.joinToString("\n")
        assertTrue("the list names its source", "es_find_rules.xml" in header && "2026-10-14" in header)
        val name = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")
        assertTrue(packages.filterNot { name.matches(it) }.toString(), packages.all { name.matches(it) })
        assertTrue("no package twice", packages.size == packages.toSet().size)
    }

    @Test fun theEmulatorsFoundOnTheOdinAreListed() {
        for (emulator in listOf("xyz.aethersx2.android", "com.armsx2", "org.dolphinemu.dolphinemu", "com.dsemu.drastic",
                "com.retroarch.aarch64", "org.ppsspp.ppsspp")) {
            assertTrue(emulator, emulator in packages)
        }
    }

    @Test fun packagesSomeBuildsBorrowFromGamesAreNeverListed() {
        for (borrowed in listOf("com.miHoYo.", "com.tencent.", "com.antutu.", "com.ludashi.")) {
            assertFalse(borrowed, packages.any { it.startsWith(borrowed) })
        }
    }

    @Test fun retroidCitraAndCitronEditionsAreNotAutomaticallyListedAsGames() {
        for (emulator in listOf("org.gamerytb.citra_emu", "org.citron.citron_emu", "org.citra.citra_emu")) {
            assertTrue(emulator, emulator in packages)
        }
    }

    @Test fun retroidStandaloneEmulatorsDoNotBecomeAndroidGames() {
        val emulators = listOf(
            "com.pentawire.Emu2600XL", "com.pentawire.emumdxl", "com.pentawire.emupcexl",
            "com.pentawire.emusmsxl", "com.sohiso.echoleco.free", "de.joergjahnke.c64.android",
        )
        for (emulator in emulators) assertTrue(emulator, emulator in packages)
    }
}
