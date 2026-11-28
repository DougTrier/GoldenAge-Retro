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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

/**
 * Its children left to right, [gap] apart, a child that would pass the width starting a new line [lineGap] below; each
 * line's children are centred on it. Every line is placed, even past a bounded height: nothing is dropped.
 *
 * Its intrinsic widths come from the same whole-pixel gaps as its placement, so measured at its own max intrinsic width
 * it keeps one line. Compose's FlowRow did not: on a 2.625 density screen it reported 407 px for A–Z and Hold Y to talk,
 * then at 407 px wrapped Hold Y onto a line its band's height dropped (INV-517, INV-518).
 */
@Composable
internal fun WrapRow(gap: Dp, lineGap: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier, remember(gap, lineGap) { WrapPolicy(gap, lineGap) })
}

private class WrapPolicy(private val gap: Dp, private val lineGap: Dp) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val across = gap.roundToPx()
        val down = lineGap.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight)
        val placeables = measurables.map { it.measure(loose) }
        val lines = breakLines(placeables.map { it.width }, constraints.maxWidth, across)
        val heights = lines.map { line -> line.maxOf { placeables[it].height } }
        val widest = lines.maxOfOrNull { line -> line.sumOf { placeables[it].width } + across * (line.size - 1) } ?: 0
        val tall = heights.sum() + down * (heights.size - 1).coerceAtLeast(0)
        return layout(constraints.constrainWidth(widest), constraints.constrainHeight(tall)) {
            var y = 0
            lines.forEachIndexed { index, line ->
                var x = 0
                for (child in line) {
                    val each = placeables[child]
                    each.placeRelative(x, y + (heights[index] - each.height) / 2)
                    x += each.width + across
                }
                y += heights[index] + down
            }
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.sumOf { it.maxIntrinsicWidth(height) } + gap.roundToPx() * (measurables.size - 1).coerceAtLeast(0)

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.maxOfOrNull { it.minIntrinsicWidth(height) } ?: 0

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        stackedHeight(measurables, width) { it.maxIntrinsicHeight(Constraints.Infinity) }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        stackedHeight(measurables, width) { it.minIntrinsicHeight(Constraints.Infinity) }

    /** The lines' heights as [measure] would break them at [width], each child at its max intrinsic width. */
    private fun IntrinsicMeasureScope.stackedHeight(measurables: List<IntrinsicMeasurable>, width: Int,
        tall: (IntrinsicMeasurable) -> Int): Int {
        val lines = breakLines(measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }, width, gap.roundToPx())
        val heights = lines.map { line -> line.maxOf { tall(measurables[it]) } }
        return heights.sum() + lineGap.roundToPx() * (heights.size - 1).coerceAtLeast(0)
    }
}

/** Indices of [widths] in lines: a child joins the line while the line, [gap]s included, stays within [max]. */
internal fun breakLines(widths: List<Int>, max: Int, gap: Int): List<List<Int>> {
    val lines = mutableListOf<MutableList<Int>>()
    var used = 0
    widths.forEachIndexed { index, width ->
        val line = lines.lastOrNull()
        if (line != null && used + gap + width <= max) {
            line += index
            used += gap + width
        } else {
            lines += mutableListOf(index)
            used = width
        }
    }
    return lines
}
