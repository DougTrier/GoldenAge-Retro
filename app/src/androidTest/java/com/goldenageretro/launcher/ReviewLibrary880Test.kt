/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual root navigation, controlled public review read only; no classification, scan or store operation. */
@RunWith(AndroidJUnit4::class)
class ReviewLibrary880Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var pixelsPerDp = 1f

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("review880-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun emptyReviewReturnsToLibraryThroughItsOwnAction() {
        val review = NeedsReviewService.open(ui.activity.applicationContext)
        val snapshot = NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
        ui.activityRule.scenario.onActivity { it.setContent {
            pixelsPerDp = LocalDensity.current.density
            FoundationShell(theme, review = review,
                reviewRead880 = { NeedsReviewService.Load.Ready(snapshot) }) { false }
        } }
        ui.waitUntil(15_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        tab(R.string.settings).assertIsDisplayed().performClick()
        val entry = ui.onNodeWithText(ui.activity.getString(R.string.review_title))
        runCatching { entry.performScrollTo() }
        entry.assertIsDisplayed().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.review_empty_title)).assertIsDisplayed()
        capture("review880-ready.png")
        val action = ui.onNodeWithText(ui.activity.getString(R.string.review880_library))
            .assertIsDisplayed().assertHasClickAction()
        val node = action.fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, .5f)
        assertTrue(node.size.height >= theme.metric(MetricRole.ACTION) * pixelsPerDp - 1)
        action.performClick()
        tab(R.string.library).assertIsSelected()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(ui.activity.getString(R.string.browser_search)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(ui.activity.getString(R.string.browser_search)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.review_empty_title)).assertDoesNotExist()
        capture("review880-library.png")
    }

    @Test fun compactEmptyActionIsWholeAndInvokesTheSuppliedRoute() {
        val calls = AtomicInteger()
        val ready = NeedsReviewService.Load.Ready(
            NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(), emptyList()))
        panel(ready, false, calls)
        val action = ui.onNodeWithText(ui.activity.getString(R.string.review880_library)).assertIsDisplayed()
        val node = action.fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, .5f)
        assertTrue(node.size.height >= theme.metric(MetricRole.ACTION))
        assertEquals(0, calls.get())
        action.performClick()
        assertEquals(1, calls.get())
    }

    @Test fun unavailableIgnoredAndNonemptyReviewDoNotOfferTheRoute() {
        val calls = AtomicInteger()
        val review = NeedsReviewService.open(ui.activity.applicationContext)
        val systems = review.allSystems().take(2)
        val file = NeedsReviewService.File("review880-file", "review880-file", "Example.iso", "review880-root")
        val group = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved, "review880-root", "review880-folder",
            "iso", listOf(file), systems, "Examples")
        val empty = NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
        val cases = listOf(
            Triple(NeedsReviewService.Load.NoLibrary, false, ui.activity.getString(R.string.review_scan_first)),
            Triple(NeedsReviewService.Load.Unavailable, false, ui.activity.getString(R.string.review_unavailable)),
            Triple(NeedsReviewService.Load.Ready(empty), true, ui.activity.getString(R.string.ignored_body)),
            Triple(NeedsReviewService.Load.Ready(empty.copy(unresolved = listOf(group))), false,
                ui.activity.resources.getQuantityString(R.plurals.review_need_system, 1, 1)),
            Triple(NeedsReviewService.Load.Ready(empty.copy(disputed = listOf(group.copy(
                kind = NeedsReviewService.Kind.Disputed, key = systems[0].platformId,
                headerSystems = systems.drop(1))))), false,
                ui.activity.resources.getQuantityString(R.plurals.review_disagreements, 1, 1)),
            Triple(NeedsReviewService.Load.Ready(empty.copy(mismatched = listOf(group.copy(
                kind = NeedsReviewService.Kind.Mismatch, key = systems[0].platformId,
                folderSystem = systems[1])))), false,
                ui.activity.resources.getQuantityString(R.plurals.review_mismatches, 1, 1)),
        )
        for ((state, ignored, marker) in cases) {
            panel(state, ignored, calls)
            ui.onNodeWithText(marker, substring = true).assertIsDisplayed()
            ui.onNodeWithText(ui.activity.getString(R.string.review880_library)).assertDoesNotExist()
        }
        assertEquals(0, calls.get())
    }

    private fun panel(load: NeedsReviewService.Load, ignored: Boolean, calls: AtomicInteger) {
        val review = NeedsReviewService.open(ui.activity.applicationContext)
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Panel(theme) { NeedsReviewPanel(theme, review, null, ignored,
                            readReview = { load }, onLibrary880 = { calls.incrementAndGet() }) }
                    }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }

    private fun tab(id: Int) = ui.onAllNodesWithText(ui.activity.getString(id)).filter(hasClickAction()).onFirst()

    private fun capture(name: String) {
        ui.waitForIdle()
        assertTrue(ui.runOnIdle { ui.activity.hasWindowFocus() })
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(ui.activity.cacheDir, name).outputStream().use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally { bitmap.recycle() }
    }
}
