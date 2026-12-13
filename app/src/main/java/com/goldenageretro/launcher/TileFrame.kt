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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val GOLD_FRAME_STOPS = arrayOf(
    0.00f to Color(0xFFFFF4BD),
    0.18f to Color(0xFFE6B44C),
    0.42f to Color(0xFF9A6312),
    0.62f to Color(0xFFF6D274),
    0.84f to Color(0xFFB3781B),
    1.00f to Color(0xFFFFEA9F),
)
private val GOLD_INNER_HIGHLIGHT = arrayOf(
    0.00f to Color(0x66FFF8D6),
    0.35f to Color(0x2AE5B34A),
    0.70f to Color(0x554E2E04),
    1.00f to Color(0x44FFE89E),
)
private val GOLD_TOP_SHEEN = arrayOf(
    0.00f to Color(0x16FFF5CC),
    0.18f to Color(0x00FFF5CC),
)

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

/**
 * Machined brushed-gold double-bevel frame for Library game cards. Resting cards carry a
 * 6-stop diagonal metallic gold outer rim, a recessed inner bevel hairline, and a subtle warm
 * top-edge glass sheen; focused/active cards elevate to the high-contrast focus halo paired with
 * a champagne-gold inner accent rim so D-pad focus stays unmistakable without leaving the gold motif.
 */
internal fun Modifier.goldCardFrame(
    shape: Shape,
    width: Dp,
    focusedOrActive: Boolean,
    ticked: Boolean,
    focusColor: Color,
    accentColor: Color,
    fill: State<Color>,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val outerPx = width.toPx().coerceIn(0f, size.minDimension / 2f)
    val outerInset = outerPx / 2f
    val outerOrigin = Offset(outerInset, outerInset)
    val outerExtent = Size(size.width - outerPx, size.height - outerPx)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val outerCorner = CornerRadius((radius - outerInset).coerceAtLeast(0f))

    val innerStrokePx = 1.dp.toPx()
    val innerInset = outerPx + innerStrokePx * 0.65f
    val innerOrigin = Offset(innerInset, innerInset)
    val innerExtent = Size((size.width - innerInset * 2f).coerceAtLeast(0f), (size.height - innerInset * 2f).coerceAtLeast(0f))
    val innerCorner = CornerRadius((radius - innerInset).coerceAtLeast(0f))

    val goldBrush = Brush.linearGradient(
        colorStops = GOLD_FRAME_STOPS,
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    val innerBevelBrush = Brush.linearGradient(
        colorStops = GOLD_INNER_HIGHLIGHT,
        start = Offset.Zero,
        end = Offset(0f, size.height),
    )
    val topSheenBrush = Brush.verticalGradient(
        colorStops = GOLD_TOP_SHEEN,
        startY = 0f,
        endY = size.height,
    )
    val outerStroke = Stroke(width = outerPx)
    val innerStroke = Stroke(width = innerStrokePx)
    val glowStroke = Stroke(width = outerPx + 2.5.dp.toPx())
    val activeInnerGold = Color(0xCCFFE89E)

    onDrawWithContent {
        drawOutline(outline, color = fill.value)
        drawOutline(outline, brush = topSheenBrush)
        drawContent()
        if (outerPx > 0f) {
            when {
                focusedOrActive -> {
                    drawRoundRect(focusColor.copy(alpha = 0.28f), outerOrigin, outerExtent, outerCorner, style = glowStroke)
                    drawRoundRect(focusColor, outerOrigin, outerExtent, outerCorner, style = outerStroke)
                    if (innerExtent.width > 0f && innerExtent.height > 0f) {
                        drawRoundRect(activeInnerGold, innerOrigin, innerExtent, innerCorner, style = innerStroke)
                    }
                }
                ticked -> {
                    drawRoundRect(accentColor, outerOrigin, outerExtent, outerCorner, style = outerStroke)
                    if (innerExtent.width > 0f && innerExtent.height > 0f) {
                        drawRoundRect(goldBrush, innerOrigin, innerExtent, innerCorner, style = innerStroke)
                    }
                }
                else -> {
                    drawRoundRect(goldBrush, outerOrigin, outerExtent, outerCorner, style = outerStroke)
                    if (innerExtent.width > 0f && innerExtent.height > 0f) {
                        drawRoundRect(innerBevelBrush, innerOrigin, innerExtent, innerCorner, style = innerStroke)
                    }
                }
            }
        }
    }
}

/**
 * Brushed metallic gold double-bevel frame for popup dialogs, menus, and the Thor Command Deck container,
 * matching the Library game card frames with a subtle warm top sheen.
 */
internal fun Modifier.goldDialogFrame(
    shape: Shape,
    fill: Color,
    borderWidth: Dp = 2.2.dp,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val outerPx = borderWidth.toPx().coerceIn(0f, size.minDimension / 2f)
    val outerInset = outerPx / 2f
    val outerOrigin = Offset(outerInset, outerInset)
    val outerExtent = Size(size.width - outerPx, size.height - outerPx)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val outerCorner = CornerRadius((radius - outerInset).coerceAtLeast(0f))

    val innerStrokePx = 1.dp.toPx()
    val innerInset = outerPx + innerStrokePx * 0.65f
    val innerOrigin = Offset(innerInset, innerInset)
    val innerExtent = Size((size.width - innerInset * 2f).coerceAtLeast(0f), (size.height - innerInset * 2f).coerceAtLeast(0f))
    val innerCorner = CornerRadius((radius - innerInset).coerceAtLeast(0f))

    val goldBrush = Brush.linearGradient(
        colorStops = GOLD_FRAME_STOPS,
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    val innerBevelBrush = Brush.linearGradient(
        colorStops = GOLD_INNER_HIGHLIGHT,
        start = Offset.Zero,
        end = Offset(0f, size.height),
    )
    val topSheenBrush = Brush.verticalGradient(
        colorStops = GOLD_TOP_SHEEN,
        startY = 0f,
        endY = size.height,
    )
    val outerStroke = Stroke(width = outerPx)
    val innerStroke = Stroke(width = innerStrokePx)

    onDrawWithContent {
        drawOutline(outline, color = fill)
        drawOutline(outline, brush = topSheenBrush)
        drawContent()
        if (outerPx > 0f) {
            drawRoundRect(goldBrush, outerOrigin, outerExtent, outerCorner, style = outerStroke)
            if (innerExtent.width > 0f && innerExtent.height > 0f) {
                drawRoundRect(innerBevelBrush, innerOrigin, innerExtent, innerCorner, style = innerStroke)
            }
        }
    }
}

private val DECK_BUTTON_NAVY_STOPS = arrayOf(
    0.00f to Color(0xFF1D3158),
    0.48f to Color(0xFF101D38),
    1.00f to Color(0xFF0A1224),
)
private val DECK_BUTTON_ACCENT_STOPS = arrayOf(
    0.00f to Color(0xFF3E290F),
    0.50f to Color(0xFF241608),
    1.00f to Color(0xFF140B04),
)
private val DECK_BUTTON_ACTIVE_STOPS = arrayOf(
    0.00f to Color(0xFF153D4F),
    0.52f to Color(0xFF0D283A),
    1.00f to Color(0xFF091A28),
)
private val DECK_BUTTON_GLOSS = arrayOf(
    0.00f to Color(0x2EFFFFFF),
    0.46f to Color(0x0AFFFFFF),
    0.47f to Color(0x00FFFFFF),
)

/**
 * Glossy Neon-Gold arcade button bezel for Command Center chips, tiles, and Help & Resources cards
 * when Polished mode is active and no custom user sprite PNG overrides the slot.
 */
internal fun Modifier.goldDeckButtonFrame(
    shape: Shape,
    selectedOrFocused: Boolean,
    accent: Boolean,
    focusColor: Color,
    borderWidth: Dp = 1.6.dp,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val outerPx = borderWidth.toPx().coerceIn(0f, size.minDimension / 2f)
    val outerInset = outerPx / 2f
    val outerOrigin = Offset(outerInset, outerInset)
    val outerExtent = Size(size.width - outerPx, size.height - outerPx)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val outerCorner = CornerRadius((radius - outerInset).coerceAtLeast(0f))

    val innerStrokePx = 0.85.dp.toPx()
    val innerInset = outerPx + innerStrokePx * 0.6f
    val innerOrigin = Offset(innerInset, innerInset)
    val innerExtent = Size(
        (size.width - innerInset * 2f).coerceAtLeast(0f),
        (size.height - innerInset * 2f).coerceAtLeast(0f),
    )
    val innerCorner = CornerRadius((radius - innerInset).coerceAtLeast(0f))

    val bgStops = when {
        selectedOrFocused -> DECK_BUTTON_ACTIVE_STOPS
        accent -> DECK_BUTTON_ACCENT_STOPS
        else -> DECK_BUTTON_NAVY_STOPS
    }
    val bgBrush = Brush.verticalGradient(colorStops = bgStops, startY = 0f, endY = size.height)
    val glossBrush = Brush.verticalGradient(colorStops = DECK_BUTTON_GLOSS, startY = 0f, endY = size.height)
    val goldBrush = Brush.linearGradient(
        colorStops = GOLD_FRAME_STOPS,
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    val innerBevelBrush = Brush.linearGradient(
        colorStops = GOLD_INNER_HIGHLIGHT,
        start = Offset.Zero,
        end = Offset(0f, size.height),
    )
    val outerStroke = Stroke(width = outerPx)
    val innerStroke = Stroke(width = innerStrokePx)
    val glowStroke = Stroke(width = outerPx + 2.dp.toPx())
    val activeInnerGold = Color(0xBBFFE89E)

    onDrawWithContent {
        drawOutline(outline, brush = bgBrush)
        drawOutline(outline, brush = glossBrush)
        drawContent()
        if (outerPx > 0f) {
            if (selectedOrFocused) {
                drawRoundRect(focusColor.copy(alpha = 0.28f), outerOrigin, outerExtent, outerCorner, style = glowStroke)
                drawRoundRect(focusColor, outerOrigin, outerExtent, outerCorner, style = outerStroke)
                if (innerExtent.width > 0f && innerExtent.height > 0f) {
                    drawRoundRect(activeInnerGold, innerOrigin, innerExtent, innerCorner, style = innerStroke)
                }
            } else {
                drawRoundRect(goldBrush, outerOrigin, outerExtent, outerCorner, style = outerStroke)
                if (innerExtent.width > 0f && innerExtent.height > 0f) {
                    drawRoundRect(innerBevelBrush, innerOrigin, innerExtent, innerCorner, style = innerStroke)
                }
            }
        }
    }
}
