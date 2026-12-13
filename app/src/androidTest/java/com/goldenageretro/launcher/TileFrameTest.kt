/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TileFrameTest {
    @get:Rule val ui = createComposeRule()

    @Test fun squareOutlineStaysInsideAboveContentWithNoFill() = checkFrame(2f, rounded = false)

    @Test fun fractionalRoundedOutlineAndFillFollowDrawState() = checkFrame(1.25f, rounded = true)

    private fun checkFrame(density: Float, rounded: Boolean) {
        val edge = mutableStateOf(Color.Green)
        val fill = if (rounded) mutableStateOf(Color.Red) else null
        val shape = if (rounded) RoundedCornerShape(8.dp) else RectangleShape
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density)) {
                // Capture the margin too. A capture of the tile alone would hide outward bleeding.
                Box(Modifier.requiredSize(64.dp).background(Color.Blue).testTag("frame"), Alignment.Center) {
                    Box(Modifier.requiredSize(48.dp).tileFrame(shape, 2.dp, edge, fill), Alignment.Center) {
                        // Cross both vertical edges so a border drawn behind its content also fails.
                        Box(Modifier.fillMaxWidth().height(8.dp).background(Color.White))
                    }
                }
            }
        }

        fun checkPixels(border: Color, inside: Color) {
            ui.waitForIdle()
            val pixels = ui.onNodeWithTag("frame").captureToImage().toPixelMap()
            val middle = (32 * density).toInt()
            val start = (8 * density).toInt()
            val last = (56 * density).toInt() - 1
            val width = 2 * density
            fun pixel(x: Int, y: Int, expected: Color) {
                val actual = pixels[x, y]
                val at = "at ($x,$y) density $density"
                assertEquals("red $at", expected.red, actual.red, 0.02f)
                assertEquals("green $at", expected.green, actual.green, 0.02f)
                assertEquals("blue $at", expected.blue, actual.blue, 0.02f)
            }
            fun edges(offset: Int, sides: Color, ends: Color) {
                pixel(start + offset, middle, sides)
                pixel(last - offset, middle, sides)
                pixel(middle, start + offset, ends)
                pixel(middle, last - offset, ends)
            }
            edges(-1, Color.Blue, Color.Blue)
            // Include the same half-width pixel as LocalNavigationShellTest. Skip only the
            // partially covered antialiasing pixel when the requested width is fractional.
            for (offset in 0 until width.toInt()) edges(offset, border, border)
            edges(ceil(width).toInt(), Color.White, inside)
            pixel(middle, middle, Color.White)
            if (rounded) pixel(start, start, Color.Blue)
        }

        checkPixels(Color.Green, if (rounded) Color.Red else Color.Blue)
        ui.runOnIdle {
            edge.value = Color.Yellow
            fill?.value = Color.Transparent
        }
        checkPixels(Color.Yellow, Color.Blue)
    }
}
