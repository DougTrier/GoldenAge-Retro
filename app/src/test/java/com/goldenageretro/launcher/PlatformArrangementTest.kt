/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.PlatformArrangement.Move
import com.goldenageretro.launcher.PlatformArrangement.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** The person's platform order and the platforms off the list (INV-826): as kept, new ones after, nothing lost. */
class PlatformArrangementTest {
    private fun keys(order: List<String>, hidden: Set<String> = emptySet(), items: List<String?> = listOf("snes", "n64", "gb", null, "psx")) =
        PlatformArrangement.arrange(items, { it }, State(order, hidden)).let { it.shown to it.hidden }

    @Test fun theChosenOrderComesFirstAndNewPlatformsFollowInTheirOwnOrder() {
        assertEquals(listOf("snes", "n64", "gb", "psx", null) to emptyList<String?>(), keys(emptyList()))
        assertEquals(listOf("psx", "gb", "snes", "n64", null) to emptyList<String?>(), keys(listOf("psx", "gb")))
        assertEquals("a key no longer in the library is ignored", listOf("gb", "snes", "n64", "psx", null) to emptyList<String?>(),
            keys(listOf("gone", "gb")))
    }

    @Test fun aPlatformOffTheListKeepsItsPlaceApartAndNothingIsLost() {
        val (shown, hidden) = keys(listOf("psx", "gb"), hidden = setOf("gb", "n64"))
        assertEquals(listOf("psx", "snes", null), shown)
        assertEquals(listOf("gb", "n64"), hidden)
        assertEquals("every platform is still somewhere", 5, shown.size + hidden.size)
    }

    @Test fun movesKeepTheWholeOrderAndStopAtTheEnds() {
        val shown = listOf("snes", "n64", "gb")
        assertEquals(listOf("n64", "snes", "gb"), PlatformArrangement.moved(shown, "n64", Move.Up))
        assertEquals(listOf("snes", "gb", "n64"), PlatformArrangement.moved(shown, "n64", Move.Down))
        assertEquals(listOf("gb", "snes", "n64"), PlatformArrangement.moved(shown, "gb", Move.Top))
        assertEquals("the first cannot go up", shown, PlatformArrangement.moved(shown, "snes", Move.Up))
        assertEquals("the last cannot go down", shown, PlatformArrangement.moved(shown, "gb", Move.Down))
        assertEquals("an unknown key changes nothing", shown, PlatformArrangement.moved(shown, "psx", Move.Top))
    }
}
