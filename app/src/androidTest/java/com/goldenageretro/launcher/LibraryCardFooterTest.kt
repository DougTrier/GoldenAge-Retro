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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The S25 landscape capture left 209 dp inside each card and rendered the Android source as “An…”. */
@RunWith(AndroidJUnit4::class)
class LibraryCardFooterTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun landscapeSourceIsWholeAndActionsRemainReachable() = checkFooter(209, 1f)

    @Test fun largeTextMovesActionsBelowTheSource() = checkFooter(209, 1.5f)

    @Test fun wideFooterKeepsActionsBesideTheSource() = checkFooter(310, 1f)

    private fun checkFooter(widthDp: Int, fontScale: Float) {
        var favorites = 0
        var plays = 0
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val density = Density(LocalDensity.current.density, fontScale)
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.width(widthDp.dp).testTag("footer")) {
                        LibraryCardFooter(theme, "Android", 1L, subtitle = "") {
                            CardButton(theme, "☆", ThemeElement.FAVORITE_BUTTON, "Favorite", Modifier) { favorites++ }
                            CardButton(theme, "▶", ThemeElement.PLAY_BUTTON, "Play", Modifier) { plays++ }
                        }
                    }
                }
            }
        }
        val source = ui.onNodeWithText("Android", useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        source.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse("the complete source is readable", layouts.single().isLineEllipsized(0))
        val title = source.fetchSemanticsNode().boundsInRoot
        val footer = ui.onNodeWithTag("footer").fetchSemanticsNode().boundsInRoot
        for (label in listOf("Favorite", "Play")) {
            val action = ui.onNodeWithText(label).assertIsDisplayed()
            val bounds = action.fetchSemanticsNode().boundsInRoot
            assertTrue("button inside footer", bounds.left >= footer.left && bounds.right <= footer.right)
            if (widthDp == 310) assertTrue("one row", bounds.top < title.bottom)
            else assertTrue("buttons below the text", bounds.top >= title.bottom)
            action.performClick()
        }
        ui.runOnIdle {
            assertEquals(1, favorites)
            assertEquals(1, plays)
        }
    }
}
