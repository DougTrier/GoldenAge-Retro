/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared reduced-motion flag provided at the root of [FoundationShell] from Android's animator scale.
 * Defaults to false; becomes true automatically when reduced motion or test animation disabling is active.
 */
internal val LocalReducedMotion = staticCompositionLocalOf { false }

/** Canonical console-grade micro-interaction durations and curves honoring [LocalReducedMotion]. */
internal object MotionTokens {
    const val FOCUS_MS = 120
    const val TAB_MS = 140
    const val STATE_MS = 150
    const val CARD_FOCUS_SCALE = 1.018f
    const val BUTTON_FOCUS_SCALE = 1.02f
    const val COVER_GRID_FOCUS_SCALE = 1.028f

    /** Returns an instant [snap] spec under reduced motion, or a crisp [tween] curve otherwise. */
    fun <T> spec(reduced: Boolean, durationMs: Int = FOCUS_MS): AnimationSpec<T> =
        if (reduced) snap() else tween(durationMs, easing = FastOutSlowInEasing)

    /** Target visual scale for a focused surface; always 1f under reduced motion. */
    fun focusScaleTarget(focused: Boolean, target: Float, reduced: Boolean): Float =
        if (focused && !reduced) target else 1f

    /** Target underline width for an active or focused header tab. */
    fun tabUnderlineTarget(highlighted: Boolean): Dp = if (highlighted) 32.dp else 0.dp
}

/** Smoothly animates a focus scale factor applied strictly via `graphicsLayer` (zero layout change). */
@Composable
internal fun rememberFocusScale(
    focused: Boolean,
    target: Float = MotionTokens.CARD_FOCUS_SCALE,
): State<Float> {
    val reduced = LocalReducedMotion.current
    return animateFloatAsState(
        targetValue = MotionTokens.focusScaleTarget(focused, target, reduced),
        animationSpec = MotionTokens.spec(reduced, MotionTokens.FOCUS_MS),
        label = "focus-scale",
    )
}

/** Smoothly animates a surface, border, or ink color while snapping immediately under reduced motion. */
@Composable
internal fun rememberAnimatedColor(
    target: Color,
    durationMs: Int = MotionTokens.FOCUS_MS,
): State<Color> {
    val reduced = LocalReducedMotion.current
    return animateColorAsState(
        targetValue = target,
        animationSpec = MotionTokens.spec(reduced, durationMs),
        label = "animated-color",
    )
}

/** Smoothly animates a Dp token (such as a tab indicator width) while snapping under reduced motion. */
@Composable
internal fun rememberAnimatedDp(
    target: Dp,
    durationMs: Int = MotionTokens.TAB_MS,
): State<Dp> {
    val reduced = LocalReducedMotion.current
    return animateDpAsState(
        targetValue = target,
        animationSpec = MotionTokens.spec(reduced, durationMs),
        label = "animated-dp",
    )
}
