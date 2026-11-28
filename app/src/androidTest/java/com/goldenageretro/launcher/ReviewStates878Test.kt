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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.NeedsReviewService.Load
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Controlled public read results on the actual page; no classification, Undo, scan or store command. */
@RunWith(AndroidJUnit4::class)
class ReviewStates878Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val held = CompletableDeferred<Load>()
    private val ready = Load.Ready(NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(), emptyList()))
    private val shownReview = mutableStateOf<NeedsReviewService?>(null)

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("review878-mode"))
    }

    @After fun detach() {
        held.complete(Load.NoLibrary)
        ui.activityRule.scenario.onActivity { it.setContent { } }
    }

    @Test fun reviewLoadingNoticeIsWhole() = loading(false)
    @Test fun ignoredLoadingNoticeIsWhole() = loading(true)
    @Test fun reviewNoLibraryNoticeIsWhole() = noLibrary(false)
    @Test fun ignoredNoLibraryNoticeIsWhole() = noLibrary(true)
    @Test fun reviewUnavailableRetryIsWhole() = unavailable(false)
    @Test fun ignoredUnavailableRetryIsWhole() = unavailable(true)
    @Test fun reviewEmptyNoticeIsWhole() = empty(false)
    @Test fun ignoredEmptyNoticeIsWhole() = empty(true)

    @Test fun anOlderRetryCannotReplaceTheNewerReadyPage() {
        val calls = AtomicInteger()
        val returned = AtomicBoolean()
        mount(false) {
            when (calls.incrementAndGet()) {
                1 -> Load.Unavailable
                2 -> held.await().also { returned.set(true) }
                3 -> ready
                else -> error("No implicit read or retry is allowed")
            }
        }
        retry()
        ui.waitUntil(5_000) { calls.get() == 2 }
        retry()
        notice(R.string.review_empty_title)
        held.complete(Load.NoLibrary)
        ui.waitUntil(5_000) { returned.get() }
        ui.waitForIdle()
        notice(R.string.review_empty_title)
        ui.onNodeWithText(ui.activity.getString(R.string.review_scan_first)).assertDoesNotExist()
        assertEquals(3, calls.get())
    }

    @Test fun anOlderReadyRetryCannotHideTheCurrentIgnoredFailure() {
        val calls = AtomicInteger()
        val returned = AtomicBoolean()
        mount(true) {
            when (calls.incrementAndGet()) {
                1, 3 -> Load.Unavailable
                2 -> held.await().also { returned.set(true) }
                else -> error("No implicit read or retry is allowed")
            }
        }
        retry()
        ui.waitUntil(5_000) { calls.get() == 2 }
        retry()
        ui.waitUntil(5_000) { calls.get() == 3 }
        held.complete(ready)
        ui.waitUntil(5_000) { returned.get() }
        ui.waitForIdle()
        notice(R.string.review_unavailable)
        ui.onNodeWithText(ui.activity.getString(R.string.review_try_again)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.ignored_title, 0)).assertDoesNotExist()
        assertEquals(3, calls.get())
    }

    @Test fun aLateRetryFromTheReplacedReviewOwnerCannotPublish() {
        val calls = AtomicInteger()
        val returned = AtomicBoolean()
        mount(false) {
            when (calls.incrementAndGet()) {
                1 -> Load.Unavailable
                2 -> held.await().also { returned.set(true) }
                3 -> Load.NoLibrary
                else -> error("No implicit read or retry is allowed")
            }
        }
        retry()
        ui.waitUntil(5_000) { calls.get() == 2 }
        ui.runOnIdle { shownReview.value = NeedsReviewService.open(ui.activity.applicationContext) }
        notice(R.string.review_scan_first)
        held.complete(ready)
        ui.waitUntil(5_000) { returned.get() }
        ui.waitForIdle()
        notice(R.string.review_scan_first)
        ui.onNodeWithText(ui.activity.getString(R.string.review_empty_title)).assertDoesNotExist()
        assertEquals(3, calls.get())
    }

    private fun loading(ignored: Boolean) {
        mount(ignored) { held.await() }
        notice(R.string.review_checking)
        notice(R.string.review_ready_meanwhile)
    }

    private fun noLibrary(ignored: Boolean) {
        mount(ignored) { Load.NoLibrary }
        notice(R.string.review_scan_first)
    }

    private fun unavailable(ignored: Boolean) {
        val calls = AtomicInteger()
        mount(ignored) { calls.incrementAndGet(); Load.Unavailable }
        notice(R.string.review_unavailable)
        val node = ui.onNodeWithText(ui.activity.getString(R.string.review_try_again))
            .assertIsDisplayed().fetchSemanticsNode()
        assertTrue(node.size.height >= theme.metric(MetricRole.ACTION))
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        assertEquals(1, calls.get())
    }

    private fun empty(ignored: Boolean) {
        mount(ignored) { ready }
        if (ignored) {
            notice(R.string.ignored_title, 0)
            notice(R.string.ignored_body)
            notice(R.string.ignored_footer)
        } else {
            notice(R.string.review_empty_title)
            notice(R.string.review_empty_body)
        }
    }

    private fun retry() {
        ui.onNodeWithText(ui.activity.getString(R.string.review_try_again)).assertIsDisplayed().performClick()
    }

    private fun notice(id: Int, vararg args: Any) {
        val node = ui.onNodeWithText(ui.activity.getString(id, *args)).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
    }

    private fun mount(ignored: Boolean, read: suspend () -> Load) {
        val review = NeedsReviewService.open(ui.activity.applicationContext)
        shownReview.value = review
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Panel(theme) { NeedsReviewPanel(theme, shownReview.value ?: review, null, ignored, read) }
                    }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }
}
