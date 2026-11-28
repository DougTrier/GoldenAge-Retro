/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-656 (baseline 1058): the scrape chooser's Get and Cancel are always whole on screen, however tall its choices.
 * Found on the Thor's lower screen (1240 x 1080), where the Video and Manual row pushed both buttons past the edge.
 * The test gives the card a space too short for its choices, the same on every device.
 */
@RunWith(AndroidJUnit4::class)
class ScrapeChooserFit1058Test {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun getAndCancelStayWholeOnScreenWhenTheChoicesDoNot() {
        // A space shorter than the Thor's lower screen gives the card (300 dp; that screen leaves about 440 dp).
        ui.setContent {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(540.dp).height(300.dp)
                .testTag("space")) {
                ScrapeChooser(theme, "Nintendo 64 · 127 games", SCRAPE_ORDER, emptyMap(), hasDetails = true, file = null,
                    onGet = {}, onCancel = {}, inDialog = false)
            }
        }
        ui.waitForIdle()
        // The space's position and size, not its bounds: bounds are clipped and would hide an overflow.
        val space = ui.onNodeWithTag("space").fetchSemanticsNode()
        val top = space.positionInWindow.y
        val bottom = top + space.size.height
        for (label in listOf(context.getString(R.string.scrape_get), context.getString(R.string.scrape_cancel))) {
            val node = ui.onAllNodesWithText(label).fetchSemanticsNodes().single()
            val y = node.positionInWindow.y
            val end = y + node.size.height
            assertTrue("$label is cut off: $y..$end outside $top..$bottom", node.size.height >= 24 && end <= bottom + 0.5f && y >= top - 0.5f)
        }
        // The choices are there to scroll to: the last one exists, even if it is not drawn yet.
        ui.onNodeWithText(context.getString(R.string.scrape_choose_details)).assertExists()
    }
}
