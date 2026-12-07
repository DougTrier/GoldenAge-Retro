/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import androidx.annotation.StringRes
import com.goldenageretro.launcher.R

/**
 * What a person must set up in an emulator before Goldenage can start a game in it (INV-801; Doug, 2026-11-04: "we
 * need to let the people know they need to add it to the list"). Notes cover a native library, folder permission or
 * confirmation needed for a reviewed interface. Each is proven or documented: Yaba Sanshiro 2 Pro
 * on the Odin (baseline 1124), melonDS by its own README (EMULATOR-CONTRACTS.md), Vita3K by its title IDs (baseline 1113).
 */
internal object EmulatorNotes {
    private val NOTES = mapOf(
        "yabasanshiro-pro.uri" to R.string.note1125_yaba,
        "melonds.launch" to R.string.note1125_melonds,
        "vita3k.title" to R.string.note1125_vita3k,
        "watermelonds.launch" to R.string.note25_watermelon,
        "seedlessds.view" to R.string.note25_seedless,
        "cemu.view" to R.string.note25_wiiu,
        "cemu-debug.view" to R.string.note25_wiiu,
        "cidemu.view" to R.string.note25_wiiu,
        "nethersx2.boot" to R.string.note25_nether,
        "classicboy.nes" to R.string.note25_classicboy,
        "noods.path" to R.string.note25_native_exit,
        "hataroid.floppy" to R.string.note25_native_exit,
        "mame-current.view" to R.string.note25_native_exit,
        "mame-0139.view" to R.string.note25_native_exit,
        "gopher64.view" to R.string.note25_native_exit,
        "emubox.psx" to R.string.note25_native_exit,
        "scummvm.target" to R.string.note25_scummvm,
        "aps3e.directory" to R.string.note25_aps3e,
        "panda3ds.library" to R.string.note25_panda,
        "j2me-loader.converted" to R.string.note25_converted_java,
        "jl-mod.converted" to R.string.note25_converted_java,
        "citra-antutu.gamepath" to R.string.note25_citra_antutu,
        "eightbitwonders.import" to R.string.note25_eightbit,
        "nesoid.path" to R.string.note25_nesoid,
        "eka2l1.file" to R.string.note25_eka,
        "eka2l1-dualstick.file" to R.string.note25_eka,
    )

    @StringRes fun forRoute(routeId: String): Int? = NOTES[routeId]
}
