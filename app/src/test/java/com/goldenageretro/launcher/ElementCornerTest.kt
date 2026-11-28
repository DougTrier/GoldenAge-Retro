/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Test

/** Baseline 1052 (INV-634): roundness makes a button a pill and never turns a panel into an oval. */
class ElementCornerTest {
    private val density = Density(1f)

    @Test fun fullRoundnessMakesAButtonAPill() {
        assertEquals(20f, ElementCorner(1f, 32f).toPx(Size(160f, 40f), density))
        assertEquals(0f, ElementCorner(0f, 32f).toPx(Size(160f, 40f), density))
    }

    /** Forced red: a percent-of-side corner gives a 600x400 panel a 200 px radius, an oval that clips its content. */
    @Test fun aLargeSurfaceStopsAtHalfAButtonsHeight() {
        assertEquals(32f, ElementCorner(1f, 32f).toPx(Size(600f, 400f), density))
        assertEquals(16f, ElementCorner(0.5f, 32f).toPx(Size(600f, 400f), density))
    }

    /** The slider's starting value draws the theme's own corner on any surface at least a button tall. */
    @Test fun theStartingValueIsTheThemesCorner() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val corner = theme.metric(MetricRole.CORNER)
        val action = theme.metric(MetricRole.ACTION)
        val startingPercent = corner / action * 100f
        assertEquals(corner, ElementCorner(startingPercent / 50f, action / 2f).toPx(Size(600f, 400f), density), 0.01f)
    }
}
