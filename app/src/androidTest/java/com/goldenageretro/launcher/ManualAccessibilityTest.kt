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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Manual controls, local callbacks only. The tests never open Android settings or change the device. */
@RunWith(AndroidJUnit4::class)
class ManualAccessibilityTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun compactRtlChaptersExposeSelectionAndKeepCloseReachableAtDoubleTextSize() {
        val chosen = mutableStateOf("manual.emulator_capabilities")
        var closed = false
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    ManualChaptersContent(
                        theme, rememberManualCuratedChapters(), chosen.value, { chosen.value = it }, { closed = true },
                    )
                }
            }
        }
        val heading = context.getString(R.string.deck_manual_chapters_sub)
        assertReadable(heading)
        assertTrue(SemanticsProperties.Heading in ui.onNodeWithText(heading).fetchSemanticsNode().config)
        val first = context.getString(R.string.manual_ch_emulator_capabilities)
        val last = context.getString(R.string.manual_ch_arrange)
        assertReadable(first)
        ui.onNodeWithText(first).assertIsSelected()
        ui.onNodeWithText(last).assertIsNotSelected()
        activate(R.string.manual_ch_arrange)
        ui.runOnIdle { assertEquals("manual.arrange", chosen.value) }
        ui.onNodeWithText(first).assertIsNotSelected()
        ui.onNodeWithText(last).assertIsSelected()
        activate(R.string.view_close)
        ui.runOnIdle { assertTrue(closed) }
    }

    @Test fun phoneSettingsTilesHaveOnlyTheirSpokenLabelAndKeepAllActionsAtDoubleTextSize() {
        val actions = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(280.dp, 440.dp)) {
                    ManualSettingsViewport(theme, "", {}, glassFrame = true) {
                        ManualWorkspaceSettingsPanel(theme, { actions += "home"; true }) { actions += it }
                    }
                }
            }
        }
        for (id in listOf(R.string.system_home, R.string.arrange_title, R.string.voice_title, R.string.advanced)) {
            activate(id)
        }
        ui.runOnIdle { assertEquals(listOf("home", "arrange", "voice", "advanced"), actions) }
    }

    private fun activate(id: Int) {
        val label = context.getString(id)
        val button = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        val node = button.fetchSemanticsNode()
        assertEquals(label, Role.Button, node.config[SemanticsProperties.Role])
        assertEquals(label, listOf(label), node.config[SemanticsProperties.Text].map { it.text })
        assertTrue(label, node.size.height >= 48 && node.size.width >= 48)
        assertEquals(label, node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(label, node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        assertReadable(label)
        button.performTouchInput { click() }
    }

    private fun assertReadable(label: String) {
        ui.onNodeWithText(label, useUnmergedTree = true).assertWholeLabel(label)
    }
}
