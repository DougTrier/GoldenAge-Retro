/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Explicit physical interaction state machine for The Hop 3D record crate & sleeve inspector (`HOP-INP-003`). */
internal enum class HopCrateMode {
    BROWSING,
    LIFTING,
    INSPECTING,
    EXTRACTING,
    READY_TO_LOAD,
    RETURNING,
}

/** Dielectric material presets tuned for real cardboard, laminate, plastic outer sleeves, and vinyl (`HOP-GFX-002`). */
internal enum class HopMaterialProfile(
    val roughness: Float,
    val specIntensity: Float,
    val f0: Float,
    val grainAmount: Float,
) {
    UNCOATED_CARDBOARD(roughness = 0.86f, specIntensity = 0.14f, f0 = 0.03f, grainAmount = 0.045f),
    SEMI_GLOSS_JACKET(roughness = 0.48f, specIntensity = 0.34f, f0 = 0.04f, grainAmount = 0.022f),
    GLOSS_LAMINATE(roughness = 0.24f, specIntensity = 0.52f, f0 = 0.045f, grainAmount = 0.010f),
    CLEAR_PROTECTOR(roughness = 0.14f, specIntensity = 0.64f, f0 = 0.05f, grainAmount = 0.006f),
    BLACK_VINYL(roughness = 0.22f, specIntensity = 0.56f, f0 = 0.04f, grainAmount = 0.004f),
}

/** Deterministic world-space lighting reading for one rigid planar face (`HOP-GFX-001`, `HOP-GFX-002`). */
internal data class HopLightingSample(
    val diffuse: Float,
    val specular: Float,
    val fresnel: Float,
    val highlightCenterX: Float,
    val highlightCenterY: Float,
)

/** Projected rigid-sleeve visibility state near front, spine (90°), and back (180°) (`HOP-PHY-002`, `HOP-PHY-003`). */
internal data class HopSleeveOrientation(
    val showingBack: Boolean,
    val faceCos: Float,
    val spineVisibility: Float,
    val normalizedYawDeg: Float,
)

/** Stationary floor-hinge contact points proving bottom edge invariance during crate tipping (`HOP-PHY-001`). */
internal data class HopBottomHinge(
    val leftX: Float,
    val rightX: Float,
    val floorY: Float,
    val topCenterY: Float,
    val topDepthZ: Float,
)

/**
 * Pure, framework-independent physical scene geometry, material response, and deterministic damped-spring state
 * machine for The Hop 3D record crate, sleeve inspection, and vinyl extraction.
 *
 * Guarantees:
 * - `HOP-PHY-001`: Bottom hinge contact line `(leftX, floorY) .. (rightX, floorY)` is invariant across browse tip angles.
 * - `HOP-PHY-002/003`: Rigid sleeve projection stays finite near 90°/180° and never mirrors back lettering.
 * - `HOP-PHY-004`: Neighbor lean & depth ordering remain strictly monotonic with zero interpenetration.
 * - `HOP-PHY-005`: Vinyl extraction slides strictly along the sleeve's local opening axis with bounded `[0, 1]` travel.
 * - `HOP-PHY-006`: Fixed-substep damped spring integration produces deterministic end states across 30/60/120 Hz.
 * - `HOP-AUD-001`: Browsing, lifting, inspecting, flipping, and canceling NEVER implicitly trigger audio playback.
 */
internal object HopPhysicalGeometry {
    // Center the jacket and the exposed portion of the record as one shape.
    // The jacket extends 0.50 sides to the left. The record extends at most
    // 0.64 + 0.475 sides to the right. The controls occupy a separate layout row.
    const val DISC_TRAVEL = 0.64f
    const val DISC_RADIUS = 0.475f

    fun sleeveSide(width: Float, height: Float, lift: Float): Float =
        minOf(width * 0.56f, height * 0.92f) * (0.72f + 0.28f * lift.coerceIn(0f, 1f))

    fun sleeveCenter(width: Float, side: Float, extraction: Float): Float {
        val exposed = (DISC_TRAVEL * extraction.coerceIn(0f, 1f) + DISC_RADIUS - 0.5f).coerceAtLeast(0f)
        return (width - exposed * side) * 0.5f
    }

    const val MAX_TIP_DEG = 32f
    const val COMMIT_TIP_DEG = 19f
    const val MAX_VISIBLE_SLEEVES = 7
    const val LP_TO_SINGLE_RATIO = 7f / 12f
    private const val LIGHT_X = -0.46f
    private const val LIGHT_Y = -0.40f
    private const val LIGHT_Z = 0.793f

    /** Computes the rigid jacket's bottom floor hinge and tipped upper edge in normalized crate units (`HOP-PHY-001`). */
    fun bottomHinge(
        centerX: Float,
        floorY: Float,
        sleeveWidth: Float,
        sleeveHeight: Float,
        tipAngleDeg: Float,
    ): HopBottomHinge {
        val clamped = tipAngleDeg.coerceIn(-12f, MAX_TIP_DEG)
        val rad = Math.toRadians(clamped.toDouble())
        val topY = floorY - sleeveHeight * cos(rad).toFloat()
        val topZ = sleeveHeight * sin(rad).toFloat()
        return HopBottomHinge(
            leftX = centerX - sleeveWidth * 0.5f,
            rightX = centerX + sleeveWidth * 0.5f,
            floorY = floorY,
            topCenterY = topY,
            topDepthZ = topZ,
        )
    }

    /** Constrained lean & strictly ordered depth for stacked crate neighbors (`HOP-PHY-004`). */
    fun neighborPose(depthIndex: Int, frontTipDeg: Float): Pair<Float, Float> {
        val d = depthIndex.coerceIn(0, MAX_VISIBLE_SLEEVES - 1)
        if (d == 0) return frontTipDeg.coerceIn(-8f, MAX_TIP_DEG) to 0f
        // Neighbors rest gently back in the bin and relax slightly forward as the front jacket tips open, never colliding.
        val restLean = -7f - (d - 1) * 1.1f
        val coupled = restLean + (frontTipDeg.coerceAtLeast(0f) * 0.16f / d)
        val depthZ = d * 1.0f
        return coupled.coerceAtMost(frontTipDeg - 2f) to depthZ
    }

    /** Rigid sleeve face/spine visibility at arbitrary inspection yaw (`HOP-PHY-002`, `HOP-PHY-003`). */
    fun sleeveOrientation(yawDeg: Float): HopSleeveOrientation {
        val norm = ((yawDeg % 360f) + 360f) % 360f
        val rad = Math.toRadians(norm.toDouble())
        val cosYaw = cos(rad).toFloat()
        val showingBack = norm > 90f && norm < 270f
        val absCos = abs(cosYaw).coerceIn(0f, 1f)
        val spine = (1f - absCos).pow(1.4f).coerceIn(0f, 1f)
        return HopSleeveOrientation(
            showingBack = showingBack,
            faceCos = absCos,
            spineVisibility = spine,
            normalizedYawDeg = norm,
        )
    }

    /**
     * World-space dielectric lighting response against a stationary warm listening-room lamp (`HOP-GFX-001/002`):
     * transforms the planar sleeve normal `N(pitchDeg, yawDeg)`, computes diffuse `max(dot(N, L), 0)`, Blinn-Phong
     * half-vector specular modulated by `profile.roughness`, Schlick Fresnel, and moving highlight center in UV space.
     */
    fun evaluateJacketLighting(
        pitchDeg: Float,
        yawDeg: Float,
        profile: HopMaterialProfile = HopMaterialProfile.SEMI_GLOSS_JACKET,
    ): HopLightingSample {
        val pRad = Math.toRadians(pitchDeg.toDouble())
        val yRad = Math.toRadians(yawDeg.toDouble())
        // Start from front-facing normal (0, 0, 1), rotate by pitch around X then yaw around Y.
        val ny0 = sin(pRad).toFloat()
        val nz0 = cos(pRad).toFloat()
        var nx = nz0 * sin(yRad).toFloat()
        var ny = ny0
        var nz = nz0 * cos(yRad).toFloat()
        if (nz < 0f) {
            nx = -nx
            ny = -ny
            nz = -nz
        }
        val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
        nx /= nLen
        ny /= nLen
        nz /= nLen

        val ndotl = max(0f, nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z).coerceIn(0f, 1f)
        val ndotv = nz.coerceIn(0f, 1f)
        val hx = LIGHT_X
        val hy = LIGHT_Y
        val hz = LIGHT_Z + 1f
        val hLen = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(1e-4f)
        val ndoth = max(0f, nx * (hx / hLen) + ny * (hy / hLen) + nz * (hz / hLen)).coerceIn(0f, 1f)

        val shininess = (2f / (profile.roughness * profile.roughness).coerceAtLeast(0.02f) - 2f).coerceIn(4f, 96f)
        val spec = (ndoth.pow(shininess) * profile.specIntensity).coerceIn(0f, 0.72f)
        val fresnel = (profile.f0 + (1f - profile.f0) * (1f - ndotv).pow(5f)).coerceIn(0f, 0.75f)
        // World-anchored highlight center shifts coherently across the sleeve as N tilts relative to stationary L!
        val hlX = (0.5f + (LIGHT_X - nx * 0.85f) * 0.55f).coerceIn(0.08f, 0.92f)
        val hlY = (0.5f + (LIGHT_Y - ny * 0.85f) * 0.55f).coerceIn(0.08f, 0.92f)
        return HopLightingSample(
            diffuse = ndotl,
            specular = spec,
            fresnel = fresnel,
            highlightCenterX = hlX,
            highlightCenterY = hlY,
        )
    }
}

/**
 * Deterministic damped-spring state machine owning physical crate browsing, sleeve lifting, 3D front/spine/back
 * inspection, and vinyl extraction. Pure Kotlin — zero Compose or Android dependency for direct unit/fuzz testing.
 */
internal class HopCratePhysicsController(
    private var albumKeys: List<String> = emptyList(),
) {
    var mode: HopCrateMode = HopCrateMode.BROWSING
        private set
    var selectedIndex: Int = 0
        private set
    var selectedAlbumKey: String = albumKeys.firstOrNull().orEmpty()
        private set
    var generation: Long = 1L
        private set
    var tipAngleDeg: Float = 0f
        private set
    var tipVelocity: Float = 0f
        private set
    var liftProgress: Float = 0f
        private set
    var inspectYawDeg: Float = 0f
        private set
    var inspectYawVelocity: Float = 0f
        private set
    var inspectTargetYawDeg: Float = 0f
        private set
    var extractProgress: Float = 0f
        private set
    var extractTarget: Float = 0f
        private set
    var dragActive: Boolean = false
        private set
    var materialProfile: HopMaterialProfile = HopMaterialProfile.SEMI_GLOSS_JACKET

    fun syncAlbums(keys: List<String>, preserveKey: String? = selectedAlbumKey) {
        albumKeys = keys
        if (keys.isEmpty()) {
            selectedIndex = 0
            selectedAlbumKey = ""
            mode = HopCrateMode.BROWSING
            liftProgress = 0f
            extractProgress = 0f
            return
        }
        val idx = preserveKey?.let { keys.indexOf(it) }?.takeIf { it >= 0 } ?: selectedIndex.coerceIn(0, keys.lastIndex)
        selectedIndex = idx
        selectedAlbumKey = keys[idx]
    }

    /** Steps all damped springs using bounded fixed substeps so 30/60/120 Hz & dropped frames stay deterministic. */
    fun step(dtSeconds: Float): Boolean {
        val totalDt = dtSeconds.coerceIn(0f, MAX_FRAME_DT)
        if (totalDt <= 0f) return false
        var remaining = totalDt
        var moving = false
        while (remaining > 1e-5f) {
            val h = remaining.coerceAtMost(SUBSTEP_DT)
            remaining -= h
            if (stepOnce(h)) moving = true
        }
        return moving
    }

    private fun stepOnce(h: Float): Boolean {
        var active = false
        if (!dragActive && mode == HopCrateMode.BROWSING) {
            // Damped cardboard spring back to resting angle (0 deg) — zero jittery overshoot.
            val accel = -TIP_STIFFNESS * tipAngleDeg - TIP_DAMPING * tipVelocity
            tipVelocity += accel * h
            tipAngleDeg = (tipAngleDeg + tipVelocity * h).coerceIn(-12f, HopPhysicalGeometry.MAX_TIP_DEG)
            if (abs(tipAngleDeg) < 0.08f && abs(tipVelocity) < 0.4f) {
                tipAngleDeg = 0f
                tipVelocity = 0f
            } else {
                active = true
            }
        }
        when (mode) {
            HopCrateMode.LIFTING -> {
                liftProgress = (liftProgress + h / LIFT_DURATION_SEC).coerceAtMost(1f)
                tipAngleDeg *= (1f - 8f * h).coerceAtLeast(0f)
                if (liftProgress >= 1f) mode = HopCrateMode.INSPECTING
                active = true
            }
            HopCrateMode.RETURNING -> {
                extractTarget = 0f
                extractProgress = (extractProgress - h / EXTRACT_DURATION_SEC).coerceAtLeast(0f)
                inspectTargetYawDeg = 0f
                val yawStep = springStep(inspectYawDeg, inspectYawVelocity, 0f, YAW_STIFFNESS, YAW_DAMPING, h)
                inspectYawDeg = yawStep.first
                inspectYawVelocity = yawStep.second
                if (extractProgress <= 0.02f) {
                    liftProgress = (liftProgress - h / LIFT_DURATION_SEC).coerceAtLeast(0f)
                    if (liftProgress <= 0f) {
                        liftProgress = 0f
                        inspectYawDeg = 0f
                        inspectYawVelocity = 0f
                        tipAngleDeg = 0f
                        tipVelocity = 0f
                        mode = HopCrateMode.BROWSING
                    }
                }
                active = true
            }
            HopCrateMode.INSPECTING, HopCrateMode.EXTRACTING, HopCrateMode.READY_TO_LOAD -> {
                if (!dragActive) {
                    val yawStep = springStep(inspectYawDeg, inspectYawVelocity, inspectTargetYawDeg, YAW_STIFFNESS, YAW_DAMPING, h)
                    inspectYawDeg = yawStep.first
                    inspectYawVelocity = yawStep.second
                    if (abs(inspectYawDeg - inspectTargetYawDeg) < 0.12f && abs(inspectYawVelocity) < 0.5f) {
                        inspectYawDeg = inspectTargetYawDeg
                        inspectYawVelocity = 0f
                    } else {
                        active = true
                    }
                }
                val diff = extractTarget - extractProgress
                if (abs(diff) > 0.004f) {
                    val step = (h / EXTRACT_DURATION_SEC).coerceAtMost(abs(diff))
                    extractProgress = (extractProgress + if (diff > 0f) step else -step).coerceIn(0f, 1f)
                    active = true
                } else if (extractProgress != extractTarget) {
                    extractProgress = extractTarget
                }
                if (mode == HopCrateMode.EXTRACTING && extractProgress >= 0.98f) mode = HopCrateMode.READY_TO_LOAD
                if (mode == HopCrateMode.READY_TO_LOAD && extractProgress < 0.85f) mode = HopCrateMode.EXTRACTING
                if (mode == HopCrateMode.EXTRACTING && extractProgress <= 0.01f && extractTarget <= 0.01f) {
                    mode = HopCrateMode.INSPECTING
                }
            }
            HopCrateMode.BROWSING -> Unit
        }
        return active
    }

    /** Direct-manipulation crate browse drag; returns `true` when crossing onto a neighboring jacket (for haptic tick). */
    fun dragBrowse(deltaDeg: Float): Boolean {
        if (mode != HopCrateMode.BROWSING || albumKeys.isEmpty()) return false
        dragActive = true
        tipVelocity = 0f
        val next = tipAngleDeg + deltaDeg
        if (next >= HopPhysicalGeometry.COMMIT_TIP_DEG && selectedIndex < albumKeys.lastIndex) {
            selectedIndex++
            selectedAlbumKey = albumKeys[selectedIndex]
            generation++
            tipAngleDeg = (next - HopPhysicalGeometry.COMMIT_TIP_DEG).coerceIn(0f, 8f)
            return true
        }
        if (next <= -10f && selectedIndex > 0) {
            selectedIndex--
            selectedAlbumKey = albumKeys[selectedIndex]
            generation++
            tipAngleDeg = (HopPhysicalGeometry.COMMIT_TIP_DEG * 0.45f)
            return true
        }
        // Soft physical stop at crate boundaries (never wraps or escapes bounds).
        tipAngleDeg = next.coerceIn(if (selectedIndex == 0) 0f else -10f, HopPhysicalGeometry.MAX_TIP_DEG)
        return false
    }

    /** Releases crate browse gesture with momentum; commits one discrete step if flung past threshold. */
    fun releaseBrowse(velocityDegPerSec: Float): Boolean {
        dragActive = false
        if (mode != HopCrateMode.BROWSING || albumKeys.isEmpty()) return false
        val clampedVel = velocityDegPerSec.coerceIn(-240f, 240f)
        if ((tipAngleDeg >= HopPhysicalGeometry.COMMIT_TIP_DEG * 0.72f || clampedVel > 95f) && selectedIndex < albumKeys.lastIndex) {
            selectedIndex++
            selectedAlbumKey = albumKeys[selectedIndex]
            generation++
            tipAngleDeg = 4f
            tipVelocity = 0f
            return true
        }
        if ((tipAngleDeg <= -6f || clampedVel < -95f) && selectedIndex > 0) {
            selectedIndex--
            selectedAlbumKey = albumKeys[selectedIndex]
            generation++
            tipAngleDeg = 8f
            tipVelocity = 0f
            return true
        }
        tipVelocity = clampedVel * 0.35f
        return false
    }

    /** Controller D-pad / discrete step forward or backward with deterministic crate stops (`HOP-INP-002`). */
    fun stepBrowse(delta: Int): Boolean {
        if (mode != HopCrateMode.BROWSING || albumKeys.isEmpty() || delta == 0) return false
        val next = (selectedIndex + delta).coerceIn(0, albumKeys.lastIndex)
        if (next == selectedIndex) {
            tipAngleDeg = if (delta > 0) 5f else 0f
            return false
        }
        selectedIndex = next
        selectedAlbumKey = albumKeys[next]
        generation++
        tipAngleDeg = if (delta > 0) 14f else 8f
        tipVelocity = 0f
        return true
    }

    /** Lifts the currently selected jacket out of its crate slot into 3D inspection (`HOP-AUD-001`: never alters audio). */
    fun beginInspect(): Boolean {
        if (albumKeys.isEmpty() || selectedIndex !in albumKeys.indices) return false
        if (mode != HopCrateMode.BROWSING && mode != HopCrateMode.RETURNING) return false
        selectedAlbumKey = albumKeys[selectedIndex]
        generation++
        dragActive = false
        inspectYawDeg = 0f
        inspectTargetYawDeg = 0f
        inspectYawVelocity = 0f
        extractProgress = 0f
        extractTarget = 0f
        mode = HopCrateMode.LIFTING
        return true
    }

    /** Rotates the inspected rigid jacket around its vertical spine axis (`0°` front -> `90°` spine -> `180°` back). */
    fun dragInspectYaw(deltaDeg: Float) {
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        dragActive = true
        inspectYawVelocity = 0f
        inspectYawDeg = (inspectYawDeg + deltaDeg).coerceIn(-30f, 210f)
        inspectTargetYawDeg = inspectYawDeg
    }

    fun releaseInspectYaw(velocityDegPerSec: Float) {
        dragActive = false
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        val projected = inspectYawDeg + velocityDegPerSec.coerceIn(-220f, 220f) * 0.14f
        inspectTargetYawDeg = when {
            projected >= 90f -> 180f
            else -> 0f
        }
        inspectYawVelocity = velocityDegPerSec.coerceIn(-180f, 180f) * 0.25f
    }

    /** Flips cleanly between Front (0°) and Back (180°) via controller shoulder or button (`HOP-INP-002`). */
    fun toggleFlipBack() {
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        dragActive = false
        val toBack = inspectTargetYawDeg < 90f
        inspectTargetYawDeg = if (toBack) 180f else 0f
        if (toBack && extractTarget > 0.01f) {
            extractTarget = 0f
            mode = HopCrateMode.INSPECTING
        }
    }

    /** Slides the circular vinyl disc out of (or back into) the sleeve mouth along the sleeve's local plane (`HOP-PHY-005`). */
    fun toggleExtractDisc() {
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        dragActive = false
        if (extractTarget < 0.5f) {
            inspectTargetYawDeg = 0f
            extractTarget = 1f
            mode = HopCrateMode.EXTRACTING
        } else {
            extractTarget = 0f
            mode = HopCrateMode.EXTRACTING
        }
    }

    fun dragExtract(deltaNorm: Float) {
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        dragActive = true
        extractProgress = (extractProgress + deltaNorm).coerceIn(0f, 1f)
        extractTarget = extractProgress
        mode = if (extractProgress >= 0.95f) HopCrateMode.READY_TO_LOAD else HopCrateMode.EXTRACTING
    }

    fun releaseExtract() {
        dragActive = false
        if (mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) return
        extractTarget = if (extractProgress >= 0.45f) 1f else 0f
        mode = if (extractTarget >= 0.5f && extractProgress >= 0.95f) HopCrateMode.READY_TO_LOAD else HopCrateMode.EXTRACTING
    }

    /** Explicit playback load command (`HOP-AUD-001`): returns verified album key to drop onto the turntable. */
    fun commitLoadToTurntable(): String? {
        if (selectedAlbumKey.isBlank()) return null
        if (mode != HopCrateMode.INSPECTING && mode != HopCrateMode.EXTRACTING && mode != HopCrateMode.READY_TO_LOAD) {
            return null
        }
        val key = selectedAlbumKey
        dragActive = false
        mode = HopCrateMode.RETURNING
        extractTarget = 0f
        inspectTargetYawDeg = 0f
        return key
    }

    /** The explicit return button puts away both the disc and jacket without loading either. */
    fun returnToCrate() {
        if (mode == HopCrateMode.BROWSING) return
        dragActive = false
        extractTarget = 0f
        inspectTargetYawDeg = 0f
        mode = HopCrateMode.RETURNING
    }

    /** Deterministic Back / B unwinding (`HOP-INP-003`): returns true if consumed by the physical scene. */
    fun handleBack(): Boolean {
        dragActive = false
        return when (mode) {
            HopCrateMode.READY_TO_LOAD, HopCrateMode.EXTRACTING -> {
                if (extractTarget > 0.05f || extractProgress > 0.05f) {
                    extractTarget = 0f
                    mode = HopCrateMode.EXTRACTING
                } else {
                    mode = HopCrateMode.RETURNING
                }
                true
            }
            HopCrateMode.INSPECTING, HopCrateMode.LIFTING -> {
                mode = HopCrateMode.RETURNING
                true
            }
            HopCrateMode.RETURNING -> true
            HopCrateMode.BROWSING -> false
        }
    }

    fun cancelActiveGesture() {
        dragActive = false
        if (mode == HopCrateMode.INSPECTING || mode == HopCrateMode.EXTRACTING || mode == HopCrateMode.READY_TO_LOAD) {
            inspectTargetYawDeg = if (inspectYawDeg >= 90f) 180f else 0f
            if (mode == HopCrateMode.EXTRACTING) extractTarget = if (extractProgress >= 0.5f) 1f else 0f
        }
    }

    private fun springStep(x: Float, v: Float, target: Float, k: Float, c: Float, h: Float): Pair<Float, Float> {
        val a = -k * (x - target) - c * v
        val nv = v + a * h
        return (x + nv * h) to nv
    }

    private companion object {
        const val MAX_FRAME_DT = 0.05f
        const val SUBSTEP_DT = 1f / 120f
        const val TIP_STIFFNESS = 140f
        const val TIP_DAMPING = 22f
        const val YAW_STIFFNESS = 125f
        const val YAW_DAMPING = 21f
        const val LIFT_DURATION_SEC = 0.32f
        const val EXTRACT_DURATION_SEC = 0.36f
    }
}
