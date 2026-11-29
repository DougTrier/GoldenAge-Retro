/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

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
        }
    }

}
