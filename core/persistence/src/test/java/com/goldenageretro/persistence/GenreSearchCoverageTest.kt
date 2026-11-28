/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.GenreSearchCoverage.Coverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether a genre search can be answered from the games' own stored genres (baseline 118; INV-152/166/332): the games in
 * the search's title and system scope, through the shared interpreter and matcher, counted once each, with those that have
 * no stored canonical genre counted as unknown — never guessed from a title, folder or system. Titles are fictional.
 */
class GenreSearchCoverageTest {
    private fun game(id: String, title: String, platform: String = "super-nintendo", genres: Set<String> = emptySet(),
        hidden: Boolean = false) = SearchGame(id, title, platform, genres, hidden)
    private fun query(text: String, games: List<SearchGame>) = SearchInterpreter.parse(text, games.map { it.title })
    private fun coverage(text: String, games: List<SearchGame>) = GenreSearchCoverage.of(query(text, games), games)

    private val unknown = listOf(game("a", "Cloud Harbor Dash"), game("b", "Sunset Karts"), game("c", "Deep Orbit", "playstation"))

    @Test fun `no games give an empty count, never a missing one`() {
        assertEquals(Coverage.Counted(eligible = 0, missing = 0), coverage("racing games", emptyList()))
    }

    @Test fun `when no game has a stored genre every eligible game is counted missing`() {
        assertEquals(Coverage.Counted(eligible = 3, missing = 3), coverage("racing games", unknown))
        assertTrue("and nothing is matched", SearchMatcher.all(query("racing games", unknown), unknown).isEmpty())
    }

    @Test fun `one game with a stored genre is known and matched`() {
        val games = unknown + game("d", "Night Market Racer", genres = setOf("racing"))
        assertEquals(Coverage.Counted(eligible = 4, missing = 3), coverage("racing games", games))
        assertEquals(listOf("d"), SearchMatcher.all(query("racing games", games), games).map { it.game.gameId })
    }

    @Test fun `partial metadata counts only the games without a stored genre`() {
        val games = listOf(game("a", "Night Market Racer", genres = setOf("racing")), game("b", "Harbor Lights", genres = setOf("puzzle")),
            game("c", "Quiet Meadow"), game("d", "Turbo Racer Classic"))
        assertEquals(Coverage.Counted(eligible = 4, missing = 2), coverage("racing games", games))
    }

    @Test fun `hidden games are neither eligible nor counted missing`() {
        val games = unknown + game("h", "Secret Harbor", hidden = true) + game("k", "Hidden Racer", genres = setOf("racing"), hidden = true)
        assertEquals(Coverage.Counted(eligible = 3, missing = 3), coverage("racing games", games))
    }

    @Test fun `a system in the search limits the count to that system`() {
        val games = unknown + game("n", "Ring Rush", "gamecube")
        assertEquals(Coverage.Counted(eligible = 2, missing = 2), coverage("racing games on snes", games))
    }

    @Test fun `title words in a genre search limit the count to those titles`() {
        val games = unknown + game("e", "Cloud Harbor Rally")
        val asked = query("cloud harbor racing games", games)
        assertEquals(setOf("racing"), asked.genreIds)
        assertEquals(Coverage.Counted(eligible = 2, missing = 2), GenreSearchCoverage.of(asked, games))
    }

    @Test fun `a child genre is known for its parent search and not missing`() {
        val games = listOf(game("k", "Sunset Karts", genres = setOf("kart-racing")), game("m", "Quiet Meadow"))
        assertEquals(Coverage.Counted(eligible = 2, missing = 1), coverage("racing games", games))
        assertEquals(listOf("k"), SearchMatcher.all(query("racing games", games), games).map { it.game.gameId })
    }

    @Test fun `a stored genre that is not a listed genre counts as unknown`() {
        val games = listOf(game("x", "Odd Game", genres = setOf("made-up")), game("y", "Night Market Racer", genres = setOf("racing")))
        assertEquals(Coverage.Counted(eligible = 2, missing = 1), coverage("racing games", games))
    }

    @Test fun `a game with several genres is counted once`() {
        val games = listOf(game("a", "Harbor Brawl", genres = setOf("racing", "fighting", "made-up")), game("b", "Quiet Meadow"))
        assertEquals(Coverage.Counted(eligible = 2, missing = 1), coverage("racing games", games))
    }

    @Test fun `a duplicated game id makes coverage unavailable instead of picking a row`() {
        val games = unknown + game("a", "Cloud Harbor Dash", genres = setOf("racing"))
        assertEquals(Coverage.Unavailable, coverage("racing games", games))
        assertEquals(Coverage.Unavailable, coverage("racing games", unknown + unknown.first()))
    }

    @Test fun `the order of the games does not change the count`() {
        val games = unknown + game("d", "Night Market Racer", genres = setOf("racing")) + game("e", "Quiet Meadow", "gamecube")
        val expected = coverage("racing games", games)
        for (order in listOf(games.reversed(), games.sortedBy { it.title }, games.shuffled(java.util.Random(7)))) {
            assertEquals(expected, coverage("racing games", order))
        }
    }

    @Test fun `the order of a game's genres does not change the count`() {
        val one = listOf(game("a", "Harbor Brawl", genres = linkedSetOf("fighting", "racing")))
        val other = listOf(game("a", "Harbor Brawl", genres = linkedSetOf("racing", "fighting")))
        assertEquals(coverage("racing games", one), coverage("racing games", other))
    }

    @Test fun `counting changes no game`() {
        val games = unknown + game("d", "Night Market Racer", genres = setOf("racing"))
        val before = games.toList()
        coverage("racing games", games)
        assertEquals(before, games)
        assertEquals(setOf("racing"), games.last().genreIds)
    }

    @Test fun `complete metadata with no match is a genuine zero match`() {
        val games = listOf(game("a", "Harbor Lights", genres = setOf("puzzle")), game("b", "Ring Rush", genres = setOf("wrestling")))
        assertEquals(Coverage.Counted(eligible = 2, missing = 0), coverage("racing games", games))
        assertTrue(SearchMatcher.all(query("racing games", games), games).isEmpty())
    }

    @Test fun `metadata on another system is not counted for a system search`() {
        val games = listOf(game("a", "Night Market Racer", "gamecube", setOf("racing")), game("b", "Quiet Meadow"))
        assertEquals(Coverage.Counted(eligible = 1, missing = 1), coverage("racing games on snes", games))
    }

    @Test fun `a title named like a genre is a title search with nothing to explain`() {
        val games = listOf(game("r", "Racing"), game("m", "Quiet Meadow"))
        val asked = query("racing", games)
        assertTrue(asked.genreIds.isEmpty())
        assertEquals(Coverage.NotAsked, GenreSearchCoverage.of(asked, games))
    }

    @Test fun `no genre is inferred from a title, folder or system`() {
        val games = listOf(game("t", "Turbo Racer Classic"), game("k", "Kart Racing Deluxe", "kart-racing"), game("s", "Racing (Racers)"))
        assertEquals(Coverage.Counted(eligible = 3, missing = 3), coverage("racing games", games))
        assertTrue("none is made a racing game", SearchMatcher.all(query("racing games", games), games).isEmpty())
    }

    @Test fun `games without genres are counted across every system in scope`() {
        val games = listOf(game("a", "Cloud Harbor Dash"), game("b", "Deep Orbit", "playstation"), game("c", "Ring Rush", "gamecube"),
            game("d", "Night Market Racer", "playstation", setOf("racing")))
        assertEquals(Coverage.Counted(eligible = 4, missing = 3), coverage("racing games", games))
    }

    @Test fun `only a genre search asks, and a genre invitation needs a stored genre`() {
        assertEquals(Coverage.NotAsked, coverage("cloud harbor", unknown))
        assertEquals(Coverage.NotAsked, coverage("games on snes", unknown))
        assertFalse("no stored genre: no genre invitation", GenreSearchCoverage.known(unknown))
        assertFalse("a hidden game's genre does not count", GenreSearchCoverage.known(unknown + game("h", "Hidden", genres = setOf("racing"), hidden = true)))
        assertFalse("an unlisted genre does not count", GenreSearchCoverage.known(unknown + game("x", "Odd", genres = setOf("made-up"))))
        assertTrue(GenreSearchCoverage.known(unknown + game("d", "Night Market Racer", genres = setOf("racing"))))
        assertFalse("nothing read, nothing invited", GenreSearchCoverage.known(emptyList()))
    }
}
