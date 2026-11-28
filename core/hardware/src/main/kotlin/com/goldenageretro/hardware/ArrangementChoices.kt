/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** The answers on the approved "Which number is on the top screen?" step (WF-02, C32/AS-01). */
enum class LayoutChoice { OneOnTop, TwoOnTop, SideBySide, OneScreen }

/**
 * Turns the setup answers into a candidate [Arrangement] (IMPLEMENTATION-BASELINE-27). Every label seen stays in the
 * arrangement, including for "Use one screen", so the choice is remembered for this exact set of displays. Roles
 * default to games on top (or left) and the library below (or right), as DISPLAYS.md suggests; the user changes them
 * separately from the physical position.
 */
object ArrangementChoices {
    fun build(labels: Map<Label, DisplaySignature>, choice: LayoutChoice, gamesOn: Label? = null, libraryOn: Label? = null): Arrangement {
        require(Label.One in labels) { "Screen 1 is always the screen showing the question" }
        val layout = when (choice) {
            LayoutChoice.OneOnTop -> PhysicalLayout.Vertical(Label.One, Label.Two)
            LayoutChoice.TwoOnTop -> PhysicalLayout.Vertical(Label.Two, Label.One)
            LayoutChoice.SideBySide -> PhysicalLayout.SideBySide(Label.One, Label.Two)
            LayoutChoice.OneScreen -> PhysicalLayout.Single(Label.One)
        }
        require(labels.keys.containsAll(layout.labels)) { "Two screens are needed for $choice" }
        val (defaultGames, defaultLibrary) = when (layout) {
            is PhysicalLayout.Vertical -> layout.top to layout.bottom
            is PhysicalLayout.SideBySide -> layout.left to layout.right
            is PhysicalLayout.Single -> layout.label to layout.label
        }
        val roles = ContentRoles(gamesOn ?: defaultGames, libraryOn ?: defaultLibrary)
        require(layout !is PhysicalLayout.Single || (roles.gamesOn == layout.label && roles.libraryOn == layout.label)) {
            "With one screen, games and the library both use it"
        }
        require(roles.gamesOn in layout.labels && roles.libraryOn in layout.labels) { "Roles must use a screen in the layout" }
        return Arrangement(labels, layout, roles)
    }

    /**
     * The number (1 or 2) of the screen the device's catalog record says is on top, when [arrangement] puts the other
     * one on top; null when they agree, the record says nothing, the screens sit side by side or the named screen is
     * not one of these two (INV-832). It only informs: the person's answer is kept as given.
     */
    fun contradictedTop(arrangement: Arrangement, topScreen: String?): Int? {
        val layout = arrangement.layout as? PhysicalLayout.Vertical ?: return null
        val named = arrangement.labels.entries.filter { it.value.name != null && it.value.name == topScreen }
        val actual = named.singleOrNull()?.key ?: return null
        return if (layout.top == actual) null else if (actual == Label.One) 1 else 2
    }
}
