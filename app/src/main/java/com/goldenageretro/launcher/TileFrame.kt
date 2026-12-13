/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp

/**
 * The launcher's square and uniformly rounded tiles. The fill occupies the original shape.
 * A stroke is centered on its path, so inset only that path to keep the full focus outline
 * inside the tile. Read animation states at draw time and keep child content unclipped.
 */
internal fun Modifier.tileFrame(
    shape: Shape,
    width: Dp,
    edge: State<Color>,
    fill: State<Color>? = null,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val thickness = width.toPx().coerceIn(0f, size.minDimension / 2f)
    val inset = thickness / 2f
    val origin = Offset(inset, inset)
    val extent = Size(size.width - thickness, size.height - thickness)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val corner = CornerRadius((radius - inset).coerceAtLeast(0f))
    val stroke = Stroke(width = thickness)
    onDrawWithContent {
        fill?.let { drawOutline(outline, color = it.value) }
        drawContent()
        if (thickness > 0f) drawRoundRect(edge.value, origin, extent, corner, style = stroke)
    }
}
