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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A game query's Title A–Z order and its best-match ranking are two views of one match set (IMPLEMENTATION-BASELINE-255,
 * 507; INV-117, INV-124, INV-128): Select all under either captures exactly the same games, as many as the search
 * counts. A real store on a uniquely named disposable database, scanned and published as the search tests do; the words
 * are interpreted once against the displayed titles, as the browser does. Nothing reads a device's apps or databases.
 */
@RunWith(AndroidJUnit4::class)
class LibraryMatchOrderCaptureTest {
    /** The whole visible Library and its displayed proof, read as the public input reader reads them. */
    private suspend fun shown(store: DurableStore): LibrarySearchRead.Ready<LibraryGamePreview> {
        val inventory = LibraryBrowseCatalog.forTesting(store, "en-US")
        val platforms = try {
            inventory.platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null) as LibraryPlatformRead.Ready
        } finally { inventory.close() }
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            val games = ArrayList<LibraryGamePreview>()
            var view = catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null)
            assertTrue("current scoped page prerequisite: $view", view is LibraryBrowseView.Page)
            while (view is LibraryBrowseView.Page) {
                games += view.games
                view = view.nextToken?.let { catalog.next(it) } ?: break
            }
            assertEquals(platforms.summary.visibleCount, games.size.toLong())
            return LibrarySearchRead.Ready(platforms, games)
        } finally { catalog.close() }
    }

    /** Every sealed target of [snapshot], page by page. */
    private suspend fun targets(store: DurableStore, snapshot: LibraryCapturedSnapshot): List<UUID> {
        val capture = store.libraryBulkCapture()
        val all = ArrayList<UUID>()
        var page = capture.page(snapshot)
        while (true) {
            all += page.targets.map { it.gameId }
            val next = page.next ?: break
            page = capture.page(snapshot, next)
        }
        return all
    }

    // 01
    @Test fun titleOrderAndRankingCaptureExactlyTheSameMatches() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 30
            f.roots(1)
            publishLibrary(f)
            val shown = shown(f.store)
            val parsed = SearchInterpreter.parse(WORDS, shown.games.map { it.title.orEmpty() })
            val ranked = SearchMatcher.all(parsed, shown.games.map {
                SearchGame(it.gameId.toString(), it.title.orEmpty(), it.platformId.orEmpty())
            }).map { UUID.fromString(it.game.gameId) }
            assertTrue("prerequisite: \"$WORDS\" matches some, not all, of ${shown.games.size} games (${ranked.size})",
                ranked.isNotEmpty() && ranked.size < shown.games.size)
            val captured = listOf(LibraryGameQuery.Order.Title, LibraryGameQuery.Order.Ranking).associateWith { order ->
                val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", order, parsed)
                val draft = f.store.librarySelections().read(query.context(UUID.randomUUID()))
                val result = f.store.libraryBulkCapture().capture(LibraryCaptureCommand(UUID.randomUUID(), draft, query,
                    LibraryCaptureMode.AllMatches, shown.platforms, ranked.size.toLong()))
                assertTrue("$order: $result", result is LibraryCaptureResult.Recorded)
                val snapshot = (result as LibraryCaptureResult.Recorded).snapshot
                assertEquals("$order seals", LibraryCaptureState.Ready, snapshot.state)
                assertEquals("$order captures as many as the search counts", ranked.size.toLong(), snapshot.capturedCount)
                query.specification to targets(f.store, snapshot)
            }
            val (titleQuery, byTitle) = captured.getValue(LibraryGameQuery.Order.Title)
            val (rankingQuery, byRanking) = captured.getValue(LibraryGameQuery.Order.Ranking)
            assertNotEquals("the order is part of each query's own identity", titleQuery, rankingQuery)
            assertEquals("exactly the ranked matches, each once", ranked.toSet(), byTitle.toSet())
            assertEquals("no target repeats", byTitle.size, byTitle.toSet().size)
            assertEquals("Title A–Z and the ranking capture the very same targets", byTitle, byRanking)
        }
    }

    private companion object {
        /** Words that match some of the fixture's "extra-N.rom" games and not others. */
        const val WORDS = "extra 1"
    }
}
