/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-817, baseline 1136 (Doug, 2026-11-04: "Especially if there is no indication that it is a scrollable element"):
 * a shared pane says when more of it is below, and stops saying so once its last line is in view; a pane whose content
 * fits says nothing.
 */
@RunWith(AndroidJUnit4::class)
class PaneMoreBelow1136Test {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private fun moreBelow(value: Boolean) = SemanticsMatcher.expectValue(MoreBelow, value)

    @Test fun aPaneWithMoreBelowSaysSoUntilItsLastLineIsShown1136() {
        ui.setContent {
            Box(Modifier.width(320.dp).height(220.dp)) {
                Pane(theme, "Tall pane") { repeat(30) { Copy("Line $it", theme) } }
            }
        }
        ui.waitForIdle()
        assertEquals(1, ui.onAllNodes(moreBelow(true)).fetchSemanticsNodes().size)
        ui.onNodeWithText("Line 29").performScrollTo()
        ui.waitForIdle()
        assertEquals(0, ui.onAllNodes(moreBelow(true)).fetchSemanticsNodes().size)
        assertEquals(1, ui.onAllNodes(moreBelow(false)).fetchSemanticsNodes().size)
    }

    @Test fun aPaneThatFitsSaysNothingIsBelow1136() {
        ui.setContent {
            Box(Modifier.width(320.dp).height(400.dp)) {
                Pane(theme, "Short pane") { Copy("One line", theme) }
            }
        }
        ui.waitForIdle()
        assertEquals(0, ui.onAllNodes(moreBelow(true)).fetchSemanticsNodes().size)
    }
}
