/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral JVM verification of [MotionTokens] reduced-motion snapping and target bounds. */
class MotionTokensTest {

    @Test fun specUsesSnapUnderReducedMotionAndExactTweenOtherwise() {
        val reducedSpec = MotionTokens.spec<Float>(reduced = true, durationMs = MotionTokens.TAB_MS)
        assertTrue(reducedSpec is SnapSpec<Float>)

        val normalSpec = MotionTokens.spec<Float>(reduced = false, durationMs = MotionTokens.STATE_MS)
        assertTrue(normalSpec is TweenSpec<Float>)
        assertEquals(MotionTokens.STATE_MS, (normalSpec as TweenSpec<Float>).durationMillis)
    }

    @Test fun focusScaleTargetStaysAtUnityWhenUnfocusedOrReduced() {
        assertEquals(1f, MotionTokens.focusScaleTarget(focused = false, target = 1.028f, reduced = false), 0f)
        assertEquals(1f, MotionTokens.focusScaleTarget(focused = true, target = 1.028f, reduced = true), 0f)
        assertEquals(1f, MotionTokens.focusScaleTarget(focused = false, target = 1.028f, reduced = true), 0f)
        assertEquals(
            MotionTokens.COVER_GRID_FOCUS_SCALE,
            MotionTokens.focusScaleTarget(
                focused = true,
                target = MotionTokens.COVER_GRID_FOCUS_SCALE,
                reduced = false,
            ),
            0f,
        )
    }

    @Test fun tabUnderlineTargetExpandsOnlyWhenHighlighted() {
        assertEquals(0.dp, MotionTokens.tabUnderlineTarget(highlighted = false))
        assertEquals(32.dp, MotionTokens.tabUnderlineTarget(highlighted = true))
    }
}
