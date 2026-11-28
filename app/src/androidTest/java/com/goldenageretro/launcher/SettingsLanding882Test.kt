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
import android.view.inspector.WindowInspector
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual production Settings landing; controlled public counts, no provider, Android Home or store command. */
@RunWith(AndroidJUnit4::class)
class SettingsLanding882Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val actions = mutableListOf<String>()
    private var current = SettingsCategory882.LIBRARY
    private val context get() = ui.activity

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("landing882-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Composable private fun LandingContent(width: Int = 785, height: Int = 300, font: Float = 1f,
        highlight: String? = null) {
        CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                SettingsTiles(theme, { actions.add("home"); true }, null,
                    load = { NeedsReviewService.Load.Ready(NeedsReviewService.Snapshot(
                        emptyList(), emptyList(), emptyList(), emptyList())) },
                    highlight = highlight, accountLookup = false, onSection = { actions.add(it) })
            }
        }
    }

    private fun panel(width: Int = 785, height: Int = 300, font: Float = 1f, highlight: SettingsTileKey? = null) {
        current = highlight?.category882() ?: SettingsCategory882.LIBRARY
        ui.activityRule.scenario.onActivity { it.setContent { LandingContent(width, height, font, highlight?.key) } }
        ui.waitForIdle()
    }

    private fun anchor() = ui.onNodeWithText(
        context.getString(R.string.look872_dropdown, context.getString(current.label)))

    private fun choose(category: SettingsCategory882) {
        if (category == current) return
        awaitCategoryHost882()
        anchor().performScrollTo().assertIsDisplayed().performClick()
        awaitCategoryDialog882()
        ui.onAllNodesWithText(context.getString(category.label)).filter(hasClickAction()).onFirst()
            .performScrollTo().performClick()
        current = category
        awaitCategoryHost882()
        anchor().assertIsDisplayed()
    }

    private fun awaitCategoryDialog882() {
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
    }

    private fun awaitCategoryHost882() {
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }

    private fun tiles(category: SettingsCategory882) = SettingsTileKey.entries.filter {
        it.destination != null && it.category882() == category
    }

    private fun tile(key: SettingsTileKey) = ui.onAllNodesWithText(context.getString(key.destination!!.label))
        .filter(hasClickAction()).onFirst()

    private fun noScroll() {
        for (node in ui.onAllNodes(hasScrollAction()).fetchSemanticsNodes()) {
            if (node.config.contains(SemanticsProperties.VerticalScrollAxisRange)) {
                val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
                assertEquals("ordinary landing must fit without vertical scrolling", 0f, range.maxValue(), .5f)
            }
        }
    }

    private fun capture(name: String) {
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        File(context.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun ordinaryWideLandingDoesNotNeedScrolling() {
        panel()
        noScroll()
    }

    @Test fun allCategoriesFitAndEveryExistingTileKeepsItsExactAction() {
        panel()
        val seen = mutableSetOf<SettingsTileKey>()
        for (category in SettingsCategory882.entries) {
            choose(category)
            noScroll()
            // A group with one page opens it at once (INV-771, Doug 2026-11-03: "the card is blank"); any other
            // group's selection invokes nothing.
            val single = tiles(category).singleOrNull()
            if (single != null) {
                assertEquals("a one-page group opens its page", single.key, ui.runOnIdle { actions.last() })
                seen.add(single)
                assertEquals(seen.size, ui.runOnIdle { actions.size })
                capture("landing882-" + category.name + ".png")
                continue
            }
            assertEquals("category selection invokes nothing", seen.size, ui.runOnIdle { actions.size })
            for (key in tiles(category)) {
                val button = tile(key).assertIsDisplayed()
                val node = button.fetchSemanticsNode()
                assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
                assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, .5f)
                button.performClick()
                seen.add(key)
                assertEquals(key.key, ui.runOnIdle { actions.last() })
                assertEquals(seen.size, ui.runOnIdle { actions.size })
            }
            capture("landing882-" + category.name + ".png")
        }
        assertEquals(SettingsTileKey.entries.filter { it.destination != null }.toSet(), seen)
        assertEquals(22, seen.size) // BIOS files (baseline 1051) and Share Goldenage (baseline 1062) appended
    }

    @Test fun ordinaryWideTitlesNeverBreakInsideAnUnspacedWord() {
        panel()
        choose(SettingsCategory882.ONLINE)
        val title = context.getString(SettingsTileKey.RETRO_ACHIEVEMENTS.destination!!.label)
        val measured = mutableListOf<TextLayoutResult>()
        ui.onAllNodesWithText(title, useUnmergedTree = true).onFirst()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(measured) }
        assertEquals(1, measured.size)
        val layout = measured.single()
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line, visibleEnd = true)
            assertTrue("a whole title word must not split at $end", end >= title.length ||
                title[end - 1].isWhitespace() || title[end].isWhitespace())
        }
    }

    @Test fun highlightLandingsSelectTheirCategoryWithoutActivatingAnything() {
        for (key in listOf(SettingsTileKey.HOME, SettingsTileKey.SCRAPER, SettingsTileKey.RETRO_ACHIEVEMENTS)) {
            panel(highlight = key)
            anchor().assertIsDisplayed()
            tile(key).assertIsDisplayed()
            assertEquals(0, ui.runOnIdle { actions.size })
        }
    }

    @Test fun cancellingTheCategoryPickerPreservesThePageAndInvokesNothing() {
        panel()
        anchor().performClick()
        ui.onNodeWithText(context.getString(R.string.look872_cancel)).performClick()
        anchor().assertIsDisplayed()
        tile(SettingsTileKey.FOLDERS).assertIsDisplayed()
        assertEquals(0, ui.runOnIdle { actions.size })
    }

    @Test fun selectedCategoryRestoresThroughItsPublicSaveableRegistry() {
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var visible by mutableStateOf(true)
        ui.activityRule.scenario.onActivity { it.setContent {
            if (visible) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { LandingContent() }
        } }
        choose(SettingsCategory882.TOOLS)
        val saved = ui.runOnIdle { registry.performSave() }
        ui.runOnIdle { visible = false }
        ui.waitForIdle()
        ui.runOnIdle { registry = SaveableStateRegistry(saved) { true }; visible = true }
        anchor().assertIsDisplayed()
        tile(SettingsTileKey.BACKUP).assertIsDisplayed()
        assertEquals(0, ui.runOnIdle { actions.size })
    }

    @Test fun enlargedNarrowTextKeepsEveryCategoryTileReachable() {
        panel(width = 360, height = 640, font = 2f)
        var hadScroll = false
        for (category in SettingsCategory882.entries) {
            choose(category)
            for (key in tiles(category)) {
                val button = tile(key).performScrollTo().assertIsDisplayed()
                val node = button.fetchSemanticsNode()
                assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
            }
            hadScroll = hadScroll || ui.onAllNodes(hasScrollAction()).fetchSemanticsNodes().any { node ->
                node.config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                    node.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f
            }
        }
        assertTrue("large-text fallback actually exercised scrolling", hadScroll)
        // Only the one-page groups opened their page as they were chosen (INV-771).
        val onePage = SettingsCategory882.entries.mapNotNull { tiles(it).singleOrNull()?.key }
        assertEquals(onePage, ui.runOnIdle { actions.toList() })
    }
}
