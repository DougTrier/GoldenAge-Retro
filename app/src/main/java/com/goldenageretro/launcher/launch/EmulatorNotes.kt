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
 * need to let the people know they need to add it to the list"). Only the emulators that play nothing but their own
 * library: most open the game Goldenage hands them, and have no note. Each is proven or documented: Yaba Sanshiro 2 Pro
 * on the Odin (baseline 1124), melonDS by its own README (EMULATOR-CONTRACTS.md), Vita3K by its title IDs (baseline 1113).
 */
internal object EmulatorNotes {
    private val NOTES = mapOf(
        "yabasanshiro-pro.uri" to R.string.note1125_yaba,
        "melonds.launch" to R.string.note1125_melonds,
        "vita3k.title" to R.string.note1125_vita3k,
    )

    @StringRes fun forRoute(routeId: String): Int? = NOTES[routeId]
}
