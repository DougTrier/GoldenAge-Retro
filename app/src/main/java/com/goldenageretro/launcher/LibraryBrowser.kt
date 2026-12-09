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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.flow.first

/** The return surface recorded with a launch from the browser (IMPLEMENTATION-BASELINE-55). */
internal const val RETURN_LIBRARY = "library"

/** The card grid's test tag. */
internal const val BROWSER_GRID = "browser-grid"

/**
 * The game browser orchestrator (IMPLEMENTATION-BASELINE-55): coordinates [LibraryBrowserViewModel] state,
 * [LibraryBrowserSession] collaborators, search/paging queries, and delegates side effects
 * ([LibraryBrowserEffectsHost]), viewport/chrome ([LibraryBrowserViewportAndModals]), and modals to focused regions.
 */
@Composable
internal fun LibraryBrowser(
    theme: Theme,
    onRandomGame: (() -> Unit)? = null,
    onAndroidGames: (() -> Unit)? = null,
    onCollections: (() -> Unit)? = null,
    onDiscover: (() -> Unit)? = null,
    onShortcuts: (() -> Unit)? = null,
    restore: LocalReturn? = null,
    landing: PlatformLibraryRequest? = null,
    onLandingTaken: (PlatformLibraryRequest) -> Unit = {},
    onRestoreTaken: (LocalReturn) -> Unit = {},
    collectionProbe: ((LibraryCollectionBrowserProbe) -> Unit)? = null,
    talkHooks: TalkHooks? = null,
    onOpenEmulators: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenFolders: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val anchor = rememberSaveable(saver = LibraryGridAnchor.Saver) { LibraryGridAnchor() }
    val anchorRestore = remember { if (anchor.key != null) Any() else null }
    val vm = rememberScreenViewModel(
        modelClass = LibraryBrowserViewModel::class.java,
        factory = {
            LibraryBrowserViewModel.factory(
                initialStarted = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                initialAnchorSettled = anchorRestore == null,
            )
        },
        attachKey = anchorRestore,
        onAttach = {
            it.syncEntryIfNeeded(
                started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                hasAnchorRestore = anchorRestore != null,
            )
        },
        resetOnExit = LibraryBrowserViewModel::resetForExit,
    )
    val ui by vm.state.collectAsState()
    val s = rememberLibraryBrowserSession(
        restore = restore, reload = ui.reload, lifecycle = lifecycle, anchor = anchor, anchorRestore = anchorRestore,
    )
    DisposableEffect(s.lifecycle, s.jumpOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                vm.setStarted(false); s.jumpOwner.stop(); s.stopPlayWith(keepCoreAccess = true)
            }
            if (event == Lifecycle.Event.ON_START) vm.setStarted(true)
        }
        s.lifecycle.addObserver(observer)
        onDispose { s.lifecycle.removeObserver(observer); s.jumpOwner.stop(); s.stopPlayWith() }
    }
    val selectedCollection = s.choiceView.collection
    val ordinary = selectedCollection == null
    val collectionFence = remember(s.choiceView) { selectedCollection?.let { LibraryCollectionInputFence(it) } }
    val meta = rememberLibraryMetadataSnapshot(
        context = s.context, shelf = s.shelf, localOnly = s.localOnly, reload = ui.reload,
        favoriteChanges = ui.favoriteChanges, selectedCollection = selectedCollection, ordinary = ordinary,
        collectionFence = collectionFence, started = ui.started, liveResourceOnly = s::liveResourceOnly,
    )
    val liveMeta by rememberUpdatedState(meta)
    val catalog = remember(s.choiceView, s.letter, ui.reload, ui.selectionRead) {
        mutableStateOf<LibraryPageSession?>(null)
    }
    val browseView = remember(s.choiceView, s.letter, ui.reload, meta.exclusions, ui.selectionRead) {
        BrowseView(s.letter, ui.reload, meta.exclusions, s.choiceView)
    }
    var retireSelectedInputs: (() -> Unit)? = null
    fun poolKey(at: PlatformLibraryView, load: Int = vm.current.reload, genres: Int = vm.current.genreReload) =
        Triple(at, Triple(load, vm.current.selectionRead, s.art.searchRevision), genres)
    fun poolRead(at: PlatformLibraryView, operation: String = "selection", request: Long = 0L) =
        createLibraryPoolReader(s.context, at, operation, request)
    val queryContext = LibraryQueryContext(
        if (LocalSearchScope.GAMES.games) s.words.trim() else "",
        s.choiceView.filter?.platformId, ui.reload, ui.genreReload,
    )
    val queryOccurrence = remember(
        queryContext, meta.exclusions, s.choiceView, ui.selectionRead, s.art.searchRevision,
    ) {
        QueryOccurrence(queryContext)
    }
    val searched = rememberLibrarySearchedQuery(
        context = s.context, queryOccurrence = queryOccurrence, words = s.words, searchWords = s.searchWords,
        exclusions = meta.exclusions, choiceView = s.choiceView, ordinary = ordinary,
        liveHiddenRead = { liveMeta.liveHiddenRead() }, pages = s.pages, pools = s.pools, poolKey = ::poolKey,
        poolRead = ::poolRead, filterTurn = { vm.current.filterTurn }, collectionFence = collectionFence,
        onCollectionRefused = { checkNotNull(retireSelectedInputs).invoke() }, genreRetryGuard = s.genreRetryGuard,
        onPreparedGenreAuthority = vm::setPreparedGenreAuthority, onGenreRetryPending = vm::markGenreRetryPending,
    )
    val query = currentQuery(queryOccurrence, meta.exclusionsFailed, searched)
    LaunchedEffect(queryOccurrence, query?.javaClass) {
        SearchStabilityTrace.record {
            "ui request=${queryOccurrence.traceId} state=${query?.javaClass?.simpleName} " +
                "earlier_ready=${searched is LibraryQuery.Ready}"
        }
    }
    val matched = (query as? LibraryQuery.Ready)?.games
    val genreSearch = (query as? LibraryQuery.Ready)?.takeIf { it.parsed?.genreIds?.isNotEmpty() == true }
    val lastCount = rememberLibraryGenreCoverageCount(
        context = s.context, genreSearch = genreSearch, started = ui.started, choiceView = s.choiceView,
        reload = ui.reload, genreReload = ui.genreReload, selectionRead = ui.selectionRead,
        artRevision = s.art.searchRevision, pools = s.pools, poolKey = { poolKey(it) }, poolRead = ::poolRead,
        filterTurn = { vm.current.filterTurn }, liveChoice = s::liveChoice,
    )
    val companionDisplay = LocalCompanionSurface.current?.display
    val voice = rememberTalkHold(
        permittedCheck = talkHooks?.permitted, recognizerCheck = talkHooks?.recognizer,
        inputCheck = talkHooks?.input, effects = talkHooks?.effects,
        beforePress = {
            s.platformOwner.abandonOpening(); s.jumpOwner.pause()
            if (companionDisplay == null) s.viewing = null
        },
        enabled = { s.playWithSlot.sheet == null },
    ) { heard ->
        if (s.playWithSlot.sheet != null) return@rememberTalkHold
        s.platformOwner.retire(); s.jumpOwner.pause(); vm.onVoiceHeard()
        s.viewing = null; s.searchWords.hear(heard); s.letter = null
    }
    LaunchedEffect(voice.controller) { talkHooks?.onController?.invoke(voice.controller) }
    val primaryLocaleTag = LocalLocale.current.platformLocale.toLanguageTag()
    val sel = rememberLibrarySelectionSession(
        shelf = s.shelf, scope = s.scope, resources = s.resources, lifecycle = s.lifecycle, hostView = s.hostView,
        started = ui.started, choiceView = s.choiceView, primaryLocaleTag = primaryLocaleTag, query = query,
        matchSort = s.matchSort, matchSorted = s.matchSort.titleOrder, localOnly = s.localOnly,
        selecting = ui.selecting, platformMenu = s.platformMenu, onReopenPlatformMenu = { s.platformMenu = it },
        onSelectionStoppedMessage = vm::setMessage,
    )
    LibraryBrowserCoordinator(
        theme = theme, s = s, vm = vm, ui = ui, meta = meta, liveMeta = { liveMeta }, catalog = catalog,
        browseView = browseView, collectionFence = collectionFence, ordinary = ordinary, query = query,
        queryOccurrence = queryOccurrence, matched = matched, genreSearch = genreSearch, lastCount = lastCount,
        primaryLocaleTag = primaryLocaleTag, voice = voice, sel = sel, poolKey = ::poolKey, poolRead = ::poolRead,
        onBindRetireSelectedInputs = { retireSelectedInputs = it }, restore = restore, landing = landing,
        onLandingTaken = onLandingTaken, onRestoreTaken = onRestoreTaken, collectionProbe = collectionProbe,
        onRandomGame = onRandomGame, onAndroidGames = onAndroidGames, onCollections = onCollections,
        onDiscover = onDiscover, onShortcuts = onShortcuts, onOpenEmulators = onOpenEmulators,
        onOpenSettings = onOpenSettings, onOpenFolders = onOpenFolders,
    )
}

@Composable
private fun LibraryBrowserCoordinator(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    liveMeta: () -> LibraryMetadataSnapshot,
    catalog: MutableState<LibraryPageSession?>,
    browseView: BrowseView,
    collectionFence: LibraryCollectionInputFence?,
    ordinary: Boolean,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    matched: List<LibraryGamePreview>?,
    genreSearch: LibraryQuery.Ready?,
    lastCount: Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?,
    primaryLocaleTag: String,
    voice: TalkHold,
    sel: LibrarySelectionSession,
    poolKey: (PlatformLibraryView, Int, Int) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    onBindRetireSelectedInputs: (() -> Unit) -> Unit,
    restore: LocalReturn?,
    landing: PlatformLibraryRequest?,
    onLandingTaken: (PlatformLibraryRequest) -> Unit,
    onRestoreTaken: (LocalReturn) -> Unit,
    collectionProbe: ((LibraryCollectionBrowserProbe) -> Unit)?,
    onRandomGame: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onShortcuts: (() -> Unit)?,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenFolders: () -> Unit,
) {
    val shownGames = s.pages.shown(browseView)
    fun viewCount(): Long? = s.pages.countFor(browseView) ?: when {
        s.view == null && ordinary -> meta.unifiedAll
        s.view == null || s.view == PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, s.view?.collection) ->
            meta.platforms?.first
        s.choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE && s.choiceView.filter == null ->
            meta.favorites
        s.choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN && s.choiceView.filter == null -> meta.hiddenCount
        s.choiceView.scope == LibraryBrowseScope.LIBRARY_VISIBLE && s.choiceView.filter != null ->
            meta.platforms?.second?.let { list ->
                list.firstOrNull { it.platformId == s.choiceView.filter?.platformId }?.games ?: 0L
            }
        else -> null
    }
    val localeTags = s.resources.configuration.locales.toLanguageTags()
    val orderOccurrence = remember(queryOccurrence, matched, localeTags, s.matchSort.wantsOrder(query != null)) {
        if (s.matchSort.wantsOrder(query != null)) matched?.let { OrderOccurrence(queryOccurrence, it, localeTags) }
        else null
    }
    val order = s.jumpOwner.order?.takeIf { it.owner === orderOccurrence }
    val orderedMatches = (order as? MatchOrder.Ready)?.matches
    val localNav = rememberLibraryLocalNavState(
        words = s.words, searchWords = s.searchWords, searchScope = LocalSearchScope.GAMES, voice = voice,
        reload = ui.reload, exclusions = meta.exclusions, choiceView = s.choiceView, liveWords = s::liveWords,
        liveTitleSource = {
            TitleSource(vm.current.reload, liveMeta().excludedState.value.readyFor(vm.current.reload), s.liveChoice())
        },
        pages = s.pages, pools = s.pools, poolKey = { c, r -> poolKey(c, r, vm.current.genreReload) },
        poolRead = { poolRead(it, "selection", 0L) },
    )
    val lettersWithGames = rememberBrowseLettersWithGames(
        choiceView = s.choiceView, reload = ui.reload, exclusions = meta.exclusions,
        browseLetters = s.matchSort.lettersShown && query == null, filterTurn = { vm.current.filterTurn },
        pools = s.pools, poolKey = { c, r -> poolKey(c, r, vm.current.genreReload) },
        poolRead = { poolRead(it, "selection", 0L) },
    )
    val viewOccurrence = remember(browseView, queryOccurrence) { Any() }
    val currentView by rememberUpdatedState(viewOccurrence)
    val currentQueryState by rememberUpdatedState(query)
    val currentLocalOnly by rememberUpdatedState(s.localOnly)
    val currentBrowseView by rememberUpdatedState(browseView)
    val currentCollectionFence by rememberUpdatedState(collectionFence)
    val currentScreenScraperReady by rememberUpdatedState(sel.screenScraperReady)
    val currentGames by remember {
        mutableStateOf<List<LibraryGamePreview>>(emptyList(), referentialEqualityPolicy())
    }.apply { value = if (query != null) matched.orEmpty() else shownGames }
    val currentCards by rememberUpdatedState(
        when {
            query != null && s.matchSort.titleOrder && orderedMatches != null -> orderedMatches.games
            query != null -> matched.orEmpty()
            else -> shownGames
        },
    )
    fun liveAuthority() = PlayWithAuthority(
        currentView, s.liveWords(), s.searchWords.isHeard, LocalSearchScope.GAMES, s.view, vm.current.reload,
        liveMeta().excludedState.value.readyFor(vm.current.reload), voice.controller.captureRevision,
    )
    val renderedAuthority = remember(
        viewOccurrence, s.words, s.searchWords.isHeard, s.view, ui.reload, meta.exclusions,
        voice.controller.captureRevision,
    ) {
        PlayWithAuthority(
            viewOccurrence, s.words, s.searchWords.isHeard, LocalSearchScope.GAMES, s.view, ui.reload,
            meta.exclusions, voice.controller.captureRevision,
        )
    }
    val currentRenderedAuthority by rememberUpdatedState(renderedAuthority)
    fun liveSelection(owner: LibrarySelectionOwner, authority: PlayWithAuthority): Boolean =
        vm.current.selecting && vm.current.started && liveStarted(s.lifecycle) && s.hostView.hasWindowFocus() &&
            sel.currentSelection() === owner && owner.query.order == s.matchSort.order(currentQueryState != null) &&
            authority.matches(liveAuthority()) && !currentLocalOnly && s.playWithSlot.sheet == null &&
            vm.current.options == null && s.viewing == null && sel.batch.captured == null &&
            vm.current.favoriteOpening == null && vm.current.captureOpening == null
    fun endSelecting() {
        vm.setSelecting(false)
        sel.currentSelection()?.let { LibraryFavoriteWork.abandon(it); it.stop() }
        sel.batch.dropCaptured()
    }
    fun showAll(replaceBrowse: Boolean = false) {
        s.stopPlayWith(); s.platformOwner.retire(); s.jumpOwner.pause(); voice.controller.cancel()
        s.pools.retire(poolKey(s.liveChoice(), vm.current.reload, vm.current.genreReload)); endSelecting()
        s.platformMenu = null; sel.batch.closeOffer(); s.viewing = null; vm.onShowAllReset()
        localNav.onClearRefused()
        if (replaceBrowse || s.view != null || s.letter != null) s.pages.release()
        s.view = null; s.letter = null; s.matchSort.hideLetters(); s.searchWords.clear()
    }
    fun reloadSameView() {
        s.stopPlayWith(); s.platformOwner.retire(); s.jumpOwner.pause(); voice.controller.cancel()
        s.pools.retire(poolKey(s.liveChoice(), vm.current.reload, vm.current.genreReload)); endSelecting()
        s.platformMenu = null; sel.batch.closeOffer(); s.viewing = null; vm.onReloadSameViewReset()
        localNav.onClearRefused(); s.pages.release()
    }
    fun libraryChanged() {
        vm.setProofSearchFocus(null)
        SearchStabilityTrace.record {
            "view_invalidation reason=library-change reload=${vm.current.reload} genres=${vm.current.genreReload}"
        }
        val keepPicker = vm.renewPickerIfOpen()
        if (s.liveChoice().collection != null) reloadSameView() else { showAll(replaceBrowse = true); vm.bumpReload() }
        vm.setPicking(keepPicker)
    }
    fun liveProofFocusScope() = ProofSearchFocus.Scope(
        LibraryQueryContext(
            if (LocalSearchScope.GAMES.games) s.liveWords().trim() else "",
            s.liveChoice().filter?.platformId, vm.current.reload, vm.current.genreReload,
        ),
        s.liveChoice(), vm.current.gameScopeOwner, vm.current.selectionRead,
    )
    onBindRetireSelectedInputs(::libraryChanged)
    val changes = rememberLibraryChangeWatch(
        s.shelf, active = !s.searching || LocalSearchScope.GAMES.library, liveActive = { !s.liveResourceOnly() },
        includeCollections = s.choiceView.collection != null, includeGenres = true,
        scopeOwner = ui.gameScopeOwner, liveScopeOwner = { vm.current.gameScopeOwner }, filtered = s::liveFiltered,
        onProofChanged = {
            SearchStabilityTrace.record {
                "view_invalidation reason=alias-proof-change " +
                    "reload=${vm.current.reload} genres=${vm.current.genreReload}"
            }
            val before = liveProofFocusScope(); val input = s.anchorInput.value
            val (wanted, picture) = captureProofContinuity(
                started = vm.current.started, hasWindowFocus = s.hostView.hasWindowFocus(), query = query,
                before = before, choiceView = s.choiceView, anchor = s.anchor,
                priorFocus = vm.current.proofSearchFocus, inputTurn = input, grid = s.grid,
                proofCardRenders = s.proofCardRenders,
            )
            val keepPicker = vm.renewPickerIfOpen(); reloadSameView(); vm.setPicking(keepPicker)
            val after = liveProofFocusScope()
            vm.setProofSearchFocus(wanted?.let { ProofSearchFocus(it, after, input) })
            if (picture.isNotEmpty()) vm.setProofSearchPreview(ProofSearchPreview(after, s.letter, input, picture))
        },
        onChanged = ::libraryChanged,
    )
    val unifiedSeen by AndroidGameList.unifiedPublished.collectAsState()
    var unifiedBase by remember { mutableStateOf(unifiedSeen) }
    LaunchedEffect(unifiedSeen) {
        if (unifiedSeen != unifiedBase) {
            SearchStabilityTrace.record { "source_invalidation operation=unified-publication sequence=$unifiedSeen" }
            unifiedBase = unifiedSeen; libraryChanged()
        }
    }
    LibraryBrowserHostWiring(
        theme = theme, s = s, vm = vm, ui = ui, meta = meta, catalog = catalog, browseView = browseView,
        collectionFence = collectionFence, ordinary = ordinary, query = query, queryOccurrence = queryOccurrence,
        matched = matched, genreSearch = genreSearch, lastCount = lastCount, orderOccurrence = orderOccurrence,
        order = order, orderedMatches = orderedMatches, lettersWithGames = lettersWithGames,
        primaryLocaleTag = primaryLocaleTag, voice = voice, localNav = localNav, sel = sel, changes = changes,
        shownGames = shownGames, currentGames = currentGames, currentCards = { currentCards },
        viewOccurrence = viewOccurrence, renderedAuthority = renderedAuthority,
        currentRenderedAuthority = { currentRenderedAuthority }, currentQueryState = { currentQueryState },
        currentBrowseView = { currentBrowseView }, currentCollectionFence = { currentCollectionFence },
        currentScreenScraperReady = { currentScreenScraperReady }, viewCount = ::viewCount,
        liveAuthority = ::liveAuthority, liveSelection = ::liveSelection, liveProofFocusScope = ::liveProofFocusScope,
        poolKey = { at -> poolKey(at, vm.current.reload, vm.current.genreReload) }, poolRead = poolRead,
        onShowAll = ::showAll, onEndSelecting = ::endSelecting, onLibraryChanged = ::libraryChanged,
        restore = restore, landing = landing, onLandingTaken = onLandingTaken, onRestoreTaken = onRestoreTaken,
        collectionProbe = collectionProbe, onRandomGame = onRandomGame, onAndroidGames = onAndroidGames,
        onCollections = onCollections, onDiscover = onDiscover, onShortcuts = onShortcuts,
        onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings, onOpenFolders = onOpenFolders,
    )
}

@Composable
private fun LibraryBrowserHostWiring(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    catalog: MutableState<LibraryPageSession?>,
    browseView: BrowseView,
    collectionFence: LibraryCollectionInputFence?,
    ordinary: Boolean,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    matched: List<LibraryGamePreview>?,
    genreSearch: LibraryQuery.Ready?,
    lastCount: Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?,
    orderOccurrence: OrderOccurrence?,
    order: MatchOrder?,
    orderedMatches: LibraryOrderedMatches?,
    lettersWithGames: Set<String>?,
    primaryLocaleTag: String,
    voice: TalkHold,
    localNav: LibraryLocalNavState,
    sel: LibrarySelectionSession,
    changes: LibraryChangeWatch,
    shownGames: List<LibraryGamePreview>,
    currentGames: List<LibraryGamePreview>,
    currentCards: () -> List<LibraryGamePreview>,
    viewOccurrence: Any,
    renderedAuthority: PlayWithAuthority,
    currentRenderedAuthority: () -> PlayWithAuthority,
    currentQueryState: () -> LibraryQuery?,
    currentBrowseView: () -> BrowseView,
    currentCollectionFence: () -> LibraryCollectionInputFence?,
    currentScreenScraperReady: () -> Boolean,
    viewCount: () -> Long?,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    liveProofFocusScope: () -> ProofSearchFocus.Scope,
    poolKey: (PlatformLibraryView) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    onShowAll: (Boolean) -> Unit,
    onEndSelecting: () -> Unit,
    onLibraryChanged: () -> Unit,
    restore: LocalReturn?,
    landing: PlatformLibraryRequest?,
    onLandingTaken: (PlatformLibraryRequest) -> Unit,
    onRestoreTaken: (LocalReturn) -> Unit,
    collectionProbe: ((LibraryCollectionBrowserProbe) -> Unit)?,
    onRandomGame: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onShortcuts: (() -> Unit)?,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenFolders: () -> Unit,
) {
    fun setWords(text: String) {
        s.stopPlayWith(); s.platformOwner.retire(); s.jumpOwner.pause()
        val wasLocalOnly = s.liveLocalOnly()
        s.searchWords.edit(text)
        vm.onWordsEdited(wasLocalOnly != s.liveLocalOnly())
    }
    fun preparePool() {
        if (!LocalSearchScope.GAMES.games || meta.exclusions == null) return
        val at = s.liveChoice()
        s.pools.prepare(poolKey(at), poolRead(at, "search-entry", 0L))
    }
    fun pick(next: PlatformLibraryView?) {
        s.stopPlayWith(); s.platformOwner.retire(); s.jumpOwner.pause()
        s.view = next?.takeUnless { it == ALL_VIEW }
        vm.onPickPlatform(next?.filter?.platformId?.let { PlatformIntros.video(s.context, it) })
    }
    fun step(by: Int) {
        if (s.playWithSlot.sheet != null) return
        if (query != null) {
            val next = stepJump(s.matchSort.chosenGroup, by, orderedMatches?.initials) ?: return
            s.matchSort.choose(next); s.jumpOwner.jump(next, queryOccurrence); return
        }
        s.letter = stepJump(s.letter, by, null) ?: return
        setWords(""); s.matchSort.showLetters()
    }
    fun startSelecting(fromOptions: Any) {
        val opening = vm.current.options
        if (opening !== fromOptions || !vm.current.started || !liveStarted(s.lifecycle) ||
            sel.currentSelection() == null || !opening.authority.matches(liveAuthority()) ||
            s.playWithSlot.sheet != null || s.viewing != null || vm.current.favoriteOpening != null ||
            vm.current.captureOpening != null || sel.batch.captured != null
        ) return
        s.platformOwner.abandonOpening(); s.jumpOwner.pause(); vm.setSelecting(true)
    }
    BackHandler(enabled = s.matchSort.lettersShown) { s.jumpOwner.pause(); s.matchSort.hideLetters(); s.letter = null }
    BackHandler(enabled = ui.selecting) { if (s.hostView.hasWindowFocus()) onEndSelecting() }
    val controllers = rememberLibraryBrowserControllers(
        s = s, vm = vm, ui = ui, sel = sel, changes = changes, voice = voice, currentGames = currentGames,
        viewOccurrence = viewOccurrence, liveAuthority = liveAuthority, liveSelection = liveSelection,
        currentRenderedAuthority = currentRenderedAuthority, currentQueryState = currentQueryState,
        currentBrowseView = currentBrowseView, currentCollectionFence = currentCollectionFence,
        currentScreenScraperReady = currentScreenScraperReady, onShowAll = onShowAll,
        onLibraryChanged = onLibraryChanged,
    )
    if (collectionProbe != null) SideEffect {
        val renderedReload = ui.reload; val renderedChoice = s.choiceView
        collectionProbe(
            LibraryCollectionBrowserProbe(
                s.choiceView, viewCount(), collectionFence?.proof, choose = ::pick, explicitAll = { pick(null) },
                changed = onLibraryChanged,
                heldCurrent = {
                    renderedReload == vm.current.reload && renderedChoice == s.liveChoice() &&
                        collectionFence?.blocked != true
                },
            ),
        )
    }
    fun liveJump() = JumpLive(
        vm.current.started, voice.controller.captureRevision, isTalkBusyOrAsking(voice.controller.talk),
        vm.current.options != null || s.viewing != null || sel.batch.offered != null || s.platformMenu != null ||
            vm.current.selecting || vm.current.picking || sel.batch.progressShown || s.playWithSlot.sheet != null,
    )
    s.jumpOwner.configure(
        ::liveJump,
        awaitRendered = { expected -> vm.state.first { it.renderedOrder === expected } },
        scrollTo = { at -> s.grid.scrollToItem(at) },
        lead = { if (localNav.localShown) localNav.section.entries.size + 1 else 0 },
    )
    LibraryBrowserRenderHost(
        theme = theme, s = s, vm = vm, ui = ui, meta = meta, catalog = catalog, browseView = browseView,
        collectionFence = collectionFence, ordinary = ordinary, query = query, queryOccurrence = queryOccurrence,
        matched = matched, genreSearch = genreSearch, lastCount = lastCount, orderOccurrence = orderOccurrence,
        order = order, orderedMatches = orderedMatches, lettersWithGames = lettersWithGames,
        primaryLocaleTag = primaryLocaleTag, voice = voice, localNav = localNav, sel = sel, changes = changes,
        controllers = controllers, shownGames = shownGames, currentGames = currentGames, currentCards = currentCards,
        renderedAuthority = renderedAuthority, viewCount = viewCount, liveAuthority = liveAuthority,
        liveSelection = liveSelection, liveProofFocusScope = liveProofFocusScope,
        liveJumpActive = { liveJump().active },
        poolKey = poolKey, poolRead = poolRead, onShowAll = onShowAll, onSetWords = ::setWords,
        onPreparePool = ::preparePool, onPick = ::pick, onStepLetter = ::step, onStartSelecting = ::startSelecting,
        onEndSelecting = onEndSelecting, onLibraryChanged = onLibraryChanged, restore = restore, landing = landing,
        onLandingTaken = onLandingTaken, onRestoreTaken = onRestoreTaken, onRandomGame = onRandomGame,
        onAndroidGames = onAndroidGames, onCollections = onCollections, onDiscover = onDiscover,
        onShortcuts = onShortcuts, onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings,
        onOpenFolders = onOpenFolders,
    )
}

@Composable
private fun LibraryBrowserRenderHost(
    theme: Theme,
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    meta: LibraryMetadataSnapshot,
    catalog: MutableState<LibraryPageSession?>,
    browseView: BrowseView,
    collectionFence: LibraryCollectionInputFence?,
    ordinary: Boolean,
    query: LibraryQuery?,
    queryOccurrence: QueryOccurrence,
    matched: List<LibraryGamePreview>?,
    genreSearch: LibraryQuery.Ready?,
    lastCount: Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?,
    orderOccurrence: OrderOccurrence?,
    order: MatchOrder?,
    orderedMatches: LibraryOrderedMatches?,
    lettersWithGames: Set<String>?,
    primaryLocaleTag: String,
    voice: TalkHold,
    localNav: LibraryLocalNavState,
    sel: LibrarySelectionSession,
    changes: LibraryChangeWatch,
    controllers: LibraryBrowserControllers,
    shownGames: List<LibraryGamePreview>,
    currentGames: List<LibraryGamePreview>,
    currentCards: () -> List<LibraryGamePreview>,
    renderedAuthority: PlayWithAuthority,
    viewCount: () -> Long?,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    liveProofFocusScope: () -> ProofSearchFocus.Scope,
    liveJumpActive: () -> Boolean,
    poolKey: (PlatformLibraryView) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    onShowAll: (Boolean) -> Unit,
    onSetWords: (String) -> Unit,
    onPreparePool: () -> Unit,
    onPick: (PlatformLibraryView?) -> Unit,
    onStepLetter: (Int) -> Unit,
    onStartSelecting: (Any) -> Unit,
    onEndSelecting: () -> Unit,
    onLibraryChanged: () -> Unit,
    restore: LocalReturn?,
    landing: PlatformLibraryRequest?,
    onLandingTaken: (PlatformLibraryRequest) -> Unit,
    onRestoreTaken: (LocalReturn) -> Unit,
    onRandomGame: (() -> Unit)?,
    onAndroidGames: (() -> Unit)?,
    onCollections: (() -> Unit)?,
    onDiscover: (() -> Unit)?,
    onShortcuts: (() -> Unit)?,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenFolders: () -> Unit,
) {
    val cardsLead by rememberUpdatedState(
        if (query != null && localNav.localShown) localNav.section.entries.size + 1 else 0,
    )
    val talk = voice.controller.talk
    val browseCurrent = s.pages.holds(browseView)
    val pageLoading = s.pages.loadingFor(browseView)
    val pageFailed = s.pages.failedFor(browseView)
    val anchorReady by rememberUpdatedState(
        !s.localOnly && !talk.asking() && (if (query != null) {
            query is LibraryQuery.Ready &&
                (!s.matchSort.titleOrder || order is MatchOrder.Ready || order is MatchOrder.Unavailable)
        } else browseCurrent && !s.pages.loading && meta.exclusions != null),
    )
    val anchorBrowse by rememberUpdatedState(query == null)
    val genreInputOwned = ui.options != null || s.viewing != null || sel.batch.offered != null ||
        sel.batch.captured != null || s.platformMenu != null || ui.selecting || ui.picking || sel.batch.progressShown ||
        s.playWithSlot.sheet != null || s.playWithSlot.coreAccess != null || ui.captureOpening != null ||
        ui.favoriteOpening != null || isTalkBusyOrAsking(talk)
    val listening = talk is TalkState.Listening || talk is TalkState.Finishing
    val jumpBlocked = !ui.started || listening || ui.options != null || s.viewing != null ||
        sel.batch.offered != null || s.platformMenu != null || ui.selecting || ui.picking || sel.batch.progressShown ||
        s.playWithSlot.sheet != null
    val filterActive = s.view != null || s.letter != null || s.words.isNotBlank()
    val deckBus = LocalThorDeckBus.current
    val modalActive = (deckBus != null && deckBus.activeModal != ThorDeckModal.NONE) || s.platformMenu != null
    val status = computeLibraryBrowserStatus(
        talkAsking = talk.asking(), localOnly = s.localOnly, query = query, exclusions = meta.exclusions,
        exclusionsFailed = meta.exclusionsFailed, pageFailed = pageFailed, pageLoading = pageLoading,
        shownEmpty = shownGames.isEmpty(), readFailed = meta.readFailed, platformsTotal = meta.platforms?.first,
        platformsFailed = meta.platformsRead.failedFor(ui.reload), hiddenCount = meta.hiddenCount,
        hiddenFailed = meta.hiddenRead.failedFor(ui.reload), changesUnavailable = changes.unavailable,
        ordinary = ordinary, choiceView = s.choiceView, letter = s.letter,
        browseViewCount = s.pages.countFor(browseView),
    )
    val proofFocusCovered = genreInputOwned || ui.message != null || ui.gameLaunchNotice != null
    val previewPicture = ui.proofSearchPreview?.pictureFor(
        liveProofFocusScope(), s.letter, s.anchorInput.value, query,
        readHealthy = ui.started && s.windowInfo.isWindowFocused && !proofFocusCovered && !ui.genreRefreshPending &&
            !status.changesUnknown && changes.uncertain == null && !status.gridFailed && !status.partlyFailed,
    )
    val scanRunning by ScanSession.running.collectAsState()
    val scanFinished by ScanSession.finished.collectAsState()
    LibraryBrowserEffectsHost(
        s = s, vm = vm, ui = ui, catalog = catalog, browseView = browseView, changes = changes, talk = talk,
        voice = voice, browseCurrent = browseCurrent, pageLoading = pageLoading, pageFailed = pageFailed,
        exclusions = meta.exclusions, query = query, queryOccurrence = queryOccurrence,
        orderOccurrence = orderOccurrence, orderedMatches = orderedMatches, primaryLocaleTag = primaryLocaleTag,
        collectionFence = collectionFence, genreInputOwned = genreInputOwned, jumpBlocked = jumpBlocked,
        listening = listening, filterActive = filterActive, modalActive = modalActive, deckBus = deckBus,
        landing = landing, restore = restore, scanRunning = scanRunning, scanFinished = scanFinished,
        anchorReady = { anchorReady }, anchorBrowse = { anchorBrowse }, cardsLead = { cardsLead },
        currentCards = currentCards, providerRows = meta.providerRows, previewPicture = previewPicture, sel = sel,
        liveAuthority = liveAuthority, liveProofFocusScope = liveProofFocusScope, liveJumpActive = liveJumpActive,
        poolKey = poolKey, poolRead = poolRead,
        accept = { view, into ->
            into.exclusions ?: return@LibraryBrowserEffectsHost
            when (s.pages.accept(view, into, into.reload) { collectionFence?.admit(it.collection) ?: true }) {
                LibraryBrowsePages.Accepted.CollectionRefused ->
                    if (collectionFence?.invalidate() == true) onLibraryChanged()
                LibraryBrowsePages.Accepted.Added -> (view as? LibraryBrowseView.Page)?.summary?.unified?.let {
                    vm.setUnifiedDisplayed(DisplayedUnified(into, it))
                }
                LibraryBrowsePages.Accepted.LetterMissing -> {
                    vm.setMessage(s.resources.getString(R.string.browser_no_letter, s.letter.orEmpty()))
                    s.letter = null
                }
                else -> Unit
            }
        },
        onLibraryChanged = onLibraryChanged,
        onApplyLanding = { req ->
            onShowAll(true); s.view = req.view.takeUnless { it == ALL_VIEW }; vm.bumpReload(); onLandingTaken(req)
        },
        onApplyRestore = { handed ->
            val priorView = s.view; onShowAll(true)
            s.view = if (handed.libraryViewPresent) restoredView(handed) else priorView
            s.searchWords.restore(handed.query, handed.heard); vm.bumpReload(); onRestoreTaken(handed)
        },
        onClearViewingForModal = { if (s.viewing != null) { vm.onCloseViewing(); s.viewing = null } },
    )
    LibraryBrowserViewportAndModals(
        theme = theme, s = s, vm = vm, ui = ui, meta = meta, changes = changes, sel = sel,
        playWithController = controllers.playWith, shelfActions = controllers.shelfActions, voice = voice, talk = talk,
        localNav = localNav, order = order, orderedMatches = orderedMatches, lettersWithGames = lettersWithGames,
        ordinary = ordinary, filterActive = filterActive, query = query, queryOccurrence = queryOccurrence,
        matched = matched, genreSearch = genreSearch, lastCount = lastCount, shownGames = shownGames,
        currentGames = currentGames, pageLoading = pageLoading, status = status, previewPicture = previewPicture,
        renderedAuthority = renderedAuthority, collectionFence = collectionFence, deckBus = deckBus,
        viewCount = viewCount, liveAuthority = liveAuthority, liveSelection = liveSelection, onSetWords = onSetWords,
        onPreparePool = onPreparePool, onPick = onPick, onStepLetter = onStepLetter,
        onStartSelecting = onStartSelecting, onEndSelecting = onEndSelecting, onOwnChange = controllers.ownChange,
        onRetry = { s.jumpOwner.pause(); vm.bumpReload(); changes.retry() }, onRandomGame = onRandomGame,
        onAndroidGames = onAndroidGames, onCollections = onCollections, onDiscover = onDiscover,
        onShortcuts = onShortcuts, onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings,
        onOpenFolders = onOpenFolders,
    )
}

private class LibraryBrowserControllers(
    val playWith: LibraryPlayWithController,
    val shelfActions: LibraryShelfActions,
    val ownChange: (ShelfChange, LibraryChangeStamp?) -> Unit,
)

@Composable
private fun rememberLibraryBrowserControllers(
    s: LibraryBrowserSession,
    vm: LibraryBrowserViewModel,
    ui: LibraryBrowserUiState,
    sel: LibrarySelectionSession,
    changes: LibraryChangeWatch,
    voice: TalkHold,
    currentGames: List<LibraryGamePreview>,
    viewOccurrence: Any,
    liveAuthority: () -> PlayWithAuthority,
    liveSelection: (LibrarySelectionOwner, PlayWithAuthority) -> Boolean,
    currentRenderedAuthority: () -> PlayWithAuthority,
    currentQueryState: () -> LibraryQuery?,
    currentBrowseView: () -> BrowseView,
    currentCollectionFence: () -> LibraryCollectionInputFence?,
    currentScreenScraperReady: () -> Boolean,
    onShowAll: (Boolean) -> Unit,
    onLibraryChanged: () -> Unit,
): LibraryBrowserControllers {
    val playWithHost = LibraryPlayWithHost(
        context = s.context, resources = s.resources, scope = s.scope, lifecycle = s.lifecycle,
        launcher = s.launcher, providerPlay = s.providerPlay, providerChoices = s.providerChoices,
        mixedRoutes = s.mixedRoutes, playWithSlot = s.playWithSlot, isRebuilding = s.isRebuilding,
        isStarted = { vm.current.started }, isSelecting = { vm.current.selecting }, liveAuthority = liveAuthority,
        currentGames = { currentGames }, viewingGameId = { s.viewing }, getMessage = { vm.current.message },
        setMessage = vm::setMessage, setLaunchNotice = vm::setGameLaunchNotice,
        onOpenPrepare = {
            voice.controller.cancel(); s.jumpOwner.pause(); s.platformOwner.abandonOpening(); vm.onPlayWithPrepare()
        },
        onReturnDetails = { vm.setDetailsReturn(Any()) },
        onReturnCard = { id, auth -> vm.setCardReturn(CardReturn(id, auth, s.pageInput.value)) },
    )
    val playWithController = remember(
        s.context, s.resources, s.scope, s.lifecycle, s.launcher, s.providerPlay, s.providerChoices,
        s.mixedRoutes, s.playWithSlot,
    ) { LibraryPlayWithController(playWithHost) }
    SideEffect { playWithController.host = playWithHost }
    LaunchedEffect(viewOccurrence) {
        s.playWithSlot.sheet?.let { if (!it.authority.matches(liveAuthority())) s.stopPlayWith() }
    }
    fun ownChange(change: ShelfChange, starting: LibraryChangeStamp?) {
        if (changes.ownChange(change, starting)) {
            if (s.liveChoice().collection != null) onLibraryChanged() else onShowAll(false)
        }
    }
    val shelfActionsHost = LibraryShelfActionsHost(
        context = s.context, resources = s.resources, shelf = s.shelf, scope = s.scope, lifecycle = s.lifecycle,
        pages = s.pages, changes = changes, batch = sel.batch, isStarted = { vm.current.started },
        hasPlayWith = { s.playWithSlot.sheet != null }, liveAuthority = liveAuthority, liveChoice = s::liveChoice,
        currentGames = { currentGames }, getOptions = { vm.current.options }, clearOptions = { vm.setOptions(null) },
        isModalBlockingHide = {
            s.viewing != null || vm.current.selecting || sel.batch.offered != null || s.platformMenu != null ||
                vm.current.picking || sel.batch.progressShown
        },
        getMessage = { vm.current.message }, setMessage = vm::setMessage, bumpReload = vm::bumpReload,
        bumpFavoriteChanges = vm::bumpFavoriteChanges, bumpSelectionRead = vm::bumpSelectionRead,
        onOwnChange = ::ownChange, selectionOwner = { sel.currentSelection() }, liveSelection = liveSelection,
        renderedAuthority = currentRenderedAuthority, currentQuery = currentQueryState,
        currentBrowseView = currentBrowseView, unifiedDisplayed = { vm.current.unifiedDisplayed },
        collectionFence = currentCollectionFence, onCollectionRefused = onLibraryChanged,
        isScreenScraperReady = currentScreenScraperReady,
    )
    val shelfActions = remember(s.context, s.resources, s.shelf, s.scope, s.lifecycle, s.pages, changes, sel.batch) {
        LibraryShelfActions(shelfActionsHost)
    }
    SideEffect { shelfActions.host = shelfActionsHost }
    return LibraryBrowserControllers(playWithController, shelfActions, ::ownChange)
}
