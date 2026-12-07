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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Mixed search inputs share one committed game/folder scope; failures publish neither group's successful count. */
sealed interface LibrarySearchRead<out T> {
    data class Ready<T>(val platforms: LibraryPlatformRead.Ready, val games: List<T>) : LibrarySearchRead<T>
    data class Refused(val reason: LibraryPlatformRefusal) : LibrarySearchRead<Nothing>
}

/**
 * Shared game/platform input boundary for typed and heard search (254). The existing game readers still establish
 * their own page/genre contracts. This fence adds current folder choices, so an older exclusion set can never be
 * combined with new platform counts. Game reads remain a whole-library foundation, not qualified indexed search.
 */
object LibrarySearchInput {
    /** Only bounded platform metadata; a Platforms-only search reads no per-game rows. */
    suspend fun platforms(context: Context, scope: LibraryBrowseScope = LibraryBrowseScope.LIBRARY_VISIBLE,
        filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null): LibraryPlatformRead {
        currentCoroutineContext().ensureActive()
        try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                return catalog.platforms(scope, filter, collection)
            } finally {
                catalog.close()
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // Current-row activation needs a terminal refusal even when acquiring the catalog itself failed.
            currentCoroutineContext().ensureActive()
            return LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        }
    }

    /** The selected Library view, including a distinct unclassified-only view within Favorites or Hidden. */
    suspend fun previews(context: Context, scope: LibraryBrowseScope,
        filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null): LibrarySearchRead<LibraryGamePreview> =
        fenced(context, scope, filter, collection = collection) { expected ->
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                if (scope == LibraryBrowseScope.LIBRARY_VISIBLE && filter == null && collection == null) {
                    val single = catalog.allVisible(100_000) as? LibraryBrowseView.Page ?: return@fenced null
                    return@fenced single.games
                }
                val games = ArrayList<LibraryGamePreview>()
                var view = catalog.firstScoped(scope, filter, collection = collection)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page = view as? LibraryBrowseView.Page ?: return@fenced null
                    if (collection != null && page.summary.collection != expected.collection) {
                        throw LibraryCollectionScopeQueries.Changed()
                    }
                    games += page.games
                    val next = page.nextToken ?: break
                    view = catalog.next(next)
                }
                games
            } finally {
                catalog.close()
            }
        }

    /** Voice's visible game input and platform inventory, with durable genres fenced around both reads. */
    suspend fun voice(context: Context): LibrarySearchRead<SearchGame> {
        val genres = LibraryBrowseCatalog.open(context)
        try {
            val before = genres.genreStamp()
            val read = fenced(context, LibraryBrowseScope.LIBRARY_VISIBLE, null,
                countGames = { games: List<SearchGame> -> games.count { !it.hidden }.toLong() }) {
                (SearchLibrary.read(context) as? SearchLibraryRead.Ready)?.games
            }
            currentCoroutineContext().ensureActive()
            return if (genres.genreStamp() == before) read
                else LibrarySearchRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        } finally {
            genres.close()
        }
    }

    /**
     * A platform press must still name an actual nonempty row in its original committed scope. This is read-only
     * navigation evidence; neither it nor an old scope authority is accepted by a launch or choice writer.
     */
    suspend fun current(context: Context, expected: LibraryPlatformRead.Ready,
        selected: LibraryPlatformGroup): LibraryPlatformRead {
        if (expected.groups.none { it == selected } || expected.summary.collection != expected.collection) {
            return changedPlatform()
        }
        val collection = expected.collection?.let { LibraryCollectionSelector(it.collectionId) }
        val now = platforms(context, expected.summary.scope, expected.filter, collection)
        currentCoroutineContext().ensureActive()
        return if (now is LibraryPlatformRead.Ready && same(expected, now) &&
            now.groups.any { it == selected }) now else when (now) {
                is LibraryPlatformRead.Refused -> now
                is LibraryPlatformRead.Ready -> changedPlatform()
            }
    }

    private suspend fun <T> fenced(context: Context, scope: LibraryBrowseScope, filter: LibraryPlatformFilter?,
        countGames: (List<T>) -> Long = { it.size.toLong() },
        collection: LibraryCollectionSelector? = null,
        readGames: suspend (LibraryPlatformRead.Ready) -> List<T>?): LibrarySearchRead<T> {
        val shelf = LibraryShelf.open(context)
        val before = (shelf.changeStamp() as? LibraryChangeRead.Current)?.stamp
            ?: return LibrarySearchRead.Refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
        val groups = platforms(context, scope, filter, collection)
        currentCoroutineContext().ensureActive()
        if (groups is LibraryPlatformRead.Refused) return LibrarySearchRead.Refused(groups.reason)
        groups as LibraryPlatformRead.Ready
        if (groups.summary.collection != groups.collection || groups.collection?.collectionId != collection?.collectionId) {
            return LibrarySearchRead.Refused(LibraryPlatformRefusal.INVALID_VIEW)
        }
        if (groups.change.against(before) == LibraryChange.Changed) return changed()
        val games = try { readGames(groups) } catch (failure: CancellationException) { throw failure }
            catch (_: LibraryCollectionScopeQueries.Changed) { return changed() }
            catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        val after = (shelf.changeStamp() as? LibraryChangeRead.Current)?.stamp
            ?: return LibrarySearchRead.Refused(LibraryPlatformRefusal.SCOPE_AUTHORITY_UNAVAILABLE)
        if (after.against(groups.change) == LibraryChange.Changed) return changed()
        if (collection != null) {
            val current = platforms(context, scope, filter, collection)
            currentCoroutineContext().ensureActive()
            if (current is LibraryPlatformRead.Refused) return LibrarySearchRead.Refused(current.reason)
            if (current !is LibraryPlatformRead.Ready || !same(groups, current)) return changed()
        }
        return if (games == null) LibrarySearchRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
            else if (countGames(games) != groups.summary.visibleCount)
                LibrarySearchRead.Refused(LibraryPlatformRefusal.INVALID_VIEW)
            else LibrarySearchRead.Ready(groups, games.toList())
    }

    /** Membership-only staging and ordinary setting revisions cannot invalidate committed game/folder evidence. */
    private fun same(before: LibraryPlatformRead.Ready, after: LibraryPlatformRead.Ready): Boolean =
        after.change.against(before.change) != LibraryChange.Changed && before.summary.copy(updatePending = after.summary.updatePending) == after.summary &&
            before.filter == after.filter && before.collection == after.collection &&
            before.summary.collection == before.collection && after.summary.collection == after.collection

    private fun changed(): LibrarySearchRead.Refused = LibrarySearchRead.Refused(LibraryPlatformRefusal.CHANGED)
    private fun changedPlatform(): LibraryPlatformRead.Refused = LibraryPlatformRead.Refused(LibraryPlatformRefusal.CHANGED)
}
