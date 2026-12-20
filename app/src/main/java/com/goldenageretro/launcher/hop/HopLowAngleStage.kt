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
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Photorealistic low-angle macro close-up turntable renderer optimized for the AYN Thor bottom display
 * and framed to keep the full width of the deck, including the arm rest, on both screens.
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
    const val REF_W = 1464f
    const val REF_H = 1080f
    private const val CHASSIS_SPINDLE_X = 322.6f
    private const val CHASSIS_SPINDLE_Y = 158.7f
    private const val CHASSIS_GIMBAL_X = 606.1f
    private const val CHASSIS_GIMBAL_Y = 84.7f
    // Both the unlit metal switch baked into the deck and its live blue lens move together.
    internal const val SWITCH_STRIP_SHIFT = 38f
    private const val CHASSIS_KNOB_X = 613.0f + SWITCH_STRIP_SHIFT
    private const val CHASSIS_KNOB_Y = 246.5f
    private const val CHASSIS_SX = 2.76f
    private const val CHASSIS_SY = 3.45f
    private const val LENS_SX = CHASSIS_SX * 0.66f
    private const val LENS_SY = CHASSIS_SY * 0.635f
    private const val GIMBAL_SCALE_MUL = 0.47f
    private const val ARM_SCALE_MUL = 0.565f
    // The arm sprite already contains perspective. Beyond the LP edge, ease out the groove
    // projection so the cartridge hangs vertically instead of shearing toward the spindle.
    internal fun restBlend(radius: Float): Float {
        val t = ((radius - 158f) / (199f - 158f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // Calibrated from the 67 x 38 front edge and the 22 x 40 cartridge side in arm.webp.
    internal fun armDepth(blend: Float) = 0.75f + 0.25f * blend
    internal fun armWidthScale(blend: Float) = 1f - 0.28f * blend
    internal fun armHeightScale(blend: Float) = 1f - 0.068f * blend
    // The parked needle hangs over the plinth, past the platter skirt and above the power switch.
    internal const val DOCK_X = 368f
    internal const val DOCK_Y = -195f
    // Clockwise yaw in the close-up. Keep the cartridge sides vertical and the tip fixed.
    internal val headSlope = kotlin.math.tan(Math.toRadians(7.0)).toFloat()
    private const val SPINDLE_REF_X = 354f
    private const val SPINDLE_REF_Y = 484f
    private const val REC_OFFSET_Y = -18f

    // chassis.webp defines the socket. The mounting flange is centred at (133.5, 166)
    // in the 267 x 223 gimbal sprite, below the bearing where the tube attaches.
    private const val SOCKET_X = SPINDLE_REF_X + (CHASSIS_GIMBAL_X - CHASSIS_SPINDLE_X) * CHASSIS_SX
    private const val SOCKET_Y = SPINDLE_REF_Y + (CHASSIS_GIMBAL_Y - CHASSIS_SPINDLE_Y) * CHASSIS_SY
    internal const val PIVOT_X = SOCKET_X + 10f
    internal const val PIVOT_Y = SOCKET_Y - 58f

    internal fun gimbalBounds(width: Int, height: Int, s: Float, ox: Float, oy: Float): androidx.compose.ui.unit.IntRect {
        val scale = CHASSIS_SX * GIMBAL_SCALE_MUL * s
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val x = (ox + SOCKET_X * s - w * 0.5f).roundToInt()
        val y = (oy + SOCKET_Y * s - h * (166f / 223f)).roundToInt()
        return androidx.compose.ui.unit.IntRect(x, y, x + w, y + h)
    }

    private fun DrawScope.drawGimbal(bmp: ImageBitmap?, s: Float, ox: Float, oy: Float) {
        if (bmp == null) return
        val bounds = gimbalBounds(bmp.width, bmp.height, s, ox, oy)
        drawImage(bmp, IntOffset.Zero, IntSize(bmp.width, bmp.height), bounds.topLeft, bounds.size)
    }
    private const val LP_DISC_RX = 755f
    private const val DISC_FIT = 0.992f
    private const val LP_DISC_RY = 371f
    private const val SINGLE_DISC_RX = 446f
    private const val SQUASH_Y = LP_DISC_RY / LP_DISC_RX
    // INV-HOP-VINYL-011: Exact 3D projective homography constants fitted to `low-angle/platter.webp` rubber-mat rim
    // (360° < 1px error, locking the vinyl disc dead-flat onto the turntable platter while keeping the spindle dead-center).
    internal const val LP_PERSP_K = 0.151368f
    internal const val LP_PERSP_A = 362.45f
    internal const val LP_PERSP_W_MID = 747.0f

    /** Projects normalized disc coordinate `(u, v)` (`u^2 + v^2 <= 1`) into platter reference offsets `(dx, dy)`. */
    internal fun projectPlatterPoint(u: Float, v: Float): Pair<Float, Float> {
        val point = projectDiscPoint(u, v, Offset.Zero)
        return point.x to point.y
    }

    private fun easeSlide(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    internal fun slideContact(arrival: Float): Float = easeSlide((arrival - 0.94f) / 0.06f)

    // Every sliding LP uses the pressed surface, even when its track breaks are drawn
    // separately. Adding a second highlight here causes a flash just before it seats.
    internal fun needsExtraGloss(single: Boolean, sliding: Boolean, hasRingArt: Boolean): Boolean =
        single || (!sliding && !hasRingArt)

    // The centre clears the spindle before moving sideways. Unload follows the same path in reverse.
    internal fun slidePosition(arrival: Float): Offset = Offset(
        -1120f * easeSlide((0.72f - arrival) / 0.72f),
        -108f * easeSlide((1f - arrival) / 0.28f),
    )

    // Work in the same perspective as the seated record. Once the leading edge has passed
    // the spindle, lower the bearing side slightly while the centre hole is still lifted.
    // The projected rise foreshortens the disc by cos(tilt), and vanishes as it settles.
    internal fun projectDiscPoint(u: Float, v: Float, slide: Offset): Offset {
        val denominator = 1f - LP_PERSP_K * v
        val rise = -slide.y * 0.97f * easeSlide(1f + slide.x / 245f)
        val sineSquared = rise * rise / (LP_PERSP_W_MID * LP_PERSP_W_MID * (1f - SQUASH_Y * SQUASH_Y))
        val projectedWidth = LP_PERSP_W_MID * kotlin.math.sqrt(1f - sineSquared)
        return Offset(
            slide.x + projectedWidth * u / denominator,
            slide.y + (LP_PERSP_A * v + rise * u) / denominator,
        )
    }
    private val StrobeBlue = Color(0xFF2F7BFF)
    private val StrobeBlueCore = Color(0xFFA8D8FF)
    private val flipCamera = Camera()
    private val flipMatrix = Matrix()
    private val platterPerspMatrix = Matrix()
    private val platterSrcPts = FloatArray(8)
    private val platterDstPts = FloatArray(8)
    private val spindleHolePath = Path()
    private val VinylArcAngles = floatArrayOf(12f, 68f, 134f, 198f, 252f, 310f)
    private val VinylArcRadii = floatArrayOf(0.14f, 0.31f, 0.48f, 0.64f, 0.79f, 0.91f)
    private val VinylArcSweeps = floatArrayOf(42f, 54f, 38f, 48f, 58f, 36f)
    private val VinylSpeckAngles = floatArrayOf(18f, 64f, 112f, 159f, 214f, 267f, 308f, 344f)
    private val VinylSpeckRadii = floatArrayOf(0.22f, 0.74f, 0.44f, 0.87f, 0.35f, 0.62f, 0.81f, 0.53f)
    private val VinylSpeckSizes = floatArrayOf(1.5f, 1.8f, 1.3f, 2.0f, 1.4f, 1.7f, 1.5f, 1.9f)

    // Bounded 1-slot static caches (`HOP-PERF-003/004`): pre-bake static backdrop (Layers 1-4) & circular center label
    // so live Close-Up vinyl frames cut full-screen alpha overdraw from 7x to ~2.5x and run ZERO TextMeasurer calls!
    private var cachedBackdropKey: String? = null
    private var cachedBackdropBmp: ImageBitmap? = null
    private var cachedSeatedKey: String? = null
    private var cachedSeatedBmp: ImageBitmap? = null
    private var cachedLabelKey: String? = null
    private var cachedLabelBmp: ImageBitmap? = null
    private const val LABEL_CACHE_PX = 512

    fun clearCaches() {
        cachedBackdropKey = null
        cachedBackdropBmp = null
        cachedSeatedKey = null
        cachedSeatedBmp = null
        cachedLabelKey = null
        cachedLabelBmp = null
    }

    /**
     * Hit-test interactive zones in normalized reference coordinates.
     * Note: the side cobalt-blue strobe turret is purely a timing strobe light — tapping it never starts or stops
     * playback; only tapping the tonearm gimbal assembly lifts/lowers the cue lever.
     */
    fun hitControl(canvasSize: Size, pos: Offset, needleCamera: Boolean = false): HopControl? {
        if (needleCamera) return null
        val (s, ox, oy) = coverFit(canvasSize)
        val rx = (pos.x - ox) / s
        val ry = (pos.y - oy) / s
        return when {
            kotlin.math.hypot(rx - PIVOT_X, ry - PIVOT_Y) < 155f -> HopControl.CUE
            else -> null
        }
    }

    fun DrawScope.draw(scene: HopScene, dustCoverClosed: Boolean) {
        val (s, ox, oy) = coverFit(size)
        val chOx = SPINDLE_REF_X - CHASSIS_SPINDLE_X * CHASSIS_SX
        val chOy = SPINDLE_REF_Y - CHASSIS_SPINDLE_Y * CHASSIS_SY
        val spindleX = SPINDLE_REF_X
        val spindleY = SPINDLE_REF_Y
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

        val recCx = spindleX
        val recCy = spindleY + REC_OFFSET_Y
        val plS = CHASSIS_SX * 1.045f
        val table = scene.table
        val playing = table.record
        val isSingle = table.format == HopFormat.SINGLE
        val band = table.grooveBand
        val useProportional = !isSingle && band.hasProportionalBands
        val spindlePx = Offset(ox + recCx * s, oy + recCy * s)

        if (table.needleCamera && playing != null && table.arrival >= 1f && table.flipProgress >= 1f &&
            table.armMode in listOf(ArmMode.DOWN, ArmMode.LANDING, ArmMode.CUED, ArmMode.RUNOUT) &&
            table.shape.covers(table.armRadius) && drawNeedleCamera(scene, playing)
        ) return

        // Seated static-plate fast path (`HOP-PERF-002` / `HOP-PERF-005`): applies to EVERY seated 12-inch LP
        // (including 1- and 2-track singles/EPs!) so Mali-G57 & Adreno render seated Close-Up in 1 opaque blit!
        if (!isSingle && playing != null && table.arrival >= 1f && table.flipProgress >= 1f) {
            if (drawSeatedFastPath(scene, playing, dustCoverClosed, useProportional, s, ox, oy, chOx, chOy, recCx, recCy, plS, knobX, knobY, spindlePx)) {
                return
            }
        }

        // Fallback / dynamic animation path (empty platter, 7-inch single, album flip, or sleeve load/unload):
        val backdrop = getOrBakeBackdrop(
            w = size.width.roundToInt(),
            h = size.height.roundToInt(),
            density = Density(density, fontScale),
            layoutDirection = layoutDirection,
            art = scene.art,
            dustCoverClosed = dustCoverClosed,
            s = s,
            ox = ox,
            oy = oy,
            chOx = chOx,
            chOy = chOy,
            recCx = recCx,
            recCy = recCy,
            plS = plS,
        )
        if (backdrop != null) {
            drawImage(backdrop, topLeft = Offset.Zero)
        } else {
            drawStaticBackdropLayers(scene.art, dustCoverClosed, s, ox, oy, chOx, chOy, recCx, recCy, plS)
        }

        // 5. Focused 4-row cobalt-blue stroboscopic reflection centered squarely on the curved black ribbed platter skirt
        //    directly opposite the blue-lit power knob (+6.4% & +3.3% CCW, bold 0% locked, -3.3% CW opposite!).
        drawCobaltSkirtStrobe(
            scene = scene,
            skirtCenter = Offset(ox + recCx * s, oy + (recCy + 136f) * s),
            rx = 772f * s,
            ry = 368f * s,
            scale = s,
        )

        // 6. Spindle & 45 adapter occlusion: when the vinyl is lifted mid-flip (0.08..0.92) or sliding on/off
        //    during Load/Unload (`arrival < 0.94`), the bare steel spindle stays visible on the rubber mat UNDER it!
        val recordLiftedOffSpindle = table.flipProgress in 0.08f..0.92f || table.arrival < 0.94f || table.record == null
        if (recordLiftedOffSpindle) {
            if (table.format == HopFormat.SINGLE) {
                drawSprite("low-angle/adapter45.webp", recCx, recCy, plS * 0.72f, anchorY = 0.55f)
            }
            drawSprite("low-angle/spindle.webp", recCx, recCy, plS * 0.68f, anchorY = 0.84f)
        }

        // 7. Physically correct rotation & 3-phase Album Flip animation: rotate in local plane -> project to platter ellipse!
        drawProjectedRecord(scene, spindlePx, s)

        // 8. Subtle studio contact vignette under the tonearm (only when a record is actually seated on the platter!).
        val seatedBlend = if (table.record == null) 0f else
            slideContact(table.arrival) * (1f - computeFlipPose(table.flipProgress).liftNorm).coerceIn(0f, 1f)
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

        drawGimbal(scene.art.sprite("low-angle/gimbal.webp"), s, ox, oy)

        // 11. Rigid S-shaped chrome tonearm pivoted cleanly inside gimbal yoke + wet-mirror shadow on glossy vinyl.
        drawPivotedTonearm(scene, Offset(ox + PIVOT_X * s, oy + PIVOT_Y * s), CHASSIS_SX * ARM_SCALE_MUL * s)

        // 11. Subtle illuminated cobalt-blue indicator ring on the bottom-right chrome knob when motor runs.
        if (table.motor) {
            drawSprite("low-angle/power-on.webp", knobX, knobY, LENS_SX, LENS_SY)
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

    private fun DrawScope.drawSeatedFastPath(
        scene: HopScene,
        playing: HopNowPlaying,
        dustCoverClosed: Boolean,
        useProportional: Boolean,
        s: Float,
        ox: Float,
        oy: Float,
        chOx: Float,
        chOy: Float,
        recCx: Float,
        recCy: Float,
        plS: Float,
        knobX: Float,
        knobY: Float,
        spindlePx: Offset,
    ): Boolean {
        val table = scene.table
        val spriteName = when {
            useProportional -> "vinyl-gloss-blank.webp"
            table.grooveBand.usesBakedRings -> HopSprites.lpSpriteForTrackCount(playing.sideTrackCount)
            else -> "vinyl-gloss-blank.webp"
        }
        val discRadius = LP_DISC_RX * s
        val labelRadius = discRadius * (table.shape.labelRadius / table.shape.radius)
        val seatedBmp = getOrBakeSeatedPlate(
            w = size.width.roundToInt(),
            h = size.height.roundToInt(),
            density = Density(density, fontScale),
            layoutDirection = layoutDirection,
            scene = scene,
            dustCoverClosed = dustCoverClosed,
            spriteName = spriteName,
            useProportional = useProportional,
            s = s,
            ox = ox,
            oy = oy,
            chOx = chOx,
            chOy = chOy,
            recCx = recCx,
            recCy = recCy,
            plS = plS,
            spindlePx = spindlePx,
            discRadius = discRadius,
        ) ?: return false
        drawImage(seatedBmp, topLeft = Offset.Zero)
        drawCobaltSkirtStrobe(
            scene = scene,
            skirtCenter = Offset(ox + recCx * s, oy + (recCy + 136f) * s),
            rx = 772f * s,
            ry = 368f * s,
            scale = s,
        )
        val angle = table.platterDegrees(scene.state, scene.nowNanos)
        val verifiedLabel = if (playing.info?.isVerifiedVinylLabel == true) playing.info.labelArt else null
        val tier = table.performanceGovernor.activeProfile.reflectionTier
        withPlatterPerspective(spindlePx, discRadius, s) {
            if (tier != HopReflectionTier.LOW) {
                drawRotatingVinylSurfaceCues(
                    center = Offset.Zero,
                    discRadius = discRadius,
                    labelRadius = labelRadius,
                    angleDeg = angle,
                    strokeScale = s,
                    includeSpecks = tier == HopReflectionTier.FULL,
                    surfaceDetail = HopVinylSurface.detail(scene.state.rate),
                )
            }
            withTransform({ rotate(degrees = angle, pivot = Offset.Zero) }) {
                drawCenterLabel(scene, playing, verifiedLabel, labelRadius, s * 2.8f, playing.isSideB)
            }
            drawCircle(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f), Color.Transparent),
                    start = Offset(-labelRadius, -labelRadius * 0.7f),
                    end = Offset(labelRadius * 0.9f, labelRadius * 0.9f),
                ),
                radius = labelRadius,
                center = Offset.Zero,
            )
        }
        scene.art.sprite("low-angle/spindle.webp")?.let { bmp ->
            val bw = bmp.width * plS * 0.68f * s
            val bh = bmp.height * plS * 0.68f * s
            drawImage(
                bmp, IntOffset.Zero, IntSize(bmp.width, bmp.height),
                IntOffset((ox + recCx * s - bw * 0.5f).roundToInt(), (oy + recCy * s - bh * 0.84f).roundToInt()),
                IntSize(bw.roundToInt().coerceAtLeast(1), bh.roundToInt().coerceAtLeast(1)),
            )
        }
        drawPivotedTonearm(scene, Offset(ox + PIVOT_X * s, oy + PIVOT_Y * s), CHASSIS_SX * ARM_SCALE_MUL * s)
        if (table.motor) {
            scene.art.sprite("low-angle/power-on.webp")?.let { bmp ->
                val bw = bmp.width * LENS_SX * s
                val bh = bmp.height * LENS_SY * s
                drawImage(
                    bmp, IntOffset.Zero, IntSize(bmp.width, bmp.height),
                    IntOffset((ox + knobX * s - bw * 0.5f).roundToInt(), (oy + knobY * s - bh * 0.5f).roundToInt()),
                    IntSize(bw.roundToInt().coerceAtLeast(1), bh.roundToInt().coerceAtLeast(1)),
                )
            }
        }
        if (dustCoverClosed) {
            drawRect(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.12f), Color.Transparent, Color.White.copy(alpha = 0.06f)),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                ),
            )
        }
        return true
    }

    private fun getOrBakeSeatedPlate(
        w: Int,
        h: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        scene: HopScene,
        dustCoverClosed: Boolean,
        spriteName: String,
        useProportional: Boolean,
        s: Float,
        ox: Float,
        oy: Float,
        chOx: Float,
        chOy: Float,
        recCx: Float,
        recCy: Float,
        plS: Float,
        spindlePx: Offset,
        discRadius: Float,
    ): ImageBitmap? {
        if (w <= 2 || h <= 2) return null
        val divHash = scene.table.grooveBand.dividers.hashCode()
        val key = "${w}x${h}_${dustCoverClosed}_${spriteName}_${useProportional}_${divHash}_${System.identityHashCode(scene.art)}"
        if (cachedSeatedKey == key && cachedSeatedBmp != null) return cachedSeatedBmp
        val bmp = ImageBitmap(w, h, ImageBitmapConfig.Argb8888)
        val discBmp = HopVinylSurface.pressed
        val gimbalBmp = scene.art.sprite("low-angle/gimbal.webp")
        CanvasDrawScope().draw(density, layoutDirection, Canvas(bmp), Size(w.toFloat(), h.toFloat())) {
            drawStaticBackdropLayers(scene.art, dustCoverClosed, s, ox, oy, chOx, chOy, recCx, recCy, plS)
            withPlatterPerspective(spindlePx, discRadius, s) {
                val r = discRadius.roundToInt()
                drawImage(
                    discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height),
                    IntOffset(-r, -r), IntSize(r * 2, r * 2),
                )
                drawTrackBreaks(scene.table.grooveBand, scene.table.shape, Offset.Zero, discRadius)
                // Grounded contact bevel sitting flush on the rubber platter mat (subtle dark mat contact + thin warm sheen).
                drawCircle(
                    Brush.linearGradient(
                        0.00f to Color.Transparent,
                        0.55f to Color.Black.copy(alpha = 0.06f),
                        1.00f to Color.Black.copy(alpha = 0.30f),
                        start = Offset(-discRadius * 0.7f, -discRadius * 0.2f),
                        end = Offset(discRadius * 0.92f, discRadius * 0.62f),
                    ),
                    radius = discRadius * 0.996f,
                    center = Offset.Zero,
                )
                drawCircle(
                    Color.Black.copy(alpha = 0.55f),
                    radius = discRadius * 0.998f,
                    center = Offset.Zero,
                    style = Stroke(width = 3.2f * s),
                )
                drawCircle(
                    Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.04f), Color.White.copy(alpha = 0.14f)),
                        start = Offset(-discRadius, discRadius * 0.4f),
                        end = Offset(discRadius, -discRadius * 0.4f),
                    ),
                    radius = discRadius * 0.992f,
                    center = Offset.Zero,
                    style = Stroke(width = 1.6f * s),
                )
            }
            drawGimbal(gimbalBmp, s, ox, oy)
        }
        cachedSeatedKey = key
        cachedSeatedBmp = bmp
        return bmp
    }

    private fun getOrBakeBackdrop(
        w: Int,
        h: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        art: HopArt,
        dustCoverClosed: Boolean,
        s: Float,
        ox: Float,
        oy: Float,
        chOx: Float,
        chOy: Float,
        recCx: Float,
        recCy: Float,
        plS: Float,
    ): ImageBitmap? {
        if (w <= 2 || h <= 2) return null
        val key = "${w}x${h}_${dustCoverClosed}_${System.identityHashCode(art)}"
        if (cachedBackdropKey == key && cachedBackdropBmp != null) return cachedBackdropBmp
        val bmp = ImageBitmap(w, h, ImageBitmapConfig.Argb8888)
        CanvasDrawScope().draw(density, layoutDirection, Canvas(bmp), Size(w.toFloat(), h.toFloat())) {
            drawStaticBackdropLayers(art, dustCoverClosed, s, ox, oy, chOx, chOy, recCx, recCy, plS)
        }
        cachedBackdropKey = key
        cachedBackdropBmp = bmp
        return bmp
    }

    private fun DrawScope.drawStaticBackdropLayers(
        art: HopArt,
        dustCoverClosed: Boolean,
        s: Float,
        ox: Float,
        oy: Float,
        chOx: Float,
        chOy: Float,
        recCx: Float,
        recCy: Float,
        plS: Float,
    ) {
        fun blit(name: String, refCx: Float, refCy: Float, sx: Float, sy: Float = sx, ax: Float = 0.5f, ay: Float = 0.5f, a: Float = 1f) {
            val bmp = art.sprite(name) ?: return
            val bw = bmp.width * sx * s
            val bh = bmp.height * sy * s
            val left = ox + refCx * s - bw * ax
            val top = oy + refCy * s - bh * ay
            drawImage(
                bmp, IntOffset.Zero, IntSize(bmp.width, bmp.height),
                IntOffset(left.roundToInt(), top.roundToInt()),
                IntSize(bw.roundToInt().coerceAtLeast(1), bh.roundToInt().coerceAtLeast(1)),
                alpha = a,
            )
        }
        drawRect(
            Brush.verticalGradient(
                0.00f to Color(0xFFECEFF2),
                0.08f to Color(0xFFD6DAE0),
                0.15f to Color(0xFF6E7278),
                0.28f to Color(0xFF3A3D42),
                1.00f to Color(0xFF282A2E),
            ),
        )
        blit(
            "low-angle/dustcover.webp",
            refCx = chOx + 388f * CHASSIS_SX,
            refCy = chOy + 20f * CHASSIS_SY,
            sx = CHASSIS_SX * 1.02f,
            sy = CHASSIS_SX * 0.96f,
            ax = 0.5f,
            ay = 0.86f,
            a = if (dustCoverClosed) 0.78f else 0.54f,
        )
        art.sprite("low-angle/chassis.webp")?.let { chassis ->
            drawChassis(chassis, Offset(ox + chOx * s, oy + chOy * s), s)
        }
        blit(
            "low-angle/platter.webp",
            refCx = recCx,
            refCy = recCy,
            sx = plS,
            sy = plS * 1.18f,
            ax = 279.3f / 558f,
            ay = 92.5f / 276f,
        )
    }

    // Bake a single continuous metal surface. Only stretch the empty metal around the pair
    // of switches. The platter well, gimbal, switch dimensions and outer edges stay fixed.
    private fun DrawScope.drawChassis(chassis: ImageBitmap, origin: Offset, scale: Float) {
        val cols = 48
        val rows = 42
        val points = FloatArray((cols + 1) * (rows + 1) * 2)
        var index = 0
        for (row in 0..rows) {
            val y = row * chassis.height.toFloat() / rows
            val vertical = minOf((y - 160f) / 48f, (304f - y) / 24f).coerceIn(0f, 1f)
            for (col in 0..cols) {
                val x = col * chassis.width.toFloat() / cols
                val horizontal = minOf((x - 490f) / 86f, (755f - x) / 62f).coerceIn(0f, 1f)
                val offset = SWITCH_STRIP_SHIFT * horizontal * vertical
                points[index++] = origin.x + (x + offset) * CHASSIS_SX * scale
                points[index++] = origin.y + y * CHASSIS_SY * scale
            }
        }
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawBitmapMesh(chassis.asAndroidBitmap(), cols, rows, points, 0, null, 0, Tube.paint)
        }
    }

    /**
     * Renders the iconic 4-row cobalt-blue stroboscopic light dots reflecting off the curved black ribbed platter
     * skirt directly opposite the illuminated power/strobe dial (`deg in 18..46` on the lower-right rim).
     * Zero-allocation math iterating strictly across the ~7 dots inside the illuminated `±16°` arc.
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
        val tier = table.performanceGovernor.activeProfile.reflectionTier
        val beamDeg = 32.0
        val beamRad = Math.toRadians(beamDeg)
        val beamPos = Offset(
            skirtCenter.x + kotlin.math.cos(beamRad).toFloat() * rx,
            skirtCenter.y + kotlin.math.sin(beamRad).toFloat() * ry,
        )
        drawCircle(
            Brush.radialGradient(
                listOf(StrobeBlueCore.copy(alpha = 0.46f), StrobeBlue.copy(alpha = 0.32f), Color.Transparent),
                center = beamPos,
                radius = 115f * scale,
            ),
            radius = 115f * scale,
            center = beamPos,
        )
        if (tier == HopReflectionTier.FULL) {
            drawCobaltStrobeRow(skirtCenter, rx, ry, -22f * scale, table.strobePhasePlus6, 4.0f * scale, beamDeg)
            drawCobaltStrobeRow(skirtCenter, rx, ry, -8f * scale, table.strobePhasePlus33, 4.6f * scale, beamDeg)
            drawCobaltStrobeRow(skirtCenter, rx, ry, 7f * scale, table.strobePhase, 7.2f * scale, beamDeg)
            drawCobaltStrobeRow(skirtCenter, rx, ry, 22f * scale, table.strobePhaseMinus33, 4.4f * scale, beamDeg)
        } else {
            drawCobaltStrobeRow(skirtCenter, rx, ry, -8f * scale, table.strobePhasePlus33, 4.6f * scale, beamDeg)
            drawCobaltStrobeRow(skirtCenter, rx, ry, 7f * scale, table.strobePhase, 7.2f * scale, beamDeg)
        }
    }

    private fun DrawScope.drawCobaltStrobeRow(
        skirtCenter: Offset,
        rx: Float,
        ry: Float,
        yOff: Float,
        phase: Double,
        dotR: Float,
        beamDeg: Double,
    ) {
        val step = 360.0 / StrobePhysics.MAIN_DOT_COUNT
        val iMin = ceil((beamDeg - 16.0) / step - phase).toInt()
        val iMax = floor((beamDeg + 16.0) / step - phase).toInt()
        for (i in iMin..iMax) {
            val deg = (i + phase) * step
            val delta = kotlin.math.abs(deg - beamDeg)
            val focus = (1.0 - delta / 16.0).coerceIn(0.0, 1.0).toFloat()
            val glow = focus * focus
            if (glow <= 0.05f) continue
            val rad = Math.toRadians(deg)
            val x = skirtCenter.x + kotlin.math.cos(rad).toFloat() * rx
            val y = skirtCenter.y + kotlin.math.sin(rad).toFloat() * ry + yOff
            drawCircle(StrobeBlue.copy(alpha = 0.16f * glow), dotR * 3.2f, Offset(x, y))
            drawCircle(StrobeBlue.copy(alpha = 0.60f * glow), dotR * 1.65f, Offset(x, y))
            drawCircle(
                color = if (glow > 0.55f) Color(0xFFE6F5FF).copy(alpha = glow) else StrobeBlue.copy(alpha = 0.85f * glow),
                radius = dotR,
                center = Offset(x, y),
            )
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
        val sliding = table.arrival < 1f && table.flipProgress >= 1f
        val extraGloss = needsExtraGloss(isSingle, sliding, table.grooveBand.usesBakedRings || table.grooveBand.hasProportionalBands)
        val shadowAlpha = when {
            extraGloss -> 0.58f
            sliding -> 0.30f
            else -> 0.34f
        }
        withPlatterPerspective(centerPx, discRadius, scale) {
            // Subtle directional shadow depth under the tonearm/headshell (never washes out the glossy grooves!).
            drawCircle(
                Brush.linearGradient(
                    0.00f to Color.Transparent,
                    0.55f to Color.Black.copy(alpha = 0.06f * a),
                    1.00f to Color.Black.copy(alpha = shadowAlpha * a),
                    start = Offset(-discRadius * 0.7f, -discRadius * 0.2f),
                    end = Offset(discRadius * 0.92f, discRadius * 0.62f),
                ),
                radius = discRadius * 0.994f,
                center = Offset.Zero,
            )
            if (extraGloss) {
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
            // Grounded vinyl rim edge resting flush on the rubber platter mat.
            drawCircle(
                Color.Black.copy(alpha = 0.55f * a),
                radius = discRadius * 0.998f,
                center = Offset.Zero,
                style = Stroke(width = 3.2f * scale),
            )
            drawCircle(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.16f * a), Color.White.copy(alpha = 0.04f * a), Color.White.copy(alpha = 0.14f * a)),
                    start = Offset(-discRadius, discRadius * 0.4f),
                    end = Offset(discRadius, -discRadius * 0.4f),
                ),
                radius = discRadius * 0.992f,
                center = Offset.Zero,
                style = Stroke(width = 1.6f * scale),
            )
        }
    }

    /**
     * Projects a local circular disc of radius [discRadius] centered at (0, 0) onto the exact 3D perspective plane
     * of `low-angle/platter.webp`, locking all 360° of the vinyl outer rim flush inside the brushed-aluminum platter
     * bevel while keeping the center spindle hole dead-center at [spindlePx].
     */
    private inline fun DrawScope.withPlatterPerspective(
        spindlePx: Offset,
        discRadius: Float,
        scale: Float,
        slide: Offset = Offset.Zero,
        crossinline block: DrawScope.() -> Unit,
    ) {
        val normR = (discRadius / (LP_DISC_RX * scale)).coerceIn(0.1f, 1.05f) * DISC_FIT
        platterSrcPts[0] = -discRadius; platterSrcPts[1] = -discRadius
        platterSrcPts[2] = discRadius; platterSrcPts[3] = -discRadius
        platterSrcPts[4] = discRadius; platterSrcPts[5] = discRadius
        platterSrcPts[6] = -discRadius; platterSrcPts[7] = discRadius
        for (i in 0..6 step 2) {
            val u = if (platterSrcPts[i] < 0f) -normR else normR
            val v = if (platterSrcPts[i + 1] < 0f) -normR else normR
            val projected = projectDiscPoint(u, v, slide)
            platterDstPts[i] = spindlePx.x + projected.x * scale
            platterDstPts[i + 1] = spindlePx.y + projected.y * scale
        }
        platterPerspMatrix.reset()
        platterPerspMatrix.setPolyToPoly(platterSrcPts, 0, platterDstPts, 0, 4)
        drawIntoCanvas { c ->
            c.nativeCanvas.withSave {
                concat(platterPerspMatrix)
                block()
            }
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
        val arrival = table.arrival
        val angle = if (arrival >= 1f && p >= 1f) table.platterDegrees(scene.state, scene.nowNanos) else 0f
        val verifiedLabel = if (playing.info?.isVerifiedVinylLabel == true) playing.info.labelArt else null

        // Physical Load / Unload slide choreography (lifts straight off steel stud, then slides left into sleeve!).
        if (arrival < 1f && p >= 1f) {
            drawSlidingLoadUnloadRecord(scene, playing, centerPx, discRadius, labelRadius, scale, isSingle, verifiedLabel, arrival)
            return
        }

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
            withPlatterPerspective(centerPx, discRadius, scale) {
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
        val camZ = -180f + 128f * flip.airArc
        val equivPitch = if (flip.showingNewSide) flip.pitchDeg - 180f else flip.pitchDeg
        val sinPitch = kotlin.math.abs(kotlin.math.sin(Math.toRadians(equivPitch.toDouble()))).toFloat()
        val vinylDepthPx = (16f * scale * sinPitch).coerceAtLeast(3.5f * scale)
        val edgeSlices = 10

        // Continuous 10-slice 180-gram extruded obsidian vinyl rim thickness throughout the entire 3D turn!
        for (s in edgeSlices downTo 1) {
            val yOff = (s / edgeSlices.toFloat()) * vinylDepthPx
            val rimCol = when {
                s == edgeSlices -> Color(0xFF070709)
                s == edgeSlices - 1 || s == 5 -> Color(0xFF565E6C)
                s == 2 -> Color(0xFF7B8596)
                else -> Color(0xFF1A1C21)
            }
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.withSave {
                    flipCamera.save()
                    flipCamera.setLocation(0f, 0f, camZ)
                    flipCamera.rotateX(equivPitch)
                    flipCamera.getMatrix(flipMatrix)
                    flipCamera.restore()
                    flipMatrix.postTranslate(cx, cy + yOff)
                    concat(flipMatrix)
                    withTransform({ scale(scaleX = flip.zoom, scaleY = flip.zoom, pivot = Offset.Zero) }) {
                        drawCircle(rimCol, discRadius, Offset.Zero, style = Stroke(width = (3.8f * scale).coerceAtLeast(2.4f)))
                    }
                }
            }
        }

        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                flipCamera.save()
                flipCamera.setLocation(0f, 0f, camZ)
                flipCamera.rotateX(equivPitch)
                flipCamera.getMatrix(flipMatrix)
                flipCamera.restore()
                flipMatrix.postTranslate(cx, cy)

                // Gleaming 180g solid vinyl rim highlight right across the 90-degree edge-on crossing.
                if (flip.edgeReveal > 0.02f) {
                    val edgeW = discRadius * 2f * flip.zoom * 0.99f
                    val edgeH = (6.5f + 12f * flip.edgeReveal) * scale
                    drawOval(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF09090B), Color(0xFF525A68), Color(0xFF101216), Color(0xFF7B8596), Color(0xFF09090B)),
                            startX = cx - edgeW * 0.5f,
                            endX = cx + edgeW * 0.5f,
                        ),
                        topLeft = Offset(cx - edgeW * 0.5f, cy - edgeH * 0.5f),
                        size = Size(edgeW, edgeH),
                    )
                }

                if (flip.absCosPitch >= 0.055f) {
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
                        // Dynamic grazing Fresnel & studio sheen over the real glossy multi-ring vinyl during 3D turn!
                        with(HopVinylShader) {
                            drawVinylMaterialLighting(
                                discRadius = discRadius,
                                labelRadius = labelRadius,
                                pitchDeg = flip.pitchDeg,
                                backFlipY = 1f,
                                glossStrength = 0.34f * flip.airArc,
                                scale = scale,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun DrawScope.drawSlidingLoadUnloadRecord(
        scene: HopScene,
        playing: HopNowPlaying,
        centerPx: Offset,
        discRadius: Float,
        labelRadius: Float,
        scale: Float,
        isSingle: Boolean,
        verifiedLabel: ImageBitmap?,
        arrival: Float,
    ) {
        val band = scene.table.grooveBand
        val useProportional = !isSingle && band.hasProportionalBands
        val spriteName = when {
            isSingle -> "record-single.webp"
            useProportional -> "vinyl-gloss-blank.webp"
            else -> HopSprites.lpSpriteForTrackCount(playing.sideTrackCount)
        }
        val discBmp = if (isSingle) scene.art.sprite(spriteName) else HopVinylSurface.pressed
        withPlatterPerspective(centerPx, discRadius, scale, slide = slidePosition(arrival)) {
            drawRecordDiscFace(
                scene = scene,
                playing = playing,
                discBmp = discBmp,
                verifiedLabel = verifiedLabel,
                discRadius = discRadius,
                labelRadius = labelRadius,
                scale = scale,
                displaySideB = playing.isSideB,
                labelAngleDeg = 0f,
                isBakedRingSprite = !isSingle && (band.usesBakedRings || useProportional),
                drawProportionalRills = useProportional,
            )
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
        val isSingle = scene.table.format == HopFormat.SINGLE
        val lifted = scene.table.arrival < 0.94f || scene.table.flipProgress < 1f
        val holeR = labelRadius * (if (isSingle) 0.34f else 0.105f)
        fun drawBody() {
            if (discBmp != null) {
                val r = discRadius.roundToInt()
                if (isBakedRingSprite) {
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
            val tier = scene.table.performanceGovernor.activeProfile.reflectionTier
            if (tier != HopReflectionTier.LOW) {
                drawRotatingVinylSurfaceCues(
                    center = Offset.Zero,
                    discRadius = discRadius,
                    labelRadius = labelRadius,
                    angleDeg = labelAngleDeg,
                    strokeScale = scale,
                    includeSpecks = tier == HopReflectionTier.FULL,
                    surfaceDetail = HopVinylSurface.detail(scene.state.rate),
                )
            }
            withTransform({ rotate(degrees = labelAngleDeg, pivot = Offset.Zero) }) {
                val face = verifiedLabel.takeIf { displaySideB == playing.isSideB }
                drawCenterLabel(scene, playing, face, labelRadius, scale * 2.8f, displaySideB)
            }
        }
        if (lifted) {
            spindleHolePath.reset()
            spindleHolePath.addOval(Rect(-holeR, -holeR, holeR, holeR))
            clipPath(spindleHolePath, clipOp = ClipOp.Difference) { drawBody() }
            drawCircle(Color(0xFF14110E).copy(alpha = 0.85f), holeR, Offset.Zero, style = Stroke(width = (2.2f * scale).coerceAtLeast(1.4f)))
            drawCircle(Color.White.copy(alpha = 0.22f), holeR + 1.2f * scale, Offset.Zero, style = Stroke(width = (0.9f * scale).coerceAtLeast(0.7f)))
        } else {
            drawBody()
        }
    }

    /**
     * Draws authentic physical features embedded IN the pressed black vinyl that rotate rigidly with the disc at exact
     * 33⅓ / 45 RPM while the room's studio light reflections remain 100% stationary:
     * - Variable-pitch groove-modulation micro-arcs across the playable band
     * - Hand-etched dead-wax run-out spiral & stamper matrix mark around the label
     * - Deterministic micro-specks that softly catch the stationary ~10:30 & ~4:30 studio light cones as they orbit
     */
    internal fun DrawScope.drawRotatingVinylSurfaceCues(
        center: Offset,
        discRadius: Float,
        labelRadius: Float,
        angleDeg: Float,
        strokeScale: Float,
        includeSpecks: Boolean = true,
        surfaceDetail: Float = 1f,
    ) {
        val grooveInner = (labelRadius * 1.24f).coerceAtLeast(discRadius * 0.42f)
        val grooveOuter = discRadius * 0.965f
        val grooveSpan = (grooveOuter - grooveInner).coerceAtLeast(4f)
        val deadWaxR = labelRadius * 1.13f

        withTransform({
            translate(center.x, center.y)
            rotate(degrees = angleDeg, pivot = Offset.Zero)
        }) {
            // 1. Subtle variable-pitch mastered groove density arcs (loud/quiet sections rotate physically with the PVC!)
            for (i in VinylArcAngles.indices) {
                val r = grooveInner + grooveSpan * VinylArcRadii[i]
                val w = (grooveSpan * 0.014f).coerceAtLeast(1.8f * strokeScale)
                drawArc(
                    color = Color.White.copy(alpha = 0.038f * surfaceDetail),
                    startAngle = VinylArcAngles[i],
                    sweepAngle = VinylArcSweeps[i],
                    useCenter = false,
                    topLeft = Offset(-r, -r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = w),
                )
                drawArc(
                    color = Color.Black.copy(alpha = 0.085f * surfaceDetail),
                    startAngle = VinylArcAngles[i] + 18f,
                    sweepAngle = VinylArcSweeps[i] * 0.7f,
                    useCenter = false,
                    topLeft = Offset(-(r - w * 0.45f), -(r - w * 0.45f)),
                    size = Size((r - w * 0.45f) * 2f, (r - w * 0.45f) * 2f),
                    style = Stroke(width = w * 0.55f),
                )
            }

            // 2. Authentic run-out spiral groove & faint dead-wax stamper matrix etching orbiting just outside the label
            val spiralSteps = 22
            var prevPt: Offset? = null
            for (s in 0..spiralSteps) {
                val t = s.toFloat() / spiralSteps
                val rad = Math.toRadians((t * 420.0))
                val rr = grooveInner - (grooveInner - deadWaxR) * t
                val pt = Offset((kotlin.math.cos(rad) * rr).toFloat(), (kotlin.math.sin(rad) * rr).toFloat())
                prevPt?.let { p0 ->
                    drawLine(
                        Color.White.copy(alpha = 0.13f * (1f - t * 0.25f)),
                        p0,
                        pt,
                        strokeWidth = (1.1f * strokeScale).coerceAtLeast(0.8f),
                    )
                }
                prevPt = pt
            }
            // Short hand-scribed matrix code dashes in dead-wax (classic pressing plant mark at ~215°)
            for (m in 0 until 7) {
                val a = Math.toRadians(205.0 + m * 5.2)
                val r0 = deadWaxR * 0.99f
                val r1 = deadWaxR * (if (m % 2 == 0) 1.035f else 1.022f)
                drawLine(
                    Color.White.copy(alpha = 0.15f),
                    Offset((kotlin.math.cos(a) * r0).toFloat(), (kotlin.math.sin(a) * r0).toFloat()),
                    Offset((kotlin.math.cos(a) * r1).toFloat(), (kotlin.math.sin(a) * r1).toFloat()),
                    strokeWidth = (1.0f * strokeScale).coerceAtLeast(0.75f),
                )
            }

            // 3. Outer lead-in groove entry sheen arc (tiny rotating lathe drop-in mark near the outer rim)
            val rimR = discRadius * 0.978f
            drawArc(
                color = Color.White.copy(alpha = 0.18f),
                startAngle = 38f,
                sweepAngle = 22f,
                useCenter = false,
                topLeft = Offset(-rimR, -rimR),
                size = Size(rimR * 2f, rimR * 2f),
                style = Stroke(width = (1.6f * strokeScale).coerceAtLeast(1f)),
            )
            drawArc(
                color = Color.White.copy(alpha = 0.12f),
                startAngle = 216f,
                sweepAngle = 16f,
                useCenter = false,
                topLeft = Offset(-rimR, -rimR),
                size = Size(rimR * 2f, rimR * 2f),
                style = Stroke(width = (1.3f * strokeScale).coerceAtLeast(0.9f)),
            )
        }

        // 4. Pinpoint vinyl micro-specks that orbit rigidly with the disc AND naturally catch the stationary
        //    ~11 o'clock & ~5 o'clock room studio light cones as they sweep through them!
        if (!includeSpecks) return
        for (i in VinylSpeckAngles.indices) {
            val worldDeg = VinylSpeckAngles[i] + angleDeg
            val rad = Math.toRadians(worldDeg.toDouble())
            val rr = grooveInner + grooveSpan * VinylSpeckRadii[i]
            val sx = center.x + (kotlin.math.cos(rad) * rr).toFloat()
            val sy = center.y + (kotlin.math.sin(rad) * rr).toFloat()
            // Stationary room-light specular boost around 135° / 315° (light cone never rotates!)
            val lightCatch = kotlin.math.abs(kotlin.math.cos(rad - Math.toRadians(135.0))).toFloat()
            val alpha = (0.14f + 0.34f * lightCatch * lightCatch).coerceIn(0.12f, 0.48f)
            val dotR = (VinylSpeckSizes[i] * strokeScale).coerceIn(1.1f, 3.6f)
            drawCircle(Color(0xFFF3EFE6).copy(alpha = alpha * surfaceDetail), radius = dotR, center = Offset(sx, sy))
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

    internal fun DrawScope.drawCenterLabel(
        scene: HopScene,
        playing: HopNowPlaying,
        verifiedLabel: ImageBitmap?,
        labelRadius: Float,
        unitScale: Float,
        displaySideB: Boolean,
    ) {
        val bmp = getOrBakeCenterLabel(
            scene = scene,
            playing = playing,
            verifiedLabel = verifiedLabel,
            displaySideB = displaySideB,
            density = Density(density, fontScale),
            layoutDirection = layoutDirection,
        )
        val lr = labelRadius.roundToInt().coerceAtLeast(1)
        drawImage(
            bmp,
            IntOffset.Zero,
            IntSize(bmp.width, bmp.height),
            IntOffset(-lr, -lr),
            IntSize(lr * 2, lr * 2),
        )
        if (unitScale == Float.MIN_VALUE) Unit
    }

    private fun getOrBakeCenterLabel(
        scene: HopScene,
        playing: HopNowPlaying,
        verifiedLabel: ImageBitmap?,
        displaySideB: Boolean,
        density: Density,
        layoutDirection: LayoutDirection,
    ): ImageBitmap {
        val title = playing.info?.title ?: playing.track.title
        val vId = verifiedLabel?.let { System.identityHashCode(it) } ?: 0
        val key = "${playing.track.uri}_${displaySideB}_${playing.labelColour}_${title}_${scene.words.brand}_$vId"
        val existing = cachedLabelBmp
        if (cachedLabelKey == key && existing != null) return existing

        val sizePx = LABEL_CACHE_PX
        val r = sizePx * 0.5f
        val bmp = ImageBitmap(sizePx, sizePx, ImageBitmapConfig.Argb8888)
        CanvasDrawScope().draw(density, layoutDirection, Canvas(bmp), Size(sizePx.toFloat(), sizePx.toFloat())) {
            withTransform({ translate(r, r) }) {
                if (verifiedLabel != null) {
                    val clip = Path().apply { addOval(Rect(-r, -r, r, r)) }
                    clipPath(clip) {
                        val lr = r.roundToInt()
                        drawImage(
                            verifiedLabel, IntOffset.Zero, IntSize(verifiedLabel.width, verifiedLabel.height),
                            IntOffset(-lr, -lr), IntSize(lr * 2, lr * 2),
                        )
                    }
                } else {
                    val paper = Color(0xFF000000 or scene.layout.manifest.labelColours[playing.labelColour])
                    drawCircle(paper, r, Offset.Zero)
                    val ink = if (paper.red * 0.3f + paper.green * 0.59f + paper.blue * 0.11f > 0.55f) Color(0xFF1B1713) else Color(0xFFF4EBD6)
                    drawCircle(ink.copy(alpha = 0.45f), r * 0.92f, Offset.Zero, style = Stroke(r * 0.014f))
                    drawPaperText(scene.text, scene.words.brand, Offset.Zero, r, -.48f, .117f, ink)
                    drawLabelText(
                        scene,
                        if (displaySideB) "SIDE B" else "SIDE A",
                        Offset(r * 0.56f, 0f),
                        r * 0.095f,
                        ink.copy(alpha = 0.85f),
                        r * 0.58f,
                        italic = false,
                    )
                    drawPaperText(scene.text, title, Offset.Zero, r, .41f, .12f, ink, lines = 2)
                }
            }
        }
        cachedLabelKey = key
        cachedLabelBmp = bmp
        return bmp
    }

    /**
     * Rotates the rigid tonearm strictly around its mechanical gimbal pivot using exact perspective inverse kinematics
     * so the physical diamond stylus tip (`44, 342` in `arm.webp`) lands sub-pixel accurately on `table.armRadius`
     * for REST, 12-inch LP lead-in -> run-out, and 7-inch 45 RPM single lead-in -> run-out (never crossing the label!).
     */
    private fun DrawScope.drawPivotedTonearm(scene: HopScene, pivotPx: Offset, armScale: Float) {
        val armBmp = scene.art.sprite("low-angle/arm.webp") ?: return
        val table = scene.table
        val radius = table.armRadius
        val blend = restBlend(radius)
        val depth = armDepth(blend)
        val swingDeg = solveStylusAngle(
            targetDeckUnits = radius,
            isSingle = table.format == HopFormat.SINGLE,
            lpRadiusUnits = table.manifestLpRadius(),
            singleRadiusUnits = table.manifestSingleRadius(),
            armW = armBmp.width.toFloat(),
            armH = armBmp.height.toFloat(),
        )
        val w = armBmp.width * armScale
        val h = armBmp.height * armScale
        val anchorX = w * ARM_PIVOT_NORM_X
        val anchorY = h * ARM_PIVOT_NORM_Y
        val topLeft = Offset(pivotPx.x - anchorX, pivotPx.y - anchorY)
        val unit = armScale / (CHASSIS_SX * ARM_SCALE_MUL)
        val dock = Offset(DOCK_X, DOCK_Y) * (unit * blend)
        val shadowOffset = (8f + table.lift * 18f) * armScale
        val rad = Math.toRadians(swingDeg.toDouble())
        val collar = topLeft + Offset(204f, 218f) * armScale - pivotPx
        val tip = Offset(w * ARM_STYLUS_NORM_X - anchorX, h * ARM_STYLUS_NORM_Y - anchorY)
        val tipX = (tip.x * kotlin.math.cos(rad) - tip.y / depth * kotlin.math.sin(rad)).toFloat() * armWidthScale(blend)
        val jointOffset = Offset(
            (collar.x * kotlin.math.cos(rad) - collar.y / depth * kotlin.math.sin(rad)).toFloat() * armWidthScale(blend),
            (collar.x * depth * kotlin.math.sin(rad) + collar.y * kotlin.math.cos(rad)).toFloat() *
                armHeightScale(blend) * (1f - table.lift * 0.04f),
        )
        val joint = pivotPx + dock + jointOffset + Offset(0f, (jointOffset.x - tipX) * headSlope)
        fun DrawScope.paintHead(mirror: Boolean) {
            // Rotate in the arm's plane, then project back to the screen. A screen-space rotation
            // rolls the cartridge as the arm swings out. Lift around the bearing so it stays seated.
            withTransform({
                translate(dock.x, dock.y - (pivotPx.x + tipX) * headSlope)
                this@paintHead.drawContext.canvas.nativeCanvas.skew(0f, headSlope)
                scale(armWidthScale(blend), armHeightScale(blend) * depth * (1f - table.lift * 0.04f), pivotPx)
                rotate(swingDeg, pivotPx)
                scale(1f, 1f / depth, pivotPx)
            }) {
                val left = topLeft.x.roundToInt()
                val top = topLeft.y.roundToInt()
                val extent = IntSize(w.roundToInt(), h.roundToInt())
                fun paintArm() {
                    if (!mirror) drawImage(
                        armBmp, IntOffset.Zero, IntSize(armBmp.width, armBmp.height),
                        IntOffset((left - 3f * armScale).roundToInt(), (top + shadowOffset).roundToInt()),
                        extent, alpha = if (table.lift < 0.2f) 0.44f else 0.28f, colorFilter = ColorFilter.tint(Color.Black),
                    )
                    val src = IntSize(armBmp.width, armBmp.height)
                    val dst = IntOffset(left, top)
                    if (mirror) drawImage(armBmp, IntOffset.Zero, src, dst, extent, alpha = .5f, colorFilter = ColorFilter.tint(Color.Black))
                    drawImage(armBmp, IntOffset.Zero, src, dst, extent, alpha = if (mirror) .19f else 1f)
                }
                // Retain the cartridge, knurled coupling and finger lift from the original sprite.
                withTransform({
                    clipRect(topLeft.x + 222f * armScale, topLeft.y, topLeft.x + w,
                        topLeft.y + 252f * armScale, ClipOp.Difference)
                }) { paintArm() }
            }
        }
        if (table.record != null && table.shape.covers(radius) && table.arrival >= 1f && table.flipProgress >= 1f) {
            val tipY = (tip.x * depth * kotlin.math.sin(rad) + tip.y * kotlin.math.cos(rad)).toFloat() * armHeightScale(blend)
            val center = pivotPx + Offset(SPINDLE_REF_X - PIVOT_X, SPINDLE_REF_Y + REC_OFFSET_Y - PIVOT_Y) * unit
            val contact = Offset(pivotPx.x + tipX, pivotPx.y + tipY)
            val discRatio = if (table.format == HopFormat.SINGLE) SINGLE_DISC_RX / LP_DISC_RX else 1f
            val m = discRatio * DISC_FIT * 0.993f
            val k = LP_PERSP_K * m
            val ry = LP_PERSP_A * m / (1f - k * k) * unit
            val rx = LP_PERSP_W_MID * m / kotlin.math.sqrt(1f - k * k) * unit
            reflectionClip.reset()
            reflectionClip.addOval(Rect(center.x - rx, center.y + (k - 1) * ry, center.x + rx, center.y + (k + 1) * ry))
            clipPath(reflectionClip) {
                withTransform({ scale(1f, -0.82f, contact) }) { paintHead(true) }
            }
        }
        drawArmTube(pivotPx, joint, blend, unit, shadowOffset)
        paintHead(false)
    }

    private val reflectionClip = Path()

    // Cross-section of polished tubing. Reuse the same narrow strip along the projected S bend.
    private const val TUBE_STEPS = 32
    private object Tube {
        val vertices = FloatArray((TUBE_STEPS + 1) * 4)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        val chrome = androidx.core.graphics.createBitmap(96, 64).apply {
            val colors = intArrayOf(0xFF403D3B.toInt(), 0xFF807B77.toInt(), 0xFF4A4846.toInt(), 0xFF686461.toInt(),
                0xFFBDBAB8.toInt(), 0xFFF9F9F8.toInt(), 0xFFBEBAB6.toInt(), 0xFF827F7D.toInt(), 0xFF514F4D.toInt())
            val fill = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, 96f, 0f, colors, null, android.graphics.Shader.TileMode.CLAMP)
            }
            android.graphics.Canvas(this).drawRect(0f, 0f, 96f, 64f, fill)
        }
        val shadow = android.graphics.Paint().apply {
            colorFilter = android.graphics.PorterDuffColorFilter(0x46000000, android.graphics.PorterDuff.Mode.SRC_IN)
        }
    }

    private fun DrawScope.drawArmTube(pivot: Offset, joint: Offset, blend: Float, unit: Float, shadow: Float) {
        // Only the curve moves. The bearing and the small black arm rest stay on the chassis.
        val rest = pivot + Offset(159f, 122f) * unit
        drawOval(Color(0x66000000), rest + Offset(-27f, 64f) * unit, Size(61f, 25f) * unit)
        drawOval(Color(0xFF252321), rest + Offset(-24f, 60f) * unit, Size(48f, 21f) * unit)
        drawLine(Color(0xFF222120), rest + Offset(0f, 25f) * unit, rest + Offset(0f, 72f) * unit, 17f * unit)
        drawLine(Color(0xFFB6B2AA), rest + Offset(-3f, 25f) * unit, rest + Offset(-3f, 69f) * unit, 5f * unit)
        drawArc(Color(0xFF282729), -12f, 204f, false, rest - Offset(32f, 32f) * unit,
            Size(64f, 64f) * unit, style = Stroke(11f * unit))
        val c1 = pivot + Offset(-275f + 249f * blend, 31f + 108f * blend) * unit
        val c2 = joint + Offset(224f - 138f * blend, -62f - 71f * blend) * unit
        val points = Tube.vertices
        for (i in 0..TUBE_STEPS) {
            val t = i.toFloat() / TUBE_STEPS
            val u = 1f - t
            val centre = pivot * (u * u * u) + c1 * (3f * u * u * t) + c2 * (3f * u * t * t) + joint * (t * t * t)
            val tangent = (c1 - pivot) * (u * u) + (c2 - c1) * (2f * u * t) + (joint - c2) * (t * t)
            val n = Offset(-tangent.y, tangent.x) * ((23f + t * 3f) * unit / tangent.getDistance().coerceAtLeast(0.001f))
            points[i * 4] = centre.x - n.x
            points[i * 4 + 1] = centre.y - n.y
            points[i * 4 + 2] = centre.x + n.x
            points[i * 4 + 3] = centre.y + n.y
        }
        drawCircle(Color(0xFF1B1919), 31f * unit, pivot)
        drawCircle(Color(0xFFC3BCB2), 29f * unit, pivot)
        drawCircle(Color(0xFF373533), 26f * unit, pivot)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                translate(0f, shadow)
                drawBitmapMesh(Tube.chrome, 1, TUBE_STEPS, points, 0, null, 0, Tube.shadow)
            }
            canvas.nativeCanvas.drawBitmapMesh(Tube.chrome, 1, TUBE_STEPS, points, 0, null, 0, Tube.paint)
        }
    }

    private fun HopTurntable.manifestLpRadius(): Float = 158f
    private fun HopTurntable.manifestSingleRadius(): Float = 92f

    /**
     * Find the swing angle whose projected diamond tip reaches the requested radius.
     * Both formats share the same mechanical stop outside the LP rim.
     */
    internal fun solveStylusAngle(
        targetDeckUnits: Float,
        isSingle: Boolean,
        lpRadiusUnits: Float = 158f,
        singleRadiusUnits: Float = 92f,
        armW: Float = 546f,
        armH: Float = 343f,
    ): Float {
        val recCx = SPINDLE_REF_X
        val recCy = SPINDLE_REF_Y + REC_OFFSET_Y
        // Both formats share one physical rest. Interpolate beyond the single's edge so a
        // format change cannot move the parked arm or introduce a jump during cueing.
        val targetRadius = when {
            !isSingle || targetDeckUnits >= lpRadiusUnits -> LP_DISC_RX * targetDeckUnits / lpRadiusUnits
            targetDeckUnits <= singleRadiusUnits -> SINGLE_DISC_RX * targetDeckUnits / singleRadiusUnits
            else -> SINGLE_DISC_RX + (LP_DISC_RX - SINGLE_DISC_RX) *
                (targetDeckUnits - singleRadiusUnits) / (lpRadiusUnits - singleRadiusUnits)
        }

        // Solve on the playing surface only. Beyond the edge the arm travels to the fixed rest.
        val depth = armDepth(0f)
        val armS = CHASSIS_SX * ARM_SCALE_MUL
        val vx = (ARM_STYLUS_NORM_X - ARM_PIVOT_NORM_X) * armW * armS
        val vy = (ARM_STYLUS_NORM_Y - ARM_PIVOT_NORM_Y) * armH * armS / depth
        val len = kotlin.math.hypot(vx.toDouble(), vy.toDouble())
        val reachX = len
        val reachY = len * depth
        val target = targetRadius.coerceAtMost(LP_DISC_RX) * DISC_FIT / LP_DISC_RX
        val baseRad = kotlin.math.atan2(vy.toDouble(), vx.toDouble())

        // Across rot in [-42 deg .. +10 deg], stylus moves strictly inward (radius decreases monotonically).
        var lo = -42.0
        var hi = 10.0
        repeat(14) {
            val mid = (lo + hi) * 0.5
            val rad = baseRad + Math.toRadians(mid)
            val sx = PIVOT_X + reachX * kotlin.math.cos(rad)
            val sy = PIVOT_Y + reachY * kotlin.math.sin(rad)
            // Invert the same homography used by withPlatterPerspective, including rim inset.
            val dy = (sy - recCy) / LP_PERSP_A
            val radius = kotlin.math.hypot((sx - recCx) / LP_PERSP_W_MID, dy) / (1.0 + LP_PERSP_K * dy)
            if (radius > target) lo = mid else hi = mid
        }
        val swing = ((lo + hi) * 0.5).toFloat()
        if (targetDeckUnits <= lpRadiusUnits) return swing
        val travel = (targetDeckUnits - lpRadiusUnits) / (199f - lpRadiusUnits)
        return swing + (-29.33f - swing) * travel
    }

    private const val ARM_PIVOT_NORM_X = 0.885f
    private const val ARM_PIVOT_NORM_Y = 0.165f
    private const val ARM_STYLUS_NORM_X = 0.0824f
    private const val ARM_STYLUS_NORM_Y = 0.9971f

    private fun DrawScope.drawLabelText(
        scene: HopScene,
        text: String,
        center: Offset,
        sizePx: Float,
        color: Color,
        widthPx: Float,
        italic: Boolean,
        lines: Int = 1,
    ) {
        if (text.isBlank()) return
        val style = TextStyle(
            color = color, fontSize = sizePx.toSp(), fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, fontFamily = FontFamily.Serif,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        )
        val w = widthPx.roundToInt().coerceAtLeast(1)
        val m = scene.text.measure(text, style, overflow = TextOverflow.Ellipsis, maxLines = lines, constraints = Constraints(minWidth = w, maxWidth = w))
        drawText(m, topLeft = Offset(center.x - w / 2f, center.y - m.size.height / 2f))
    }

    private fun coverFit(canvas: Size): Triple<Float, Float, Float> {
        val s = canvas.width / REF_W
        return Triple(s, 0f, (canvas.height - REF_H * s) / 2f)
    }
}
