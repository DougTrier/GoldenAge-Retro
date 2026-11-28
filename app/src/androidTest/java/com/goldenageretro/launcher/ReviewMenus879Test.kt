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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual page, controlled public metadata only. Never confirms a real classification or scan. */
@RunWith(AndroidJUnit4::class)
class ReviewMenus879Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val owner = mutableStateOf<Any>(Any())
    private val picked = mutableListOf<NeedsReviewService.System>()
    private val files = listOf(
        NeedsReviewService.File("review879-a", "review879-a", "Example A.iso", "review879-root"),
        NeedsReviewService.File("review879-b", "review879-b", "Example B.iso", "review879-root"),
    )

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("review879-mode"))
    }

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    // INV-793: the whole group is a second choice under its games, and each game's Other system opens the same menu.
    @Test fun groupCandidatesUseABoundedCancelableMenu() {
        mount(false)
        clickText(ui.activity.resources.getQuantityString(R.plurals.review1121_all_same, 2, 2, "iso", "Examples"))
        wholeCancel()
    }

    @Test fun individualFileCandidatesUseABoundedCancelableMenu() {
        mount(false)
        ui.onAllNodesWithText(ui.activity.getString(R.string.review1121_other))[0].performScrollTo().performClick()
        wholeCancel()
    }

    @Test fun ignoredFileCandidatesUseABoundedCancelableMenu() {
        mount(true)
        click(R.string.ignored_show)
        click(R.string.ignored_is_game)
        click(R.string.review_choose)
        wholeCancel()
    }

    @Test fun selectionNeedsConfirmationAndDeliversTheExactSystemOnce() {
        val systems = listOf(NeedsReviewService.System("review879-first", "Same display name"),
            NeedsReviewService.System("review879-second", "Same display name"))
        mountPicker(systems, systems)
        clickText("Choose test system")
        ui.onAllNodesWithText("Same display name")[1].performScrollTo().performClick()
        assertEquals(emptyList<NeedsReviewService.System>(), picked)
        confirm()
        assertEquals(listOf(systems[1]), picked)
        ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel)).assertDoesNotExist()
    }

    @Test fun otherCancelAndOwnerReplacementDoNotApplyAnything() {
        val systems = NeedsReviewService.open(ui.activity.applicationContext).allSystems()
        mountPicker(systems.take(3), systems)
        clickText("Choose test system")
        click(R.string.review_other)
        wholeCancel()
        assertEquals(emptyList<NeedsReviewService.System>(), picked)
        clickText("Choose test system")
        ui.runOnIdle { owner.value = Any() }
        ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel)).assertDoesNotExist()
        assertEquals(emptyList<NeedsReviewService.System>(), picked)
    }

    @Test fun lastFullTableOptionIsReachableWithWholePinnedControls() {
        val systems = NeedsReviewService.open(ui.activity.applicationContext).allSystems()
        mountPicker(systems.take(3), systems)
        clickText("Choose test system")
        click(R.string.review_other)
        wholeCancel(close = false)
        clickText(systems.last().displayName)
        wholeCancel(close = false)
        val action = ui.onNodeWithText(ui.activity.getString(R.string.review879_apply)).assertIsDisplayed()
        val node = action.fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, .5f)
        assertEquals(emptyList<NeedsReviewService.System>(), picked)
        confirm()
        assertEquals(listOf(systems.last()), picked)
    }

    @Test fun anEarlierDraftConfirmationCannotApplyANewerSelection() {
        val first = NeedsReviewService.System("review879-first", "First system")
        val second = NeedsReviewService.System("review879-second", "Second system")
        ui.runOnIdle {
            val frame = Any()
            val picker = ReviewPicker879(frame)
            picker.open(ReviewMenu879(frame, "Choose", "Systems", null, listOf(first, second),
                listOf(first, second), "Use selected system")) { picked.add(it) }
            val options = requireNotNull(picker.opening)
            picker.select(options, options, frame, first)
            val earlierDraft = requireNotNull(picker.opening)
            picker.select(earlierDraft, earlierDraft, frame, second)
            picker.confirm(earlierDraft, earlierDraft, frame)
            assertEquals(emptyList<NeedsReviewService.System>(), picked)
            val current = requireNotNull(picker.opening)
            picker.confirm(current, current, frame)
            assertEquals(listOf(second), picked)
            picker.confirm(current, current, frame)
            assertEquals(listOf(second), picked)
        }
    }

    private fun confirm() {
        ui.onNodeWithText(ui.activity.getString(R.string.review879_apply)).assertIsDisplayed().performClick()
        ui.waitForIdle()
    }

    private fun click(id: Int) = clickText(ui.activity.getString(id))

    private fun clickText(text: String) {
        ui.onNodeWithText(text).performScrollTo().assertIsDisplayed().performClick()
        ui.waitForIdle()
    }

    private fun wholeCancel(close: Boolean = true) {
        val cancel = ui.onNodeWithText(ui.activity.getString(R.string.look872_cancel)).assertIsDisplayed()
        val node = cancel.fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, .5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, .5f)
        org.junit.Assert.assertTrue(node.size.height >= theme.metric(MetricRole.ACTION))
        if (close) cancel.performClick()
    }

    // These menu checks deliberately use the device window's actual density and font scale.
    private fun mountPicker(likely: List<NeedsReviewService.System>, all: List<NeedsReviewService.System>) {
        ui.activityRule.scenario.onActivity { it.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ReviewSystemPicker879(theme, ReviewMenu879(owner.value, "Choose test system", "Test systems",
                    null, likely, all, ui.activity.getString(R.string.review879_apply))) { picked.add(it) }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }

    private fun mount(ignored: Boolean) {
        val review = NeedsReviewService.open(ui.activity.applicationContext)
        val group = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved, "review879-root",
            "review879-folder", "iso", files, review.allSystems().take(3), "Examples")
        val snapshot = if (ignored) NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(),
            listOf(NeedsReviewService.IgnoredGroup("Document", files.take(1), listOf("iso"))))
        else NeedsReviewService.Snapshot(listOf(group), emptyList(), emptyList(), emptyList())
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 460.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Panel(theme) { NeedsReviewPanel(theme, review, null, ignored,
                            readReview = { NeedsReviewService.Load.Ready(snapshot) }) }
                    }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }
}
