/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.appearance.LibraryThemeViewPrivacy
import com.goldenageretro.launcher.appearance.ThemeLibraryContent
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.apps.NativePortsCatalog
import com.goldenageretro.launcher.apps.NativePortsInlinePane
import com.goldenageretro.launcher.apps.NativePortsStore
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.shortcuts.PcSteamCatalog
import com.goldenageretro.launcher.shortcuts.PcSteamInlinePane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.theme.Theme

/** Groups all non-visual side effects for [LibraryBrowser] so the top-level composable stays focused on layout. */
@Composable
internal fun LibraryBrowserEffectsHost(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    catalog: MutableState<LibraryPageSession?>,
    browseView: BrowseView,
    changes: LibraryChangeWatch,
    talk: TalkState,
    voice: TalkHold,
    browseCurrent: Boolean,
    pageLoading: Boolean,
    pageFailed: Boolean,
    exclusions: Set<String>?,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    orderOccurrence: OrderOccurrence?,
    orderedMatches: LibraryOrderedMatches?,
    primaryLocaleTag: String,
    collectionFence: LibraryCollectionInputFence?,
    genreInputOwned: Boolean,
    jumpBlocked: Boolean,
    listening: Boolean,
    filterActive: Boolean,
    modalActive: Boolean,
    deckBus: ThorDeckBus?,
    landing: PlatformLibraryRequest?,
    restore: LocalReturn?,
    scanRunning: Boolean,
    scanFinished: ScanSession.Finished?,
    anchorReady: () -> Boolean,
    anchorBrowse: () -> Boolean,
    cardsLead: () -> Int,
    currentCards: () -> List<LibraryGamePreview>,
    providerRows: List<Pair<String, Long>>,
    previewPicture: List<ProofCardPlacement>?,
    sel: LibrarySelectionSession,
    liveAuthority: () -> PlayWithAuthority,
    liveProofFocusScope: () -> ProofSearchFocus.Scope,
    liveJumpActive: () -> Boolean,
    poolKey: (PlatformLibraryView) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    accept: (LibraryBrowseView, BrowseView) -> Unit,
    onLibraryChanged: () -> Unit,
    onApplyLanding: (PlatformLibraryRequest) -> Unit,
    onApplyRestore: (LocalReturn) -> Unit,
    onClearViewingForModal: () -> Unit,
) {
    LibraryRescanAndNoticeEffects(
        resources = s.resources, scanFinished = scanFinished, scanRunning = scanRunning,
        rescanWatch = ui.rescanWatch, transientNotice = ui.transientNotice,
        getMessage = { vm.current.message }, onClearRescanWatch = { vm.setRescanWatch(null) },
        onShowTransient = vm::showTransientMessage, onClearMessage = { vm.setMessage(null) },
        onClearTransient = vm::clearTransientIfCurrent,
    )
    LibraryCatalogPagingEffects(
        context = s.context, catalog = catalog, browseView = browseView, pages = s.pages, grid = s.grid,
        localOnly = s.localOnly, liveLocalOnly = s::liveLocalOnly, accept = accept,
    )
    LibraryPoolLifecycleEffect(s.pools, poolKey(s.choiceView))
    val genreRefreshDeferred = GenreRefreshPolicy.shouldDeferObserverInvalidation(
        genreInputOwned, query, retryRequested = ui.genreRetryPending,
    )
    val canWarmSearch = ui.started && s.choiceView == ALL_VIEW && !s.searching && s.letter == null &&
        !s.matchSort.lettersShown && !genreInputOwned && !ui.genreRefreshPending && !ui.genreRetryPending &&
        browseCurrent && !pageLoading && !pageFailed && exclusions != null && (s.pages.countFor(browseView) ?: 0L) > 0L
    LibraryObserverAndPrewarmEffects(
        context = s.context, changes = changes, choiceView = s.choiceView, reload = ui.reload,
        genreReload = ui.genreReload, gameScopeOwner = ui.gameScopeOwner, started = ui.started,
        liveStartedFlag = { vm.current.started }, liveReload = { vm.current.reload },
        liveGenreReload = { vm.current.genreReload }, liveGameScopeOwner = { vm.current.gameScopeOwner },
        liveChoice = s::liveChoice, liveResourceOnly = s::liveResourceOnly, liveWords = s::liveWords,
        preparedGenreAuthority = { vm.current.preparedGenreAuthority },
        onPreparedGenreAuthority = vm::setPreparedGenreAuthority, onGenreRefreshPending = vm::markGenreRefreshPending,
        genreRefreshPending = ui.genreRefreshPending, genreRetryPending = ui.genreRetryPending,
        genreRefreshDeferred = genreRefreshDeferred,
        onApplyGenreRefresh = {
            SearchStabilityTrace.record {
                "view_invalidation reason=genre-authority-refresh " +
                    "reload=${vm.current.reload} genres=${vm.current.genreReload}"
            }
            s.pools.retire(poolKey(s.liveChoice()))
            vm.onGenreRefreshApplied()
        },
        pools = s.pools, warmKey = poolKey(s.choiceView), canWarmSearch = canWarmSearch, poolKey = poolKey,
        poolRead = { at, op, req -> poolRead(at, op, req) }, holdsBrowseView = { s.pages.holds(browseView) },
        lettersShown = { s.matchSort.lettersShown }, collectionFence = collectionFence,
        onLibraryChanged = onLibraryChanged,
    )
    LibraryCardReturnEffect(
        cardReturn = ui.cardReturn, cardFocus = s.cardFocus, pageInput = s.pageInput, windowInfo = s.windowInfo,
        hostView = s.hostView, grid = s.grid, cardsLead = cardsLead, currentCards = currentCards,
        isOwnedBase = {
            s.playWithSlot.sheet == null && vm.current.options == null && s.viewing == null &&
                sel.batch.offered == null && s.platformMenu == null && !vm.current.picking &&
                !vm.current.selecting && !sel.batch.progressShown &&
                !isTalkBusyOrAsking(voice.controller.talk) && vm.current.started && liveStarted(s.lifecycle)
        },
        liveCardReturn = { vm.current.cardReturn },
        liveAuthority = liveAuthority,
        onClear = vm::clearCardReturnIfCurrent,
    )
    LibraryAnchorRestoreEffects(
        grid = s.grid, anchor = s.anchor, anchorRestore = s.anchorRestore, anchorSettled = { vm.current.anchorSettled },
        isHeard = { s.searchWords.isHeard }, anchorInput = s.anchorInput, anchorCardFocus = s.anchorCardFocus,
        windowInfo = s.windowInfo, hostView = s.hostView, lifecycle = s.lifecycle, isStarted = { vm.current.started },
        sourceKeySnapshot = {
            listOf(
                s.liveWords(), LocalSearchScope.GAMES, s.liveChoice(), s.letter,
                s.matchSort.titleOrder, s.matchSort.chosenGroup, vm.current.reload,
            )
        },
        isRestoreUnobstructed = {
            vm.current.cardReturn == null && s.playWithSlot.sheet == null && vm.current.options == null &&
                s.viewing == null && sel.batch.offered == null && s.platformMenu == null && !vm.current.picking &&
                !vm.current.selecting && !sel.batch.progressShown && !s.matchSort.lettersShown &&
                sel.batch.captured == null && s.playWithSlot.coreAccess == null &&
                !isTalkBusyOrAsking(voice.controller.talk)
        },
        currentCards = currentCards, cardsLead = cardsLead, anchorReady = anchorReady, anchorBrowse = anchorBrowse,
        pagesState = { Triple(s.pages.next != null, s.pages.loading, s.pages.failed) }, liveAuthority = liveAuthority,
        onAnchorFocusKey = vm::setAnchorFocusKey, onFocusRestored = { vm.setFocusRestored(true) },
        onAnchorSettled = { vm.setAnchorSettled(true) },
    )
    LibraryJumpOrderEffects(
        jumpOwner = s.jumpOwner, orderOccurrence = orderOccurrence, matchSorted = s.matchSort.titleOrder,
        orderedMatches = orderedMatches, primaryLocaleTag = primaryLocaleTag,
        liveJumpActive = liveJumpActive, onRenderedOrder = vm::setRenderedOrder,
    )
    LibraryThemeViewPrivacy(
        ThemeLibraryContent(
            s.words, s.searchWords.isHeard, talk, jumpBlocked || ui.message != null || ui.gameLaunchNotice != null,
            currentCards(), providerRows,
        ),
    )
    LibraryBrowserLifecycleEffects(
        landing = landing, restore = restore, jumpBlocked = jumpBlocked, listening = listening,
        filterActive = filterActive, modalActive = modalActive, deckBus = deckBus, platformOwner = s.platformOwner,
        jumpOwner = s.jumpOwner, changes = changes, onApplyLanding = onApplyLanding,
        onApplyRestore = onApplyRestore, onClearViewingForModal = onClearViewingForModal,
    )
    val proofFocusCovered = genreInputOwned || ui.message != null || ui.gameLaunchNotice != null
    LibraryProofSearchEffects(
        proofSearchFocus = ui.proofSearchFocus, proofSearchPreview = ui.proofSearchPreview,
        previewPicture = previewPicture, query = query, queryOccurrence = queryOccurrence, anchor = s.anchor,
        anchorInput = s.anchorInput, anchorReady = anchorReady(), anchorSettled = ui.anchorSettled,
        proofFocusCovered = proofFocusCovered, started = ui.started, lifecycle = s.lifecycle, hostView = s.hostView,
        windowInfo = s.windowInfo, grid = s.grid, anchorCardFocus = s.anchorCardFocus,
        cardReturnPresent = { vm.current.cardReturn != null }, liveProofSearchFocus = { vm.current.proofSearchFocus },
        liveProofFocusCovered = {
            genreInputOwned || vm.current.message != null || vm.current.gameLaunchNotice != null
        },
        liveAnchorSettled = { vm.current.anchorSettled }, liveStartedFlag = { vm.current.started },
        liveProofFocusScope = liveProofFocusScope, liveAuthority = liveAuthority, currentCards = currentCards,
        cardsLead = cardsLead, anchorFocusKey = { vm.current.anchorFocusKey },
        onAnchorFocusKey = vm::setAnchorFocusKey, onFocusRestored = { vm.setFocusRestored(true) },
        onClearProofFocus = vm::clearProofFocusIfCurrent,
        onClearProofPreview = { vm.clearProofPreviewIfCurrent(it, clearFocus = false) },
        onKeyDismissPreview = { vm.clearProofPreviewIfCurrent(it, clearFocus = true) },
    )
}

/** Viewport shell + Thor deck publication + top/footer chrome + all Library modal hosts. */
@Composable
internal fun LibraryBrowserViewportAndModals(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    changes: LibraryChangeWatch,
    sel: LibrarySelectionSession,
    playWithController: LibraryPlayWithController,
    shelfActions: LibraryShelfActions,
    voice: TalkHold,
    talk: TalkState,
    localNav: LibraryLocalNavState,
    order: MatchOrder?,
    orderedMatches: LibraryOrderedMatches?,
    lettersWithGames: Set<String>?,
    ordinary: Boolean,
    filterActive: Boolean,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    matched: List<LibraryGamePreview>?,
    genreSearch: LibraryQuery.Ready?,
    lastCount: Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?,
    shownGames: List<LibraryGamePreview>,
    currentGames: List<LibraryGamePreview>,
    pageLoading: Boolean,
    status: LibraryBrowserStatus,
    previewPicture: List<ProofCardPlacement>?,
    renderedAuthority: PlayWithAuthority,
    collectionFence: LibraryCollectionInputFence?,
    deckBus: ThorDeckBus?,
    viewCount: () -> Long?,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    onSetWords: (String) -> Unit,
    onPreparePool: () -> Unit,
    onPick: (PlatformLibraryView?) -> Unit,
    onStepLetter: (Int) -> Unit,
    onStartSelecting: (Any) -> Unit,
    onEndSelecting: () -> Unit,
    onOwnChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
    onRetry: () -> Unit,
    onRandomGame: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onShortcuts: (() -> Unit)?,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenFolders: () -> Unit,
) {
    val gap = theme.tight()
    val chromeGap = gap / 4
    val keyboardShown = rememberKeyboardShown()
    val inlineShelf = rememberLibraryInlineShelfState(
        s.context, ui.reload, backEnabled = !s.matchSort.lettersShown && !ui.selecting,
    )
    val onPickAndLeaveInline: (PlatformLibraryView?) -> Unit = { next ->
        inlineShelf.active = null; onPick(next)
    }
    val openInlineShelf: (LibraryInlineShelf) -> Unit = { target ->
        if (ui.selecting) onEndSelecting()
        s.platformOwner.abandonOpening()
        s.jumpOwner.pause()
        s.matchSort.hideLetters()
        s.letter = null
        inlineShelf.active = target
        vm.setPicking(false)
    }
    val activeInlineLabel = when (inlineShelf.active) {
        LibraryInlineShelf.NATIVE_PORTS -> stringResource(R.string.native_ports_title)
        LibraryInlineShelf.PC_STEAM -> stringResource(R.string.shortcuts_title)
        null -> null
    }
    val activeInlineCount = when (inlineShelf.active) {
        LibraryInlineShelf.NATIVE_PORTS -> inlineShelf.nativePortsCount
        LibraryInlineShelf.PC_STEAM -> inlineShelf.pcSteamCount
        null -> null
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < NARROW
        val cardFooterHeights = remember { HeaderUnits() }
        val sidebarPinnedHeights = remember { HeaderUnits() }
        val sidebarRowHeights = remember { HeaderUnits() }
        val sidebarCountHeights = remember { HeaderUnits() }
        var offered by remember { mutableIntStateOf(0) }
        var platformTall by remember { mutableIntStateOf(0) }
        val platformPanelData = LibraryPlatformPanelData(
            s.view, s.choiceView, ordinary, meta.favorites, meta.hiddenCount, meta.unifiedAll,
            meta.platformsRead.last?.second, meta.platformsRead is LibraryRead.Unavailable, meta.platforms != null,
            meta.providerRows, s.arrangement, s.hiddenPlatformsOpen, matched?.size, s.searching, shownGames.size,
            viewCount(), s.numbers, sidebarPinnedHeights, sidebarRowHeights, sidebarCountHeights, ui.pickerEpoch,
            { vm.current.picking }, { vm.current.pickerEpoch }, { vm.current.started }, s.lifecycle,
            nativePortsSelected = inlineShelf.active == LibraryInlineShelf.NATIVE_PORTS,
            nativePortsCount = inlineShelf.nativePortsCount,
            pcSteamSelected = inlineShelf.active == LibraryInlineShelf.PC_STEAM,
            pcSteamCount = inlineShelf.pcSteamCount,
        )
        val platformPanelActions = LibraryPlatformPanelActions(
            onPick = onPickAndLeaveInline,
            canPickLocalPlatform = {
                ordinary || meta.selectedPlatformsRead.readyFor(vm.current.reload)?.let {
                    collectionFence?.admits(it.collection) == true
                } == true
            },
            onOpenFavoriteJobs = {
                if (vm.current.started && liveStarted(s.lifecycle) && s.hostView.hasWindowFocus() &&
                    renderedAuthority.matches(liveAuthority()) && vm.current.favoriteOpening == null &&
                    vm.current.captureOpening == null && s.playWithSlot.sheet == null && vm.current.options == null &&
                    s.viewing == null && sel.batch.captured == null
                ) vm.setFavoriteOpening(FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId))
            },
            onOpenAllMenu = {
                s.platformOwner.abandonOpening(); s.jumpOwner.pause()
                s.platformMenu = ALL_MENU; vm.setPicking(false)
            },
            onOpenPlatformMenu = { pid ->
                s.platformOwner.abandonOpening(); s.jumpOwner.pause()
                s.platformMenu = pid; vm.setPicking(false)
            },
            onToggleHiddenPlatforms = { s.hiddenPlatformsOpen = !s.hiddenPlatformsOpen },
            onRandomGame = onRandomGame, onAndroidGames = onAndroidGames, onCollections = onCollections,
            onDiscover = onDiscover, onShortcuts = onShortcuts,
            onOpenNativePorts = { openInlineShelf(LibraryInlineShelf.NATIVE_PORTS) },
            onOpenPcSteam = { openInlineShelf(LibraryInlineShelf.PC_STEAM) },
        )
        val cardsData = LibraryCardsData(
            s.art, s.coverStyle, talk, voice, ui.message, status.partlyFailed, status.gridFailed, status.gridLoading,
            status.countsLoading, pageLoading, status.changesUnknown, changes.uncertain != null, filterActive,
            s.localOnly, localNav.localShown, localNav.lookupReady, localNav.section, s.words, ui.selecting,
            sel.selection, sel.composedSelections, query, matched, s.matchSort.titleOrder, orderedMatches, shownGames,
            genreSearch, lastCount, status.emptyLibraryCopy, s.favoritesOnly, s.hiddenOnly, status.activeOffer, s.view,
            narrow, gap, s.grid, s.numbers, previewPicture, s.proofCardRenders, ui.cardReturn?.gameKey, s.cardFocus,
            s.anchor, ui.anchorFocusKey, s.anchorCardFocus, ui.anchorSettled, s.searchFirst, ui.focusRestored,
            ui.proofSearchFocus?.gameKey, renderedAuthority, s.viewing, cardFooterHeights, s.hostView,
        )
        val cardsActions = rememberLibraryCardsActions(
            s, vm, sel, playWithController, shelfActions, renderedAuthority, liveAuthority, liveSelection, currentGames,
        )
        LibraryDeckBridge(
            deckBus = deckBus, s = s, vm = vm, ui = ui, meta = meta, playWithController = playWithController,
            renderedAuthority = renderedAuthority, query = query, matched = matched, shownGames = shownGames,
            viewCount = viewCount, inlineShelf = inlineShelf, activeInlineLabel = activeInlineLabel,
            activeInlineCount = activeInlineCount, onPickAndLeaveInline = onPickAndLeaveInline,
            onOpenInlineShelf = openInlineShelf, onSetWords = onSetWords, onPreparePool = onPreparePool,
            onRandomGame = onRandomGame, onCollections = onCollections, onDiscover = onDiscover,
            onAndroidGames = onAndroidGames,
        )
        LibraryBrowserViewportBody(
            theme = theme, s = s, vm = vm, ui = ui, meta = meta, sel = sel, shelfActions = shelfActions,
            voice = voice, talk = talk, localNav = localNav, order = order, orderedMatches = orderedMatches,
            lettersWithGames = lettersWithGames, query = query, queryOccurrence = queryOccurrence, matched = matched,
            shownGames = shownGames, status = status, renderedAuthority = renderedAuthority, narrow = narrow,
            gap = gap, chromeGap = chromeGap, keyboardShown = keyboardShown, offered = offered,
            onOfferedHeight = { offered = it }, platformTall = platformTall, onPlatformHeight = { platformTall = it },
            cardFooterHeights = cardFooterHeights, sidebarPinnedHeights = sidebarPinnedHeights,
            sidebarRowHeights = sidebarRowHeights, sidebarCountHeights = sidebarCountHeights,
            platformPanelData = platformPanelData, platformPanelActions = platformPanelActions,
            cardsData = cardsData, cardsActions = cardsActions, viewCount = viewCount, liveAuthority = liveAuthority,
            liveSelection = liveSelection, onSetWords = onSetWords, onPreparePool = onPreparePool,
            onPick = onPickAndLeaveInline,
            onStepLetter = onStepLetter, onEndSelecting = onEndSelecting, onRetry = onRetry,
            onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings, onOpenFolders = onOpenFolders,
            nativePortsSelected = inlineShelf.active != null,
            inlineShelfLabel = activeInlineLabel,
            inlineShelfCount = activeInlineCount,
            nativePortsContent = {
                when (inlineShelf.active) {
                    LibraryInlineShelf.NATIVE_PORTS ->
                        NativePortsInlinePane(theme, narrow, gap, s.words) { inlineShelf.nativePortsCount = it }
                    LibraryInlineShelf.PC_STEAM ->
                        PcSteamInlinePane(theme, narrow, gap, s.words) { inlineShelf.pcSteamCount = it }
                    null -> Unit
                }
            },
        )
        LibraryBrowserModalsRegion(
            theme = theme, s = s, vm = vm, ui = ui, meta = meta, changes = changes, sel = sel,
            playWithController = playWithController, shelfActions = shelfActions,
            renderedAuthority = renderedAuthority, liveAuthority = liveAuthority, currentGames = currentGames,
            collectionFence = collectionFence, narrow = narrow, platformPanelData = platformPanelData,
            platformPanelActions = platformPanelActions, onStartSelecting = onStartSelecting,
            onEndSelecting = onEndSelecting, onOwnChange = onOwnChange,
        )
    }
}

private enum class LibraryInlineShelf { NATIVE_PORTS, PC_STEAM }

@Composable
private fun LibraryDeckBridge(
    deckBus: ThorDeckBus?,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    playWithController: LibraryPlayWithController,
    renderedAuthority: PlayWithAuthority,
    query: LibraryQuery?,
    matched: List<LibraryGamePreview>?,
    shownGames: List<LibraryGamePreview>,
    viewCount: () -> Long?,
    inlineShelf: LibraryInlineShelfState,
    activeInlineLabel: String?,
    activeInlineCount: Long?,
    onPickAndLeaveInline: (PlatformLibraryView?) -> Unit,
    onOpenInlineShelf: (LibraryInlineShelf) -> Unit,
    onSetWords: (String) -> Unit,
    onPreparePool: () -> Unit,
    onRandomGame: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
) {
    PublishLibraryDeckState(
        deckBus = deckBus, resources = s.resources, platformsList = meta.platformsRead.last?.second.orEmpty(),
        platformsKnown = meta.platforms != null, choiceView = s.choiceView,
        activeCards = when {
            inlineShelf.active != null -> emptyList()
            query != null -> matched.orEmpty()
            else -> shownGames
        },
        focusedGameKey = if (inlineShelf.active != null) null else ui.focusedGameKey,
        deckViewName = activeInlineLabel ?: platformViewName(s.view),
        deckTotal = when {
            inlineShelf.active != null -> activeInlineCount
            query != null -> matched?.size?.toLong()
            else -> viewCount()
        },
        words = s.words, favoritesCount = meta.favorites,
        lettersMode = s.matchSort.lettersShown && inlineShelf.active == null,
        platformViewName = { platformViewName(it) },
        onOpenGame = { g ->
            if (s.playWithSlot.sheet == null && !vm.current.selecting) {
                s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                s.viewing = g.gameId.toString()
            }
        },
        onPlayGame = { g -> playWithController.play(g, renderedAuthority, PlayWithOrigin.OPTIONS, s.hostView) },
        onSelectAll = { onPickAndLeaveInline(null) },
        onSelectFavorites = {
            onPickAndLeaveInline(
                PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, s.choiceView.collection),
            )
        },
        onSelectPlatform = { pid ->
            onPickAndLeaveInline(
                PlatformLibraryView(
                    LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(pid), s.choiceView.collection,
                ),
            )
        },
        onClearSearch = { onSetWords(""); s.letter = null },
        onToggleLetters = {
            if (inlineShelf.active != null) return@PublishLibraryDeckState
            if (s.matchSort.lettersShown) {
                s.jumpOwner.pause(); s.matchSort.hideLetters(); s.letter = null
            } else {
                s.platformOwner.abandonOpening(); onPreparePool()
                if (query == null) onSetWords(""); s.matchSort.showLetters()
            }
        },
        onOpenRandom = onRandomGame, onOpenCollections = onCollections, onOpenDiscover = onDiscover,
        onOpenAndroidGames = onAndroidGames,
        onOpenShortcuts = { onOpenInlineShelf(LibraryInlineShelf.PC_STEAM) },
    )
}

private class LibraryInlineShelfState(
    initialActive: LibraryInlineShelf?,
    private val onActiveChanged: (String?) -> Unit,
) {
    private var activeState by mutableStateOf(initialActive)
    var active: LibraryInlineShelf?
        get() = activeState
        set(value) {
            activeState = value
            onActiveChanged(value?.name)
        }
    var nativePortsCount by mutableStateOf<Long?>(null)
    var pcSteamCount by mutableStateOf<Long?>(null)
}

@Composable
private fun rememberLibraryInlineShelfState(
    context: android.content.Context,
    reload: Int,
    backEnabled: Boolean,
): LibraryInlineShelfState {
    var savedActiveName by rememberSaveable { mutableStateOf<String?>(null) }
    val state = remember {
        val initial = savedActiveName?.let { name -> LibraryInlineShelf.entries.firstOrNull { it.name == name } }
        LibraryInlineShelfState(initial) { savedActiveName = it }
    }
    val store = remember(context) { NativePortsStore(context) }
    var pkgTick by remember { mutableIntStateOf(0) }
    ObservePackageChanges {
        pkgTick++
        AndroidGameList.refreshUnified(context.applicationContext)
    }
    LaunchedEffect(context, reload, pkgTick) {
        val (np, pc) = withContext(Dispatchers.IO) {
            NativePortsCatalog.listInstalledPorts(context, store).size.toLong() to
                PcSteamCatalog.listItems(context).size.toLong()
        }
        state.nativePortsCount = np
        state.pcSteamCount = pc
    }
    BackHandler(enabled = backEnabled && state.active != null) { state.active = null }
    return state
}

@Composable
private fun LibraryBrowserViewportBody(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    sel: LibrarySelectionSession,
    shelfActions: LibraryShelfActions,
    voice: TalkHold,
    talk: TalkState,
    localNav: LibraryLocalNavState,
    order: MatchOrder?,
    orderedMatches: LibraryOrderedMatches?,
    lettersWithGames: Set<String>?,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    matched: List<LibraryGamePreview>?,
    shownGames: List<LibraryGamePreview>,
    status: LibraryBrowserStatus,
    renderedAuthority: PlayWithAuthority,
    narrow: Boolean,
    gap: Dp,
    chromeGap: Dp,
    keyboardShown: Boolean,
    offered: Int,
    onOfferedHeight: (Int) -> Unit,
    platformTall: Int,
    onPlatformHeight: (Int) -> Unit,
    cardFooterHeights: HeaderUnits,
    sidebarPinnedHeights: HeaderUnits,
    sidebarRowHeights: HeaderUnits,
    sidebarCountHeights: HeaderUnits,
    platformPanelData: LibraryPlatformPanelData,
    platformPanelActions: LibraryPlatformPanelActions,
    cardsData: LibraryCardsData,
    cardsActions: LibraryCardsActions,
    viewCount: () -> Long?,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    onSetWords: (String) -> Unit,
    onPreparePool: () -> Unit,
    onPick: (PlatformLibraryView?) -> Unit,
    onStepLetter: (Int) -> Unit,
    onEndSelecting: () -> Unit,
    onRetry: () -> Unit,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenFolders: () -> Unit,
    nativePortsSelected: Boolean = false,
    inlineShelfLabel: String? = null,
    inlineShelfCount: Long? = null,
    nativePortsContent: (@Composable () -> Unit)? = null,
) {
    LibraryBrowserViewportShell(
        theme = theme, narrow = narrow, gap = gap, chromeGap = chromeGap, keyboardShown = keyboardShown,
        activeOffer = status.activeOffer, publishedEmptyLibrary = status.publishedEmptyLibrary,
        wordsBlank = s.words.isBlank(), lettersMode = s.matchSort.lettersShown && !nativePortsSelected,
        selecting = ui.selecting,
        picking = ui.picking, hasActiveBatchStrip = sel.run != null && !sel.batch.progressShown,
        offeredHeight = offered, platformTall = platformTall, cardFooterHeights = cardFooterHeights,
        sidebarPinnedHeights = sidebarPinnedHeights, sidebarRowHeights = sidebarRowHeights,
        sidebarCountHeights = sidebarCountHeights, anchor = s.anchor, anchorSettled = ui.anchorSettled,
        anchorFocusKey = ui.anchorFocusKey, anchorPrimary = s.anchorPrimary, pageInput = s.pageInput,
        anchorInput = s.anchorInput, hasPlayWith = { s.playWithSlot.sheet != null },
        onDismissProofPreview = { vm.setProofSearchPreview(null) },
        onVoiceDown = { s.platformOwner.abandonOpening(); s.jumpOwner.pause(); onPreparePool(); voice.down() },
        onVoiceUp = { voice.controller.release() }, onStepLetter = onStepLetter, onOpenFolders = onOpenFolders,
        onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings,
        platformPanelData = platformPanelData, platformPanelActions = platformPanelActions,
        cardsData = cardsData, cardsActions = cardsActions,
        nativePortsSelected = nativePortsSelected,
        nativePortsContent = nativePortsContent,
        topChrome = {
            LibraryTopChrome(
                theme = theme, chromeGap = chromeGap, lettersMode = s.matchSort.lettersShown && !nativePortsSelected,
                query = query,
                matchGroup = s.matchSort.chosenGroup, letter = s.letter, orderedMatches = orderedMatches,
                lettersWithGames = lettersWithGames, narrow = narrow, words = s.words, talk = talk, voice = voice,
                searchFirst = s.searchFirst, matchSorted = s.matchSort.titleOrder,
                matchedNotEmpty = !matched.isNullOrEmpty(), order = order, view = s.view, viewCount = viewCount(),
                numbers = s.numbers,
                inlineShelfLabel = inlineShelfLabel,
                inlineShelfCount = inlineShelfCount,
                onHideLetters = { s.jumpOwner.pause(); s.matchSort.hideLetters(); s.letter = null },
                onPickLetter = { key ->
                    if (query != null) { s.matchSort.choose(key); s.jumpOwner.jump(key, queryOccurrence) }
                    else { s.stopPlayWith(); s.letter = if (s.letter == key) null else key; onSetWords("") }
                },
                onFocusSearch = onPreparePool,
                onShowLetters = {
                    if (!nativePortsSelected) {
                        s.platformOwner.abandonOpening(); onPreparePool()
                        if (query == null) onSetWords(""); s.matchSort.showLetters()
                    }
                },
                onSubmitSearch = localNav.onSubmit,
                onEditWords = { onSetWords(it); if (it.isNotBlank()) s.letter = null },
                onRestoreRanking = { s.matchSort.ranking(); s.jumpOwner.pause() },
                onPlatformHeight = onPlatformHeight,
                onOpenPlatformPicker = {
                    if (!vm.current.picking) {
                        s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.openPicker()
                    }
                },
            )
        },
        footerChrome = {
            val selectionAllCount = when {
                s.localOnly -> null
                query != null -> matched?.size?.toLong()
                else -> viewCount()?.takeIf { meta.exclusions != null }
            }
            LibraryFooterChrome(
                theme = theme, offer = status.activeOffer, publishedEmptyLibrary = status.publishedEmptyLibrary,
                choiceView = s.choiceView, selecting = ui.selecting, selection = sel.selection,
                renderedAuthority = renderedAuthority, selectionAllCount = selectionAllCount, numbers = s.numbers,
                narrow = narrow, screenScraperReady = sel.screenScraperReady, run = sel.run,
                showProgress = sel.batch.progressShown, selectedFreeArt = sel.selectedFreeArt,
                selectedFreeArtLabel = sel.selectedFreeArtLabel, matchedCount = matched?.size,
                searching = s.searching, shownGamesCount = shownGames.size, viewTotal = viewCount(),
                inlineShelfCount = inlineShelfCount,
                keyboardShown = keyboardShown, liveSelection = liveSelection,
                canOpenFavoriteJobs = { at ->
                    at === renderedAuthority && vm.current.started && s.hostView.hasWindowFocus() &&
                        renderedAuthority.matches(liveAuthority()) && vm.current.favoriteOpening == null &&
                        vm.current.captureOpening == null
                },
                canEndSelecting = { at ->
                    val owner = sel.selection
                    val token = owner?.token ?: renderedAuthority
                    at === token && sel.currentSelection() === owner && vm.current.selecting && vm.current.started &&
                        s.hostView.hasWindowFocus() && renderedAuthority.matches(liveAuthority())
                },
                onOfferedHeight = onOfferedHeight, onOpenFolders = onOpenFolders, onOpenEmulators = onOpenEmulators,
                onOpenSettings = onOpenSettings, onPick = onPick, onRetry = onRetry,
                onShowBatchProgress = { sel.batch.started() }, onCapture = shelfActions::captureSelection,
                onOpenFavoriteJobs = {
                    sel.selection?.let { LibraryFavoriteWork.abandon(it) }
                    vm.setFavoriteOpening(FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId))
                },
                onOpenCaptureHistory = { owner ->
                    vm.setCaptureOpening(CaptureHistoryOpening(Any(), owner, renderedAuthority))
                },
                onEndSelecting = onEndSelecting,
            )
        },
    )
}

@Composable
private fun LibraryBrowserModalsRegion(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    changes: LibraryChangeWatch,
    sel: LibrarySelectionSession,
    playWithController: LibraryPlayWithController,
    shelfActions: LibraryShelfActions,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: () -> PlayWithAuthority,
    currentGames: List<LibraryGamePreview>,
    collectionFence: LibraryCollectionInputFence?,
    narrow: Boolean,
    platformPanelData: LibraryPlatformPanelData,
    platformPanelActions: LibraryPlatformPanelActions,
    onStartSelecting: (Any) -> Unit,
    onEndSelecting: () -> Unit,
    onOwnChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
) {
    LibraryPlayWithOverlaysHost(
        theme = theme, art = s.art, controller = playWithController, playWithSlot = s.playWithSlot,
        playWithForValue = s.playWithFor.value, lifecycle = s.lifecycle, started = ui.started,
        renderedAuthority = renderedAuthority, liveAuthority = liveAuthority, currentGames = currentGames,
        liveCurrentGames = { currentGames }, viewing = s.viewing, liveViewing = { s.viewing },
        detailsReturn = ui.detailsReturn, gameLaunchNotice = ui.gameLaunchNotice, options = ui.options,
        hiddenOnly = s.hiddenOnly, canStartSelecting = sel.selection != null && !ui.selecting,
        onCloseViewing = { vm.onCloseViewing(); s.viewing = null }, onFavorite = shelfActions::favorite,
        onDismissOptions = vm::dismissOptionsIfCurrent, onStartSelecting = onStartSelecting,
        onHideFromOptions = shelfActions::hideFromOptions,
        onCoreAccessMessage = { vm.setMessage(s.resources.getString(it)) },
    )
    s.platformMenu?.let { id ->
        LibraryPlatformMenuModal(
            theme = theme, context = s.context, resources = s.resources, scope = s.scope, numbers = s.numbers,
            id = id, reload = ui.reload, exclusions = meta.exclusions, excluded = meta.excludedState.value,
            choiceView = s.choiceView, liveChoice = s::liveChoice, collectionFence = collectionFence,
            platformsList = meta.platformsRead.last?.second.orEmpty(), arrangement = s.arrangement, batch = sel.batch,
            screenScraperReady = sel.screenScraperReady, shelf = s.shelf, changes = changes, onOwnChange = onOwnChange,
            onMessage = vm::setMessage, onTransientMessage = vm::showTransientMessage, onReload = vm::bumpReload,
            onRescanStarted = vm::setRescanWatch, onDismiss = { s.platformMenu = null },
        )
    }
    LibraryBatchModalsHost(
        theme = theme, context = s.context, resources = s.resources, numbers = s.numbers, batch = sel.batch,
        batchOffer = sel.batch.offered, capturedOffer = sel.batch.captured,
        screenScraperReady = sel.screenScraperReady, selectedFreeArtLabel = sel.selectedFreeArtLabel, run = sel.run,
        showProgress = sel.batch.progressShown,
        allowCaptured = { offeredItem ->
            sel.batch.captured === offeredItem && sel.currentSelection() === offeredItem.owner &&
                vm.current.selecting && vm.current.started && liveStarted(s.lifecycle) &&
                offeredItem.authority.matches(liveAuthority()) && s.playWithSlot.sheet == null &&
                vm.current.options == null && s.viewing == null && vm.current.captureOpening == null
        },
        onEndSelecting = onEndSelecting, onMessage = vm::setMessage,
    )
    LibrarySecondaryModalsHost(
        theme = theme, shelf = s.shelf, lifecycle = s.lifecycle, intro = ui.intro,
        onDismissIntro = { vm.setIntro(null) }, favoriteOpening = ui.favoriteOpening,
        captureOpening = ui.captureOpening,
        liveFavoriteAllowed = { opening ->
            vm.current.favoriteOpening === opening && s.playWithSlot.sheet == null && vm.current.options == null &&
                s.viewing == null && sel.batch.captured == null && vm.current.captureOpening == null
        },
        liveCaptureAllowed = { opening ->
            vm.current.captureOpening === opening && sel.currentSelection() === opening.owner &&
                vm.current.selecting && opening.authority.matches(liveAuthority()) &&
                vm.current.favoriteOpening == null && s.playWithSlot.sheet == null && vm.current.options == null &&
                s.viewing == null && sel.batch.captured == null
        },
        onCloseFavorite = vm::closeFavoriteIfCurrent, onCloseCapture = vm::closeCaptureIfCurrent,
        narrow = narrow, picking = ui.picking, pickerEpoch = ui.pickerEpoch,
        platformPanelData = platformPanelData, platformPanelActions = platformPanelActions,
        onDismissPicker = { vm.setPicking(false) },
    )
}

@Composable
private fun rememberLibraryCardsActions(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    sel: LibrarySelectionSession,
    playWithController: LibraryPlayWithController,
    shelfActions: LibraryShelfActions,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    currentGames: List<LibraryGamePreview>,
): LibraryCardsActions {
    val latestAuthority by rememberUpdatedState(liveAuthority)
    val latestSelection by rememberUpdatedState(liveSelection)
    return remember(
        s, vm, sel, playWithController, shelfActions, renderedAuthority, currentGames,
    ) {
        LibraryCardsActions(
            onCardFocus = { gameKey, isFocused, hasFocus ->
                s.anchor.cardFocus(gameKey, isFocused)
                if (isFocused) vm.setFocusedGameKey(gameKey)
                if (!hasFocus && vm.current.anchorSettled && vm.current.anchorFocusKey == gameKey &&
                    vm.current.proofSearchFocus?.gameKey != gameKey
                ) vm.setAnchorFocusKey(null)
            },
            onCardOptions = { game, selectionSnapshot ->
                val owner = sel.selection
                if (vm.current.selecting && owner != null && selectionSnapshot != null &&
                    owner.snapshot == selectionSnapshot && latestSelection(owner, renderedAuthority) &&
                    currentGames.any { it === game }
                ) {
                    owner.stop(); s.platformOwner.abandonOpening(); s.jumpOwner.pause()
                    s.viewing = game.gameId.toString()
                } else if (!vm.current.selecting && s.playWithSlot.sheet == null &&
                    renderedAuthority.matches(latestAuthority()) && currentGames.any { it === game }
                ) {
                    s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                    vm.setOptions(OptionsOpening(game, renderedAuthority))
                }
            },
            onCardOpen = { game, selectionSnapshot ->
                if (s.playWithSlot.sheet != null) Unit
                else if (vm.current.selecting) shelfActions.toggleSelection(game, renderedAuthority, selectionSnapshot)
                else {
                    s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                    s.viewing = game.gameId.toString()
                }
            },
            onPlay = { game -> playWithController.play(game, renderedAuthority, PlayWithOrigin.OPTIONS, s.hostView) },
            onFavorite = shelfActions::favorite,
        )
    }
}
