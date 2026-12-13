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
import android.content.res.Resources
import android.view.View
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.CoroutineScope
import java.text.NumberFormat

/**
 * Composition-scoped collaborators and saveable navigation states for [LibraryBrowser].
 *
 * Grouping these stable references keeps [LibraryBrowser] and its region composables compact and readable without
 * passing dozens of individual plumbing parameters down the tree.
 */
internal class LibraryBrowserSession(
    val context: Context,
    val resources: Resources,
    val scope: CoroutineScope,
    val lifecycle: Lifecycle,
    val hostView: View,
    val windowInfo: WindowInfo,
    val shelf: LibraryShelf,
    val art: GameArt,
    val coverStyle: CoverStyle,
    val launcher: GameLauncher,
    val jumpOwner: JumpOrderOwner,
    val providerPlay: UnifiedProviderPlay,
    val providerChoices: ProviderPlayWithStore,
    val mixedRoutes: MixedGameRoutes,
    val playWithFor: MutableState<String?>,
    val playWithSlot: LibraryPlayWithSlot<LibraryCoreAccess>,
    val isRebuilding: () -> Boolean,
    val pageInput: InputTurn,
    val anchor: LibraryGridAnchor,
    val anchorInput: InputTurn,
    val proofCardRenders: MutableMap<String, ProofCardRender>,
    val platformOwner: PlatformSearchOwner,
    val pages: LibraryBrowsePages<BrowseView>,
    val grid: LazyGridState,
    val pools: OwnedPreparation<LibrarySearchKey, ShelfSearch>,
    val genreRetryGuard: GenreRetryGuard,
    val cardFocus: FocusRequester,
    val anchorCardFocus: FocusRequester,
    val anchorPrimary: FocusRequester,
    val numbers: NumberFormat,
    val arrangement: PlatformArrangement.State,
    val searchWords: LibrarySearchWords,
    val matchSort: LibraryMatchSort,
    val searchFirst: Boolean,
    val anchorRestore: Any?,
    val viewState: MutableState<PlatformLibraryView?>,
    val viewingState: MutableState<String?>,
    val letterState: MutableState<String?>,
    val platformMenuState: MutableState<String?>,
    val hiddenPlatformsOpenState: MutableState<Boolean>,
) {
    var view: PlatformLibraryView? by viewState
    var viewing: String? by viewingState
    var letter: String?
        get() = letterState.value
        set(value) {
            if (letterState.value == value) return
            // Letter pages start at the requested initial. Clearing it returns to the first ranked cards.
            // Retaining a previous grid offset here would skip the beginning of either list.
            grid.requestScrollToItem(0)
            letterState.value = value
        }
    var platformMenu: String? by platformMenuState
    var hiddenPlatformsOpen: Boolean by hiddenPlatformsOpenState

    val choiceView: PlatformLibraryView get() = view ?: ALL_VIEW
    val favoritesOnly: Boolean get() = choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE
    val hiddenOnly: Boolean get() = choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN
    val words: String get() = searchWords.words
    val searching: Boolean get() = words.isNotBlank()
    val localOnly: Boolean get() = searching && !LocalSearchScope.GAMES.games

    fun searchKey(state: LibraryBrowserUiState) = LibrarySearchKey(choiceView, state, art.searchRevision)

    fun liveChoice(): PlatformLibraryView = view ?: ALL_VIEW
    fun liveWords(): String = searchWords.words
    fun liveLocalOnly(): Boolean = liveWords().isNotBlank() && !LocalSearchScope.GAMES.games
    fun liveResourceOnly(): Boolean = liveWords().isNotBlank() && !LocalSearchScope.GAMES.library
    fun liveFiltered(): Boolean = view != null || letter != null || liveWords().isNotBlank()

    fun stopPlayWith(keepCoreAccess: Boolean = false) {
        playWithSlot.stop(keepCoreAccess, isRebuilding()) { launcher.retireBeforeDispatch() }
    }
}

@Composable
internal fun rememberLibraryBrowserSession(
    restore: LocalReturn?,
    reload: Int,
    lifecycle: Lifecycle = LocalLifecycleOwner.current.lifecycle,
    anchor: LibraryGridAnchor = rememberSaveable(saver = LibraryGridAnchor.Saver) { LibraryGridAnchor() },
    anchorRestore: Any? = remember { if (anchor.key != null) Any() else null },
): LibraryBrowserSession {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val hostView = LocalView.current
    val windowInfo = LocalWindowInfo.current
    val shelf = remember { LibraryShelf.open(context) }
    val art = remember { GameArt.shared(context) }
    val coverStyle = rememberCoverStyle()
    val launcher = remember { GameLauncher.open(context) }
    DisposableEffect(launcher) { onDispose { launcher.close() } }
    val jumpOwner = remember(scope) { JumpOrderOwner(scope) }
    val providerPlay = remember {
        UnifiedProviderPlay(context) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }
    val providerChoices = remember(context) { ProviderPlayWithStore(context) }
    val mixedRoutes = remember(context) { MixedGameRoutes(context) }
    val playWithFor = rememberSaveable { mutableStateOf<String?>(null) }
    val playWithSlot = remember(playWithFor) { LibraryPlayWithSlot<LibraryCoreAccess>(playWithFor) }
    val isRebuilding = rebuilding()
    val pageInput = remember { InputTurn() }
    val anchorInput = remember { InputTurn() }
    val proofCardRenders = remember { mutableMapOf<String, ProofCardRender>() }
    val platformOwner = remember { PlatformSearchOwner() }
    val pages = remember { LibraryBrowsePages<BrowseView>() }
    val grid = rememberLazyGridState()
    val pools = remember {
        OwnedPreparation<LibrarySearchKey, ShelfSearch>(scope)
    }
    val genreRetryGuard = remember { GenreRetryGuard() }
    val cardFocus = remember { FocusRequester() }
    val anchorCardFocus = remember { FocusRequester() }
    val anchorPrimary = remember { FocusRequester() }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val arrangement = PlatformArrangement.state ?: remember { PlatformArrangement.load(context) }
    val viewState = rememberSaveable(stateSaver = PlatformLibraryView.Saver) { mutableStateOf(restoredView(restore)) }
    val viewingState = rememberSaveable { mutableStateOf<String?>(null) }
    val letterState = rememberSaveable(viewState.value) { mutableStateOf<String?>(null) }
    val typedWords = rememberSaveable { mutableStateOf(restore?.takeIf { !it.heard }?.query.orEmpty()) }
    val heardMemory = rememberHeardQueryMemory()
    val searchWords = remember(typedWords, heardMemory) { LibrarySearchWords(typedWords, heardMemory.words) }
    val choiceView = viewState.value ?: ALL_VIEW
    val sortedState = rememberSaveable(searchWords.words, LocalSearchScope.GAMES, choiceView, reload) {
        mutableStateOf(false)
    }
    val groupState = rememberSaveable(searchWords.words, LocalSearchScope.GAMES, choiceView, reload) {
        mutableStateOf<String?>(null)
    }
    val lettersState = rememberSaveable { mutableStateOf(false) }
    val matchSort = remember(sortedState, groupState, lettersState) {
        LibraryMatchSort(sortedState, groupState, lettersState)
    }
    val platformMenuState = rememberSaveable { mutableStateOf<String?>(null) }
    val hiddenPlatformsOpenState = rememberSaveable { mutableStateOf(false) }
    val searchFirst = remember { restore != null }
    return remember(
        context, resources, scope, lifecycle, hostView, windowInfo, coverStyle, arrangement, matchSort, letterState,
    ) {
        LibraryBrowserSession(
            context = context, resources = resources, scope = scope, lifecycle = lifecycle, hostView = hostView,
            windowInfo = windowInfo, shelf = shelf, art = art, coverStyle = coverStyle, launcher = launcher,
            jumpOwner = jumpOwner, providerPlay = providerPlay, providerChoices = providerChoices,
            mixedRoutes = mixedRoutes, playWithFor = playWithFor, playWithSlot = playWithSlot,
            isRebuilding = isRebuilding, pageInput = pageInput, anchor = anchor, anchorInput = anchorInput,
            proofCardRenders = proofCardRenders, platformOwner = platformOwner, pages = pages, grid = grid,
            pools = pools, genreRetryGuard = genreRetryGuard, cardFocus = cardFocus, anchorCardFocus = anchorCardFocus,
            anchorPrimary = anchorPrimary, numbers = numbers, arrangement = arrangement, searchWords = searchWords,
            matchSort = matchSort, searchFirst = searchFirst, anchorRestore = anchorRestore, viewState = viewState,
            viewingState = viewingState, letterState = letterState, platformMenuState = platformMenuState,
            hiddenPlatformsOpenState = hiddenPlatformsOpenState,
        )
    }
}
