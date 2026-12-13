/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No permission, display setting, game library or setup preference is touched. */
@RunWith(AndroidJUnit4::class)
class SetupScreenGateTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun unresolvedPairCannotStartTheWizardEarlyOrInterruptAfterSkip() {
        val router = ShellRouterState().apply { openSettingsSection("device-setup") }
        val surface = mutableStateOf(CompanionSurface(null, resolved = false))
        var starts = 0
        ui.setContent {
            CompositionLocalProvider(
                LocalCompanionSurface provides surface.value,
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    if (!setupScreenGate(theme, router, fresh = true)) {
                        DisposableEffect(Unit) {
                            starts++
                            onDispose { }
                        }
                    }
                }
            }
        }
        ui.runOnIdle {
            assertEquals(0, starts)
            assertFalse(router.offeredSetupScreens)
        }
        val skip = ui.activity.getString(R.string.setup_screen_skip)
        ui.onNodeWithText(skip, useUnmergedTree = true).assertIsDisplayed().assertWholeLabel(skip)
        ui.onNodeWithText(skip).assertHasClickAction().performClick()
        ui.runOnIdle {
            assertEquals(1, starts)
            surface.value = CompanionSurface(ui.activity.display, needsArrangement = true)
        }
        ui.runOnIdle {
            assertEquals("device-setup", router.section)
            assertEquals(1, starts)
        }
    }

    @Test fun refusedObservationOffersSkipWithoutOpeningAStore() {
        var skips = 0
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ScreenSetupPanel(
                    theme, observe = { throw SecurityException() },
                    openStore = { error("No display inventory") },
                    onSetupContinue = { saved, _ ->
                        assertNull(saved)
                        skips++
                    },
                )
            }
        }
        val skip = ui.activity.getString(R.string.setup_screen_skip)
        ui.onNodeWithText(skip).performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, skips) }
    }
}
