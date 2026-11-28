/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Existing real published fixtures; no personal data, inferred genre, or synthetic launch authority (431). */
@RunWith(AndroidJUnit4::class)
class LibraryGenreInputTest {
    private fun library(extra: Int = 2, test: suspend (LibraryScanFixture, LibraryBrowseCatalog) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = extra
            fixture.roots(1)
            publishLibrary(fixture)
            val catalog = LibraryBrowseCatalog.forTesting(fixture.store, "en-US")
            try { test(fixture, catalog) } finally { catalog.close() }
        }
    }

    private suspend fun input(store: DurableStore, scope: LibraryBrowseScope = LibraryBrowseScope.LIBRARY_VISIBLE,
        filter: LibraryPlatformFilter? = null): LibrarySearchRead.Ready<LibraryGamePreview> {
        // Metadata sessions and page sessions are independently single-use, just as the public input reader uses them.
        val inventory = LibraryBrowseCatalog.forTesting(store, "en-US")
        val platforms = try { inventory.platforms(scope, filter) as LibraryPlatformRead.Ready } finally { inventory.close() }
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            val games = ArrayList<LibraryGamePreview>()
            var view = catalog.firstScoped(scope, filter)
            assertTrue("current scoped page prerequisite: $view", view is LibraryBrowseView.Page)
            while (view is LibraryBrowseView.Page) {
                games += view.games
                view = view.nextToken?.let { catalog.next(it) } ?: break
            }
            assertEquals(platforms.summary.visibleCount, games.size.toLong())
            return LibrarySearchRead.Ready(platforms, games)
        } finally { catalog.close() }
    }

    private suspend fun read(catalog: LibraryBrowseCatalog, selected: LibrarySearchRead.Ready<LibraryGamePreview>,
        boundary: suspend () -> Unit = {}): LibraryGenreSearchRead {
        val stamp = catalog.genreStamp()
        val authority = checkNotNull(catalog.genreAuthority())
        return LibraryGenreSearchInput.complete(catalog, stamp, authority, selected, boundary)
    }

    private suspend fun choose(store: DurableStore, game: LibraryGamePreview, ids: List<String>?, expected: Long = 0): Long =
        (chooseGenres(store, UserGenreLookup(game.gameId, game.identityLinkRevision), expected, ids) as UserGenreWrite.Durable).revision

    private suspend fun state(store: DurableStore, game: LibraryGamePreview, field: GameStateField, value: Boolean) {
        val snapshot = store.snapshot()
        assertTrue(store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game.gameId,
            field, game.identityLinkRevision, 0, value)) is GameStateWrite.Durable)
    }

    @Test fun selectedFavoritesAndHiddenScopesKeepOnlyTheirOwnGenreRows() = library { f, catalog ->
        val games = input(f.store).games
        assertTrue(games.size >= 3)
        choose(f.store, games[0], listOf("kart-racing"))
        choose(f.store, games[1], listOf("puzzle"))
        state(f.store, games[0], GameStateField.Favorite, true)
        state(f.store, games[1], GameStateField.Hidden, true)
        val favorite = read(catalog, input(f.store, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE)) as LibraryGenreSearchRead.Ready
        assertEquals(setOf(games[0].gameId), favorite.genres.keys)
        assertEquals(setOf("kart-racing"), favorite.genres.getValue(games[0].gameId))
        val hidden = read(catalog, input(f.store, LibraryBrowseScope.LOCAL_HIDDEN)) as LibraryGenreSearchRead.Ready
        assertEquals(setOf(games[1].gameId), hidden.genres.keys)
        assertEquals(setOf("puzzle"), hidden.genres.getValue(games[1].gameId))
        val unclassified = read(catalog, input(f.store, LibraryBrowseScope.LOCAL_HIDDEN, LibraryPlatformFilter(null)))
            as LibraryGenreSearchRead.Ready
        assertTrue(unclassified.scoped.games.all { it.platformId == null })
        assertEquals(unclassified.scoped.games.map { it.gameId }.toSet(), unclassified.genres.keys)
    }

    @Test fun genreMarkerIgnoresFavoriteWritesButAdvancesForResetTombstones() = library { f, catalog ->
        val game = input(f.store).games.first()
        val initial = checkNotNull(catalog.genreAuthority())
        assertEquals(0L, initial.revision)
        val first = choose(f.store, game, listOf("racing"))
        val chosen = checkNotNull(catalog.genreAuthority())
        assertEquals(first, chosen.revision)
        state(f.store, game, GameStateField.Favorite, true)
        assertEquals(chosen, catalog.genreAuthority())
        val reset = choose(f.store, game, null, first)
        assertTrue(reset > first)
        assertEquals(reset, checkNotNull(catalog.genreAuthority()).revision)
        assertTrue((read(catalog, input(f.store)) as LibraryGenreSearchRead.Ready).genres.getValue(game.gameId).isEmpty())
    }

    @Test fun aBetweenBatchGenreWriteRefusesTheWholeInput() = library(extra = 80) { f, catalog ->
        val selected = input(f.store)
        assertTrue(selected.games.size > UserGenreSearch.MAX_GAMES)
        var boundaries = 0
        val result = read(catalog, selected) {
            if (boundaries++ == 0) choose(f.store, selected.games.last(), listOf("racing"))
        }
        assertTrue(result is LibraryGenreSearchRead.Refused)
        assertEquals(1, boundaries)
    }

    @Test fun aFinalBoundaryWriteRefusesRatherThanPublishingAnOlderInput() = library { f, catalog ->
        val selected = input(f.store)
        assertTrue(selected.games.size <= UserGenreSearch.MAX_GAMES)
        val result = read(catalog, selected) { choose(f.store, selected.games.first(), listOf("puzzle")) }
        assertTrue(result is LibraryGenreSearchRead.Refused)
    }

    @Test fun cancellationRemainsCancellation() = library { f, catalog ->
        val selected = input(f.store)
        var caught = false
        try { read(catalog, selected) { throw CancellationException("owned test boundary") } }
        catch (_: CancellationException) { caught = true }
        assertTrue(caught)
    }

    @Test fun futureOrNonIntegerGenreRevisionCannotClaimFreshness() = library { f, catalog ->
        val game = input(f.store).games.first()
        choose(f.store, game, listOf("racing"))
        f.store.assetTransaction { meta ->
            usePrepared("UPDATE user_game_genre SET genreRevision=? WHERE gameId=?") {
                it.bindLong(1, meta.revision + 1); it.bindText(2, game.gameId.toString()); it.step()
            }
        }
        assertNull(catalog.genreAuthority())
        f.store.assetTransaction { execSQL("UPDATE user_game_genre SET genreRevision=1.5") }
        assertNull(catalog.genreAuthority())
    }

    @Test fun newGenreSpecificationCannotAliasLegacyOrAnotherGenreRevision() = library { f, catalog ->
        val game = input(f.store).games.first()
        choose(f.store, game, listOf("kart-racing"))
        val parsed = SearchInterpreter.parse("racing games", emptyList<String>())
        fun query(authority: LibraryGenreAuthority?) = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            "en-US", LibraryGameQuery.Order.Ranking, parsed, genres = authority)
        val authority = checkNotNull(catalog.genreAuthority())
        val legacy = query(null)
        val current = query(authority)
        assertTrue(legacy.specification.startsWith("library-game-query1:"))
        assertTrue(current.specification.startsWith("library-game-query3:"))
        assertNotEquals(legacy.specification, current.specification)
        assertNotEquals(current.specification, query(authority.copy(revision = authority.revision + 1)).specification)
        assertTrue(current.matches(game.gameId, game.title, game.platformId, false, setOf("kart-racing")))
        assertTrue(!legacy.matches(game.gameId, game.title, game.platformId, false, setOf("kart-racing")))
    }

    private suspend fun capture(f: LibraryScanFixture, catalog: LibraryBrowseCatalog,
        mutateBefore: suspend () -> Unit = {}): LibraryCaptureResult {
        val selected = input(f.store)
        val authority = checkNotNull(catalog.genreAuthority())
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
            LibraryGameQuery.Order.Ranking, SearchInterpreter.parse("racing games", selected.games.map { it.title.orEmpty() }),
            genres = authority)
        val draft = LibrarySelections(f.store).read(query.context(UUID.randomUUID()))
        val command = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.AllMatches,
            selected.platforms, 1)
        mutateBefore()
        return LibraryBulkCapture(f.store).capture(command)
    }

    @Test fun selectAllCapturesOnlyTheActualChildGenreMatch() = library(extra = 80) { f, catalog ->
        val selected = input(f.store)
        val game = selected.games.last()
        choose(f.store, game, listOf("kart-racing"))
        val result = capture(f, catalog) as LibraryCaptureResult.Recorded
        assertEquals(LibraryCaptureState.Ready, result.snapshot.state)
        assertEquals(1L, result.snapshot.capturedCount)
        val page = LibraryBulkCapture(f.store).page(result.snapshot)
        assertEquals(listOf(game.gameId), page.targets.map { it.gameId })
    }

    @Test fun aGenreEditBeforeCaptureLeavesNoUsableStaleSet() = library { f, catalog ->
        val game = input(f.store).games.first()
        val revision = choose(f.store, game, listOf("racing"))
        val result = capture(f, catalog) { choose(f.store, game, listOf("puzzle"), revision) }
        assertTrue("$result", result is LibraryCaptureResult.Recorded)
        result as LibraryCaptureResult.Recorded
        assertEquals(LibraryCaptureState.Incomplete, result.snapshot.state)
        assertEquals(LibraryCaptureFailure.Changed, result.snapshot.failure)
    }

    @Test fun aGenreEditAfterEnumerationCannotPublishAReadyCapture() = library { f, catalog ->
        assertTrue("the same capture-owner lease required by the fixed reader", f.store.libraryCaptureGate.tryLock())
        try {
            val selected = input(f.store)
            val game = selected.games.first()
            val revision = choose(f.store, game, listOf("racing"))
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Ranking, SearchInterpreter.parse("racing games", selected.games.map { it.title.orEmpty() }),
                genres = checkNotNull(catalog.genreAuthority()))
            val draft = LibrarySelections(f.store).read(query.context(UUID.randomUUID()))
            val command = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.AllMatches,
                selected.platforms, 1)
            val digest = command.digest()
            val admission = f.store.assetTransaction { meta -> LibraryCaptureRows.admit(this, meta, command, digest, 5_000) }
            assertTrue(admission.created)
            val snapshot = (admission.result as LibraryCaptureResult.Recorded).snapshot
            val frames = ArrayList<LibraryCaptureEnumeration.Frame>()
            f.store.libraryCaptureRead { meta, live -> LibraryCaptureEnumeration.read(this, meta, command, live) { frames += it } }
            assertTrue(frames.last().complete)
            assertEquals(listOf(game.gameId), frames.flatMap { it.targets }.map { it.gameId })
            for (frame in frames.filter { !it.complete }) f.store.assetTransaction { meta ->
                LibraryCaptureRows.append(this, meta, command, digest, snapshot.snapshotId, frame.targets, frame.visited, frame.afterGameId)
            }
            choose(f.store, game, listOf("puzzle"), revision)
            var changed = false
            try { f.store.assetTransaction { meta ->
                LibraryCaptureRows.seal(this, meta, command, digest, snapshot.snapshotId, frames.last().visited) { }
            } } catch (rejected: LibraryCaptureRejected) { changed = rejected.reason == LibraryCaptureFailure.Changed }
            assertTrue("final publication must reject the now-stale genre authority", changed)
            val resolved = LibraryBulkCapture(f.store).resolve(command) as LibraryCaptureResult.Recorded
            assertEquals(LibraryCaptureState.Capturing, resolved.snapshot.state)
        } finally { f.store.libraryCaptureGate.unlock() }
    }
}
