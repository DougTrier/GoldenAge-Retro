/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.view.WindowManager
import android.view.inspector.WindowInspector

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.hardware.GpuObservation
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.VulkanFeatures
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** New choice integration only: synthetic immutable views and local callbacks, no real app dispatch or store. */
@RunWith(AndroidJUnit4::class)
class GraphicsChoices869Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val gpu = GpuObservation(Observed.Known("Fixture vendor"), Observed.Known("Fixture GPU"),
        Observed.Known("OpenGL ES fixture"), Observed.Known(VulkanFeatures(1 shl 22, 0, 0, null)),
        Observed.Known("Fixture build"))
    private val pairs = GraphicsGuidance.EMULATORS.take(9).mapIndexed { index, entry ->
        entry to EmulatorBuild(entry.packageName, "Fixture emulator ${index + 1}", "1.20.4", 1, emptyList())
    }
    private var shown by mutableStateOf<GraphicsView?>(null)
    private var fontScale by mutableStateOf(1f)
    private val opened = mutableListOf<String>()
    private val reported = mutableListOf<Pair<String, GraphicsResult>>()

    @Test
    fun semanticSelectionOnlyChangesTheCardAndExplicitActionsUseThatBuild() {
        show()
        emulators()
        dropdown(pairs.first().second.label)
        ui.onNodeWithText(pairs[1].second.label).performClick()
        ui.onNodeWithText(marked(pairs[1].second.label)).assertIsDisplayed()
        ui.runOnIdle { assertEquals(emptyList<String>(), opened); assertEquals(0, reported.size) }
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.graphics550_open, pairs[1].second.label))
            .assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText(text(R.string.graphics550_result_works)).performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(listOf(pairs[1].second.packageName), opened)
            assertEquals(listOf(pairs[1].second.packageName to GraphicsResult.Works), reported)
        }
    }

    @Test
    fun replacingSnapshotAndReturningToTheSameInstanceCannotReviveAnOpening() {
        show()
        emulators()
        dropdown(pairs.first().second.label)
        val original = ui.runOnIdle { shown!! }
        ui.runOnIdle { shown = GraphicsView(gpu, pairs.take(1), true) }
        ui.onNodeWithText(text(R.string.view_close)).assertDoesNotExist()
        ui.runOnIdle { shown = original }
        ui.onNodeWithText(text(R.string.view_close)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, opened.size); assertEquals(0, reported.size) }
    }

    @Test
    fun enlargedTextKeepsCloseAndReportChoiceReachableForTheLastEmulator() {
        show(1.5f)
        emulators()
        dropdown(pairs.first().second.label)
        wholeClose()
        ui.onNodeWithText(pairs.last().second.label).performScrollTo()
            .performTouchInput { click() }
        ui.onNodeWithText(marked(pairs.last().second.label)).assertIsDisplayed()
        dropdown(text(R.string.graphics550_results_heading))
        wholeClose()
        ui.onNodeWithText(text(R.string.graphics550_result_crashed)).performScrollTo()
            .performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(0, opened.size)
            assertEquals(listOf(pairs.last().second.packageName to GraphicsResult.Crashed), reported)
        }
    }

    @Test
    fun densityChangeRetiresTheOpeningAndRetainsTheSelectedPackageIdentity() {
        show()
        emulators()
        dropdown(pairs.first().second.label)
        ui.onNodeWithText(pairs[1].second.label).performTouchInput { click() }
        dropdown(pairs[1].second.label)
        ui.runOnIdle { fontScale = 1.5f }
        ui.onNodeWithText(text(R.string.view_close)).assertDoesNotExist()
        ui.onNodeWithText(marked(pairs[1].second.label)).assertIsDisplayed()
        ui.onNodeWithText(marked(text(R.string.graphics550_results_heading))).assertIsDisplayed()
        ui.runOnIdle { assertEquals(0, opened.size); assertEquals(0, reported.size) }
    }

    @Test
    fun keyboardActivationOfInitiallyFocusedCloseCancelsWithoutDispatch() {
        show()
        emulators()
        dropdown(pairs.first().second.label)
        ui.onNodeWithText(text(R.string.view_close)).assertIsFocused().performKeyInput {
            keyDown(Key.Enter)
            keyUp(Key.Enter)
        }
        ui.onNodeWithText(text(R.string.view_close)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, opened.size); assertEquals(0, reported.size) }
    }

    private fun text(id: Int) = ui.activity.getString(id)
    private fun marked(value: String) = ui.activity.getString(R.string.graphics869_dropdown, value)

    private fun dropdown(value: String) {
        ui.onNodeWithText(marked(value)).assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5_000) {
            ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() &&
                    (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
            } }
        }
    }

    private fun emulators() {
        dropdown(text(R.string.graphics550_gpu_heading))
        ui.onNodeWithText(text(R.string.graphics550_emulators_heading)).assertIsDisplayed()
            .performTouchInput { click() }
    }

    private fun wholeClose() {
        val node = ui.onNodeWithText(text(R.string.view_close)).assertIsDisplayed()
        assertEquals("Whole pinned Close", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun show(scale: Float = 1f) {
        fontScale = scale
        shown = GraphicsView(gpu, pairs, true)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Box(Modifier.requiredSize(784.dp, 288.dp)) {
                        GraphicsPanel869(theme, shown, emptyList(), emptyMap(), null,
                            onOpen = { opened += it.packageName },
                            onReport = { build, result -> reported += build.packageName to result },
                            onChoosePackage = {})
                    }
                }
            }
        }
    }
}
