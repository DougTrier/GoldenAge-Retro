/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryCaptureUse
import com.goldenageretro.persistence.LibraryFavoriteState
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Capture history panel of Select mode as a person uses it (IMP-07.06; baseline 276), over LibraryBulkScreenHarness's
 * real scanned library: the store's captures of this query and their counts, 48 to a page, Forget asked first, and its
 * refusals said as they are. Each test forgets the captures it made through the panel and changes no Favorite or draft.
 */
@RunWith(AndroidJUnit4::class)
class CaptureHistoryScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val screen = LibraryBulkScreenHarness(ui)

    @Before fun scanTheFixture() = screen.scanTheFixture()

    @After fun cleanUp() = screen.cleanUp()

    /**
     * INV-90, INV-91, INV-117, INV-129: the panel lists the store's captures of this query with their counts; Forget asks
     * first with Keep history focused, and Keep history keeps the capture; a confirmed Forget removes only that capture,
     * says so, and leaves the other capture, the draft and every Favorite unchanged (baseline 276).
     */
    @Test fun historyShowsTheStoresCapturesAndForgetRemovesOnlyTheConfirmedOne() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        try {
            screen.tick(0)
            val one = screen.captureByScrapeTitles()
            screen.tick(1)
            val two = screen.captureByScrapeTitles()
            val draft = screen.draft()
            screen.openHistory()
            for (capture in listOf(one, two)) {
                assertTrue("capture ${capture.operationId}'s row shows the store's counts", screen.captureRowShown(capture))
                screen.selectCapture(capture.operationId)
                screen.captureShows(capture)
            }
            screen.selectCapture(one.operationId)
            screen.askToForgetCapture(one.operationId)
            screen.pressInWindow(screen.text(R.string.capture276_cancel_confirm))
            screen.waitFor("the capture kept, its question gone") {
                !screen.inPanel(screen.text(R.string.capture276_confirm_prompt)) && one.operationId in screen.captureIds()
            }
            screen.confirmForgetCapture(one.operationId)
            screen.waitFor("the forgotten capture gone from the store and said so") {
                one.operationId !in screen.captureIds() && screen.inPanel(screen.text(R.string.capture276_retired))
            }
            assertTrue("the other capture stays", two.operationId in screen.captureIds())
            assertTrue(screen.captureRowShown(two))
            assertEquals("Forget leaves the draft", draft, screen.draft())
            assertEquals("Forget leaves every Favorite", favorites, screen.favoriteIds())
            screen.selectCapture(two.operationId)
            screen.confirmForgetCapture(two.operationId)
            screen.waitFor("the second capture forgotten") { two.operationId !in screen.captureIds() }
            if (captures.isEmpty()) screen.waitFor("the empty history line") { screen.inPanel(screen.text(R.string.capture276_empty)) }
            screen.closeHistory()
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }

    /**
     * INV-90, INV-91, INV-118: Forget of a capture another operation is using is refused as busy, and of a capture a
     * Favorite job still references is refused as referenced; each refusal is said as it is and the capture stays. Once
     * the job is cancelled and forgotten through its own panel, the same Forget succeeds (baseline 276).
     */
    @Test fun forgetRefusesACaptureInUseOrReferencedAndSaysWhy() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        var lease: LibraryCaptureUse? = null
        try {
            screen.tick(0)
            val capture = screen.captureByScrapeTitles()
            screen.openHistory()
            screen.selectCapture(capture.operationId)
            screen.captureShows(capture)
            lease = screen.useCapture(capture)
            screen.confirmForgetCapture(capture.operationId)
            screen.waitFor("the busy refusal") { screen.inPanel(screen.text(R.string.capture276_busy)) }
            assertTrue("a capture in use stays", capture.operationId in screen.captureIds())
            lease.close()
            lease = null
            val job = screen.recordStartWithoutResume(capture)
            screen.confirmForgetCapture(capture.operationId)
            screen.waitFor("the referenced refusal") { screen.inPanel(screen.text(R.string.capture276_referenced)) }
            assertTrue("a referenced capture stays", capture.operationId in screen.captureIds())
            assertFalse("a refusal never reads as forgotten", screen.inPanel(screen.text(R.string.capture276_retired)))
            assertEquals("no refusal adds a Favorite", favorites, screen.favoriteIds())
            screen.closeHistory()
            screen.openJobs()
            screen.selectJob(job.jobId)
            screen.jobShows(job.jobId, R.string.favorite266_paused) { it == job }
            screen.pressInWindow(screen.text(R.string.favorite266_cancel))
            screen.jobShows(job.jobId, R.string.favorite266_cancelled) { it.state == LibraryFavoriteState.Cancelled }
            screen.forgetJob(job.jobId, keepFirst = false)
            screen.closeJobs()
            screen.forgetCaptures(listOf(capture.operationId))
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            lease?.close()
            screen.restoreFavorites(favorites)
        }
    }

    /**
     * INV-09, INV-117: history pages as the store pages it, one bounded page at a time: the first page holds exactly the
     * store's first page and not the next; Next shows exactly the store's next page with Previous; Previous returns to
     * the first page; a row on the later page opens with the store's counts (baseline 276).
     */
    @Test fun historyPagesAsTheStorePagesIt() {
        screen.startClean()
        val favorites = screen.favoriteIds()
        val jobs = screen.jobIds()
        val captures = screen.captureIds()
        val made = mutableListOf<UUID>()
        try {
            screen.tick(0)
            // Exactly enough captures that the store's history has a second page, counting any it still keeps.
            while (screen.historyPage().next == null) made += screen.captureSelectedThroughStore().operationId
            val first = screen.historyPage()
            val second = screen.historyPage(first.next)
            screen.openHistory()
            for (capture in first.captures) assertTrue("first page row ${capture.operationId}", screen.captureRowShown(capture))
            assertFalse("the next page is not on the first", screen.inList(second.captures.first().operationId))
            assertFalse("no Previous on the first page", screen.inPanel(screen.text(R.string.capture276_previous)))
            screen.pressInWindow(screen.text(R.string.capture276_next))
            screen.waitFor("the second page") { screen.inList(second.captures.first().operationId) }
            // INV-422 (found 2026-10-10 by reading): a page that read opens on its own first capture and never says
            // inspection is unavailable because the last page's selection is not on it.
            assertFalse("a page that read is not unavailable", screen.inPanel(screen.text(R.string.capture276_unavailable)))
            screen.captureShows(second.captures.first())
            for (capture in second.captures) assertTrue("second page row ${capture.operationId}", screen.captureRowShown(capture))
            assertFalse("the first page is not on the second", screen.inList(first.captures.first().operationId))
            screen.selectCapture(second.captures.first().operationId)
            screen.captureShows(second.captures.first())
            screen.pressInWindow(screen.text(R.string.capture276_previous))
            screen.waitFor("the first page again") { screen.inList(first.captures.first().operationId) }
            assertFalse(screen.inPanel(screen.text(R.string.capture276_previous)))
            assertFalse("the first page again is not unavailable", screen.inPanel(screen.text(R.string.capture276_unavailable)))
            screen.captureShows(first.captures.first())
            screen.closeHistory()
            screen.forgetCaptures(made)
            screen.clearSelection()
            assertEquals(favorites, screen.favoriteIds())
            assertEquals(jobs, screen.jobIds())
            assertEquals(captures, screen.captureIds())
        } finally {
            screen.restoreFavorites(favorites)
        }
    }
}
