/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SearchIntent
import com.goldenageretro.persistence.SearchQuery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for GA-FA-01 and GA-FA-02:
 * - Non-genre Ready searches must not be torn down when genre authority changes.
 * - Genre-word searches refresh deterministically and bound consecutive authority-mismatch retries.
 */
class GenreRefreshPolicyTest {

    @Test fun titleOnlyReadySearchDefersGenreAuthorityInvalidation() {
        val ctx = LibraryQueryContext("Game 42", null, reload = 1, genres = 0)
        val parsedTitleOnly = SearchQuery(
            intent = SearchIntent.entries.first(),
            title = "Game 42",
            platformIds = emptySet(),
            genreIds = emptySet(),
            heard = "Game 42",
        )
        val readyTitleOnly = LibraryQuery.Ready(QueryOccurrence(ctx), emptyList(), parsed = parsedTitleOnly)
        assertTrue(GenreRefreshPolicy.shouldDeferInvalidation(genreInputOwned = false, query = readyTitleOnly))
        assertFalse(GenreRefreshPolicy.requiresGenreAuthorityMatch(usesGenreWords = false))

        // Once the query is cleared or loading a new search, deferred refresh is allowed immediately.
        assertFalse(GenreRefreshPolicy.shouldDeferInvalidation(genreInputOwned = false, query = null))
        assertFalse(GenreRefreshPolicy.shouldDeferInvalidation(genreInputOwned = false, query = LibraryQuery.Loading(QueryOccurrence(ctx))))
    }

    @Test fun backgroundGenreHintNeverCancelsLoadingSearchPool() {
        val ctx = LibraryQueryContext("Mario", null, reload = 1, genres = 0)
        val loading = LibraryQuery.Loading(QueryOccurrence(ctx))
        // Background Room observer hints during active scraping must defer while Loading.
        assertTrue(GenreRefreshPolicy.shouldDeferObserverInvalidation(
            genreInputOwned = false, query = loading, retryRequested = false))
        // Explicit bounded genre-mismatch retry refreshes immediately unless input is owned.
        assertFalse(GenreRefreshPolicy.shouldDeferObserverInvalidation(
            genreInputOwned = false, query = loading, retryRequested = true))
        assertTrue(GenreRefreshPolicy.shouldDeferObserverInvalidation(
            genreInputOwned = true, query = loading, retryRequested = true))
        // Once Loading settles to idle (no query), deferred background hint runs.
        assertFalse(GenreRefreshPolicy.shouldDeferObserverInvalidation(
            genreInputOwned = false, query = null, retryRequested = false))
    }

    @Test fun genreWordReadySearchDoesNotDeferInvalidationUnlessInputOwned() {
        val ctx = LibraryQueryContext("RPG", null, reload = 1, genres = 0)
        val parsedGenre = SearchQuery(
            intent = SearchIntent.entries.first(),
            title = "",
            platformIds = emptySet(),
            genreIds = setOf("rpg"),
            heard = "RPG",
        )
        val readyGenre = LibraryQuery.Ready(QueryOccurrence(ctx), emptyList(), parsed = parsedGenre)
        assertFalse(GenreRefreshPolicy.shouldDeferInvalidation(genreInputOwned = false, query = readyGenre))
        assertTrue(GenreRefreshPolicy.shouldDeferInvalidation(genreInputOwned = true, query = readyGenre))
        assertTrue(GenreRefreshPolicy.requiresGenreAuthorityMatch(usesGenreWords = true))
    }

    @Test fun continuousGenreAuthorityChurnStopsAtRetryLimit() {
        val guard = GenreRetryGuard(maxRetries = 3)
        val base = LibraryQueryContext("RPG", null, reload = 1, genres = 0)
        assertTrue(guard.recordMismatch(base.copy(genres = 0)))
        assertTrue(guard.recordMismatch(base.copy(genres = 1)))
        assertTrue(guard.recordMismatch(base.copy(genres = 2)))
        // Fourth consecutive mismatch on the same logical query must settle rather than loop forever.
        assertFalse(guard.recordMismatch(base.copy(genres = 3)))
        assertFalse(guard.recordMismatch(base.copy(genres = 4)))

        // Changing the logical query (words, platform, or reload) starts a fresh retry budget.
        assertTrue(guard.recordMismatch(base.copy(words = "Action", genres = 5)))
        assertTrue(guard.recordMismatch(base.copy(words = "Action", reload = 2, genres = 6)))
    }

    @Test fun resetClearsRetryBudgetAfterSuccessfulSettlement() {
        val guard = GenreRetryGuard(maxRetries = 2)
        val base = LibraryQueryContext("Racing", "nes", reload = 1, genres = 0)
        assertTrue(guard.recordMismatch(base))
        assertTrue(guard.recordMismatch(base.copy(genres = 1)))
        assertFalse(guard.recordMismatch(base.copy(genres = 2)))
        guard.reset()
        assertTrue(guard.recordMismatch(base.copy(genres = 3)))
    }
}
