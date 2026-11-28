/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

/**
 * A QR code a phone camera reads: dark modules on white with a four-module quiet zone, whatever the theme (INV-664;
 * GL.iNet: a dark-mode code without its light border did not scan). Black and white are the code's own colours, not a
 * theme choice. Each module is a whole number of pixels, so no edge blurs.
 */
@Composable
internal fun QrImage(text: String, size: Dp, description: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QrCode.encode(text) } ?: return
    Canvas(modifier.size(size).semantics { contentDescription = description }) {
        val modules = matrix.size + QUIET * 2
        val unit = kotlin.math.floor(this.size.minDimension / modules).coerceAtLeast(1f)
        val side = unit * modules
        val origin = Offset(((this.size.width - side) / 2).toInt().toFloat(), ((this.size.height - side) / 2).toInt().toFloat())
        drawRect(Color.White, origin, Size(side, side))
        for (y in 0 until matrix.size) for (x in 0 until matrix.size) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(origin.x + (x + QUIET) * unit, origin.y + (y + QUIET) * unit), Size(unit, unit))
        }
    }
}

/** The quiet zone ISO/IEC 18004 requires around a symbol, in modules. */
internal const val QUIET = 4
