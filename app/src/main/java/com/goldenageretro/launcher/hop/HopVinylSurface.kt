/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SweepGradient
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import kotlin.math.abs

/** Room light on a lacquer surface. The label, matrix marks and groove modulation move independently. */
internal object HopVinylSurface {
    // Warm this once on the art loader's IO dispatcher. Nothing here depends on track count or clock.
    val pressed: ImageBitmap by lazy {
        val bitmap = androidx.core.graphics.createBitmap(1280, 1280)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun ring(r: Float, width: Float, color: Int) {
            paint.color = color
            paint.strokeWidth = width
            canvas.drawCircle(640f, 640f, r, paint)
        }
        paint.shader = SweepGradient(
            640f, 640f,
            intArrayOf(0xff101117.toInt(), 0xff212128.toInt(), 0xff555457.toInt(), 0xff38383c.toInt(),
                0xff18191e.toInt(), 0xff0c0d12.toInt(), 0xff33353a.toInt(), 0xff727379.toInt(),
                0xff43464c.toInt(), 0xff18181d.toInt(), 0xff101117.toInt()),
            floatArrayOf(0f, .082f, .183f, .295f, .39f, .46f, .574f, .686f, .797f, .89f, 1f),
        )
        canvas.drawCircle(640f, 640f, 639f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        // Vary the pitch and contrast of the fine cuts to avoid a repeating screen pattern.
        var r = 264f
        var i = 0
        while (r < 615f) {
            val brightness = (i * 43 + i * i * 11) % 19
            ring(r, 0.7f + brightness * .025f, (15 + brightness) shl 24)
            ring(r + .68f, .52f, 0x08dedbea)
            r += 1.1f + brightness * .05f
            i++
        }
        ring(623f, 14f, 0x48060912)
        ring(618f, 1f, 0x34d6deee)
        ring(634f, 6f, 0x9006070a.toInt())
        ring(638f, 1.4f, 0x70e5e8ec)
        ring(239f, 43f, 0x3803050a)
        ring(218f, 3f, 0x7a040507)
        ring(216f, 1.2f, 0x54ffffff)
        bitmap.asImageBitmap()
    }

    fun detail(rate: Double): Float = 1f / (1f + 2.4f * abs(rate).toFloat())
}

/** A narrow unmodulated band at each actual track break, including long album sides. */
internal fun DrawScope.drawTrackBreaks(band: GrooveBand, shape: RecordShape, center: Offset, radius: Float) {
    val ratio = radius / shape.radius
    val stroke = Stroke((radius * 0.0045f).coerceAtLeast(.75f))
    val edge = Stroke((radius * 0.0012f).coerceAtLeast(.58f))
    var last = radius
    for (divider in band.dividers) {
        val r = divider * ratio
        if (last - r < stroke.width * 1.5f) continue
        drawCircle(Color(0x6803060A), r, center, style = stroke)
        drawCircle(Color(0x20D9E1EF), r + stroke.width * .56f, center, style = edge)
        last = r
    }
}

/** Fit the entire text rectangle inside the paper, including the corners on the last line. */
internal fun labelChord(radius: Float, y: Float, height: Float): Float {
    val reach = abs(y) + height * .5f
    return 2f * kotlin.math.sqrt((radius * radius * .81f - reach * reach).coerceAtLeast(0f))
}

internal fun DrawScope.drawPaperText(
    measurer: TextMeasurer, text: String, origin: Offset, r: Float,
    offset: Float, sizeFraction: Float, ink: Color, lines: Int = 1,
) {
    val y = r * offset
    val height = r * (if (lines > 1) .42f else .21f)
    val width = labelChord(r, y, height).toInt()
    if (text.isBlank() || width < 2) return
    val line = text.replace('\n', ' ').replace('\r', ' ')
    for (step in 0..5) {
        val px = r * sizeFraction * (1f - .075f * step)
        val style = TextStyle(color = ink, fontSize = px.toSp(), fontWeight = FontWeight.Bold,
            fontFamily = if (offset < -.4f) FontFamily.Serif else FontFamily.SansSerif, textAlign = TextAlign.Center)
        val measured = measurer.measure(line, style, overflow = TextOverflow.Ellipsis,
            maxLines = lines, constraints = Constraints(minWidth = width, maxWidth = width))
        if (measured.size.height > height || (step < 5 && measured.hasVisualOverflow)) continue
        drawText(measured, topLeft = origin + Offset(-width * .5f, y - measured.size.height * .5f))
        return
    }
}
