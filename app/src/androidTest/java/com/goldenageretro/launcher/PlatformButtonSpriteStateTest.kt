/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformButtonSpriteStateTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun theFirstFrameAfterSwitchingToStopUsesTheStopIcon() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(PlatformButtonStyle.isPolished(context)) { "Run with polished buttons enabled" }
        val record = checkNotNull(runBlocking { PlatformButtonSprites.load(context, "rec-dot") })
        val stop = checkNotNull(runBlocking { PlatformButtonSprites.load(context, "stop-dot") })
        val action = mutableStateOf("rec-dot")
        val frames = mutableListOf<Pair<String, ImageBitmap?>>()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val name = action.value
                val sprite = rememberPlatformButtonSprite(name)
                SideEffect { frames.add(name to sprite) }
            }
        }
        ui.runOnIdle {
            assertSame(record, frames.last().second)
            action.value = "stop-dot"
        }
        ui.runOnIdle {
            assertSame(stop, frames.first { it.first == "stop-dot" }.second)
        }
    }
}
