/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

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
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * True 3D rigid-body solid polycarbonate Compact Disc renderer for both the resting tray disc and the
 * tactile 3D loading ritual (`HOP-CD-GEO-005`, `INV-HOP-CD-006`).
 *
 * Uses exact analytical 3D perspective projection (`project3D` + `Matrix.setPolyToPoly`) matching
 * [HopTapeCassette3D] so the near front rim enlarges naturally, the far rear rim recedes into the
 * open CD well, and the extruded 1.2mm crystal-clear polycarbonate rim + 15mm center hole wall track
 * the disc's true rotated 3D surface normal with zero screen-Y shear and zero seating snap.
 */
internal object HopCdDisc3D {

    private const val CAM_DIST = 1650f
    private const val OUTER_SEGMENTS = 64
    private const val HOLE_SEGMENTS = 32
    private const val HOLE_RATIO = 0.138f
    private const val HUB_OUTER_RATIO = 0.295f

    // Pre-allocated zero-GC scratch buffers for 60/120 FPS loading animations (`INV-HOP-PERF-002`).
    private val discMatrix = Matrix()
    private val srcQuad = FloatArray(8)
    private val dstQuad = FloatArray(8)
    private val discClipPath = Path()
    private val labelClipPath = Path()
    private val rimQuadPath = Path()
    private val outerTopX = FloatArray(OUTER_SEGMENTS + 1)
    private val outerTopY = FloatArray(OUTER_SEGMENTS + 1)
    private val outerBotX = FloatArray(OUTER_SEGMENTS + 1)
    private val outerBotY = FloatArray(OUTER_SEGMENTS + 1)
    private val outerCos = FloatArray(OUTER_SEGMENTS + 1) { i -> cos((2.0 * PI * i) / OUTER_SEGMENTS).toFloat() }
    private val outerSin = FloatArray(OUTER_SEGMENTS + 1) { i -> sin((2.0 * PI * i) / OUTER_SEGMENTS).toFloat() }
    private val holeTopX = FloatArray(HOLE_SEGMENTS + 1)
    private val holeTopY = FloatArray(HOLE_SEGMENTS + 1)
    private val holeBotX = FloatArray(HOLE_SEGMENTS + 1)
    private val holeBotY = FloatArray(HOLE_SEGMENTS + 1)
    private val holeCos = FloatArray(HOLE_SEGMENTS + 1) { i -> cos((2.0 * PI * i) / HOLE_SEGMENTS).toFloat() }
    private val holeSin = FloatArray(HOLE_SEGMENTS + 1) { i -> sin((2.0 * PI * i) / HOLE_SEGMENTS).toFloat() }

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

    internal data class Projected3D(val x: Float, val y: Float, val z: Float)

    internal fun computeSeatedPitchDeg(body: HopCdBodyRect): Float {
        val rx = body.width * (HopCdAnchors.WELL_RX * 0.965f)
        val ry = body.height * (HopCdAnchors.WELL_RY * 0.965f)
        val ratio = (ry / rx.coerceAtLeast(1f)).coerceIn(0.20f, 0.98f)
        return Math.toDegrees(acos(ratio.toDouble())).toFloat()
    }

    /**
     * Exact analytical 3D rigid-body projection (`INV-HOP-CD-006`):
     * - Local disc lies in the XY plane (`+X` right, `+Y` front/toward viewer, `+Z` up toward camera).
     * - Positive `pitchDeg` tilts the disc back into the tray so `+Y` (near front rim) moves CLOSER
     *   to the camera (`z > 0`, larger perspective scale) and `-Y` (far rear rim) recedes (`z < 0`).
     */
    internal fun projectPoint3D(
        lx: Float,
        ly: Float,
        lz: Float,
        pitchDeg: Float,
        yawDeg: Float,
        rollDeg: Float,
        cx: Float,
        cy: Float,
    ): Projected3D {
        val pr = Math.toRadians(pitchDeg.toDouble())
        val yr = Math.toRadians(yawDeg.toDouble())
        val rr = Math.toRadians(rollDeg.toDouble())
        val cp = cos(pr).toFloat(); val sp = sin(pr).toFloat()
        val cyw = cos(yr).toFloat(); val syw = sin(yr).toFloat()
        val cr = cos(rr).toFloat(); val sr = sin(rr).toFloat()

        // 1. Roll around Z (in-plane hand tilt)
        val x1 = lx * cr - ly * sr
        val y1 = lx * sr + ly * cr
        val z1 = lz
        // 2. Yaw around Y (slight side-entry turn)
        val x2 = x1 * cyw + z1 * syw
        val y2 = y1
        val z2 = -x1 * syw + z1 * cyw
        // 3. Pitch around X (tilts +Y front edge closer to camera (+Z) and -Y rear edge deeper (-Z)!)
        val x3 = x2
        val y3 = y2 * cp - z2 * sp
        val z3 = y2 * sp + z2 * cp

        val persp = CAM_DIST / (CAM_DIST - z3).coerceAtLeast(240f)
        return Projected3D(cx + x3 * persp, cy + y3 * persp, z3)
    }

    internal fun computeLoadPose(body: HopCdBodyRect, uRaw: Float): LoadPose {
        val u = uRaw.coerceIn(0f, 1f)
        val seatPitch = computeSeatedPitchDeg(body)
        val seatCx = body.left + HopCdAnchors.WELL_X * body.width
        val seatCy = body.top + HopCdAnchors.WELL_Y * body.height
        val seatR = body.width * (HopCdAnchors.WELL_RX * 0.965f)

        // Authentic 3-phase hand-guided CD loading choreography:
        // Phase 1 (0.00..0.72): Calm lower-right approach tilted gently (+18° pitch, -14° yaw, +8° roll) clearing open lid
        // Phase 2 (0.72..0.86): Level hover directly over the 3-ball chrome spindle so center hole visibly aligns
        // Phase 3 (0.86..1.00): Crisp straight push-down snap over the 3 steel retention balls with tactile micro-settle!
        val glideT = (u / 0.72f).coerceIn(0f, 1f)
        val ease = 1f - (1f - glideT) * (1f - glideT) * (1f - glideT)
        val hoverHeight = 0.068f
        val lift = when {
            u < 0.72f -> hoverHeight + (1f - ease) * (1f - hoverHeight)
            u < 0.86f -> {
                val ht = (u - 0.72f) / 0.14f
                hoverHeight * (1f - ht * 0.25f)
            }
            else -> {
                val st = ((u - 0.86f) / 0.14f).coerceIn(0f, 1f)
                val press = 1f - st * st * (3f - 2f * st)
                val snapSettle = sin(PI * st).toFloat() * 0.012f
                (hoverHeight * 0.75f * press + snapSettle).coerceAtLeast(0f)
            }
        }

        val levelT = ((u - 0.12f) / 0.62f).coerceIn(0f, 1f)
        val levelEase = levelT * levelT * (3f - 2f * levelT)
        val pitchDeg = (seatPitch + 19f * (1f - levelEase)).coerceIn(22f, 74f)
        val yawDeg = -15f * (1f - levelEase)
        val rollDeg = 8.5f * (1f - levelEase)
        val spinDeg = -28f * (1f - ease)
        // Natural front-right approach clearing the raised hinged rear lid cleanly
        val cx = seatCx + (1f - ease) * body.width * 0.20f
        val cy = seatCy - lift * body.height * 0.34f + (1f - ease) * body.height * 0.04f
        val radiusPx = seatR * (1f + 0.08f * lift)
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

    /** Pure geometry helper for deterministic unit tests: true projected 3D polycarbonate rim thickness in px. */
    internal fun extrudedRimThicknessPx(body: HopCdBodyRect, uRaw: Float): Float {
        val pose = computeLoadPose(body, uRaw)
        val thicknessLocal = (pose.radiusPx * 0.028f).coerceIn(6.5f, 15f)
        val top = projectPoint3D(0f, pose.radiusPx, thicknessLocal * 0.5f, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        val bot = projectPoint3D(0f, pose.radiusPx, -thicknessLocal * 0.5f, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        return hypot(top.x - bot.x, top.y - bot.y)
    }

    /** Draws the seated Compact Disc inside the open tray using the EXACT same 3D perspective camera (zero pop!). */
    internal fun DrawScope.drawSeatedCompactDisc3D(
        art: HopArt,
        body: HopCdBodyRect,
        discAngleDeg: Float,
        albumArt: ImageBitmap?,
        titleText: String,
    ) {
        val seatCx = body.left + HopCdAnchors.WELL_X * body.width
        val seatCy = body.top + HopCdAnchors.WELL_Y * body.height
        val seatR = body.width * (HopCdAnchors.WELL_RX * 0.965f)
        val seatRy = body.height * (HopCdAnchors.WELL_RY * 0.965f)
        val seatPitch = computeSeatedPitchDeg(body)
        val pose = LoadPose(
            u = 1f,
            lift = 0f,
            pitchDeg = seatPitch,
            yawDeg = 0f,
            rollDeg = 0f,
            spinDeg = discAngleDeg,
            cx = seatCx,
            cy = seatCy,
            radiusPx = seatR,
            spindleThroughHole = true,
        )

        // 1. Tight recessed circular tray well perimeter shadow (~1-2mm dark channel around seated disc)
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = 0.48f), Color.Black.copy(alpha = 0.32f), Color.Transparent),
                center = Offset(seatCx, seatCy + 4f),
                radius = seatR * 1.035f,
            ),
            topLeft = Offset(seatCx - seatR * 1.03f, seatCy - seatRy * 1.02f + 4f),
            size = Size(seatR * 2.06f, seatRy * 2.05f),
        )

        // 2. Solid 3D 1.2mm crystal-clear polycarbonate rim + top face projected with exact perspective
        val thickLocal = (seatR * 0.022f).coerceIn(5.5f, 11f)
        drawExtrudedDiscBody3D(art, pose, thickLocal, albumArt, titleText, isLoading = false)

        // 3. Chrome 3-ball center spindle chuck rising cleanly THROUGH the transparent 15mm center hole!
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

        // 1. Dynamic cast shadow on the dark disc tray well — broad & soft while hovering, tight & crisp as it seats!
        val shadowExpand = pose.lift * body.width * 0.085f
        val shadowX = seatCx + (pose.cx - seatCx) * 0.48f
        val shadowY = seatCy + pose.lift * body.height * 0.045f + 4f
        val shadowAlpha = (0.56f - pose.lift * 0.28f).coerceIn(0.18f, 0.56f)
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = shadowAlpha), Color.Black.copy(alpha = shadowAlpha * 0.45f), Color.Transparent),
                center = Offset(shadowX, shadowY),
                radius = seatRx + shadowExpand,
            ),
            topLeft = Offset(shadowX - seatRx - shadowExpand, shadowY - seatRy - shadowExpand * 0.55f),
            size = Size((seatRx + shadowExpand) * 2f, (seatRy + shadowExpand * 0.55f) * 2f),
        )

        // 2. While hovering above the 3-ball chuck, draw spindle UNDER the disc so it's visible through the 15mm center hole!
        if (!pose.spindleThroughHole) {
            drawCenterSpindleCap(art, body)
        }

        // 3. Solid 3D extruded polycarbonate disc (watertight crystal rim + inner hole wall + perspective label face)
        val thickLocal = (pose.radiusPx * (0.022f + 0.014f * pose.lift)).coerceIn(6.5f, 16.5f)
        drawExtrudedDiscBody3D(art, pose, thickLocal, albumArt, titleText, isLoading = true)

        // 4. Once the 15mm center hole snaps past the 3 steel retention balls (`u >= 0.89`), draw the spindle THROUGH the hole!
        if (pose.spindleThroughHole) {
            drawCenterSpindleCap(art, body)
        }
    }

    private fun DrawScope.drawExtrudedDiscBody3D(
        art: HopArt,
        pose: LoadPose,
        thicknessLocal: Float,
        albumArt: ImageBitmap?,
        titleText: String,
        isLoading: Boolean,
    ) {
        val r = pose.radiusPx
        val halfT = thicknessLocal * 0.5f

        // 1. Project all 64 outer rim vertices and 32 inner spindle-hole vertices on both +halfT (top) and -halfT (bottom)
        for (i in 0..OUTER_SEGMENTS) {
            val ux = outerCos[i] * r
            val uy = outerSin[i] * r
            val t = projectPoint3D(ux, uy, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
            val b = projectPoint3D(ux, uy, -halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
            outerTopX[i] = t.x; outerTopY[i] = t.y
            outerBotX[i] = b.x; outerBotY[i] = b.y
        }
        val holeR = r * HOLE_RATIO
        for (i in 0..HOLE_SEGMENTS) {
            val ux = holeCos[i] * holeR
            val uy = holeSin[i] * holeR
            val t = projectPoint3D(ux, uy, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
            val b = projectPoint3D(ux, uy, -halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
            holeTopX[i] = t.x; holeTopY[i] = t.y
            holeBotX[i] = b.x; holeBotY[i] = b.y
        }

        // 2. Render watertight 3D outer translucent polycarbonate cylindrical edge ribbon (front-facing quads only!)
        for (i in 0 until OUTER_SEGMENTS) {
            val x0 = outerTopX[i]; val y0 = outerTopY[i]
            val x1 = outerTopX[i + 1]; val y1 = outerTopY[i + 1]
            val x2 = outerBotX[i + 1]; val y2 = outerBotY[i + 1]
            val x3 = outerBotX[i]; val y3 = outerBotY[i]
            // Screen-space signed area detects front-facing rim quads around the viewer-facing arc cleanly
            val cross = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)
            if (cross < 0f) continue
            val midAngle = ((i + 0.5f) / OUTER_SEGMENTS) * (2f * PI.toFloat())
            // Crisp specular glint near front-left and front-right studio light positions along the clear polycarbonate rim
            val keySpec = (0.5f + 0.5f * cos(midAngle - 1.15f)).coerceIn(0f, 1f)
            val fillSpec = (0.5f + 0.5f * cos(midAngle - 2.35f)).coerceIn(0f, 1f)
            val spec = (keySpec * keySpec * 0.82f + fillSpec * fillSpec * 0.34f).coerceIn(0f, 1f)
            val rimBase = lerpColor(Color(0xFF566370), Color(0xFFF4FAFF), spec)
            // Subtle genuine polycarbonate prism glint strictly near peak specular angle when tilted in flight
            val prismTint = if (isLoading && spec > 0.58f) {
                lerpColor(rimBase, Color(0xFFBEEFFF), ((spec - 0.58f) * 0.65f).coerceIn(0f, 0.30f))
            } else rimBase

            rimQuadPath.reset()
            rimQuadPath.moveTo(x0, y0)
            rimQuadPath.lineTo(x1, y1)
            rimQuadPath.lineTo(x2, y2)
            rimQuadPath.lineTo(x3, y3)
            rimQuadPath.close()
            drawPath(rimQuadPath, prismTint.copy(alpha = 0.98f))
            // Crisp dark lower underside bevel shadow + razor-bright upper glass polycarbonate catchlight
            drawLine(Color(0xFF1A2027).copy(alpha = 0.92f), Offset(x3, y3), Offset(x2, y2), strokeWidth = 2.0f)
            drawLine(Color.White.copy(alpha = (0.52f + 0.44f * spec).coerceIn(0f, 0.96f)), Offset(x0, y0), Offset(x1, y1), strokeWidth = 1.6f)
        }

        // 3. Render inner 15mm center-hole clear polycarbonate wall (far inner lip visible looking down into the hole!)
        for (i in 0 until HOLE_SEGMENTS) {
            val x0 = holeTopX[i]; val y0 = holeTopY[i]
            val x1 = holeTopX[i + 1]; val y1 = holeTopY[i + 1]
            val x2 = holeBotX[i + 1]; val y2 = holeBotY[i + 1]
            val x3 = holeBotX[i]; val y3 = holeBotY[i]
            val cross = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)
            if (cross > 0f) continue
            rimQuadPath.reset()
            rimQuadPath.moveTo(x0, y0)
            rimQuadPath.lineTo(x1, y1)
            rimQuadPath.lineTo(x2, y2)
            rimQuadPath.lineTo(x3, y3)
            rimQuadPath.close()
            drawPath(rimQuadPath, Color(0xFFBAC8D4).copy(alpha = 0.72f))
        }

        // 4. Project top label face via exact 4-point 3D perspective homography (`z = +halfT`)
        val tl = projectPoint3D(-r, -r, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        val tr = projectPoint3D(r, -r, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        val br = projectPoint3D(r, r, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        val bl = projectPoint3D(-r, r, halfT, pose.pitchDeg, pose.yawDeg, pose.rollDeg, pose.cx, pose.cy)
        srcQuad[0] = -r; srcQuad[1] = -r
        srcQuad[2] = r; srcQuad[3] = -r
        srcQuad[4] = r; srcQuad[5] = r
        srcQuad[6] = -r; srcQuad[7] = r
        dstQuad[0] = tl.x; dstQuad[1] = tl.y
        dstQuad[2] = tr.x; dstQuad[3] = tr.y
        dstQuad[4] = br.x; dstQuad[5] = br.y
        dstQuad[6] = bl.x; dstQuad[7] = bl.y
        discMatrix.reset()
        if (discMatrix.setPolyToPoly(srcQuad, 0, dstQuad, 0, 4)) {
            val tiltSweep = ((pose.pitchDeg - 40f) / 35f).coerceIn(-0.6f, 0.9f)
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.withSave {
                    concat(discMatrix)
                    drawCompactDiscFaceLocal(art, r, pose.spinDeg, albumArt, titleText, tiltSweep)
                }
            }
        }
    }

    private fun DrawScope.drawCompactDiscFaceLocal(
        art: HopArt,
        r: Float,
        angleDeg: Float,
        albumArt: ImageBitmap?,
        titleText: String,
        tiltSweep: Float,
    ) {
        val discBmp = if (albumArt == null) art.sprite("cd-player/cd-disc-label.webp") else null
        discClipPath.reset()
        discClipPath.addOval(Rect(-r, -r, r, r))
        discClipPath.addOval(Rect(-r * HOLE_RATIO, -r * HOLE_RATIO, r * HOLE_RATIO, r * HOLE_RATIO))
        discClipPath.fillType = PathFillType.EvenOdd

        clipPath(discClipPath) {
            // 1. Translucent crystal polycarbonate inner clamping ring (`0.138r .. 0.30r`) — stays see-through like a real CD!
            drawCircle(Color(0x52D8E4EE), r * 0.305f, Offset.Zero)
            // 2. Metallic silver aluminum data-layer substrate (`0.295r .. 0.985r`)
            drawCircle(
                Brush.sweepGradient(
                    listOf(Color(0xFFDCE2E8), Color(0xFFA9B2BC), Color(0xFFF0F4F8), Color(0xFF9EA7B2), Color(0xFFDCE2E8)),
                ),
                radius = r * 0.985f,
                center = Offset.Zero,
                style = Stroke(width = r * 0.69f),
            )
            withTransform({ rotate(angleDeg % 360f, Offset.Zero) }) {
                if (albumArt != null) {
                    // Real silkscreened CD disc face strictly on printed label zone (`0.295r .. 0.962r`).
                    // Slight overscan (1.038x) trims white flatbed scanner borders on Cover Art Archive CD scans!
                    labelClipPath.reset()
                    labelClipPath.addOval(Rect(-r * 0.962f, -r * 0.962f, r * 0.962f, r * 0.962f))
                    labelClipPath.addOval(Rect(-r * HUB_OUTER_RATIO, -r * HUB_OUTER_RATIO, r * HUB_OUTER_RATIO, r * HUB_OUTER_RATIO))
                    labelClipPath.fillType = PathFillType.EvenOdd
                    clipPath(labelClipPath) {
                        val ri = (r * 1.038f).roundToInt()
                        drawImage(albumArt, IntOffset.Zero, IntSize(albumArt.width, albumArt.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2), alpha = 0.97f)
                    }
                } else if (discBmp != null) {
                    val ri = r.roundToInt()
                    drawImage(discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2))
                } else {
                    // Authentic 1992 brushed-silver & gold pressing rings when no cover/disc scan is present
                    drawCircle(Color(0xFF1F2226).copy(alpha = 0.18f), r * 0.64f, Offset.Zero, style = Stroke(width = r * 0.28f))
                    drawCircle(Color(0xFFE3C16F).copy(alpha = 0.70f), r * 0.80f, Offset.Zero, style = Stroke(width = r * 0.018f))
                    if (titleText.isNotBlank()) {
                        drawArc(
                            Color(0xFFE3C16F).copy(alpha = 0.60f),
                            startAngle = -52f,
                            sweepAngle = 104f,
                            useCenter = false,
                            topLeft = Offset(-r * 0.88f, -r * 0.88f),
                            size = Size(r * 1.76f, r * 1.76f),
                            style = Stroke(width = r * 0.020f),
                        )
                    }
                }
            }

            // 3. Authentic reflective metallic clamping band (`0.255r..0.295r`) + raised molded stacking ring + inner lip
            drawCircle(
                Brush.sweepGradient(listOf(Color(0xFFECEFF2), Color(0xFF8C949E), Color(0xFFFFFFFF), Color(0xFF7B838D), Color(0xFFECEFF2))),
                radius = r * 0.278f,
                center = Offset.Zero,
                style = Stroke(width = r * 0.042f),
            )
            drawCircle(Color.White.copy(alpha = 0.72f), r * 0.244f, Offset.Zero, style = Stroke(width = 1.6f))
            drawCircle(Color(0x88323840), r * 0.192f, Offset.Zero, style = Stroke(width = 1.4f))
            drawCircle(Color(0xB0262B32), r * HOLE_RATIO, Offset.Zero, style = Stroke(width = 1.8f))

            // 4. Dynamic overhead studio key-light sweep that glides across the glossy lacquer as the disc tilts!
            val shift = tiltSweep * r * 0.55f
            drawCircle(
                Brush.linearGradient(
                    0.00f to Color.Transparent,
                    0.32f to Color.White.copy(alpha = 0.12f),
                    0.48f to Color.White.copy(alpha = 0.34f),
                    0.64f to Color.White.copy(alpha = 0.08f),
                    1.00f to Color.Black.copy(alpha = 0.16f),
                    start = Offset(-r + shift, -r * 0.85f + shift * 0.5f),
                    end = Offset(r + shift, r * 0.85f + shift * 0.5f),
                ),
                radius = r,
                center = Offset.Zero,
            )

            // 5. Authentic metallic-silver mirror band & translucent polycarbonate bevel rim (`0.962r..1.0r`)
            drawCircle(
                Brush.sweepGradient(listOf(Color(0xFF9EAAB6), Color(0xFFEAF2FA), Color(0xFF7B8794), Color(0xFFF2F8FF), Color(0xFF9EAAB6))),
                radius = r * 0.980f,
                center = Offset.Zero,
                style = Stroke(width = (r * 0.036f).coerceAtLeast(3.0f)),
            )
            drawCircle(Color(0x8838424D), r * 0.962f, Offset.Zero, style = Stroke(width = 1.2f))
            drawCircle(Color.White.copy(alpha = 0.82f), r - 1f, Offset.Zero, style = Stroke(width = 1.6f))
        }
    }

    private fun lerpColor(a: Color, b: Color, tRaw: Float): Color {
        val t = tRaw.coerceIn(0f, 1f)
        return Color(
            red = a.red + (b.red - a.red) * t,
            green = a.green + (b.green - a.green) * t,
            blue = a.blue + (b.blue - a.blue) * t,
            alpha = a.alpha + (b.alpha - a.alpha) * t,
        )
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
