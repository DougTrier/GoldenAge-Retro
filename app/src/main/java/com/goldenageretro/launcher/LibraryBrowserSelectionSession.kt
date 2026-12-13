/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.scrape.BatchProgress
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.rememberScreenScraperArtworkReady
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import java.util.UUID

/** Multi-select & batch artwork session state owned by [LibraryBrowser]. */
@Stable
internal class LibrarySelectionSession(
    val selection: LibrarySelectionOwner?,
    val currentSelection: () -> LibrarySelectionOwner?,
    val composedSelections: MutableMap<UUID, Int>,
    val batch: LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>,
    val screenScraperReady: Boolean,
    val selectedFreeArt: FreeArtBatch.Progress?,
    val selectedFreeArtLabel: String,
    val run: BatchProgress?,
)

/**
 * Manages the Library's frozen multi-select query, [LibrarySelectionOwner], window/lifecycle favorite-work
 * abandonment, and batch ScreenScraper/FreeArt progress subscriptions.
 */
@Composable
internal fun rememberLibrarySelectionSession(
    shelf: LibraryShelf,
    scope: CoroutineScope,
    resources: Resources,
    lifecycle: Lifecycle,
    hostView: View,
    started: Boolean,
    choiceView: PlatformLibraryView,
    primaryLocaleTag: String,
    query: LibraryQuery?,
    matchSort: LibraryMatchSort,
    matchSorted: Boolean,
    localOnly: Boolean,
    selecting: Boolean,
    platformMenu: String?,
    onReopenPlatformMenu: (String) -> Unit,
    onSelectionStoppedMessage: (String) -> Unit,
    refreshSelectionRead: () -> Unit,
): LibrarySelectionSession {
    val ready = query as? LibraryQuery.Ready
    val parsedSelection = ready?.parsed
    val selectionTitles = ready?.matches?.displayedTitles.orEmpty()
    val selectionGenres = ready?.takeIf { it.dependsOnGenres }?.genreAuthority
    val categoryTitle = ready?.matches?.takeIf { it.categoryTitleFallback }
    val selectionQuery = remember(
        choiceView, primaryLocaleTag, parsedSelection, selectionGenres, query != null, matchSorted, localOnly,
        selectionTitles, categoryTitle,
    ) {
        if (localOnly || query != null && parsedSelection == null) null else {
            (if (categoryTitle != null) {
                categoryTitle.freezeCategoryTitle(
                    choiceView.scope, choiceView.filter, primaryLocaleTag, matchSort.order(true), choiceView.collection,
                )
            } else if (selectionGenres != null && parsedSelection != null) {
                LibraryGameQuery.freezeEffective(
                    choiceView.scope, choiceView.filter, primaryLocaleTag, matchSort.order(searching = true),
                    parsedSelection, choiceView.collection, selectionGenres,
                )
            } else {
                LibraryGameQuery.freeze(
                    choiceView.scope, choiceView.filter, primaryLocaleTag, matchSort.order(query != null),
                    parsedSelection, choiceView.collection,
                )
            })?.forUnified()?.withDisplayedTitles(selectionTitles)
        }
    }
    val selection = remember(selectionQuery?.specification, selectionTitles) {
        selectionQuery?.let { frozen ->
            val searching = ready != null
            LibrarySelectionOwner(frozen, shelf, scope, refreshSelectionRead) { failure ->
                // A fresh search drops the old owner, including its selection bar message.
                if (searching) onSelectionStoppedMessage(resources.getString(failure))
            }
        }
    }
    val currentSelection by rememberUpdatedState(selection)
    val composedSelections = remember(selection) { mutableStateMapOf<UUID, Int>() }
    DisposableEffect(selection) {
        onDispose {
            if (selection?.capturing == true) {
                onSelectionStoppedMessage(resources.getString(R.string.selection425_stopped))
            }
            selection?.retire()
        }
    }
    LaunchedEffect(selection, started) {
        val owner = selection ?: return@LaunchedEffect
        if (!started) { owner.stop(); return@LaunchedEffect }
        combine(
            snapshotFlow { composedSelections.keys.take(145).sortedBy { it.toString() } to owner.token },
            owner.drafts.hints(),
        ) { input, _ -> input.first }.catch { failure ->
            if (failure is CancellationException) throw failure
            owner.unavailable()
        }.collect { ids -> owner.refresh(ids) }
    }
    DisposableEffect(selection, hostView, lifecycle) {
        val inputOwner = selection
        fun retirePreparing() { if (inputOwner != null) LibraryFavoriteWork.abandon(inputOwner) }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { has -> if (!has) retirePreparing() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) retirePreparing()
        }
        hostView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(observer)
        onDispose {
            retirePreparing()
            if (hostView.viewTreeObserver.isAlive) hostView.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(observer)
        }
    }
    val batchPlatform = rememberSaveable { mutableStateOf<String?>(null) }
    val batch = remember { LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>(batchPlatform) }
    val screenScraperReady = rememberScreenScraperArtworkReady(
        selecting || platformMenu != null || batch.offeredFor != null || batch.captured != null,
    )
    val offered = batch.captured
    if (offered != null && (offered.owner !== selection || !offered.freeArt && !screenScraperReady)) {
        LaunchedEffect(offered) { batch.closeCaptured(offered) }
    }
    if (started && selection != null && selection.captureRefresh.pending && !selection.busy && !selection.uncertain) {
        // A refusal has no owner to wait for. Dismissal and a completed handoff both release the same seal.
        LaunchedEffect(selection, offered, LibraryFavoriteWork.active?.inputOwner) {
            selection.captureRefresh.release(
                selection, currentSelection, batch.captured?.owner, LibraryFavoriteWork.active?.inputOwner,
            )
        }
    }
    val selectedFreeArt by FreeArtBatch.progress.collectAsState()
    val selectedFreeArtLabel = stringResource(R.string.freeart_selected_label)
    LaunchedEffect(Unit) { batch.reopensMenu(platformMenu != null)?.let(onReopenPlatformMenu) }
    val run by BatchScrape.progress.collectAsState()
    return LibrarySelectionSession(
        selection = selection,
        currentSelection = { currentSelection },
        composedSelections = composedSelections,
        batch = batch,
        screenScraperReady = screenScraperReady,
        selectedFreeArt = selectedFreeArt,
        selectedFreeArtLabel = selectedFreeArtLabel,
        run = run,
    )
}
