/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class DisplayedTitleSearchTest {
    private val game = SearchGame("one", "abc123 (USA).zip", "nes", setOf("platform"),
        alternateTitles = listOf("Astral Courier"))
    private val pool = SearchPool(listOf(game))

    @Test fun displayedTitleFingerprintsRetainTheExactLowercaseQuerySixEncoding() {
        val titles = linkedMapOf("z" to "Éclair", "a" to "東京", "empty" to "")
        for (input in listOf(emptyMap<String, String>(), titles)) {
            val hash = MessageDigest.getInstance("SHA-256")
            LibraryDisplayedTitles.update(hash, input)
            val prior = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(prior, LibraryDisplayedTitles.fingerprint(input))
        }
    }

    @Test fun cardTitleAndFilenameBothFindTheSameGameOnce() {
        for (words in listOf("Astral Courier", "abc123", "abc123 (USA).zip")) {
            val query = SearchInterpreter.parse(words, pool)
            assertEquals(listOf("one"), SearchMatcher.all(query, pool).map { it.game.gameId })
            assertEquals(SearchMatcher.all(query, listOf(game)), SearchMatcher.all(query, pool))
        }
    }

    @Test fun editedTitleDoesNotInventAGenreAndFiltersStillApply() {
        val query = SearchQuery(SearchIntent.Find, "astral courier", emptySet(), setOf("racing"), "")
        assertTrue(SearchMatcher.all(query, pool).isEmpty())
        assertTrue(SearchMatcher.all(query.copy(genreIds = emptySet(), platformIds = setOf("wii")), pool).isEmpty())
        val hidden = SearchPool(listOf(game.copy(hidden = true)))
        assertTrue(SearchMatcher.all(query.copy(genreIds = emptySet()), hidden).isEmpty())
    }

    @Test fun aDisplayTitleWithACommandOrGenreWordRetainsTitlePrecedence() {
        val names = SearchPool(listOf(game.copy(alternateTitles = listOf("Search for the Stars", "Golf"))))
        for (words in listOf("Search for the Stars", "Golf")) {
            val query = SearchInterpreter.parse(words, names)
            assertEquals(SearchMatcher.titleKey(words), query.title)
            assertTrue(query.genreIds.isEmpty())
            assertEquals(1, SearchMatcher.all(query, names).size)
        }
    }

}
