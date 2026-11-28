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

/** The whole published library as search input, or why it could not be read. */
sealed interface SearchLibraryRead {
    data class Ready(val games: List<SearchGame>) : SearchLibraryRead
    /** Nothing has been scanned and published yet. */
    data object NoLibrary : SearchLibraryRead
    /** The library could not be read consistently; the caller may try again. */
    data object Unavailable : SearchLibraryRead
}

/** Where a search read is between its bounded reads: after a page, or before its final check. Tests observe these. */
internal enum class SearchReadBoundary { Page, Final }

/**
 * Search input for the foundation Voice search screen (IMPLEMENTATION-BASELINE-29). Reads every page of one published
 * browse generation, hidden games included and marked, so [SearchMatcher.page] applies the hidden-games rule itself.
 * This is a whole-library read; indexed search at scale is IMP-07.04.
 */
object SearchLibrary {
    suspend fun read(context: Context): SearchLibraryRead {
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            return read(catalog)
        } finally {
            catalog.close()
        }
    }

    /**
     * [boundary] is a test hook, empty in production: it runs after each page and before the final check, so a test can
     * commit a change exactly there. It grants nothing and replaces no check.
     */
    internal suspend fun read(catalog: LibraryBrowseCatalog,
        boundary: suspend (SearchReadBoundary) -> Unit = {}): SearchLibraryRead {
        // Each game's own durable genres, fenced to one store revision: a choice committed while the pages are read
        // makes the whole read unavailable, never a mix of two revisions (baseline 125, INV-90/166/332).
        val stamp = catalog.genreStamp()
        val games = mutableListOf<SearchGame>()
        // A removed folder's or unticked subfolder's games leave search at once, not at the next scan (INV-181, INV-267).
        val removed = catalog.outOfViewGames()
        var view = catalog.firstFiltered(LibraryBrowseScope.SOURCE_ALL)
        var result: SearchLibraryRead? = null
        while (result == null) {
            val current = view
            result = when (current) {
                is LibraryBrowseView.Page -> {
                    val shown = current.games.filter { it.gameId.toString() !in removed }
                    val lookups = shown.map { UserGenreLookup(it.gameId, it.identityLinkRevision) }
                    // One bounded batch per page, never a query per game; any refusal ends the whole read.
                    val genres = (catalog.userGenres(stamp, lookups) as? UserGenreBatch.Ready)?.genres
                    if (genres == null) SearchLibraryRead.Unavailable
                    else {
                        shown.forEach { g ->
                            games += SearchGame(g.gameId.toString(), g.title.orEmpty(), g.platformId.orEmpty(),
                                genres[g.gameId].orEmpty(), hidden = g.hidden == true)
                        }
                        boundary(SearchReadBoundary.Page)
                        val next = current.nextToken
                        if (next == null) finish(catalog, stamp, games, boundary)
                        else { view = catalog.next(next); null }
                    }
                }
                LibraryBrowseView.NoView -> SearchLibraryRead.NoLibrary
                else -> SearchLibraryRead.Unavailable
            }
        }
        return result
    }

    /** Ready only when the store is still at [stamp] after the last page, a one-page or empty read included. */
    private suspend fun finish(catalog: LibraryBrowseCatalog, stamp: UserGenreStamp, games: List<SearchGame>,
        boundary: suspend (SearchReadBoundary) -> Unit): SearchLibraryRead {
        boundary(SearchReadBoundary.Final)
        return if (catalog.genreStamp() == stamp) SearchLibraryRead.Ready(games) else SearchLibraryRead.Unavailable
    }

    /** The canonical platform ID for [platformId] (aliases resolved), as launch routes name systems. */
    fun canonicalSystem(platformId: String): String = PlatformRegistry.canonical(platformId)

    /** Shipped alternate IDs for matching names only; callers keep the exact stored platform key (254). */
    fun systemAliases(platformId: String): List<String> {
        val canonical = PlatformRegistry.canonical(platformId)
        return PlatformRegistry.ALIASES.filterValues { it == canonical }.keys.toList()
    }

    /** A system's maker from the shipped platform table ("Nintendo", "Sega"), or null when the table does not know it. */
    fun systemMaker(platformId: String): String? {
        val id = PlatformRegistry.canonical(platformId)
        return PlatformTable.ENTRIES.firstOrNull { it.platformId == id }?.maker
    }

    /** A system's display name from the shipped platform table, or its ID when the table does not know it. */
    fun systemName(platformId: String): String {
        val id = PlatformRegistry.canonical(platformId)
        return PlatformTable.ENTRIES.firstOrNull { it.platformId == id }?.displayName ?: platformId
    }
}
