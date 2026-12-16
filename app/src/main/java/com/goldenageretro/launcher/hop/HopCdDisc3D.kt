/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.graphics.Camera
import android.graphics.Matrix
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.withSave
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * True 3D solid polycarbonate Compact Disc renderer for both the resting tray disc and the
 * tactile 3D loading ritual (`HOP-CD-GEO-005`).
 *
 * Models real 120mm × 1.2mm Compact Disc optical anatomy:
 * - Multi-slice extruded crystal-clear polycarbonate outer rim with subtle prismatic edge glints
 * - Transparent 15mm center hole + clear inner polycarbonate clamping hub + metallic stacking ring
 * - Printed album artwork strictly on the label zone (`0.30r .. 0.97r`)
 * - Widening/tightening cast shadow inside the recessed disc well & tactile 3-ball spindle snap!
 */
internal object HopCdDisc3D {

    private val discCamera = Camera()
    private val discMatrix = Matrix()
    private val discClipPath = Path()

    internal data class LoadPose(
        val u: Float,
        val lift: Float,
        val pitchDeg: Float,
        val yawDeg: Float,
        val rollDeg: Float,
        val spinDeg: Float,
        val cx: Float,
        val cy: Float,
        val radiusPx: Float,
        val spindleThroughHole: Boolean,
    )

    internal fun computeSeatedPitchDeg(body: HopCdBodyRect): Float {
        val rx = body.width * (HopCdAnchors.WELL_RX * 0.965f)
        val ry = body.height * (HopCdAnchors.WELL_RY * 0.965f)
        val ratio = (ry / rx.coerceAtLeast(1f)).coerceIn(0.20f, 0.98f)
        return Math.toDegrees(acos(ratio.toDouble())).toFloat()
    }

    internal fun computeLoadPose(body: HopCdBodyRect, uRaw: Float): LoadPose {
        val u = uRaw.coerceIn(0f, 1f)
        val seatPitch = computeSeatedPitchDeg(body)
        val seatCx = body.left + HopCdAnchors.WELL_X * body.width
        val seatCy = body.top + HopCdAnchors.WELL_Y * body.height
        val seatR = body.width * (HopCdAnchors.WELL_RX * 0.965f)

        // Phase 1 (0..0.76): Dramatic hand-held 3D presentation glide from upper-right -> level over spindle
        // Phase 2 (0.76..0.86): Brief 4mm hover right over the 3-ball chrome spindle chuck
        // Phase 3 (0.86..1.00): Tactile push-down snap over the 3 bearings with crisp micro-rebound!
        val glideT = (u / 0.78f).coerceIn(0f, 1f)
        val ease = 1f - (1f - glideT) * (1f - glideT) * (1f - glideT)
        val hoverHeight = 0.055f
        val lift = when {
            u < 0.78f -> hoverHeight + (1f - ease) * (1f - hoverHeight)
            u < 0.87f -> {
                val ht = (u - 0.78f) / 0.09f
                hoverHeight * (1f - ht * 0.35f)
            }
            else -> {
                val st = ((u - 0.87f) / 0.13f).coerceIn(0f, 1f)
                val drop = 1f - st * st * (3f - 2f * st)
                val rebound = sin(PI * st).toFloat() * 0.015f
                (hoverHeight * 0.65f * drop + rebound).coerceAtLeast(0f)
            }
        }
        // Enters angled steeply (72°) showing thick shimmering polycarbonate rim, sweeps through 34°, then levels to tray pitch!
        val dip = sin(PI * glideT).toFloat()
        val pitchDeg = (72f * (1f - ease) + seatPitch * ease - dip * 24f).coerceIn(24f, 76f)
        val yawDeg = (1f - ease) * -36f
        val rollDeg = (1f - ease) * 20f
        val spinDeg = (1f - ease) * -52f
        val cx = seatCx + (1f - ease) * body.width * 0.26f
        val cy = seatCy - lift * body.height * 0.48f
        val radiusPx = seatR * (1f + 0.14f * lift)
        return LoadPose(
            u = u,
            lift = lift,
            pitchDeg = pitchDeg,
            yawDeg = yawDeg,
            rollDeg = rollDeg,
            spinDeg = spinDeg,
            cx = cx,
            cy = cy,
            radiusPx = radiusPx,
            spindleThroughHole = u >= 0.89f,
        )
    }

    /** Pure geometry helper for deterministic unit tests: extruded polycarbonate rim thickness in px. */
    internal fun extrudedRimThicknessPx(body: HopCdBodyRect, uRaw: Float): Float {
        val pose = computeLoadPose(body, uRaw)
        val pitchRad = Math.toRadians(pose.pitchDeg.toDouble()).toFloat()
        val thicknessLocal = pose.radiusPx * 0.068f
        return (thicknessLocal * sin(pitchRad)).coerceAtLeast(4.5f)
    }

    /** Draws the seated Compact Disc inside the open tray with realistic 3D polycarbonate edge & clear hub. */
    internal fun DrawScope.drawSeatedCompactDisc3D(
        art: HopArt,
        body: HopCdBodyRect,
        discAngleDeg: Float,
        albumArt: ImageBitmap?,
        titleText: String,
    ) {
        val cx = body.left + HopCdAnchors.WELL_X * body.width
        val cy = body.top + HopCdAnchors.WELL_Y * body.height
        val rx = body.width * (HopCdAnchors.WELL_RX * 0.965f)
        val ry = body.height * (HopCdAnchors.WELL_RY * 0.965f)
        val squashY = ry / rx.coerceAtLeast(1f)
        val rimThickPx = (rx * 0.022f).coerceIn(4f, 11f)

        // 1. Recessed circular well contact shadow directly beneath disc rim
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = 0.52f), Color.Black.copy(alpha = 0.34f), Color.Transparent),
                center = Offset(cx, cy + rimThickPx * 0.7f),
                radius = rx * 1.04f,
            ),
            topLeft = Offset(cx - rx * 1.03f, cy - ry * 1.02f + rimThickPx * 0.8f),
            size = Size(rx * 2.06f, ry * 2.06f),
        )

        // 2. Extruded 3D crystal-clear polycarbonate rim edge (6 stacked optical slices for true 1.2mm thickness!)
        val slices = 6
        for (s in slices downTo 1) {
            val frac = s / slices.toFloat()
            val yOff = frac * rimThickPx
            val edgeColor = when {
                s == slices -> Color(0xFF454A50)
                s == slices - 1 -> Color(0xFF8AA2B0).copy(alpha = 0.88f)
                s == 2 -> Color(0xFFEAF6FF).copy(alpha = 0.90f)
                else -> Color(0xFFB5C4CE).copy(alpha = 0.85f)
            }
            withTransform({
                translate(cx, cy + yOff)
                scale(1f, squashY, Offset.Zero)
            }) {
                drawCircle(edgeColor, rx, Offset.Zero, style = Stroke(width = (rx * 0.014f).coerceAtLeast(2f)))
            }
        }

        // 3. Top disc face projected onto the fixed perspective ellipse
        withTransform({
            translate(cx, cy)
            scale(1f, squashY, Offset.Zero)
        }) {
            drawCompactDiscFaceLocal(art, rx, discAngleDeg, albumArt, titleText, light = 0.94f)
        }

        // 4. Chrome 3-ball center spindle chuck rising cleanly THROUGH the transparent center hole!
        drawCenterSpindleCap(art, body)
    }

    /** Draws the choreographed 3D solid polycarbonate Compact Disc gliding down & snapping onto the spindle! */
    internal fun DrawScope.drawLoadingCompactDisc3D(
        art: HopArt,
        body: HopCdBodyRect,
        uRaw: Float,
        albumArt: ImageBitmap?,
        titleText: String,
    ) {
        val pose = computeLoadPose(body, uRaw)
        val seatCx = body.left + HopCdAnchors.WELL_X * body.width
        val seatCy = body.top + HopCdAnchors.WELL_Y * body.height
        val seatRx = body.width * (HopCdAnchors.WELL_RX * 0.965f)
        val seatRy = body.height * (HopCdAnchors.WELL_RY * 0.965f)

        // 1. Dynamic cast shadow on the dark disc bay floor — converges tightly onto the well as the CD lands!
        val shadowExpand = pose.lift * body.width * 0.06f
        val shadowX = seatCx + (pose.cx - seatCx) * 0.42f
        val shadowY = seatCy + pose.lift * body.height * 0.055f
        val shadowAlpha = (0.58f - pose.lift * 0.30f).coerceIn(0.16f, 0.58f)
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = shadowAlpha), Color.Black.copy(alpha = shadowAlpha * 0.45f), Color.Transparent),
                center = Offset(shadowX, shadowY),
                radius = seatRx + shadowExpand,
            ),
            topLeft = Offset(shadowX - seatRx - shadowExpand, shadowY - seatRy - shadowExpand * 0.5f),
            size = Size((seatRx + shadowExpand) * 2f, (seatRy + shadowExpand * 0.5f) * 2f),
        )

        // 2. If disc is still hovering above the 3-ball spindle chuck, draw the spindle UNDER the disc
        //    (visible right through the disc's transparent 15mm center hole as it aligns!)
        if (!pose.spindleThroughHole) {
            drawCenterSpindleCap(art, body)
        }

        // 3. True 3D extruded polycarbonate disc (16 optical thickness slices + rainbow prismatic rim glint + top label face)
        val r = pose.radiusPx
        val totalThicknessPx = (r * 0.068f).coerceIn(12f, 26f)
        val pitchRad = Math.toRadians(pose.pitchDeg.toDouble()).toFloat()
        val projectedRimY = (totalThicknessPx * sin(pitchRad)).coerceAtLeast(5.5f)
        val slices = 16

        for (s in slices downTo 1) {
            val frac = s / slices.toFloat()
            val yShift = frac * projectedRimY
            val rimColor = when {
                s == slices -> Color(0xFF1F2329)
                s >= slices - 3 -> Color(0xFF6BA5C4) // deep optical cyan polycarbonate refraction
                s in 7..10 -> Color(0xFFDDAEE8) // luminous lavender-magenta prism band
                s in 3..6 -> Color(0xFFF6F2E4) // gleaming studio acrylic specular bevel
                else -> Color(0xFFBCC8D2)
            }
            drawProjectedDiscLayer(pose, yShift) {
                // Solid translucent polycarbonate outer rim AND inner 15mm spindle hole wall depth!
                drawCircle(rimColor.copy(alpha = 0.94f), r, Offset.Zero, style = Stroke(width = (r * 0.026f).coerceAtLeast(3.0f)))
                drawCircle(rimColor.copy(alpha = 0.84f), r * 0.140f, Offset.Zero, style = Stroke(width = (r * 0.020f).coerceAtLeast(2.2f)))
                if (s == slices - 1) {
                    // Vivid iridescent rainbow data-side prism flash catching the studio light around the lower rim
                    drawCircle(
                        Brush.sweepGradient(
                            listOf(
                                Color(0x9944E5FF),
                                Color(0x99FF6AE0),
                                Color(0x99FFE066),
                                Color(0x9966FFAA),
                                Color(0x9944E5FF),
                            ),
                        ),
                        radius = r * 0.992f,
                        center = Offset.Zero,
                        style = Stroke(width = (r * 0.022f).coerceAtLeast(2.6f)),
                    )
                }
            }
        }

        // 4. Top printed label face projected by the exact same 3D Camera orientation
        val light = (0.72f + 0.28f * cos(Math.toRadians((pose.pitchDeg - 25f).toDouble())).toFloat()).coerceIn(0.60f, 1.0f)
        drawProjectedDiscLayer(pose, 0f) {
            drawCompactDiscFaceLocal(art, r, pose.spinDeg, albumArt, titleText, light)
        }

        // 5. Once the CD snaps down past the 3 steel ball bearings (`u >= 0.89`), draw the chrome spindle THROUGH the hole!
        if (pose.spindleThroughHole) {
            drawCenterSpindleCap(art, body)
        }
    }

    private fun DrawScope.drawProjectedDiscLayer(
        pose: LoadPose,
        yOffsetPx: Float,
        block: DrawScope.() -> Unit,
    ) {
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                discCamera.save()
                discCamera.setLocation(0f, 0f, -42f)
                discCamera.rotateX(-pose.pitchDeg)
                discCamera.rotateY(pose.yawDeg)
                discCamera.rotateZ(pose.rollDeg)
                discCamera.getMatrix(discMatrix)
                discCamera.restore()
                discMatrix.postTranslate(pose.cx, pose.cy + yOffsetPx)
                concat(discMatrix)
                block()
            }
        }
    }

    private fun DrawScope.drawCompactDiscFaceLocal(
        art: HopArt,
        r: Float,
        angleDeg: Float,
        albumArt: ImageBitmap?,
        titleText: String,
        light: Float,
    ) {
        val discBmp = art.sprite("cd-player/cd-disc-label.webp")
        discClipPath.reset()
        discClipPath.addOval(Rect(-r, -r, r, r))
        discClipPath.addOval(Rect(-r * 0.138f, -r * 0.138f, r * 0.138f, r * 0.138f))
        discClipPath.fillType = PathFillType.EvenOdd

        clipPath(discClipPath) {
            // Transparent polycarbonate inner clamping ring (`0.138r .. 0.31r`) stays clear/silver like a real 1992 CD!
            drawCircle(Color(0x66C8D4DC), r * 0.32f, Offset.Zero)
            withTransform({ rotate(angleDeg % 360f, Offset.Zero) }) {
                if (discBmp != null) {
                    val ri = r.roundToInt()
                    drawImage(discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2))
                }
                if (albumArt != null) {
                    // Clip album print cleanly to the real CD silkscreen zone (`0.305r .. 0.968r`) — leaving the silver clamping ring authentic!
                    val labelClip = Path().apply {
                        addOval(Rect(-r * 0.968f, -r * 0.968f, r * 0.968f, r * 0.968f))
                        addOval(Rect(-r * 0.305f, -r * 0.305f, r * 0.305f, r * 0.305f))
                        fillType = PathFillType.EvenOdd
                    }
                    clipPath(labelClip) {
                        val ri = (r * 0.97f).roundToInt()
                        drawImage(albumArt, IntOffset.Zero, IntSize(albumArt.width, albumArt.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2), alpha = 0.92f)
                    }
                } else {
                    // Authentic 1992 studio silver-and-gold silkscreen pressing rings when no embedded album print exists
                    drawCircle(Color(0xFF1F2226).copy(alpha = 0.20f), r * 0.64f, Offset.Zero, style = Stroke(width = r * 0.28f))
                    drawCircle(Color(0xFFE3C16F).copy(alpha = 0.72f), r * 0.80f, Offset.Zero, style = Stroke(width = r * 0.018f))
                    drawCircle(Color(0xFFE3C16F).copy(alpha = 0.50f), r * 0.48f, Offset.Zero, style = Stroke(width = r * 0.012f))
                }
                // Authentic metallic mirrored clamping hub + raised plastic stacking ring
                drawCircle(
                    Brush.sweepGradient(listOf(Color(0xFFE6E4DC), Color(0xFF989DA4), Color(0xFFF6F4EE), Color(0xFF7B8088), Color(0xFFE6E4DC))),
                    radius = r * 0.285f,
                    center = Offset.Zero,
                    style = Stroke(width = r * 0.048f),
                )
                drawCircle(Color(0xB8FFFFFF), r * 0.245f, Offset.Zero, style = Stroke(width = 1.6f))
                drawCircle(Color(0x883A3E44), r * 0.185f, Offset.Zero, style = Stroke(width = 1.6f))
                if (titleText.isNotBlank()) {
                    drawArc(
                        Color(0xFFE3C16F).copy(alpha = 0.65f),
                        startAngle = -52f,
                        sweepAngle = 104f,
                        useCenter = false,
                        topLeft = Offset(-r * 0.88f, -r * 0.88f),
                        size = Size(r * 1.76f, r * 1.76f),
                        style = Stroke(width = r * 0.022f),
                    )
                }
            }
            // Stationary studio overhead light specular sweep across the curved polycarbonate lacquer
            drawCircle(
                Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.30f * light),
                    0.35f to Color.Transparent,
                    0.65f to Color.Black.copy(alpha = 0.16f),
                    1.00f to Color.White.copy(alpha = 0.14f * light),
                    start = Offset(-r, -r),
                    end = Offset(r, r),
                ),
                radius = r,
                center = Offset.Zero,
            )
            // Crisp beveled crystal outer rim highlight
            drawCircle(Color.White.copy(alpha = 0.45f * light), r - 1f, Offset.Zero, style = Stroke(width = 2.0f))
            drawCircle(Color(0x9930363E), r * 0.140f, Offset.Zero, style = Stroke(width = 1.6f))
        }
    }

    internal fun DrawScope.drawCenterSpindleCap(art: HopArt, body: HopCdBodyRect) {
        val spindleBmp = art.sprite("cd-player/cd-spindle.webp") ?: return
        val sw = body.width * 0.145f
        val sh = sw * (spindleBmp.height.toFloat() / spindleBmp.width.toFloat())
        val spPos = body.px(HopCdAnchors.SPINDLE_X, HopCdAnchors.SPINDLE_Y)
        drawImage(
            spindleBmp,
            IntOffset.Zero,
            IntSize(spindleBmp.width, spindleBmp.height),
            IntOffset((spPos.x - sw * 0.5f).roundToInt(), (spPos.y - sh * 0.48f).roundToInt()),
            IntSize(sw.roundToInt(), sh.roundToInt()),
        )
    }
}
