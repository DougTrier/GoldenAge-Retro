/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Fractional framing survives display swaps. A gesture cannot throw the record out of reach. */
internal data class VinylPose(
    val zoom: Float = 1f,
    val pan: Offset = Offset.Zero,
    val pitch: Float = 0f,
    val yaw: Float = 0f,
    val twist: Float = 0f,
) {
    fun adjust(delta: Offset, magnify: Float, rotation: Float, multiple: Boolean): VinylPose {
        if (!delta.x.isFinite() || !delta.y.isFinite() || !magnify.isFinite() || !rotation.isFinite()) return this
        val scale = (zoom * magnify).coerceIn(1f, 3f)
        val span = (scale - 1f) * .45f
        val shifting = multiple || zoom > 1.01f
        val offset = if (shifting) pan + delta else pan
        return VinylPose(
            scale, if (span == 0f) Offset.Zero else Offset(offset.x.coerceIn(-span, span), offset.y.coerceIn(-span, span)),
            if (shifting) pitch else (pitch - delta.y * 100f).coerceIn(-52f, 52f),
            if (shifting) yaw else (yaw + delta.x * 100f).coerceIn(-60f, 60f),
            (twist + rotation) % 360f,
        )
    }
}

internal class VinylInspection {
    var pose by mutableStateOf(VinylPose())
}

internal fun Modifier.inspectPressedDisc(view: VinylInspection): Modifier = pointerInput(view) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var travel = Offset.Zero
        var active = false
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val pan = event.calculatePan()
            travel += pan
            val multi = event.changes.count { it.pressed } > 1
            if (multi || travel.getDistance() > viewConfiguration.touchSlop) active = true
            if (active) {
                val side = minOf(size.width, size.height).coerceAtLeast(1).toFloat()
                view.pose = view.pose.adjust(pan / side, event.calculateZoom(), event.calculateRotation(), multi)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

/** Grazing light falls across the groove walls. The matte paper label is outside the annulus. */
internal fun DrawScope.drawVinylInspectionLight(yaw: Float, tilt: Float) {
    val r = minOf(size.width, size.height) * .5f
    if (r <= 0f) return
    val a = Math.toRadians(yaw.toDouble())
    val b = Math.toRadians(tilt.toDouble())
    val incidence = abs(cos(a) * cos(b)).toFloat()
    val strength = .13f + .23f * (1f - incidence)
    val sheen = Color(0xFFE2ECFF)
    val shade = Color(0x8204060B)
    val lobe = Brush.sweepGradient(
        0f to shade, .155f to Color.Transparent, .212f to sheen.copy(alpha = strength * .45f),
        .235f to sheen.copy(alpha = strength), .252f to sheen.copy(alpha = strength * .5f),
        .319f to Color.Transparent, .49f to shade, .69f to Color.Transparent,
        .735f to Color(0xFFFFEFD0).copy(alpha = strength * .82f), .79f to Color.Transparent, 1f to shade,
        center = center,
    )
    rotate(30f + 74f * sin(a).toFloat() + 52f * sin(b).toFloat(), center) {
        drawCircle(lobe, r * .679f, center, style = Stroke(r * .613f))
    }
    drawCircle(sheen.copy(alpha = strength), r * .992f, center, style = Stroke(r * .005f))
}
