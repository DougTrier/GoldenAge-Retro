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
 * What each RetroArch route can open (IMPLEMENTATION-BASELINE-502, INV-395, INV-396): its core's documented types, and
 * archives only where RetroArch documents it reads one or the core lists them. Every spot check names its source.
 */
class RetroArchFormatsTest {
    private val retroArch = EmulatorRoutes.ALL.filter { it.handoff is Handoff.RetroArchCore }

    private fun core(route: EmulatorRoute) = (route.handoff as Handoff.RetroArchCore).core

    /** One route of [core]; every route of a core answers alike (EmulatorFormatsTest). */
    private fun formats(core: String) = retroArch.first { core(it) == core }.formats

    /**
     * A core whose formats could not be recorded, with the reason. Baseline 502 recorded all 22 of its cores; the 21 added
     * by IMP-32.23 (baseline 1128) have their core-info files read but not yet their own sources (INV-396).
     */
    private val stillUnknown = listOf("a5200", "prosystem", "atari800", "virtualjaguar", "gearcoleco", "freeintv", "vecx", "o2em", "opera", "mednafen_vb", "pokemini", "gearsystem", "mednafen_supergrafx", "mednafen_pcfx", "neocd", "puae", "vice_x64sc", "bluemsx", "fuse", "cap32", "dosbox_pure")
        .associateWith { "core-info read 2026-11-04, its own source not yet (INV-396, baseline 1128)" }

    @Test fun everyRetroArchCoreRecordsItsFormatsOrSaysWhyNot() {
        assertEquals("the cores with documented formats", setOf("fceumm", "nestopia", "snes9x", "gambatte", "mgba",
            "genesis_plus_gx", "picodrive", "stella", "stella2014", "stella2023", "handy", "mednafen_pce_fast",
            "mednafen_ngp", "mednafen_wswan", "fbneo", "swanstation", "pcsx_rearmed", "yabasanshiro", "ppsspp", "melonds",
            "mupen64plus_next", "mupen64plus_next_gles3", "flycast") + stillUnknown.keys, retroArch.map(::core).toSet())
        for (route in retroArch) {
            val reason = stillUnknown[core(route)]
            if (reason != null) {
                assertTrue("${route.id}: a reason is given", reason.isNotBlank())
                assertEquals("${route.id}: $reason", RouteFormats.UNKNOWN, route.formats)
            } else {
                assertTrue("${route.id} records what ${core(route)} opens", route.formats.supported.isNotEmpty())
            }
        }
    }

    /** Spot checks against each core's libretro core-info file and its own source (baseline 502 table). */
    @Test fun theDocumentedTypesAreSupportedAndADisagreementStaysUnknown() {
        for ((core, types) in mapOf("fbneo" to listOf("zip", "7z", "cue", "ccd"), "ppsspp" to listOf("iso", "cso", "pbp"),
                "nestopia" to listOf("nes", "unf", "unif", "nsf"), "snes9x" to listOf("sfc", "smc"), "gambatte" to listOf("gb", "gbc"), "mgba" to listOf("gba"),
                "swanstation" to listOf("cue", "chd", "pbp"), "pcsx_rearmed" to listOf("cue", "pbp", "chd"),
                "melonds" to listOf("nds"), "mupen64plus_next" to listOf("z64", "n64", "v64"),
                "mupen64plus_next_gles3" to listOf("z64", "n64", "v64"),
                "flycast" to listOf("gdi", "cdi", "chd"), "yabasanshiro" to listOf("cue", "chd"), "handy" to listOf("lnx"))) {
            for (type in types) assertEquals("$core opens .$type", FormatAnswer.Supported, formats(core).answer(type))
        }
        // Named by the core-info file or by the core's source, not both: sources disagree, so unknown (INV-396).
        // yabasanshiro's zip left this list on a device observation (INV-628, anArchiveIsSupportedOnlyWhere...).
        for ((core, type) in listOf("yabasanshiro" to "bin", "mednafen_wswan" to "pcv2",
                "pcsx_rearmed" to "ccd", "mupen64plus_next" to "ndd", "mupen64plus_next_gles3" to "ndd",
                "mgba" to "sgb", "mgba" to "gb", "picodrive" to "vgm", "stella2014" to "mvc", "fbneo" to "chd")) {
            assertEquals("$core .$type: its sources disagree", FormatAnswer.Unknown, formats(core).answer(type))
        }
    }

    /**
     * RetroArch reads one file from a .zip or .7z (task_content.c, archive_file.c) unless the core blocks extraction;
     * a disc set of several files does not survive that, and rar is read only by RetroArch's newer source.
     */
    @Test fun anArchiveIsSupportedOnlyWhereRetroArchOrTheCoreOpensIt() {
        for (core in listOf("fceumm", "nestopia", "snes9x", "gambatte", "mgba", "stella", "stella2014", "stella2023", "handy",
                "mednafen_ngp", "mednafen_wswan", "ppsspp", "melonds", "mupen64plus_next", "mupen64plus_next_gles3",
                "fbneo")) {
            for (archive in listOf("zip", "7z")) {
                assertEquals("$core opens a .$archive", FormatAnswer.Supported, formats(core).answer(archive))
            }
        }
        for (core in listOf("genesis_plus_gx", "picodrive", "mednafen_pce_fast", "swanstation", "pcsx_rearmed",
                "flycast")) {
            for (archive in listOf("zip", "7z")) {
                assertEquals("$core: a .$archive may hold a set", FormatAnswer.Unknown, formats(core).answer(archive))
            }
        }
        // yabasanshiro blocks extraction and its source opens no archive; the Odin showed it failing on .7z (INV-628).
        for (archive in listOf("zip", "7z")) {
            assertEquals("yabasanshiro is handed the .$archive itself", FormatAnswer.Unsupported, formats("yabasanshiro").answer(archive))
        }
        for (route in retroArch) {
            assertEquals("${route.id}: rar is newer than RetroArch's releases", FormatAnswer.Unknown,
                route.formats.answer("rar"))
        }
        // Flycast's archives and bin are arcade boards (core/emulator.cpp getGamePlatform); its routes here are Dreamcast.
        assertEquals(setOf("dreamcast"), retroArch.filter { core(it) == "flycast" }.flatMap { it.systems }.toSet())
        for (type in listOf("zip", "7z", "bin", "dat", "lst")) {
            assertEquals("flycast .$type is an arcade set", FormatAnswer.Unknown, formats("flycast").answer(type))
        }
    }

    /**
     * A type is recorded failing on a core only with a source (INV-396): yabasanshiro's archives, from its source's
     * block_extract and the Odin run of 2026-10-27 (baseline 1049). Every other core records none.
     */
    @Test fun noRetroArchRouteRecordsAFailureWithoutASource() {
        val sourced = mapOf("yabasanshiro" to setOf("zip", "7z"))
        for (route in retroArch) {
            assertEquals("${route.id}: only a sourced failure", sourced[core(route)] ?: emptySet<String>(), route.formats.unsupported)
        }
        for (route in EmulatorRoutes.ALL) {
            assertTrue("${route.id}: no type both ways", route.formats.supported.none { it in route.formats.unsupported })
        }
    }
}
