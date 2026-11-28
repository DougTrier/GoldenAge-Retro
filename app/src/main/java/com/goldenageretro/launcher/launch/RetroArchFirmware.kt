/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import java.util.Locale

/**
 * The BIOS files a RetroArch core itself declares it cannot start without (baseline 1050, INV-630), from each core's
 * libretro core-info file at 5a74858a: only a file marked `opt = "false"`, or a core whose description says a BIOS is
 * required. A file a core lists as optional is never named, so a game is never refused for something the core can do
 * without. Goldenage only reports a missing file as the reason a game cannot start; it never recommends or sources one
 * (Doug, 2026-10-28).
 */
internal object RetroArchFirmware {
    /** [files] are paths under RetroArch's system folder; with [anyOf], one of them is enough. */
    data class Requirement(val files: List<String>, val anyOf: Boolean)

    private val REQUIRED = mapOf(
        // yabasanshiro_libretro.info: firmware0_path "saturn_bios.bin", firmware0_opt "false".
        "yabasanshiro" to Requirement(listOf("saturn_bios.bin"), anyOf = false),
        // swanstation_libretro.info: "A 'BIOS' ROM image is required to start the emulator and to play games"; any one of
        // its five listed images.
        "swanstation" to Requirement(listOf("scph5501.bin", "scph5500.bin", "scph5502.bin", "psxonpsp660.bin", "ps1_rom.bin"),
            anyOf = true),
        // ppsspp_libretro.info: firmware0_path "PPSSPP/ppge_atlas.zim", firmware0_opt "false".
        "ppsspp" to Requirement(listOf("PPSSPP/ppge_atlas.zim"), anyOf = false),
        // The IMP-32.23 cores (baseline 1129, INV-809), from their core-info files read 2026-11-04 (libretro-core-info
        // master): only files marked firmwareN_opt "false". Found on the Thor: ColecoVision started to a grey screen
        // and Amiga to a black one, with nothing said.
        // gearcoleco_libretro.info: colecovision.rom required.
        "gearcoleco" to Requirement(listOf("colecovision.rom"), anyOf = false),
        // freeintv_libretro.info: exec.bin and grom.bin, both required.
        "freeintv" to Requirement(listOf("exec.bin", "grom.bin"), anyOf = false),
        // o2em_libretro.info: four alternative BIOS images (Odyssey 2, Videopac, Videopac+, Jopac); one is enough.
        "o2em" to Requirement(listOf("o2rom.bin", "c52.bin", "g7400.bin", "jopac.bin"), anyOf = true),
        // mednafen_pcfx_libretro.info: pcfx.rom required.
        "mednafen_pcfx" to Requirement(listOf("pcfx.rom"), anyOf = false),
        // puae_libretro.info: kick34005.A500 (A500) and kick40068.A1200 (A1200) required, one per model; either starts a game.
        "puae" to Requirement(listOf("kick34005.A500", "kick40068.A1200"), anyOf = true),
        // bluemsx_libretro.info: its Databases and Machines folders, named by these files.
        "bluemsx" to Requirement(listOf("Databases/msxromdb.xml", "Machines/Shared Roms/MSX.rom"), anyOf = false),
    )

    fun requirement(core: String): Requirement? = REQUIRED[core]

    /**
     * The files of [requirement] missing from [present] (paths under the system folder, any case), or null when it is
     * met: all of them, or one of them for [Requirement.anyOf].
     */
    fun missing(requirement: Requirement, present: Set<String>): List<String>? {
        val have = present.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val absent = requirement.files.filter { it.lowercase(Locale.ROOT) !in have }
        val met = if (requirement.anyOf) absent.size < requirement.files.size else absent.isEmpty()
        return if (met) null else absent
    }
}
