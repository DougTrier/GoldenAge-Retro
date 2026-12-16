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
import androidx.core.graphics.withSave
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * Photorealistic low-angle macro close-up turntable renderer optimized for the AYN Thor bottom display
 * (`1240×1080`, 31:27) and adaptively cropped without stretching on other handhelds.
 *
 * Calibrated directly against the seated-listening reference photograph using `low-angle/manifest.json`:
 * - Brushed-silver chassis (`chassis.webp`) with real metallic grain, rear hinges, recessed platter & gimbal
 *   basins, and bottom-right power knob dominates edge-to-edge (zero black letterbox bars).
 * - Vinyl record & center label rotate in local circular record-plane coordinates first, then project into the
 *   stationary low-angle perspective ellipse (`SQUASH_Y = 0.502`) so the outer silhouette never wobbles.
 * - Stationary studio daylight reflection (`reflection.webp`) floats above the spinning grooves & label.
 * - Rigid chrome S-shaped tonearm (`arm.webp`) pivots strictly around its mechanical gimbal bearing cup
 *   (`0.885, 0.165`) and tracks smoothly inward along the RIAA `GrooveBand`.
 */
internal object HopLowAngleStage {
    const val REF_W = 1240f
    const val REF_H = 1080f
    private const val CHASSIS_SPINDLE_X = 322.6f
    private const val CHASSIS_SPINDLE_Y = 158.7f
    private const val CHASSIS_GIMBAL_X = 606.1f
    private const val CHASSIS_GIMBAL_Y = 84.7f
    private const val CHASSIS_KNOB_X = 613.0f
    private const val CHASSIS_KNOB_Y = 244.0f
    private const val CHASSIS_SX = 2.76f
    private const val CHASSIS_SY = 3.45f
    private const val GIMBAL_SHIFT_X = 54f
    private const val GIMBAL_SHIFT_Y = -50f
    private const val GIMBAL_SCALE_MUL = 0.47f
    private const val ARM_SCALE_MUL = 0.565f
    private const val SPINDLE_REF_X = 354f
    private const val SPINDLE_REF_Y = 484f
    private const val REC_OFFSET_Y = -18f
    private const val LP_DISC_RX = 716f
    private const val LP_DISC_RY = 338f
    private const val SINGLE_DISC_RX = 412f
    private const val SQUASH_Y = LP_DISC_RY / LP_DISC_RX
    private val StrobeBlue = Color(0xFF2F7BFF)
    private val StrobeBlueCore = Color(0xFFA8D8FF)
    private val flipCamera = Camera()
    private val flipMatrix = Matrix()

    /**
     * Hit-test interactive zones in normalized reference coordinates.
     * Note: the side cobalt-blue strobe turret is purely a timing strobe light — tapping it never starts or stops
     * playback; only tapping the tonearm gimbal assembly lifts/lowers the cue lever.
     */
    fun hitControl(canvasSize: Size, pos: Offset): HopControl? {
        val (s, ox, oy) = coverFit(canvasSize)
        val rx = (pos.x - ox) / s
        val ry = (pos.y - oy) / s
        val chOx = SPINDLE_REF_X - CHASSIS_SPINDLE_X * CHASSIS_SX
        val chOy = SPINDLE_REF_Y - CHASSIS_SPINDLE_Y * CHASSIS_SY
        val gimbalX = chOx + CHASSIS_GIMBAL_X * CHASSIS_SX + GIMBAL_SHIFT_X
        val gimbalY = chOy + CHASSIS_GIMBAL_Y * CHASSIS_SY + GIMBAL_SHIFT_Y
        return when {
            kotlin.math.hypot(rx - gimbalX, ry - gimbalY) < 155f -> HopControl.CUE
            else -> null
        }
    }

    fun DrawScope.draw(scene: HopScene, dustCoverClosed: Boolean) {
        val (s, ox, oy) = coverFit(size)
        val chOx = SPINDLE_REF_X - CHASSIS_SPINDLE_X * CHASSIS_SX
        val chOy = SPINDLE_REF_Y - CHASSIS_SPINDLE_Y * CHASSIS_SY
        val spindleX = SPINDLE_REF_X
        val spindleY = SPINDLE_REF_Y
        val gimbalX = chOx + CHASSIS_GIMBAL_X * CHASSIS_SX + GIMBAL_SHIFT_X
        val gimbalY = chOy + CHASSIS_GIMBAL_Y * CHASSIS_SY + GIMBAL_SHIFT_Y
        val knobX = chOx + CHASSIS_KNOB_X * CHASSIS_SX
        val knobY = chOy + CHASSIS_KNOB_Y * CHASSIS_SY

        fun drawSprite(
            name: String,
            refCx: Float,
            refCy: Float,
            sx: Float,
            sy: Float = sx,
            anchorX: Float = 0.5f,
            anchorY: Float = 0.5f,
            alpha: Float = 1f,
            filter: ColorFilter? = null,
        ) {
            val bmp = scene.art.sprite(name) ?: return
            val w = bmp.width * sx * s
            val h = bmp.height * sy * s
            val left = ox + refCx * s - w * anchorX
            val top = oy + refCy * s - h * anchorY
            drawImage(
                bmp, IntOffset.Zero, IntSize(bmp.width, bmp.height),
                IntOffset(left.roundToInt(), top.roundToInt()),
                IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                alpha = alpha,
                colorFilter = filter,
            )
        }

        // 1. Soft sunlit daylight studio backdrop visible above the rear turntable edge.
        drawRect(
            Brush.verticalGradient(
                0.00f to Color(0xFFECEFF2),
                0.08f to Color(0xFFD6DAE0),
                0.15f to Color(0xFF6E7278),
                0.28f to Color(0xFF3A3D42),
                1.00f to Color(0xFF282A2E),
            ),
        )

        // 2. Raised smoked-acrylic dust cover behind rear hinges (calibrated transparency ~0.54).
        drawSprite(
            "low-angle/dustcover.webp",
            refCx = chOx + 388f * CHASSIS_SX,
            refCy = chOy + 20f * CHASSIS_SY,
            sx = CHASSIS_SX * 1.02f,
            sy = CHASSIS_SX * 0.96f,
            anchorX = 0.5f,
            anchorY = 0.86f,
            alpha = if (dustCoverClosed) 0.78f else 0.54f,
        )

        // 3. Real photorealistic brushed-silver turntable chassis filling right & bottom edge-to-edge.
        drawSprite(
            "low-angle/chassis.webp",
            refCx = chOx,
            refCy = chOy,
            sx = CHASSIS_SX,
            sy = CHASSIS_SY,
            anchorX = 0f,
            anchorY = 0f,
        )

        // 4. Direct-drive black ribbed platter seated concentrically inside the chassis platter well.
        val plS = CHASSIS_SX * 1.045f
        drawSprite(
            "low-angle/platter.webp",
            refCx = spindleX,
            refCy = spindleY + 22f,
            sx = plS,
            sy = plS * 1.08f,
            anchorX = 278.3f / 558f,
            anchorY = 118.2f / 276f,
        )

        // 5. Focused 4-row cobalt-blue stroboscopic reflection centered squarely on the curved black ribbed platter skirt
        //    directly opposite the blue-lit power knob (+6.4% & +3.3% CCW, bold 0% locked, -3.3% CW opposite!).
        val recCx = spindleX
        val recCy = spindleY + REC_OFFSET_Y
        drawCobaltSkirtStrobe(
            scene = scene,
            skirtCenter = Offset(ox + recCx * s, oy + (recCy + 94f) * s),
            rx = (LP_DISC_RX + 42f) * s,
            ry = (LP_DISC_RY + 18f) * s,
            scale = s,
        )

        // 6. Spindle & 45 adapter occlusion: when the vinyl is lifted mid-flip (0.08..0.92), the bare steel spindle
        //    stays visible on the empty rubber platter mat UNDER the flipping record; otherwise it pokes up THROUGH the label.
        val table = scene.table
        val recordLiftedOffSpindle = table.flipProgress in 0.08f..0.92f
        if (recordLiftedOffSpindle) {
            if (table.format == HopFormat.SINGLE) {
                drawSprite("low-angle/adapter45.webp", recCx, recCy, plS * 0.72f, anchorY = 0.55f)
            }
            drawSprite("low-angle/spindle.webp", recCx, recCy, plS * 0.68f, anchorY = 0.84f)
        }

        // 7. Physically correct rotation & 3-phase Album Flip animation: rotate in local plane -> project to platter ellipse!
        val spindlePx = Offset(ox + recCx * s, oy + recCy * s)
        drawProjectedRecord(scene, spindlePx, s)

        // 8. Subtle studio contact vignette under the tonearm (real multi-ring studio vinyl sprites already carry
        //    authentic baked-in room gloss; keep only soft directional shadow depth so the photographed sheen pops!).
        val seatedBlend = (1f - computeFlipPose(table.flipProgress).liftNorm).coerceIn(0f, 1f)
        if (seatedBlend > 0.02f) {
            drawStudioVinylGloss(scene, spindlePx, s, seatedBlend)
        }

        // 9. Center stainless-steel spindle pin (+ 45 RPM adapter) seated cleanly through the center hole.
        if (!recordLiftedOffSpindle) {
            if (table.format == HopFormat.SINGLE) {
                drawSprite("low-angle/adapter45.webp", recCx, recCy, plS * 0.72f, anchorY = 0.55f)
            }
            drawSprite("low-angle/spindle.webp", recCx, recCy, plS * 0.68f, anchorY = 0.84f)
        }

        // 10. Stationary chrome gimbal bearing assembly positioned NE cleanly clear of the spinning LP platter rim.
        drawSprite(
            "low-angle/gimbal.webp",
            refCx = gimbalX,
            refCy = gimbalY - 12f,
            sx = CHASSIS_SX * GIMBAL_SCALE_MUL,
            anchorX = 0.50f,
            anchorY = 0.62f,
        )

        // 11. Rigid S-shaped chrome tonearm pivoted cleanly inside gimbal yoke + wet-mirror shadow on glossy vinyl.
        drawPivotedTonearm(scene, Offset(ox + (gimbalX + 10f) * s, oy + (gimbalY - 14f) * s), CHASSIS_SX * ARM_SCALE_MUL * s)

        // 11. Subtle illuminated cobalt-blue indicator ring on the bottom-right chrome knob when motor runs.
        if (table.motor) {
            drawSprite("low-angle/power-on.webp", knobX, knobY, CHASSIS_SX * 0.66f)
        }

        // 11. Subtle smoked-acrylic specular sheen across the viewport when lid is closed.
        if (dustCoverClosed) {
            drawRect(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.White.copy(alpha = 0.06f)),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                ),
            )
        }
    }

    /**
     * Renders the iconic 4-row cobalt-blue stroboscopic light dots reflecting off the curved black ribbed platter
     * skirt directly opposite the illuminated power/strobe dial (`deg in 18..46` on the lower-right rim).
     */
    private fun DrawScope.drawCobaltSkirtStrobe(
        scene: HopScene,
        skirtCenter: Offset,
        rx: Float,
        ry: Float,
        scale: Float,
    ) {
        val table = scene.table
        if (!table.motor) return
        val beamDeg = 32.0
        val beamRad = Math.toRadians(beamDeg)
        val beamPos = Offset(
            skirtCenter.x + kotlin.math.cos(beamRad).toFloat() * rx,
            skirtCenter.y + kotlin.math.sin(beamRad).toFloat() * ry,
        )
        // Soft focused cobalt-blue light reflection pool strictly on the ribbed black platter skirt.
        drawCircle(
            Brush.radialGradient(
                listOf(StrobeBlueCore.copy(alpha = 0.28f), StrobeBlue.copy(alpha = 0.22f), Color.Transparent),
                center = beamPos,
                radius = 115f * scale,
            ),
            radius = 115f * scale,
            center = beamPos,
        )
        // 4 real Technics-calibrated strobe bands centered vertically across the black ribbed side wall.
        val rows = listOf(
            Triple(-22f * scale, table.strobePhasePlus6, 4.0f * scale),
            Triple(-8f * scale, table.strobePhasePlus33, 4.6f * scale),
            Triple(7f * scale, table.strobePhase, 7.2f * scale),
            Triple(22f * scale, table.strobePhaseMinus33, 4.4f * scale),
        )
        val count = 72
        val step = 360.0 / count
        for ((yOff, phase, dotR) in rows) {
            for (i in 0 until count) {
                val deg = (i + phase) * step
                val delta = kotlin.math.abs(deg - beamDeg)
                if (delta > 16.0) continue
                val focus = (1.0 - delta / 16.0).coerceIn(0.0, 1.0).toFloat()
                val glow = focus * focus
                if (glow <= 0.05f) continue
                val rad = Math.toRadians(deg)
                val x = skirtCenter.x + kotlin.math.cos(rad).toFloat() * rx
                val y = skirtCenter.y + kotlin.math.sin(rad).toFloat() * ry + yOff
                drawCircle(StrobeBlue.copy(alpha = 0.45f * glow), dotR * 1.75f, Offset(x, y))
                drawCircle(
                    color = if (glow > 0.55f) StrobeBlueCore.copy(alpha = 0.95f * glow) else StrobeBlue.copy(alpha = 0.85f * glow),
                    radius = dotR,
                    center = Offset(x, y),
                )
            }
        }
    }

    /**
     * Restraint-tuned listening-room contact shading & label paper sheen clipped strictly inside the projected
     * record ellipse: preserves the photorealistic studio gloss baked into `vinyl-rings-2/3/4/5.webp` while adding
     * subtle headshell shadow contrast and soft daylight wash over the rotating center label.
     */
    private fun DrawScope.drawStudioVinylGloss(scene: HopScene, centerPx: Offset, scale: Float, alphaScale: Float = 1f) {
        val table = scene.table
        val isSingle = table.format == HopFormat.SINGLE
        val discRadius = (if (isSingle) SINGLE_DISC_RX else LP_DISC_RX) * scale
        val labelRadius = discRadius * (table.shape.labelRadius / table.shape.radius)
        val a = alphaScale.coerceIn(0f, 1f)
        val hasBakedGloss = !isSingle && (table.grooveBand.usesBakedRings || table.grooveBand.hasProportionalBands)
        withTransform({
            translate(centerPx.x, centerPx.y)
            scale(scaleX = 1f, scaleY = SQUASH_Y, pivot = Offset.Zero)
        }) {
            // Subtle directional shadow depth under the tonearm/headshell (never washes out the glossy grooves!).
            drawCircle(
                Brush.linearGradient(
                    0.00f to Color.Transparent,
                    0.55f to Color.Black.copy(alpha = 0.06f * a),
                    1.00f to Color.Black.copy(alpha = if (hasBakedGloss) 0.34f * a else 0.58f * a),
                    start = Offset(-discRadius * 0.7f, -discRadius * 0.2f),
                    end = Offset(discRadius * 0.92f, discRadius * 0.62f),
                ),
                radius = discRadius * 0.994f,
                center = Offset.Zero,
            )
            if (!hasBakedGloss) {
                val coolDaylight = Color(0xFFF4F8FF)
                drawCircle(
                    Brush.sweepGradient(
                        0.00f to Color.Transparent,
                        0.28f to coolDaylight.copy(alpha = 0.48f * a),
                        0.38f to Color.White.copy(alpha = 0.58f * a),
                        0.50f to Color.Transparent,
                        0.80f to coolDaylight.copy(alpha = 0.40f * a),
                        0.92f to Color.Transparent,
                        1.00f to Color.Transparent,
                        center = Offset.Zero,
                    ),
                    radius = discRadius * 0.992f,
                    center = Offset.Zero,
                )
            }
            // Soft daylight specular sheen gently grazing the rotating paper center label.
            drawCircle(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.24f * a), Color.White.copy(alpha = 0.06f * a), Color.Transparent),
                    start = Offset(-labelRadius, -labelRadius * 0.7f),
                    end = Offset(labelRadius * 0.9f, labelRadius * 0.9f),
                ),
                radius = labelRadius,
                center = Offset.Zero,
            )
            // Crisp glossy rim bevel catchlight along outer edge.
            drawCircle(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.42f * a), Color.White.copy(alpha = 0.08f * a), Color.White.copy(alpha = 0.32f * a)),
                    start = Offset(-discRadius, discRadius * 0.4f),
                    end = Offset(discRadius, -discRadius * 0.4f),
                ),
                radius = discRadius * 0.994f,
                center = Offset.Zero,
                style = Stroke(width = 3.0f * scale),
            )
        }
    }

    /**
     * Rotates the circular 12-inch LP or 7-inch 45 RPM record and its center label in local circular disc space,
     * then projects the result cleanly into the stationary elliptical platter perspective (`SQUASH_Y`).
     * During a Side A <-> Side B flip, performs the authentic 3-phase choreography:
     * 1) Lift straight up off the spindle (0.00..0.22), revealing the empty rubber mat & casting a widening drop shadow;
     * 2) Elevated diagonal front-to-back 180-degree tumble (0.22..0.78) with glossy vinyl edge & midpoint side swap;
     * 3) Smooth straight drop back down onto the center spindle (0.78..1.00).
     */
    private fun DrawScope.drawProjectedRecord(scene: HopScene, centerPx: Offset, scale: Float) {
        val table = scene.table
        val playing = table.record ?: return
        val isSingle = table.format == HopFormat.SINGLE
        val discRadius = (if (isSingle) SINGLE_DISC_RX else LP_DISC_RX) * scale
        val labelRadius = discRadius * (table.shape.labelRadius / table.shape.radius)
        val p = table.flipProgress
        val angle = if (table.arrival >= 1f && p >= 1f) table.platterDegrees(scene.state, scene.nowNanos) else 0f
        val verifiedLabel = if (playing.info?.isVerifiedVinylLabel == true) playing.info.labelArt else null

        // Seated fast path (p >= 1f): stationary studio-lit multi-ring vinyl disc (baked studio reflections never spin!)
        // with ONLY the center label rotating smoothly around the spindle at exact 33⅓ / 45 RPM!
        if (p >= 1f) {
            val band = table.grooveBand
            val useProportional = !isSingle && band.hasProportionalBands
            val spriteName = when {
                isSingle -> "record-single.webp"
                useProportional -> "vinyl-gloss-blank.webp"
                else -> HopSprites.lpSpriteForTrackCount(playing.sideTrackCount)
            }
            val discBmp = scene.art.sprite(spriteName) ?: scene.art.sprite("record-lp.webp")
            withTransform({
                translate(centerPx.x, centerPx.y)
                scale(scaleX = 1f, scaleY = SQUASH_Y, pivot = Offset.Zero)
            }) {
                drawRecordDiscFace(
                    scene = scene,
                    playing = playing,
                    discBmp = discBmp,
                    verifiedLabel = verifiedLabel,
                    discRadius = discRadius,
                    labelRadius = labelRadius,
                    scale = scale,
                    displaySideB = playing.isSideB,
                    labelAngleDeg = angle,
                    isBakedRingSprite = !isSingle && (band.usesBakedRings || useProportional),
                    drawProportionalRills = useProportional,
                )
            }
            return
        }

        // True 3D hardware-accelerated Camera perspective 180-degree coin flip (3.0s fluid choreography):
        // Swaps BOTH the label (Side A <-> Side B) AND the vinyl track-ring count (e.g. 3 rings -> 4 rings) right at 90°!
        val flip = computeFlipPose(p)
        val displaySideB = if (flip.showingNewSide) playing.isSideB else !playing.isSideB
        val displayTrackCount = if (flip.showingNewSide) playing.sideTrackCount else table.flipFromSideTrackCount
        val flipSpriteName = if (isSingle) "record-single.webp" else HopSprites.lpSpriteForTrackCount(displayTrackCount)
        val discBmp = scene.art.sprite(flipSpriteName) ?: scene.art.sprite("record-lp.webp")

        // Feathered perspective shadow on the black rubber platter mat strictly concentric under the spindle!
        if (flip.liftNorm > 0.01f) {
            val shadowR = discRadius * (0.98f + flip.liftNorm * 0.04f)
            val shadowSquash = SQUASH_Y * (0.35f + 0.65f * flip.absCosPitch)
            withTransform({
                translate(centerPx.x, centerPx.y + flip.liftNorm * 6f * scale)
                scale(scaleX = flip.zoom, scaleY = shadowSquash, pivot = Offset.Zero)
            }) {
                drawCircle(
                    Brush.radialGradient(
                        0.00f to Color.Black.copy(alpha = 0.42f * flip.liftNorm),
                        0.68f to Color.Black.copy(alpha = 0.22f * flip.liftNorm),
                        1.00f to Color.Transparent,
                        center = Offset.Zero,
                        radius = shadowR,
                    ),
                    radius = shadowR,
                    center = Offset.Zero,
                )
            }
        }

        // Phase 1 (lift straight up off spindle) & Phase 3 (drop straight down onto spindle):
        // Keep 100% exact unwarped orthographic platter ellipse (scaleX = 1.0, scaleY = SQUASH_Y, cx = centerPx.x)
        // so the disc lifts straight up and drops straight down onto the stainless-steel spindle with ZERO keystone warp,
        // ZERO platter misalignment, and ZERO visual snap when seating onto the platter!
        if (flip.airArc <= 0.001f) {
            val liftPx = flip.liftNorm * 104f * scale
            withTransform({
                translate(centerPx.x, centerPx.y - liftPx)
                scale(scaleX = 1f, scaleY = SQUASH_Y, pivot = Offset.Zero)
            }) {
                drawRecordDiscFace(
                    scene = scene,
                    playing = playing,
                    discBmp = discBmp,
                    verifiedLabel = verifiedLabel,
                    discRadius = discRadius,
                    labelRadius = labelRadius,
                    scale = scale,
                    displaySideB = displaySideB,
                    labelAngleDeg = 0f,
                    isBakedRingSprite = !isSingle && displayTrackCount >= 3,
                )
            }
            return
        }

        // Phase 2 (0.18..0.82): Fluid 180-degree coin flip in mid-air with gentle telephoto 3D perspective
        // that smoothly attenuates to zero distortion at both t=0 (lift end) and t=1 (drop start) for seamless alignment!
        val cx = centerPx.x + flip.faceOpen * 88f * scale
        val cy = centerPx.y - flip.liftNorm * 104f * scale + flip.faceOpen * 54f * scale

        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                // Smoothly blend camera distance from near-orthographic (-180f) at phase boundaries to gentle telephoto
                // 3D depth (-52f) in mid-flip so the record NEVER warps or overhangs the platter on lift or drop!
                val camZ = -180f + 128f * flip.airArc
                // Wrap pitch past 90° into symmetric [-90°..+90°] so Side B drops with identical positive perspective!
                val equivPitch = if (flip.showingNewSide) flip.pitchDeg - 180f else flip.pitchDeg
                flipCamera.save()
                flipCamera.setLocation(0f, 0f, camZ)
                flipCamera.rotateX(equivPitch)
                flipCamera.getMatrix(flipMatrix)
                flipCamera.restore()
                flipMatrix.postTranslate(cx, cy)

                // Crisp glossy 3D vinyl rim edge thickness right at the 90-degree edge-on crossing.
                if (flip.edgeReveal > 0.02f) {
                    val edgeW = discRadius * 2f * flip.zoom * 0.98f
                    val edgeH = (4.5f + 10f * flip.edgeReveal) * scale
                    drawOval(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF09090B), Color(0xFF424752), Color(0xFF0E0F12), Color(0xFF68707E), Color(0xFF09090B)),
                            startX = cx - edgeW * 0.5f,
                            endX = cx + edgeW * 0.5f,
                        ),
                        topLeft = Offset(cx - edgeW * 0.5f, cy - edgeH * 0.5f),
                        size = Size(edgeW, edgeH),
                    )
                }

                concat(flipMatrix)
                withTransform({
                    scale(scaleX = flip.zoom, scaleY = flip.zoom, pivot = Offset.Zero)
                }) {
                    drawRecordDiscFace(
                        scene = scene,
                        playing = playing,
                        discBmp = discBmp,
                        verifiedLabel = verifiedLabel,
                        discRadius = discRadius,
                        labelRadius = labelRadius,
                        scale = scale,
                        displaySideB = displaySideB,
                        labelAngleDeg = 0f,
                        isBakedRingSprite = !isSingle && displayTrackCount >= 3,
                    )
                    // Subtle grazing Fresnel & studio sheen over the real glossy multi-ring vinyl during 3D turn!
                    with(HopVinylShader) {
                        drawVinylMaterialLighting(
                            discRadius = discRadius,
                            labelRadius = labelRadius,
                            pitchDeg = flip.pitchDeg,
                            backFlipY = 1f,
                            glossStrength = 0.28f * flip.airArc,
                            scale = scale,
                        )
                    }
                }
            }
        }
    }

    private fun DrawScope.drawRecordDiscFace(
        scene: HopScene,
        playing: HopNowPlaying,
        discBmp: ImageBitmap?,
        verifiedLabel: ImageBitmap?,
        discRadius: Float,
        labelRadius: Float,
        scale: Float,
        displaySideB: Boolean,
        labelAngleDeg: Float = 0f,
        isBakedRingSprite: Boolean = false,
        drawProportionalRills: Boolean = false,
    ) {
        if (discBmp != null) {
            val r = discRadius.roundToInt()
            if (isBakedRingSprite) {
                // Keep photorealistic studio-lit grooves & reflections stationary in the room (never spin baked glare!).
                drawImage(
                    discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height),
                    IntOffset(-r, -r), IntSize(r * 2, r * 2),
                )
            } else {
                withTransform({ rotate(degrees = labelAngleDeg, pivot = Offset.Zero) }) {
                    drawImage(
                        discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height),
                        IntOffset(-r, -r), IntSize(r * 2, r * 2),
                    )
                }
            }
        }
        val band = scene.table.grooveBand
        val ratio = discRadius / scene.table.shape.radius
        if (drawProportionalRills) {
            // Crisp recessed dark-lacquer duration-proportional separator rings matching photographed studio rills!
            for (divR in band.dividers) {
                val rPx = divR * ratio
                drawCircle(Color(0xFF0A0908).copy(alpha = 0.80f), rPx, Offset.Zero, style = Stroke(8.5f * scale))
                drawCircle(Color.White.copy(alpha = 0.22f), rPx + 4.4f * scale, Offset.Zero, style = Stroke(1.3f * scale))
                drawCircle(Color.White.copy(alpha = 0.16f), rPx - 4.4f * scale, Offset.Zero, style = Stroke(1.1f * scale))
            }
        } else if (!isBakedRingSprite) {
            for (divR in band.dividers) {
                drawCircle(Color.White.copy(alpha = 0.14f), divR * ratio, Offset.Zero, style = Stroke(3.2f * scale))
            }
        }
        withTransform({ rotate(degrees = labelAngleDeg, pivot = Offset.Zero) }) {
            drawCenterLabel(scene, playing, verifiedLabel, labelRadius, scale * 2.8f, displaySideB)
        }
    }

    private data class FlipPose(
        val liftNorm: Float,
        val pitchDeg: Float,
        val absCosPitch: Float,
        val faceOpen: Float,
        val zoom: Float,
        val airArc: Float,
        val edgeReveal: Float,
        val showingNewSide: Boolean,
    )

    /**
     * Fluid 2.0-second 3-phase 180-degree coin-flip choreography (quintic smootherstep for buttery acceleration):
     * Seated low-angle plane sits at `SEATED_PITCH_DEG = acos(SQUASH_Y) ≈ 61.83°`.
     * 1) `0.00..0.18`: Lift straight up off the spindle pin (unwarped exact platter ellipse, `zoom = 1.0`);
     * 2) `0.18..0.82`: Single smooth 180° X-axis coin flip (`pitchDeg: 61.83° -> 241.83°`, wrapped symmetrically
     *    past `90°` to `-90° -> +61.83°` so Side B levels back to the EXACT unwarped platter ellipse at `t = 1`!);
     * 3) `0.82..1.00`: Cushioned straight drop down onto the stainless-steel center spindle (`0.00px` alignment error!).
     */
    private fun computeFlipPose(p: Float): FlipPose {
        val seatedPitch = Math.toDegrees(kotlin.math.acos(SQUASH_Y.toDouble())).toFloat()
        if (p >= 1f) return FlipPose(0f, seatedPitch, SQUASH_Y, 0f, 1f, 0f, 0f, showingNewSide = true)
        fun smoother(x: Float): Float {
            val c = x.coerceIn(0f, 1f)
            return c * c * c * (c * (c * 6f - 15f) + 10f)
        }
        return when {
            p < 0.18f -> FlipPose(
                liftNorm = smoother(p / 0.18f),
                pitchDeg = seatedPitch,
                absCosPitch = SQUASH_Y,
                faceOpen = 0f,
                zoom = 1f,
                airArc = 0f,
                edgeReveal = 0f,
                showingNewSide = false,
            )
            p < 0.82f -> {
                val t = smoother((p - 0.18f) / 0.64f)
                val pitch = seatedPitch + t * 180f
                val cosP = kotlin.math.cos(Math.toRadians(pitch.toDouble())).toFloat()
                val absCos = kotlin.math.abs(cosP)
                val arc = kotlin.math.sin(t * Math.PI).toFloat()
                val edge = ((0.16f - absCos) / 0.16f).coerceIn(0f, 1f)
                // Scale smoothly from 1.00 (at t=0 & t=1, exact platter width!) to 0.68 at full face-on 180° peak!
                val faceOpen = ((absCos - SQUASH_Y) / (1f - SQUASH_Y)).coerceIn(0f, 1f)
                FlipPose(
                    liftNorm = 1f + 0.12f * arc,
                    pitchDeg = pitch,
                    absCosPitch = absCos,
                    faceOpen = faceOpen,
                    zoom = 1f - 0.32f * faceOpen,
                    airArc = arc,
                    edgeReveal = edge,
                    showingNewSide = pitch >= 90f,
                )
            }
            else -> FlipPose(
                liftNorm = 1f - smoother((p - 0.82f) / 0.18f),
                pitchDeg = seatedPitch + 180f,
                absCosPitch = SQUASH_Y,
                faceOpen = 0f,
                zoom = 1f,
                airArc = 0f,
                edgeReveal = 0f,
                showingNewSide = true,
            )
        }
    }

    private fun DrawScope.drawCenterLabel(
        scene: HopScene,
        playing: HopNowPlaying,
        verifiedLabel: ImageBitmap?,
        labelRadius: Float,
        unitScale: Float,
        displaySideB: Boolean,
    ) {
        if (verifiedLabel != null) {
            val clip = Path().apply { addOval(Rect(-labelRadius, -labelRadius, labelRadius, labelRadius)) }
            clipPath(clip) {
                val lr = labelRadius.roundToInt()
                drawImage(
                    verifiedLabel, IntOffset.Zero, IntSize(verifiedLabel.width, verifiedLabel.height),
                    IntOffset(-lr, -lr), IntSize(lr * 2, lr * 2),
                )
            }
            return
        }
        val paper = Color(0xFF000000 or scene.layout.manifest.labelColours[playing.labelColour])
        drawCircle(paper, labelRadius, Offset.Zero)
        val ink = if (paper.red * 0.3f + paper.green * 0.59f + paper.blue * 0.11f > 0.55f) Color(0xFF1B1713) else Color(0xFFF4EBD6)
        drawCircle(ink.copy(alpha = 0.45f), labelRadius * 0.92f, Offset.Zero, style = Stroke(0.9f * unitScale))
        drawLabelText(scene, scene.words.brand, Offset(0f, -labelRadius * 0.54f), labelRadius * 0.135f, ink, labelRadius * 1.62f, italic = true)
        drawLabelText(
            scene,
            if (displaySideB) "SIDE B" else "SIDE A",
            Offset(labelRadius * 0.56f, 0f),
            labelRadius * 0.095f,
            ink.copy(alpha = 0.85f),
            labelRadius * 0.58f,
            italic = false,
        )
        val title = playing.info?.title ?: playing.track.title
        drawLabelText(scene, title, Offset(0f, labelRadius * 0.46f), labelRadius * 0.115f, ink, labelRadius * 1.64f, italic = false)
    }

    /**
     * Rotates the rigid tonearm strictly around its mechanical gimbal pivot using exact perspective inverse kinematics
     * so the physical diamond stylus tip (`44, 342` in `arm.webp`) lands sub-pixel accurately on `table.armRadius`
     * for REST, 12-inch LP lead-in -> run-out, and 7-inch 45 RPM single lead-in -> run-out (never crossing the label!).
     */
    private fun DrawScope.drawPivotedTonearm(scene: HopScene, pivotPx: Offset, armScale: Float) {
        val armBmp = scene.art.sprite("low-angle/arm.webp") ?: return
        val table = scene.table
        val swingDeg = solveStylusAngle(
            targetDeckUnits = table.armRadius,
            isSingle = table.format == HopFormat.SINGLE,
            lpRadiusUnits = table.manifestLpRadius(),
            singleRadiusUnits = table.manifestSingleRadius(),
            armW = armBmp.width.toFloat(),
            armH = armBmp.height.toFloat(),
        )
        val liftPx = -table.lift * 16f * armScale
        val w = armBmp.width * armScale
        val h = armBmp.height * armScale
        val anchorX = w * ARM_PIVOT_NORM_X
        val anchorY = h * ARM_PIVOT_NORM_Y
        val topLeft = Offset(pivotPx.x - anchorX, pivotPx.y - anchorY + liftPx)
        val shadowOffset = (8f + table.lift * 18f) * armScale
        withTransform({ rotate(swingDeg, pivotPx) }) {
            drawImage(
                armBmp, IntOffset.Zero, IntSize(armBmp.width, armBmp.height),
                IntOffset((topLeft.x - 3f * armScale).roundToInt(), (topLeft.y + shadowOffset).roundToInt()),
                IntSize(w.roundToInt(), h.roundToInt()),
                alpha = if (table.lift < 0.2f) 0.44f else 0.28f,
                colorFilter = ColorFilter.tint(Color.Black),
            )
            drawImage(
                armBmp, IntOffset.Zero, IntSize(armBmp.width, armBmp.height),
                IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                IntSize(w.roundToInt(), h.roundToInt()),
            )
        }
    }

    private fun HopTurntable.manifestLpRadius(): Float = 158f
    private fun HopTurntable.manifestSingleRadius(): Float = 92f

    /**
     * Exact monotonic binary-search inverse kinematics in projected elliptical record-plane space:
     * maps any `targetDeckUnits` (199 rest .. 152 LP lead-in .. 63 LP run-out, or 87 .. 54.5 for 7-inch singles)
     * to the exact rigid rotation angle where `arm.webp`'s diamond stylus tip touches that groove radius!
     */
    internal fun solveStylusAngle(
        targetDeckUnits: Float,
        isSingle: Boolean,
        lpRadiusUnits: Float = 158f,
        singleRadiusUnits: Float = 92f,
        armW: Float = 546f,
        armH: Float = 343f,
    ): Float {
        // When parked on rest (r >= 186 units), swing cleanly clear off the platter onto the silver deck (-42 deg).
        if (targetDeckUnits >= 186f) return -42f
        val chOx = SPINDLE_REF_X - CHASSIS_SPINDLE_X * CHASSIS_SX
        val chOy = SPINDLE_REF_Y - CHASSIS_SPINDLE_Y * CHASSIS_SY
        val pivotX = chOx + CHASSIS_GIMBAL_X * CHASSIS_SX + GIMBAL_SHIFT_X + 10f
        val pivotY = chOy + CHASSIS_GIMBAL_Y * CHASSIS_SY + GIMBAL_SHIFT_Y - 14f
        val recCx = SPINDLE_REF_X
        val recCy = SPINDLE_REF_Y + REC_OFFSET_Y
        val discRx = if (isSingle) SINGLE_DISC_RX else LP_DISC_RX
        val discRy = discRx * SQUASH_Y
        val discUnits = if (isSingle) singleRadiusUnits else lpRadiusUnits
        val targetNorm = targetDeckUnits / discUnits

        val armS = CHASSIS_SX * ARM_SCALE_MUL
        val vx = (ARM_STYLUS_NORM_X - ARM_PIVOT_NORM_X) * armW * armS
        val vy = (ARM_STYLUS_NORM_Y - ARM_PIVOT_NORM_Y) * armH * armS
        val len = kotlin.math.hypot(vx.toDouble(), vy.toDouble())
        val baseRad = kotlin.math.atan2(vy.toDouble(), vx.toDouble())

        // Across rot in [-42 deg .. +10 deg], stylus moves strictly inward (radius decreases monotonically).
        var lo = -42.0
        var hi = 10.0
        repeat(14) {
            val mid = (lo + hi) * 0.5
            val rad = baseRad + Math.toRadians(mid)
            val sx = pivotX + len * kotlin.math.cos(rad)
            val sy = pivotY + len * kotlin.math.sin(rad)
            val rNorm = kotlin.math.hypot((sx - recCx) / discRx, (sy - recCy) / discRy)
            if (rNorm > targetNorm) lo = mid else hi = mid
        }
        return ((lo + hi) * 0.5).toFloat()
    }

    private const val ARM_PIVOT_NORM_X = 0.885f
    private const val ARM_PIVOT_NORM_Y = 0.165f
    private const val ARM_STYLUS_NORM_X = 0.0806f
    private const val ARM_STYLUS_NORM_Y = 0.9971f

    private fun DrawScope.drawLabelText(
        scene: HopScene,
        text: String,
        center: Offset,
        sizePx: Float,
        color: Color,
        widthPx: Float,
        italic: Boolean,
    ) {
        if (text.isBlank()) return
        val style = TextStyle(
            color = color, fontSize = sizePx.toSp(), fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, fontFamily = FontFamily.Serif,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        )
        val w = widthPx.roundToInt().coerceAtLeast(1)
        val m = scene.text.measure(text, style, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(minWidth = w, maxWidth = w))
        drawText(m, topLeft = Offset(center.x - w / 2f, center.y - m.size.height / 2f))
    }

    private fun coverFit(canvas: Size): Triple<Float, Float, Float> {
        val s = maxOf(canvas.width / REF_W, canvas.height / REF_H)
        return Triple(s, (canvas.width - REF_W * s) / 2f, (canvas.height - REF_H * s) / 2f)
    }
}
