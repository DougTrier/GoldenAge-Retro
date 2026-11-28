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

/**
 * A RetroArch route names a core file RetroArch's published Android builds install (INV-412, baseline 502). The
 * N64 route named mupen64plus_next, a file libretro never publishes for Android, so it could never be found.
 */
class RetroArchCoreNamesTest {
    /**
     * Every core of the routed families in libretro's Android nightly listings for both arm64-v8a (com.retroarch.aarch64)
     * and armeabi-v7a (com.retroarch.ra32), read 2026-10-10 from buildbot.libretro.com/nightly/android/latest/: 225
     * cores in both, these the routed families among them. A new core is checked there and added here first.
     */
    private val published = setOf("fbneo", "fceumm", "flycast", "gambatte", "genesis_plus_gx", "genesis_plus_gx_wide",
        "handy", "mednafen_ngp", "mednafen_pce", "mednafen_pce_fast", "mednafen_wswan", "melonds", "melondsds", "mgba", "nestopia",
        "mupen64plus_next_gles2", "mupen64plus_next_gles3", "pcsx_rearmed", "picodrive", "ppsspp", "snes9x", "snes9x2002",
        "snes9x2005", "snes9x2005_plus", "snes9x2010", "stella", "stella2014", "stella2023", "swanstation",
        "yabasanshiro") +
        // IMP-32.23 (baseline 1128): each found in both listings, arm64-v8a and armeabi-v7a, on 2026-11-04.
        setOf("a5200", "prosystem", "atari800", "virtualjaguar", "gearcoleco", "freeintv", "vecx", "o2em", "opera", "mednafen_vb", "pokemini", "gearsystem", "mednafen_supergrafx", "mednafen_pcfx", "neocd", "puae", "vice_x64sc", "bluemsx", "fuse", "cap32", "dosbox_pure")

    /** An earlier route kept for its stable ID although its core is not published (INV-148, baseline 280). */
    private val keptUnpublished = mapOf("retroarch.aarch64.nintendo-64" to "mupen64plus_next",
        "retroarch.ra32.nintendo-64" to "mupen64plus_next")

    private val retroArch = EmulatorRoutes.ALL.filter { it.handoff is Handoff.RetroArchCore }

    private fun core(route: EmulatorRoute) = (route.handoff as Handoff.RetroArchCore).core

    @Test fun everyRetroArchRouteNamesAPublishedCore() {
        for (route in retroArch) {
            if (route.id in keptUnpublished) continue
            assertTrue("${route.id}: ${core(route)} is not a published Android core", core(route) in published)
        }
    }

    /** A kept unpublished core stays only beside a published route for the same system and package. */
    @Test fun anUnpublishedEarlierCoreHasAPublishedRouteBesideIt() {
        for ((id, unpublished) in keptUnpublished) {
            val kept = retroArch.single { it.id == id }
            assertEquals(id, unpublished, core(kept))
            assertTrue("$id: $unpublished is not published", unpublished !in published)
            assertTrue("$id has a published route beside it", retroArch.any {
                it.id != id && it.packageName == kept.packageName && it.systems == kept.systems && core(it) in published
            })
        }
    }

    @Test fun nestopiaIsAnIndependentNesChoiceAlongsideTheExistingFceummRoute() {
        for (variant in listOf("aarch64", "ra32")) {
            val baseId = "retroarch.$variant.nes"
            val original = retroArch.single { it.id == baseId }
            val nestopia = retroArch.single { it.id == "$baseId.nestopia" }
            assertEquals("fceumm", core(original))
            assertEquals("nestopia_libretro_android.so", (nestopia.handoff as Handoff.RetroArchCore).fileName)
            assertEquals(original.systems, nestopia.systems)
            assertTrue(retroArch.indexOf(original) < retroArch.indexOf(nestopia))
        }
    }

    @Test fun theNintendo64RouteOpensThePublishedGles3Core() {
        for (short in listOf("aarch64", "ra32")) {
            val route = retroArch.single { it.id == "retroarch.$short.nintendo-64.mupen64plus_next_gles3" }
            assertEquals("mupen64plus_next_gles3_libretro_android.so", (route.handoff as Handoff.RetroArchCore).fileName)
            assertEquals(FormatAnswer.Supported, route.formats.answer("z64"))
        }
    }
}
