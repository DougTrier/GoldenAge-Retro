/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [WrapRow], which holds the Library search's actions (INV-517, INV-518): measured at its own max intrinsic width it
 * keeps every child on one line at every density, a gap of 10 dp included where that is a fraction of a pixel (26.25 px
 * at 2.625, the phone AVD's 420 dpi, where Compose's FlowRow wrapped Hold Y); one pixel narrower it wraps, and every
 * line is placed even past a bounded height, never dropped.
 */
@RunWith(AndroidJUnit4::class)
class WrapRowTest {
    @get:Rule val ui = createComposeRule()

    /** The children's widths and heights in pixels: Clear, A–Z and Hold Y as measured on the 411 dp AVD. */
    private val widths = listOf(98, 146, 235)
    private val heights = listOf(47, 100, 69)
    private var density by mutableStateOf(DENSITIES.first())
    private var slack by mutableStateOf(0)
    private var band by mutableStateOf(Constraints.Infinity)
    private var measured = 0
    private var wants = 0

    private fun show() = ui.setContent {
        CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
            Layout({ WrapRow(gap = 10.dp, lineGap = 4.dp) { widths.indices.forEach { Block(it) } } }) { (row), _ ->
                // As FitOrStack does: the row at its own max intrinsic width (less [slack]), its height bounded by [band].
                wants = row.maxIntrinsicWidth(Constraints.Infinity)
                val placed = row.measure(Constraints(maxWidth = wants - slack, maxHeight = band))
                measured = placed.width
                layout(placed.width, placed.height) { placed.place(0, 0) }
            }
        }
    }

    @Composable
    private fun Block(index: Int) = Layout({}, Modifier.testTag("child$index"), FixedSize(widths[index], heights[index]))

    private fun child(index: Int): SemanticsNode = ui.onNodeWithTag("child$index").fetchSemanticsNode()
    private fun left(index: Int) = child(index).positionInRoot.x
    private fun right(index: Int) = left(index) + child(index).size.width
    private fun middle(index: Int) = child(index).positionInRoot.y + child(index).size.height / 2f

    @Test fun keepsOneLineAtItsOwnIntrinsicWidthAtEveryDensity() {
        show()
        for (each in DENSITIES) {
            ui.runOnIdle { density = each }
            ui.waitForIdle()
            val gap = Math.round(10 * each)
            assertEquals("at $each its intrinsic width is the children's and whole-pixel gaps'",
                widths.sum() + 2 * gap, wants)
            assertEquals("at $each it takes its intrinsic width", wants, measured)
            for (index in 1 until widths.size) {
                assertEquals("at $each child $index shares the first child's line", middle(0), middle(index), 0.5f)
                assertTrue("at $each child $index follows the one before it", left(index) >= right(index - 1))
            }
            assertTrue("at $each the last child lies within the width", right(widths.lastIndex) <= wants + 0.5f)
        }
    }

    @Test fun onePixelNarrowerItWrapsAndPlacesEveryLinePastABoundedHeight() {
        show()
        ui.runOnIdle { density = 2.625f; slack = 1; band = heights.max() }
        ui.waitForIdle()
        val firstLine = heights.take(2).max()
        assertTrue("Hold Y is placed, never dropped", child(2).layoutInfo.isPlaced)
        assertEquals("Clear and A–Z keep the first line", middle(0), middle(1), 0.5f)
        assertEquals("Hold Y starts the second line", 0f, left(2), 0.5f)
        assertEquals("Hold Y is placed a line gap below the first line, never dropped",
            (firstLine + Math.round(4 * 2.625f)).toFloat(), child(2).positionInRoot.y, 0.5f)
    }

    /** A leaf of exactly [width] x [height] pixels whose intrinsic sizes say the same. */
    private class FixedSize(private val width: Int, private val height: Int) : MeasurePolicy {
        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult =
            layout(width, height) {}

        override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = width
        override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) = width
        override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
            this@FixedSize.height
        override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
            this@FixedSize.height
    }

    private companion object {
        /** ldpi to xxxhdpi, tvdpi and the in-between densities phones ship (2.625 is 420 dpi, 2.75 is 440 dpi). */
        val DENSITIES = listOf(0.75f, 1f, 1.33125f, 1.5f, 2f, 2.625f, 2.75f, 3f, 3.5f, 4f)
    }
}
