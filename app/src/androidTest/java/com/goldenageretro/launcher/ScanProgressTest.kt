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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ScanProgress
import com.goldenageretro.persistence.ScanProgressReader
import com.goldenageretro.persistence.ScanStep
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Live scan progress on the Library screen (IMPLEMENTATION-BASELINE-31). */
@RunWith(AndroidJUnit4::class)
class ScanProgressTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private fun present(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun walking(files: Long) = ScanProgress(ScanStep.Walking, files, 12, 3, null, null, "SNES")
    private fun preparing(done: Long) = ScanProgress(ScanStep.Preparing, 5161, 312, 0, done, 5473, null)

    @Test fun anEstimateNeedsTenSecondsAndOnePercentOfTheStep() {
        val start = StepStart(ScanStep.Preparing, 0, 0)
        assertNull("under 10 s", minutesLeftInStep(start, preparing(2000), 9_999))
        assertNull("under 1 %", minutesLeftInStep(start, preparing(50), 60_000))
        assertNull("no total, no estimate", minutesLeftInStep(StepStart(ScanStep.Walking, 0, 0), walking(900), 60_000))
        assertNull("a different step", minutesLeftInStep(StepStart(ScanStep.Walking, 0, 0), preparing(2000), 60_000))
        // 547 of 5,473 in one minute leaves 4,926 at the same rate: 9.0 minutes.
        assertEquals(9.0, requireNotNull(minutesLeftInStep(start, preparing(547), 60_000)), 0.01)
    }

    @Test fun walkingShowsCountsQueueAndFolderButNeverATotal() {
        val progress = AtomicReference(walking(1204))
        ui.activityRule.scenario.onActivity { it.setContent { Column { ScanProgressPanel(theme, { progress.get() }) } } }
        ui.waitUntil(5_000) { present("1,204") }
        assertTrue(present(context.getString(R.string.scan_step_walking)))
        assertTrue(present("12 folders"))
        assertTrue(present("3 folders still to check"))
        assertTrue(present(context.getString(R.string.scan_progress_now, "SNES")))
        assertTrue("no X of Y while walking", ui.onAllNodesWithText(" of ", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun preparingShowsXOfYAndAMeasuredEstimate() {
        val now = AtomicLong(1_000_000)
        val progress = AtomicReference(preparing(0))
        ui.activityRule.scenario.onActivity {
            it.setContent { Column { ScanProgressPanel(theme, { progress.get() }, clock = { now.get() }) } }
        }
        ui.waitUntil(5_000) { present("0 of 5,473") }
        assertTrue("no estimate before anything is measured",
            ui.onAllNodesWithText("About", substring = true).fetchSemanticsNodes().isEmpty())
        progress.set(preparing(547)); now.addAndGet(60_000)
        ui.waitUntil(5_000) { present("547 of 5,473") }
        // 9.005 minutes, rounded up: an "about" estimate never promises sooner than measured.
        ui.waitUntil(5_000) { present(context.resources.getQuantityString(R.plurals.scan_progress_left, 10, 10)) }
        // Concept R001's bar shows the same measured fraction: 547 of 5,473.
        val bar = ui.onAllNodes(androidx.compose.ui.test.hasProgressBarRangeInfo(
            androidx.compose.ui.semantics.ProgressBarRangeInfo(547f / 5473f, 0f..1f))).fetchSemanticsNodes()
        assertEquals("one bar at the measured fraction", 1, bar.size)
    }

    @Test fun aFirstScanShowsTheWholeScanTimeLeftFromMeasuredRates() {
        // 4 min 10 s left over every remaining stage (baseline 36), rounded up: never sooner than measured.
        val progress = AtomicReference(walking(900).copy(leftMillis = 250_000))
        ui.activityRule.scenario.onActivity { it.setContent { Column { ScanProgressPanel(theme, { progress.get() }) } } }
        ui.waitUntil(5_000) { present(context.resources.getQuantityString(R.plurals.scan_progress_total, 5, 5)) }
        assertTrue("the whole-scan line replaces the step line",
            ui.onAllNodesWithText("in this step", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun anUnmeasuredWalkShowsElapsedTimeUntilCountsAreAvailable() {
        val now = AtomicLong(1_000_000)
        val progress = AtomicReference(ScanProgress(ScanStep.Walking, 0, 0, 0, null, null, null))
        ui.activityRule.scenario.onActivity {
            it.setContent { Column { ScanProgressPanel(theme, { progress.get() }, clock = { now.get() }) } }
        }
        ui.waitForIdle()
        now.addAndGet(2_000)
        ui.waitUntil(5_000) { present(context.getString(R.string.scan_progress_elapsed, "00:02")) }
        assertTrue(!present(context.getString(R.string.scan_step_walking)))
        assertTrue(!present("0 files"))
        progress.set(walking(1204))
        ui.waitUntil(5_000) { present("1,204") }
    }

    @Test fun noPhaseOrBarIsShownWhileNoProgressIsReadable() {
        ui.activityRule.scenario.onActivity { it.setContent { Column { ScanProgressPanel(theme, { null }) } } }
        ui.waitForIdle()
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.scan_step_walking)).fetchSemanticsNodes().isEmpty())
        // No bar either: a bar is only ever a measured fraction, never an invented one.
        assertTrue(ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().isEmpty())
    }

    /**
     * INV-175: on the Odin (832×426 dp) the library panel is 384×322 dp. While a scan walks folders with a long current
     * folder name, the heading, progress and Stop scan all fit it at the normal text size, with Stop scan in view.
     */
    @Test fun theScanningStateFitsTheOdinsPanelWithStopInView() {
        val progress = walking(4869).copy(foldersChecked = 265, foldersQueued = 45,
            lastFolder = "Smash Court Tennis - Pro Tournament (USA) and a much longer folder name than usual")
        ui.activityRule.scenario.onActivity {
            it.setContent {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.requiredSize(384.dp, 322.dp).testTag("pane")) {
                    Pane(theme, context.getString(R.string.library_pane), androidx.compose.ui.Modifier.fillMaxSize(),
                        actions = { Action(context.getString(R.string.stop_scan), theme) {} }) {
                        Copy(context.getString(R.string.library_head_scanning), theme, size = com.goldenageretro.theme.MetricRole.HEAD)
                        ScanProgressPanel(theme, { progress })
                    }
                }
            }
        }
        ui.waitUntil(5_000) { present("4,869") }
        val pane = ui.onNodeWithTag("pane").fetchSemanticsNode().boundsInRoot
        // Unclipped: boundsInRoot would be clipped to the scrolling panel and hide an overflow.
        val node = ui.onNodeWithText(context.getString(R.string.stop_scan)).fetchSemanticsNode()
        val bottom = node.positionInRoot.y + node.size.height
        assertTrue("Stop scan ends at $bottom, inside the panel's ${pane.bottom}", bottom <= pane.bottom)
    }

    @Test fun anUnverifiedStopNeitherPromisesProgressNorSaysItWasLost() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false,
                        status = LibraryScanStatus.Stopped, files = null,
                        progress = ScanProgressReader.open(it), openReview = {})
                }
            }
        }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_line_stopped_unverified)) }
        assertTrue(present(context.getString(R.string.library_head_stopped)))
        assertTrue(!present(context.getString(R.string.library_line_stopped)))
        assertTrue(!present(context.getString(R.string.library_line_stopped_nothing)))
    }

    /** INV-167 (Odin, 2026-09-27): a stopped scan's heading says it stopped; the line below does not say it again. */
    @Test fun aStoppedScanSaysItStoppedOnce() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = true,
                        status = LibraryScanStatus.Stopped, files = null,
                        progress = ScanProgressReader.open(it), openReview = {})
                }
            }
        }
        val heading = context.getString(R.string.library_head_stopped)
        ui.waitUntil(5_000) { present(context.getString(R.string.library_line_stopped)) }
        assertEquals("said once", 1, ui.onAllNodesWithText(heading, substring = true).fetchSemanticsNodes().size)
    }

    /**
     * Found on the Odin (2026-09-27): after the app restarted, the Library said "Ready to scan" over a library of 38,310
     * entries, so it looked as if every game was gone. With no scan yet this session it shows the last scan's games.
     */
    @Test fun aStoredLibraryIsShownWhenNoScanHasRunYet() {
        val stored = LibraryBrowseSummary(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            completeScope = true, visibleCount = 4_779, unavailableCount = 0, unclassifiedCount = 0, updatePending = false, userStateEpoch = 1)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false, status = null, files = null,
                        progress = ScanProgressReader.open(it), openReview = {}, stored = stored)
                }
            }
        }
        val count = context.resources.getQuantityString(R.plurals.library_head_stored, 4_779, java.text.NumberFormat.getIntegerInstance().format(4_779))
        ui.waitUntil(5_000) { present(count) }
        assertTrue(present(context.getString(R.string.library_line_stored)))
        assertTrue("never 'Ready to scan' over a library that is there", !present(context.getString(R.string.library_head_ready)))
    }

    @Test fun aCompletedScanRefreshesLogicalGamesWithoutChangingItsActualFileCount() {
        val stored = androidx.compose.runtime.mutableStateOf<LibraryBrowseSummary?>(null)
        val upToDate = androidx.compose.runtime.mutableStateOf(false)
        val summary = LibraryBrowseSummary(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            completeScope = true, visibleCount = 1, unavailableCount = 0, unclassifiedCount = 0,
            updatePending = false, userStateEpoch = 1)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column {
                    val status = if (upToDate.value) LibraryScanStatus.UpToDate(3, 1, 0)
                        else LibraryScanStatus.Published(true, 3, 1, 0)
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false, status = status, files = 2,
                        progress = ScanProgressReader.open(activity), openReview = {}, stored = stored.value)
                }
            }
        }
        val raw = "3 games in 2 files · 1 unavailable"
        ui.waitUntil(5_000) { present(raw) }
        ui.runOnIdle { stored.value = summary }
        val logical = "1 game in 2 files · 0 unavailable"
        ui.waitUntil(5_000) { present(logical) }
        assertTrue("old raw game count must leave the screen", !present(raw))
        ui.runOnIdle { upToDate.value = true }
        ui.waitUntil(5_000) { present("1 game · no changes") }
    }

    @Test fun logicalSummaryNeverTurnsAnIncompleteScanIntoACompleteResult() {
        val status = LibraryScanStatus.Published(false, 3, 1, 2)
        val summary = LibraryBrowseSummary(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            completeScope = false, visibleCount = 1, unavailableCount = 0, unclassifiedCount = 0,
            updatePending = false, userStateEpoch = 1)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false, status = status, files = 2,
                        progress = ScanProgressReader.open(activity), openReview = {}, stored = summary)
                }
            }
        }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_head_partial)) }
        val games = context.resources.getQuantityString(R.plurals.library_count_games, 3, "3")
        assertTrue(present(context.getString(R.string.library_line_updated_game_count, games, "1")))
        assertTrue(present(context.resources.getQuantityString(R.plurals.library_need_system, 2, 2)))
        assertTrue(!present(context.getString(R.string.library_head_updated)))
        assertTrue(!present("1 game in 2 files · 0 unavailable"))
    }

    @Test fun aPlatformCheckNeverPresentsLibraryTotalsAsItsScanOrClaimsGlobalSuccess() {
        val status = androidx.compose.runtime.mutableStateOf<LibraryScanStatus>(LibraryScanStatus.UpToDate(3, 1, 0))
        val platform = androidx.compose.runtime.mutableStateOf<String?>("gameboy-advance")
        val name = SearchLibrary.systemName("gameboy-advance")
        val games = context.resources.getQuantityString(R.plurals.library_count_games, 3, "3")
        val total = context.getString(R.string.library_line_all_games, games, "1")
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false,
                        status = status.value, files = 2,
                        progress = ScanProgressReader.open(activity),
                        openReview = {}, platformId = platform.value)
                }
            }
        }
        fun checkHeading(@androidx.annotation.StringRes id: Int) {
            ui.waitUntil(5_000) { present(context.getString(id, name)) }
            assertTrue(present(total))
            assertTrue(!present(context.getString(R.string.library_head_updated)))
            assertTrue(!present(context.getString(R.string.library_head_up_to_date)))
            assertTrue(!present(context.getString(R.string.library_line_current_count, games)))
            assertTrue(!present(context.resources.getQuantityString(R.plurals.library_count_files, 2, "2")))
        }
        checkHeading(R.string.library_head_platform_unchanged)
        ui.runOnIdle { status.value = LibraryScanStatus.Published(false, 3, 1, 0) }
        checkHeading(R.string.library_head_platform_partial)
        ui.runOnIdle { status.value = LibraryScanStatus.Published(true, 3, 1, 0) }
        checkHeading(R.string.library_head_platform_updated)
        ui.runOnIdle { platform.value = null }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_head_updated)) }
        assertTrue(!present(total))
    }

    @Test fun restoredPartialViewDistinguishesAnUnavailableFolderFromAnEmptyLibrary() {
        val summary = androidx.compose.runtime.mutableStateOf(LibraryBrowseSummary(
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            completeScope = false, visibleCount = 0, unavailableCount = 0, unclassifiedCount = 0,
            updatePending = false, userStateEpoch = 1))
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column {
                    LibraryState(theme, scanning = false, firstRun = false, stopped = false, status = null,
                        files = null, progress = ScanProgressReader.open(activity),
                        openReview = {}, stored = summary.value)
                }
            }
        }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_line_stored_partial, "0")) }
        assertTrue(!present(context.getString(R.string.library_head_updated)))
        assertTrue(!present(context.getString(R.string.browser_empty_published)))
        ui.runOnIdle { summary.value = summary.value.copy(visibleCount = 7_394, unavailableCount = 308) }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_line_stored_partial, "308")) }
        ui.runOnIdle { summary.value = summary.value.copy(completeScope = true) }
        ui.waitUntil(5_000) { present(context.getString(R.string.library_line_stored_unavailable, "308")) }
        assertTrue(!present(context.getString(R.string.library_head_up_to_date)))
    }
}
