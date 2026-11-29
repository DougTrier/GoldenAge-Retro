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
import org.junit.Assert.*
import org.junit.Test

class DisplayedTitleCaptureTest {
    @Test fun captureUsesTheSameAliasPredicateAsSearch() {
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
            LibraryGameQuery.Order.Ranking,
            SearchQuery(SearchIntent.Find, "astral courier", emptySet(), emptySet(), ""))
            .forUnified().withDisplayedTitles(mapOf("00000000-0000-0000-0000-000000000001" to "Astral Courier"))
        val id = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        assertTrue(query.matchesPreview(id, "abc123.zip", "nes", false))
        assertTrue(query.matches(id, "abc123.zip", "nes", false))
        assertFalse(query.matchesPreview(java.util.UUID.randomUUID(), "abc123.zip", "nes", false))
    }
    @Test fun addAllCapturesTheGameFoundByItsCardTitle() = kotlinx.coroutines.runBlocking {
        withBulkLibrary(1) { b ->
            val games = b.games()
            assertTrue(UnifiedLibraryPublicationProgress.forStore(b.store, "en-US").publish()
                is UnifiedLibraryPublication.Published)
            val unified = UnifiedLibraryCatalog.forStore(b.store, "en-US")
            val summary = try { (unified.first() as UnifiedLibraryView.Page).summary } finally { unified.close() }
            val catalog = LibraryBrowseCatalog.forTesting(b.store, "en-US")
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val titles = mapOf(games[0].gameId.toString() to "Astral Courier")
            val input = LibraryEffectiveGenreSearchInput.UnifiedReady(summary, games,
                games.associate { it.gameId to emptySet<String>() }, authority,
                games.associate { it.gameId to GenreProvenance.Resolution.None }, true).withDisplayedTitles(titles)
            val shown = input.match(input.interpret("Astral Courier"))
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Ranking, shown.parsed).forUnified().withDisplayedTitles(titles)
            val draft = b.selections.read(query.context(java.util.UUID.randomUUID()))
            val command = LibraryCaptureCommand(java.util.UUID.randomUUID(), draft, query,
                LibraryCaptureMode.AllMatches, shown)
            val snapshot = b.sealed(command)
            assertEquals(listOf(games[0].gameId), b.targets(snapshot).map { it.gameId })
            assertEquals(games[0].gameId, b.captures.previews(snapshot).games.single().preview?.gameId)
            b.store.assetTransaction {
                assertTrue(LibraryCaptureRows.permitsForwardTargets(this, snapshot.operationId))
            }
            val history = b.captures.history(snapshot.context) as LibraryCaptureHistoryRead.Ready
            val retire = LibraryCaptureRetireCommand(UUID.randomUUID(), snapshot, history.authority)
            assertEquals(LibraryCaptureRetireResult.Retired(snapshot.operationId), b.captures.retire(retire))
            assertEquals(LibraryCaptureResult.Retired(command.operationId), b.captures.capture(command))
        }
    }

    @Test fun aTitleChangeDoesNotInheritSelectionsFromThePreviousSearch() = kotlinx.coroutines.runBlocking {
        withBulkLibrary(1) { b ->
            val games = b.games()
            assertTrue(UnifiedLibraryPublicationProgress.forStore(b.store, "en-US").publish()
                is UnifiedLibraryPublication.Published)
            val base = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Ranking,
                SearchQuery(SearchIntent.Find, "astral courier", emptySet(), emptySet(), "")).forUnified()
            val before = base.withDisplayedTitles(mapOf(games[0].gameId.toString() to "Astral Courier"))
            val after = base.withDisplayedTitles(mapOf(games[1].gameId.toString() to "Astral Courier"))
            fun context(query: LibraryGameQuery) = query.context(
                UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
            val selected = b.select(listOf(games[0]), context(before))
            assertEquals(1L, selected.selectedCount)
            assertNotEquals(before.specification, after.specification)
            assertEquals(0L, b.selections.read(context(after)).selectedCount)
            assertEquals(1L, b.selections.read(context(before)).selectedCount)
            val historical = b.select(listOf(games[0]), context(base))
            assertEquals(1L, historical.selectedCount)
            assertEquals(0L,
                b.selections.read(context(base.withDisplayedTitles(emptyMap()))).selectedCount)
            assertFalse(after.matchesPreview(games[0].gameId, "abc123.zip", "nes", false))
            assertTrue(after.matchesPreview(games[1].gameId, "abc123.zip", "nes", false))
        }
    }

    @Test fun titleAwareSelectionWaitsForPublicationOfANewLocalGame() = kotlinx.coroutines.runBlocking {
        withLibraryScanFixture { fixture ->
            val initial = publishBulkLibrary(fixture, 1)
            val previous = initial.games().map { it.gameId }.toSet()
            assertTrue(UnifiedLibraryPublicationProgress.forStore(initial.store, "en-US").publish()
                is UnifiedLibraryPublication.Published)
            // A later scan publishes local browse before the unified index catches up. The old unified head
            // cannot borrow the newly published local game's membership, even though its identity is valid.
            val b = publishBulkLibrary(fixture, 2)
            val game = b.games().first { it.gameId !in previous }
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Title).forUnified().withDisplayedTitles(emptyMap())
            val context = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
            val draft = b.selections.read(context)
            assertEquals(LibrarySelectionResult.IdentityChanged, b.selections.edit(
                LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select,
                    game.gameId, game.identityLinkRevision)))
            assertEquals(draft, b.selections.read(context))
            assertTrue(UnifiedLibraryPublicationProgress.forStore(b.store, "en-US").publish()
                is UnifiedLibraryPublication.Published)
            assertEquals(1L, b.select(listOf(game), context).selectedCount)
        }
    }

    @Test fun titleIdentityIsImmutableStableAndSeparateFromHistoricalSpecifications() {
        val base = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
            LibraryGameQuery.Order.Ranking,
            SearchQuery(SearchIntent.Find, "astral courier", emptySet(), emptySet(), "")).forUnified()
        val titles = linkedMapOf("first" to "Astral Courier", "second" to "Other Title")
        val frozen = base.withDisplayedTitles(titles)
        assertEquals(frozen.specification,
            base.withDisplayedTitles(titles.entries.reversed().associate { it.toPair() }).specification)
        titles["first"] = "Edited Title"
        assertEquals("Astral Courier", frozen.displayedTitles["first"])
        assertNotEquals(frozen.specification, frozen.withDisplayedTitles(titles).specification)
        val empty = frozen.withDisplayedTitles(emptyMap())
        assertNotEquals(base.specification, empty.specification)
        assertNotEquals(frozen.specification, empty.specification)
        assertEquals(base.withDisplayedTitles(emptyMap()).specification, empty.specification)
        assertTrue(base.specification.startsWith("library-game-query5:"))
        assertEquals(base.specification, base.forUnified().specification)
        assertEquals(frozen.specification, frozen.withDisplayedTitles(frozen.displayedTitles).specification)
        val many = (1..10_000).associate { UUID(0, it.toLong()).toString() to "Astral Courier $it" }
        assertTrue(base.withDisplayedTitles(many).specification.length < 4096)
    }

}
