/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-840 (the Thor, 2026-11-05: busy cartridge labels are hard to read): a landed game's clean title is written whole on
 * the base bar's nameplate, inside the strip Doug marked, and nothing is written while no game has landed.
 */
@RunWith(AndroidJUnit4::class)
class PrizeTitlePlate1153Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var title by mutableStateOf<String?>(null)

    @Before fun proofOnly() = assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    /** The strip at the Thor's scale: the 1672 x 941 picture across a 1920 x 1080 screen at density 2.75. */
    private fun render() {
        val unit = (1080f / CabinetArt.HEIGHT / 2.75f).dp
        ui.activityRule.scenario.onActivity { it.setContent {
            PrizeTitlePlate(theme, title, unit,
                Modifier.requiredSize(unit * CabinetArt.titleStrip.width, unit * CabinetArt.titleStrip.height))
        } }
        ui.waitForIdle()
    }

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = ui.onNodeWithText(text).fetchSemanticsNode()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    @Test fun aLandedTitleIsWrittenWholeInsideTheStrip() {
        render()
        for (name in listOf("Lemmings", "The Legend of Zelda: Ocarina of Time", "Castlevania: Symphony of the Night")) {
            ui.runOnIdle { title = name }
            ui.waitForIdle()
            val drawn = layout(name)
            // Not hasVisualOverflow: a one-line ellipsized paragraph is laid out at the full width, so it always reports
            // a width overflow; what matters is that no letter was cut for "…" and none falls below the plate.
            assertFalse("$name is not shortened", drawn.isLineEllipsized(0))
            assertFalse("$name fits the plate's height", drawn.didOverflowHeight)
            assertEquals("$name on one line", 1, drawn.lineCount)
            val node = ui.onNodeWithText(name).fetchSemanticsNode()
            assertTrue("$name is drawn", node.size.width > 0 && node.size.height > 0)
        }
    }

    @Test fun nothingIsWrittenWhileNoGameHasLanded() {
        title = "Lemmings"
        render()
        ui.onNodeWithText("Lemmings").fetchSemanticsNode()
        for (none in listOf<String?>(null, "", "  ")) {
            ui.runOnIdle { title = none }
            ui.waitForIdle()
            assertEquals("no name with $none", 0, ui.onAllNodesWithText("Lemmings").fetchSemanticsNodes().size)
        }
    }
}
