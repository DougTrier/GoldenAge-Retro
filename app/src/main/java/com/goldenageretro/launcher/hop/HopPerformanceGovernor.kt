/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

/**
 * User-selectable graphics performance mode & adaptive quality governor for The Hop.
 *
 * Permanent performance regression invariants enforced across The Hop:
 * - `INV-HOP-PERF-001`: No pathological perspective clipping during continuous 3D rotation (`HopFullscreenMediaShowcase`).
 * - `INV-HOP-PERF-002`: No per-frame reconstruction of static lighting or equipment resources (`HopLowAngleStage`, `HopVuPlateCache`, `HopOverheadDeckCache`, `HopShowcaseOverheadLightVeil`).
 * - `INV-HOP-PERF-003`: No unsupported playlist files presented as playable audio tracks (`HopCrate.isAudio`).
 * - `INV-HOP-PERF-004`: Continuous audio playback during view transitions (`HopScreen`, `HopTurntable`).
 * - `INV-HOP-PERF-005`: No rendering regressions beyond device-specific performance budgets (`HopPerformanceGovernor`).
 * - `INV-HOP-PERF-006`: Repeated rotation through 90° and 270° must not cause rendering stalls or visible discontinuities (`safeShowcaseRotationY`).
 * - `INV-HOP-PERF-007`: Playlist and CUE files may be parsed as metadata if supported, but must never be passed to the audio decoder as tracks (`HopCrate.isAudio`, `HopCrate.loadCachedIndex`).
 */
internal enum class HopQualityMode(val label: String) {
    AUTO("Perf: Auto"),
    ULTRA_120("Perf: 120 FPS"),
    HIGH_60("Perf: 60 FPS"),
    BALANCED_60("Perf: Balanced"),
    BATTERY_30("Perf: 30 FPS"),
}

internal enum class HopReflectionTier { FULL, MEDIUM, LOW }
internal enum class HopShowcaseTier { FULL_SPOTLIGHT, CLEAN_3D, STATIC }

/** Concrete rendering parameters produced by [HopPerformanceGovernor] for the active quality tier. */
internal data class HopQualityProfile(
    val tierIndex: Int,
    val targetFps: Int,
    val vuRefreshHz: Int,
    val reflectionTier: HopReflectionTier,
    val showcaseTier: HopShowcaseTier,
) {
    val frameIntervalNs: Long get() = 1_000_000_000L / targetFps.coerceAtLeast(15)
    val vuIntervalNs: Long get() = 1_000_000_000L / vuRefreshHz.coerceAtLeast(10)
    val budgetMs: Float get() = 1000f / targetFps.coerceAtLeast(15)
}

/**
 * Deterministic hysteresis performance governor for The Hop (`HOP-PERF-002`).
 *
 * - In manual modes (`ULTRA_120`, `HIGH_60`, `BALANCED_60`, `BATTERY_30`), pins cleanly to the chosen tier.
 * - In `AUTO` mode, starts at `HIGH_60` (60 FPS full visual fidelity), measures smoothed frame time (EMA),
 *   and ONLY steps down after >= [STEP_DOWN_HOLD_SEC] continuous over-budget load, and ONLY steps back up
 *   after >= [STEP_UP_HOLD_SEC] continuous comfortable headroom (< 65% of budget) — preventing tier flapping.
 */
internal class HopPerformanceGovernor(
    initialMode: HopQualityMode = HopQualityMode.AUTO,
) {
    var mode: HopQualityMode = initialMode
        set(value) {
            if (field == value) return
            field = value
            autoTierIndex = DEFAULT_AUTO_TIER
            overBudgetSec = 0f
            headroomSec = 0f
            emaFrameMs = 10f
        }

    private var autoTierIndex: Int = DEFAULT_AUTO_TIER
    private var emaFrameMs: Float = 10f
    private var overBudgetSec: Float = 0f
    private var headroomSec: Float = 0f

    val activeProfile: HopQualityProfile
        get() = when (mode) {
            HopQualityMode.ULTRA_120 -> TIERS[0]
            HopQualityMode.HIGH_60 -> TIERS[1]
            HopQualityMode.BALANCED_60 -> TIERS[2]
            HopQualityMode.BATTERY_30 -> TIERS[3]
            HopQualityMode.AUTO -> TIERS[autoTierIndex.coerceIn(1, TIERS.lastIndex)]
        }

    val smoothedFrameMs: Float get() = emaFrameMs

    /** Feeds one measured frame render/interval sample (`frameMs`) and elapsed wall time (`dtSec`). */
    fun recordFrameSample(frameMs: Float, dtSec: Float): HopQualityProfile {
        if (!frameMs.isFinite() || !dtSec.isFinite()) return activeProfile
        val clampedMs = frameMs.coerceIn(1f, 250f)
        val dt = dtSec.coerceIn(0f, 0.5f)
        if (!emaFrameMs.isFinite()) emaFrameMs = 10f
        emaFrameMs = emaFrameMs * 0.85f + clampedMs * 0.15f
        if (mode != HopQualityMode.AUTO) return activeProfile

        val budget = TIERS[autoTierIndex].budgetMs
        val overloaded = emaFrameMs > budget * OVERLOAD_RATIO
        val plentyHeadroom = emaFrameMs < budget * HEADROOM_RATIO

        if (overloaded && autoTierIndex < TIERS.lastIndex) {
            overBudgetSec += dt
            headroomSec = 0f
            if (overBudgetSec >= STEP_DOWN_HOLD_SEC) {
                autoTierIndex++
                overBudgetSec = 0f
                headroomSec = 0f
            }
        } else if (plentyHeadroom && autoTierIndex > MIN_AUTO_TIER) {
            headroomSec += dt
            overBudgetSec = 0f
            if (headroomSec >= STEP_UP_HOLD_SEC) {
                autoTierIndex--
                headroomSec = 0f
                overBudgetSec = 0f
            }
        } else {
            overBudgetSec = (overBudgetSec - dt * 0.5f).coerceAtLeast(0f)
            headroomSec = (headroomSec - dt * 0.5f).coerceAtLeast(0f)
        }
        return activeProfile
    }

    fun cycleMode(): HopQualityMode {
        val next = HopQualityMode.entries[(mode.ordinal + 1) % HopQualityMode.entries.size]
        mode = next
        return next
    }

    companion object {
        const val STEP_DOWN_HOLD_SEC = 3.0f
        const val STEP_UP_HOLD_SEC = 8.0f
        const val OVERLOAD_RATIO = 1.18f
        const val HEADROOM_RATIO = 0.65f
        private const val MIN_AUTO_TIER = 1
        private const val DEFAULT_AUTO_TIER = 1

        val TIERS: List<HopQualityProfile> = listOf(
            HopQualityProfile(0, targetFps = 120, vuRefreshHz = 60, HopReflectionTier.FULL, HopShowcaseTier.FULL_SPOTLIGHT),
            HopQualityProfile(1, targetFps = 60, vuRefreshHz = 60, HopReflectionTier.FULL, HopShowcaseTier.FULL_SPOTLIGHT),
            HopQualityProfile(2, targetFps = 60, vuRefreshHz = 30, HopReflectionTier.MEDIUM, HopShowcaseTier.CLEAN_3D),
            HopQualityProfile(3, targetFps = 30, vuRefreshHz = 20, HopReflectionTier.LOW, HopShowcaseTier.CLEAN_3D),
        )
    }
}
