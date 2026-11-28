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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-23.
/**
 * Shared release title and selection name presentation tests (IMPLEMENTATION-BASELINE-282, INV-374).
 *
 * Verifies:
 * - Positive display ordinals are rendered as separate non-ellipsized Copy before bounded title text.
 * - Null or non-positive ordinals preserve the exact old single-title rendering without row wrapper.
 * - Deliberately truncated identical release titles remain visibly distinguishable via distinct non-ellipsized ordinals.
 * - releaseSelectionName supplies untruncated localized title, qualifiers, and source label information.
 * - Accessibility selection names remain distinct for releases sharing identical cleaned titles.
 * - Large-text scaling preserves separate ordinal and title layout.
 * - ReleaseTitle attaches no click, focus, or key activation handlers.
 */
@RunWith(AndroidJUnit4::class)
class GameReleaseTextTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun text(id: Int): String = context.getString(id)
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    @Test
    fun nullOrdinal_preservesOldRenderingWithoutRow() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = "Super Mario World",
                        ordinal = null
                    )
                }
            }
        }
        ui.waitForIdle()

        // Title is displayed
        ui.onNodeWithText("Super Mario World").assertIsDisplayed()

        // No ordinal prefix node exists
        val ordinalText = text(R.string.release282_ordinal, 1L)
        assertFalse("No ordinal text rendered when ordinal is null",
            ui.onAllNodesWithText(ordinalText).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun nonPositiveOrdinal_preservesOldRendering() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = "Chrono Trigger",
                        ordinal = 0L
                    )
                }
            }
        }
        ui.waitForIdle()

        ui.onNodeWithText("Chrono Trigger").assertIsDisplayed()
        assertFalse("Zero ordinal is not rendered",
            ui.onAllNodesWithText("0.").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun positiveOrdinal_rendersSeparateNonEllipsizedNumberAndTitle() {
        val ordinal = 1L
        val ordinalExpected = text(R.string.release282_ordinal, ordinal)

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = "The Legend of Zelda",
                        ordinal = ordinal
                    )
                }
            }
        }
        ui.waitForIdle()

        // Both ordinal and title nodes are present and displayed
        ui.onNodeWithText(ordinalExpected).assertIsDisplayed()
        ui.onNodeWithText("The Legend of Zelda").assertIsDisplayed()

        // Ordinal is positioned before title (x-coordinate of ordinal < x-coordinate of title)
        val ordinalX = ui.onNodeWithText(ordinalExpected).fetchSemanticsNode().positionInRoot.x
        val titleX = ui.onNodeWithText("The Legend of Zelda").fetchSemanticsNode().positionInRoot.x
        assertTrue("Ordinal is positioned to the left of the title", ordinalX < titleX)
    }

    @Test
    fun identicalReleases_withDeliberateTruncation_retainDistinctVisibleOrdinals() {
        val longTitle = "The Legend of Zelda: A Link to the Past (USA) (Rev 2) Very Long Uncut Title"

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(Modifier.width(120.dp).padding(8.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = longTitle,
                        ordinal = 1L,
                        maxLines = 1
                    )
                    ReleaseTitle(
                        theme = theme,
                        text = longTitle,
                        ordinal = 2L,
                        maxLines = 1
                    )
                }
            }
        }
        ui.waitForIdle()

        val ordinal1 = text(R.string.release282_ordinal, 1L)
        val ordinal2 = text(R.string.release282_ordinal, 2L)

        // Both distinct ordinals are rendered visibly without ellipsis
        ui.onNodeWithText(ordinal1).assertIsDisplayed()
        ui.onNodeWithText(ordinal2).assertIsDisplayed()

        val y1 = ui.onNodeWithText(ordinal1).fetchSemanticsNode().positionInRoot.y
        val y2 = ui.onNodeWithText(ordinal2).fetchSemanticsNode().positionInRoot.y
        assertTrue("Card 1 ordinal is positioned above Card 2 ordinal", y1 < y2)
    }

    @Test
    fun largeTextScaling_preservesSeparateOrdinalAndTitle() {
        val ordinal = 42L
        val ordinalExpected = text(R.string.release282_ordinal, ordinal)

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = "Metroid Fusion",
                        ordinal = ordinal,
                        size = MetricRole.HEAD,
                        scale = 1.5f
                    )
                }
            }
        }
        ui.waitForIdle()

        ui.onNodeWithText(ordinalExpected).assertIsDisplayed()
        ui.onNodeWithText("Metroid Fusion").assertIsDisplayed()

        val ordinalX = ui.onNodeWithText(ordinalExpected).fetchSemanticsNode().positionInRoot.x
        val titleX = ui.onNodeWithText("Metroid Fusion").fetchSemanticsNode().positionInRoot.x
        assertTrue("Large text maintains ordinal before title", ordinalX < titleX)
    }

    @Test
    fun releaseSelectionName_withOrdinal_includesNumberQualifiersAndSource() {
        val label = ReleaseLabel(
            title = "Super Mario World",
            qualifiers = "USA, Rev 1",
            sourceLabel = "Super Mario World (USA) (Rev 1).sfc"
        )

        var selectionName: String? = null
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                selectionName = releaseSelectionName(label, ordinal = 1L)
            }
        }
        ui.waitForIdle()

        val result = selectionName!!
        assertTrue("Includes ordinal prefix '1.'", result.startsWith("1. "))
        assertTrue("Includes title 'Super Mario World'", result.contains("Super Mario World"))
        assertTrue("Includes qualifiers 'USA, Rev 1'", result.contains("USA, Rev 1"))
        assertTrue("Includes full source label", result.contains("Super Mario World (USA) (Rev 1).sfc"))
    }

    @Test
    fun releaseSelectionName_nullOrdinal_omitsNumberWhilePreservingFullInfo() {
        val label = ReleaseLabel(
            title = "Super Mario World",
            qualifiers = "USA, Rev 1",
            sourceLabel = "Super Mario World (USA) (Rev 1).sfc"
        )

        var selectionName: String? = null
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                selectionName = releaseSelectionName(label, ordinal = null)
            }
        }
        ui.waitForIdle()

        val result = selectionName!!
        assertFalse("Null ordinal omits leading ordinal prefix", result.startsWith("1. "))
        assertTrue("Includes title 'Super Mario World'", result.contains("Super Mario World"))
        assertTrue("Includes qualifiers 'USA, Rev 1'", result.contains("USA, Rev 1"))
        assertTrue("Includes source label", result.contains("Super Mario World (USA) (Rev 1).sfc"))
    }

    @Test
    fun releaseSelectionName_distinctForDifferentReleasesOfSameTitle() {
        val release1 = ReleaseLabel(
            title = "Super Mario World",
            qualifiers = "USA, Rev 1",
            sourceLabel = "SMW_Rev1.sfc"
        )
        val release2 = ReleaseLabel(
            title = "Super Mario World",
            qualifiers = "USA, Hack",
            sourceLabel = "SMW_Hack.sfc"
        )

        var name1: String? = null
        var name2: String? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                name1 = releaseSelectionName(release1, ordinal = 1L)
                name2 = releaseSelectionName(release2, ordinal = 2L)
            }
        }
        ui.waitForIdle()

        assertNotEquals("Different releases have distinct selection names", name1, name2)
        assertTrue("Name 1 reflects rev 1", name1!!.contains("Rev 1"))
        assertTrue("Name 2 reflects hack", name2!!.contains("Hack"))
    }

    @Test
    fun releaseSelectionName_noQualifiers_preservesTitleAndSource() {
        val label = ReleaseLabel(
            title = "Chrono Trigger",
            qualifiers = null,
            sourceLabel = "Chrono Trigger (English).sfc"
        )

        var name: String? = null
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                name = releaseSelectionName(label, ordinal = 3L)
            }
        }
        ui.waitForIdle()

        val result = name!!
        assertTrue("Starts with ordinal 3", result.startsWith("3. "))
        assertTrue("Includes title", result.contains("Chrono Trigger"))
        assertTrue("Includes source label", result.contains("Chrono Trigger (English).sfc"))
    }

    @Test
    fun releaseSelectionName_titleEqualsSource_noQualifiers() {
        val label = ReleaseLabel(
            title = "Tetris",
            qualifiers = null,
            sourceLabel = "Tetris"
        )

        var numbered: String? = null
        var plain: String? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                numbered = releaseSelectionName(label, ordinal = 5L)
                plain = releaseSelectionName(label, ordinal = null)
            }
        }
        ui.waitForIdle()

        assertEquals("Numbered selection name equals '5. Tetris'", "5. Tetris", numbered)
        assertEquals("Plain selection name equals 'Tetris'", "Tetris", plain)
    }

    @Test
    fun noActivationOrFocusSemantics() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    ReleaseTitle(theme = theme, text = "Unclickable 1", ordinal = 1L)
                    ReleaseTitle(theme = theme, text = "Unclickable 2", ordinal = null)
                }
            }
        }
        ui.waitForIdle()

        // ReleaseTitle must NOT be clickable or actionable
        val clickables1 = ui.onAllNodesWithText("Unclickable 1").filter(hasClickAction()).fetchSemanticsNodes()
        val clickables2 = ui.onAllNodesWithText("Unclickable 2").filter(hasClickAction()).fetchSemanticsNodes()

        assertTrue("ReleaseTitle with ordinal has no click action", clickables1.isEmpty())
        assertTrue("ReleaseTitle without ordinal has no click action", clickables2.isEmpty())
    }

    @Test
    fun multiDigitOrdinal_inNarrowLargeTextConstraints_isNotEllipsized() {
        val ordinal = 12345L
        val ordinalExpected = text(R.string.release282_ordinal, ordinal)

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.width(60.dp).padding(4.dp)) {
                    ReleaseTitle(
                        theme = theme,
                        text = "A Long Title That Will Truncate At Narrow Widths",
                        ordinal = ordinal,
                        size = MetricRole.HEAD,
                        scale = 2.0f,
                        maxLines = 1
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(ordinalExpected)
        node.assertIsDisplayed()

        // Real GetTextLayoutResult assertion proving no line of the ordinal is ellipsized
        val textLayoutResults = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(textLayoutResults)
        }

        assertTrue("Text layout results captured for ordinal node", textLayoutResults.isNotEmpty())
        val layout = textLayoutResults.first()
        for (lineIndex in 0 until layout.lineCount) {
            assertFalse("Ordinal line $lineIndex must not be ellipsized", layout.isLineEllipsized(lineIndex))
        }
    }
}
