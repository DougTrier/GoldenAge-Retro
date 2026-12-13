/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.apps.InlineDialogFrame
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Exercise the Manage dialog shell and the real Settings deck without touching an emulator or any controls. */
class SettingsDeckDialogTest {
    @get:Rule val ui = createComposeRule()

    @Test fun manageBlocksFromRequestUntilWindowDisposalAndRestoresFreshCategoryActions() {
        val bus = ThorDeckBus()
        val surface = CompanionSurface(null)
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val calls = mutableListOf<String>()
        val requested = mutableStateOf(false)
        val displayed = mutableStateOf(false)
        bus.activePage = Page.SETTINGS
        val original = ThorSettingsDeckState("DEVICE", "emulators", { calls += it }, { calls += "back" }, null)
        bus.settings = original
        ui.setContent {
            CompositionLocalProvider(
                LocalThorDeckBus provides bus,
                LocalCompanionSurface provides surface,
                LocalDensity provides Density(1f),
            ) {
                BindSettingsDeckDialog { requested.value }
                if (displayed.value) InlineDialogFrame(theme, onDismiss = { displayed.value = false }) { focus ->
                    Action("Keep my controls", theme, modifier = Modifier.focusRequester(focus)) {
                        displayed.value = false
                    }
                }
                Box(Modifier.requiredSize(538.dp, 420.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    ThorDualDeckContent(theme, bus)
                }
            }
        }
        val category = ui.onNodeWithText("Library and files")
        category.assertIsDisplayed()
        ui.runOnIdle {
            requested.value = true
            bus.settingsSlot.act { it.onSelectCategory("LIBRARY") }
            displayed.value = true
        }
        ui.onNodeWithText("Keep my controls").assertIsDisplayed()
        category.assertDoesNotExist()
        ui.runOnIdle {
            requested.value = false
            bus.settings = original.copy(onSelectCategory = { calls += "fresh:$it" })
        }
        category.assertDoesNotExist()
        ui.runOnIdle {
            assertFalse(bus.settingsActionsAvailable)
            bus.settingsSlot.act { it.onBackToSettings() }
            assertEquals(emptyList<String>(), calls)
        }
        ui.onNodeWithText("Keep my controls").performClick()
        category.assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(listOf("fresh:LIBRARY"), calls) }
    }
}
