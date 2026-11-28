/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Favorites as a view of the Library (IMP-07.03; IMPLEMENTATION-BASELINE-511) across what happens to a library behind
 * the person's back: a background scan that loses a Favorite's file and adds new games, the file coming back, and the
 * app's process going away. The Favorite is the person's durable choice; the view is a query over it, so it must keep
 * every Favorite, mark one whose file is gone, count truthfully and never lose a choice to a refresh. A real library
 * from [withBulkLibrary], Favorites set through [LibraryShelf]'s revision-checked write, rescans by
 * [rescanPublishedLibrary].
 */
@RunWith(AndroidJUnit4::class)
class LibraryFavoritesViewScanTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The Favorites view as the Library opens it: every page, with the first page's summary. */
    private suspend fun favoritesView(store: DurableStore): Pair<LibraryBrowseSummary, List<LibraryGamePreview>> {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            var page = catalog.firstFiltered(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE)
            assertTrue("the Favorites view reads ($page)", page is LibraryBrowseView.Page)
            val first = page as LibraryBrowseView.Page
            val games = ArrayList(first.games)
            var next = first.nextToken
            while (next != null) {
                page = catalog.next(next)
                assertTrue("$page", page is LibraryBrowseView.Page)
                games += (page as LibraryBrowseView.Page).games
                next = page.nextToken
            }
            return first.summary to games
        } finally { catalog.close() }
    }

    private fun ids(games: List<LibraryGamePreview>): Set<UUID> = games.map { it.gameId }.toSet()

    /**
     * INV-89, INV-92, INV-128, INV-181, INV-370: two Favorites (game.m3u and extra-0.rom). A background scan loses
     * game.m3u's disc image and adds two games: both stay in the Favorites view, game.m3u marked unavailable and counted
     * as such, still a Favorite, and neither Favorite nor its revision is written by the scan; the new games are not
     * Favorites. When the file is back the view is whole again, and a new owner of the store after the process went away
     * reads the same Favorites.
     */
    @Test fun favoritesStayInTheViewThroughAScanThatLosesAndReturnsAFile() = runBlocking {
        withBulkLibrary(3) { library ->
            val games = library.games().associateBy { requireNotNull(it.title) }
            val disc = games.getValue("game.m3u")
            val cartridge = games.getValue("extra-0.rom")
            library.userFavorite(disc, true)
            library.userFavorite(cartridge, true)
            val favorites = setOf(disc.gameId, cartridge.gameId)
            val stored = favorites.associateWith { library.state(it) }
            val (before, shownBefore) = favoritesView(library.store)
            assertEquals("prerequisite: the view holds the two Favorites", favorites, ids(shownBefore))
            assertEquals(2L, before.visibleCount)

            library.f.omittedDocumentIds = setOf("root-0-bin")
            library.f.extraOrdinaryDocuments = 5
            rescanPublishedLibrary(library.f)

            val (missing, shownMissing) = favoritesView(library.store)
            assertEquals("no Favorite leaves the view when its file goes missing", favorites, ids(shownMissing))
            assertEquals(2L, missing.visibleCount)
            assertEquals("the one whose file is gone is counted as unavailable", 1L, missing.unavailableCount)
            assertTrue(shownMissing.single { it.gameId == disc.gameId }.unavailable)
            assertTrue("each is still shown as a Favorite", shownMissing.all { it.favorite == true })
            assertEquals("the scan wrote no Favorite", stored, favorites.associateWith { library.state(it) })
            assertEquals("and made no new game a Favorite", 2L, library.favoriteCount())

            library.f.omittedDocumentIds = emptySet()
            rescanPublishedLibrary(library.f)

            val (whole, shownWhole) = favoritesView(library.store)
            assertEquals("the same Favorites when the file is back", favorites, ids(shownWhole))
            assertEquals(0L, whole.unavailableCount)
            assertEquals(stored, favorites.associateWith { library.state(it) })

            library.store.close()
            val reopened = DurableStore.open(context, library.f.name)
            try {
                val (restarted, shownRestarted) = favoritesView(reopened)
                assertEquals("a new process reads the same Favorites", favorites, ids(shownRestarted))
                assertEquals(2L, restarted.visibleCount)
            } finally { reopened.close() }
        }
    }
}
