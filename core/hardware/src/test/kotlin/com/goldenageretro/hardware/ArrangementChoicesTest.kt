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
import org.junit.Assert.assertThrows
import org.junit.Test

/** docs/baselines/IMPLEMENTATION-BASELINE-27.md: the setup answers become one candidate arrangement. */
class ArrangementChoicesTest {
    private fun signature(name: String) = DisplaySignature(null, null, null, null, name)
    private val two = mapOf(Label.One to signature("Built-in"), Label.Two to signature("Second"))

    @Test
    fun `each answer gives its layout with games on top or left by default`() {
        assertEquals(PhysicalLayout.Vertical(Label.Two, Label.One), ArrangementChoices.build(two, LayoutChoice.TwoOnTop).layout)
        assertEquals(ContentRoles(Label.Two, Label.One), ArrangementChoices.build(two, LayoutChoice.TwoOnTop).roles)
        assertEquals(ContentRoles(Label.One, Label.Two), ArrangementChoices.build(two, LayoutChoice.OneOnTop).roles)
        assertEquals(PhysicalLayout.SideBySide(Label.One, Label.Two), ArrangementChoices.build(two, LayoutChoice.SideBySide).layout)
    }

    @Test
    fun `roles are chosen separately from the physical position`() {
        val swapped = ArrangementChoices.build(two, LayoutChoice.TwoOnTop, gamesOn = Label.One, libraryOn = Label.Two)
        assertEquals(PhysicalLayout.Vertical(Label.Two, Label.One), swapped.layout)
        assertEquals(ContentRoles(Label.One, Label.Two), swapped.roles)
    }

    @Test
    fun `use one screen keeps both screens in the record so the choice is remembered for this pair`() {
        val one = ArrangementChoices.build(two, LayoutChoice.OneScreen)
        assertEquals(PhysicalLayout.Single(Label.One), one.layout)
        assertEquals(ContentRoles(Label.One, Label.One), one.roles)
        assertEquals(ArrangementChoices.build(two, LayoutChoice.TwoOnTop).configurationKey, one.configurationKey)
    }

    @Test
    fun `impossible answers are refused rather than guessed`() {
        assertThrows(IllegalArgumentException::class.java) {
            ArrangementChoices.build(two, LayoutChoice.OneScreen, gamesOn = Label.Two)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArrangementChoices.build(mapOf(Label.One to signature("Built-in")), LayoutChoice.TwoOnTop)
        }
    }

    /**
     * INV-832 (the Thor, 2026-11-05): "2 is on top" was answered while screen 2 was the bottom one, and every game then
     * opened on the bottom screen. A catalog that names the top screen says which number it is; otherwise nothing.
     */
    @Test
    fun `an answer that puts the catalog's top screen at the bottom names the real top screen`() {
        val thor = mapOf(Label.One to signature("Built-in Screen"), Label.Two to signature("Screen-2"))
        assertEquals(1, ArrangementChoices.contradictedTop(ArrangementChoices.build(thor, LayoutChoice.TwoOnTop), "Built-in Screen"))
        assertEquals(null, ArrangementChoices.contradictedTop(ArrangementChoices.build(thor, LayoutChoice.OneOnTop), "Built-in Screen"))
        val reversed = mapOf(Label.One to signature("Screen-2"), Label.Two to signature("Built-in Screen"))
        assertEquals(2, ArrangementChoices.contradictedTop(ArrangementChoices.build(reversed, LayoutChoice.OneOnTop), "Built-in Screen"))
        assertEquals("no record, no claim", null, ArrangementChoices.contradictedTop(ArrangementChoices.build(thor, LayoutChoice.TwoOnTop), null))
        assertEquals("side by side has no top", null,
            ArrangementChoices.contradictedTop(ArrangementChoices.build(thor, LayoutChoice.SideBySide), "Built-in Screen"))
        assertEquals("a screen the record does not name", null,
            ArrangementChoices.contradictedTop(ArrangementChoices.build(two, LayoutChoice.TwoOnTop), "Built-in Screen"))
        val same = mapOf(Label.One to DisplaySignature(null, null, 60 to 110, null, "Built-in Screen"),
            Label.Two to DisplaySignature(null, null, 60 to 70, null, "Built-in Screen"))
        assertEquals("two screens with that name prove nothing", null,
            ArrangementChoices.contradictedTop(ArrangementChoices.build(same, LayoutChoice.TwoOnTop), "Built-in Screen"))
    }
}
