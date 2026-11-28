/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.keys.AccountEntry875
import com.goldenageretro.launcher.keys.AccountPageLayout
import com.goldenageretro.launcher.storage.StorageColumns873
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Nonsecret empty presentation slots only. Never captures a secret field or clears a secure-window flag. */
@RunWith(AndroidJUnit4::class)
class ConnectedTheme875Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(mapOf("metric.glassOpacity" to "0.6")).theme

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals(0, ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        assertEquals(0.6f, theme.metric(MetricRole.GLASS), 0.0001f)
    }
    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun accountPanelsHonorTheEditedGlassOpacity() {
        mount(account = true)
        pixels(theme.ink(ColorRole.SURFACE).copy(alpha = 0.6f).compositeOver(Color.Blue))
    }

    @Test fun ordinarySolidCardsKeepTheirSurfaceColor() {
        mount(account = false)
        pixels(theme.ink(ColorRole.SURFACE).compositeOver(Color.Blue))
    }

    private fun pixels(expected: Color) {
        val map = ui.onNodeWithTag("theme875-frame").captureToImage().toPixelMap()
        for ((x, y) in listOf(100 to 100, 600 to 60)) {
            val actual = map[x, y]
            assertEquals("red at $x,$y", expected.red, actual.red, 0.02f)
            assertEquals("green at $x,$y", expected.green, actual.green, 0.02f)
            assertEquals("blue at $x,$y", expected.blue, actual.blue, 0.02f)
        }
    }

    private fun mount(account: Boolean) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 300.dp).background(Color.Blue).testTag("theme875-frame")) {
                    if (account) AccountPageLayout(theme, "Account", "Details", AccountEntry875(
                        information = { Box(Modifier.fillMaxWidth().height(60.dp)) },
                        fields = { Box(Modifier.fillMaxWidth().height(80.dp)) }), actions = {}, details = {})
                    else StorageColumns873(theme,
                        information = { Box(Modifier.fillMaxWidth().height(180.dp)) },
                        controls = { Box(Modifier.fillMaxWidth().height(80.dp)) })
                }
            }
        } }
        ui.waitForIdle()
    }
}
