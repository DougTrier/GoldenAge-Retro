/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.launcher.appearance.LibraryThemeViewPrivacy
import com.goldenageretro.launcher.appearance.ThemeLibraryContent
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.flow.first
import java.text.NumberFormat

/** The return surface recorded with a launch from the browser (IMPLEMENTATION-BASELINE-55). */
internal const val RETURN_LIBRARY = "library"

/** The card grid's test tag. */
internal const val BROWSER_GRID = "browser-grid"

/**
 * The game browser orchestrator (IMPLEMENTATION-BASELINE-55): coordinates platform/view state, catalog paging,
 * search pools, and focus lifecycle while delegating Play With ([LibraryPlayWithController]), sidebar
 * ([LibraryPlatformPanel]), cards ([LibraryCardsArea]), chrome ([LibraryTopChrome]/[LibraryFooterChrome]),
 * focus/proof effects ([LibraryBrowserFocusEffects]), shelf mutations ([LibraryShelfActions]), and modals
 * ([LibraryBatchModalsHost]/[LibraryPlatformMenuModal]) to focused modules.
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
    val context = LocalContext.current
    val shelf = remember { LibraryShelf.open(context) }
    var intro by remember { mutableStateOf<Uri?>(null) }
    val art = remember { GameArt.shared(context) }
    val coverStyle = rememberCoverStyle()
    val launcher = remember { GameLauncher.open(context) }
    DisposableEffect(launcher) { onDispose { launcher.close() } }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val jumpOwner = remember(scope) { JumpOrderOwner(scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val providerPlay = remember {
        UnifiedProviderPlay(context) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }
    val providerChoices = remember(context) { ProviderPlayWithStore(context) }
    val mixedRoutes = remember(context) { MixedGameRoutes(context) }
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    val playWithFor = rememberSaveable { mutableStateOf<String?>(null) }
    val playWithSlot = remember(playWithFor) { LibraryPlayWithSlot<LibraryCoreAccess>(playWithFor) }
    val playWith by playWithSlot::sheet
    val isRebuilding = rebuilding()
    val coreAccess by playWithSlot::coreAccess
    var favoriteOpening by remember { mutableStateOf<FavoriteJobsOpening?>(null) }
    var captureOpening by remember { mutableStateOf<CaptureHistoryOpening?>(null) }
    var detailsReturn by remember { mutableStateOf<Any?>(null) }
    var cardReturn by remember { mutableStateOf<CardReturn?>(null) }
    val pageInput = remember { InputTurn() }
    val anchor = rememberSaveable(saver = LibraryGridAnchor.Saver) { LibraryGridAnchor() }
    val anchorInput = remember { InputTurn() }
    var proofSearchFocus by remember { mutableStateOf<ProofSearchFocus?>(null) }
    var proofSearchPreview by remember { mutableStateOf<ProofSearchPreview?>(null) }
    val proofCardRenders = remember { mutableMapOf<String, ProofCardRender>() }

    fun stopPlayWith(keepCoreAccess: Boolean = false) {
        playWithSlot.stop(keepCoreAccess, isRebuilding()) { launcher.retireBeforeDispatch() }
    }
    DisposableEffect(lifecycle, jumpOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                started = false; jumpOwner.stop(); stopPlayWith(keepCoreAccess = true); detailsReturn = null
                cardReturn = null; proofSearchFocus = null; proofSearchPreview = null
            }
            if (event == Lifecycle.Event.ON_START) started = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); jumpOwner.stop(); stopPlayWith() }
    }

    var view by rememberSaveable(stateSaver = PlatformLibraryView.Saver) { mutableStateOf(restoredView(restore)) }
    fun liveChoice(): PlatformLibraryView = view ?: ALL_VIEW
    val choiceView = liveChoice()
    val platformOwner = remember { PlatformSearchOwner() }
    val favoritesOnly = choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE
    val hiddenOnly = choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN
    var options by remember { mutableStateOf<OptionsOpening?>(null) }
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var favoriteChanges by remember { mutableIntStateOf(0) }
    var letter by rememberSaveable(view) { mutableStateOf<String?>(null) }
    val typedWords = rememberSaveable { mutableStateOf(restore?.takeIf { !it.heard }?.query.orEmpty()) }
    val heardMemory = rememberHeardQueryMemory()
    val searchWords = remember(typedWords, heardMemory) { LibrarySearchWords(typedWords, heardMemory.words) }
    val words = searchWords.words
    fun liveWords(): String = searchWords.words
    val searchScope = LocalSearchScope.GAMES
    var gameScopeOwner by remember { mutableStateOf(Any()) }

    fun setWords(text: String) {
        stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire(); jumpOwner.pause()
        val wasLocalOnly = liveWords().isNotBlank() && !searchScope.games
        proofSearchFocus = null; proofSearchPreview = null
        searchWords.edit(text)
        if (wasLocalOnly != (liveWords().isNotBlank() && !searchScope.games)) gameScopeOwner = Any()
    }
    val searchFirst = remember { restore != null }
    val searching = words.isNotBlank()
    val localOnly = searching && !searchScope.games
    fun liveLocalOnly(): Boolean = liveWords().isNotBlank() && !searchScope.games
    fun liveResourceOnly(): Boolean = liveWords().isNotBlank() && !searchScope.library
    var reload by remember { mutableIntStateOf(0) }
    var selectionRead by remember { mutableIntStateOf(0) }
    val sortedState = rememberSaveable(words, searchScope, choiceView, reload) { mutableStateOf(false) }
    val groupState = rememberSaveable(words, searchScope, choiceView, reload) { mutableStateOf<String?>(null) }
    val lettersState = rememberSaveable { mutableStateOf(false) }
    val matchSort = remember(sortedState, groupState, lettersState) {
        LibraryMatchSort(sortedState, groupState, lettersState)
    }
    val matchSorted by matchSort::titleOrder
    val matchGroup by matchSort::chosenGroup
    val lettersMode by matchSort::lettersShown

    val selectedCollection = choiceView.collection
    val ordinary = selectedCollection == null
    val collectionFence = remember(choiceView) { selectedCollection?.let { LibraryCollectionInputFence(it) } }
    var retireSelectedInputs: (() -> Unit)? = null
    val meta = rememberLibraryMetadataSnapshot(
        context = context, shelf = shelf, localOnly = localOnly, reload = reload, favoriteChanges = favoriteChanges,
        selectedCollection = selectedCollection, ordinary = ordinary, collectionFence = collectionFence,
        started = started, liveResourceOnly = ::liveResourceOnly,
    )
    val liveMeta by rememberUpdatedState(meta)
    val selectedPlatformsRead = meta.selectedPlatformsRead
    val platformsRead = meta.platformsRead
    val hiddenRead = meta.hiddenRead
    val platforms = meta.platforms
    val providerRows = meta.providerRows
    val unifiedAll = meta.unifiedAll
    val favorites = meta.favorites
    val hiddenCount = meta.hiddenCount
    val exclusions = meta.exclusions
    val exclusionsFailed = meta.exclusionsFailed
    val readFailed = meta.readFailed
    val pages = remember { LibraryBrowsePages<BrowseView>() }
    var message by remember { mutableStateOf<String?>(null) }
    var transientNotice by remember { mutableStateOf<TransientNotice?>(null) }
    var transientNonce by remember { mutableIntStateOf(0) }
    fun showTransientMessage(text: String) {
        message = text; transientNonce++; transientNotice = TransientNotice(transientNonce, text)
    }
    var rescanWatch by remember { mutableStateOf<RescanWatch?>(null) }
    val scanRunning by ScanSession.running.collectAsState()
    val scanFinished by ScanSession.finished.collectAsState()
    LibraryRescanAndNoticeEffects(
        resources = resources,
        scanFinished = scanFinished,
        scanRunning = scanRunning,
        rescanWatch = rescanWatch,
        transientNotice = transientNotice,
        getMessage = { message },
        onClearRescanWatch = { rescanWatch = null },
        onShowTransient = ::showTransientMessage,
        onClearMessage = { message = null },
        onClearTransient = { if (transientNotice == it) transientNotice = null },
    )
    var gameLaunchNotice by remember { mutableStateOf<LibraryLaunchNotice?>(null) }
    val catalog = remember(choiceView, letter, reload, selectionRead) { mutableStateOf<LibraryPageSession?>(null) }
    val browseView = remember(choiceView, letter, reload, exclusions, selectionRead) {
        BrowseView(letter, reload, exclusions, choiceView)
    }
    var unifiedDisplayed by remember { mutableStateOf<DisplayedUnified?>(null) }
    fun accept(view: LibraryBrowseView, into: BrowseView) {
        into.exclusions ?: return
        when (pages.accept(view, into, into.reload) { collectionFence?.admit(it.collection) ?: true }) {
            LibraryBrowsePages.Accepted.CollectionRefused ->
                if (collectionFence?.invalidate() == true) checkNotNull(retireSelectedInputs).invoke()
            LibraryBrowsePages.Accepted.Added -> (view as? LibraryBrowseView.Page)?.summary?.unified?.let {
                unifiedDisplayed = DisplayedUnified(into, it)
            }
            LibraryBrowsePages.Accepted.LetterMissing -> {
                message = resources.getString(R.string.browser_no_letter, letter.orEmpty()); letter = null
            }
            else -> Unit
        }
    }
    val grid = rememberLazyGridState()
    LibraryCatalogPagingEffects(
        context = context, catalog = catalog, browseView = browseView, pages = pages, grid = grid,
        localOnly = localOnly, liveLocalOnly = ::liveLocalOnly, accept = ::accept,
    )
    val browseCurrent = pages.holds(browseView)
    val shownGames: List<LibraryGamePreview> = pages.shown(browseView)
    val pageLoading = pages.loadingFor(browseView)
    val pageFailed = pages.failedFor(browseView)
    fun viewCount(): Long? = pages.countFor(browseView) ?: when {
        view == null && ordinary -> unifiedAll
        view == null || view == PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, view?.collection) ->
            platforms?.first
        choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE && choiceView.filter == null -> favorites
        choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN && choiceView.filter == null -> hiddenCount
        choiceView.scope == LibraryBrowseScope.LIBRARY_VISIBLE && choiceView.filter != null ->
            platforms?.second?.let { list ->
                list.firstOrNull { it.platformId == choiceView.filter.platformId }?.games ?: 0L
            }
        else -> null
    }

    var genreReload by remember { mutableIntStateOf(0) }
    var genreRefreshPending by remember { mutableStateOf(false) }
    var genreRetryPending by remember { mutableStateOf(false) }
    var preparedGenreAuthority by remember { mutableStateOf<LibraryEffectiveGenreAuthority?>(null) }
    val genreRetryGuard = remember { GenreRetryGuard() }
    val artRevision = art.searchRevision
    val pools = remember {
        OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>(scope)
    }
    fun poolKey(at: PlatformLibraryView, load: Int = reload, genres: Int = genreReload) =
        Triple(at, Triple(load, selectionRead, art.searchRevision), genres)
    LibraryPoolLifecycleEffect(pools, poolKey(choiceView))
    fun poolRead(
        at: PlatformLibraryView,
        operation: String = "selection",
        request: Long = 0L,
    ): suspend () -> ShelfSearch = createLibraryPoolReader(context, at, operation, request)
    fun preparePool() {
        if (!searchScope.games || exclusions == null) return
        val at = liveChoice()
        pools.prepare(poolKey(at), poolRead(at, "search-entry"))
    }
    var filterTurn by remember { mutableIntStateOf(0) }
    val queryContext = LibraryQueryContext(
        if (searchScope.games) words.trim() else "", choiceView.filter?.platformId, reload, genreReload,
    )
    val queryOccurrence = remember(queryContext, exclusions, choiceView, selectionRead, artRevision) {
        QueryOccurrence(queryContext)
    }
    val searched = rememberLibrarySearchedQuery(
        context = context, queryOccurrence = queryOccurrence, words = words, searchWords = searchWords,
        exclusions = exclusions, choiceView = choiceView, ordinary = ordinary,
        liveHiddenRead = { liveMeta.liveHiddenRead() },
        pages = pages, pools = pools, poolKey = ::poolKey, poolRead = ::poolRead, filterTurn = { filterTurn },
        collectionFence = collectionFence, onCollectionRefused = { checkNotNull(retireSelectedInputs).invoke() },
        genreRetryGuard = genreRetryGuard, onPreparedGenreAuthority = { preparedGenreAuthority = it },
        onGenreRetryPending = { genreRetryPending = true },
    )
    val query = currentQuery(queryOccurrence, exclusionsFailed, searched)
    LaunchedEffect(queryOccurrence, query?.javaClass) {
        SearchStabilityTrace.record {
            "ui request=${queryOccurrence.traceId} state=${query?.javaClass?.simpleName} " +
                "earlier_ready=${searched is LibraryQuery.Ready}"
        }
    }
    val matched = (query as? LibraryQuery.Ready)?.games
    val genreSearch = (query as? LibraryQuery.Ready)?.takeIf { it.parsed?.genreIds?.isNotEmpty() == true }
    val lastCount = rememberLibraryGenreCoverageCount(
        context = context, genreSearch = genreSearch, started = started, choiceView = choiceView,
        reload = reload, genreReload = genreReload, selectionRead = selectionRead, artRevision = artRevision,
        pools = pools, poolKey = { poolKey(it) }, poolRead = ::poolRead, filterTurn = { filterTurn },
        liveChoice = ::liveChoice,
    )
    val localeTags = resources.configuration.locales.toLanguageTags()
    val primaryLocaleTag = LocalLocale.current.platformLocale.toLanguageTag()
    val orderWanted = matchSort.wantsOrder(query != null)
    val orderOccurrence = remember(queryOccurrence, matched, localeTags, orderWanted) {
        if (orderWanted) matched?.let { OrderOccurrence(queryOccurrence, it, localeTags) } else null
    }
    val order = jumpOwner.order?.takeIf { it.owner === orderOccurrence }
    val orderedMatches = (order as? MatchOrder.Ready)?.matches
    var renderedOrder by remember { mutableStateOf<OrderOccurrence?>(null) }
    val companionDisplay = LocalCompanionSurface.current?.display
    val voice = rememberTalkHold(
        permittedCheck = talkHooks?.permitted, recognizerCheck = talkHooks?.recognizer,
        inputCheck = talkHooks?.input, effects = talkHooks?.effects,
        beforePress = {
            platformOwner.abandonOpening(); jumpOwner.pause()
            if (companionDisplay == null) viewing = null
        },
        enabled = { playWith == null },
    ) { heard ->
        if (playWith != null) return@rememberTalkHold
        platformOwner.retire(); jumpOwner.pause(); gameScopeOwner = Any()
        proofSearchPreview = null; viewing = null; searchWords.hear(heard); letter = null
    }
    LaunchedEffect(voice.controller) { talkHooks?.onController?.invoke(voice.controller) }
    fun liveTitleSource() = TitleSource(reload, liveMeta.excludedState.value.readyFor(reload), liveChoice())
    val localNav = rememberLibraryLocalNavState(
        words = words, searchWords = searchWords, searchScope = searchScope, voice = voice, reload = reload,
        exclusions = exclusions, choiceView = choiceView, liveWords = ::liveWords,
        liveTitleSource = ::liveTitleSource, pages = pages, pools = pools,
        poolKey = { c, r -> poolKey(c, r) }, poolRead = { poolRead(it) },
    )
    val section = localNav.section
    val localShown = localNav.localShown
    val talk = voice.controller.talk
    val listening = talk is TalkState.Listening || talk is TalkState.Finishing
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val gap = theme.tight()
    fun step(by: Int) {
        if (playWith != null) return
        if (query != null) {
            val next = stepJump(matchGroup, by, orderedMatches?.initials) ?: return
            matchSort.choose(next); jumpOwner.jump(next, queryOccurrence); return
        }
        letter = stepJump(letter, by, null) ?: return
        setWords(""); matchSort.showLetters()
    }
    var picking by remember { mutableStateOf(false) }
    var pickerEpoch by remember { mutableStateOf(Any()) }
    fun pick(next: PlatformLibraryView?) {
        stopPlayWith(); cardReturn = null; detailsReturn = null
        proofSearchFocus = null
        message = null
        platformOwner.retire(); jumpOwner.pause(); view = next?.takeUnless { it == ALL_VIEW }; picking = false
        intro = next?.filter?.platformId?.let { PlatformIntros.video(context, it) }
    }
    BackHandler(enabled = lettersMode) { jumpOwner.pause(); matchSort.hideLetters(); letter = null }
    val lettersWithGames = rememberBrowseLettersWithGames(
        choiceView = choiceView, reload = reload, exclusions = exclusions,
        browseLetters = lettersMode && query == null, filterTurn = { filterTurn },
        pools = pools, poolKey = { c, r -> poolKey(c, r) }, poolRead = { poolRead(it) },
    )
    var platformMenu by rememberSaveable { mutableStateOf<String?>(null) }
    val arrangement = PlatformArrangement.state ?: remember { PlatformArrangement.load(context) }
    var hiddenPlatformsOpen by rememberSaveable { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    val cardFocus = remember { FocusRequester() }
    val windowInfo = LocalWindowInfo.current
    val hostView = LocalView.current
    val sel = rememberLibrarySelectionSession(
        shelf = shelf, scope = scope, resources = resources, lifecycle = lifecycle, hostView = hostView,
        started = started, choiceView = choiceView, primaryLocaleTag = primaryLocaleTag, query = query,
        matchSort = matchSort, matchSorted = matchSorted, localOnly = localOnly, selecting = selecting,
        platformMenu = platformMenu, onReopenPlatformMenu = { platformMenu = it },
        onSelectionStoppedMessage = { message = it },
    )
    val selection = sel.selection
    val currentSelection = sel.currentSelection
    val composedSelections = sel.composedSelections
    val batch = sel.batch
    val screenScraperReady = sel.screenScraperReady
    val selectedFreeArt = sel.selectedFreeArt
    val selectedFreeArtLabel = sel.selectedFreeArtLabel
    val run = sel.run
    val viewOccurrence = remember(browseView, queryOccurrence) { Any() }
    val currentView by rememberUpdatedState(viewOccurrence)
    val currentQueryState by rememberUpdatedState(query)
    val currentLocalOnly by rememberUpdatedState(localOnly)
    val currentBrowseView by rememberUpdatedState(browseView)
    val currentCollectionFence by rememberUpdatedState(collectionFence)
    val currentScreenScraperReady by rememberUpdatedState(screenScraperReady)
    val currentGames by remember {
        mutableStateOf<List<LibraryGamePreview>>(emptyList(), referentialEqualityPolicy())
    }.apply { value = if (query != null) matched.orEmpty() else shownGames }
    val currentCards by rememberUpdatedState(
        when {
            query != null && matchSorted && orderedMatches != null -> orderedMatches.games
            query != null -> matched.orEmpty()
            else -> shownGames
        },
    )
    fun liveAuthority(): PlayWithAuthority = PlayWithAuthority(
        currentView, liveWords(), searchWords.isHeard, searchScope, view, reload,
        liveMeta.excludedState.value.readyFor(reload), voice.controller.captureRevision,
    )
    val renderedAuthority = remember(
        viewOccurrence, words, searchWords.isHeard, searchScope, view, reload, exclusions,
        voice.controller.captureRevision,
    ) {
        PlayWithAuthority(
            viewOccurrence, words, searchWords.isHeard, searchScope, view, reload, exclusions,
            voice.controller.captureRevision,
        )
    }
    val currentRenderedAuthority by rememberUpdatedState(renderedAuthority)
    fun liveSelection(owner: LibrarySelectionOwner, authority: PlayWithAuthority): Boolean = selecting && started &&
        liveStarted(lifecycle) && hostView.hasWindowFocus() && currentSelection() === owner &&
        owner.query.order == matchSort.order(currentQueryState != null) && authority.matches(liveAuthority()) &&
        !currentLocalOnly && playWith == null && options == null && viewing == null && batch.captured == null &&
        favoriteOpening == null && captureOpening == null
    fun startSelecting(fromOptions: Any) {
        val opening = options
        if (opening !== fromOptions || !started || !liveStarted(lifecycle) || currentSelection() == null ||
            !opening.authority.matches(liveAuthority()) || playWith != null || viewing != null ||
            favoriteOpening != null || captureOpening != null || batch.captured != null
        ) return
        options = null; platformOwner.abandonOpening(); jumpOwner.pause(); selecting = true
    }
    fun endSelecting() {
        selecting = false
        currentSelection()?.let { LibraryFavoriteWork.abandon(it); it.stop() }
        batch.dropCaptured(); captureOpening = null
    }
    BackHandler(enabled = selecting) { if (hostView.hasWindowFocus()) endSelecting() }

    val playWithHost = LibraryPlayWithHost(
        context = context, resources = resources, scope = scope, lifecycle = lifecycle,
        launcher = launcher, providerPlay = providerPlay, providerChoices = providerChoices,
        mixedRoutes = mixedRoutes, playWithSlot = playWithSlot, isRebuilding = isRebuilding,
        isStarted = { started }, isSelecting = { selecting }, liveAuthority = ::liveAuthority,
        currentGames = { currentGames }, viewingGameId = { viewing }, getMessage = { message },
        setMessage = { message = it }, setLaunchNotice = { gameLaunchNotice = it },
        onOpenPrepare = {
            voice.controller.cancel(); jumpOwner.pause(); platformOwner.abandonOpening()
            options = null; detailsReturn = null; cardReturn = null
        },
        onReturnDetails = { detailsReturn = Any() },
        onReturnCard = { id, auth -> cardReturn = CardReturn(id, auth, pageInput.value) },
    )
    val playWithController = remember(
        context, resources, scope, lifecycle, launcher, providerPlay, providerChoices, mixedRoutes, playWithSlot,
    ) { LibraryPlayWithController(playWithHost) }
    SideEffect { playWithController.host = playWithHost }
    LaunchedEffect(viewOccurrence) { playWith?.let { if (!it.authority.matches(liveAuthority())) stopPlayWith() } }

    fun showAll(replaceBrowse: Boolean = false) {
        proofSearchPreview = null; stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire(); jumpOwner.pause(); gameScopeOwner = Any(); voice.controller.cancel()
        filterTurn++; pools.retire(poolKey(liveChoice())); endSelecting()
        platformMenu = null; options = null; batch.closeOffer(); viewing = null; picking = false
        localNav.onClearRefused()
        if (replaceBrowse || view != null || letter != null) pages.release()
        view = null; letter = null; matchSort.hideLetters(); searchWords.clear()
    }
    fun reloadSameView() {
        proofSearchPreview = null; stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire(); jumpOwner.pause(); gameScopeOwner = Any(); voice.controller.cancel()
        filterTurn++; pools.retire(poolKey(liveChoice())); endSelecting()
        platformMenu = null; options = null; batch.closeOffer(); viewing = null; picking = false
        localNav.onClearRefused()
        pages.release(); reload++
    }
    fun libraryChanged() {
        proofSearchFocus = null
        SearchStabilityTrace.record { "view_invalidation reason=library-change reload=$reload genres=$genreReload" }
        val keepPicker = picking
        if (keepPicker) pickerEpoch = Any()
        if (liveChoice().collection != null) reloadSameView() else { showAll(replaceBrowse = true); reload++ }
        picking = keepPicker
    }
    fun liveProofFocusScope() = ProofSearchFocus.Scope(
        LibraryQueryContext(
            if (searchScope.games) liveWords().trim() else "", liveChoice().filter?.platformId, reload, genreReload,
        ),
        liveChoice(), gameScopeOwner, selectionRead,
    )
    fun proofChanged() {
        SearchStabilityTrace.record { "view_invalidation reason=alias-proof-change reload=$reload genres=$genreReload" }
        val before = liveProofFocusScope()
        val input = anchorInput.value
        val (wanted, picture) = captureProofContinuity(
            started = started, hasWindowFocus = hostView.hasWindowFocus(), query = query, before = before,
            choiceView = choiceView, anchor = anchor, priorFocus = proofSearchFocus, inputTurn = input,
            grid = grid, proofCardRenders = proofCardRenders,
        )
        val keepPicker = picking
        if (keepPicker) pickerEpoch = Any()
        reloadSameView()
        picking = keepPicker
        val after = liveProofFocusScope()
        proofSearchFocus = wanted?.let { ProofSearchFocus(it, after, input) }
        if (picture.isNotEmpty()) proofSearchPreview = ProofSearchPreview(after, letter, input, picture)
    }
    retireSelectedInputs = ::libraryChanged
    val unifiedSeen by AndroidGameList.unifiedPublished.collectAsState()
    var unifiedBase by remember { mutableStateOf(unifiedSeen) }
    LaunchedEffect(unifiedSeen) {
        if (unifiedSeen != unifiedBase) {
            SearchStabilityTrace.record { "source_invalidation operation=unified-publication sequence=$unifiedSeen" }
            unifiedBase = unifiedSeen; libraryChanged()
        }
    }
    fun liveFiltered(): Boolean = view != null || letter != null || liveWords().isNotBlank()
    val changes = rememberLibraryChangeWatch(
        shelf, active = !searching || searchScope.library, liveActive = { !liveResourceOnly() },
        includeCollections = choiceView.collection != null, includeGenres = true,
        scopeOwner = gameScopeOwner, liveScopeOwner = { gameScopeOwner }, filtered = ::liveFiltered,
        onProofChanged = { proofChanged() },
    ) { libraryChanged() }
    val genreInputOwned = options != null || viewing != null || batch.offered != null || batch.captured != null ||
        platformMenu != null || selecting || picking || batch.progressShown || playWith != null || coreAccess != null ||
        captureOpening != null || favoriteOpening != null || isTalkBusyOrAsking(voice.controller.talk)
    val genreRefreshDeferred = GenreRefreshPolicy.shouldDeferObserverInvalidation(
        genreInputOwned, query, retryRequested = genreRetryPending,
    )
    val warmKey = poolKey(choiceView)
    val canWarmSearch = started && choiceView == ALL_VIEW && !searching && letter == null && !lettersMode &&
        !genreInputOwned && !genreRefreshPending && !genreRetryPending && browseCurrent &&
        !pageLoading && !pageFailed && exclusions != null && (pages.countFor(browseView) ?: 0L) > 0L
    LibraryObserverAndPrewarmEffects(
        context = context, changes = changes, choiceView = choiceView, reload = reload, genreReload = genreReload,
        gameScopeOwner = gameScopeOwner, started = started, liveStartedFlag = { started },
        liveReload = { reload }, liveGenreReload = { genreReload }, liveGameScopeOwner = { gameScopeOwner },
        liveChoice = ::liveChoice, liveResourceOnly = ::liveResourceOnly, liveWords = ::liveWords,
        preparedGenreAuthority = { preparedGenreAuthority },
        onPreparedGenreAuthority = { preparedGenreAuthority = it },
        onGenreRefreshPending = { genreRefreshPending = true },
        genreRefreshPending = genreRefreshPending, genreRetryPending = genreRetryPending,
        genreRefreshDeferred = genreRefreshDeferred,
        onApplyGenreRefresh = {
            proofSearchPreview = null
            SearchStabilityTrace.record {
                "view_invalidation reason=genre-authority-refresh reload=$reload genres=$genreReload"
            }
            pools.retire(poolKey(liveChoice())); preparedGenreAuthority = null
            genreRefreshPending = false; genreRetryPending = false; genreReload++
        },
        pools = pools, warmKey = warmKey, canWarmSearch = canWarmSearch, poolKey = { poolKey(it) },
        poolRead = ::poolRead, holdsBrowseView = { pages.holds(currentBrowseView) },
        lettersShown = { lettersState.value }, collectionFence = collectionFence, onLibraryChanged = ::libraryChanged,
    )
    if (collectionProbe != null) SideEffect {
        val renderedReload = reload
        val renderedChoice = choiceView
        collectionProbe(
            LibraryCollectionBrowserProbe(
                choiceView, viewCount(), collectionFence?.proof,
                choose = ::pick, explicitAll = { pick(null) }, changed = ::libraryChanged,
                heldCurrent = {
                    renderedReload == reload && renderedChoice == liveChoice() && collectionFence?.blocked != true
                },
            ),
        )
    }
    fun liveJump(): JumpLive = JumpLive(
        started, voice.controller.captureRevision, isTalkBusyOrAsking(voice.controller.talk),
        options != null || viewing != null || batch.offered != null || platformMenu != null ||
            selecting || picking || batch.progressShown || playWith != null,
    )
    jumpOwner.configure(
        ::liveJump,
        awaitRendered = { expected -> snapshotFlow { renderedOrder }.first { it === expected } },
        scrollTo = { at -> grid.scrollToItem(at) },
        lead = { if (localShown) section.entries.size + 1 else 0 },
    )
    val cardsLead by rememberUpdatedState(if (query != null && localShown) section.entries.size + 1 else 0)
    LibraryCardReturnEffect(
        cardReturn = cardReturn, cardFocus = cardFocus, pageInput = pageInput, windowInfo = windowInfo,
        hostView = hostView, grid = grid, cardsLead = { cardsLead }, currentCards = { currentCards },
        isOwnedBase = {
            playWith == null && options == null && viewing == null && batch.offered == null && platformMenu == null &&
                !picking && !selecting && !batch.progressShown && !isTalkBusyOrAsking(voice.controller.talk) &&
                started && liveStarted(lifecycle)
        },
        liveCardReturn = { cardReturn }, liveAuthority = ::liveAuthority,
        onClear = { if (cardReturn === it) cardReturn = null },
    )
    val anchorRestore = remember { if (anchor.key != null) Any() else null }
    var anchorSettled by remember { mutableStateOf(anchorRestore == null) }
    var focusRestored by remember { mutableStateOf(false) }
    var anchorFocusKey by remember { mutableStateOf<String?>(null) }
    val anchorCardFocus = remember { FocusRequester() }
    val anchorPrimary = remember { FocusRequester() }
    val anchorReady by rememberUpdatedState(
        !localOnly && !talk.asking() && (if (query != null) {
            query is LibraryQuery.Ready &&
                (!matchSorted || order is MatchOrder.Ready || order is MatchOrder.Unavailable)
        } else browseCurrent && !pages.loading && exclusions != null),
    )
    val anchorBrowse by rememberUpdatedState(query == null)
    LibraryAnchorRestoreEffects(
        grid = grid, anchor = anchor, anchorRestore = anchorRestore, anchorSettled = { anchorSettled },
        isHeard = { searchWords.isHeard }, anchorInput = anchorInput, anchorCardFocus = anchorCardFocus,
        windowInfo = windowInfo, hostView = hostView, lifecycle = lifecycle, isStarted = { started },
        sourceKeySnapshot = { listOf(liveWords(), searchScope, liveChoice(), letter, matchSorted, matchGroup, reload) },
        isRestoreUnobstructed = {
            cardReturn == null && playWith == null && options == null && viewing == null && batch.offered == null &&
                platformMenu == null && !picking && !selecting && !batch.progressShown && !lettersMode &&
                batch.captured == null && coreAccess == null && !isTalkBusyOrAsking(voice.controller.talk)
        },
        currentCards = { currentCards }, cardsLead = { cardsLead }, anchorReady = { anchorReady },
        anchorBrowse = { anchorBrowse }, pagesState = { Triple(pages.next != null, pages.loading, pages.failed) },
        liveAuthority = ::liveAuthority, onAnchorFocusKey = { anchorFocusKey = it },
        onFocusRestored = { focusRestored = true }, onAnchorSettled = { anchorSettled = true },
    )
    val proofFocusCovered by rememberUpdatedState(genreInputOwned || message != null || gameLaunchNotice != null)
    LibraryJumpOrderEffects(
        jumpOwner = jumpOwner, orderOccurrence = orderOccurrence, matchSorted = matchSorted,
        orderedMatches = orderedMatches, primaryLocaleTag = primaryLocaleTag,
        liveJumpActive = { liveJump().active }, onRenderedOrder = { renderedOrder = it },
    )
    val jumpBlocked = !started || listening || options != null || viewing != null || batch.offered != null ||
        platformMenu != null || selecting || picking || batch.progressShown || playWith != null
    LibraryThemeViewPrivacy(
        ThemeLibraryContent(
            words, searchWords.isHeard, talk, jumpBlocked || message != null || gameLaunchNotice != null,
            currentCards, providerRows,
        ),
    )
    val filterActive = view != null || letter != null || words.isNotBlank()
    val deckBus = LocalThorDeckBus.current
    var focusedGameKey by remember { mutableStateOf<String?>(null) }
    val modalActive = (deckBus != null && deckBus.activeModal != ThorDeckModal.NONE) || platformMenu != null
    LibraryBrowserLifecycleEffects(
        landing = landing, restore = restore, jumpBlocked = jumpBlocked, listening = listening,
        filterActive = filterActive, modalActive = modalActive, deckBus = deckBus, platformOwner = platformOwner,
        jumpOwner = jumpOwner, changes = changes,
        onApplyLanding = { request ->
            showAll(replaceBrowse = true); view = request.view.takeUnless { it == ALL_VIEW }; reload++
            onLandingTaken(request)
        },
        onApplyRestore = { handed ->
            val priorView = view
            showAll(replaceBrowse = true)
            view = if (handed.libraryViewPresent) restoredView(handed) else priorView
            searchWords.restore(handed.query, handed.heard); reload++
            onRestoreTaken(handed)
        },
        onClearViewingForModal = {
            if (viewing != null) { detailsReturn = null; viewing = null; gameLaunchNotice = null }
        },
    )
    fun ownChange(change: ShelfChange, starting: LibraryChangeStamp?) {
        if (changes.ownChange(change, starting)) {
            if (liveChoice().collection != null) libraryChanged() else showAll()
        }
    }
    val shelfActionsHost = LibraryShelfActionsHost(
        context = context, resources = resources, shelf = shelf, scope = scope, lifecycle = lifecycle,
        pages = pages, changes = changes, batch = batch, isStarted = { started },
        hasPlayWith = { playWith != null }, liveAuthority = ::liveAuthority, liveChoice = ::liveChoice,
        currentGames = { currentGames }, getOptions = { options }, clearOptions = { options = null },
        isModalBlockingHide = {
            viewing != null || selecting || batch.offered != null || platformMenu != null || picking ||
                batch.progressShown
        },
        getMessage = { message }, setMessage = { message = it }, bumpReload = { reload++ },
        bumpFavoriteChanges = { favoriteChanges++ }, bumpSelectionRead = { selectionRead++ },
        onOwnChange = ::ownChange, selectionOwner = { currentSelection() }, liveSelection = ::liveSelection,
        renderedAuthority = { currentRenderedAuthority }, currentQuery = { currentQueryState },
        currentBrowseView = { currentBrowseView }, unifiedDisplayed = { unifiedDisplayed },
        collectionFence = { currentCollectionFence },
        onCollectionRefused = { checkNotNull(retireSelectedInputs).invoke() },
        isScreenScraperReady = { currentScreenScraperReady },
    )
    val shelfActions = remember(context, resources, shelf, scope, lifecycle, pages, changes, batch) {
        LibraryShelfActions(shelfActionsHost)
    }
    SideEffect { shelfActions.host = shelfActionsHost }
    fun retry() { jumpOwner.pause(); reload++; changes.retry() }
    val status = computeLibraryBrowserStatus(
        talkAsking = talk.asking(), localOnly = localOnly, query = query, exclusions = exclusions,
        exclusionsFailed = exclusionsFailed, pageFailed = pageFailed, pageLoading = pageLoading,
        shownEmpty = shownGames.isEmpty(), readFailed = readFailed, platformsTotal = platforms?.first,
        platformsFailed = platformsRead.failedFor(reload), hiddenCount = hiddenCount,
        hiddenFailed = hiddenRead.failedFor(reload), changesUnavailable = changes.unavailable,
        ordinary = ordinary, choiceView = choiceView, letter = letter,
        browseViewCount = pages.countFor(browseView),
    )
    val preview = proofSearchPreview
    val previewPicture = preview?.pictureFor(
        liveProofFocusScope(), letter, anchorInput.value, query,
        readHealthy = started && windowInfo.isWindowFocused && !proofFocusCovered && !genreRefreshPending &&
            !status.changesUnknown && changes.uncertain == null && !status.gridFailed && !status.partlyFailed,
    )
    LibraryProofSearchEffects(
        proofSearchFocus = proofSearchFocus, proofSearchPreview = proofSearchPreview, previewPicture = previewPicture,
        query = query, queryOccurrence = queryOccurrence, anchor = anchor, anchorInput = anchorInput,
        anchorReady = anchorReady, anchorSettled = anchorSettled, proofFocusCovered = proofFocusCovered,
        started = started, lifecycle = lifecycle, hostView = hostView, windowInfo = windowInfo, grid = grid,
        anchorCardFocus = anchorCardFocus, cardReturnPresent = { cardReturn != null },
        liveProofSearchFocus = { proofSearchFocus }, liveProofFocusCovered = { proofFocusCovered },
        liveAnchorSettled = { anchorSettled }, liveStartedFlag = { started },
        liveProofFocusScope = ::liveProofFocusScope, liveAuthority = ::liveAuthority,
        currentCards = { currentCards }, cardsLead = { cardsLead }, anchorFocusKey = { anchorFocusKey },
        onAnchorFocusKey = { anchorFocusKey = it }, onFocusRestored = { focusRestored = true },
        onClearProofFocus = { if (proofSearchFocus === it) proofSearchFocus = null },
        onClearProofPreview = { if (proofSearchPreview === it) proofSearchPreview = null },
        onKeyDismissPreview = {
            if (proofSearchPreview === it) { proofSearchPreview = null; proofSearchFocus = null }
        },
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < NARROW
        val cardFooterHeights = remember { HeaderUnits() }
        val sidebarPinnedHeights = remember { HeaderUnits() }
        val sidebarRowHeights = remember { HeaderUnits() }
        val sidebarCountHeights = remember { HeaderUnits() }
        val platformPanelData = LibraryPlatformPanelData(
            view, choiceView, ordinary, favorites, hiddenCount, unifiedAll, platformsRead.last?.second,
            platformsRead is LibraryRead.Unavailable, platforms != null, providerRows, arrangement, hiddenPlatformsOpen,
            matched?.size, searching, shownGames.size, viewCount(), numbers, sidebarPinnedHeights, sidebarRowHeights,
            sidebarCountHeights, pickerEpoch, { picking }, { pickerEpoch }, { started }, lifecycle,
        )
        val platformPanelActions = LibraryPlatformPanelActions(
            onPick = ::pick,
            canPickLocalPlatform = {
                ordinary || selectedPlatformsRead.readyFor(reload)?.let {
                    collectionFence?.admits(it.collection) == true
                } == true
            },
            onOpenFavoriteJobs = {
                if (started && liveStarted(lifecycle) && hostView.hasWindowFocus() &&
                    renderedAuthority.matches(liveAuthority()) && favoriteOpening == null && captureOpening == null &&
                    playWith == null && options == null && viewing == null && batch.captured == null
                ) {
                    favoriteOpening = FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId)
                    picking = false
                }
            },
            onOpenAllMenu = {
                platformOwner.abandonOpening(); jumpOwner.pause(); platformMenu = ALL_MENU; picking = false
            },
            onOpenPlatformMenu = { pid ->
                platformOwner.abandonOpening(); jumpOwner.pause(); platformMenu = pid; picking = false
            },
            onToggleHiddenPlatforms = { hiddenPlatformsOpen = !hiddenPlatformsOpen },
            onRandomGame = onRandomGame, onAndroidGames = onAndroidGames, onCollections = onCollections,
            onDiscover = onDiscover, onShortcuts = onShortcuts,
        )
        val cardsData = LibraryCardsData(
            art, coverStyle, talk, voice, message, status.partlyFailed, status.gridFailed, status.gridLoading,
            status.countsLoading, pageLoading, status.changesUnknown, changes.uncertain != null, filterActive,
            localOnly, localShown, localNav.lookupReady, section, words, selecting, selection, composedSelections,
            query, matched, matchSorted, orderedMatches, shownGames, genreSearch, lastCount, status.emptyLibraryCopy,
            favoritesOnly, hiddenOnly, status.activeOffer, view, narrow, gap, grid, numbers, previewPicture,
            proofCardRenders, cardReturn?.gameKey, cardFocus, anchor, anchorFocusKey, anchorCardFocus, anchorSettled,
            searchFirst, focusRestored, proofSearchFocus?.gameKey, renderedAuthority, viewing, cardFooterHeights,
            hostView,
        )
        val cardsActions = LibraryCardsActions(
            onCardFocus = { gameKey, isFocused, hasFocus ->
                anchor.cardFocus(gameKey, isFocused)
                if (isFocused) focusedGameKey = gameKey
                if (!hasFocus && anchorSettled && anchorFocusKey == gameKey && proofSearchFocus?.gameKey != gameKey) {
                    anchorFocusKey = null
                }
            },
            onCardOptions = { game, selectionSnapshot ->
                val owner = selection
                if (selecting && owner != null && selectionSnapshot != null && owner.snapshot == selectionSnapshot &&
                    liveSelection(owner, renderedAuthority) && currentGames.any { it === game }
                ) {
                    owner.stop(); platformOwner.abandonOpening(); jumpOwner.pause(); viewing = game.gameId.toString()
                } else if (!selecting && playWith == null && renderedAuthority.matches(liveAuthority()) &&
                    currentGames.any { it === game }
                ) {
                    platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                    options = OptionsOpening(game, renderedAuthority)
                }
            },
            onCardOpen = { game, selectionSnapshot ->
                if (playWith != null) Unit
                else if (selecting) shelfActions.toggleSelection(game, renderedAuthority, selectionSnapshot)
                else {
                    platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                    viewing = game.gameId.toString()
                }
            },
            onPlay = { game -> playWithController.play(game, renderedAuthority, PlayWithOrigin.OPTIONS, hostView) },
            onFavorite = shelfActions::favorite,
        )
        var offered by remember { mutableIntStateOf(0) }
        var platformTall by remember { mutableIntStateOf(0) }
        val keyboardShown = rememberKeyboardShown()
        val chromeGap = gap / 4
        PublishLibraryDeckState(
            deckBus = deckBus, resources = resources, platformsList = platformsRead.last?.second.orEmpty(),
            platformsKnown = platforms != null, choiceView = choiceView,
            activeCards = if (query != null) matched.orEmpty() else shownGames,
            focusedGameKey = focusedGameKey, deckViewName = platformViewName(view),
            deckTotal = if (query != null) matched?.size?.toLong() else viewCount(),
            words = words, favoritesCount = favorites, lettersMode = lettersMode,
            platformViewName = { platformViewName(it) },
            onOpenGame = { g ->
                if (playWith == null && !selecting) {
                    platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                    viewing = g.gameId.toString()
                }
            },
            onPlayGame = { g -> playWithController.play(g, renderedAuthority, PlayWithOrigin.OPTIONS, hostView) },
            onSelectAll = { pick(null) },
            onSelectFavorites = {
                pick(PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, choiceView.collection))
            },
            onSelectPlatform = { pid ->
                pick(
                    PlatformLibraryView(
                        LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(pid), choiceView.collection,
                    ),
                )
            },
            onClearSearch = { setWords(""); letter = null },
            onToggleLetters = {
                if (lettersMode) {
                    jumpOwner.pause(); matchSort.hideLetters(); letter = null
                } else {
                    platformOwner.abandonOpening(); preparePool(); if (query == null) setWords("")
                    matchSort.showLetters()
                }
            },
            onOpenRandom = onRandomGame, onOpenCollections = onCollections, onOpenDiscover = onDiscover,
            onOpenAndroidGames = onAndroidGames, onOpenShortcuts = onShortcuts,
        )
        LibraryBrowserViewportShell(
            theme = theme, narrow = narrow, gap = gap, chromeGap = chromeGap, keyboardShown = keyboardShown,
            activeOffer = status.activeOffer, publishedEmptyLibrary = status.publishedEmptyLibrary,
            wordsBlank = words.isBlank(),
            lettersMode = lettersMode, selecting = selecting, picking = picking,
            hasActiveBatchStrip = run != null && !batch.progressShown,
            offeredHeight = offered, platformTall = platformTall,
            cardFooterHeights = cardFooterHeights, sidebarPinnedHeights = sidebarPinnedHeights,
            sidebarRowHeights = sidebarRowHeights, sidebarCountHeights = sidebarCountHeights,
            anchor = anchor, anchorSettled = anchorSettled, anchorFocusKey = anchorFocusKey,
            anchorPrimary = anchorPrimary, pageInput = pageInput, anchorInput = anchorInput,
            hasPlayWith = { playWith != null }, onDismissProofPreview = { proofSearchPreview = null },
            onVoiceDown = { platformOwner.abandonOpening(); jumpOwner.pause(); preparePool(); voice.down() },
            onVoiceUp = { voice.controller.release() }, onStepLetter = ::step, onOpenFolders = onOpenFolders,
            onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings,
            platformPanelData = platformPanelData, platformPanelActions = platformPanelActions,
            cardsData = cardsData, cardsActions = cardsActions,
            topChrome = {
                LibraryTopChrome(
                    theme = theme, chromeGap = chromeGap, lettersMode = lettersMode, query = query,
                    matchGroup = matchGroup, letter = letter, orderedMatches = orderedMatches,
                    lettersWithGames = lettersWithGames, narrow = narrow, words = words, talk = talk,
                    voice = voice, searchFirst = searchFirst, matchSorted = matchSorted,
                    matchedNotEmpty = !matched.isNullOrEmpty(), order = order, view = view,
                    viewCount = viewCount(), numbers = numbers,
                    onHideLetters = { jumpOwner.pause(); matchSort.hideLetters(); letter = null },
                    onPickLetter = { key ->
                        if (query != null) { matchSort.choose(key); jumpOwner.jump(key, queryOccurrence) }
                        else { stopPlayWith(); letter = if (letter == key) null else key; setWords("") }
                    },
                    onFocusSearch = { preparePool() },
                    onShowLetters = {
                        platformOwner.abandonOpening(); preparePool(); if (query == null) setWords("")
                        matchSort.showLetters()
                    },
                    onSubmitSearch = localNav.onSubmit,
                    onEditWords = { setWords(it); if (it.isNotBlank()) letter = null },
                    onRestoreRanking = { matchSort.ranking(); jumpOwner.pause() },
                    onPlatformHeight = { platformTall = it },
                    onOpenPlatformPicker = {
                        if (!picking) {
                            platformOwner.abandonOpening(); jumpOwner.pause(); pickerEpoch = Any(); picking = true
                        }
                    },
                )
            },
            footerChrome = {
                val selectionAllCount = when {
                    localOnly -> null
                    query != null -> matched?.size?.toLong()
                    else -> viewCount()?.takeIf { exclusions != null }
                }
                LibraryFooterChrome(
                    theme = theme, offer = status.activeOffer, publishedEmptyLibrary = status.publishedEmptyLibrary,
                    choiceView = choiceView, selecting = selecting, selection = selection,
                    renderedAuthority = renderedAuthority, selectionAllCount = selectionAllCount,
                    numbers = numbers, narrow = narrow, screenScraperReady = screenScraperReady, run = run,
                    showProgress = batch.progressShown, selectedFreeArt = selectedFreeArt,
                    selectedFreeArtLabel = selectedFreeArtLabel, matchedCount = matched?.size,
                    searching = searching, shownGamesCount = shownGames.size, viewTotal = viewCount(),
                    keyboardShown = keyboardShown, liveSelection = ::liveSelection,
                    canOpenFavoriteJobs = { at ->
                        at === renderedAuthority && started && hostView.hasWindowFocus() &&
                            renderedAuthority.matches(liveAuthority()) && favoriteOpening == null &&
                            captureOpening == null
                    },
                    canEndSelecting = { at ->
                        val owner = selection
                        val token = owner?.token ?: renderedAuthority
                        at === token && currentSelection() === owner && selecting && started &&
                            hostView.hasWindowFocus() && renderedAuthority.matches(liveAuthority())
                    },
                    onOfferedHeight = { offered = it }, onOpenFolders = onOpenFolders,
                    onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings, onPick = ::pick,
                    onRetry = ::retry, onShowBatchProgress = { batch.started() },
                    onCapture = shelfActions::captureSelection,
                    onOpenFavoriteJobs = {
                        selection?.let { LibraryFavoriteWork.abandon(it) }
                        favoriteOpening = FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId)
                    },
                    onOpenCaptureHistory = { owner ->
                        captureOpening = CaptureHistoryOpening(Any(), owner, renderedAuthority)
                    },
                    onEndSelecting = ::endSelecting,
                )
            },
        )
        LibraryPlayWithOverlaysHost(
            theme = theme, art = art, controller = playWithController, playWithSlot = playWithSlot,
            playWithForValue = playWithFor.value, lifecycle = lifecycle, started = started,
            renderedAuthority = renderedAuthority, liveAuthority = ::liveAuthority,
            currentGames = currentGames, liveCurrentGames = { currentGames },
            viewing = viewing, liveViewing = { viewing }, detailsReturn = detailsReturn,
            gameLaunchNotice = gameLaunchNotice, options = options, hiddenOnly = hiddenOnly,
            canStartSelecting = selection != null && !selecting,
            onCloseViewing = { detailsReturn = null; viewing = null; gameLaunchNotice = null },
            onFavorite = shelfActions::favorite,
            onDismissOptions = { if (options === it) options = null },
            onStartSelecting = ::startSelecting,
            onHideFromOptions = shelfActions::hideFromOptions,
            onCoreAccessMessage = { message = resources.getString(it) },
        )
        platformMenu?.let { id ->
            LibraryPlatformMenuModal(
                theme = theme, context = context, resources = resources, scope = scope, numbers = numbers, id = id,
                reload = reload, exclusions = exclusions, excluded = liveMeta.excludedState.value,
                choiceView = choiceView,
                liveChoice = ::liveChoice, collectionFence = collectionFence,
                platformsList = platformsRead.last?.second.orEmpty(), arrangement = arrangement, batch = batch,
                screenScraperReady = screenScraperReady, shelf = shelf, changes = changes, onOwnChange = ::ownChange,
                onMessage = { message = it }, onTransientMessage = ::showTransientMessage, onReload = { reload++ },
                onRescanStarted = { rescanWatch = it }, onDismiss = { platformMenu = null },
            )
        }
        LibraryBatchModalsHost(
            theme = theme, context = context, resources = resources, numbers = numbers, batch = batch,
            batchOffer = batch.offered, capturedOffer = batch.captured, screenScraperReady = screenScraperReady,
            selectedFreeArtLabel = selectedFreeArtLabel, run = run, showProgress = batch.progressShown,
            allowCaptured = { offeredItem ->
                batch.captured === offeredItem && currentSelection() === offeredItem.owner && selecting && started &&
                    liveStarted(lifecycle) && offeredItem.authority.matches(liveAuthority()) && playWith == null &&
                    options == null && viewing == null && captureOpening == null
            },
            onEndSelecting = ::endSelecting, onMessage = { message = it },
        )
        LibrarySecondaryModalsHost(
            theme = theme, shelf = shelf, lifecycle = lifecycle, intro = intro, onDismissIntro = { intro = null },
            favoriteOpening = favoriteOpening, captureOpening = captureOpening,
            liveFavoriteAllowed = { opening ->
                favoriteOpening === opening && playWith == null && options == null && viewing == null &&
                    batch.captured == null && captureOpening == null
            },
            liveCaptureAllowed = { opening ->
                captureOpening === opening && currentSelection() === opening.owner && selecting &&
                    opening.authority.matches(liveAuthority()) && favoriteOpening == null && playWith == null &&
                    options == null && viewing == null && batch.captured == null
            },
            onCloseFavorite = { if (favoriteOpening === it) { favoriteOpening = null; selectionRead++ } },
            onCloseCapture = { if (captureOpening === it) { captureOpening = null; selectionRead++ } },
            narrow = narrow, picking = picking, pickerEpoch = pickerEpoch,
            platformPanelData = platformPanelData, platformPanelActions = platformPanelActions,
            onDismissPicker = { picking = false },
        )
    }
}
