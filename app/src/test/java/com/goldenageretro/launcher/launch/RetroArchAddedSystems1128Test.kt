/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import com.goldenageretro.persistence.SearchLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-32.23 (INV-808): the systems that had no route get RetroArch's core for them, on both RetroArch builds, after
 * every earlier route so no recorded choice moves (Doug, 2026-11-04: "it is not to hard to download the cores needed in
 * retoarch so we can test").
 */
class RetroArchAddedSystems1128Test {
    private val expected = mapOf(
        "atari-5200" to "a5200", "atari-7800" to "prosystem", "atari-8bit" to "atari800", "atari-jaguar" to "virtualjaguar",
        "colecovision" to "gearcoleco", "intellivision" to "freeintv", "vectrex" to "vecx", "odyssey-2" to "o2em",
        "3do" to "opera", "virtual-boy" to "mednafen_vb", "pokemon-mini" to "pokemini", "sg-1000" to "gearsystem",
        "supergrafx" to "mednafen_supergrafx", "pc-fx" to "mednafen_pcfx", "neo-geo-cd" to "neocd", "amiga" to "puae",
        "c64" to "vice_x64sc", "msx" to "bluemsx", "zx-spectrum" to "fuse", "amstrad-cpc" to "cap32", "dos" to "dosbox_pure",
    )

    @Test fun eachSystemThatHadNoRouteGetsItsCoreOnBothBuilds1128() {
        for ((system, core) in expected) {
            assertTrue("$system is a shipped system with a name", SearchLibrary.systemName(system) != system)
            for (pkg in EmulatorRoutes.retroArchPackages) {
                val route = EmulatorRoutes.ALL.single { it.id == "retroarch.${pkg.substringAfterLast('.')}.$system" }
                assertEquals(setOf(system), route.systems)
                assertEquals(core, (route.handoff as Handoff.RetroArchCore).core)
            }
        }
    }

    @Test fun theNewRoutesComeAfterEveryEarlierRoute1128() {
        val all = EmulatorRoutes.ALL.map { it.id }
        // This historical baseline predates the appended standalone editions. Its complete prefix must stay ordered.
        val ids = all.takeWhile { it != "joey64.view" }
        assertTrue("standalone editions are appended after the baseline", ids.size < all.size)
        assertEquals("all earlier routes are retained", "retroarch.ra32.dos", ids.last())
        val added = ids.withIndex().filter { (_, id) -> expected.keys.any { id.endsWith(".$it") && id.startsWith("retroarch.") } }
        val firstAdded = added.minOf { it.index }
        assertEquals("no earlier route sits after a new one", ids.size - added.size, firstAdded)
        assertEquals(expected.size * EmulatorRoutes.retroArchPackages.size, added.size)
    }
}
