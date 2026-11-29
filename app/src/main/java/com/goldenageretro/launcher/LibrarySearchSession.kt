/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.SearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The computed answer and verification, before the page rechecks request, input and collection ownership. */
internal data class LibrarySearchEvaluation(
    val matches: LibraryEffectiveGenreSearchInput.UnifiedMatches?,
    val needsGenreMatch: Boolean,
    val currentGenres: LibraryEffectiveGenreAuthority?,
    val verifiedGenres: Boolean,
)

/** The same scoped input for game matching and platform metadata; current exclusions are read inside its fence. */
internal suspend fun readSearchView(context: Context,
    choice: PlatformLibraryView): LibraryEffectiveGenreSearchInput.UnifiedReady =
    withContext(Dispatchers.IO) {
        LibraryEffectiveGenreSearchInput.readUnified(context, choice.scope, choice.filter, choice.collection,
            includeOffline = false)
            ?.let { input ->
                val titles = GameArt.shared(context).searchTitles(input.games.map { it.gameId.toString() })
                input.withDisplayedTitles(titles)
            }
            ?: error("Scoped Library search unavailable")
    }

/** One view's games prepared for search, matched with the same search as voice and typing everywhere (INV-166). */
internal class ShelfSearch(val input: LibraryEffectiveGenreSearchInput.UnifiedReady, val traceId: Long) {
    private val games = input.games
    val authority: LibraryEffectiveGenreAuthority get() = input.authority
    /** True when the scope searched holds no games at all. */
    val empty: Boolean get() = games.isEmpty()
    /** Initials for the Library's existing A–Z jump rule, with # for other names. */
    val initials: Set<String> = jumpKeys(games.map { it.title })

    /** True when [words] name a game here strongly, by the search's own strong-title policy (baseline 248 C1). */
    fun strongTitle(words: String): Boolean = input.strongTitle(words)

    fun interpret(words: String): SearchQuery = input.interpret(words)

    /** Matching and effective-genre verification run after preparation, each with its own background permit. */
    suspend fun evaluate(context: Context, words: String): LibrarySearchEvaluation {
        val matches = resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.Default) {
                    val parsed = interpret(words)
                    val effective = if (parsed.genreIds.isEmpty()) input else withContext(Dispatchers.IO) {
                        checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, input, parsed))
                    }
                    effective.match(parsed)
                }
            }
        }
        val needsGenreMatch = GenreRefreshPolicy.requiresGenreAuthorityMatch(
            matches != null && matches.parsed.genreIds.isNotEmpty())
        val currentGenres = if (!needsGenreMatch) null else resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) { checkNotNull(LibraryEffectiveGenreSearchInput.authority(context)) }
            }
        }
        return LibrarySearchEvaluation(matches, needsGenreMatch, currentGenres,
            !needsGenreMatch || currentGenres == authority)
    }
}
