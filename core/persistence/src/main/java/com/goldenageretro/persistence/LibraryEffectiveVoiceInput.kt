/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Global voice's effective-genre input and its platform inventory, or a truthful refusal (455). */
sealed interface LibraryEffectiveVoiceRead {
    /**
     * The legacy voice shape: every SOURCE_ALL game outside removed or unticked folders, hidden games included and
     * marked, with its effective canonical genres (unknown projects to empty for matching). [resolutions] holds every
     * listed game, [GenreProvenance.Resolution.None] (unknown) distinct from a Resolved empty set. [platforms] is the
     * visible inventory whose count the unhidden games equal. All of it was read under [authority] and one full
     * shared-revision fence; it grants no launch, network or provider authority.
     */
    data class Ready(val platforms: LibraryPlatformRead.Ready, val games: List<SearchGame>,
        val authority: LibraryEffectiveGenreAuthority, val resolutions: Map<UUID, GenreProvenance.Resolution>) :
        LibraryEffectiveVoiceRead

    /** No successful count, empty match set or missing-genre count may be inferred from this refusal. */
    data class Refused(val reason: LibraryPlatformRefusal) : LibraryEffectiveVoiceRead
}

/**
 * Additive effective-genre voice input (baseline 455). [LibrarySearchInput.voice] and [SearchLibrary] keep their
 * historical user-only meaning. This reads the same game set as the legacy voice reader, the same visible platform
 * inventory and folder/choice change fence, and adds the effective genre stamp (full shared revision plus independent
 * source marker and provider authorization) around every page and the final result, so a source-only change refuses
 * the whole input. Genre SQL is one bounded batch of at most [EffectiveGenreSearch.MAX_GAMES] per browse page. Read
 * only: no source-namespace initialization, title guessing, network, vault or write. Still the foundation
 * whole-library read, not indexed/100k qualification.
 */
object LibraryEffectiveVoiceInput {
    /**
     * One paging session reads the stamp, the out-of-view games and every SOURCE_ALL page; the platform inventory is
     * its own single-use session (a platforms read closes its session), exactly as the legacy voice reader takes it.
     */
    suspend fun read(context: Context, includeOffline: Boolean = true): LibraryEffectiveVoiceRead {
        currentCoroutineContext().ensureActive()
        return try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                val inventory = LibraryBrowseCatalog.open(context)
                try { read(catalog, inventory, LibraryShelf.open(context), includeOffline = includeOffline) }
                finally { inventory.close() }
            } finally { catalog.close() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Acquisition or storage failure is a refusal, never an empty successful library.
            currentCoroutineContext().ensureActive()
            refused(LibraryPlatformRefusal.UNAVAILABLE)
        }
    }

    /**
     * [catalog] pages, [inventory] is used only for its one platforms read and [shelf] only for the folder/choice
     * change stamp; all three must be sessions of the same store. [boundary] is a test observation only: it runs after
     * each page and before the final checks, grants nothing and replaces no check.
     */
    internal suspend fun read(
        catalog: LibraryBrowseCatalog,
        inventory: LibraryBrowseCatalog,
        shelf: LibraryShelf,
        boundary: suspend (SearchReadBoundary) -> Unit = {},
        includeOffline: Boolean = true,
    ): LibraryEffectiveVoiceRead {
        val before = catalog.effectiveGenreStamp() ?: return refused(LibraryPlatformRefusal.UNAVAILABLE)
        val scope = (shelf.changeStamp() as? LibraryChangeRead.Current)?.stamp
            ?: return refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
        val groups = when (val read = inventory.platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, null)) {
            is LibraryPlatformRead.Refused -> return refused(read.reason)
            is LibraryPlatformRead.Ready -> read
        }
        currentCoroutineContext().ensureActive()
        if (groups.summary.collection != null || groups.collection != null) {
            return refused(LibraryPlatformRefusal.INVALID_VIEW)
        }
        if (groups.change.against(scope) == LibraryChange.Changed) return refused(LibraryPlatformRefusal.CHANGED)
        // A removed folder's or unticked subfolder's games leave voice at once, as in the legacy reader (INV-181/267).
        val removed = catalog.outOfViewGames()
        val games = ArrayList<SearchGame>()
        val resolutions = LinkedHashMap<UUID, GenreProvenance.Resolution>()
        var view = catalog.firstFiltered(LibraryBrowseScope.SOURCE_ALL)
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = view as? LibraryBrowseView.Page ?: return refused(LibraryPlatformRefusal.UNAVAILABLE)
            val shown = page.games.filter { it.gameId.toString() !in removed }
            for (start in shown.indices step EffectiveGenreSearch.MAX_GAMES) {
                val part = shown.subList(start, minOf(shown.size, start + EffectiveGenreSearch.MAX_GAMES))
                if (!project(catalog, before, part, games, resolutions, includeOffline)) {
                    return refused(LibraryPlatformRefusal.UNAVAILABLE)
                }
            }
            boundary(SearchReadBoundary.Page)
            view = catalog.next(page.nextToken ?: break)
        }
        boundary(SearchReadBoundary.Final)
        currentCoroutineContext().ensureActive()
        val after = (shelf.changeStamp() as? LibraryChangeRead.Current)?.stamp
            ?: return refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
        if (after.against(groups.change) == LibraryChange.Changed) return refused(LibraryPlatformRefusal.CHANGED)
        if (games.count { !it.hidden }.toLong() != groups.summary.visibleCount) {
            return refused(LibraryPlatformRefusal.INVALID_VIEW)
        }
        // The whole shared revision and the effective authority are still the ones every page was read under.
        if (catalog.effectiveGenreStamp() != before) return refused(LibraryPlatformRefusal.UNAVAILABLE)
        currentCoroutineContext().ensureActive()
        return LibraryEffectiveVoiceRead.Ready(groups, Collections.unmodifiableList(games), before.authority,
            Collections.unmodifiableMap(resolutions))
    }

    /**
     * One bounded batch for [part], appended only when every requested game came back exactly once with a usable,
     * canonical resolution. Unique membership is checked across the whole read; false refuses the whole input.
     */
    private suspend fun project(catalog: LibraryBrowseCatalog, stamp: EffectiveGenreStamp,
        part: List<LibraryGamePreview>, games: MutableList<SearchGame>,
        resolutions: MutableMap<UUID, GenreProvenance.Resolution>, includeOffline: Boolean): Boolean {
        val ids = part.map { it.gameId }
        if (ids.toSet().size != ids.size || ids.any { it in resolutions }) return false
        val lookups = part.map { it.effectiveGenreLookup(includeOffline = includeOffline) }
        val batch = catalog.effectiveGenres(stamp, lookups)
        if (batch !is EffectiveGenreBatch.Ready || batch.resolutions.keys != ids.toSet()) return false
        for (game in part) {
            val resolution = batch.resolutions.getValue(game.gameId)
            val genres = matchable(game.gameId, resolution) ?: return false
            resolutions[game.gameId] = resolution
            games += SearchGame(game.gameId.toString(), game.title.orEmpty(), game.platformId.orEmpty(), genres,
                hidden = game.hidden == true)
        }
        return true
    }

    /** Resolved canonical genres of exactly [id], or empty for unknown; null (refusing the input) otherwise. */
    private fun matchable(id: UUID, resolution: GenreProvenance.Resolution): Set<String>? = when (resolution) {
        is GenreProvenance.Resolution.Resolved -> resolution.genreIds.takeIf {
            resolution.gameId == id.toString() && it.all { genre -> genre in GenreWords.IDS }
        }
        GenreProvenance.Resolution.None -> Collections.emptySet()
        is GenreProvenance.Resolution.Unavailable -> null
    }

    private fun refused(reason: LibraryPlatformRefusal) = LibraryEffectiveVoiceRead.Refused(reason)
}
