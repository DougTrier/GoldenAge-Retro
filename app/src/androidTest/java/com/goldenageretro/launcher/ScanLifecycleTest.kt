/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.filter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AV-03 for scanning (IMPLEMENTATION-BASELINE-41): a real scan of a folder the app was granted through the system
 * picker (ScanFixtureProvider, 1,000 generated cartridges), interrupted by rotation while it runs. The scan belongs to
 * the app's scan session, so it keeps running, is not started twice, finishes once and publishes.
 */
@RunWith(AndroidJUnit4::class)
class ScanLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val picker = FixturePicker(instrumentation)

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(id: Int) {
        ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst().scrollIfNeeded().performTouchInput { down(center); up() }
        ui.waitForIdle()
    }

    /** Leaves no fixture folder behind for other tests, whatever an earlier run left. */
    private fun removeFixtureFolders() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach { folders.remove(it.id) }
    }

    @Before fun clean() { removeFixtureFolders() }
    @After fun cleanUp() {
        ui.waitUntil(180_000) { !ScanSession.running.value }
        removeFixtureFolders()
    }

    private fun chooseFixtureFolder() {
        // The folder page is Settings → Game folders since the game browser became the Library (baseline 55).
        openGameFolders(ui)
        picker.chooseFixtureFolder { tap(R.string.add_folder) }
        ui.waitUntil(20_000) { shown(R.string.scan_games) }
    }

    @Test fun av03_aScanKeepsRunningThroughRotationAndFinishesOnce() {
        chooseFixtureFolder()
        // Flip 2 defect D1 (baseline 46): the picker's ready line and the readiness line said the same thing.
        assertTrue("the picker says the folder is ready", shown(R.string.folder_result_ready) || shown(R.string.folder_result_reconnected))
        // Concept R001: the library panel says what to do next once, in its own words (INV-167).
        // With a library stored from an earlier scan the line says so (INV-180); either way one line says to scan.
        assertEquals("one line says to scan", 1, ui.onAllNodesWithText(text(R.string.library_line_ready)).fetchSemanticsNodes().size +
            ui.onAllNodesWithText(text(R.string.library_line_stored)).fetchSemanticsNodes().size)
        val before = ScanSession.finished.value?.sequence ?: 0L
        tap(R.string.scan_games)
        // Android 13 and later ask once for the notification permission when the first scan starts (baseline 38). The
        // test declines, the path that must never block scanning.
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(20_000) { shown(R.string.stop_scan) }
        assertTrue("no folder can be added while the scan runs (baseline 43)", !shown(R.string.add_folder))
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        assertTrue("the scan is still running after rotation", ScanSession.running.value)
        assertTrue("the Library shows the running scan after rotation", shown(R.string.stop_scan))
        assertTrue("no second start is offered while it runs", !shown(R.string.scan_games))
        ui.waitUntil(180_000) { !ScanSession.running.value }
        val finished = requireNotNull(ScanSession.finished.value)
        assertEquals("one scan, finished once", before + 1, finished.sequence)
        assertTrue("it published the library: ${finished.status}", finished.status is LibraryScanStatus.Published)
        ui.waitForIdle()
        // D1: after a finished scan, nothing still says scanning has not started or asks to start one.
        assertTrue("no stale 'Scanning has not started'", !shown(R.string.folder_result_ready) && !shown(R.string.folder_result_reconnected))
        assertTrue("no stale 'Choose Scan games'", !shown(R.string.library_line_ready))
    }

    /**
     * Flip 2 defect D1 (baseline 46), without a rotation (which would discard the picker's line anyway): after a scan
     * finishes, nothing on the Library still says scanning has not started or asks to start one.
     */
    @Test fun d1_aFinishedScanLeavesNoLineSayingScanningHasNotStarted() {
        chooseFixtureFolder()
        val before = ScanSession.finished.value?.sequence ?: 0L
        tap(R.string.scan_games)
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(180_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        ui.waitForIdle()
        assertTrue("no stale 'Scanning has not started'", !shown(R.string.folder_result_ready) && !shown(R.string.folder_result_reconnected))
        assertTrue("no stale 'Choose Scan games'", !shown(R.string.library_line_ready))
    }

    /**
     * INV-176 (Odin, 2026-09-27): the stopped state promises Continue only when the next scan would carry the stopped scan's
     * prepared results. Stopped at once, during the folder walk, nothing was prepared: the Library says so and offers Scan
     * games, not Continue. Whatever phase the stop lands in, the words match what the next scan would carry.
     */
    @Test fun inv176_aStoppedScanPromisesContinueOnlyWhenWorkWasKept() {
        chooseFixtureFolder()
        val before = ScanSession.finished.value?.sequence ?: 0L
        tap(R.string.scan_games)
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(20_000) { shown(R.string.stop_scan) }
        ScanSession.stop(context)
        ui.waitUntil(60_000) { !ScanSession.running.value && (ScanSession.finished.value?.sequence ?: 0L) > before }
        val status = ScanSession.finished.value?.status
        // A Stop that lands after the files were read cancels the library update, which ends PublicationUncertain by
        // design (LibraryForegroundPublicationTest.cancelledWriterDoesNotClaimAnUnchangedOrPublishedLibrary); this case
        // needs the Stop while files are read (October 15, 2026: the fixture scan reached the update first on API 37).
        assertTrue("prerequisite: the Stop landed while files were read ($status)",
            status != LibraryScanStatus.PublicationUncertain)
        assertEquals(LibraryScanStatus.Stopped, status)
        ui.waitUntil(10_000) { shown(R.string.library_head_stopped) }
        val kept = runBlocking { ScanSession.controller(context).stoppedWorkKept() } == true
        if (kept) {
            assertTrue("work was kept: Continue is promised", shown(R.string.library_line_stopped) && shown(R.string.continue_scan))
        } else {
            assertTrue("nothing kept: it says so", shown(R.string.library_line_stopped_nothing))
            assertTrue("nothing kept: no Continue and no promise", !shown(R.string.continue_scan) && !shown(R.string.library_line_stopped))
            assertTrue("nothing kept: Scan games is offered", shown(R.string.scan_games))
        }
    }
}
