/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Shared reduced-motion flag provided at the root of [FoundationShell] from Android's animator scale.
 * Defaults to false; becomes true automatically when reduced motion or test animation disabling is active.
 */
internal val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * Reactively observes Android's global reduced-motion preference (`ANIMATOR_DURATION_SCALE`) via both
 * a [ContentObserver] and [Lifecycle.Event.ON_RESUME] so toggling "Remove animations" takes effect immediately.
 */
@Composable
internal fun rememberReducedMotion(context: Context): Boolean {
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var reduced by remember(app) { mutableStateOf(reduceMotion(app)) }
    DisposableEffect(app, lifecycle) {
        val resolver = app.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = reduceMotion(app)
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val registered = try {
            resolver.registerContentObserver(uri, false, observer)
            true
        } catch (_: SecurityException) {
            false
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reduced = reduceMotion(app)
        }
        lifecycle.addObserver(lifecycleObserver)
        reduced = reduceMotion(app)
        onDispose {
            lifecycle.removeObserver(lifecycleObserver)
            if (registered) {
                try {
                    resolver.unregisterContentObserver(observer)
                } catch (_: SecurityException) {
                    // Ignored when resolver rejects teardown on restricted builds.
                }
            }
        }
    }
    return reduced
}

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
