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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryClearResult
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real clear-page renderer in its production Panel; no original library or destructive command. */
@RunWith(AndroidJUnit4::class)
class AdvancedLayout877Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val mutations = AtomicInteger()
    private val fontScale = mutableFloatStateOf(1f)

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("advanced877-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun ordinaryClearControlsAreWholeAndTheFullOptionIsReadable() {
        mount(false)
        option()
        action(R.string.clear_hold)
        assertEquals(0, mutations.get())
    }

    @Test fun availableUndoAndHoldAreWholeWithoutPageScrolling() {
        mount(true)
        ui.waitUntil(5_000) {
            ui.onAllNodes(androidx.compose.ui.test.hasText(ui.activity.getString(R.string.clear_undo)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        option()
        action(R.string.clear_hold)
        action(R.string.clear_undo)
        assertEquals(0, mutations.get())
    }

    @Test fun forgetChoiceSurvivesEnlargedReaderAndReturnWithoutACommand() {
        mount(true)
        ui.onNodeWithText(ui.activity.getString(R.string.clear_forget)).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.clear_keeps_forget)).assertExists()
        ui.runOnIdle { fontScale.floatValue = 2f }
        val hold = ui.onNodeWithText(ui.activity.getString(R.string.clear_hold)).performScrollTo()
            .assertIsDisplayed().fetchSemanticsNode()
        assertEquals(hold.size.height.toFloat(), hold.boundsInRoot.height, 0.5f)
        ui.onNodeWithText(ui.activity.getString(R.string.clear_keeps_forget)).assertExists()
        ui.runOnIdle { fontScale.floatValue = 1f }
        option()
        action(R.string.clear_hold)
        action(R.string.clear_undo)
        assertEquals(0, mutations.get())
    }

    @Test fun failedSyntheticClearKeepsTheFailureAndFullUndoVisible() {
        mount(true)
        val hold = ui.onNodeWithText(ui.activity.getString(R.string.clear_hold))
        hold.performTouchInput { down(center) }
        try {
            // The production hold reads actual uptime; advancing only virtual frames cannot confirm it.
            Thread.sleep(2_200)
            ui.mainClock.advanceTimeBy(64)
            ui.waitUntil(5_000) { mutations.get() == 2 }
        } finally { hold.performTouchInput { up() } }
        ui.onNodeWithText(ui.activity.getString(R.string.clear_failed)).assertIsDisplayed()
        action(R.string.clear_hold)
        action(R.string.clear_undo)
        assertEquals(2, mutations.get()) // One controlled scan-stop and one failed controlled clear; no real store.
    }

    @Test fun manualAdvancedUsesAFiniteViewportWithFullControls() {
        mount(true, manual = true)
        option()
        action(R.string.clear_hold)
        action(R.string.clear_undo)
        action(R.string.workspace_settings_back)
        assertEquals(0, mutations.get())
    }

    @Test fun defaultCheckCallersKeepTheirSingleLineTarget() {
        val label = "A long public fixture name ".repeat(12)
        host { Check(label, null, false, theme) { } }
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.single().lineCount)
        assertTrue(results.single().hasVisualOverflow)
        val node = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
    }

    private fun option() {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(ui.activity.getString(R.string.clear_forget), useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.size)
        assertFalse("The full destructive option must be readable", results.single().hasVisualOverflow)
    }

    private fun action(label: Int) {
        val node = ui.onNodeWithText(ui.activity.getString(label)).assertIsDisplayed().fetchSemanticsNode()
        assertTrue("Minimum action: ${ui.activity.getString(label)}",
            node.size.height >= theme.metric(MetricRole.ACTION))
        assertEquals("Full action: ${ui.activity.getString(label)}",
            node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
    }

    private fun mount(undo: Boolean, manual: Boolean = false) {
        val choices = object : ClearChoices {
            override suspend fun undoAvailable() = undo
            override suspend fun clear(forgetChoices: Boolean): LibraryClearResult {
                mutations.incrementAndGet(); return LibraryClearResult.Failed
            }
            override suspend fun undo(): Boolean { mutations.incrementAndGet(); return false }
        }
        host(manual) { ClearDatabasePanel(theme, choices) { mutations.incrementAndGet() } }
    }

    private fun host(manual: Boolean = false, content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale.floatValue)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) {
                    if (manual) ManualSettingsViewport(theme, "advanced", { }) { Panel(theme) { content() } }
                    else Panel(theme) { content() }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }
}
