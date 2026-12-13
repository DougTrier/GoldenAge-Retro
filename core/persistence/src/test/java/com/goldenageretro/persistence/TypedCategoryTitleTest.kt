/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TypedCategoryTitleTest {
    private val title = "Mario Kart 7 (USA)"
    private val category = SearchInterpreter.parse("Kart", listOf(title))

    @Test fun bareCategoryCanFindAStrongTitleOnlyAfterAnEmptyResult() {
        assertEquals(setOf("kart-racing"), category.genreIds)
        assertNull(category.typedCategoryTitle(false) { error("No title lookup for existing category results") })
        assertNull(category.typedCategoryTitle(true) { false })
        val match = category.typedCategoryTitle(true) {
            SearchMatcher.score(it, SearchMatcher.titleKey(title)) > SearchMatcher.SOUND_ALIKE
        }
        assertEquals(SearchQuery(SearchIntent.Find, "kart", emptySet(), emptySet(), "kart"), match)
        assertEquals(setOf("kart-racing"), category.genreIds)
    }

    @Test fun commandsPhrasesAndExistingTitleQueriesSkipTheFallback() {
        val phrases = listOf("Kart games", "show me kart", "Kart on Nintendo 3DS", "play kart", "kart racing",
            "American Football", "Monday Night Football")
        val queries = phrases.map { SearchInterpreter.parse(it, listOf(title)) } +
            SearchInterpreter.parse("Kart", listOf("Kart"))
        queries.forEach { query ->
            assertNull(query.typedCategoryTitle(true) { error("Unexpected title lookup for $query") })
        }
    }

    @Test(expected = CancellationException::class)
    fun cancelledTitleLookupDoesNotReturnTheEarlierEmptyResult() {
        category.typedCategoryTitle(true) { throw CancellationException() }
    }
}
