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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.appearance.LibraryThemeViewPrivacy
import com.goldenageretro.launcher.appearance.ThemeLibraryContent
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.apps.InstalledNativePort
import com.goldenageretro.launcher.apps.NativePortsCatalog
import com.goldenageretro.launcher.apps.NativePortsInlinePane
import com.goldenageretro.launcher.apps.NativePortsStore
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.setup.FirstRunAutoSetup
import com.goldenageretro.launcher.setup.GetMoreEmulatorsDialog
import com.goldenageretro.launcher.setup.PostScanArtPickerDialog
import com.goldenageretro.launcher.shortcuts.PcSteamCardItem
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.shortcuts.PcSteamCatalog
import com.goldenageretro.launcher.shortcuts.PcSteamInlinePane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.providers.GameProviderKind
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
    poolKey: LibrarySearchKey,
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
        onFinishRescan = vm::finishRescanIfCurrent,
        onClearTransient = vm::clearTransientIfCurrent,
    )
    LibraryPostScanCardOneFocusEffect(
        s = s, vm = vm, browseView = browseView, browseCurrent = browseCurrent,
        pageLoading = pageLoading, scanFinished = scanFinished, currentCards = currentCards,
    )
    LibraryCatalogPagingEffects(
        context = s.context, catalog = catalog, browseView = browseView, pages = s.pages, grid = s.grid,
        localOnly = s.localOnly, liveLocalOnly = s::liveLocalOnly, accept = accept,
        deferFirstPage = query is LibraryQuery.Loading && s.searchWords.hasTypedQuery &&
            browseView.exclusions != null && browseView.letter == null &&
            browseView.choice.localPlatformForPublication() != null,
    )
    LibraryPoolLifecycleEffect(s.pools, poolKey)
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
            s.pools.retire(s.searchKey(vm.current))
            vm.onGenreRefreshApplied()
        },
        pools = s.pools, warmKey = poolKey, canWarmSearch = canWarmSearch, livePoolKey = { s.searchKey(vm.current) },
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

/** The IME changes the available height every frame. Only the width breakpoint changes the Library's structure. */
@Composable
internal fun LibraryWidthClass(content: @Composable (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LibraryWidthContent(maxWidth < NARROW, content)
    }
}

/** Keep a skippable composition boundary while passing every height through to the actual viewport measurement. */
@Composable
private fun LibraryWidthContent(narrow: Boolean, content: @Composable (Boolean) -> Unit) {
    content(narrow)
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
    val ports = inlineShelf.filteredPorts(s.words)
    val pc = inlineShelf.filteredPc(s.words)
    val activeResults = when (inlineShelf.active) {
        LibraryInlineShelf.NATIVE_PORTS -> ports
        LibraryInlineShelf.PC_STEAM -> pc
        null -> null
    }
    val activeInlineCount = activeResults?.shown?.toLong()
    LibraryWidthClass { narrow ->
        val railCollapsed = !narrow && LibraryRailPrefs.isCollapsed(s.context)
        val collapsedRailLabel = activeInlineLabel ?: platformViewName(s.view)
        val cardFooterHeights = remember { HeaderUnits() }
        val sidebarPinnedHeights = remember { HeaderUnits() }
        val sidebarRowHeights = remember { HeaderUnits() }
        val sidebarCountHeights = remember { HeaderUnits() }
        var offered by remember { mutableIntStateOf(0) }
        var platformTall by remember { mutableIntStateOf(0) }
        val platformPanelData = LibraryPlatformPanelData(
            s.view, s.choiceView, ordinary, meta.favorites, meta.hiddenCount, meta.unifiedAll,
            meta.platformsRead.last?.second, meta.platformsRead is LibraryRead.Unavailable, meta.platforms != null,
            meta.providerRows, s.arrangement, s.hiddenPlatformsOpen,
            if (activeResults != null) activeResults.matched else matched?.size,
            if (activeResults != null) activeResults.shown == null else s.searching,
            activeResults?.shown ?: shownGames.size, if (activeResults != null) activeInlineCount else viewCount(),
            s.numbers, sidebarPinnedHeights, sidebarRowHeights, sidebarCountHeights, ui.pickerEpoch,
            { vm.current.picking }, { vm.current.pickerEpoch }, { vm.current.started }, s.lifecycle,
            nativePortsSelected = inlineShelf.active == LibraryInlineShelf.NATIVE_PORTS,
            nativePortsCount = ports.total?.toLong(),
            pcSteamSelected = inlineShelf.active == LibraryInlineShelf.PC_STEAM,
            pcSteamCount = pc.total?.toLong(),
        )
        val platformPanelActions = buildLibraryPlatformPanelActions(
            s = s, vm = vm, ui = ui, meta = meta, sel = sel, changes = changes, ordinary = ordinary,
            narrow = narrow, collectionFence = collectionFence, renderedAuthority = renderedAuthority,
            liveAuthority = liveAuthority, onPickAndLeaveInline = onPickAndLeaveInline,
            openInlineShelf = openInlineShelf, onRandomGame = onRandomGame, onAndroidGames = onAndroidGames,
            onCollections = onCollections, onDiscover = onDiscover, onShortcuts = onShortcuts,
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
            railCollapsed = railCollapsed,
        )
        val cardsActions = rememberLibraryCardsActions(
            s, vm, sel, playWithController, shelfActions, renderedAuthority, liveAuthority, liveSelection, inlineShelf,
        )
        LibraryDeckBridge(
            deckBus = deckBus, s = s, vm = vm, ui = ui, meta = meta, playWithController = playWithController,
            renderedAuthority = renderedAuthority, liveAuthority = liveAuthority, cards = cardsData, sel = sel,
            viewCount = viewCount, inlineShelf = inlineShelf, activeInlineLabel = activeInlineLabel,
            activeInlineCount = activeInlineCount,
            nativePortsCount = ports.total?.toLong(),
            pcSteamCount = pc.total?.toLong(),
            onPickAndLeaveInline = onPickAndLeaveInline,
            onOpenInlineShelf = openInlineShelf, onSetWords = onSetWords, onPreparePool = onPreparePool,
            onRandomGame = onRandomGame, onCollections = onCollections, onDiscover = onDiscover,
            onAndroidGames = onAndroidGames,
        )
        LibraryBrowserViewportBody(
            theme = theme, s = s, vm = vm, ui = ui, meta = meta, sel = sel, shelfActions = shelfActions,
            voice = voice, talk = talk, localNav = localNav, order = order, orderedMatches = orderedMatches,
            lettersWithGames = lettersWithGames, query = query, queryOccurrence = queryOccurrence, matched = matched,
            status = status.forShelf(activeResults), renderedAuthority = renderedAuthority,
            narrow = narrow,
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
            railCollapsed = railCollapsed,
            collapsedRailLabel = collapsedRailLabel,
            onExpandRail = { LibraryRailPrefs.setCollapsed(s.context, false) },
            nativePortsContent = {
                when (inlineShelf.active) {
                    LibraryInlineShelf.NATIVE_PORTS -> NativePortsInlinePane(
                        theme, narrow, gap, ports, railCollapsed = railCollapsed,
                    ) { inlineShelf.portsTick++ }
                    LibraryInlineShelf.PC_STEAM -> PcSteamInlinePane(
                        theme, narrow, gap, pc, railCollapsed = railCollapsed,
                    ) { inlineShelf.pcTick++ }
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
private fun buildLibraryPlatformPanelActions(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    sel: LibrarySelectionSession,
    changes: LibraryChangeWatch,
    ordinary: Boolean,
    narrow: Boolean,
    collectionFence: LibraryCollectionInputFence?,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: () -> PlayWithAuthority,
    onPickAndLeaveInline: (PlatformLibraryView?) -> Unit,
    openInlineShelf: (LibraryInlineShelf) -> Unit,
    onRandomGame: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onShortcuts: (() -> Unit)?,
): LibraryPlatformPanelActions = LibraryPlatformPanelActions(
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
    onDeviceSetup = androidSetupLink(s, vm, ui, meta, changes, ordinary),
    onCollapseRail = if (!narrow) {
        { LibraryRailPrefs.setCollapsed(s.context, true) }
    } else null,
)

private fun LibraryBrowserUiState.blocksLibraryDeck(narrow: Boolean) =
    !started || (narrow && picking) || options != null || intro != null ||
        favoriteOpening != null || captureOpening != null

/** Only suspend the resting deck. Shell navigation would also dismiss the game dossier. */
@Composable
internal fun BindLibraryDeckDialogs(
    deckBus: ThorDeckBus,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    narrow: Boolean,
    localDialog: () -> Boolean,
) {
    // The collected snapshot drives redraws. The live state rejects taps queued before that redraw.
    val drawnDialog by rememberUpdatedState(ui.blocksLibraryDeck(narrow))
    val compact by rememberUpdatedState(narrow)
    val ownsInput by rememberUpdatedState(localDialog)
    DisposableEffect(deckBus, vm) {
        val blocked = { drawnDialog || vm.current.blocksLibraryDeck(compact) || ownsInput() }
        deckBus.libraryDialog = blocked
        onDispose {
            if (deckBus.libraryDialog === blocked) {
                deckBus.libraryDialog = null
                deckBus.library = null
            }
        }
    }
}

@Composable
private fun LibraryDeckBridge(
    deckBus: ThorDeckBus?,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    playWithController: LibraryPlayWithController,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: () -> PlayWithAuthority,
    cards: LibraryCardsData,
    sel: LibrarySelectionSession,
    viewCount: () -> Long?,
    inlineShelf: LibraryInlineShelfState,
    activeInlineLabel: String?,
    activeInlineCount: Long?,
    nativePortsCount: Long?,
    pcSteamCount: Long?,
    onPickAndLeaveInline: (PlatformLibraryView?) -> Unit,
    onOpenInlineShelf: (LibraryInlineShelf) -> Unit,
    onSetWords: (String) -> Unit,
    onPreparePool: () -> Unit,
    onRandomGame: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
) {
    if (deckBus == null) return
    val games = cards.displayedGames()
    val batch = sel.batch
    val progress = sel.run != null
    val scraperReady = sel.screenScraperReady
    BindLibraryDeckDialogs(deckBus, vm, ui, cards.narrow) {
        // A restored ID without a matching card has no dossier. Hidden platforms expand inline.
        val details = s.viewing
        s.playWithSlot.sheet != null || s.playWithSlot.coreAccess != null ||
            playWithController.pendingPreLaunch != null || s.platformMenu != null ||
            (details != null && games.any { it.gameId.toString() == details }) ||
            (batch.offered != null && scraperReady) ||
            batch.captured?.let { it.freeArt || scraperReady } == true ||
            (batch.progressShown && progress)
    }
    val androidKey = LibraryPages.providerKey(GameProviderKind.ANDROID)
    val androidView = PlatformLibraryView(
        LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(androidKey), s.choiceView.collection,
    )
    val androidCount = meta.providerRows.firstOrNull { it.first == androidKey }?.second?.takeIf { it > 0L }
    val hasAndroidCards = androidCount != null
    val query = cards.query
    // A filter tap can retire the displayed game before the next layout and deck publication.
    val displayedLetter = s.letter
    fun canActivate() = inlineShelf.active == null && !vm.current.selecting &&
        s.letter == displayedLetter && s.matchSort.titleOrder == cards.matchSorted &&
        renderedAuthority.matches(liveAuthority())
    val arrangedDeckPlatforms = remember(meta.platformsRead.last, s.arrangement) {
        PlatformArrangement.arrange(meta.platformsRead.last?.second.orEmpty(), { it.platformId }, s.arrangement).shown
    }
    PublishLibraryDeckState(
        deckBus = deckBus, resources = s.resources, platformsList = arrangedDeckPlatforms,
        platformsKnown = meta.platforms != null, choiceView = s.choiceView,
        activeCards = if (!ui.started || inlineShelf.active != null || cards.localOnly || cards.talk.asking() ||
            cards.previewPicture != null) emptyList() else games,
        grid = s.grid, selecting = ui.selecting,
        cardsLead = if (query != null && cards.localShown) cards.section.entries.size + 1 else 0,
        focusAnchor = s.anchor,
        deckViewName = activeInlineLabel ?: platformViewName(s.view),
        selectedView = when {
            inlineShelf.active == LibraryInlineShelf.NATIVE_PORTS -> DeckLibraryView.NATIVE_PORTS
            inlineShelf.active == LibraryInlineShelf.PC_STEAM -> DeckLibraryView.PC_STEAM
            s.view == null -> DeckLibraryView.ALL
            s.choiceView == androidView -> DeckLibraryView.ANDROID
            s.favoritesOnly -> DeckLibraryView.FAVORITES
            else -> DeckLibraryView.OTHER
        },
        libraryCount = meta.unifiedAll,
        searchStatus = if (inlineShelf.active == null) deckSearchStatus(query) else null,
        deckTotal = when {
            inlineShelf.active != null -> activeInlineCount
            query != null -> cards.matched?.size?.toLong()
            else -> viewCount()
        },
        words = s.words, favoritesCount = meta.favorites,
        androidCount = androidCount,
        nativePortsCount = nativePortsCount?.takeIf { it > 0L },
        pcSteamCount = pcSteamCount?.takeIf { it > 0L },
        lettersMode = s.matchSort.lettersShown && inlineShelf.active == null,
        platformViewName = { platformViewName(it) },
        onOpenGame = { g ->
            if (s.playWithSlot.sheet == null && canActivate()) {
                s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                s.viewing = g.gameId.toString()
            }
        },
        onPlayGame = { g ->
            if (canActivate()) playWithController.play(g, renderedAuthority, PlayWithOrigin.OPTIONS, s.hostView)
        },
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
        onOpenAndroidGames = if (hasAndroidCards) { { onPickAndLeaveInline(androidView) } } else onAndroidGames,
        onOpenNativePorts = { onOpenInlineShelf(LibraryInlineShelf.NATIVE_PORTS) },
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
    var portsTick by mutableIntStateOf(0)
    var pcTick by mutableIntStateOf(0)
    var nativePorts by mutableStateOf(InlineShelfResult<InstalledNativePort>())
    var pcSteam by mutableStateOf(InlineShelfResult<PcSteamCardItem>())

    @Composable
    fun filteredPorts(words: String) = remember(nativePorts, active, words) {
        if (active != LibraryInlineShelf.NATIVE_PORTS) nativePorts else nativePorts.search(words) { port, term ->
            port.label.contains(term, ignoreCase = true) || port.packageName.contains(term, ignoreCase = true)
        }
    }

    @Composable
    fun filteredPc(words: String) = remember(pcSteam, active, words) {
        if (active != LibraryInlineShelf.PC_STEAM) pcSteam else pcSteam.search(words) { item, term ->
            item.title.contains(term, ignoreCase = true) || item.subtitle.contains(term, ignoreCase = true)
        }
    }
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
    ObservePackageChanges { packageChanged ->
        pkgTick++
        AndroidGameList.refreshUnified(
            context.applicationContext, discover = packageChanged, checkCurrent = !packageChanged,
        )
    }
    LaunchedEffect(context, reload, pkgTick, state.portsTick) {
        state.nativePorts = withContext(Dispatchers.IO) {
            InlineShelfResult.read { NativePortsCatalog.listInstalledPorts(context, store) }
        }
    }
    LaunchedEffect(context, reload, pkgTick, state.pcTick) {
        state.pcSteam = withContext(Dispatchers.IO) {
            InlineShelfResult.read { PcSteamCatalog.listItems(context) }
        }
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
    railCollapsed: Boolean = false,
    collapsedRailLabel: String = "",
    onExpandRail: (() -> Unit)? = null,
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
        railCollapsed = railCollapsed,
        collapsedRailLabel = collapsedRailLabel,
        onExpandRail = onExpandRail,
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
                onSubmitSearch = { if (!nativePortsSelected) localNav.onSubmit() },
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
                selectedFreeArtLabel = sel.selectedFreeArtLabel, matchedCount = platformPanelData.matchedCount,
                searching = platformPanelData.searching, shownGamesCount = platformPanelData.shownGamesCount,
                viewTotal = platformPanelData.viewTotal, inlineShelfActive = nativePortsSelected,
                railCollapsed = railCollapsed, collapsedRailLabel = collapsedRailLabel,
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
                onOfferedHeight = onOfferedHeight, onOpenFolders = onOpenFolders, onPick = onPick, onRetry = onRetry,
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
    val openNativePortsPresent = (platformPanelActions.onOpenNativePorts ?: LocalOpenNativePorts.current) != null
    s.platformMenu?.let { id ->
        LibraryPlatformMenuModal(
            theme = theme, context = s.context, resources = s.resources, scope = s.scope, numbers = s.numbers,
            id = id, reload = ui.reload, exclusions = meta.exclusions, excluded = meta.excludedState.value,
            choiceView = s.choiceView, liveChoice = s::liveChoice, collectionFence = collectionFence,
            platformsList = meta.platformsRead.last?.second.orEmpty(), arrangement = s.arrangement,
            shownSidebarKeys = sidebarShownArrangeKeys(platformPanelData, platformPanelActions, openNativePortsPresent),
            batch = sel.batch,
            screenScraperReady = sel.screenScraperReady, shelf = s.shelf, changes = changes, onOwnChange = onOwnChange,
            onMessage = vm::setMessage, onTransientMessage = vm::showTransientMessage, onReload = vm::bumpReload,
            onRescanStarted = vm::startRescanWatch, onDismiss = { s.platformMenu = null },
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
    val pendingEmulatorOffer by FirstRunAutoSetup.pendingEmulatorOffer.collectAsState()
    pendingEmulatorOffer?.let { platforms ->
        var pkgTick by remember { mutableIntStateOf(0) }
        var installedCatalog by remember { mutableStateOf<Set<String>>(emptySet()) }
        ObservePackageChanges { pkgTick++ }
        LaunchedEffect(pkgTick, platforms) {
            installedCatalog = withContext(Dispatchers.IO) {
                EmulatorUpdateCatalog.ENTRIES.filter { entry ->
                    try {
                        s.context.packageManager.getPackageInfo(entry.packageName, 0)
                        true
                    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                        false
                    }
                }.mapTo(LinkedHashSet()) { it.packageName }
            }
        }
        GetMoreEmulatorsDialog(
            theme = theme,
            installedPackages = installedCatalog,
            onInstalledChanged = { pkgTick++ },
            onDismiss = FirstRunAutoSetup::dismissEmulatorOffer,
            scannedPlatforms = platforms,
        )
    }
    val pendingArtOffer by FirstRunAutoSetup.pendingArtOffer.collectAsState()
    if (pendingEmulatorOffer == null) {
        pendingArtOffer?.let { offer ->
            PostScanArtPickerDialog(
                theme = theme,
                offer = offer,
                onDownload = { selectedPlatforms, chosenCap ->
                    FirstRunAutoSetup.startSelectedArt(s.context, selectedPlatforms, chosenCap)
                },
                onSkip = FirstRunAutoSetup::dismissArtOffer,
            )
        }
    }
}

/** Back can retire a draft before the next frame removes its press handler. A loading draft also has a token. */
internal fun acceptsLibraryCardAction(
    renderedToken: Any?,
    selecting: Boolean,
    currentToken: Any?,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: PlayWithAuthority,
): Boolean = if (selecting) {
    renderedToken != null && renderedToken === currentToken && renderedAuthority.matches(liveAuthority)
} else {
    renderedToken == null && renderedAuthority.matches(liveAuthority)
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
    inlineShelf: LibraryInlineShelfState,
): LibraryCardsActions {
    val latestAuthority by rememberUpdatedState(liveAuthority)
    val latestSelection by rememberUpdatedState(liveSelection)
    val letter = s.letter
    return remember(
        s, vm, sel, playWithController, shelfActions, renderedAuthority, inlineShelf, letter,
    ) {
        fun admits(game: LibraryGamePreview, token: Any?): Boolean {
            if (inlineShelf.active != null || s.letter != letter || s.playWithSlot.dialogOpen ||
                s.playWithSlot.coreAccess != null
            ) return false
            val selecting = vm.current.selecting
            val currentToken = if (selecting) sel.currentSelection()?.token else null
            return acceptsLibraryCardAction(token, selecting, currentToken, renderedAuthority, latestAuthority()) &&
                shelfActions.host.currentGames().any { it === game }
        }
        LibraryCardsActions(
            onCardFocus = { gameKey, isFocused, hasFocus ->
                s.anchor.cardFocus(gameKey, isFocused, hasFocus)
                if (!hasFocus && vm.current.anchorSettled && vm.current.anchorFocusKey == gameKey &&
                    vm.current.proofSearchFocus?.gameKey != gameKey
                ) vm.setAnchorFocusKey(null)
            },
            onCardOptions = options@{ game, token, selectionSnapshot ->
                if (!admits(game, token)) return@options
                val owner = sel.selection
                if (token != null && owner != null && selectionSnapshot != null &&
                    owner.snapshot == selectionSnapshot && latestSelection(owner, renderedAuthority)
                ) {
                    owner.stop(); s.platformOwner.abandonOpening(); s.jumpOwner.pause()
                    s.viewing = game.gameId.toString()
                } else if (token == null) {
                    s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                    vm.setOptions(OptionsOpening(game, renderedAuthority))
                }
            },
            onCardOpen = open@{ game, token, selectionSnapshot ->
                if (!admits(game, token)) return@open
                if (token != null) shelfActions.toggleSelection(game, renderedAuthority, selectionSnapshot)
                else {
                    s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.onOpenGameCard()
                    s.viewing = game.gameId.toString()
                }
            },
            onPlay = { game -> playWithController.play(game, renderedAuthority, PlayWithOrigin.OPTIONS, s.hostView) },
            onFavorite = { game -> if (admits(game, null)) shelfActions.favorite(game) },
        )
    }
}

/**
 * INV-ONB-09 / INV-ONB-12: Waits until the grid has actually reloaded newly published ROMs
 * (preventing R8 production builds from stamping the reset while only pre-scan Android apps are loaded),
 * then scrolls to Card #1 and transfers focus off top chrome onto Card #1.
 */
@Composable
private fun LibraryPostScanCardOneFocusEffect(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    browseView: BrowseView,
    browseCurrent: Boolean,
    pageLoading: Boolean,
    scanFinished: ScanSession.Finished?,
    currentCards: () -> List<LibraryGamePreview>,
) {
    var lastResetScanSeq by rememberSaveable { mutableStateOf<Long?>(null) }
    val pendingEmulatorOffer by FirstRunAutoSetup.pendingEmulatorOffer.collectAsState()
    val pendingArtOffer by FirstRunAutoSetup.pendingArtOffer.collectAsState()
    val noSetupModalOpen = pendingEmulatorOffer == null && pendingArtOffer == null
    val cardsSnapshot = currentCards()
    val publishedBrowseCount = s.pages.countFor(browseView)
    val firstKey = cardsSnapshot.firstOrNull()?.gameId?.toString()
    val hasNonAndroidCard = cardsSnapshot.any { it.platformId != ANDROID_PLATFORM_ID }
    val readyForPostScanReset = browseCurrent && s.choiceView == ALL_VIEW && !s.searching &&
        noSetupModalOpen &&
        isGridReadyForPostScanReset(
            finished = scanFinished,
            lastHandledSequence = lastResetScanSeq,
            loadedCardsCount = cardsSnapshot.size,
            publishedBrowseCount = publishedBrowseCount,
            pageLoading = pageLoading,
            hasNonAndroidCard = hasNonAndroidCard,
        )
    // Key on the inputs rather than readyForPostScanReset so stamping lastResetScanSeq does not
    // cancel the coroutine mid-frame before focusIfPossible(s.anchorCardFocus) executes (INV-ONB-12).
    LaunchedEffect(
        scanFinished?.sequence,
        browseCurrent,
        pageLoading,
        cardsSnapshot.size,
        publishedBrowseCount,
        firstKey,
        noSetupModalOpen,
    ) {
        val finished = scanFinished
        if (readyForPostScanReset && firstKey != null) {
            lastResetScanSeq = finished?.sequence
            s.grid.scrollToItem(0)
            vm.setAnchorFocusKey(firstKey)
            withTimeoutOrNull(2_000L) {
                snapshotFlow {
                    isFirstCardPlacedForFocus(
                        s.grid.layoutInfo.visibleItemsInfo.map { it.key }.toSet(),
                        firstKey,
                    )
                }.first { it }
                withFrameNanos { }
                withFrameNanos { }
                if (s.grid.firstVisibleItemIndex != 0) s.grid.scrollToItem(0)
                if (s.windowInfo.isWindowFocused && s.hostView.hasWindowFocus() &&
                    !screenReaderNavigating(s.hostView.context)
                ) {
                    focusIfPossible(s.anchorCardFocus)
                }
            }
        }
    }
}

/**
 * INV-ONB-09: After a full library scan publishes games, reset grid scroll and focus back to Card #1
 * so the user is never stranded mid-list (e.g., card #35) or trapped on the Search bar.
 */
internal fun shouldResetGridToFirstGameAfterScan(
    finished: ScanSession.Finished?,
    lastHandledSequence: Long?,
): Boolean = finished != null &&
    finished.sequence != lastHandledSequence &&
    finished.platformId == null &&
    finished.status is LibraryScanStatus.Published &&
    finished.status.gameCount > 0L

/** INV-ONB-12: True once Card #1 is present in the grid's laid-out items and ready to take focus. */
internal fun isFirstCardPlacedForFocus(visibleKeys: Set<Any>, firstKey: String): Boolean =
    firstKey.isNotEmpty() && firstKey in visibleKeys

/**
 * INV-ONB-12: Guards post-scan Card #1 reset against R8 timing races where [ScanSession.Finished] arrives
 * before [LibraryPages] finishes reloading the newly published ROMs into the grid.
 */
internal fun isGridReadyForPostScanReset(
    finished: ScanSession.Finished?,
    lastHandledSequence: Long?,
    loadedCardsCount: Int,
    publishedBrowseCount: Long?,
    pageLoading: Boolean,
    hasNonAndroidCard: Boolean,
): Boolean {
    if (!shouldResetGridToFirstGameAfterScan(finished, lastHandledSequence)) return false
    if (pageLoading || loadedCardsCount <= 0) return false
    val publishedGames = (finished?.status as? LibraryScanStatus.Published)?.gameCount ?: return false
    val effectiveCount = publishedBrowseCount ?: loadedCardsCount.toLong()
    return effectiveCount >= publishedGames && hasNonAndroidCard
}

private const val ANDROID_PLATFORM_ID = "android"
