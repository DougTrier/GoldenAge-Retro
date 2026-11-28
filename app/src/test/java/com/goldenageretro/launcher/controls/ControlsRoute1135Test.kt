/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.launcher.launch.RouteOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-819: a game's Controls shows the emulator Play would use: the recorded one, or the only one installed. Found on the
 * Thor, November 4, 2026: Pikmin 2 and Mario Kart 8 Deluxe played with Eden, the Switch's only emulator there, while
 * Controls said to choose one first.
 */
class ControlsRoute1135Test {
    private fun option(id: String, current: Boolean = false) = RouteOption(id, id, current, "fingerprint")

    @Test fun theOnlyInstalledEmulatorIsTheOnePlayUses1135() {
        assertEquals("eden", controlsRouteOf(listOf(option("eden"))))
    }

    @Test fun aRecordedChoiceWinsOverTheOthers1135() {
        assertEquals("b", controlsRouteOf(listOf(option("a"), option("b", current = true), option("c"))))
    }

    @Test fun severalWithNoneRecordedAsksForAChoice1135() {
        assertNull(controlsRouteOf(listOf(option("a"), option("b"))))
        assertNull(controlsRouteOf(emptyList()))
    }
}
