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

    @Test fun nonPlatformMenuButtonsMoveFreelyAlongsidePlatforms() {
        val unified = listOf(
            SidebarMenuKeys.ALL,
            SidebarMenuKeys.RANDOM,
            SidebarMenuKeys.ANDROID,
            SidebarMenuKeys.NATIVE_PORTS,
            SidebarMenuKeys.PC_STEAM,
            SidebarMenuKeys.COLLECTIONS,
            SidebarMenuKeys.DISCOVER,
            "nintendo-3ds",
            "switch",
        )
        // Move a console platform up past Discover, and move Random game down past Android
        val afterConsoleUp = PlatformArrangement.moved(unified, "nintendo-3ds", Move.Up)
        assertEquals(SidebarMenuKeys.DISCOVER, afterConsoleUp[7])
        assertEquals("nintendo-3ds", afterConsoleUp[6])

        val afterRandomDown = PlatformArrangement.moved(afterConsoleUp, SidebarMenuKeys.RANDOM, Move.Down)
        assertEquals(SidebarMenuKeys.ANDROID, afterRandomDown[1])
        assertEquals(SidebarMenuKeys.RANDOM, afterRandomDown[2])

        val afterSteamTop = PlatformArrangement.moved(afterRandomDown, SidebarMenuKeys.PC_STEAM, Move.Top)
        assertEquals(SidebarMenuKeys.PC_STEAM, afterSteamTop[0])
        assertEquals(SidebarMenuKeys.ALL, afterSteamTop[1])

        // Hide Discover from the unified list while keeping All platforms non-hideable
        assertEquals(false, SidebarMenuKeys.canHide(SidebarMenuKeys.ALL))
        assertEquals(true, SidebarMenuKeys.canHide(SidebarMenuKeys.RANDOM))
        assertEquals(true, SidebarMenuKeys.canHide(SidebarMenuKeys.DISCOVER))
        val arranged = PlatformArrangement.arrange(unified, { it }, State(afterSteamTop, setOf(SidebarMenuKeys.DISCOVER)))
        assertEquals(listOf(SidebarMenuKeys.DISCOVER), arranged.hidden)
        assertEquals(unified.size - 1, arranged.shown.size)
    }
}
