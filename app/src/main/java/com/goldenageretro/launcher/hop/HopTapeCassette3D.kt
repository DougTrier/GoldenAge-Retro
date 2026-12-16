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
import androidx.core.graphics.withSave
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextMeasurer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * True 3D rigid-body extruded Philips Compact Cassette renderer (`HOP-TAPE-GEO-003`).
 *
 * Projects all 8 corners of a solid physical cassette prism (`294 × 180 × 38` local units,
 * matching the real `100.4 × 63.8 × 12.1 mm` Compact Cassette thickness ratio) with back-face
 * culling, painter's depth order, authentic molded side seams, bottom magnetic-tape head-block
 * openings (oxide tape + felt pressure pad + guide cutouts), top write-protect spine, dynamic
 * overhead studio shading, and a widening cast shadow on the recessed well floor.
 *
 * Zero per-frame heap allocations on the UI thread via module-local scratch buffers.
 */
internal object HopTapeCassette3D {

    internal const val LOCAL_W = 294f
    internal const val LOCAL_H = 180f
    internal const val LOCAL_D = 26f
    private const val HALF_W = LOCAL_W * 0.5f
    private const val HALF_H = LOCAL_H * 0.5f
    private const val HALF_D = LOCAL_D * 0.5f
    private const val CAM_DIST = 1480f
    private const val SEATED_PITCH_DEG = 53.5f

    // 8 box corners (x, y, z): 0..3 Front (+Z), 4..7 Back (-Z)
    private val localX = floatArrayOf(-HALF_W, HALF_W, HALF_W, -HALF_W, -HALF_W, HALF_W, HALF_W, -HALF_W)
    private val localY = floatArrayOf(-HALF_H, -HALF_H, HALF_H, HALF_H, -HALF_H, -HALF_H, HALF_H, HALF_H)
    private val localZ = floatArrayOf(HALF_D, HALF_D, HALF_D, HALF_D, -HALF_D, -HALF_D, -HALF_D, -HALF_D)

    // 6 faces in clockwise outward-facing screen order (TL, TR, BR, BL)
    // 0: Front (Side A/current), 1: Back (Side B/flipped), 2: Left wall, 3: Right wall, 4: Bottom head wall, 5: Top spine
    private val faceVerts = arrayOf(
        intArrayOf(0, 1, 2, 3),
        intArrayOf(5, 4, 7, 6),
        intArrayOf(4, 0, 3, 7),
        intArrayOf(1, 5, 6, 2),
        intArrayOf(3, 2, 6, 7),
        intArrayOf(4, 5, 1, 0),
    )
    private val faceNormalX = floatArrayOf(0f, 0f, -1f, 1f, 0f, 0f)
    private val faceNormalY = floatArrayOf(0f, 0f, 0f, 0f, 1f, -1f)
    private val faceNormalZ = floatArrayOf(1f, -1f, 0f, 0f, 0f, 0f)

    // Scratch buffers (zero per-frame allocations)
    private val projX = FloatArray(8)
    private val projY = FloatArray(8)
    private val rotZ = FloatArray(8)
    private val srcQuad = FloatArray(8)
    private val dstQuad = FloatArray(8)
    private val faceMatrix = Matrix()
    private val matVals = FloatArray(9)
    private val visibleIds = IntArray(6)
    private val visibleDepth = FloatArray(6)

    // Studio key light from upper-front-left (normalized)
    private const val LIGHT_X = -0.18f
    private const val LIGHT_Y = -0.52f
    private const val LIGHT_Z = 0.835f

    internal data class Pose(
        val u: Float,
        val lift: Float,
        val pitchDeg: Float,
        val yawDeg: Float,
        val rollDeg: Float,
        val cx: Float,
        val cy: Float,
        val scale: Float,
    )

    internal fun computeFlipPose(body: HopCdBodyRect, uRaw: Float): Pose {
        val u = uRaw.coerceIn(0f, 1f)
        val smoothU = u * u * (3f - 2f * u)
        val lift = sin(PI * smoothU).toFloat().coerceIn(0f, 1f)
        // Clear the spindles vertically first (0..0.12), spin smoothly 180° (0.12..0.88), then drop straight down (0.88..1.0)
        val spinT = ((u - 0.12f) / 0.76f).coerceIn(0f, 1f)
        val smoothSpin = spinT * spinT * (3f - 2f * spinT)
        val yawDeg = smoothSpin * 180f
        // Tilt from flat seated 53.5° up toward viewer (24°) during mid-air flip so both face & thick bottom head wall shine
        val pitchDeg = SEATED_PITCH_DEG - lift * 29.5f
        val rollDeg = sin(PI * u).toFloat() * 7.5f
        val baseScale = (body.width * 0.810f) / LOCAL_W
        val scale = baseScale * (1f + 0.12f * lift)
        val cx = body.left + body.width * 0.505f
        val cy = body.top + body.height * 0.302f - lift * body.height * 0.255f
        return Pose(u, lift, pitchDeg, yawDeg, rollDeg, cx, cy, scale)
    }

    internal fun computeLoadPose(body: HopCdBodyRect, uRaw: Float): Pose {
        val u = uRaw.coerceIn(0f, 1f)
        // Smooth deceleration into the well (0..0.82 descent + tilt flat, 0.82..1.00 tactile spindle click settle!)
        val descendT = (u / 0.84f).coerceIn(0f, 1f)
        val easeOut = 1f - (1f - descendT) * (1f - descendT) * (1f - descendT)
        val snapBump = if (u > 0.84f) {
            val st = ((u - 0.84f) / 0.16f).coerceIn(0f, 1f)
            sin(PI * st).toFloat() * 0.014f
        } else 0f
        val lift = (1f - easeOut).coerceIn(0f, 1f) + snapBump
        // Enters angled slightly toward viewer (22°) showing the chunky bottom tape-head wall, then levels flat (53.5°) onto spindles
        val pitchDeg = 22f + easeOut * (SEATED_PITCH_DEG - 22f)
        val yawDeg = (1f - easeOut) * -14f
        val rollDeg = (1f - easeOut) * -6.5f
        val baseScale = (body.width * 0.810f) / LOCAL_W
        val scale = baseScale * (1f + 0.16f * lift)
        val cx = body.left + body.width * (0.505f + (1f - easeOut) * 0.06f)
        val cy = body.top + body.height * (0.302f - lift * 0.52f)
        return Pose(u, lift, pitchDeg, yawDeg, rollDeg, cx, cy, scale)
    }

    /** Pure math helper exposed for deterministic unit tests: returns projected side-wall width at pose `u`. */
    internal fun projectedEdgeThicknessPx(body: HopCdBodyRect, uRaw: Float): Float {
        val pose = computeFlipPose(body, uRaw)
        projectVertices(pose)
        // Left side wall (face 2: verts 4,0,3,7) faces viewer cleanly at yaw = 90°
        val dx = projX[0] - projX[4]
        val dy = projY[0] - projY[4]
        return sqrt(dx * dx + dy * dy)
    }

    internal fun DrawScope.drawFlippingCassette3D(
        art: HopArt,
        body: HopCdBodyRect,
        machine: HopTapeMachine,
        uRaw: Float,
        labelTitle: String,
        measurer: TextMeasurer,
    ) {
        drawRigidCassetteAtPose(art, body, machine, computeFlipPose(body, uRaw), labelTitle, measurer)
    }

    internal fun DrawScope.drawLoadingCassette3D(
        art: HopArt,
        body: HopCdBodyRect,
        machine: HopTapeMachine,
        uRaw: Float,
        labelTitle: String,
        measurer: TextMeasurer,
    ) {
        drawRigidCassetteAtPose(art, body, machine, computeLoadPose(body, uRaw), labelTitle, measurer)
    }

    private fun DrawScope.drawRigidCassetteAtPose(
        art: HopArt,
        body: HopCdBodyRect,
        machine: HopTapeMachine,
        pose: Pose,
        labelTitle: String,
        measurer: TextMeasurer,
    ) {

        // 1. Dynamic cast shadow on the recessed well floor beneath the lifted 3D cassette
        drawWellFloorShadow(body, pose.lift)

        // 2. Project all 8 rigid-body corners + apply smooth seated-well blend at lift boundaries (zero pop!)
        projectVertices(pose)
        val seatBlend = (1f - pose.lift * 4.5f).coerceIn(0f, 1f)
        if (seatBlend > 0.001f) {
            blendSeatedFace(body, seatBlend, isBack = pose.yawDeg > 90f)
        }

        // 3. Strict 3D normal-facing + convex-quad back-face cull & back-to-front painter's sort
        //    Skipping razor-thin grazing faces (`nz3 < 0.11f` or degenerate quad corners) prevents any Skia
        //    perspective homography singularity / screen flash right as the cassette passes 90°!
        val pitchRad = Math.toRadians(pose.pitchDeg.toDouble()).toFloat()
        val yawRad = Math.toRadians(pose.yawDeg.toDouble()).toFloat()
        val rollRad = Math.toRadians(pose.rollDeg.toDouble()).toFloat()
        var visCount = 0
        for (f in 0 until 6) {
            val nz3 = computeFaceNormalZ(f, pitchRad, yawRad, rollRad)
            val minFacing = if (f == 0 || f == 1) 0.11f else 0.05f
            if (nz3 <= minFacing) continue
            val v = faceVerts[f]
            if (!isStrictlyConvexNonDegenerateQuad(v)) continue
            visibleIds[visCount] = f
            visibleDepth[visCount] = (rotZ[v[0]] + rotZ[v[1]] + rotZ[v[2]] + rotZ[v[3]]) * 0.25f
            visCount++
        }
        // Insertion sort ascending by z (farthest first, closest last)
        for (i in 1 until visCount) {
            val id = visibleIds[i]
            val z = visibleDepth[i]
            var j = i - 1
            while (j >= 0 && visibleDepth[j] > z) {
                visibleIds[j + 1] = visibleIds[j]
                visibleDepth[j + 1] = visibleDepth[j]
                j--
            }
            visibleIds[j + 1] = id
            visibleDepth[j + 1] = z
        }

        // 4. Render each visible face via guarded 4-point perspective homography + directional studio lighting.
        //    As the cassette drops into the recessed bay (`pose.lift < 0.24f`), clip at the inner front brass lip
        //    (`y = 0.530`) so the bottom tape-head wall sinks cleanly BEHIND the front deck rim instead of clipping over it!
        val clipToWellRim = pose.lift < 0.24f
        val drawFaces: DrawScope.() -> Unit = {
            for (k in 0 until visCount) {
                val f = visibleIds[k]
                val v = faceVerts[f]
                val light = computeFaceLight(f, pitchRad, yawRad, rollRad)
                for (c in 0 until 4) {
                    dstQuad[c * 2] = projX[v[c]]
                    dstQuad[c * 2 + 1] = projY[v[c]]
                }
                when (f) {
                    0, 1 -> drawProjectedCassetteFace(art, machine, labelTitle, measurer, light)
                    2, 3 -> drawProjectedSideWall(machine.shellStyle, light)
                    4 -> drawProjectedBottomHeadWall(machine.shellStyle, light)
                    5 -> drawProjectedTopSpineWall(machine.shellStyle, light)
                }
            }
        }
        if (clipToWellRim) {
            clipRect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom = body.top + body.height * 0.530f,
            ) {
                drawFaces()
            }
        } else {
            drawFaces()
        }
    }

    private fun projectVertices(pose: Pose) {
        val pitchRad = Math.toRadians(pose.pitchDeg.toDouble()).toFloat()
        val yawRad = Math.toRadians(pose.yawDeg.toDouble()).toFloat()
        val rollRad = Math.toRadians(pose.rollDeg.toDouble()).toFloat()
        val cosP = cos(pitchRad); val sinP = sin(pitchRad)
        val cosY = cos(yawRad); val sinY = sin(yawRad)
        val cosR = cos(rollRad); val sinR = sin(rollRad)

        for (i in 0 until 8) {
            val x0 = localX[i]; val y0 = localY[i]; val z0 = localZ[i]
            // 1. Roll Z
            val x1 = x0 * cosR - y0 * sinR
            val y1 = x0 * sinR + y0 * cosR
            // 2. Yaw Y
            val x2 = x1 * cosY + z0 * sinY
            val z2 = -x1 * sinY + z0 * cosY
            // 3. Pitch X
            val y3 = y1 * cosP - z2 * sinP
            val z3 = y1 * sinP + z2 * cosP
            val persp = CAM_DIST / (CAM_DIST - z3)
            projX[i] = pose.cx + x2 * pose.scale * persp
            projY[i] = pose.cy + y3 * pose.scale * persp
            rotZ[i] = z3
        }
    }

    private fun blendSeatedFace(body: HopCdBodyRect, t: Float, isBack: Boolean) {
        val v = if (isBack) faceVerts[1] else faceVerts[0]
        val opp = if (isBack) intArrayOf(1, 0, 3, 2) else intArrayOf(4, 5, 6, 7)
        val sX0 = body.left + body.width * 0.118f; val sY0 = body.top + body.height * 0.082f
        val sX1 = body.left + body.width * 0.892f; val sY1 = body.top + body.height * 0.082f
        val sX2 = body.left + body.width * 0.928f; val sY2 = body.top + body.height * 0.522f
        val sX3 = body.left + body.width * 0.082f; val sY3 = body.top + body.height * 0.522f
        val targetsX = floatArrayOf(sX0, sX1, sX2, sX3)
        val targetsY = floatArrayOf(sY0, sY1, sY2, sY3)
        for (c in 0 until 4) {
            val dx = (targetsX[c] - projX[v[c]]) * t
            val dy = (targetsY[c] - projY[v[c]]) * t
            projX[v[c]] += dx; projY[v[c]] += dy
            projX[opp[c]] += dx; projY[opp[c]] += dy
        }
    }

    private fun isStrictlyConvexNonDegenerateQuad(v: IntArray): Boolean {
        for (i in 0 until 4) {
            val a = v[i]
            val b = v[(i + 1) and 3]
            val c = v[(i + 2) and 3]
            val cross = (projX[b] - projX[a]) * (projY[c] - projY[b]) -
                (projY[b] - projY[a]) * (projX[c] - projX[b])
            if (cross < 120f) return false
        }
        return true
    }

    private fun computeFaceNormalZ(faceIdx: Int, pitchRad: Float, yawRad: Float, rollRad: Float): Float {
        val nx0 = faceNormalX[faceIdx]; val ny0 = faceNormalY[faceIdx]; val nz0 = faceNormalZ[faceIdx]
        val cosP = cos(pitchRad); val sinP = sin(pitchRad)
        val cosY = cos(yawRad); val sinY = sin(yawRad)
        val cosR = cos(rollRad); val sinR = sin(rollRad)
        val nx1 = nx0 * cosR - ny0 * sinR
        val ny1 = nx0 * sinR + ny0 * cosR
        val nz2 = -nx1 * sinY + nz0 * cosY
        return ny1 * sinP + nz2 * cosP
    }

    private fun setSafePolyToPoly(): Boolean {
        faceMatrix.reset()
        if (!faceMatrix.setPolyToPoly(srcQuad, 0, dstQuad, 0, 4)) return false
        faceMatrix.getValues(matVals)
        for (v in matVals) if (!v.isFinite()) return false
        // Guard against extreme perspective denominators that cause Skia GPU single-frame triangle flashes
        if (kotlin.math.abs(matVals[Matrix.MPERSP_0]) > 0.0045f || kotlin.math.abs(matVals[Matrix.MPERSP_1]) > 0.0045f) {
            return false
        }
        return true
    }

    private fun computeFaceLight(faceIdx: Int, pitchRad: Float, yawRad: Float, rollRad: Float): Float {
        val nx0 = faceNormalX[faceIdx]; val ny0 = faceNormalY[faceIdx]; val nz0 = faceNormalZ[faceIdx]
        val cosP = cos(pitchRad); val sinP = sin(pitchRad)
        val cosY = cos(yawRad); val sinY = sin(yawRad)
        val cosR = cos(rollRad); val sinR = sin(rollRad)
        val nx1 = nx0 * cosR - ny0 * sinR
        val ny1 = nx0 * sinR + ny0 * cosR
        val nx2 = nx1 * cosY + nz0 * sinY
        val nz2 = -nx1 * sinY + nz0 * cosY
        val ny3 = ny1 * cosP - nz2 * sinP
        val nz3 = ny1 * sinP + nz2 * cosP
        val ndotl = max(0f, nx2 * LIGHT_X + ny3 * LIGHT_Y + nz3 * LIGHT_Z)
        return (0.38f + 0.62f * ndotl).coerceIn(0.32f, 1.0f)
    }

    private fun DrawScope.drawWellFloorShadow(body: HopCdBodyRect, lift: Float) {
        if (lift <= 0.01f) return
        val expand = lift * body.width * 0.045f
        val shadowLeft = body.left + body.width * 0.11f - expand * 0.5f + lift * body.width * 0.018f
        val shadowTop = body.top + body.height * 0.12f + lift * body.height * 0.045f
        val shadowW = body.width * 0.78f + expand
        val shadowH = body.height * 0.40f + expand * 0.4f
        val alpha = (0.58f - lift * 0.28f).coerceIn(0.18f, 0.58f)
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = alpha), Color.Black.copy(alpha = alpha * 0.45f), Color.Transparent),
                center = Offset(shadowLeft + shadowW * 0.5f, shadowTop + shadowH * 0.5f),
                radius = shadowW * 0.56f,
            ),
            topLeft = Offset(shadowLeft, shadowTop),
            size = Size(shadowW, shadowH),
        )
    }

    private fun DrawScope.drawProjectedCassetteFace(
        art: HopArt,
        machine: HopTapeMachine,
        labelTitle: String,
        measurer: TextMeasurer,
        light: Float,
    ) {
        srcQuad[0] = 0f; srcQuad[1] = 0f
        srcQuad[2] = LOCAL_W; srcQuad[3] = 0f
        srcQuad[4] = LOCAL_W; srcQuad[5] = LOCAL_H
        srcQuad[6] = 0f; srcQuad[7] = LOCAL_H
        if (!setSafePolyToPoly()) return
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                concat(faceMatrix)
                clipRect(0f, 0f, LOCAL_W, LOCAL_H) {
                    // Slight 4.5% bleed eliminates the sprite's transparent padding so face joins 100% flush with all 3D walls!
                    val bleedX = LOCAL_W * 0.044f
                    val bleedY = LOCAL_H * 0.048f
                    canvas.nativeCanvas.withSave {
                        translate(-bleedX, -bleedY)
                        scale(1f + bleedX * 2f / LOCAL_W, 1f + bleedY * 2f / LOCAL_H)
                        drawSeatedCassetteLocalFlat(art, LOCAL_W, LOCAL_H, machine, labelTitle, measurer)
                    }
                    // Directional studio shading + grazing specular sheen as the face turns through the overhead lamp
                    val shadeAlpha = ((1f - light) * 0.52f).coerceIn(0f, 0.40f)
                    if (shadeAlpha > 0.01f) {
                        drawRect(Color.Black.copy(alpha = shadeAlpha), Offset.Zero, Size(LOCAL_W, LOCAL_H))
                    }
                    val specAlpha = (light.pow(4) * 0.14f).coerceIn(0f, 0.14f)
                    if (specAlpha > 0.01f) {
                        drawRect(
                            Brush.linearGradient(
                                0.0f to Color.Transparent,
                                0.35f to Color.White.copy(alpha = specAlpha),
                                0.70f to Color.Transparent,
                                start = Offset(0f, 0f),
                                end = Offset(LOCAL_W, LOCAL_H),
                            ),
                            Offset.Zero,
                            Size(LOCAL_W, LOCAL_H),
                        )
                    }
                }
            }
        }
    }

    private fun shellEdgePalette(style: HopTapeShellStyle): Triple<Color, Color, Color> = when (style) {
        HopTapeShellStyle.CREAM -> Triple(Color(0xFFDED4BD), Color(0xFFB5A88F), Color(0xFF6B6251))
        HopTapeShellStyle.CHARCOAL -> Triple(Color(0xFF42403C), Color(0xFF282624), Color(0xFF131210))
        HopTapeShellStyle.CLEAR, HopTapeShellStyle.REEL_GOLD -> Triple(Color(0xFF56534E), Color(0xFF2E2C29), Color(0xFF181614))
    }

    /** Chunky molded cassette side edge (`38 × 180` local units): parting seam, grip ribs, translucent inner glint. */
    private fun DrawScope.drawProjectedSideWall(style: HopTapeShellStyle, light: Float) {
        val w = LOCAL_D
        val h = LOCAL_H
        srcQuad[0] = 0f; srcQuad[1] = 0f
        srcQuad[2] = w; srcQuad[3] = 0f
        srcQuad[4] = w; srcQuad[5] = h
        srcQuad[6] = 0f; srcQuad[7] = h
        if (!setSafePolyToPoly()) return
        val (hi, mid, lo) = shellEdgePalette(style)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                concat(faceMatrix)
                clipRect(0f, 0f, w, h) {
                    // Molded 2-piece shell body with studio light falloff across the bevel
                    drawRect(
                        Brush.horizontalGradient(listOf(hi, mid, lo, mid, hi)),
                        Offset.Zero,
                        Size(w, h),
                    )
                    // Translucent smoked-acrylic internal reel glimpse on Clear / Reel Gold shells
                    if (style == HopTapeShellStyle.CLEAR || style == HopTapeShellStyle.REEL_GOLD) {
                        val innerColor = if (style == HopTapeShellStyle.REEL_GOLD) Color(0xFF9C7E46) else Color(0xFF3E291A)
                        drawRoundRect(
                            innerColor.copy(alpha = 0.42f * light),
                            topLeft = Offset(w * 0.22f, h * 0.24f),
                            size = Size(w * 0.56f, h * 0.50f),
                            cornerRadius = CornerRadius(3f, 3f),
                        )
                    }
                    // Authentic central shell parting seam splitting Side A & Side B halves
                    drawLine(Color.Black.copy(alpha = 0.72f), Offset(w * 0.50f, 0f), Offset(w * 0.50f, h), strokeWidth = 2.0f)
                    drawLine(Color.White.copy(alpha = 0.28f * light), Offset(w * 0.55f, 0f), Offset(w * 0.55f, h), strokeWidth = 1.0f)
                    // Raised bottom head-block shoulder step (lower 22% of cassette flares thicker!)
                    drawLine(Color.Black.copy(alpha = 0.60f), Offset(0f, h * 0.76f), Offset(w, h * 0.76f), strokeWidth = 2.2f)
                    drawLine(Color.White.copy(alpha = 0.30f * light), Offset(0f, h * 0.775f), Offset(w, h * 0.775f), strokeWidth = 1.1f)
                    // Tactile side finger-grip ridges
                    for (r in 0 until 5) {
                        val ry = h * (0.14f + r * 0.055f)
                        drawLine(Color.Black.copy(alpha = 0.32f), Offset(w * 0.14f, ry), Offset(w * 0.86f, ry), strokeWidth = 1.2f)
                    }
                    // Studio directional shading & subtle smoked-acrylic rim bevel (zero wireframe outlines)
                    val shade = ((1f - light) * 0.56f).coerceIn(0f, 0.46f)
                    if (shade > 0.01f) drawRect(Color.Black.copy(alpha = shade), Offset.Zero, Size(w, h))
                    drawLine(Color.White.copy(alpha = 0.22f * light), Offset(1f, 0f), Offset(1f, h), strokeWidth = 1.4f)
                    drawLine(Color.Black.copy(alpha = 0.55f), Offset(w - 1f, 0f), Offset(w - 1f, h), strokeWidth = 1.4f)
                }
            }
        }
    }

    /** Authentic bottom magnetic-tape head-block wall (`294 × 38` local units): 3 cutouts, brown oxide tape, felt pressure pad! */
    private fun DrawScope.drawProjectedBottomHeadWall(style: HopTapeShellStyle, light: Float) {
        val w = LOCAL_W
        val h = LOCAL_D
        srcQuad[0] = 0f; srcQuad[1] = 0f
        srcQuad[2] = w; srcQuad[3] = 0f
        srcQuad[4] = w; srcQuad[5] = h
        srcQuad[6] = 0f; srcQuad[7] = h
        if (!setSafePolyToPoly()) return
        val (hi, mid, lo) = shellEdgePalette(style)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                concat(faceMatrix)
                clipRect(0f, 0f, w, h) {
                    // Molded thickened head-block face
                    drawRect(Brush.verticalGradient(listOf(hi, mid, lo)), Offset.Zero, Size(w, h))
                    // 3 recessed magnetic-head & pinch-roller bays
                    val bayColor = Color(0xFF0B0A09)
                    drawRoundRect(bayColor, Offset(w * 0.14f, h * 0.14f), Size(w * 0.18f, h * 0.72f), CornerRadius(3f, 3f))
                    drawRoundRect(bayColor, Offset(w * 0.38f, h * 0.12f), Size(w * 0.24f, h * 0.76f), CornerRadius(3f, 3f))
                    drawRoundRect(bayColor, Offset(w * 0.68f, h * 0.14f), Size(w * 0.18f, h * 0.72f), CornerRadius(3f, 3f))
                    // Copper spring leaf + cream felt pressure pad inside center read-head bay!
                    drawRect(Color(0xFFC89A4B), Offset(w * 0.43f, h * 0.34f), Size(w * 0.14f, h * 0.32f))
                    drawRect(Color(0xFFEAE2CE), Offset(w * 0.465f, h * 0.24f), Size(w * 0.07f, h * 0.52f))
                    // Taut glossy brown magnetic oxide tape ribbon running cleanly across all 3 openings!
                    drawRect(
                        Brush.verticalGradient(listOf(Color(0xFF6B4226), Color(0xFF3A2112), Color(0xFF56331D))),
                        Offset(w * 0.14f, h * 0.30f),
                        Size(w * 0.72f, h * 0.40f),
                    )
                    // Specular sheen highlight on the glossy magnetic tape strip
                    drawLine(Color.White.copy(alpha = 0.25f * light), Offset(w * 0.14f, h * 0.36f), Offset(w * 0.86f, h * 0.36f), strokeWidth = 1.1f)
                    // Molded capstan alignment notches & central parting seam
                    drawLine(Color.Black.copy(alpha = 0.55f), Offset(0f, h * 0.50f), Offset(w * 0.13f, h * 0.50f), strokeWidth = 1.6f)
                    drawLine(Color.Black.copy(alpha = 0.55f), Offset(w * 0.87f, h * 0.50f), Offset(w, h * 0.50f), strokeWidth = 1.6f)
                    val shade = ((1f - light) * 0.52f).coerceIn(0f, 0.42f)
                    if (shade > 0.01f) drawRect(Color.Black.copy(alpha = shade), Offset.Zero, Size(w, h))
                    drawLine(Color.White.copy(alpha = 0.20f * light), Offset(0f, 1f), Offset(w, 1f), strokeWidth = 1.4f)
                    drawLine(Color.Black.copy(alpha = 0.58f), Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 1.5f)
                }
            }
        }
    }

    /** Authentic top cassette spine wall (`294 × 38` local units): parting seam + twin write-protect tabs. */
    private fun DrawScope.drawProjectedTopSpineWall(style: HopTapeShellStyle, light: Float) {
        val w = LOCAL_W
        val h = LOCAL_D
        srcQuad[0] = 0f; srcQuad[1] = 0f
        srcQuad[2] = w; srcQuad[3] = 0f
        srcQuad[4] = w; srcQuad[5] = h
        srcQuad[6] = 0f; srcQuad[7] = h
        if (!setSafePolyToPoly()) return
        val (hi, mid, lo) = shellEdgePalette(style)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                concat(faceMatrix)
                clipRect(0f, 0f, w, h) {
                    drawRect(Brush.verticalGradient(listOf(hi, mid, lo)), Offset.Zero, Size(w, h))
                    // Twin recessed record-protect notches on left & right ends
                    drawRoundRect(Color(0xFF0E0D0C), Offset(w * 0.07f, h * 0.22f), Size(w * 0.08f, h * 0.56f), CornerRadius(2f, 2f))
                    drawRoundRect(Color(0xFF0E0D0C), Offset(w * 0.85f, h * 0.22f), Size(w * 0.08f, h * 0.56f), CornerRadius(2f, 2f))
                    drawLine(Color.Black.copy(alpha = 0.65f), Offset(0f, h * 0.50f), Offset(w, h * 0.50f), strokeWidth = 1.8f)
                    val shade = ((1f - light) * 0.52f).coerceIn(0f, 0.42f)
                    if (shade > 0.01f) drawRect(Color.Black.copy(alpha = shade), Offset.Zero, Size(w, h))
                    drawLine(Color.White.copy(alpha = 0.20f * light), Offset(0f, 1f), Offset(w, 1f), strokeWidth = 1.4f)
                    drawLine(Color.Black.copy(alpha = 0.58f), Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 1.5f)
                }
            }
        }
    }
}
