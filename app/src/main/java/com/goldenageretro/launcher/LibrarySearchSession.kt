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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The complete scope and revisions of a prepared pool. Text edits reuse the same pool. */
internal data class LibrarySearchKey(
    val view: PlatformLibraryView,
    val reload: Int,
    val selectionRead: Int,
    val artRevision: Long,
    val genreReload: Int,
) {
    constructor(view: PlatformLibraryView, state: LibraryBrowserUiState, artRevision: Long) :
        this(view, state.reload, state.selectionRead, artRevision, state.genreReload)
}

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

/** One scoped search pool shared by the Library's typed and spoken requests (INV-166). */
internal class ShelfSearch(val input: LibraryEffectiveGenreSearchInput.UnifiedReady, val traceId: Long) {
    private val games = input.games
    val authority: LibraryEffectiveGenreAuthority get() = input.authority
    /** True when the scope searched holds no games at all. */
    val empty: Boolean get() = games.isEmpty()
    val initials = BrowseInitials(games.asSequence().map { it.title })

    /** True when [words] name a game here strongly, by the search's own strong-title policy (baseline 248 C1). */
    fun strongTitle(words: String): Boolean = input.strongTitle(words)

    fun interpret(words: String): SearchQuery = input.interpret(words)

    /** Matching and effective-genre verification run after preparation, each with its own background permit. */
    suspend fun evaluate(context: Context, words: String, typed: Boolean): LibrarySearchEvaluation {
        val matches = resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.Default) {
                    val parsed = interpret(words)
                    if (parsed.genreIds.isEmpty()) return@withContext input.match(parsed)
                    val effective = withContext(Dispatchers.IO) {
                        checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, input, parsed))
                    }
                    if (typed) effective.matchTyped(parsed) else effective.match(parsed)
                }
            }
        }
        // The decision to fall back still depends on the verified genre search having found nothing.
        val needsGenreMatch = GenreRefreshPolicy.requiresGenreAuthorityMatch(matches?.dependsOnGenres == true)
        val currentGenres = if (!needsGenreMatch) null else resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) { checkNotNull(LibraryEffectiveGenreSearchInput.authority(context)) }
            }
        }
        return LibrarySearchEvaluation(matches, needsGenreMatch, currentGenres,
            !needsGenreMatch || currentGenres == authority)
    }
}

/** Only opening the browse alphabet needs this projection. The requesting page owns the completed set. */
internal class BrowseInitials(private val titles: Sequence<String?>) {
    private var cached: Set<String>? = null

    suspend fun read(): Set<String>? {
        currentCoroutineContext().ensureActive()
        cached?.let { return it }
        val result = resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.Default) {
                    val keys = mutableSetOf<String>()
                    for (batch in titles.chunked(128)) {
                        ensureActive()
                        keys.addAll(jumpKeys(batch))
                    }
                    keys
                }
            }
        } ?: return null
        currentCoroutineContext().ensureActive()
        cached = result
        return result
    }
}
