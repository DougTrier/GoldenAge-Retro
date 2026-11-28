/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * CRT scanlines over the whole screen when the look asks for them (IMP-32.07, INV-692): one dark line one device pixel
 * tall in every [SCANLINE_PERIOD_PX], so every line is the same however the screen is scaled (a scanline drawn at a
 * fractional scale bands unevenly). It draws nothing at strength 0, the default, takes no input and is not read aloud.
 */
@Composable
internal fun Scanlines(theme: Theme) {
    val strength = scanlineStrength(theme.metric(MetricRole.SCANLINES))
    if (strength <= 0f) return
    val line = Color.Black.copy(alpha = strength)
    Canvas(Modifier.fillMaxSize()) {
        for (row in scanlineRows(size.height.toInt())) drawRect(line, Offset(0f, row.toFloat()), Size(size.width, 1f))
    }
}

/** The device-pixel rows a scanline is drawn on, for a screen [heightPx] tall: every [SCANLINE_PERIOD_PX], whole pixels. */
internal fun scanlineRows(heightPx: Int): IntProgression = 0 until heightPx.coerceAtLeast(0) step SCANLINE_PERIOD_PX

/** The strength drawn: the look's value inside 0 to 0.4, so text under the lines stays readable. */
internal fun scanlineStrength(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, MAX_SCANLINES) else 0f

internal const val SCANLINE_PERIOD_PX = 3
private const val MAX_SCANLINES = 0.4f
