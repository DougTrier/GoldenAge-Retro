/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-659: the Library's scrape of many games. */
class LibraryBatchScrapeTest {
    /** A platform's games and a captured selection, as the screen's offers are: only identity matters here. */
    private class Games
    private class Selection

    // The platform kept with the screen, as rememberSaveable hands it over; read back to see what a rebuild keeps.
    private val saved = mutableStateOf<String?>(null)
    private val batch = LibraryBatchScrape<Games, Selection>(saved)

    @Test
    fun anOfferedPlatformIsKeptForARebuild() {
        val games = Games()
        batch.offer(games, "snes")
        assertSame(games, batch.offered)
        assertEquals("kept with the screen", "snes", saved.value)
    }

    @Test
    fun aRebuiltViewOpensTheSamePlatformsMenuAndOffersItAgain() {
        // After a rebuild: the saved platform, no chooser (it was memory), no menu open.
        val rebuilt = LibraryBatchScrape<Games, Selection>(mutableStateOf("snes"))
        assertEquals("snes", rebuilt.reopensMenu(menuOpen = false))
        assertNull("a menu already open is left alone", rebuilt.reopensMenu(menuOpen = true))
        assertTrue(rebuilt.reopens("snes"))
        assertFalse("another platform's games are not offered", rebuilt.reopens("nes"))
        rebuilt.offer(Games(), "snes")
        assertFalse("once offered, not again", rebuilt.reopens("snes"))
        assertNull(rebuilt.reopensMenu(menuOpen = false))
    }

    @Test
    fun closingTheChooserForgetsThePlatform() {
        batch.offer(Games(), "snes")
        batch.closeOffer()
        assertNull(batch.offered)
        assertNull("nothing is offered again after a rebuild", saved.value)
        assertNull(batch.reopensMenu(menuOpen = false))
    }

    @Test
    fun onlyTheCapturedChooserStillOfferedCloses() {
        val older = Selection()
        val newer = Selection()
        batch.offerCaptured(newer)
        batch.closeCaptured(older)
        assertSame("an older chooser's cancel changes nothing", newer, batch.captured)
        batch.closeCaptured(newer)
        assertNull(batch.captured)
        batch.offerCaptured(older)
        batch.dropCaptured()
        assertNull("ending selection drops whichever is offered", batch.captured)
    }

    @Test
    fun capturedChooserHoldsTheOriginalReadUntilDismissedOrHandedOff() {
        val owner = Selection()
        var reads = 0
        val refresh = LibraryCaptureRefresh { reads++ }
        fun release() = refresh.release(owner, owner, batch.captured, null)
        refresh.request()
        batch.offerCaptured(owner)
        release()
        batch.closeCaptured(Selection())
        release()
        assertEquals("an old chooser cannot release the current one", 0, reads)
        batch.closeCaptured(owner)
        release()
        release()
        assertEquals(1, reads)
        refresh.request()
        batch.offerCaptured(owner)
        release()
        batch.dropCaptured()
        release()
        assertEquals("a start or busy refusal has also consumed the chooser", 2, reads)
    }

    @Test
    fun refusedHandoffRefreshesImmediatelyAndFavoriteCompletionWaitsForItsOwnInput() {
        val owner = Selection()
        var reads = 0
        val refresh = LibraryCaptureRefresh { reads++ }
        refresh.release(owner, owner, null, null)
        assertEquals(0, reads)
        refresh.request()
        refresh.release(owner, owner, null, Selection())
        assertEquals("unrelated work does not hold a refused start", 1, reads)
        refresh.request()
        refresh.release(owner, owner, null, owner)
        assertTrue(refresh.pending)
        assertEquals(1, reads)
        refresh.release(owner, owner, null, null)
        assertFalse(refresh.pending)
        assertEquals(2, reads)
    }

    @Test
    fun aLateReleaseCannotRefreshAReplacementOrDisposedSelection() {
        val owner = Selection()
        val refresh = LibraryCaptureRefresh { error("stale refresh") }
        refresh.request()
        refresh.release(owner, Selection(), null, null)
        refresh.release(owner, null, null, null)
    }

    @Test
    fun aStartedScrapeShowsItsProgressUntilThePanelCloses() {
        assertFalse(batch.progressShown)
        batch.started()
        assertTrue(batch.progressShown)
        batch.hideProgress()
        assertFalse(batch.progressShown)
    }
}
