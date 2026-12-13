/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryFavoriteState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-16, IA-17.
/**
 * Select mode, Select all, Add selected, Add all and the Favorite jobs panel as a person uses them (IMP-07.06; baselines
 * 266 and 274), over LibraryBulkScreenHarness's real scanned library. Every count is the store's; nothing is added until
 * the explicit Add or Resume; each test undoes and forgets what it added through the app and ends with the Favorites,
 * jobs and captures it started with.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkFavoritesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val screen = LibraryBulkScreenHarness(ui)

    @Before fun scanTheFixture() = screen.scanTheFixture()

    @After fun cleanUp() = screen.cleanUp()

    /**
     * INV-117, INV-118, INV-89, INV-96, INV-09: Select all offers and ticks exactly the games the store counts; the durable
     * draft outlives activity recreation and Done, which restore normal browsing and resume nothing; no tick, Select all
     * or restored draft adds a Favorite or starts a Favorite job (baseline 266: a persisted selection is inspection-only).
     */
    @Test fun selectAllTicksWhatTheStoreCountsAndAddsNoFavorite() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        try {
            val total = screen.total()
            val selectAll = screen.text(R.string.batch_select_all, screen.format(total))
            screen.waitFor("Select all with the store's count") { screen.onPage(selectAll) }
            screen.tick(0)
            val ticked = screen.selectedIds()
            assertEquals("a tick adds no Favorite", favorites, screen.favoriteIds())
            screen.recreate()
            assertFalse("recreation restores normal browsing, never Select mode", screen.selecting())
            assertEquals("a restored draft starts no Favorite job", jobs, screen.jobIds())
            screen.enterSelect()
            assertEquals("the draft outlived recreation", ticked, screen.selectedIds())
            screen.pressOnPage(selectAll)
            screen.waitFor("every shown game ticked, in the store and on the bar", LibraryBulkScreenHarness.JOB_MILLIS) {
                screen.draft().selectedCount == total && screen.onPage(screen.selectedLine(total))
            }
            screen.waitFor("Select all finished copying") { screen.onPage(selectAll) }
            assertFalse("a completed copy can be read", screen.onPage(screen.text(R.string.selection266_unavailable)))
            assertEquals("the draft holds exactly the store's shown games", screen.shownIds(), screen.selectedIds())
            assertEquals("Select all adds no Favorite", favorites, screen.favoriteIds())
            assertEquals("Select all starts no Favorite job", jobs, screen.jobIds())
            val made = screen.captures().filter { it.operationId !in captures }
            assertEquals("Select all sealed one capture of the whole view", listOf(LibraryCaptureState.Ready), made.map { it.state })
            assertEquals(total, made.single().capturedCount)
            // Done keeps the draft (baseline 266: Back/Exit retains it; Clear is separate).
            screen.leaveSelect()
            screen.enterSelect()
            assertEquals(total, screen.draft().selectedCount)
            screen.clearSelection()
            screen.forgetCaptures(made.map { it.operationId })
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }

    /**
     * INV-118, INV-89, INV-91, INV-95, INV-129: ticking adds nothing; Add selected adds exactly the ticked games; its job is
     * neither lost, duplicated nor run again by activity recreation; the panel shows the store's counts; Undo removes
     * exactly what it added; Forget job history asks first and Keep history, the focused default, keeps it (266, 274).
     */
    @Test fun addSelectedAddsOnlyTheTickedGamesAndUndoTakesThemBack() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        try {
            screen.tick(0)
            screen.tick(1)
            val ticked = screen.selectedIds()
            assertEquals("ticking adds no Favorite", favorites, screen.favoriteIds())
            screen.pressOnPage(screen.text(R.string.favorite266_add_selected))
            val job = screen.awaitNewJob(jobs) { it.state == LibraryFavoriteState.Complete }
            val capture = screen.captures().single { it.operationId == job.captureId }
            assertEquals("the job sealed exactly the ticked games", ticked, screen.targets(capture))
            assertEquals("the job's count is the draft's", screen.draft().selectedCount, job.expectedCount)
            screen.assertAdded(job, ticked, favorites)
            val added = screen.favoriteIds()
            assertEquals(favorites + ticked, added)
            screen.recreate()
            assertFalse(screen.selecting())
            assertEquals("the job is neither lost nor duplicated", jobs + job.jobId, screen.jobIds())
            assertEquals("the job did not run again", job, screen.job(job.jobId))
            assertEquals(added, screen.favoriteIds())
            screen.enterSelect()
            screen.openJobs()
            screen.selectJob(job.jobId)
            screen.jobShows(job.jobId, R.string.favorite266_complete) { it == job }
            assertTrue("the row counts what the store processed", screen.inPanel(screen.processedLine(job)))
            screen.pressInWindow(screen.text(R.string.favorite266_undo))
            val undone = screen.jobShows(job.jobId, R.string.favorite266_undone) { it.state == LibraryFavoriteState.Undone }
            assertEquals("Undo removed exactly this job's additions", job.counts.added, undone.counts.undone)
            assertEquals(favorites, screen.favoriteIds())
            screen.forgetJob(job.jobId, keepFirst = true)
            screen.waitFor("the forgotten line") { screen.inPanel(screen.text(R.string.favorite274_retired)) }
            screen.closeJobs()
            screen.forgetCaptures(listOf(capture.operationId))
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }

    /**
     * INV-118, INV-95, INV-91, INV-117, INV-09: Add all names the store's count of every shown game, adds each one not yet
     * a Favorite and counts the rest Already Favorite; its Undo removes only its own additions, so the game an earlier job
     * added stays until that job's own Undo (baseline 266: Undo preserves prior Favorites and later edits).
     */
    @Test fun addAllCountsEveryShownGameAndItsUndoKeepsAnEarlierJobsFavorite() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        try {
            screen.tick(0)
            val first = screen.selectedIds()
            screen.pressOnPage(screen.text(R.string.favorite266_add_selected))
            val earlier = screen.awaitNewJob(jobs) { it.state == LibraryFavoriteState.Complete }
            val afterEarlier = screen.favoriteIds()
            assertEquals(favorites + first, afterEarlier)
            // The job's own Favorite is a library change that resets the page (baseline 250); Add all is pressed on the
            // settled page, in Select again (root, API 37, 2026-10-10: pressed during that reset, its capture was cancelled
            // at 200 of 1,000 with nothing said; finding INV-425).
            runCatching { screen.waitFor("the page reset after its own change", 15_000) { !screen.selecting() } }
            if (!screen.selecting()) screen.enterSelect()
            val total = screen.total()
            val shown = screen.shownIds()
            assertEquals("the store's shown games are its count", total, shown.size.toLong())
            screen.pressOnPage(screen.text(R.string.favorite266_add_all, screen.format(total)))
            val all = screen.awaitNewJob(jobs + earlier.jobId, LibraryBulkScreenHarness.BULK_MILLIS) {
                it.state == LibraryFavoriteState.Complete
            }
            assertEquals("Add all sealed the count it named", total, all.expectedCount)
            val allCapture = screen.captures().single { it.operationId == all.captureId }
            assertEquals("Add all sealed every shown game", shown, screen.targets(allCapture))
            screen.assertAdded(all, shown, afterEarlier)
            assertEquals(afterEarlier + shown, screen.favoriteIds())
            screen.openJobs()
            screen.selectJob(all.jobId)
            screen.jobShows(all.jobId, R.string.favorite266_complete) { it == all }
            assertTrue(screen.inPanel(screen.processedLine(all)))
            screen.pressInWindow(screen.text(R.string.favorite266_undo))
            val undone = screen.jobShows(all.jobId, R.string.favorite266_undone, LibraryBulkScreenHarness.BULK_MILLIS) {
                it.state == LibraryFavoriteState.Undone
            }
            assertEquals(all.counts.added, undone.counts.undone)
            assertEquals("the earlier job's Favorite stays", afterEarlier, screen.favoriteIds())
            screen.selectJob(earlier.jobId)
            screen.jobShows(earlier.jobId, R.string.favorite266_complete) { it == earlier }
            screen.pressInWindow(screen.text(R.string.favorite266_undo))
            screen.jobShows(earlier.jobId, R.string.favorite266_undone) { it.state == LibraryFavoriteState.Undone }
            assertEquals(favorites, screen.favoriteIds())
            screen.forgetJob(all.jobId, keepFirst = false)
            screen.forgetJob(earlier.jobId, keepFirst = false)
            screen.closeJobs()
            screen.forgetCaptures(listOf(allCapture.operationId, earlier.captureId))
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }

    /**
     * INV-118, INV-90, INV-91, INV-95, INV-46, INV-129: a recorded Start without its Resume (what a process death between
     * them leaves) stays Paused and adds nothing while inspected; Resume shows Running only for the actual admitted run;
     * Cancel reaches that run while it waits for the shared four-job budget and nothing is written; a later Resume
     * processes the original targets; an Undo cancelled the same way is Undo paused, cannot be forgotten, and Resume Undo
     * removes exactly the additions (baselines 266, 274, 277).
     */
    @Test fun aRestoredJobWaitsForResumeAndCancelReachesARunWaitingForBudget() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        try {
            screen.tick(0)
            screen.tick(1)
            val ticked = screen.selectedIds()
            val capture = screen.captureByScrapeTitles()
            assertEquals(ticked, screen.targets(capture))
            assertEquals("a capture adds no Favorite", favorites, screen.favoriteIds())
            assertEquals("a capture starts no Favorite job", jobs, screen.jobIds())
            val job = screen.recordStartWithoutResume(capture)
            screen.openJobs()
            screen.selectJob(job.jobId)
            screen.jobShows(job.jobId, R.string.favorite266_paused) { it == job }
            assertTrue(screen.inPanel(screen.processedLine(job)))
            assertFalse("paused work is not forgotten", screen.inPanel(screen.text(R.string.favorite274_forget_history)))
            // Inspection grants nothing: no batch runs while the job is only shown.
            SystemClock.sleep(INSPECTION_MILLIS)
            assertEquals("an inspected job stays exactly as recorded", job, screen.job(job.jobId))
            assertEquals(favorites, screen.favoriteIds())
            BudgetHolders().use {
                screen.pressInWindow(screen.text(R.string.favorite266_resume))
                screen.jobShows(job.jobId, R.string.favorite266_running) {
                    it.executionId != null && it.counts == job.counts
                }
                assertEquals("an admitted run waiting for budget wrote nothing", favorites, screen.favoriteIds())
                screen.pressInWindow(screen.text(R.string.favorite266_cancel))
                screen.jobShows(job.jobId, R.string.favorite266_cancelled) {
                    it.state == LibraryFavoriteState.Cancelled && it.executionId == null
                }
            }
            screen.waitFor("the cancelled run ended", LibraryBulkScreenHarness.JOB_MILLIS) { screen.favoriteWorkIdle() }
            assertEquals("the run that waited processed nothing after Cancel", job.counts, screen.job(job.jobId)?.counts)
            assertEquals(favorites, screen.favoriteIds())
            screen.pressInWindow(screen.text(R.string.favorite266_resume))
            val complete = screen.jobShows(job.jobId, R.string.favorite266_complete) {
                it.state == LibraryFavoriteState.Complete
            }
            screen.assertAdded(complete, ticked, favorites)
            assertEquals(favorites + ticked, screen.favoriteIds())
            BudgetHolders().use {
                screen.pressInWindow(screen.text(R.string.favorite266_undo))
                screen.jobShows(job.jobId, R.string.favorite266_running) {
                    it.state == LibraryFavoriteState.UndoPaused && it.executionId != null && it.counts == complete.counts
                }
                screen.pressInWindow(screen.text(R.string.favorite266_cancel))
                screen.jobShows(job.jobId, R.string.favorite266_undo_paused) {
                    it.state == LibraryFavoriteState.UndoPaused && it.executionId == null
                }
                assertTrue(screen.inPanel(screen.text(R.string.favorite266_resume_undo)))
                assertFalse("owed Undo is protected recovery", screen.inPanel(screen.text(R.string.favorite274_forget_history)))
            }
            screen.waitFor("the cancelled Undo run ended", LibraryBulkScreenHarness.JOB_MILLIS) { screen.favoriteWorkIdle() }
            assertEquals("the Undo that waited removed nothing", complete.counts, screen.job(job.jobId)?.counts)
            assertEquals(favorites + ticked, screen.favoriteIds())
            screen.pressInWindow(screen.text(R.string.favorite266_resume_undo))
            val undone = screen.jobShows(job.jobId, R.string.favorite266_undone) { it.state == LibraryFavoriteState.Undone }
            assertEquals(complete.counts.added, undone.counts.undone)
            assertEquals(favorites, screen.favoriteIds())
            screen.forgetJob(job.jobId, keepFirst = true)
            screen.waitFor("the forgotten line") { screen.inPanel(screen.text(R.string.favorite274_retired)) }
            screen.closeJobs()
            screen.forgetCaptures(listOf(capture.operationId))
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }
}

/** How long a restored job is watched, only shown, to see that showing it starts nothing. */
private const val INSPECTION_MILLIS = 2_000L
