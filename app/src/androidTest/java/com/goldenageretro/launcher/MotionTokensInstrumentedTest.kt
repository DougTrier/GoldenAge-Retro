/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.GameLauncher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Compose runtime verification of [LocalReducedMotion] reactive propagation through [rememberFocusScale],
 * [rememberAnimatedColor], and [rememberAnimatedDp], plus [GameLauncher.close] idempotency.
 */
@RunWith(AndroidJUnit4::class)
class MotionTokensInstrumentedTest {
    @get:Rule val ui = createComposeRule()

    @Test fun localReducedMotionToggleUpdatesScaleColorAndDpWithoutLatching() {
        var reduced by mutableStateOf(true)
        var focused by mutableStateOf(true)
        var observedScale = 0f
        var observedColor = Color.Transparent
        var observedDp = (-1).dp

        ui.setContent {
            CompositionLocalProvider(LocalReducedMotion provides reduced) {
                val scale by rememberFocusScale(focused, MotionTokens.COVER_GRID_FOCUS_SCALE)
                val color by rememberAnimatedColor(if (focused) Color.Cyan else Color.Gray)
                val underline by rememberAnimatedDp(MotionTokens.tabUnderlineTarget(focused))
                observedScale = scale
                observedColor = color
                observedDp = underline
            }
        }
        ui.waitForIdle()
        assertEquals("reduced=true pins focus scale at 1f", 1f, observedScale, 0.0001f)
        assertEquals(Color.Cyan, observedColor)
        assertEquals(32.dp, observedDp)

        // Dynamically turning off reduced motion must immediately unlock focus scale (never latched to true).
        ui.runOnUiThread { reduced = false }
        ui.waitForIdle()
        assertEquals(MotionTokens.COVER_GRID_FOCUS_SCALE, observedScale, 0.001f)

        // Turning reduced motion back on snaps scale back to 1f immediately.
        ui.runOnUiThread { reduced = true; focused = false }
        ui.waitForIdle()
        assertEquals(1f, observedScale, 0.0001f)
        assertEquals(Color.Gray, observedColor)
        assertEquals(0.dp, observedDp)
    }

    @Test fun gameLauncherCloseIsIdempotentAndSafeWithUseBlock() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val launcher = GameLauncher.open(ctx)
        launcher.use {
            it.close()
        }
        launcher.close()
    }
}
