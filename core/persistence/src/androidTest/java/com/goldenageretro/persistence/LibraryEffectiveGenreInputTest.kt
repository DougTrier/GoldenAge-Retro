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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline436 additive effective Library input over real published fixtures. The legacy user-only input keeps its
 * exact behavior; the effective input reads source genres and fences them with the independent source marker. No
 * personal data, network, vault key, title-derived genre or launch authority.
 */
@RunWith(AndroidJUnit4::class)
class LibraryEffectiveGenreInputTest {
    private fun library(extra: Int = 2, test: suspend (LibraryScanFixture, LibraryBrowseCatalog) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = extra
            fixture.roots(1)
            publishLibrary(fixture)
            val catalog = LibraryBrowseCatalog.forTesting(fixture.store, "en-US")
            try { test(fixture, catalog) } finally { catalog.close() }
        }
    }

    private suspend fun read(catalog: LibraryBrowseCatalog, selected: LibrarySearchRead.Ready<LibraryGamePreview>,
        boundary: suspend () -> Unit = {}): LibraryEffectiveGenreSearchRead =
        LibraryEffectiveGenreSearchInput.complete(catalog, checkNotNull(catalog.effectiveGenreStamp()), selected, boundary)

    @Test fun aSourceOnlyRacingGameIsAnEffectiveRacingMatchWithItsResolution() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        val (racing, empty, unknown) = selected.games
        effectiveEnable(f.store)
        effectiveSource(f.store, racing.flow(), setOf(2884))
        effectiveSource(f.store, empty.flow(), emptySet())
        val ready = flowShaped<LibraryEffectiveGenreSearchRead.Ready>(read(catalog, selected))
        assertEquals(selected.games.map { it.gameId }.toSet(), ready.genres.keys)
        assertEquals(ready.genres.keys, ready.resolutions.keys)
        assertEquals(setOf("racing"), ready.genres.getValue(racing.gameId))
        val source = flowShaped<GenreProvenance.Resolution.Resolved>(ready.resolutions.getValue(racing.gameId))
        assertTrue(source.provenance is GenreProvenance.Provenance.Source)
        assertEquals(emptySet<String>(), ready.genres.getValue(empty.gameId))
        assertTrue("complete empty stays a Resolved empty set",
            ready.resolutions.getValue(empty.gameId) is GenreProvenance.Resolution.Resolved)
        assertEquals(emptySet<String>(), ready.genres.getValue(unknown.gameId))
        assertEquals("unknown stays None", GenreProvenance.Resolution.None, ready.resolutions.getValue(unknown.gameId))
        assertEquals(checkNotNull(catalog.effectiveGenreAuthority()), ready.authority)
    }

    @Test fun theLegacyUserOnlyInputIsUnchangedBySourceGenres() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        val game = selected.games.first()
        effectiveEnable(f.store)
        effectiveSource(f.store, game.flow(), setOf(2884))
        val legacy = flowShaped<LibraryGenreSearchRead.Ready>(LibraryGenreSearchInput.complete(catalog,
            catalog.genreStamp(), checkNotNull(catalog.genreAuthority()), selected))
        assertTrue("legacy query3 input keeps its user-only meaning", legacy.genres.getValue(game.gameId).isEmpty())
    }

    @Test fun aSourceOnlyRevocationChangesOnlyTheEffectiveAuthority() = library { f, catalog ->
        val game = effectiveScoped(f.store).games.first()
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, game.flow(), setOf(2884))
        val shared = catalog.genreStamp()
        val user = catalog.genreAuthority()
        val effective = checkNotNull(catalog.effectiveGenreAuthority())
        effectiveSignOut(f.store, reference)
        assertEquals(shared, catalog.genreStamp())
        assertEquals(user, catalog.genreAuthority())
        assertNotEquals("source-only revocation must be visible", effective, catalog.effectiveGenreAuthority())
    }

    @Test fun aSourceOnlyRevocationBetweenPagesRefusesTheWholeInput() = library(extra = 80) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size > EffectiveGenreSearch.MAX_GAMES)
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games.last().flow(), setOf(2884))
        var boundaries = 0
        val result = read(catalog, selected) { if (boundaries++ == 0) effectiveSignOut(f.store, reference) }
        assertTrue("$result", result is LibraryEffectiveGenreSearchRead.Refused)
        assertEquals(1, boundaries)
    }

    @Test fun aSourceOnlyRevocationAtTheFinalBoundaryRefuses() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size <= EffectiveGenreSearch.MAX_GAMES)
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games.first().flow(), setOf(2884))
        val result = read(catalog, selected) { effectiveSignOut(f.store, reference) }
        assertTrue("$result", result is LibraryEffectiveGenreSearchRead.Refused)
    }

    @Test fun aSourceObservationAtTheFinalBoundaryRefuses() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        val result = read(catalog, selected) { effectiveSource(f.store, selected.games.first().flow(), setOf(2884)) }
        assertTrue("$result", result is LibraryEffectiveGenreSearchRead.Refused)
    }

    @Test fun aMalformedRequestedSourceRowRefusesTheWholeInput() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        val game = selected.games.first()
        effectiveEnable(f.store)
        effectiveSource(f.store, game.flow(), setOf(2884))
        effectiveUser(f.store, game.flow(), listOf("puzzle"))
        effectiveCorruptSource(f.store, game.flow(), "mappingVersion=99")
        assertTrue(read(catalog, selected) is LibraryEffectiveGenreSearchRead.Refused)
    }

    /**
     * Root C1: the actual Ready genres through the shared interpreter and matcher. Typed "racing games" and the
     * identical already-heard words match only the stored-source racing game; a user override or explicit empty choice
     * over the same source racing observation never matches. Interpreter/matcher parity only, not microphone/UI proof.
     */
    @Test fun typedAndHeardRacingWordsMatchOnlyTheEffectiveSourceRacingGame() = library(extra = 4) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size >= 4)
        val (racing, overridden, emptied, unknown) = selected.games
        effectiveEnable(f.store)
        for (game in listOf(racing, overridden, emptied)) effectiveSource(f.store, game.flow(), setOf(2884))
        effectiveUser(f.store, overridden.flow(), listOf("puzzle"))
        effectiveUser(f.store, emptied.flow(), emptyList())
        val ready = flowShaped<LibraryEffectiveGenreSearchRead.Ready>(read(catalog, selected))
        assertTrue(ready.resolutions.getValue(overridden.gameId).let {
            it is GenreProvenance.Resolution.Resolved && it.provenance is GenreProvenance.Provenance.User })
        assertTrue(ready.resolutions.getValue(emptied.gameId).let {
            it is GenreProvenance.Resolution.Resolved && it.provenance is GenreProvenance.Provenance.User &&
                it.genreIds.isEmpty() })
        assertEquals(GenreProvenance.Resolution.None, ready.resolutions.getValue(unknown.gameId))
        val searchable = ready.scoped.games.map { game ->
            SearchGame(game.gameId.toString(), game.title.orEmpty(), game.platformId.orEmpty(),
                ready.genres.getValue(game.gameId))
        }
        val titles = searchable.map { it.title }
        val typed = SearchInterpreter.parse("racing games", titles)
        assertTrue("typed words name the racing genre: $typed", "racing" in typed.genreIds)
        val heard = SearchInterpreter.parse(typed.heard, titles)
        assertEquals("heard words interpret identically", typed.genreIds, heard.genreIds)
        val typedMatches = SearchMatcher.all(typed, searchable).map { it.game.gameId }
        val heardMatches = SearchMatcher.all(heard, searchable).map { it.game.gameId }
        assertEquals(listOf(racing.gameId.toString()), typedMatches)
        assertEquals(typedMatches, heardMatches)
    }

    /** Root: isolate source revision from the independent shared-read fence and other authority fields. */
    @Test fun observationRevisionAloneChangesTheEffectiveAuthority() = library { f, catalog ->
        val game = effectiveScoped(f.store).games.first()
        effectiveEnable(f.store)
        effectiveSource(f.store, game.flow(), setOf(2884))
        val before = checkNotNull(catalog.effectiveGenreAuthority())
        effectiveSource(f.store, game.flow(), emptySet())
        val after = checkNotNull(catalog.effectiveGenreAuthority())
        assertTrue("a new observation advances the independent source marker", after.sourceRevision > before.sourceRevision)
        assertNotEquals("source revision alone must invalidate the authority", before, after)
        assertEquals("no other authority field changed", before.copy(sourceRevision = after.sourceRevision), after)
    }

    @Test fun cancellationRemainsCancellation() = library { f, catalog ->
        val selected = effectiveScoped(f.store)
        var caught = false
        try { read(catalog, selected) { throw CancellationException("owned test boundary") } }
        catch (_: CancellationException) { caught = true }
        assertTrue(caught)
    }
}
