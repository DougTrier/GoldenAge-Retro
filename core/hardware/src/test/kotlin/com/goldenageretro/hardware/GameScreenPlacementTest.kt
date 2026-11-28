/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The per-game screen order is relative to the confirmed roles (IMPLEMENTATION-BASELINE-558; INV-77, INV-67): not
 * swapped is the games role, swapped the library role, one screen ignores it, and an unsettled screen set claims nothing.
 */
class GameScreenPlacementTest {
    private val bottom = DisplaySignature("Bottom", true, 55 to 90, null, null)
    private val top = DisplaySignature("Top", null, 60 to 100, null, null)
    private val tv = DisplaySignature("Living Room TV", null, 600 to 1000, null, null)

    // The handheld as first confirmed: 1 is the bottom panel, 2 the top; games on the top.
    private val handheld = Arrangement(mapOf(Label.One to bottom, Label.Two to top),
        PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
    private val applied = Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 1), MatchConfidence.Confirmed)

    @Test fun `not swapped follows the games role and swapped follows the library role`() {
        assertEquals(1, GameScreenPlacement.gamesDisplay(applied, swapped = false))
        assertEquals(0, GameScreenPlacement.gamesDisplay(applied, swapped = true))
    }

    @Test fun `placing a game never changes the arrangement or its encoded text`() {
        val encoded = ArrangementCodec.encode(handheld)
        val before = handheld.copy()
        for (swapped in listOf(false, true, false)) GameScreenPlacement.gamesDisplay(applied, swapped)
        assertEquals(before, applied.arrangement)
        assertEquals(encoded, ArrangementCodec.encode(applied.arrangement))
    }

    @Test fun `on one screen the game goes there whatever its order`() {
        val single = Resolution.SingleScreen(0, listOf(handheld))
        assertEquals(0, GameScreenPlacement.gamesDisplay(single, swapped = false))
        assertEquals(0, GameScreenPlacement.gamesDisplay(single, swapped = true))
        val oneScreenRecord = Arrangement(mapOf(Label.One to bottom), PhysicalLayout.Single(Label.One),
            ContentRoles(Label.One, Label.One))
        val oneLabel = Resolution.Apply(oneScreenRecord, mapOf(Label.One to 4), MatchConfidence.Confirmed)
        assertEquals(4, GameScreenPlacement.gamesDisplay(oneLabel, swapped = true))
    }

    @Test fun `after identifying the screens again with the layout reversed the order still means the other role`() {
        // The user re-identified: 1 is now the top panel and 2 the bottom, and games stay on the top (now role 1).
        val reidentified = Arrangement(mapOf(Label.One to top, Label.Two to bottom),
            PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(gamesOn = Label.One, libraryOn = Label.Two))
        val again = Resolution.Apply(reidentified, mapOf(Label.One to 1, Label.Two to 0), MatchConfidence.Confirmed)
        assertEquals("not swapped: still the top panel", 1, GameScreenPlacement.gamesDisplay(again, swapped = false))
        assertEquals("swapped: still the library's panel", 0, GameScreenPlacement.gamesDisplay(again, swapped = true))
        // The top panel returns under a new session ID: the order follows the role, not a remembered ID.
        val returned = Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 7), MatchConfidence.Confirmed)
        assertEquals(7, GameScreenPlacement.gamesDisplay(returned, swapped = false))
        // Docked: the same order means the docked configuration's own library screen.
        val docked = Arrangement(mapOf(Label.One to bottom, Label.Two to tv), PhysicalLayout.SideBySide(Label.One, Label.Two),
            ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
        val dock = Resolution.Apply(docked, mapOf(Label.One to 0, Label.Two to 2), MatchConfidence.Confirmed)
        assertEquals(2, GameScreenPlacement.gamesDisplay(dock, swapped = false))
        assertEquals(0, GameScreenPlacement.gamesDisplay(dock, swapped = true))
    }

    @Test fun `an unsettled screen set or a running game claims no display`() {
        for (resolution in listOf(Resolution.NeedsSetup(setOf(0, 1)), Resolution.NeedsIdentification(setOf(0, 1)),
                Resolution.Deferred(applied), Resolution.NoSurface)) {
            assertNull("$resolution", GameScreenPlacement.gamesDisplay(resolution, swapped = false))
            assertNull("$resolution", GameScreenPlacement.gamesDisplay(resolution, swapped = true))
        }
    }
}
