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

/**
 * Missing-metadata coverage for a previously verified effective Library input (437; INV-90/166/332).
 * A resolved empty set is known metadata; None is unknown. This checks the exact projection/scope, never source
 * authorization, freshness or durability, which remain the reader's responsibility. Legacy coverage is unchanged.
 */
object EffectiveGenreCoverage {
    /** Same title/system/hidden eligibility as the shared matcher, with effective metadata presence kept distinct. */
    fun of(query: SearchQuery, games: Collection<SearchGame>,
        resolutions: Map<UUID, GenreProvenance.Resolution>): GenreSearchCoverage.Coverage {
        if (query.genreIds.isEmpty()) return GenreSearchCoverage.Coverage.NotAsked
        val seen = HashSet<String>()
        val known = HashSet<String>()
        if (resolutions.size != games.size) return GenreSearchCoverage.Coverage.Unavailable
        for (game in games) {
            if (!seen.add(game.gameId)) return GenreSearchCoverage.Coverage.Unavailable
            val id = canonical(game.gameId) ?: return GenreSearchCoverage.Coverage.Unavailable
            when (val resolution = resolutions[id]) {
                GenreProvenance.Resolution.None -> if (game.genreIds.isNotEmpty())
                    return GenreSearchCoverage.Coverage.Unavailable
                is GenreProvenance.Resolution.Resolved -> {
                    if (resolution.gameId != game.gameId || resolution.genreIds != game.genreIds ||
                        resolution.genreIds.any { it !in GenreWords.IDS }) return GenreSearchCoverage.Coverage.Unavailable
                    known += game.gameId
                }
                else -> return GenreSearchCoverage.Coverage.Unavailable
            }
        }
        val eligible = SearchMatcher.all(query.copy(genreIds = emptySet()), games)
        return GenreSearchCoverage.Coverage.Counted(eligible.size, eligible.count { it.game.gameId !in known })
    }

    private fun canonical(value: String): UUID? = try {
        UUID.fromString(value).takeIf { it.toString() == value }
    } catch (_: IllegalArgumentException) { null }
}
