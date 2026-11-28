/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.NeedsReviewService.System
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-798: the full system list puts the systems this device can play first, each with the emulators that play it
 * beneath it, and says plainly when none is installed. Doug, 2026-11-04: "we should display them for people who do not
 * know".
 */
class EmulatorChoices1123Test {
    private val all = listOf(System("saturn", "Saturn"), System("playstation", "PlayStation"), System("gamecube", "GameCube"),
        System("dreamcast", "Dreamcast"))
    private val none = "No emulator for it is installed yet"

    @Test fun playableSystemsComeFirstWithTheirEmulatorsNamed1123() {
        val names = mapOf("playstation" to listOf("DuckStation", "RetroArch"), "gamecube" to listOf("Dolphin"),
            "saturn" to emptyList())
        val (order, under) = emulatorChoices(all, names, none)
        assertEquals(listOf("gamecube", "playstation", "dreamcast", "saturn"), order.map { it.platformId })
        assertEquals("DuckStation, RetroArch", under["playstation"])
        assertEquals(none, under["saturn"])
        assertEquals("a system nothing was read for says none too", none, under["dreamcast"])
    }

    @Test fun beforeTheNamesAreReadTheListIsAsBefore1123() {
        val (order, under) = emulatorChoices(all, emptyMap(), none)
        assertEquals(all, order)
        assertEquals(emptyMap<String, String>(), under)
    }
}
