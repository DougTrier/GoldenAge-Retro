/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

private val lacquerClip = Path()

/** A tracking camera. Only the view moves. Cueing and track progress still use the real arm radius. */
internal fun DrawScope.drawNeedleCamera(scene: HopScene, playing: HopNowPlaying): Boolean {
    val head = scene.art.sprite("low-angle/needle.png") ?: return false
    val table = scene.table
    val shape = table.shape
    val w = size.width
    val h = size.height
    val unit = minOf(w / 1280f, h / 720f)
    if (unit <= 0f) return false
    val tip = Offset(w * .3f, h * .64f)
    val radius = 1890f * unit
    val squash = .235f
    val fraction = table.armRadius / shape.radius
    val center = tip - Offset(.71f, .704202f * squash) * (radius * fraction)
    val angle = table.platterDegrees(scene.state, scene.nowNanos)
    val height = radius * squash
    val plate = Rect(center.x - radius, center.y - height, center.x + radius, center.y + height)
    val light = Offset(w * .81f, h * .19f)
    drawRect(Brush.verticalGradient(listOf(Color(0xFFABB3BE), Color(0xFF999A9D), Color(0xFF34333A))))
    drawRect(Brush.radialGradient(listOf(Color(0xFFFFF3D9), Color.Transparent), light, 320f * unit))
    val metal = Brush.horizontalGradient(
        listOf(Color(0xFF26222A), Color(0xFF5B5E65), Color(0xFF92959F), Color(0xFF59585A), Color(0xFF242329)),
    )
    // Brush-polished platter bevel, brass insert and rubber mat.
    fun rim(d: Float, extra: Float, color: Brush) {
        val edge = plate.inflate(extra * unit)
        drawOval(color, edge.topLeft + Offset(0f, d * unit), edge.size)
    }
    val shadow = Brush.verticalGradient(listOf(Color(0xFF272733), Color(0xFF101016)))
    for (row in 3 downTo 0) {
        rim(94f + row * 25f, 14f + row * 9f, shadow)
        rim(85f + row * 25f, 13f + row * 9f, metal)
    }
    rim(75f, 6f, shadow)
    rim(63f, 4f, Brush.horizontalGradient(listOf(Color(0xFF543F21), Color(0xFFD6B678), Color(0xFF705C3D))))
    rim(48f, 3f, shadow)
    rim(20f, 0f, metal)
    rim(17f, 0f, shadow)
    if (table.motor) {
        val lamp = Offset(center.x + radius * .845f, center.y + height * .535f + 55f * unit)
        drawCircle(Brush.radialGradient(listOf(Color(0xBB446EFF), Color.Transparent), lamp, 170f * unit), 170f * unit, lamp)
    }

    val img = HopVinylSurface.pressed
    val lr = radius * shape.labelRadius / shape.radius
    val art = playing.info?.takeIf { it.isVerifiedVinylLabel }?.labelArt
    withTransform({
        translate(center.x, center.y)
        scale(1f, squash, Offset.Zero)
    }) {
        val px = radius.roundToInt()
        drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(-px, -px), IntSize(2 * px, 2 * px))
        drawTrackBreaks(table.grooveBand, shape, Offset.Zero, radius)
        with(HopLowAngleStage) {
            drawRotatingVinylSurfaceCues(
                Offset.Zero, radius, lr, angle, unit, scene.table.performanceGovernor.activeProfile.reflectionTier == HopReflectionTier.FULL,
                HopVinylSurface.detail(scene.state.rate),
            )
            withTransform({ rotate(angle, Offset.Zero) }) {
                drawCenterLabel(scene, playing, art, lr, unit, playing.isSideB)
            }
        }
    }

    // The stylus is at (188, 773) on the transparent 1984-wide photograph.
    val scale = maxOf(0.55f * unit, (w - tip.x + 4f) / (head.width - 188f))
    val lift = table.lift * 55f * unit
    val at = IntOffset((tip.x - 188f * scale).roundToInt(), (tip.y - 773f * scale - lift).roundToInt())
    val extent = IntSize((head.width * scale).roundToInt(), (head.height * scale).roundToInt())
    val src = IntSize(head.width, head.height)
    lacquerClip.reset()
    lacquerClip.addOval(plate)
    clipPath(lacquerClip) {
        val contact = tip + Offset(110f, -8f) * unit
        withTransform({ scale(1f, .25f, contact) }) {
            drawCircle(Brush.radialGradient(listOf(Color(0xB3000000), Color.Transparent), contact, 295f * unit), 295f * unit, contact)
        }
        withTransform({ scale(1f, -.75f, tip) }) {
            drawImage(head, IntOffset.Zero, src, at, extent, alpha = .56f, colorFilter = ColorFilter.tint(Color.Black))
            drawImage(head, IntOffset.Zero, src, at, extent, alpha = .25f)
        }
        val sheen = Brush.linearGradient(
            listOf(Color.Transparent, Color(0x256180B4), Color.Transparent),
            Offset(tip.x, tip.y), Offset(tip.x + 660f * unit, tip.y - 115f * unit),
        )
        drawRect(sheen)
    }
    drawImage(head, IntOffset.Zero, src, at, extent)
    return true
}
