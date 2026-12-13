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
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.LibraryPlatformGroup
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.persistence.UnifiedLibraryGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Aggregated platform, favorites, hidden, exclusion, and unified-sidebar metadata reads for [LibraryBrowser]. */
@Stable
internal class LibraryMetadataSnapshot(
    val selectedPlatformsRead: LibraryRead<LibraryPlatformRead.Ready>,
    val platformsRead: LibraryRead<Pair<Long, List<ShelfPlatform>>>,
    val favoritesRead: LibraryRead<Long>,
    val hiddenRead: LibraryRead<Long>,
    val excluded: LibraryRead<Set<String>>,
    val excludedState: State<LibraryRead<Set<String>>>,
    val liveHiddenRead: () -> LibraryRead<Long>,
    val platforms: Pair<Long, List<ShelfPlatform>>?,
    val providerRows: List<Pair<String, Long>>,
    val unifiedAll: Long?,
    val favorites: Long?,
    val hiddenCount: Long?,
    val exclusions: Set<String>?,
    val exclusionsFailed: Boolean,
    val readFailed: Boolean,
)

/**
 * Reads and fences ordinary vs. collection-scoped library metadata without running reads during local-only searches.
 */
@Composable
internal fun rememberLibraryMetadataSnapshot(
    context: Context,
    shelf: LibraryShelf,
    localOnly: Boolean,
    reload: Int,
    favoriteChanges: Int,
    selectedCollection: LibraryCollectionSelector?,
    ordinary: Boolean,
    collectionFence: LibraryCollectionInputFence?,
    started: Boolean,
    liveResourceOnly: () -> Boolean,
    syncListedGames: (Context) -> Unit,
): LibraryMetadataSnapshot {
    val favoritesKey = reload to favoriteChanges
    var gamesShown by remember { mutableStateOf(!localOnly) }
    var gameReload by remember { mutableIntStateOf(reload) }
    var gameFavoriteChanges by remember { mutableIntStateOf(favoriteChanges) }
    SideEffect {
        if (!localOnly) {
            gamesShown = true; gameReload = reload; gameFavoriteChanges = favoriteChanges
        }
    }
    val readKey = if (localOnly) gameReload else reload
    val ordinaryPlatformsRead by rememberGameRead(gamesShown && ordinary, readKey) { shelf.platforms() }
    val ordinaryFavoritesRead by rememberGameRead(
        gamesShown && ordinary,
        readKey to if (localOnly) gameFavoriteChanges else favoriteChanges,
    ) { favoriteMetadata1211(context, shelf, null) }
    val ordinaryHiddenReadState = rememberGameRead(gamesShown && ordinary, readKey) { shelf.hidden() }
    val ordinaryHiddenRead = ordinaryHiddenReadState.value
    val selectedPlatformsRead by key(selectedCollection) {
        rememberGameRead(gamesShown && !ordinary && !localOnly, readKey) {
            LibrarySearchInput.platforms(context, LibraryBrowseScope.LIBRARY_VISIBLE, collection = selectedCollection)
                as? LibraryPlatformRead.Ready ?: error("Selected platform metadata unavailable")
        }
    }
    val selectedFavoritesRead by key(selectedCollection) {
        rememberGameRead(
            gamesShown && !ordinary && !localOnly,
            readKey to if (localOnly) gameFavoriteChanges else favoriteChanges,
        ) { favoriteMetadata1211(context, shelf, selectedCollection) }
    }
    val selectedHiddenReadState = key(selectedCollection) {
        rememberGameRead(gamesShown && !ordinary && !localOnly, readKey) {
            LibrarySearchInput.platforms(context, LibraryBrowseScope.LOCAL_HIDDEN, collection = selectedCollection)
                as? LibraryPlatformRead.Ready ?: error("Selected hidden metadata unavailable")
        }
    }
    val selectedHiddenRead = selectedHiddenReadState.value
    val firstSelectedProof = selectedPlatformsRead.readyFor(readKey)?.collection
        ?: selectedFavoritesRead.readyFor(readKey to gameFavoriteChanges)?.second
        ?: selectedHiddenRead.readyFor(readKey)?.collection
    SideEffect { if (!liveResourceOnly() && started) firstSelectedProof?.let { collectionFence?.admit(it) } }
    val platformsRead = if (ordinary) ordinaryPlatformsRead
    else selectedPlatformsRead.mapCollectionRead(collectionFence) {
        it.summary.visibleCount to it.groups.sortedWith(
            compareByDescending<LibraryPlatformGroup> { group -> group.games }.thenBy { group -> group.platformId },
        ).map { group -> ShelfPlatform(group.platformId, group.games) }
    }
    val favoritesRead =
        (if (ordinary) ordinaryFavoritesRead else selectedFavoritesRead).mapFavoriteCount1211(collectionFence)
    val hiddenRead = if (ordinary) ordinaryHiddenRead
    else selectedHiddenRead.mapCollectionRead(collectionFence) { it.summary.visibleCount }
    val excludedState = rememberGameRead(gamesShown, readKey) {
        LibraryBrowseCatalog.open(context).let { c -> try { c.outOfViewGames() } finally { c.close() } }
    }
    val excluded = excludedState.value
    val unifiedSidebar by produceState(emptyList<Pair<String, Long>>() to (null as Long?), reload, selectedCollection) {
        syncListedGames(context)
        value = withContext(Dispatchers.IO) {
            val read = UnifiedLibraryGroups.read(context, collection = selectedCollection)
            UnifiedProviderRows.of(read) to UnifiedProviderRows.allGames(read)
        }
    }
    val exclusionsFailed = excluded.failedFor(reload)
    return LibraryMetadataSnapshot(
        selectedPlatformsRead = selectedPlatformsRead,
        platformsRead = platformsRead,
        favoritesRead = favoritesRead,
        hiddenRead = hiddenRead,
        excluded = excluded,
        excludedState = excludedState,
        liveHiddenRead = {
            if (ordinary) ordinaryHiddenReadState.value
            else selectedHiddenReadState.value.mapCollectionRead(collectionFence) { it.summary.visibleCount }
        },
        platforms = platformsRead.readyFor(reload),
        providerRows = unifiedSidebar.first,
        unifiedAll = unifiedSidebar.second,
        favorites = favoritesRead.readyFor(favoritesKey),
        hiddenCount = hiddenRead.readyFor(reload),
        exclusions = excluded.readyFor(reload),
        exclusionsFailed = exclusionsFailed,
        readFailed = platformsRead.failedFor(reload) || favoritesRead.failedFor(favoritesKey) ||
            hiddenRead.failedFor(reload) || exclusionsFailed,
    )
}

/** Manages opening, closing, and incremental paging of the active [LibraryPageSession]. */
@Composable
internal fun LibraryCatalogPagingEffects(
    context: Context,
    catalog: MutableState<LibraryPageSession?>,
    browseView: BrowseView,
    pages: LibraryBrowsePages<BrowseView>,
    grid: LazyGridState,
    localOnly: Boolean,
    liveLocalOnly: () -> Boolean,
    accept: (LibraryBrowseView, BrowseView) -> Unit,
    openSession: suspend () -> LibraryPageSession = { LibraryPages.open(context) },
    deferFirstPage: Boolean = false,
) {
    DisposableEffect(catalog) { onDispose { catalog.value?.close() } }
    var browseHeld by remember { mutableStateOf<BrowseView?>(null) }
    var browseResume by remember { mutableIntStateOf(0) }
    LaunchedEffect(localOnly) {
        if (!localOnly && browseHeld != null) { browseHeld = null; browseResume++ }
    }
    val retry = pages.retriedFor(browseView)
    val waitForSearch by rememberUpdatedState(deferFirstPage)
    LaunchedEffect(catalog, browseView, browseResume, retry) {
        val into = browseView
        // A fresh platform page validates up to 48 cards on the same writer as the visible search.
        // Wait only at entry. Clearing or finishing the query resumes this occurrence once. Switching
        // platform disposes the waiter and a later keystroke cannot restart an admitted page.
        if (!retry && waitForSearch) snapshotFlow { waitForSearch }.first { !it }
        if (retry && !pages.holds(into)) return@LaunchedEffect
        if (liveLocalOnly()) { browseHeld = into; return@LaunchedEffect }
        pages.begin(into)
        if (into.exclusions == null) {
            catalog.value?.close(); catalog.value = null; pages.loading = false; return@LaunchedEffect
        }
        pages.loading = true
        restartRead(
            catalog, close = { it.close() },
            open = { withContext(Dispatchers.IO) { openSession() } },
            read = { opened ->
                withContext(Dispatchers.IO) {
                    opened.first(into.choice.scope, into.choice.filter, into.letter, into.choice.collection)
                }
            },
            publish = { accept(it, into) }, fail = { pages.failed = true }, settle = { pages.loading = false },
        )
    }
    LaunchedEffect(grid, catalog, browseView, retry) {
        val into = browseView
        libraryPagingSignals(
            { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }, { pages.next }, { pages.loading },
        ).collect { (last, _, _) ->
            val token = pages.next ?: return@collect
            val session = catalog.value ?: return@collect
            if (liveLocalOnly() || !pages.holds(into) || pages.loading || pages.failed || last < pages.games.size - 4) {
                return@collect
            }
            pages.loading = true
            var restarting = false
            ownedRead(
                { catalog.value === session && pages.holds(into) },
                read = { withContext(Dispatchers.IO) { session.next(token) } },
                publish = { answer ->
                    restarting = pages.retryContinuation(answer, into, token)
                    if (!restarting) accept(answer, into)
                },
                fail = { pages.failed = true },
                // Keep loading until the replacement first page settles. No stale token can wake this collector.
                settle = { if (!restarting) pages.loading = false },
            )
        }
    }
}
