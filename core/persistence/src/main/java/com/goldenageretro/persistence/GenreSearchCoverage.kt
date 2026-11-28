/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * Whether a genre search can be answered from the games' own stored genres (GENRE-CONTRACT.md; INV-332, baseline
 * 118). A game with no listed genre of its own is unknown: absent details are not evidence that no game matches, and
 * no genre is ever guessed from a title, folder or system. Pure: it reads only the games and the search it is given,
 * through the shared [SearchMatcher], and changes nothing.
 */
object GenreSearchCoverage {
    /** What the games say about one search's genres. */
    sealed interface Coverage {
        /** Not a genre search: nothing to explain. */
        data object NotAsked : Coverage

        /** A game ID is listed more than once: no row is picked and no count is guessed. */
        data object Unavailable : Coverage

        /**
         * [eligible] visible games are in the search's title and system scope, each counted once; [missing] of them
         * have no listed genre of their own, so the genre search could not check them.
         */
        data class Counted(val eligible: Int, val missing: Int) : Coverage
    }

    /**
     * The coverage of [query]'s genres over [games]: the games the shared matcher admits for the same search with its
     * genre filter removed (its title, system and hidden rules unchanged), and how many of them have no listed genre.
     */
    fun of(query: SearchQuery, games: Collection<SearchGame>): Coverage = when {
        query.genreIds.isEmpty() -> Coverage.NotAsked
        games.distinctBy { it.gameId }.size != games.size -> Coverage.Unavailable
        else -> SearchMatcher.all(query.copy(genreIds = emptySet()), games).let { eligible ->
            Coverage.Counted(eligible.size, eligible.count { !known(it.game) })
        }
    }

    /** True when a visible game has a listed genre of its own: only then is a general genre invitation honest. */
    fun known(games: Collection<SearchGame>): Boolean = games.any { !it.hidden && known(it) }

    private fun known(game: SearchGame): Boolean = game.genreIds.any { it in GenreWords.IDS }
}
