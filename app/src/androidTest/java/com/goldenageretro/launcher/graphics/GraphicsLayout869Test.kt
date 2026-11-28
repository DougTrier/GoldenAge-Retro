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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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

/** Real production panel and touch; local callbacks never inspect a package, launch an emulator or write a report. */
@RunWith(AndroidJUnit4::class)
class GraphicsLayout869Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val build = EmulatorBuild("org.ppsspp.ppsspp", "Fixture PPSSPP", "v1.20.4", 1, emptyList())
    private var picks = 0
    private var opens = 0
    private var reports = 0

    @Test
    fun packageInspectorIsReachableAndWholeWithoutPageScrolling() {
        show()
        ui.onNodeWithText(text(R.string.graphics550_gpu_heading), substring = true)
            .assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5_000) {
            ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() &&
                    (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
            } }
        }
        ui.onNodeWithText(text(R.string.graphics550_package_heading))
            .assertIsDisplayed().performTouchInput { click() }
        whole(R.string.graphics550_package_choose)
        ui.onNodeWithText(text(R.string.graphics550_package_choose)).performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, picks)
            assertEquals(0, opens)
            assertEquals(0, reports)
        }
    }

    @Test
    fun emulatorGuidanceAndReportActionsAreReachableWithoutPageScrolling() {
        show()
        ui.onNodeWithText(text(R.string.graphics550_gpu_heading), substring = true)
            .assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5_000) {
            ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() &&
                    (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
            } }
        }
        ui.onNodeWithText(text(R.string.graphics550_emulators_heading))
            .assertIsDisplayed().performTouchInput { click() }
        val open = ui.activity.getString(R.string.graphics550_open, build.label)
        val node = ui.onNodeWithContentDescription(open).assertIsDisplayed()
        assertEquals("Whole Open action", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        whole(R.string.graphics550_result_works)
        whole(R.string.graphics550_result_visual)
        whole(R.string.graphics550_result_slower)
        whole(R.string.graphics550_result_crashed)
        whole(R.string.graphics550_result_black)
        ui.runOnIdle { assertEquals(0, opens); assertEquals(0, reports) }
    }

    @Test
    fun inspectionCopySurvivesSectionNavigationWithoutAnotherPick() {
        val lines = listOf("Fixture package, version 1", text(R.string.graphics550_package_self_declared),
            "Fingerprint: fixture869")
        show(lines)
        section(R.string.graphics550_gpu_heading, R.string.graphics550_package_heading)
        whole(R.string.graphics550_package_choose)
        lines.forEach { wholeText(it) }
        section(R.string.graphics550_package_heading, R.string.graphics550_gpu_heading)
        section(R.string.graphics550_gpu_heading, R.string.graphics550_package_heading)
        lines.forEach { wholeText(it) }
        ui.runOnIdle { assertEquals(0, picks) }
    }

    @Test
    fun packageInspectionDoesNotWaitForGpuReading() {
        val line = "Fixture inspection already complete"
        show(listOf(line), readingGpu = true)
        section(R.string.graphics550_gpu_heading, R.string.graphics550_package_heading)
        whole(R.string.graphics550_package_choose)
        wholeText(line)
    }

    @Test
    fun failedReportKeepsTheDurableLastReportAndControlsVisible() {
        show(failedReport = true)
        section(R.string.graphics550_gpu_heading, R.string.graphics550_emulators_heading)
        wholeText(ui.activity.getString(R.string.graphics550_last_result,
            text(R.string.graphics550_result_works)))
        wholeText(text(R.string.graphics550_result_not_saved))
        whole(R.string.graphics550_result_works)
        whole(R.string.graphics550_result_black)
        ui.runOnIdle { assertEquals(0, reports) }
    }

    private fun section(from: Int, to: Int) {
        ui.onNodeWithText(ui.activity.getString(R.string.graphics869_dropdown, text(from)))
            .assertIsDisplayed().performTouchInput { click() }
        ui.waitUntil(5_000) {
            ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() &&
                    (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
            } }
        }
        ui.onNodeWithText(text(to)).assertIsDisplayed().performTouchInput { click() }
    }

    private fun wholeText(value: String) {
        val node = ui.onNodeWithText(value).assertIsDisplayed()
        val natural = node.getUnclippedBoundsInRoot()
        assertEquals("Full information text", natural.bottom.value - natural.top.value,
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun text(id: Int) = ui.activity.getString(id)

    private fun whole(id: Int) {
        val node = ui.onNodeWithText(text(id)).assertIsDisplayed()
        assertEquals("Whole action target", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun show(packageLines: List<String>? = null, readingGpu: Boolean = false, failedReport: Boolean = false) {
        val gpu = GpuObservation(Observed.Known("Fixture vendor"), Observed.Known("Fixture GPU"),
            Observed.Known("OpenGL ES 3.2, fixture system driver identity"),
            Observed.Known(VulkanFeatures((1 shl 22) or (3 shl 12), 0, 0, null)), Observed.Known("Fixture build"))
        val view = if (readingGpu) null else GraphicsView(gpu,
            listOf(GraphicsGuidance.EMULATORS.first() to build), true)
        val saved = if (failedReport) listOf(GraphicsReport(build.packageName, build.versionCode,
            "Fixture GPU", GraphicsResult.Works, 0)) else emptyList()
        val notices = if (failedReport) mapOf(build.packageName to text(R.string.graphics550_result_not_saved))
            else emptyMap()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.requiredSize(784.dp, 288.dp)) {
                        GraphicsPanel869(theme, view, saved, notices, packageLines,
                            onOpen = { opens++ }, onReport = { _, _ -> reports++ }, onChoosePackage = { picks++ })
                    }
                }
            }
        }
    }
}
