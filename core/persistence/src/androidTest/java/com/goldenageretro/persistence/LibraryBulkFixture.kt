/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * A real scanned and published library for Select, capture and bulk Favorite tests (IMPLEMENTATION-BASELINE-505): the
 * scan fixture's provider lists `game.m3u` plus [LibraryScanFixture.extraOrdinaryDocuments] ordinary files, the scan,
 * projection and browse publish as LibraryCollectionCaptureTest's do, and every game is read back from the published
 * catalog. Nothing here reads a device's apps or the app's own databases; each store is a unique disposable database.
 */
internal class LibraryBulkFixture(val f: LibraryScanFixture) {
    val store get() = f.store
    /** The Library's whole visible list, Title order, no words: the query Select and Add all freeze in the browser. */
    val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title)
    /** The draft context the browser derives from that exact query (LibrarySelectionOwner). */
    val context = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
    val selections get() = store.librarySelections()
    val captures get() = store.libraryBulkCapture()
    val favorites get() = store.libraryFavorites()
    val shelf get() = LibraryShelf.forTesting(store)

    /** Every published game, all catalog pages, from a fresh reader session. */
    suspend fun games(): List<LibraryGamePreview> {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            val first = catalog.firstPage() as LibraryBrowseView.Page
            val games = first.games.toMutableList()
            var next = first.nextToken
            while (next != null) {
                val page = catalog.next(next) as LibraryBrowseView.Page
                games += page.games
                next = page.nextToken
            }
            return games
        } finally { catalog.close() }
    }

    /** The displayed whole-library proof a capture binds to, read now; any later choice change makes it stale. */
    suspend fun displayed(): LibraryPlatformRead.Ready {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            val read = catalog.platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, null)
            assertTrue("$read", read is LibraryPlatformRead.Ready)
            return read as LibraryPlatformRead.Ready
        } finally { catalog.close() }
    }

    /** A game's stored Favorite, Hidden and their revisions exactly as SQL holds them; no row is (null, null, 0, 0). */
    data class State(val favorite: Boolean?, val hidden: Boolean?, val favoriteRevision: Long, val hiddenRevision: Long)
    suspend fun state(game: UUID): State = store.assetTransaction {
        usePrepared("SELECT favorite,hidden,favoriteRevision,hiddenRevision FROM library_game_state WHERE gameId=?") {
            it.bindText(1, game.toString())
            if (!it.step()) State(null, null, 0, 0) else State(
                if (it.isNull(0)) null else it.getLong(0) == 1L, if (it.isNull(1)) null else it.getLong(1) == 1L,
                it.getLong(2), it.getLong(3))
        }
    }

    /** How many of [games] are stored as Favorite. */
    suspend fun favorited(games: Collection<UUID>): Int = games.count { state(it).favorite == true }

    /** How many games in this store are Favorite, in one read. */
    suspend fun favoriteCount(): Long = f.count("library_game_state", "favorite=1")

    /** Use the same result producer as Library, with exact controlled effective evidence over the test scope. */
    suspend fun matches(shown: UnifiedLibrarySummary, games: List<LibraryGamePreview>, words: String,
        effective: Map<UUID, Set<String>> = emptyMap(),
        offlineEvaluated: Boolean = true): LibraryEffectiveGenreSearchInput.UnifiedMatches {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
        val genres = games.associate { it.gameId to effective[it.gameId].orEmpty() }
        val resolutions = games.associate { game ->
            val ids = effective[game.gameId]
            game.gameId to if (ids == null) GenreProvenance.Resolution.None else
                GenreProvenance.Resolution.Resolved(game.gameId.toString(), ids,
                    GenreProvenance.Provenance.Source(VerifiedGenrePack.SOURCE_ID, 3, 3, 0))
        }
        val input = LibraryEffectiveGenreSearchInput.UnifiedReady(shown, games, genres, authority, resolutions,
            offlineEvaluated)
        return input.match(input.interpret(words))
    }

    /** A user's own Favorite change through the shelf's revision-checked write, from the game's current revision. */
    suspend fun userFavorite(game: LibraryGamePreview, favorite: Boolean) {
        val now = state(game.gameId)
        assertEquals(ShelfWrite.Saved, shelf.favorite(game.copy(favorite = now.favorite, favoriteRevision = now.favoriteRevision), favorite))
    }

    /** A user's own Hide, as the card's long press does. */
    suspend fun userHide(game: LibraryGamePreview) {
        val now = state(game.gameId)
        assertEquals(ShelfWrite.Saved, shelf.hide(game.copy(hidden = now.hidden, hiddenRevision = now.hiddenRevision), true))
    }

    /** Selects [games] one explicit edit at a time from the current draft; returns the final draft. */
    suspend fun select(games: List<LibraryGamePreview>, on: LibrarySelectionContext = context): LibrarySelectionSnapshot {
        var draft = selections.read(on)
        for (game in games) {
            val result = selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select,
                game.gameId, game.identityLinkRevision))
            assertTrue("$result", result is LibrarySelectionResult.Durable)
            draft = (result as LibrarySelectionResult.Durable).snapshot
        }
        return draft
    }

    /** Add all's command: every match of the frozen query against a fresh displayed read. */
    suspend fun allMatches(on: LibrarySelectionContext = context, id: UUID = UUID.randomUUID()): LibraryCaptureCommand {
        val shown = displayed()
        return LibraryCaptureCommand(id, selections.read(on), query, LibraryCaptureMode.AllMatches, shown,
            shown.summary.visibleCount)
    }

    /** Add selected's command: the persisted draft's explicit IDs against a fresh displayed read. */
    suspend fun selected(on: LibrarySelectionContext = context, id: UUID = UUID.randomUUID()): LibraryCaptureCommand {
        val draft = selections.read(on)
        return LibraryCaptureCommand(id, draft, query, LibraryCaptureMode.Selected, displayed(), draft.selectedCount)
    }

    /** Captures [command] and requires a sealed Ready snapshot. */
    suspend fun sealed(command: LibraryCaptureCommand): LibraryCapturedSnapshot {
        val result = captures.capture(command)
        assertTrue("$result", result is LibraryCaptureResult.Recorded)
        val snapshot = (result as LibraryCaptureResult.Recorded).snapshot
        assertEquals("$snapshot", LibraryCaptureState.Ready, snapshot.state)
        return snapshot
    }

    /** Every sealed target, page by page, each page at most48. */
    suspend fun targets(snapshot: LibraryCapturedSnapshot): List<LibraryCapturedTarget> {
        val all = ArrayList<LibraryCapturedTarget>()
        var page = captures.page(snapshot)
        while (true) {
            assertTrue("a page holds at most 48 targets", page.targets.size <= 48)
            all += page.targets
            val next = page.next ?: break
            page = captures.page(snapshot, next)
        }
        return all
    }

    /** The explicit Start the browser's Add sends for a sealed capture: a paused job with its Undo reserved. */
    suspend fun start(capture: LibraryCapturedSnapshot, id: UUID = UUID.randomUUID()): LibraryFavoriteSnapshot {
        val result = favorites.start(LibraryFavoriteStart(id, capture.generation, capture.epoch, capture))
        assertTrue("$result", result is LibraryFavoriteResult.Recorded)
        return (result as LibraryFavoriteResult.Recorded).snapshot
    }

    /** One explicit control, run to its end, requiring a durable recorded snapshot. */
    suspend fun run(expected: LibraryFavoriteSnapshot, action: LibraryFavoriteAction): LibraryFavoriteSnapshot {
        val result = favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), expected, action))
        assertTrue("$action: $result", result is LibraryFavoriteResult.Recorded)
        return (result as LibraryFavoriteResult.Recorded).snapshot
    }

    /** The job's durable record as a fresh owner inspects it. */
    suspend fun inspect(job: UUID): LibraryFavoriteSnapshot {
        val result = store.libraryFavorites().inspect(job)
        assertTrue("$result", result is LibraryFavoriteResult.Recorded)
        return (result as LibraryFavoriteResult.Recorded).snapshot
    }
}

/** A real store holding `game.m3u` and [extra] ordinary games, scanned and published, deleted afterwards. */
internal suspend fun withBulkLibrary(extra: Int, test: suspend (LibraryBulkFixture) -> Unit) = withLibraryScanFixture { f ->
    test(publishBulkLibrary(f, extra))
}

/**
 * Scans and publishes `game.m3u` and [extra] ordinary games into [f]'s store, as [withBulkLibrary] does, and leaves the
 * store to its owner: the launch-journal process-death families (baseline 542) keep it across a real process death.
 */
internal suspend fun publishBulkLibrary(f: LibraryScanFixture, extra: Int): LibraryBulkFixture {
    f.extraOrdinaryDocuments = extra
    f.roots(1)
    val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
    assertEquals(LibraryScanStatus.PreparationFinished,
        f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
    val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
    val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
    try {
        var result = writer.begin(action.actionId)
        var published = false
        repeat(1000) {
            if (published) return@repeat
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") published = true
            else result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("source publication finished", published)
    } finally { writer.close() }
    val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
    assertTrue("$browse", browse is LibraryBrowseResult.Published)
    val fixture = LibraryBulkFixture(f)
    assertEquals("every scanned game is published", extra + 1, fixture.games().size)
    return fixture
}
