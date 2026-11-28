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

/** Exact selected Library preview scope and its canonical user genres, or a truthful refusal (431). */
sealed interface LibraryGenreSearchRead {
    /** Complete selected scope and its verified canonical genre snapshot. */
    data class Ready(val scoped: LibrarySearchRead.Ready<LibraryGamePreview>,
        val genres: Map<UUID, Set<String>>, val authority: LibraryGenreAuthority) : LibraryGenreSearchRead
    /** No successful counts or empty match set may be inferred from this refusal. */
    data class Refused(val reason: LibraryPlatformRefusal) : LibraryGenreSearchRead
}

/**
 * Additive genre input; legacy previews and Voice readers retain their existing contracts. The whole preview input
 * is still the foundation whole-library read, not indexed/100k qualification. Genre SQL is bounded per browse page;
 * one full store-revision fence covers all pages so no mixed or malformed data becomes a successful empty query.
 */
object LibraryGenreSearchInput {
    /** Read only the requested Library scope and fence all of its genre batches. */
    suspend fun read(context: Context, scope: LibraryBrowseScope,
        filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null): LibraryGenreSearchRead {
        currentCoroutineContext().ensureActive()
        return try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                val before = catalog.genreStamp()
                val authority = catalog.genreAuthority()
                if (authority == null) refused()
                else when (val input = LibrarySearchInput.previews(context, scope, filter, collection)) {
                    is LibrarySearchRead.Refused -> LibraryGenreSearchRead.Refused(input.reason)
                    is LibrarySearchRead.Ready -> complete(catalog, before, authority, input)
                }
            } finally {
                catalog.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            refused()
        }
    }

    /** Marker verification only; a missing/refused marker never means unchanged. */
    suspend fun authority(context: Context): LibraryGenreAuthority? {
        currentCoroutineContext().ensureActive()
        try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                val found = catalog.genreAuthority()
                currentCoroutineContext().ensureActive()
                return found
            } finally { catalog.close() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return null
        }
    }

    /** Internal boundary observation is a test hook only; it grants no authority and replaces no final check. */
    internal suspend fun complete(catalog: LibraryBrowseCatalog, before: UserGenreStamp,
        authority: LibraryGenreAuthority, input: LibrarySearchRead.Ready<LibraryGamePreview>,
        boundary: suspend () -> Unit = {}): LibraryGenreSearchRead {
        val genres = LinkedHashMap<UUID, Set<String>>()
        for (start in input.games.indices step UserGenreSearch.MAX_GAMES) {
            val page = input.games.subList(start, minOf(input.games.size, start + UserGenreSearch.MAX_GAMES))
            currentCoroutineContext().ensureActive()
            val batch = catalog.userGenres(before, page.map { UserGenreLookup(it.gameId, it.identityLinkRevision) })
            val usable = batch is UserGenreBatch.Ready && batch.genres.keys == page.map { it.gameId }.toSet() &&
                batch.genres.all { (id, values) -> genres.put(id, values) == null }
            if (!usable) return refused()
            boundary()
        }
        currentCoroutineContext().ensureActive()
        return if (catalog.genreStamp() != before || catalog.genreAuthority() != authority) refused()
        else LibraryGenreSearchRead.Ready(input, Collections.unmodifiableMap(genres), authority)
    }

    private fun refused() = LibraryGenreSearchRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
}
