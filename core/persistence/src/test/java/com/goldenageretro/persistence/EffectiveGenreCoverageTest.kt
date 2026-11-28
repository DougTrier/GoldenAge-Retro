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
import org.junit.Test

/** Effective presence, scope and shared matcher truth; fictional games, no source/network/storage authority (437). */
class EffectiveGenreCoverageTest {
    private val id = UUID(0, 1)
    private val other = UUID(0, 2)
    private val query = SearchQuery(SearchIntent.Find, "", emptySet(), setOf("racing"), "")
    private fun game(forId: UUID = id, genres: Set<String> = emptySet(), platform: String = "super-nintendo",
        hidden: Boolean = false) = SearchGame(forId.toString(), "Quiet Meadow", platform, genres, hidden)
    private fun user(forId: UUID = id, genres: Set<String> = emptySet()) = GenreProvenance.resolve(forId.toString(),
        GenreProvenance.UserGenres(forId.toString(), GenreWords.VERSION, genres, 1, 0), emptyList(), emptyList())
    private fun coverage(games: List<SearchGame>, resolutions: Map<UUID, GenreProvenance.Resolution>,
        asked: SearchQuery = query) = EffectiveGenreCoverage.of(asked, games, resolutions)
    private val unavailable = GenreSearchCoverage.Coverage.Unavailable

    @Test fun explicitEmptyUserChoiceIsKnownAndMatchesNothing() {
        val games = listOf(game())
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 0), coverage(games, mapOf(id to user())))
        assertTrue(SearchMatcher.all(query, games).isEmpty())
        // Legacy callers retain their historical empty-ID semantics.
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 1), GenreSearchCoverage.of(query, games))
    }

    @Test fun completeEmptySourceObservationIsKnown() {
        val source = GenreProvenance.resolve(id.toString(), null, listOf(GenreProvenance.SourceGenres(
            "screenscraper", 1, id.toString(), GenreWords.VERSION, emptySet(), 1, 0)),
            listOf(GenreProvenance.SourceAuthorization("screenscraper", 1)))
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 0), coverage(listOf(game()), mapOf(id to source)))
    }

    @Test fun unknownMetadataRemainsMissingWithoutGuessingFromTitle() {
        val racer = game().copy(title = "Turbo Racer")
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 1),
            coverage(listOf(racer), mapOf(id to GenreProvenance.Resolution.None)))
        assertTrue(SearchMatcher.all(query, listOf(racer)).isEmpty())
    }

    @Test fun mixedKnownEmptyAndUnknownCountsEachGameOnce() {
        val games = listOf(game(), game(other))
        val resolutions = mapOf(id to user(), other to GenreProvenance.Resolution.None)
        assertEquals(GenreSearchCoverage.Coverage.Counted(2, 1), coverage(games, resolutions))
        assertEquals(coverage(games, resolutions), coverage(games.reversed(), resolutions))
    }

    @Test fun platformAndHiddenEligibilityRemainTheSharedMatcherRules() {
        val games = listOf(game(), game(other, platform = "playstation", hidden = true))
        val resolutions = mapOf(id to user(), other to GenreProvenance.Resolution.None)
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 0),
            coverage(games, resolutions, query.copy(platformIds = setOf("super-nintendo"))))
    }

    @Test fun canonicalChildGenreRemainsKnownAndMatchesItsParent() {
        val games = listOf(game(genres = setOf("kart-racing")))
        assertEquals(GenreSearchCoverage.Coverage.Counted(1, 0),
            coverage(games, mapOf(id to user(genres = setOf("kart-racing")))))
        assertEquals(listOf(id.toString()), SearchMatcher.all(query, games).map { it.game.gameId })
    }

    @Test fun ordinaryTitleQueryDoesNotAskForGenreCoverage() {
        assertEquals(GenreSearchCoverage.Coverage.NotAsked,
            coverage(listOf(game()), emptyMap(), query.copy(genreIds = emptySet())))
    }

    @Test fun duplicateGameIdentityRefusesInsteadOfPickingOne() {
        assertEquals(unavailable, coverage(listOf(game(), game()), mapOf(id to user(), other to user(other))))
    }

    @Test fun missingAndExtraResolutionKeysRefuse() {
        assertEquals(unavailable, coverage(listOf(game()), emptyMap()))
        assertEquals(unavailable, coverage(listOf(game()), mapOf(other to user(other))))
        assertEquals(unavailable, coverage(listOf(game()), mapOf(id to user(), other to user(other))))
    }

    @Test fun malformedResolutionRefusesEvenOutsideTheMatchedPlatform() {
        val games = listOf(game(), game(other, platform = "playstation"))
        assertEquals(unavailable, coverage(games, mapOf(id to user(), other to GenreProvenance.Resolution.Unavailable(
            GenreProvenance.Reason.UnknownGenre)), query.copy(platformIds = setOf("super-nintendo"))))
    }

    @Test fun aResolutionForAnotherGameCannotSupplyMetadataPresence() {
        assertEquals(unavailable, coverage(listOf(game()), mapOf(id to user(other))))
    }

    @Test fun projectionDisagreementCannotMasqueradeAsKnownOrMissing() {
        assertEquals(unavailable, coverage(listOf(game(genres = setOf("racing"))), mapOf(id to user())))
        assertEquals(unavailable, coverage(listOf(game(genres = setOf("racing"))),
            mapOf(id to GenreProvenance.Resolution.None)))
    }

    @Test fun noncanonicalGenreOrIdentityRefusesAndInputsRemainUnchanged() {
        val forged = (user() as GenreProvenance.Resolution.Resolved).copy(genreIds = setOf("made-up"))
        val games = listOf(game(genres = setOf("made-up")))
        val resolutions = mapOf(id to forged)
        assertEquals(unavailable, coverage(games, resolutions))
        assertEquals(setOf("made-up"), games.single().genreIds)
        assertEquals(forged, resolutions[id])
        assertEquals(unavailable, coverage(listOf(game().copy(gameId = "1")), mapOf(id to user())))
    }
}
