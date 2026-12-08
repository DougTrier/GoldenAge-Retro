/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.storage.keptCopiesOffered
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.combinedClickable
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import android.content.Context
import androidx.compose.ui.semantics.role
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectTapGestures
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import com.goldenageretro.theme.TypeRole
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchStrip
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySearchRead
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollectionScopeProof
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfPlatform
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import java.text.NumberFormat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The return surface recorded with a launch from the browser (IMPLEMENTATION-BASELINE-55). */
internal const val RETURN_LIBRARY = "library"

/** The card grid's test tag. */
internal const val BROWSER_GRID = "browser-grid"

/**
 * The game browser (IMPLEMENTATION-BASELINE-55, the approved C27 adaptation): the platforms sidebar with counts, and the
 * game cards two to a row, loading more as the list scrolls. Favorites is pinned first in the sidebar. Both lists scroll; the
 * rest of the page does not (INV-175). Counts and cards leave out hidden games and games from a removed folder (INV-181)
 * or an unticked subfolder (INV-267).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LibraryBrowser(theme: Theme,
    // Random game (IMP-26.04): opened from the platform list; null leaves the row out (callers without the shell).
    onRandomGame: (() -> Unit)? = null,
    onAndroidGames: (() -> Unit)? = null,
    onCollections: (() -> Unit)? = null,
    onDiscover: (() -> Unit)? = null,
    onShortcuts: (() -> Unit)? = null,
    // A navigation Back's origin words and scope (baseline 248), taken once as this page's starting values; never an
    // action, a capture or a held input.
    restore: LocalReturn? = null, landing: PlatformLibraryRequest? = null,
    onLandingTaken: (PlatformLibraryRequest) -> Unit = {},
    // Acknowledges the exact handed-back origin once it is actually applied (254 R1, Returned correction); the shell
    // (root-wired) clears the origin only on real application, never on a guessed frame delay. Default retains callers.
    onRestoreTaken: (LocalReturn) -> Unit = {},
    collectionProbe: ((LibraryCollectionBrowserProbe) -> Unit)? = null,
    // Wiring-test hooks only (baseline 537): the hold's real permission, recognizer and input checks by default.
    talkHooks: TalkHooks? = null,
    onOpenEmulators: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenFolders: () -> Unit) {
    val context = LocalContext.current
    val shelf = remember { LibraryShelf.open(context) }
    var intro by remember { mutableStateOf<android.net.Uri?>(null) }
    val art = remember { GameArt.shared(context) }
    val coverStyle = rememberCoverStyle()
    val launcher = remember { GameLauncher.open(context) }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    // The Library's single current Title A–Z order and jump request (255 C3): one owned order job and one owned one-shot
    // jump request, each bound to an immutable source identity and invalidated synchronously at every event and
    // lifecycle boundary. It retains the current admitted projection in memory and saves no match list or heard words.
    val jumpOwner = remember(scope) { JumpOrderOwner(scope) }
    // The page's started state, by the existing Voice/Platform lifecycle pattern (frozen Voice unchanged): a stop
    // cancels the order and drops a pending jump at once, synchronously in the observer, not only through an effect key,
    // and disposal does the same, so a resume never replays obsolete sort/jump work (baseline 255 C3).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Step 4 of docs/plans/UNIFIED-LIBRARY-UI.md: Play on a card with no local file starts its provider.
    val providerPlay = remember { UnifiedProviderPlay(context) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) } }
    val providerChoices = remember(context) { ProviderPlayWithStore(context) }
    val mixedRoutes = remember(context) { MixedGameRoutes(context) }
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    // The game whose Play with was open from its view, saved with the screen: a view rebuilt by Android (a rotation, dark
    // mode, font size) opens it again through openPlayWith, with fresh authority, never the old sheet (INV-659).
    val playWithFor = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // The one Play with sheet (baseline 260), memory only. While it is open it owns input: nothing underneath opens,
    // plays, favourites, hides, jumps or listens. It, that reopen note and the hand-over to the cores folder picker
    // keep their rules in one holder (INV-869).
    val playWithSlot = remember(playWithFor) { LibraryPlayWithSlot<LibraryCoreAccess>(playWithFor) }
    val playWith by playWithSlot::sheet
    val isRebuilding = rebuilding()
    val coreAccess by playWithSlot::coreAccess
    var favoriteOpening by remember { mutableStateOf<FavoriteJobsOpening?>(null) }
    var captureOpening by remember { mutableStateOf<CaptureHistoryOpening?>(null) }
    // Fresh, opaque focus-return requests (260 C3): one per close, to the details' Play with action or to the exact card
    // the options were opened from; a stop, a new modal or view, a newer request, the window lost after it was owned, or
    // any explicit input on the page since the request ([pageInput]) cancels them.
    var detailsReturn by remember { mutableStateOf<Any?>(null) }
    var cardReturn by remember { mutableStateOf<CardReturn?>(null) }
    val pageInput = remember { InputTurn() }
    val anchor = rememberSaveable(saver = LibraryGridAnchor.Saver) { LibraryGridAnchor() }
    // Explicit input only, so Compose's own focus movement during a new search cannot cancel a focus return.
    val anchorInput = remember { InputTurn() }
    var proofSearchFocus by remember { mutableStateOf<ProofSearchFocus?>(null) }
    var proofSearchPreview by remember { mutableStateOf<ProofSearchPreview?>(null) }
    val proofCardRenders = remember { mutableMapOf<String, ProofCardRender>() }
    // Retires the sheet at once (a stop, disposal, or a change of words, scope, platform view or letter): unsent work is
    // cancelled; a handoff Android already accepted keeps finishing so its acknowledgment is still reported
    // (retireBeforeDispatch false). Nothing reopens or replays on resume, and no focus return follows.
    fun stopPlayWith(keepCoreAccess: Boolean = false) {
        playWithSlot.stop(keepCoreAccess, isRebuilding()) { launcher.retireBeforeDispatch() }
    }
    DisposableEffect(lifecycle, jumpOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                started = false; jumpOwner.stop(); stopPlayWith(keepCoreAccess = true); detailsReturn = null; cardReturn = null
                proofSearchFocus = null
                proofSearchPreview = null
            }
            if (event == Lifecycle.Event.ON_START) started = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); jumpOwner.stop(); stopPlayWith() }
    }
    // The one temporary Library view (254 R1): its exact choice scope and nullable platform membership, null for All.
    // No sentinel string stands for a view, so a stored platform key spelled like one can never be taken for it.
    var view by rememberSaveable(stateSaver = PlatformLibraryView.Saver) { mutableStateOf(restoredView(restore)) }
    fun liveChoice(): PlatformLibraryView = view ?: ALL_VIEW
    val choiceView = liveChoice()
    val platformOwner = remember { PlatformSearchOwner() }
    // Favorites is the sidebar's first row, always on top (Doug, 2026-09-27), in place of a Favorites tab.
    val favoritesOnly = choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE
    // Hidden games have their own row at the end of the sidebar, shown while any are hidden, to bring them back.
    val hiddenOnly = choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN
    // The game options dialog open now: one exact opening per press (260 C4), with the authority its card was rendered
    // under; its actions act only for this very opening.
    var options by remember { mutableStateOf<OptionsOpening?>(null) }
    // The game view open over the list, by game; the list stays where it was behind it (Doug: "a way to return").
    var viewing by rememberSaveable { mutableStateOf<String?>(null) }
    var favoriteChanges by remember { mutableStateOf(0) }
    // The JUMP letter the list starts from (null: the top), and the typed search words (baseline 55, slice B).
    var letter by rememberSaveable(view) { mutableStateOf<String?>(null) }
    // Typed words survive recreation as before; heard words live in memory only and never reach saved state, also when
    // a navigation Back hands them back (baseline 248 C1). The words shown and searched are the heard ones, if any.
    val typedWords = rememberSaveable { mutableStateOf(restore?.takeIf { !it.heard }?.query.orEmpty()) }
    val heardMemory = rememberHeardQueryMemory()
    val searchWords = remember(typedWords, heardMemory) { LibrarySearchWords(typedWords, heardMemory.words) }
    val words = searchWords.words
    /** The words in force now, read live (for checks made after a suspension or at a press). */
    fun liveWords(): String = searchWords.words
    // A resource-only scope transition retires change reads immediately, even if it returns before another frame.
    // Owner397: the Library field searches games; the left-hand platform selection supplies its only category scope.
    // Explicit navigation is handled separately below, never as incidental pages/settings/help search results.
    val searchScope = LocalSearchScope.GAMES
    var gameScopeOwner by remember { mutableStateOf(Any()) }
    // A change of the words keeps their provenance: an edit of heard words stays heard, in memory, until the field is
    // cleared; clearing, a letter or a step clears both.
    fun setWords(text: String) {
        // New words replace the view a Play with sheet was opened under (260 C2): it retires at once, before any frame,
        // and no older focus return may land on the new view.
        stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire()
        // A newer search is about to be acted on: retire a pending jump at once, before its order can arrive (255 C3).
        jumpOwner.pause()
        val wasLocalOnly = liveWords().isNotBlank() && !searchScope.games
        proofSearchFocus = null
        proofSearchPreview = null
        searchWords.edit(text)
        if (wasLocalOnly != (liveWords().isNotBlank() && !searchScope.games)) gameScopeOwner = Any()
    }
    // On a navigation Back the search field is a controller's starting point, where the words were (baseline 248 C1).
    val searchFirst = remember { restore != null }
    // What the search looks through (baseline 248): All by default; Games alone is today's game search; Pages,
    // Settings and Help look up only Goldenage's own places and never search games, the catalog or storage. Part of the
    // session filter, so it survives rotation and recreation with the typed words it scopes (baseline 250).
    val searching = words.isNotBlank()
    val localOnly = searching && !searchScope.games
    /** True while a pages, settings or help search is in force, read live (baseline 248 C2). */
    fun liveLocalOnly(): Boolean = liveWords().isNotBlank() && !searchScope.games
    fun liveResourceOnly(): Boolean = liveWords().isNotBlank() && !searchScope.library
    // Retry and every saved change read again with a new number (baseline 245): only reads made for it count.
    var reload by remember { mutableStateOf(0) }
    // Capture bookkeeping advances the shared revision without changing the logical query or its saved sort/scroll.
    var selectionRead by remember { mutableIntStateOf(0) }
    val favoritesKey = reload to favoriteChanges
    // Within a ready game query the alphabet sorts the whole match list Title A–Z and jumps to a group's first match,
    // instead of clearing the words to browse a broader library (baseline 255). These small scalars survive recreation
    // like [letter]; a new source — different words, scope, view, or a fresh read (Retry, reload, a library change and so
    // new exclusions) — retires the sort back to the relevance ranking (255 C2), aligning the reset with the search
    // source occurrence, not words/scope/view alone. Only the # / A–Z scalar is saved, never heard words or a match
    // list. [matchSorted] is whether Title A–Z is shown in place of the ranking; [matchGroup] is the chosen group.
    val sortedState = rememberSaveable(words, searchScope, choiceView, reload) { mutableStateOf(false) }
    val groupState = rememberSaveable(words, searchScope, choiceView, reload) { mutableStateOf<String?>(null) }
    // The one-shot, memory-only jump request lives in [jumpOwner] (255 C3): never saved, bound to an immutable source
    // identity and the capture revision live when issued, so a restored or resumed page keeps the chosen sort but never
    // replays a jump, and a stale jump can never land in a new query's order.
    val lettersState = rememberSaveable { mutableStateOf(false) }
    // The sort, the group and the letters row, with their rules (INV-869); remade when a new source retires them.
    val matchSort = remember(sortedState, groupState, lettersState) {
        LibraryMatchSort(sortedState, groupState, lettersState)
    }
    val matchSorted by matchSort::titleOrder
    val matchGroup by matchSort::chosenGroup
    val lettersMode by matchSort::lettersShown
    // A pages, settings or help search reads no games, catalog or storage (baseline 248 C2). Until the page has shown a
    // scope with games, its library readers are not composed at all; afterwards, while such a search is in force, they
    // keep the key of the last read made with games, so no new query starts. Their values only count for the current
    // reload, so a reload meanwhile leaves them unknown, never stale, until the search ends.
    var gamesShown by remember { mutableStateOf(!localOnly) }
    var gameReload by remember { mutableIntStateOf(reload) }
    var gameFavoriteChanges by remember { mutableIntStateOf(favoriteChanges) }
    SideEffect {
        if (!localOnly) {
            gamesShown = true
            gameReload = reload
            gameFavoriteChanges = favoriteChanges
        }
    }
    val readKey = if (localOnly) gameReload else reload
    // The exact collection in force (289): null is the ordinary Library, whose reads, keys and counts stay exactly as
    // before. A selected collection reads its own scoped metadata only; a global count never stands in for it.
    val selectedCollection = choiceView.collection
    val ordinary = selectedCollection == null
    // Only selected scopes add this small read fence, not another navigation owner or observer.
    val collectionFence = remember(choiceView) { selectedCollection?.let { LibraryCollectionInputFence(it) } }
    var retireSelectedInputs: (() -> Unit)? = null
    // Each read says whether it is still reading, read or unreadable (baseline 245): a failure is never a zero count or
    // an empty set of removed and unticked folders' games.
    val ordinaryPlatformsRead by rememberGameRead(gamesShown && ordinary, readKey) { shelf.platforms() }
    val ordinaryFavoritesRead by rememberGameRead(gamesShown && ordinary,
        readKey to if (localOnly) gameFavoriteChanges else favoriteChanges) { favoriteMetadata1211(context, shelf, null) }
    val ordinaryHiddenRead by rememberGameRead(gamesShown && ordinary, readKey) { shelf.hidden() }
    val selectedPlatformsRead by androidx.compose.runtime.key(selectedCollection) {
        rememberGameRead(gamesShown && !ordinary && !localOnly, readKey) {
            LibrarySearchInput.platforms(context, LibraryBrowseScope.LIBRARY_VISIBLE, collection = selectedCollection)
                as? LibraryPlatformRead.Ready ?: error("Selected platform metadata unavailable")
        }
    }
    val selectedFavoritesRead by androidx.compose.runtime.key(selectedCollection) {
        rememberGameRead(gamesShown && !ordinary && !localOnly,
            readKey to if (localOnly) gameFavoriteChanges else favoriteChanges) {
            favoriteMetadata1211(context, shelf, selectedCollection)
        }
    }
    val selectedHiddenRead by androidx.compose.runtime.key(selectedCollection) {
        rememberGameRead(gamesShown && !ordinary && !localOnly, readKey) {
            LibrarySearchInput.platforms(context, LibraryBrowseScope.LOCAL_HIDDEN, collection = selectedCollection)
                as? LibraryPlatformRead.Ready ?: error("Selected hidden metadata unavailable")
        }
    }
    val firstSelectedProof = selectedPlatformsRead.readyFor(readKey)?.collection
        ?: selectedFavoritesRead.readyFor(readKey to gameFavoriteChanges)?.second
        ?: selectedHiddenRead.readyFor(readKey)?.collection
    SideEffect { if (!liveResourceOnly() && started) firstSelectedProof?.let { collectionFence?.admit(it) } }
    val platformsRead = if (ordinary) ordinaryPlatformsRead else selectedPlatformsRead.mapCollectionRead(collectionFence) {
        it.summary.visibleCount to it.groups.sortedWith(compareByDescending<com.goldenageretro.persistence.LibraryPlatformGroup> { group -> group.games }
            .thenBy { group -> group.platformId }).map { group -> ShelfPlatform(group.platformId, group.games) }
    }
    val favoritesRead = (if (ordinary) ordinaryFavoritesRead else selectedFavoritesRead).mapFavoriteCount1211(collectionFence)
    val hiddenRead = if (ordinary) ordinaryHiddenRead else selectedHiddenRead.mapCollectionRead(collectionFence) { it.summary.visibleCount }
    val excluded by rememberGameRead(gamesShown, readKey) {
        LibraryBrowseCatalog.open(context).let { c -> try { c.outOfViewGames() } finally { c.close() } }
    }
    val platforms = platformsRead.readyFor(reload)
    // Step 3 of docs/plans/UNIFIED-LIBRARY-UI.md: each provider with games has a row of its own under the retro
    // platforms (a reserved key, never a stored platform key). The kept lists sync on their own job first (INV-551).
    // The same read's total is what All platforms shows (INV-609): the retro rows count local games only, while All lists
    // the unified index, other apps' games included. Null until read or when refused, so no number shows, never a short one.
    val unifiedSidebar by produceState(emptyList<Pair<String, Long>>() to (null as Long?), reload, selectedCollection) {
        UnifiedListedGames.start(context)
        value = withContext(Dispatchers.IO) {
            val read = com.goldenageretro.persistence.UnifiedLibraryGroups.read(context, collection = selectedCollection)
            UnifiedProviderRows.of(read) to UnifiedProviderRows.allGames(read)
        }
    }
    val providerRows = unifiedSidebar.first
    val unifiedAll = unifiedSidebar.second
    val favorites = favoritesRead.readyFor(favoritesKey)
    val hiddenCount = hiddenRead.readyFor(reload)
    val exclusions = excluded.readyFor(reload)
    val exclusionsFailed = excluded.failedFor(reload)
    val readFailed = platformsRead.failedFor(reload) || favoritesRead.failedFor(favoritesKey) ||
        hiddenRead.failedFor(reload) || exclusionsFailed
    // The grid's pages, each value only for the browse occurrence it was read for (baseline 245 C1; INV-869).
    val pages = remember { LibraryBrowsePages<BrowseView>() }
    var message by remember { mutableStateOf<String?>(null) }
    var transientNotice by remember { mutableStateOf<TransientNotice?>(null) }
    var transientNonce by remember { mutableIntStateOf(0) }
    fun showTransientMessage(text: String) {
        message = text
        transientNonce++
        transientNotice = TransientNotice(transientNonce, text)
    }
    var rescanWatch by remember { mutableStateOf<RescanWatch?>(null) }
    val scanRunning by ScanSession.running.collectAsState()
    val scanFinished by ScanSession.finished.collectAsState()
    LaunchedEffect(scanFinished, scanRunning, rescanWatch) {
        val watch = rescanWatch ?: return@LaunchedEffect
        val done = scanFinished
        if (done != null && done.sequence > watch.startSequence) {
            rescanWatch = null
            val next = when (done.status) {
                is LibraryScanStatus.UpToDate ->
                    if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_up_to_date)
                    else resources.getString(R.string.batch_rescan_up_to_date, watch.label)
                is LibraryScanStatus.Published,
                LibraryScanStatus.UpdatedViewPending ->
                    if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_done)
                    else resources.getString(R.string.batch_rescan_done, watch.label)
                LibraryScanStatus.Stopped -> null
                LibraryScanStatus.Busy,
                LibraryScanStatus.BackgroundBusy ->
                    resources.getString(R.string.batch_rescan_running)
                else ->
                    if (watch.allPlatforms) resources.getString(R.string.batch_rescan_all_failed)
                    else resources.getString(R.string.batch_rescan_failed, watch.label)
            }
            if (next != null) {
                showTransientMessage(next)
            } else if (message == watch.startedMessage) {
                message = null
            }
        } else if (!scanRunning) {
            // Defensive fallback if the scan ended without publishing a finish event.
            rescanWatch = null
            if (message == watch.startedMessage) message = null
        }
    }
    LaunchedEffect(transientNotice) {
        val notice = transientNotice ?: return@LaunchedEffect
        delay(RESCAN_MESSAGE_MS)
        if (message == notice.text) message = null
        if (transientNotice == notice) transientNotice = null
    }
    var gameLaunchNotice by remember { mutableStateOf<LibraryLaunchNotice?>(null) }
    // The cards' source: the unified index (docs/plans/UNIFIED-LIBRARY-UI.md, step 7).
    val catalog = remember(choiceView, letter, reload, selectionRead) { mutableStateOf<com.goldenageretro.persistence.LibraryPageSession?>(null) }
    DisposableEffect(catalog) { onDispose { catalog.value?.close() } }
    // This composition's browse view (baseline 245 C1): a new occurrence as soon as its exact view, letter, reload or
    // exclusions are replaced, also when an earlier one comes back, before any effect has run.
    val browseView = remember(choiceView, letter, reload, exclusions, selectionRead) { BrowseView(letter, reload, exclusions, choiceView) }
    // The game search and a go-to's title check read pages.neverBuiltAt as an empty library, never as a failed read.
    // The authority stays with the actual page occurrence which supplied the cards, never a later metadata read.
    var unifiedDisplayed by remember { mutableStateOf<Pair<BrowseView, com.goldenageretro.persistence.UnifiedLibrarySummary>?>(null) }
    fun accept(view: LibraryBrowseView, into: BrowseView) {
        into.exclusions ?: return
        when (pages.accept(view, into, into.reload) { collectionFence?.admit(it.collection) ?: true }) {
            LibraryBrowsePages.Accepted.CollectionRefused ->
                if (collectionFence?.invalidate() == true) checkNotNull(retireSelectedInputs).invoke()
            LibraryBrowsePages.Accepted.Added -> {
                (view as? LibraryBrowseView.Page)?.summary?.unified?.let { unifiedDisplayed = into to it }
            }
            LibraryBrowsePages.Accepted.LetterMissing -> {
                message = resources.getString(R.string.browser_no_letter, letter.orEmpty())
                letter = null
            }
            else -> Unit
        }
    }

    // A browse view replaced while a pages, settings or help search is in force is read only once that search ends
    // (baseline 248 C2): no catalog is opened and no page is read for it meanwhile.
    var browseHeld by remember { mutableStateOf<BrowseView?>(null) }
    var browseResume by remember { mutableIntStateOf(0) }
    LaunchedEffect(localOnly) {
        if (!localOnly && browseHeld != null) {
            browseHeld = null
            browseResume++
        }
    }
    LaunchedEffect(catalog, browseView, browseResume) {
        val into = browseView
        if (liveLocalOnly()) {
            browseHeld = into
            return@LaunchedEffect
        }
        pages.begin(into)
        val ids = into.exclusions
        // Unknown removed or unticked folders gate the list (baseline 245): it waits for them, or says they cannot be
        // read, and never shows games that may have been taken out.
        if (ids == null) {
            catalog.value?.close(); catalog.value = null
            pages.loading = false
            return@LaunchedEffect
        }
        pages.loading = true
        // 191 C1/C2: the old session is retired before this read suspends, so a page read still on it can no longer
        // reach this view; this read then owns the view while its effect is live and its session is the held one
        // (before a session exists, the effect alone: a genuine open failure still says "can't be read").
        restartRead(catalog, close = { it.close() },
            open = { withContext(Dispatchers.IO) { com.goldenageretro.persistence.LibraryPages.open(context) } },
            read = { opened ->
                withContext(Dispatchers.IO) { opened.first(into.choice.scope, into.choice.filter, into.letter, into.choice.collection) }
            }, publish = { accept(it, into) }, fail = { pages.failed = true }, settle = { pages.loading = false })
    }
    // What every consumer of the list uses (baseline 245 C1): the held games, their loading and failure only for the
    // current occurrence; for a newer one, nothing old to show or act on until its own read fills it.
    val browseCurrent = pages.holds(browseView)
    val shownGames: List<LibraryGamePreview> = pages.shown(browseView)
    val pageLoading = pages.loadingFor(browseView)
    val pageFailed = pages.failedFor(browseView)
    /**
     * The count of exactly the view in force (254 R1): this browse occurrence's own page summary, from the same pinned
     * read as its cards; while that is unread, the sidebar's count for a plain view (All, Favorites, Hidden, one platform
     * or unclassified); for a scope with a platform, such as Hidden · No system yet, nothing until its own read. Never
     * the whole platform's count standing in for a narrower view.
     */
    fun viewCount(): Long? = pages.countFor(browseView) ?: when {
        view == null && ordinary -> unifiedAll
        view == null || view == PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null, view?.collection) -> platforms?.first
        choiceView.scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE && choiceView.filter == null -> favorites
        choiceView.scope == LibraryBrowseScope.LOCAL_HIDDEN && choiceView.filter == null -> hiddenCount
        choiceView.scope == LibraryBrowseScope.LIBRARY_VISIBLE && choiceView.filter != null -> platforms?.second?.let { list ->
            list.firstOrNull { it.platformId == choiceView.filter.platformId }?.games ?: 0L
        }
        else -> null
    }
    // Prepare one scoped pool and reuse it for this exact view, reload and genre authority (baseline 245).
    // Idle default Library prewarms below. A deliberate search can start or join the same work sooner.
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
        Triple(at, Triple(load, selectionRead, artRevision), genres)
    DisposableEffect(pools, choiceView, reload, genreReload, selectionRead, artRevision) {
        val owned = poolKey(choiceView)
        onDispose {
            SearchStabilityTrace.record { "pool_retired reason=pool-key-disposed reload=${owned.second.first} genres=${owned.third} previous=${pools.stateFor(owned)}" }
            pools.retire(owned)
        }
    }
    // The pool's own producer is the charged operation (baseline 277): its scoped read and pool preparation hold one
    // shared background slot. Consumers awaiting the pool hold none, so no waiter is charged and no permit nests; at
    // capacity the preparation fails like any unreadable one and its consumers say unavailable, never an empty Ready.
    fun poolRead(at: PlatformLibraryView, operation: String = "selection", request: Long = 0L): suspend () -> ShelfSearch = {
        val id = SearchStabilityTrace.id()
        SearchStabilityTrace.record { "pool_start component=LibraryBrowser operation=$operation request=$request pool=$id" }
        try {
            val input = LibraryBackgroundWork.run { readSearchView(context, at) }
            SearchStabilityTrace.record { "pool_complete pool=$id generation=${input.authority.generation} head=${input.summary.stamp.indexId}" }
            ShelfSearch(input, id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            SearchStabilityTrace.record { "pool_cancelled pool=$id request=$request" }
            throw cancelled
        }
    }
    // Only once the exclusions are known; a read that failed is read again by the next search.
    fun preparePool() {
        // A pages, settings or help search reads no games (baseline 248).
        if (!searchScope.games) return
        if (exclusions == null) return
        val at = liveChoice()
        pools.prepare(poolKey(at), poolRead(at,"search-entry"))
    }
    // Advanced by Show all (baseline 250 C1): a search or letters read begun before it publishes nothing after it, even
    // before the next composition replaces its occurrence.
    var filterTurn by remember { mutableIntStateOf(0) }
    // Games are searched only in a scope that includes them; otherwise there is no game search at all (baseline 248).
    val queryContext = LibraryQueryContext(if (searchScope.games) words.trim() else "", choiceView.filter?.platformId, reload, genreReload)
    // A new occurrence for every replaced search (baseline 245 C1), so an older answer never returns with its words.
    val queryOccurrence = remember(queryContext, exclusions, choiceView, selectionRead, artRevision) {
        QueryOccurrence(queryContext)
    }
    val searched by produceState<LibraryQuery?>(null, queryOccurrence) {
        val asked = queryOccurrence
        val sought = asked.context
        val turn = filterTurn
        if (sought.words.isEmpty()) { value = null; return@produceState }
        SearchStabilityTrace.record { "request_start request=${asked.traceId} previous=${value?.javaClass?.simpleName} reload=${sought.reload} genres=${sought.genres}" }
        value = LibraryQuery.Loading(asked)
        if (BuildConfig.DEBUG) FilterVerificationProbe.current?.awaitQuery()
        // Words heard by voice arrive whole, so they are searched at once; typed words settle first.
        if (!searchWords.searchesAtOnce(words)) delay(SEARCH_SETTLE_MS)
        val ids = exclusions ?: return@produceState
        // Awaiting the pool holds no slot; only its producer is charged (baseline 277).
        SearchStabilityTrace.profile("await pool")
        val key = poolKey(choiceView, sought.reload, sought.genres)
        SearchStabilityTrace.record { "pool_await request=${asked.traceId} previous=${pools.stateFor(key)}" }
        val pool = try {
            pools.await(key, poolRead(choiceView,"query",asked.traceId))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            SearchStabilityTrace.record { "request_cancelled request=${asked.traceId} stage=await-pool" }
            throw cancelled
        }
        SearchStabilityTrace.profile("pool ready")
        // No library ever built at this very reload (baseline 560): an empty library, never "can't be read". Since the
        // Library reads the unified index (baseline 648) an empty library is a read that succeeded with no games, so the
        // same answer holds for a whole-library pool with no games and none hidden at this reload; a failed read stays
        // Unavailable and hidden games keep their own answer (INV-565, October 15, 2026: it said "Nothing matches").
        val noGames = pool != null && pool.empty && ordinary && sought.platform == null &&
            hiddenRead.readyFor(sought.reload) == 0L
        if ((pool == null && pages.neverBuiltAt == sought.reload) || noGames) {
            ensureActive()
            if (filterTurn == turn) value = LibraryQuery.NoLibrary(asked)
            return@produceState
        }
        // The interpretation and matching are a separate charged operation, begun only after the pool is in hand. A full
        // background budget ends as Unavailable below, never as "Nothing matches".
        val evaluation = pool?.evaluate(context, sought.words)
        val matches = evaluation?.matches
        val needsGenreMatch = evaluation?.needsGenreMatch == true
        val currentGenres = evaluation?.currentGenres
        val verifiedGenres = evaluation?.verifiedGenres == true
        // Ownership is checked again after the wait and the computation, before anything is published.
        ensureActive()
        if (filterTurn != turn) return@produceState
        // Said plainly, never shown as "nothing matches" (INV-80's spirit: a failure is not an empty result).
        if (matches != null && collectionFence != null && !collectionFence.admit(matches.summary.stamp.collection)) {
            if (collectionFence.invalidate()) checkNotNull(retireSelectedInputs).invoke()
            return@produceState
        }
        if (pool != null && verifiedGenres) {
            if (needsGenreMatch) {
                preparedGenreAuthority = pool.authority
                genreRetryGuard.reset()
            }
        } else if (pool != null && currentGenres != null) {
            if (genreRetryGuard.recordMismatch(sought)) {
                // The observer will replace this occurrence and retry with the current authority (bounded, GA-FA-02).
                // Keep this request loading until then, without publishing either a stale answer or a read error.
                genreRetryPending = true
                SearchStabilityTrace.record { "request_retry request=${asked.traceId} reason=genre-authority-changed" }
                return@produceState
            }
            // Retry budget exhausted under continuous genre-authority churn: settle to Unavailable (never stale).
            genreRetryGuard.reset()
            SearchStabilityTrace.record { "request_retry_exhausted request=${asked.traceId} reason=genre-authority-churn" }
        }
        SearchStabilityTrace.profile("publish query")
        SearchStabilityTrace.record { "request_finish request=${asked.traceId} pool=${pool?.traceId} ready=${matches!=null && verifiedGenres}" }
        value = matches?.takeIf { verifiedGenres }?.let {
            LibraryQuery.Ready(asked, it.games, it.parsed, null, it.coverage, it.authority, it.summary, it)
        } ?: LibraryQuery.Unavailable(asked)
    }
    // The one search outcome the cards, counts, letters and actions all use (baseline 245).
    val query = currentQuery(queryOccurrence, exclusionsFailed, searched)
    LaunchedEffect(queryOccurrence,query?.javaClass) {
        SearchStabilityTrace.record { "ui request=${queryOccurrence.traceId} state=${query?.javaClass?.simpleName} earlier_ready=${searched is LibraryQuery.Ready}" }
    }
    val matched = (query as? LibraryQuery.Ready)?.games
    val genreSearch = (query as? LibraryQuery.Ready)?.takeIf { it.parsed?.genreIds?.isNotEmpty() == true }
    var lastGenreCoverage by remember(choiceView, reload, genreReload, selectionRead, artRevision) {
        mutableStateOf<LibraryEffectiveGenreSearchInput.UnifiedReady?>(null)
    }
    LaunchedEffect(genreSearch?.occurrence, started, lastGenreCoverage) {
        val asked = genreSearch ?: return@LaunchedEffect
        if (!started || asked.genres is GenreSearchCoverage.Coverage.Counted ||
            lastGenreCoverage?.summary === asked.unified) return@LaunchedEffect
        val key = poolKey(choiceView)
        val turn = filterTurn
        // Leave the live matching path free, and cancel this optional read if another search replaces it.
        delay(GENRE_COVERAGE_SETTLE_MS)
        val pool = pools.await(key, poolRead(choiceView,"genre-coverage",asked.occurrence.traceId)) ?: return@LaunchedEffect
        if (pool.input.summary !== asked.unified) return@LaunchedEffect
        val verified = resultOrNull { LibraryBackgroundWork.run { withContext(Dispatchers.IO) {
            checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, pool.input))
        } } }
        ensureActive()
        if (verified != null && turn == filterTurn && poolKey(liveChoice()) == key) lastGenreCoverage = verified
    }
    val lastCount by produceState<Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?>(
        null, lastGenreCoverage, genreSearch?.occurrence,
    ) {
        val asked = genreSearch ?: return@produceState
        val snapshot = lastGenreCoverage?.takeIf {
            it.summary === asked.unified && it.authority == asked.genreAuthority
        } ?: return@produceState
        val count = withContext(Dispatchers.Default) {
            snapshot.verifiedCoverage(checkNotNull(asked.parsed)) as? GenreSearchCoverage.Coverage.Counted
        }
        value = count?.let { asked.occurrence to it }
    }
    // The locales the titles are ordered for (baseline 255): a configuration change reorders, so the alphabet always
    // matches the shown titles. The full sequence identifies the ordering's owner (so any locale change reorders),
    // while the helper is handed ONE primary tag, as Locale.forLanguageTag requires (255 C2); a CSV of tags would be
    // read as a single malformed locale.
    val localeTags = resources.configuration.locales.toLanguageTags()
    val primaryLocaleTag = LocalLocale.current.platformLocale.toLanguageTag()
    // The whole ready match list ordered Title A–Z, for the alphabet's sort and jumps only (baseline 255). It is
    // prepared only while the alphabet is in use — letters shown or a sort active — so no ordering runs for a plain
    // ranked query (255 C2). Each outcome carries its exact [OrderOccurrence] owner (the search occurrence, the ready
    // match identities and the locales), so a consumer never reads a previous query's order for a frame; a ready empty
    // list is a KNOWN empty projection, not unknown. Gemini's helper is CPU work, so it runs off the main thread on
    // Dispatchers.Default; cancellation is rethrown and a fatal Error never caught ([resultOrNull]). The relevance
    // ranking stays [matched] and is never reconstructed from this.
    val orderWanted = matchSort.wantsOrder(query != null)
    val orderOccurrence = remember(queryOccurrence, matched, localeTags, orderWanted) {
        if (orderWanted) matched?.let { OrderOccurrence(queryOccurrence, it, localeTags) } else null
    }
    // One owned order job computes the Title A–Z projection for exactly this [orderOccurrence] (255 C3): a replaced
    // occurrence cancels the running job synchronously and it can never publish, and a lifecycle stop cancels it too, so
    // nothing orders or publishes for a stopped page (the resume recomputes, never replays). The outcome is admitted by
    // occurrence identity, not effect cancellation alone, so a consumer never reads a previous query's order for a frame
    // (the 255 C2 identity preserved). The helper is CPU work, off the Main thread on Dispatchers.Default; cancellation
    // is rethrown and a fatal Error never caught ([resultOrNull]); a ready empty list stays a KNOWN empty projection.
    // The order for the current occurrence only; the owner keeps it in step with [orderOccurrence], so it is Loading for
    // a just-replaced occurrence and never the previous query's identities. The relevance list stays [matched].
    val order = jumpOwner.order?.takeIf { it.owner === orderOccurrence }
    val orderedMatches = (order as? MatchOrder.Ready)?.matches
    var renderedOrder by remember { mutableStateOf<OrderOccurrence?>(null) }
    // Hold Y to talk (baseline 55 slice B): what is heard fills the search box, searched as typed words are (INV-166).
    // What is heard goes to memory only, never the saved typed words (baseline 248 C1), which it clears so older typed
    // words cannot come back.
    // While Play with is open no press route starts the microphone (the shared hold's live predicate, unhandled Y
    // included), and no late heard words act underneath it (baseline 260).
    val companionDisplay = LocalCompanionSurface.current?.display
    val voice = rememberTalkHold(permittedCheck = talkHooks?.permitted, recognizerCheck = talkHooks?.recognizer,
        inputCheck = talkHooks?.input, effects = talkHooks?.effects,
        beforePress = {
            platformOwner.abandonOpening()
            jumpOwner.pause()
            if (companionDisplay == null) viewing = null
        },
        enabled = { playWith == null }) { heard ->
        if (playWith != null) return@rememberTalkHold
        platformOwner.retire()
        jumpOwner.pause()
        gameScopeOwner = Any()
        proofSearchPreview = null
        viewing = null
        searchWords.hear(heard); letter = null
    }
    LaunchedEffect(voice.controller) { talkHooks?.onController?.invoke(voice.controller) }
    // The same words among Goldenage's pages, settings and help (baseline 248), typed and heard alike; heard words carry
    // their recognizer session, so only that hold's own exact "go to" may open a place by itself.
    fun liveSession(): Long? = voice.controller.heard?.takeIf { it.text == searchWords.heardWords }?.session
    val heardSession = liveSession()
    // A title check for an explicit "go to" reads exactly this view's own search pool: the one the game search beside
    // the rows awaits for the same platform, reload and exclusions (baseline 248 C1). No other library read is made;
    // unknown exclusions or a failed pool leave it uncertain, and the rows stay for an explicit choice.
    fun liveTitleSource() = TitleSource(reload, excluded.readyFor(reload), liveChoice())
    val titleSource = TitleSource(reload, exclusions, choiceView)
    val local = rememberLocalLookup(words, LocalSearchScope.ALL, heardSession, titleSource, settle = true) { occurrence ->
        val source = occurrence.evidence as? TitleSource
        val ids = source?.exclusions
        val pool = if (source == null || ids == null) null
            else pools.await(poolKey(source.choice, source.reload), poolRead(source.choice))
        // The title check is its own charged match operation after the pool wait (baseline 277); a full budget leaves it
        // uncertain, exactly as a failed pool does, so the rows stay for an explicit choice. A library never built at the
        // occurrence's own reload has no titles at all (baseline 560), so nothing can name one.
        val strong = if (pool == null && source != null && ids != null && pages.neverBuiltAt == source.reload) false
            else pool?.let { search -> resultOrNull { LibraryBackgroundWork.run { search.strongTitle(occurrence.text) } } }
        if (strong == false) TitleEvidence.NOT_A_TITLE else TitleEvidence.MAYBE_A_TITLE
    }
    val shell = LocalShellNavigation.current
    // The occurrence whose opening the shell just refused as no longer available; any newer lookup clears it.
    var refusedFor by remember { mutableStateOf<LocalOccurrence?>(null) }
    // Opens one row of the lookup shown now, only when the owner admits it against the state in force at this very
    // moment (baseline 248 C1), after the microphone is closed; the shell then checks the place again against its live
    // catalog and opens nothing when it is gone. Nothing is launched, changed or saved here.
    fun openLocal(row: LocalRow, answer: LocalAnswer) {
        val navigation = shell ?: return
        val talking = voice.controller.talk.let { it is TalkState.Listening || it is TalkState.Finishing }
        val live = LocalLive(liveWords(), LocalSearchScope.ALL, liveSession(), liveTitleSource(), navigation.current(), talking)
        if (!local.admits(answer, live)) return
        voice.controller.cancel()
        val admitted = (LocalQueryAdmission.admit(live.text) as? LocalAdmission.Admitted)?.text
        if (!navigation.go(row.place, answer.occurrence.projection, admitted, searchWords.isHeard, searchScope)) {
            refusedFor = answer.occurrence
        }
    }
    // A heard exact "go to" opens its place once, as delivered; a typed one waits for the keyboard's Search or its row.
    val delivered = local.answer
    LaunchedEffect(delivered) {
        val answer = delivered ?: return@LaunchedEffect
        val goTo = answer.lookup as? LocalLookup.GoTo ?: return@LaunchedEffect
        if (answer.heard) openLocal(goTo.row, answer)
    }
    fun submit() {
        val answer = local.answer ?: return
        (answer.lookup as? LocalLookup.GoTo)?.let { openLocal(it.row, answer) }
    }
    val talk = voice.controller.talk
    val listening = talk is TalkState.Listening || talk is TalkState.Finishing
    val grid = rememberLazyGridState()
    LaunchedEffect(grid, catalog, browseView) {
        val into = browseView
        // A restarted first page can arrive without moving the grid (928): its token/load completion must wake
        // the same live guards too. The signal grants no authority to a queued or superseded request.
        libraryPagingSignals({ grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
            { pages.next }, { pages.loading }).collect { (last, _, _) ->
            val token = pages.next ?: return@collect
            val session = catalog.value ?: return@collect
            // After a failed page the list waits for Retry; scrolling never reads it again by itself. A pages, settings or
            // help search reads no further page (baseline 248 C2).
            if (liveLocalOnly() || !pages.holds(into) || pages.loading || pages.failed || last < pages.games.size - 4) {
                return@collect
            }
            pages.loading = true
            // 191 C1: a page read owns the view only while the session it read from is still the live one, and
            // (245 C1) only for the browse occurrence it continues.
            ownedRead({ catalog.value === session && pages.holds(into) },
                read = { withContext(Dispatchers.IO) { session.next(token) } },
                publish = { accept(it, into) }, fail = { pages.failed = true }, settle = { pages.loading = false })
        }
    }

    val numbers = remember { NumberFormat.getIntegerInstance() }
    val gap = theme.tight()
    fun step(by: Int) {
        // A step replaces the view a Play with sheet was opened under (260 C2).
        if (playWith != null) return
        // With a game query in force, L1/R1 step the alphabet groups over the matches and keep the words (baseline
        // 255); known-empty groups are skipped, and with no group known non-empty there is nowhere to step (255 C2). A
        // step is an explicit jump request. With no query they step the existing indexed browse seek, which clears any
        // stray words as before.
        if (query != null) {
            val next = stepJump(matchGroup, by, orderedMatches?.initials) ?: return
            matchSort.choose(next)
            // An explicit jump request bound to the current search source; it scrolls once the order for this source is
            // ready and nothing has taken it over (255 C3). Turning the sort on now makes [orderOccurrence] current next
            // composition; the request is bound to the source, so it waits for that occurrence's order.
            jumpOwner.jump(next, queryOccurrence)
            return
        }
        letter = stepJump(letter, by, null) ?: return
        setWords("")
        // A letter in force is shown: with no search words L1/R1 bring the letters row up (decision 15, October 13).
        matchSort.showLetters()
    }
    // A phone held upright (narrower than {NARROW}) gets the approved phone layout: the platforms in a pull-down, the letters
    // in a scrolling strip, one big card per row (Doug, 2026-09-27: "Adapt the layout"; "yes that design looks good").
    // Everything else, the state and the actions, is the same in both.
    var picking by remember { mutableStateOf(false) }
    var pickerEpoch by remember { mutableStateOf(Any()) }
    // A sidebar or footer choice is an exact view (254 R1); the plain All view is stored as null.
    fun pick(next: PlatformLibraryView?) {
        stopPlayWith(); cardReturn = null; detailsReturn = null
        proofSearchFocus = null
        // A message about a game of the view being left never stays under another platform (INV-626).
        message = null
        platformOwner.retire(); jumpOwner.pause(); view = next?.takeUnless { it == ALL_VIEW }; picking = false
        // The platform's own intro video, when the person chose one (IMP-32.08, baseline 1085).
        intro = next?.filter?.platformId?.let { PlatformIntros.video(context, it) }
    }
    // Back from the letters lets the chosen letter go, as the magnifier does (baseline 545; owner 397's rule: no
    // invisible alphabet constraint may outlive the letters row after Show all's removal).
    androidx.activity.compose.BackHandler(enabled = lettersMode) {
        jumpOwner.pause(); matchSort.hideLetters(); letter = null
    }
    // The letters that start a game here, read from the prepared search pool, so a letter with none is dimmed (it can still
    // be chosen; the list then says so). Only letters read for this very occurrence count (baseline 245 C1): a new one
    // each time letters are shown or their platform, reload or exclusions change; unread or failed dims none. This
    // pool-initials read is only for the no-query browse letters; a game query's own match initials are the authority,
    // so no separate pool read starts for it (baseline 255 C2).
    val browseLetters = lettersMode && query == null
    val lettersView = remember(choiceView, reload, exclusions, browseLetters) { LettersView(reload, exclusions, browseLetters, choiceView) }
    val letters by produceState<Pair<LettersView, Set<String>>?>(null, lettersView) {
        val asked = lettersView
        val ids = asked.exclusions
        val turn = filterTurn
        if (!asked.shown || ids == null) return@produceState
        pools.await(poolKey(asked.choice, asked.reload), poolRead(asked.choice))
            ?.takeIf { filterTurn == turn }?.let { value = asked to it.initials }
    }
    val lettersWithGames = letters?.takeIf { it.first === lettersView }?.second
    // Scraping many games (approved design 2026-09-28): a platform's menu, picking cards, the chooser, progress and strip.
    // Saved with the screen, so the menu is still open after a rotation (INV-659); its games are read again.
    var platformMenu by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // The person's own platform order and the platforms off the list (INV-826); a change recomposes every list.
    val arrangement = PlatformArrangement.state ?: remember { PlatformArrangement.load(context) }
    var hiddenPlatformsOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    val parsedSelection=(query as? LibraryQuery.Ready)?.parsed
    val selectionTitles = (query as? LibraryQuery.Ready)?.matches?.displayedTitles.orEmpty()
    val selectionGenres = (query as? LibraryQuery.Ready)?.genreAuthority
        ?.takeIf { parsedSelection?.genreIds?.isNotEmpty() == true }
    val selectionQuery = remember(choiceView, primaryLocaleTag, parsedSelection, selectionGenres,
        query != null, matchSorted, localOnly, selectionTitles) {
        if(localOnly || query != null && parsedSelection == null) null else
            (if (selectionGenres != null && parsedSelection != null)
                LibraryGameQuery.freezeEffective(choiceView.scope, choiceView.filter, primaryLocaleTag,
                    matchSort.order(searching = true),
                    parsedSelection, choiceView.collection, selectionGenres)
            else LibraryGameQuery.freeze(choiceView.scope,choiceView.filter,primaryLocaleTag,
                matchSort.order(query != null),
                parsedSelection, choiceView.collection)).forUnified().withDisplayedTitles(selectionTitles)
    }
    val selection = remember(selectionQuery?.specification, selectionTitles) {
        selectionQuery?.let { LibrarySelectionOwner(it, shelf, scope) }
    }
    val currentSelection by rememberUpdatedState(selection)
    val composedSelections = remember(selection) { androidx.compose.runtime.mutableStateMapOf<java.util.UUID,Int>() }
    DisposableEffect(selection) {
        onDispose {
            // INV-425 (Doug's call, decided as recommended October 13): a capture the page's reset stopped is said, never
            // silent; nothing was added.
            if (selection?.capturing == true) message = resources.getString(R.string.selection425_stopped)
            selection?.retire()
        }
    }
    LaunchedEffect(selection,started) {
        val owner=selection ?: return@LaunchedEffect
        if(!started) { owner.stop(); return@LaunchedEffect }
        kotlinx.coroutines.flow.combine(snapshotFlow { composedSelections.keys.take(145).sortedBy { it.toString() } to owner.token },
            owner.drafts.hints()) { input,_ -> input.first }.catch { failure ->
                if(failure is kotlinx.coroutines.CancellationException) throw failure
                owner.unavailable()
            }.collect { ids -> owner.refresh(ids) }
    }
    // What to scrape: the label, the games, and whether the chooser adds their count (a picked label already has it);
    // the platform whose many-games chooser is open, saved with the screen, so after a rebuild its menu reads the games
    // again and the chooser opens over them once more (INV-659); a captured selection's chooser; and the progress
    // panel. Their rules are in one holder (INV-869).
    val batchPlatform = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val batch = remember { LibraryBatchScrape<BatchScrapeOffer, CapturedScrapeOffer>(batchPlatform) }
    val batchOffer by batch::offered
    val capturedOffer by batch::captured
    val showProgress by batch::progressShown
    val screenScraperReady = com.goldenageretro.launcher.scrape.rememberScreenScraperArtworkReady(
        selecting || platformMenu != null || batch.offeredFor != null || capturedOffer != null)
    val selectedFreeArt by com.goldenageretro.launcher.art.FreeArtBatch.progress.collectAsState()
    val selectedFreeArtLabel = stringResource(R.string.freeart_selected_label)
    LaunchedEffect(Unit) { batch.reopensMenu(platformMenu != null)?.let { platformMenu = it } }
    val run by com.goldenageretro.launcher.scrape.BatchScrape.progress.collectAsState()
    // The whole view's occurrence, browse and search together: new whenever either is replaced, also A, B, then A again.
    val viewOccurrence = remember(browseView, queryOccurrence) { Any() }
    val currentView by rememberUpdatedState(viewOccurrence)
    // ---- Play with (baseline 260) -------------------------------------------------------------------------------------
    // The games of the view shown now, and their card order, read live after every suspension (membership by the exact
    // rendered object, so an equal game from a newer list never counts).
    // Equal rows from a replacement query still carry new identities for the === guards below.
    val currentGames by remember {
        mutableStateOf<List<LibraryGamePreview>>(emptyList(), referentialEqualityPolicy())
    }.apply { value = if (query != null) matched.orEmpty() else shownGames }
    val currentCards by rememberUpdatedState(when {
        query != null && matchSorted && orderedMatches != null -> orderedMatches.games
        query != null -> matched.orEmpty()
        else -> shownGames
    })
    // The card focus returns to after a sheet opened from its options; attached only to that card (260 C2).
    val cardFocus = remember { FocusRequester() }
    // The page's own window and view (the activity's), whose actual focus the card return and sheet opening check.
    val windowInfo = LocalWindowInfo.current
    val hostView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(selection,hostView,lifecycle) {
        val inputOwner=selection
        fun retirePreparing() { if(inputOwner!=null)LibraryFavoriteWork.abandon(inputOwner) }
        val focus=android.view.ViewTreeObserver.OnWindowFocusChangeListener { has -> if(!has)retirePreparing() }
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP)retirePreparing()
        }
        hostView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(observer)
        onDispose {
            retirePreparing()
            if(hostView.viewTreeObserver.isAlive)hostView.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(observer)
        }
    }
    /** The live authority (260 C2): read from state now, never from a value captured at an earlier composition. */
    fun liveAuthority(): PlayWithAuthority = PlayWithAuthority(currentView, liveWords(), searchWords.isHeard,
        searchScope, view, reload, excluded.readyFor(reload), voice.controller.captureRevision)
    // The authority the entries rendered now carry: one object per distinct authority, so its identity stays stable
    // across ordinary recompositions (GameView's X arm is keyed on it).
    val renderedAuthority = remember(viewOccurrence, words, searchWords.isHeard, searchScope, view, reload, exclusions,
        voice.controller.captureRevision) {
        PlayWithAuthority(viewOccurrence, words, searchWords.isHeard, searchScope, view, reload, exclusions,
            voice.controller.captureRevision)
    }
    fun liveSelection(owner:LibrarySelectionOwner, authority:PlayWithAuthority):Boolean = selecting && started &&
        liveStarted(lifecycle) && hostView.hasWindowFocus() && currentSelection === owner &&
        owner.query.order == matchSort.order(query != null) &&
        authority.matches(liveAuthority()) && !localOnly && playWith==null && options==null && viewing==null &&
        capturedOffer==null && favoriteOpening==null && captureOpening==null
    fun startSelecting(fromOptions: Any) {
        // The dialog's owned row already proved its foreground window. Transfer only this exact
        // current opening/source; the covered parent window cannot grant an independent action.
        val opening = options
        if (opening !== fromOptions || !started || !liveStarted(lifecycle) || selection == null ||
            opening.authority.matches(liveAuthority()).not() || playWith != null || viewing != null ||
            favoriteOpening != null || captureOpening != null || capturedOffer != null) return
        options = null
        platformOwner.abandonOpening(); jumpOwner.pause(); selecting = true
    }
    fun endSelecting() {
        selecting = false
        selection?.let { LibraryFavoriteWork.abandon(it); it.stop() }
        batch.dropCaptured()
        captureOpening = null
    }
    androidx.activity.compose.BackHandler(enabled=selecting) { if(hostView.hasWindowFocus())endSelecting() }
    fun toggle(game:LibraryGamePreview, authority:PlayWithAuthority, expected:com.goldenageretro.persistence.LibrarySelectionSnapshot?) {
        val owner=selection ?: return
        if(expected==null || owner.snapshot!=expected || !liveSelection(owner,authority) || currentGames.none { it===game }) return
        owner.edit(if(game.gameId in owner.visible)LibrarySelectionAction.Unselect else LibrarySelectionAction.Select,game) {
            liveSelection(owner,authority)
        }
    }
    fun captureSelection(mode:LibraryCaptureMode, copy:Boolean, favorite:Boolean=false, freeArt:Boolean=false) {
        val owner=selection ?: return
        val draft=owner.snapshot ?: return
        val authority=renderedAuthority
        if(owner.busy || owner.uncertain || !liveSelection(owner,authority)) return
        val ready=query as? LibraryQuery.Ready
        val count=if(mode==LibraryCaptureMode.Selected)draft.selectedCount else ready?.games?.size?.toLong()
        scope.launch {
            // The physical Platforms read is charged by itself and ends before the capture begins, so no permit nests (baseline
            // 277); a full budget is the existing unavailable line below, and nothing is captured.
            val command = if (owner.query.unified) {
                val shown = if (ready != null) ready.unified else unifiedDisplayed?.takeIf { it.first === browseView }?.second
                if (shown == null || !liveSelection(owner, authority) || owner.snapshot != draft ||
                    collectionFence != null && !collectionFence.admit(shown.stamp.collection)) {
                    message = resources.getString(R.string.selection266_unavailable); return@launch
                }
                if (ready != null && (mode == LibraryCaptureMode.AllMatches || ready.genreAuthority != null &&
                        ready.parsed?.genreIds?.isNotEmpty() == true)) {
                    val frozen = resultOrNull { withContext(Dispatchers.Default) {
                        LibraryCaptureCommand(java.util.UUID.randomUUID(), draft, owner.query, mode,
                            checkNotNull(ready.matches))
                    } }
                    if (!liveSelection(owner, authority) || owner.snapshot != draft) return@launch
                    if (frozen == null) {
                        message = resources.getString(R.string.selection266_unavailable)
                        return@launch
                    }
                    frozen
                } else LibraryCaptureCommand(java.util.UUID.randomUUID(), draft, owner.query, mode, shown,
                    count ?: shown.totals.games)
            } else {
                val displayed=ready?.displayed ?: resultOrNull { LibraryBackgroundWork.run {
                    withContext(Dispatchers.IO) { LibrarySearchInput.platforms(context,owner.query.scope,owner.query.filter,owner.query.collection) }
                } } as? LibraryPlatformRead.Ready
                if(!liveSelection(owner,authority) || owner.snapshot!=draft) return@launch
                if(displayed==null || collectionFence != null && !collectionFence.admit(displayed.collection)) {
                    if (collectionFence?.invalidate() == true) checkNotNull(retireSelectedInputs).invoke()
                    message=resources.getString(R.string.selection266_unavailable); return@launch
                }
                LibraryCaptureCommand(java.util.UUID.randomUUID(),draft,owner.query,mode,displayed,
                    count ?: displayed.summary.visibleCount)
            }
            owner.capture(command,copy,{ liveSelection(owner,authority) }) { sealed ->
                if(liveSelection(owner,authority)) {
                    if (copy) { selectionRead++; return@capture }
                    if(favorite) {
                        if(!LibraryFavoriteWork.start(shelf.bulkFavorites(),sealed,owner) {
                            liveSelection(owner,authority) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        })
                            message=resources.getString(R.string.favorite266_busy)
                    } else if (freeArt || screenScraperReady) {
                        batch.offerCaptured(CapturedScrapeOffer(owner, sealed, authority, freeArt))
                    }
                }
            }
        }
    }
    /**
     * True while [sheet] still owns its work: it is the open sheet, not retired, the page is started, the exact authority
     * its entry was rendered with is still the live one, and its exact game object is still in that view. Checked before
     * and after every suspension and before a choice or a send.
     */
    fun livePlayWith(sheet: LibraryPlayWithSheet): Boolean = playWithSlot.owns(sheet) && started &&
        liveStarted(lifecycle) && sheet.authority.matches(liveAuthority()) && currentGames.any { it === sheet.game }
    /**
     * Reads the installed emulators (typed: unreadable is never empty) and the quick-return note as a new operation of
     * [sheet]. [fromOwnJob]: called at the end of the sheet's own send, whose job must not be cancelled from inside.
     */
    fun readPlayWith(sheet: LibraryPlayWithSheet, fromOwnJob: Boolean = false) {
        if (!livePlayWith(sheet)) return
        if (!fromOwnJob) sheet.job?.cancel()
        sheet.mixedProviders = null
        sheet.mixedCommand = null
        val mixed = sheet.game.hasCurrentLocalSource && sheet.game.platformId != null &&
            sheet.game.providerKinds.any { it != com.goldenageretro.persistence.providers.GameProviderKind.LOCAL }
        if (mixed) {
            val op = sheet.begin(LibraryPlayWithState.Loading)
            sheet.job = scope.launch {
                val local = launcher.readOptions(LaunchTarget(sheet.game.gameId.toString(), sheet.platformId))
                if (!livePlayWith(sheet) || !sheet.owns(op) { it == LibraryPlayWithState.Loading }) return@launch
                val policy = (local as? OptionsOutcome.Ready)?.choices?.preferences ?: resultOrNull {
                    com.goldenageretro.persistence.GameLaunches.open(context).preferences()
                        .read(sheet.game.gameId.toString(), sheet.platformId)
                }
                val providers = policy?.let { providerChoices.read(sheet.game.gameId, it) }
                if (!livePlayWith(sheet) || !sheet.owns(op) { it == LibraryPlayWithState.Loading }) return@launch
                if (providers?.identity != sheet.game.identityLinkRevision) {
                    sheet.finish(op, LibraryPlayWithState.Unavailable)
                    return@launch
                }
                sheet.mixedProviders = providers
                sheet.finish(op, if (local is OptionsOutcome.Ready) LibraryPlayWithState.Ready(local.choices)
                    else LibraryPlayWithState.Unavailable)
            }
            return
        }
        if (sheet.game.platformId == null) {
            val op = sheet.begin(LibraryPlayWithState.Provider(ProviderPlayWithState.Loading))
            sheet.job = scope.launch {
                val choices = providerChoices.read(sheet.game.gameId)
                if (!livePlayWith(sheet) || !sheet.owns(op) { it is LibraryPlayWithState.Provider &&
                        it.value == ProviderPlayWithState.Loading }) return@launch
                sheet.finish(op, LibraryPlayWithState.Provider(choices?.let { ProviderPlayWithState.Ready(it) }
                    ?: ProviderPlayWithState.Unavailable))
            }
            return
        }
        val op = sheet.begin(LibraryPlayWithState.Loading)
        val reading: (LibraryPlayWithState) -> Boolean = { it == LibraryPlayWithState.Loading }
        sheet.job = scope.launch {
            val target = LaunchTarget(sheet.game.gameId.toString(), sheet.platformId)
            val quick = launcher.lastWasQuick(target.gameId)
            if (!livePlayWith(sheet) || !sheet.owns(op, reading)) return@launch
            sheet.quickReturn(op, quick)
            val read = launcher.readOptions(target)
            if (!livePlayWith(sheet) || !sheet.owns(op, reading)) return@launch
            sheet.finish(op, when (read) {
                is OptionsOutcome.Ready -> LibraryPlayWithState.Ready(read.choices)
                OptionsOutcome.Unavailable -> LibraryPlayWithState.Unavailable
            })
        }
    }
    /**
     * Opens Play with for the exact rendered [game] under the exact [authority] its entry was rendered with, from
     * [origin] (baseline 260 C3). Only when that authority is still the live one, the same game object is still shown,
     * no sheet is open, nothing is being picked, the page is actually started, the game has a system, and no accepted
     * launch is still finishing ([GameLauncher.retireBeforeDispatch]); the entry surface (the game view or the options
     * dialog) has already checked that its own window is in front. The microphone, a pending jump, a platform opening,
     * the options dialog and any focus return end first, synchronously. The sheet keeps [authority]; never re-stamped.
     */
    fun openPlayWith(game: LibraryGamePreview, authority: PlayWithAuthority, origin: PlayWithOrigin,
        initial: RouteChoices? = null, providerInitial: ProviderPlayOptions? = null) {
        if (!playWithSlot.canOpen(selecting, started && liveStarted(lifecycle))) return
        if (!authority.matches(liveAuthority()) || currentGames.none { it === game }) return
        if (game.platformId != null) PlayBlock.reason(game.platformId)?.let {
            message = resources.getString(it); return
        }
        val platformId = game.platformId.orEmpty()
        if (!launcher.retireBeforeDispatch()) return
        voice.controller.cancel()
        jumpOwner.pause()
        platformOwner.abandonOpening()
        options = null
        detailsReturn = null; cardReturn = null
        val sheet = LibraryPlayWithSheet(game, platformId, authority, origin)
        playWithSlot.open(sheet)
        if (providerInitial != null) {
            val op = sheet.begin(LibraryPlayWithState.Provider(ProviderPlayWithState.Loading))
            sheet.finish(op, LibraryPlayWithState.Provider(ProviderPlayWithState.Ready(providerInitial)))
        } else if (initial == null || game.hasCurrentLocalSource && game.providerKinds.any {
                it != com.goldenageretro.persistence.providers.GameProviderKind.LOCAL }) readPlayWith(sheet)
        else {
            val op = sheet.begin(LibraryPlayWithState.Loading)
            sheet.finish(op, LibraryPlayWithState.Ready(initial))
        }
    }
    /** An automatic Play retains its rendered game, authority and actual origin window across the policy read. */
    fun play(game: LibraryGamePreview, authority: PlayWithAuthority, origin: PlayWithOrigin, window: android.view.View) {
        fun current() = playWithSlot.canOpen(selecting, started && liveStarted(lifecycle)) &&
            authority.matches(liveAuthority()) && currentGames.any { it === game } && window.hasWindowFocus() &&
            (origin != PlayWithOrigin.DETAILS || viewing == game.gameId.toString())
        if (!current()) return
        gameLaunchNotice = null
        fun report(text: String?, outcome: LaunchOutcome? = null) {
            // Not in 1.33.0.0 (keptCopiesOffered): the refusal says only that the emulator needs the game on this
            // device.
            val copyAndPlay = keptCopiesOffered && outcome is LaunchOutcome.Refused &&
                outcome.reason == LaunchOutcome.Reason.NeedsDeviceStorage
            // The list's line names the next step: Copy and play is on the game's own page, where this notice opens with
            // the button (found on the Thor 2026-11-05; a one-screen device shows no game page beside the list).
            message = if (copyAndPlay && text != null) resources.getString(R.string.copies_open_for_copy_and_play, text) else text
            gameLaunchNotice = text?.let { LibraryLaunchNotice(game.gameId.toString(), authority, it,
                if (outcome is LaunchOutcome.Refused && outcome.reason == LaunchOutcome.Reason.NoEmulator)
                    EmulatorInstallHelp.forPlatform(game.platformId) else null,
                copyAndPlay = copyAndPlay) }
        }
        // With the unified source, a card with no system is a provider's game when it has a provider target (step 4);
        // with none it is a local game with no system yet, as before.
        if (game.platformId == null) {
            scope.launch {
                val started = providerPlay.start(game.gameId, ::current)
                if (!current()) return@launch
                when (started) {
                    UnifiedProviderStart.Sent -> message = null
                    UnifiedProviderStart.NotInFront -> Unit
                    is UnifiedProviderStart.NeedsChoice ->
                        openPlayWith(game, authority, origin, providerInitial = started.choices)
                    else -> started.text()?.let { report(resources.getString(it)) }
                }
            }
            return
        }
        fun local(canonical: ProviderPlayOptions? = null) {
            PlayBlock.reason(game.platformId)?.let { report(resources.getString(it)); return }
            val platformId = game.platformId ?: return
            val shownBefore = message
            scope.launch {
                val target = LaunchTarget(game.gameId.toString(), platformId)
                val sent = if (canonical == null) launcher.launch(target, RETURN_LIBRARY, null, ownsInput = ::current)
                    else launcher.launchCanonical(target, RETURN_LIBRARY, null,
                        canonicalCurrent = { mixedRoutes.currentLocal(canonical) }, ownsInput = ::current)
                if (sent is LaunchOutcome.Sent) {
                    if (current() || message == shownBefore) message = launchMessage(resources, sent, SearchLibrary.systemName(platformId))
                } else if (current()) {
                    if (sent is LaunchOutcome.NeedsChoice) openPlayWith(game, authority, origin, sent.choices)
                    else if (sent is LaunchOutcome.Refused && sent.reason == LaunchOutcome.Reason.NoEmulator)
                        openPlayWith(game, authority, origin)
                    else report(launchMessage(resources, sent, SearchLibrary.systemName(platformId)), sent)
                }
            }
        }
        val platform = game.platformId ?: return
        val mixed = game.hasCurrentLocalSource &&
            game.providerKinds.any { it != com.goldenageretro.persistence.providers.GameProviderKind.LOCAL }
        if (!mixed) { local(); return }
        scope.launch {
            val shown = mixedRoutes.read(game.gameId, platform)
            if (!current()) return@launch
            if (shown == null || shown.identity != game.identityLinkRevision) {
                report(resources.getString(R.string.provider847_unreadable)); return@launch
            }
            when (mixedRouteFamily(shown)) {
                MixedRouteFamily.Local -> local(shown)
                MixedRouteFamily.Choose -> openPlayWith(game, authority, origin)
                MixedRouteFamily.Unavailable -> report(resources.getString(R.string.provider847_unreadable))
                MixedRouteFamily.Provider -> {
                    val result = providerPlay.startCurrent(game.gameId, shown, ::current)
                    if (!current()) return@launch
                    when (result) {
                        UnifiedProviderStart.Sent -> message = null
                        UnifiedProviderStart.NotInFront -> Unit
                        is UnifiedProviderStart.NeedsChoice -> openPlayWith(game, authority, origin)
                        else -> result.text()?.let { report(resources.getString(it)) }
                    }
                }
            }
        }
    }
    /**
     * Closes [sheet]. With [rendered] (Close, Back: the token its press went down on) only the sheet's current
     * rendering, in its window actually in front, on an actually started page may close it, so an old queued Close never
     * cancels a later operation. Its unsent work is cancelled; a handoff Android already accepted keeps finishing and is
     * still acknowledged; a save already made stays saved (nothing is rolled back). Then a fresh focus-return request
     * goes to its exact origin, recording the page's input turn so any later explicit input cancels it.
     */
    fun closePlayWith(sheet: LibraryPlayWithSheet, rendered: Any? = null) {
        if (playWith !== sheet) return
        if (rendered != null && (!started || !liveStarted(lifecycle) || !sheet.inFront() || !sheet.admit(rendered))) return
        playWithSlot.close(sheet) { launcher.retireBeforeDispatch() }
        when (sheet.origin) {
            PlayWithOrigin.DETAILS -> detailsReturn = Any()
            PlayWithOrigin.OPTIONS -> cardReturn = CardReturn(sheet.game.gameId.toString(), sheet.authority, pageInput.value)
        }
    }
    /**
     * Chooses [option] from the exact option set rendered with [rendered] (baseline 260): saved as the game's route first,
     * durably; only a saved choice is handed over (INV-148, INV-13). Each step publishes only while it is still the
     * sheet's current operation and state. A failed save sends nothing and keeps the selection for an exact Retry. A save
     * that finishes while the sheet's window is no longer in front stays saved and sends nothing
     * ([LibraryPlayWithState.SavedNotSent], 260 C3). An accepted handoff (Sent, never proof of play, INV-18) is acknowledged even if the sheet closed meanwhile,
     * unless a newer page message has replaced the one shown when the send began.
     */
    fun pickPlayWith(sheet: LibraryPlayWithSheet, rendered: Any, option: RouteOption) {
        if (!livePlayWith(sheet) || !sheet.inFront()) return
        val offered = sheet.choosable() ?: return
        if (offered.none { it === option } || !sheet.admit(rendered)) return
        val choices = when (val state = sheet.state) {
            is LibraryPlayWithState.Ready -> state.choices
            is LibraryPlayWithState.Review -> state.choices
            else -> return
        }
        sheet.job?.cancel()
        sheet.begin(LibraryPlayWithState.Review(choices, option, choices.initialScope, choices.preferences.askEveryTime))
    }
    fun editPlayWith(sheet: LibraryPlayWithSheet, rendered: Any, scope: LaunchChoiceScope? = null) {
        if (!livePlayWith(sheet) || !sheet.inFront()) return
        val review = sheet.state as? LibraryPlayWithState.Review ?: return
        if (!sheet.admit(rendered)) return
        sheet.begin(if (scope != null) review.copy(scope = scope) else review.copy(askEveryTime = !review.askEveryTime))
    }
    /** Confirm once; an uncertain Retry retains the original command and cannot overwrite a newer choice. */
    fun confirmPlayWith(sheet: LibraryPlayWithSheet, rendered: Any) {
        if (!livePlayWith(sheet) || !sheet.inFront()) return
        val state = sheet.state
        val option: RouteOption
        val choices: RouteChoices
        val command: LaunchChoiceCommand
        val acknowledged: RouteConfirmation?
        when (state) {
            is LibraryPlayWithState.Review -> {
                option = state.option; choices = state.choices
                command = choices.command(option, state.scope, state.askEveryTime) ?: return
                acknowledged = null
            }
            is LibraryPlayWithState.ChoiceFailed -> {
                option = state.option; choices = state.choices; command = state.command; acknowledged = null
            }
            is LibraryPlayWithState.SavedNotSent -> {
                option = state.option; choices = state.choices
                acknowledged = state.confirmation; command = acknowledged.command
            }
            else -> return
        }
        val mixed = sheet.mixedProviders?.let { shown ->
            if (state is LibraryPlayWithState.Review) mixedRoutes.localCommand(shown, command)
                ?: return else sheet.mixedCommand ?: return
        }
        val resolveOnly = mixed != null && state is LibraryPlayWithState.ChoiceFailed
        if (!sheet.admit(rendered)) return
        sheet.mixedCommand = mixed
        sheet.job?.cancel()
        val op = sheet.begin(LibraryPlayWithState.PendingChoice(option, choices, command))
        sheet.job = scope.launch {
            val gameId = sheet.game.gameId.toString()
            val result = acknowledged?.saved ?: if (mixed == null) launcher.choose(command)
                else if (resolveOnly) mixedRoutes.saveLocal(mixed, resolveOnly = true)
                else launcher.chooseCanonical(command) { checked ->
                    if (checked != mixed.local) LaunchChoiceResult.InvalidCommand
                    else mixedRoutes.saveLocal(mixed, resolveOnly = false)
                }
            // Closed or replaced meanwhile: a save already made stays (no rollback); nothing is sent.
            if (!livePlayWith(sheet) ||
                !sheet.owns(op) { it is LibraryPlayWithState.PendingChoice && it.command === command }) return@launch
            if (result !is LaunchChoiceResult.Durable) {
                sheet.finish(op, if (result is LaunchChoiceResult.Unknown) LibraryPlayWithState.ChoiceFailed(option, choices, command)
                    else LibraryPlayWithState.ChoiceChanged)
                return@launch
            }
            val confirmation = acknowledged ?: RouteConfirmation(command, result)
            // Sent only while the sheet still owns input in front; otherwise the durable save is said as it is.
            if (!sheet.inFront() || resolveOnly) {
                sheet.finish(op, LibraryPlayWithState.SavedNotSent(option, choices, confirmation)); return@launch
            }
            sheet.publish(op, LibraryPlayWithState.Dispatching(option, choices, confirmation))
            val shownBefore = message
            val owns = { livePlayWith(sheet) && sheet.inFront() && sheet.owns(op) { it is LibraryPlayWithState.Dispatching } }
            val target = LaunchTarget(gameId, sheet.platformId)
            val sent = if (mixed == null) launcher.launch(target, RETURN_LIBRARY, null, option.routeId, confirmation,
                ownsInput = owns) else launcher.launchCanonical(target, RETURN_LIBRARY, null,
                canonicalCurrent = { mixedRoutes.current(mixed) }, routeId = option.routeId,
                confirmation = confirmation, ownsInput = owns)
            val system = SearchLibrary.systemName(sheet.platformId)
            val current = livePlayWith(sheet) && sheet.owns(op) { it is LibraryPlayWithState.Dispatching }
            if (sent is LaunchOutcome.Sent) {
                if (current || message == shownBefore) message = launchMessage(resources, sent, system)
            }
            if (!current) return@launch
            // The route's emulator is gone: the choice is offered again from a fresh read, never substituted (INV-148).
            if (sent is LaunchOutcome.NeedsChoice) {
                sheet.finish(op, LibraryPlayWithState.Ready(sent.choices))
                return@launch
            }
            if (sent !is LaunchOutcome.Sent) {
                message = launchMessage(resources, sent, system)
                gameLaunchNotice = message?.let { LibraryLaunchNotice(gameId, sheet.authority, it,
                    if (sent is LaunchOutcome.Refused && sent.reason == LaunchOutcome.Reason.NoEmulator)
                        EmulatorInstallHelp.forPlatform(sheet.platformId) else null,
                    // A choice made in Play with that needs the game on this device offers Copy and play too (INV-827).
                    copyAndPlay = keptCopiesOffered && sent is LaunchOutcome.Refused &&
                        sent.reason == LaunchOutcome.Reason.NeedsDeviceStorage) }
            }
            closePlayWith(sheet)
        }
    }
    fun providerPick(sheet: LibraryPlayWithSheet, rendered: Any, option: ProviderPlayOption) {
        val ready = ((sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Ready)
            ?: sheet.mixedProviders?.takeIf { sheet.state is LibraryPlayWithState.Ready ||
                sheet.state == LibraryPlayWithState.Unavailable }?.let { ProviderPlayWithState.Ready(it) } ?: return
        val offered = ready.choices.options.any { it === option } && option.available
        if (!offered || !livePlayWith(sheet) || !sheet.inFront()) return
        if (!sheet.admit(rendered)) return
        val review = ProviderPlayWithState.Review(ready.choices, option, ready.choices.ask)
        sheet.begin(LibraryPlayWithState.Provider(review))
    }
    fun providerAsk(sheet: LibraryPlayWithSheet, rendered: Any) {
        val review = (sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Review ?: return
        if (!livePlayWith(sheet) || !sheet.inFront() || !sheet.admit(rendered)) return
        sheet.begin(LibraryPlayWithState.Provider(review.copy(ask = !review.ask)))
    }
    fun providerConfirm(sheet: LibraryPlayWithSheet, rendered: Any, resolveOnly: Boolean = false) {
        val pending = (sheet.state as? LibraryPlayWithState.Provider)?.value?.pending(resolveOnly) ?: return
        if (!livePlayWith(sheet) || !sheet.inFront() || !sheet.admit(rendered)) return
        val op = sheet.begin(LibraryPlayWithState.Provider(pending))
        fun owns() = livePlayWith(sheet) && sheet.owns(op) {
            it is LibraryPlayWithState.Provider && it.value === pending
        }
        sheet.job = scope.launch {
            val result = if (resolveOnly) providerChoices.resolve(pending.choices, pending.option, pending.command)
                else providerChoices.choose(pending.choices, pending.option, pending.command)
            if (!owns()) return@launch
            if (result !is ProviderPlaySave.Saved) {
                val next = when (result) {
                    ProviderPlaySave.Unknown -> ProviderPlayWithState.Failed(pending)
                    ProviderPlaySave.SavedNotSent -> ProviderPlayWithState.SavedNotSent()
                    else -> ProviderPlayWithState.Changed
                }
                sheet.finish(op, LibraryPlayWithState.Provider(next))
                return@launch
            }
            if (resolveOnly || !sheet.inFront()) {
                sheet.finish(op, LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent()))
                return@launch
            }
            val started = providerPlay.startSelected(result.value) { owns() && sheet.inFront() }
            if (!owns()) return@launch
            message = started.text()?.let(resources::getString)
            gameLaunchNotice = message?.let {
                LibraryLaunchNotice(sheet.game.gameId.toString(), sheet.authority, it, null)
            }
            if (started == UnifiedProviderStart.Sent || started is UnifiedProviderStart.Said) closePlayWith(sheet)
            else sheet.finish(op, LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent(started.text())))
        }
    }
    /** Access owns no old Play/capture authority. Only the exact Ready request may open selection. */
    fun requestCoreAccess(sheet: LibraryPlayWithSheet, rendered: Any, request: RetroArchCoreAccessRequest) {
        if (coreAccess != null || !livePlayWith(sheet) || !sheet.inFront()) return
        val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return
        if (choices.coreAccessRequests.none { it === request } || !launcher.retireBeforeDispatch() || !sheet.admit(rendered)) return
        playWithSlot.handToCoreAccess(sheet, LibraryCoreAccess(sheet, request, viewing))
    }
    /** Retire a pending admission on window loss; admitted writes remain truthful and resolve using the same command. */
    fun playWithInputLost(sheet: LibraryPlayWithSheet) {
        if (!livePlayWith(sheet) || !launcher.retireBeforeDispatch()) return
        when (val state = sheet.state) {
            is LibraryPlayWithState.Provider -> {
                val pending = state.value as? ProviderPlayWithState.Saving ?: return
                sheet.job?.cancel()
                sheet.begin(LibraryPlayWithState.Provider(ProviderPlayWithState.Failed(pending)))
            }
            is LibraryPlayWithState.PendingChoice -> {
                sheet.job?.cancel()
                sheet.begin(LibraryPlayWithState.ChoiceFailed(state.option, state.choices, state.command))
            }
            is LibraryPlayWithState.Dispatching -> {
                sheet.job?.cancel()
                sheet.begin(LibraryPlayWithState.SavedNotSent(state.option, state.choices, state.confirmation))
            }
            else -> Unit
        }
    }
    coreAccess?.let { pending ->
        // A system picker stops the page and retires its sheet. The explicitly admitted read-grant request survives
        // only the same game/view; capture/input revisions remain retired and can never resume a launch.
        val sameView = viewing == pending.viewed && coreAccessView(pending.sheet.authority, liveAuthority()) &&
            currentGames.any { it === pending.sheet.game }
        if (sameView) androidx.compose.runtime.key(pending) {
            CoreAccessSelection(theme, pending.request, owns = {
                coreAccess === pending && liveStarted(lifecycle) && viewing == pending.viewed &&
                    coreAccessView(pending.sheet.authority, liveAuthority()) && currentGames.any { it === pending.sheet.game }
            }) { result ->
                if (playWithSlot.endCoreAccess(pending)) {
                    message = resources.getString(coreAccessMessage(result))
                }
            }
        } else LaunchedEffect(pending) { playWithSlot.endCoreAccess(pending) }
    }
    // A replaced view occurrence (new words, filter, scope, source or list) retires the sheet; the setters above also do
    // it synchronously, and livePlayWith compares the live authority at every step.
    LaunchedEffect(viewOccurrence) { playWith?.let { if (!it.authority.matches(liveAuthority())) stopPlayWith() } }
    /**
     * Show all (baseline 250): the whole presentation filter back to All games in one step: platform, Favorites or
     * Hidden view, letter, typed and heard words and search scope. First, at once, everything that acted for the old
     * view is retired: the microphone, picking and its Select all read, the search pool's preparation, the running game
     * search and letters read (250 C1: before the next composition), the platform menu, options, scrape chooser, game
     * view and pull-down, and the held browse occurrence when it is about to be replaced ([replaceBrowse], or a
     * platform or letter in force), so no late answer lands. A Play already sent keeps its own acknowledgment. It never
     * unhides a game, changes a Favorite, a mapping or a folder, saves a preference or launches anything.
     */
    fun showAll(replaceBrowse: Boolean = false) {
        proofSearchPreview = null
        stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire()
        jumpOwner.pause()
        gameScopeOwner = Any()
        voice.controller.cancel()
        filterTurn++
        pools.retire(poolKey(liveChoice()))
        endSelecting()
        platformMenu = null; options = null; batch.closeOffer(); viewing = null; picking = false; refusedFor = null
        if (replaceBrowse || view != null || letter != null) pages.release()
        view = null
        letter = null; matchSort.hideLetters()
        searchWords.clear()
    }
    // The same view read again from the start: what acted for the old read is retired, the filter is kept.
    fun reloadSameView() {
        proofSearchPreview = null
        stopPlayWith(); detailsReturn = null; cardReturn = null
        platformOwner.retire(); jumpOwner.pause(); gameScopeOwner = Any()
        voice.controller.cancel(); filterTurn++; pools.retire(poolKey(liveChoice()))
        endSelecting()
        platformMenu = null; options = null; batch.closeOffer(); viewing = null; picking = false; refusedFor = null
        pages.release()
        reload++
    }
    // A committed change to the library from elsewhere, or a finished scan: All games, everything read again.
    fun libraryChanged() {
        proofSearchFocus = null
        SearchStabilityTrace.record { "view_invalidation reason=library-change reload=$reload genres=$genreReload" }
        // Keep the explicit navigation intent, while retiring every old chooser control before the reset below.
        val keepPicker = picking
        if (keepPicker) pickerEpoch = Any()
        if (liveChoice().collection != null) reloadSameView() else { showAll(replaceBrowse = true); reload++ }
        picking = keepPicker
    }
    // Only the content-hash and alias proofs moved, as after a scan's background hashing (baseline 1093): the games are
    // the same, so the person's platform, letter and words stay and the page is read again whole under the new proofs;
    // it never goes back to All (INV-852, baseline 1162). Select mode ends as for any re-read; its ticks are kept.
    fun liveProofFocusScope() = ProofSearchFocus.Scope(
        LibraryQueryContext(if (searchScope.games) liveWords().trim() else "", liveChoice().filter?.platformId, reload, genreReload),
        liveChoice(), gameScopeOwner, selectionRead)

    fun proofChanged() {
        SearchStabilityTrace.record { "view_invalidation reason=alias-proof-change reload=$reload genres=$genreReload" }
        val before = liveProofFocusScope()
        val input = anchorInput.value
        val focused = if (hostView.hasWindowFocus() && started && query is LibraryQuery.Ready &&
            query.context == before.query && choiceView == before.view) {
            anchor.focusedCard?.takeIf { gameKey -> query.games.any { it.gameId.toString() == gameKey } }
        } else null
        val wanted = focused ?: proofSearchFocus?.takeIf { it.holds(before, input) }?.gameKey
        val picture = if (started && query is LibraryQuery.Ready && query.context == before.query &&
            choiceView == before.view && hostView.hasWindowFocus()) {
            grid.layoutInfo.visibleItemsInfo.asSequence().mapNotNull { item ->
                val key = item.key as? String ?: return@mapNotNull null
                val render = proofCardRenders[key] ?: return@mapNotNull null
                if (render.occurrence !== query.occurrence) return@mapNotNull null
                render.picture?.let { ProofCardPlacement(it, item.offset, item.size) }
            }.take(PROOF_PREVIEW_CARD_LIMIT).toList()
        } else emptyList()
        val keepPicker = picking
        if (keepPicker) pickerEpoch = Any()
        reloadSameView()
        picking = keepPicker
        val after = liveProofFocusScope()
        proofSearchFocus = wanted?.let { ProofSearchFocus(it, after, input) }
        if (picture.isNotEmpty()) proofSearchPreview = ProofSearchPreview(after, letter, input, picture)
    }
    retireSelectedInputs = ::libraryChanged
    // A publication of the unified index (PC and Steam, Android games) reloads the open Library (INV-747); the value
    // seen when it opened is its own starting point, never a change.
    val unifiedSeen by com.goldenageretro.launcher.apps.AndroidGameList.unifiedPublished.collectAsState()
    var unifiedBase by remember { mutableStateOf(unifiedSeen) }
    LaunchedEffect(unifiedSeen) {
        if (unifiedSeen != unifiedBase) {
            SearchStabilityTrace.record { "source_invalidation operation=unified-publication sequence=$unifiedSeen" }
            unifiedBase = unifiedSeen
            libraryChanged()
        }
    }
    // Whether anything narrows the view now, read live (baseline 250 C1).
    fun liveFiltered(): Boolean = view != null || letter != null || liveWords().isNotBlank()
    // The committed library is watched while the page is shown in a scope with games (baseline 250 C1; a pages,
    // settings or help search reads nothing, baseline 248); Retry and the page's own saves tell it.
    val changes = rememberLibraryChangeWatch(shelf, active = !searching || searchScope.library, liveActive = { !liveResourceOnly() },
        includeCollections = choiceView.collection != null, includeGenres = true,
        scopeOwner = gameScopeOwner, liveScopeOwner = { gameScopeOwner }, filtered = ::liveFiltered,
        onProofChanged = { proofChanged() }) { libraryChanged() }
    // Genre-only hints use this observer's existing asks. The Library clock remains the reset authority; a genre
    // marker change refreshes only the search input, preserving words/platform and an open editor/companion.
    val genreWatchScope = gameScopeOwner
    LaunchedEffect(changes.asks, changes.started, changes.observeFailed, choiceView, reload, genreWatchScope) {
        val asked = changes.asks
        val owner = changes.owner
        val at = choiceView
        val load = reload
        val version = genreReload
        fun current() = changes.owner === owner && changes.asks == asked && changes.started && started &&
            gameScopeOwner === genreWatchScope && liveChoice() == at && reload == load && genreReload == version && !liveResourceOnly()
        if (asked == 0 || !current()) return@LaunchedEffect
        val authority = if (changes.observeFailed) null else resultOrNull { LibraryBackgroundWork.run {
            withContext(Dispatchers.IO) { checkNotNull(LibraryEffectiveGenreSearchInput.authority(context)) }
        } }
        if (!current()) return@LaunchedEffect
        if (authority == null || preparedGenreAuthority != null && preparedGenreAuthority != authority)
            genreRefreshPending = true
        else preparedGenreAuthority = authority
    }
    val genreInputOwned = options != null || viewing != null || batchOffer != null || capturedOffer != null ||
        platformMenu != null || selecting || picking || showProgress || playWith != null || coreAccess != null ||
        captureOpening != null || favoriteOpening != null || voice.controller.talk.let {
            it is TalkState.Listening || it is TalkState.Finishing || it.asking()
        }
    val genreRefreshDeferred = GenreRefreshPolicy.shouldDeferObserverInvalidation(
        genreInputOwned, query, retryRequested = genreRetryPending)
    LaunchedEffect(genreRefreshPending, genreRetryPending, genreRefreshDeferred, started) {
        if ((!genreRefreshPending && !genreRetryPending) || genreRefreshDeferred || !started) return@LaunchedEffect
        proofSearchPreview = null
        SearchStabilityTrace.record { "view_invalidation reason=genre-authority-refresh reload=$reload genres=$genreReload" }
        pools.retire(poolKey(liveChoice()))
        preparedGenreAuthority = null
        genreRefreshPending = false
        genreRetryPending = false
        genreReload++
    }
    // Wait for the first current Library page before starting optional work. Other scopes prepare on demand.
    val warmKey = poolKey(choiceView)
    val canWarmSearch = started && choiceView == ALL_VIEW && !searching && letter == null && !lettersMode &&
        !genreInputOwned && !genreRefreshPending && !genreRetryPending && browseCurrent &&
        !pageLoading && !pageFailed && exclusions != null && (pages.countFor(browseView) ?: 0L) > 0L
    LaunchedEffect(pools, warmKey, canWarmSearch) {
        if (!canWarmSearch || !started || liveResourceOnly() || liveWords().isNotBlank() ||
            poolKey(liveChoice()) != warmKey || !pages.holds(browseView)) return@LaunchedEffect
        try {
            // The same owner serves queries and drops a failed read so the next explicit search can retry.
            pools.await(warmKey, poolRead(ALL_VIEW,"idle-prewarm"))
        } finally {
            // Stop speculative work. An active query or letters reader may already share this producer.
            if (liveResourceOnly() || (!started && liveWords().isBlank() && !lettersState.value)) pools.retire(warmKey)
        }
    }
    // Reuse the existing Room/lifecycle asks, including resume; never start a second observer or a timer.
    val selectedWatchChoice = choiceView
    val selectedWatchReload = reload
    val selectedWatchScope = gameScopeOwner
    LaunchedEffect(changes.asks, changes.started, changes.observeFailed, selectedWatchChoice, selectedWatchReload, selectedWatchScope) {
        val fence = collectionFence ?: return@LaunchedEffect
        val asked = changes.asks
        val owner = changes.owner
        fun current() = changes.owner === owner && changes.asks == asked && changes.started && started &&
            gameScopeOwner === selectedWatchScope && liveChoice() == selectedWatchChoice && reload == selectedWatchReload && !liveResourceOnly()
        if (asked == 0 || !current()) return@LaunchedEffect
        if (changes.observeFailed) {
            if (fence.invalidate()) libraryChanged()
            return@LaunchedEffect
        }
        val read = resultOrNull { LibraryBackgroundWork.run { withContext(Dispatchers.IO) {
            LibrarySearchInput.platforms(context, selectedWatchChoice.scope, selectedWatchChoice.filter, selectedWatchChoice.collection)
        } } }
        if (!current()) return@LaunchedEffect
        if (fence.observe((read as? LibraryPlatformRead.Ready)?.collection)) libraryChanged()
    }
    // Test-only access invokes the real callbacks and observes their actual source ownership; the default is absent.
    if (collectionProbe != null) SideEffect {
        val renderedReload = reload
        val renderedChoice = choiceView
        collectionProbe(LibraryCollectionBrowserProbe(choiceView, viewCount(), collectionFence?.proof,
            choose = ::pick, explicitAll = { pick(null) }, changed = ::libraryChanged,
            heldCurrent = { renderedReload == reload && renderedChoice == liveChoice() && collectionFence?.blocked != true }))
    }
    // A landing or Back carries small view/query scalars only; each closes all prior readers/actions first.
    var restoreTaken by remember { mutableStateOf<LocalReturn?>(null) }
    LaunchedEffect(landing, restore) {
        val request = landing
        if (request != null) {
            showAll(replaceBrowse = true)
            // Exactly the admitted row's view, scope and nullable membership together (254 R1); never a sentinel.
            view = request.view.takeUnless { it == ALL_VIEW }
            reload++
            onLandingTaken(request)
        } else if (restore != null && restoreTaken !== restore) {
            val priorView = view
            showAll(replaceBrowse = true)
            // A Back that carries a Library origin restores exactly its view (null: All); any other keeps the view in
            // force. Presence is the additive flag, not a sentinel: an absent origin never borrows a Library view.
            view = if (restore.libraryViewPresent) restoredView(restore) else priorView
            searchWords.restore(restore.query, restore.heard)
            restoreTaken = restore
            reload++
            // Acknowledge only this exact object, and only now that it is applied (254 R1, Returned correction).
            onRestoreTaken(restore)
        }
    }

    val section = LocalSection(local.lookup?.takeUnless { it is LocalLookup.Hits || it is LocalLookup.Unavailable },
        typedGoTo = local.answer?.heard == false,
        refused = refusedFor != null && refusedFor === local.occurrence,
        onOpen = { row -> local.answer?.let { openLocal(row, it) } },
        onSettings = { shell?.openSettings() }, onManual = { shell?.openManual() },
        platforms = null)
    val localShown = section.entries.isNotEmpty()
    // The live authorities a jump is admitted against (255 C3), read at the instant of an issue and again after the
    // scroll suspension: whether the page is started, whether a capture is open now and its revision, and whether any
    // modal covers the cards (options, game view, scrape offer, platform menu, pull-down, picking, scrape progress). The
    // A resolved matching projection may remain behind a modal; unfinished work is retired at takeover.
    fun liveJump(): JumpLive = JumpLive(started,
        voice.controller.captureRevision,
        voice.controller.talk.let { it is TalkState.Listening || it is TalkState.Finishing || it.asking() },
        options != null || viewing != null || batchOffer != null || platformMenu != null ||
            selecting || picking || showProgress || playWith != null)
    // The owner reads these live each time its jump job runs, so it always validates against the newest state: the live
    // authorities, the grid scroll surface, and the leading-row offset of the combined All grid (the local rows and the
    // games header before the cards). Picking an alphabet group or an L1/R1 step jumps to that group's first match in the
    // Title A–Z order (baseline 255); the same grid scrolls, the words, scope and relevance counts are unchanged, no page
    // is read, and an empty or unknown group does not move.
    jumpOwner.configure(::liveJump, awaitRendered = { expected ->
        snapshotFlow { renderedOrder }.first { it === expected }
    }, scrollTo = { at -> grid.scrollToItem(at) },
        lead = { if (localShown) section.entries.size + 1 else 0 })
    // The leading rows before the cards in the combined All grid, read live for the card focus return (260 C2).
    val cardsLead by rememberUpdatedState(if (query != null && localShown) section.entries.size + 1 else 0)
    // A closed Play with sheet's focus goes back to the exact card its options were opened from (260 C3), once, through
    // the shared [returnFocus]: only while the request is current, nothing covers the cards (no sheet, options, game view,
    // scrape chooser or progress, platform menu, pull-down, picking, capture or question), the page is actually
    // started, the authority it was opened under is still the live one, that exact card is still in the current cards,
    // and nobody has used the page since the request. It waits only for the page's window; a card scrolled away is
    // brought to its current index once; focus moves only after that card is laid out, one frame and a recheck of all.
    LaunchedEffect(cardReturn) {
        val request = cardReturn ?: return@LaunchedEffect
        fun owns(): Boolean = cardReturn === request && playWith == null && options == null && viewing == null &&
            batchOffer == null && platformMenu == null && !picking && !selecting && !showProgress &&
            voice.controller.talk.let { !(it is TalkState.Listening || it is TalkState.Finishing) && !it.asking() } &&
            started && liveStarted(lifecycle) && request.authority.matches(liveAuthority()) &&
            currentCards.any { it.gameId.toString() == request.gameKey }
        returnFocus(cardFocus, pageInput, request.since, windowInfo, hostView, ::owns,
            placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == request.gameKey } },
            bringIntoView = {
                val position = currentCards.indexOfFirst { it.gameId.toString() == request.gameKey }
                if (position >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == request.gameKey }) {
                    grid.scrollToItem(cardsLead + position)
                }
            })
        if (cardReturn === request) cardReturn = null
    }
    // Closure 327 (INV-21): the exact viewport and focused game survive a tab away and Back, and Activity recreation,
    // through the Library session's own saved holder. Only small scalars are saved: the first shown item's key, its
    // index (a paging bound, never an identity), its offset and the focused game's UUID; never a match list, reader,
    // pending launch or heard words, and no game at all while heard words are in force. A returning page restores them
    // once, only after the current source's real data is admitted and laid out with its current keys, and only while the
    // page is started with its window; page input, a changed source, a covering modal, capture or disposal ends the
    // request. A game no longer in the current cards falls back to what is shown; recording then resumes from it.
    // [LibraryGridAnchor] holds the four saved scalars and, in memory only, which card holds focus now, which held it
    // last and whether focus is anywhere in the page.
    // One restore request for this Library session, only when a saved anchor came back; recording waits until it ends,
    // so an initial empty or loading grid can never overwrite the anchor it is about to restore.
    val anchorRestore = remember { if (anchor.key != null) Any() else null }
    var anchorSettled by remember { mutableStateOf(anchorRestore == null) }
    // Set once a restored focus is requested, so the shell's first-entry steer to the first card cannot replace it.
    var focusRestored by remember { mutableStateOf(false) }
    // The card the restored focus goes to, attached only to that card while its return is pending and, once it holds
    // the restored focus, until focus leaves it.
    var anchorFocusKey by remember { mutableStateOf<String?>(null) }
    val anchorCardFocus = remember { FocusRequester() }
    // The inert first-entry target the page offers while a restore owns its initial focus (never requested).
    val anchorPrimary = remember { FocusRequester() }
    // Whether this composition's current source has its real data admitted (read live by the restore).
    val anchorReady by rememberUpdatedState(!localOnly && !talk.asking() && (if (query != null)
        query is LibraryQuery.Ready && (!matchSorted || order is MatchOrder.Ready || order is MatchOrder.Unavailable)
        else browseCurrent && !pages.loading && exclusions != null))
    val anchorBrowse by rememberUpdatedState(query == null)
    LaunchedEffect(grid) {
        snapshotFlow {
            val at = grid.firstVisibleItemIndex
            anchor.sample(grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.key as? String, at,
                grid.firstVisibleItemScrollOffset, heard = searchWords.isHeard).takeIf { anchorSettled }
        }.collect { sample -> if (sample != null) anchor.record(sample) }
    }
    LaunchedEffect(anchorRestore) {
        if (anchorRestore == null) return@LaunchedEffect
        val key = anchor.key
        val bound = anchor.index
        val offset = anchor.offset
        val focus = anchor.focus
        val since = anchorInput.value
        val source = listOf(liveWords(), searchScope, liveChoice(), letter, matchSorted, matchGroup, reload)
        fun owns(): Boolean = !anchorSettled && anchorInput.value == since && cardReturn == null &&
            listOf(liveWords(), searchScope, liveChoice(), letter, matchSorted, matchGroup, reload) == source &&
            playWith == null && options == null && viewing == null && batchOffer == null && platformMenu == null &&
            !picking && !selecting && !showProgress && !lettersMode && capturedOffer == null && coreAccess == null &&
            voice.controller.talk.let { !(it is TalkState.Listening || it is TalkState.Finishing) && !it.asking() }
        fun inFront(): Boolean = started && liveStarted(lifecycle) && windowInfo.isWindowFocused && hostView.hasWindowFocus()
        try {
            if (key == null) return@LaunchedEffect
            // The saved focused card holds the restore's focus target from the start, so it is attached however that
            // card is first laid out: by this restore's scroll, or already in view when the grid's own saved position
            // came back with the data (recreation), never only by a recomposition racing the focus request.
            anchorFocusKey = focus
            val restored = restoreLibraryGrid(key, bound, offset, grid,
                read = {
                    LibraryGridRestoreView(currentCards, cardsLead, anchorReady, anchorBrowse,
                        pages.next != null, pages.loading, pages.failed)
                }, owns = ::owns, inFront = ::inFront)
            if (!restored) return@LaunchedEffect
            // The exact focused card, through the shared [returnFocus] and its window, placement, frame and screen-reader
            // rechecks (260 C3), under the authority live now. This restore owns the page's initial focus, so the turn is
            // the page's explicit key and pointer input only: an earlier initial focus (the shell's first-entry steer
            // or the system's) is replaced, while any input from the person ends it and keeps the focus they chose.
            if (focus != null && owns() && currentCards.any { it.gameId.toString() == focus }) {
                val authority = liveAuthority()
                focusRestored = true
                returnFocus(anchorCardFocus, anchorInput, since, windowInfo, hostView,
                    owns = { owns() && authority.matches(liveAuthority()) && currentCards.any { it.gameId.toString() == focus } },
                    placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == focus } })
            }
        } finally {
            // Removing the requester from the card that now holds the restored focus rebuilds that card's focus chain and
            // drops the focus just restored, so it stays on that card only until focus leaves it (the card's own focus
            // callback below); it is never requested again, so it cannot move focus, scroll or launch later.
            if (anchor.focusedCard != anchorFocusKey) anchorFocusKey = null
            anchorSettled = true
        }
    }
    val proofFocusCovered by rememberUpdatedState(genreInputOwned || message != null || gameLaunchNotice != null)
    LaunchedEffect(proofSearchFocus, query, anchorReady, anchorSettled, proofFocusCovered, started) {
        val request = proofSearchFocus ?: return@LaunchedEffect
        fun eligible() = proofSearchFocus === request && request.holds(liveProofFocusScope(), anchorInput.value) &&
            started && liveStarted(lifecycle) && hostView.hasWindowFocus() &&
            !proofFocusCovered && cardReturn == null && anchorSettled
        fun finishRequest() {
            if (proofSearchFocus === request) proofSearchFocus = null
            if (proofSearchFocus?.gameKey != request.gameKey && anchor.focusedCard != request.gameKey &&
                anchorFocusKey == request.gameKey) anchorFocusKey = null
        }
        if (!eligible() || query == null || query is LibraryQuery.Unavailable || query is LibraryQuery.NoLibrary) {
            finishRequest()
            return@LaunchedEffect
        }
        if (query !is LibraryQuery.Ready || !anchorReady) return@LaunchedEffect
        val gameKey = request.target(queryOccurrence, query)
        if (gameKey == null) {
            finishRequest()
            return@LaunchedEffect
        }
        val authority = liveAuthority()
        anchorFocusKey = gameKey
        try {
            returnFocus(anchorCardFocus, anchorInput, request.inputTurn, windowInfo, hostView,
                owns = { eligible() && authority.matches(liveAuthority()) &&
                    currentCards.any { it.gameId.toString() == gameKey } },
                placed = { grid.layoutInfo.visibleItemsInfo.any { it.key == gameKey } },
                bringIntoView = {
                    val index = currentCards.indexOfFirst { it.gameId.toString() == gameKey }
                    if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == gameKey }) {
                        grid.scrollToItem(cardsLead + index)
                    }
                })
        } finally {
            if (eligible() && authority.matches(liveAuthority()) && anchor.focusedCard == gameKey) focusRestored = true
            finishRequest()
        }
    }
    SideEffect {
        renderedOrder = orderOccurrence.takeIf {
            matchSorted && orderedMatches != null && orderedMatches.games.isNotEmpty() && liveJump().active
        }
    }
    // The Title A–Z ordering is one charged operation (baseline 277); the owner still admits its outcome only for the held
    // occurrence and epoch after the wait. A full budget is the existing "sort unavailable" line, never an empty order.
    jumpOwner.bind(orderOccurrence, liveJump().active) { occ ->
        resultOrNull { LibraryBackgroundWork.run { withContext(Dispatchers.Default) {
            LibraryMatchOrder.title(occ.matches, primaryLocaleTag)
        } } }?.let { MatchOrder.Ready(occ, it) } ?: MatchOrder.Unavailable(occ)
    }
    // A microphone hold begun by touch takes over at once too; the key path abandons before it starts capture. Any
    // capture, any modal, or a stop retires a pending jump at the boundary, before the order it waits for can arrive, so
    // a closed modal or a resume never replays an old jump (baseline 255 C3); the owner also compares the capture
    // revision and re-validates these authorities across the scroll suspension, so a jump never slips through.
    val jumpBlocked = !started || listening || options != null || viewing != null || batchOffer != null ||
        platformMenu != null || selecting || picking || showProgress || playWith != null
    com.goldenageretro.launcher.appearance.LibraryThemeViewPrivacy(
        com.goldenageretro.launcher.appearance.ThemeLibraryContent(words, searchWords.isHeard, talk,
            jumpBlocked || message != null || gameLaunchNotice != null, currentCards, providerRows))
    LaunchedEffect(jumpBlocked) { if (jumpBlocked) { if (listening) platformOwner.abandonOpening(); jumpOwner.pause() } }

    // With nothing narrowing the view, an uncertain membership move hides nothing and is taken into the base.
    val filterActive = view != null || letter != null || words.isNotBlank()
    LaunchedEffect(filterActive) { if (!filterActive) changes.filterCleared() }
    // A saved Favorite or Hide of the page's own is a library change too (baseline 250): All games at once, and the
    // store's own record of it is not taken for a second change. The write's own refresh is kept.
    fun ownChange(change: ShelfChange, starting: LibraryChangeStamp?) {
        if (changes.ownChange(change, starting)) {
            if (liveChoice().collection != null) libraryChanged() else showAll()
        }
    }
    fun favorite(game: LibraryGamePreview) {
        if (playWith != null) return
        val starting = changes.checkpoint.stamp
        scope.launch {
            val want = game.favorite != true
            val change = resultOrNull { withContext(Dispatchers.IO) { shelf.favoriteStamped(game, want) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            when (change.write) {
                ShelfWrite.Saved -> {
                    val at = pages.games.indexOfFirst { it.gameId == game.gameId }
                    val shown = pages.games.getOrNull(at)
                    val revision = change.fieldRevision
                    val generation = change.after?.generation
                    if (shown != null && revision != null && generation != null &&
                        generation == changes.checkpoint.stamp?.generation && shown.identityLinkRevision == game.identityLinkRevision &&
                        shown.favoriteRevision == game.favoriteRevision) {
                        // Field revisions are global committed revisions, never a guessed old+1 (252).
                        pages.games[at] = shown.copy(favorite = want, favoriteRevision = revision)
                    }
                    reload++
                    favoriteChanges++
                    message = null
                    ownChange(change, starting)
                }
                ShelfWrite.ChangedElsewhere -> { message = resources.getString(R.string.browser_favorite_changed); reload++ }
                ShelfWrite.NotSaved -> message = resources.getString(R.string.browser_favorite_not_saved)
            }
        }
    }
    /**
     * Hide (or Show again) from the options [opening] (260 C4). Admitted only while it is still the open options, nothing
     * else owns input (no Play with sheet, game view, picking, scrape chooser or menu), the page is actually started, the
     * authority its card was rendered under is still the live one and its exact game is still shown; the options
     * dialog has already checked that its own window is in front. The opening is retired synchronously before the first
     * durable write. The write's durable effects (reload, the page's own change) always apply, also after a stop; its
     * message is written only if no newer message replaced the one shown at admission. Favorite/hidden semantics are the
     * store's own, unchanged.
     */
    fun hideFromOptions(opening: OptionsOpening) {
        if (options !== opening || playWith != null || viewing != null || selecting || batchOffer != null ||
            platformMenu != null || picking || showProgress || !started || !liveStarted(lifecycle) || !opening.authority.matches(liveAuthority()) ||
            currentGames.none { it === opening.game }) return
        options = null
        val game = opening.game
        val hide = liveChoice().scope != LibraryBrowseScope.LOCAL_HIDDEN
        val starting = changes.checkpoint.stamp
        val shownBefore = message
        scope.launch {
            val change = resultOrNull { withContext(Dispatchers.IO) { shelf.hideStamped(game, hide) } }
                ?: ShelfChange(ShelfWrite.NotSaved)
            val unchanged = message == shownBefore
            when (change.write) {
                ShelfWrite.Saved -> { if (unchanged) message = null; reload++; ownChange(change, starting) }
                ShelfWrite.ChangedElsewhere -> {
                    if (unchanged) message = resources.getString(R.string.browser_favorite_changed)
                    reload++
                }
                ShelfWrite.NotSaved -> if (unchanged) message = resources.getString(R.string.browser_hide_not_saved)
            }
        }
    }
    // The same current count, including folder exclusions, now belongs under the left list (owner399).
    @Composable fun ResultCount(naturalHeights: HeaderUnits? = null) {
        val total = viewCount()
        val matches = matched
        when {
            matches != null -> LibraryNaturalHeight(naturalHeights, "result-count") {
                Copy(pluralStringResource(R.plurals.browser_found, matches.size,
                    numbers.format(matches.size)), theme, MetricRole.CAPTION, ColorRole.FOCUS)
            }
            !searching && total != null -> LibraryNaturalHeight(naturalHeights, "result-count") {
                Copy(stringResource(R.string.browser_shown, numbers.format(shownGames.size),
                    numbers.format(total)), theme, MetricRole.CAPTION, ColorRole.FOCUS)
            }
        }
    }
    val deckBus = LocalThorDeckBus.current
    var focusedGameKey by remember { mutableStateOf<String?>(null) }
    // Prevent stale lower-screen Game Details when Random, Collections, Discover, Broadcast, or PlatformMenu opens.
    val modalActive = (deckBus != null && deckBus.activeModal != ThorDeckModal.NONE) || platformMenu != null
    LaunchedEffect(modalActive) {
        if (modalActive) {
            if (viewing != null) { detailsReturn = null; viewing = null; gameLaunchNotice = null }
            deckBus?.cinemaMedia = null
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val narrow = maxWidth < NARROW
    // Separate active natural-height owners; none reports into the shell's header units.
    val cardFooterHeights = remember { HeaderUnits() }
    val sidebarPinnedHeights = remember { HeaderUnits() }
    val sidebarRowHeights = remember { HeaderUnits() }
    val sidebarCountHeights = remember { HeaderUnits() }
    // [sheet]: the phone pull-down, drawn nearly opaque over the page as the approved design shows it.
    @Composable fun PlatformPanel(modifier: Modifier, sheet: Boolean = false) {
        val epoch = pickerEpoch
        val panelWindow = androidx.compose.ui.platform.LocalView.current
        fun current(): Boolean = !sheet || picking && pickerEpoch === epoch && started &&
            liveStarted(lifecycle) && panelWindow.hasWindowFocus()
        @Composable fun EntryRow(name: String, games: Long?, selected: Boolean,
            naturalHeights: HeaderUnits = sidebarRowHeights,
            onMore: (() -> Unit)? = null, onClick: () -> Unit) {
            PlatformRow(theme, name, games, selected, naturalHeights = if (sheet) null else naturalHeights,
                onMore = onMore?.let { action -> { if (current()) action() } }) {
                if (current()) onClick()
            }
        }
        Column(modifier.background(if (sheet) theme.ink(ColorRole.SURFACE).copy(alpha = SHEET_GLASS) else theme.glass(),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            // The pull-down names itself; the sidebar needs no title or platform count (Doug, 2026-11-05: "I dont think we
            // need to know how many platforms at the top"), so the list keeps the room (INV-610).
            if (sheet) Copy(stringResource(R.string.browser_platforms), theme, weight = 700)
            // Favorites alone is pinned above the scrolling list, so it never scrolls away (INV-610).
            // A row is marked only when its exact view is the one in force (254 R1); a scope with a platform, such as
            // Favorites · SNES, marks none and is named whole by the active filter line.
            val favView = PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, choiceView.collection)
            val hidView = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection)
            EntryRow(theme.label(com.goldenageretro.theme.ThemeLabel.FAVORITES) ?: stringResource(R.string.browser_favorites_row), favorites, choiceView == favView,
                naturalHeights = sidebarPinnedHeights, onMore = {
                    if (started && liveStarted(lifecycle) && hostView.hasWindowFocus() &&
                        renderedAuthority.matches(liveAuthority()) && favoriteOpening == null && captureOpening == null &&
                        playWith == null && options == null && viewing == null && capturedOffer == null) {
                        favoriteOpening = FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId)
                        picking = false
                    }
                }) { pick(favView) }
            // The platform list fades at its foot while more of it is below (INV-817).
            // Clip inside the scrolling viewport so the last visible row never collides with ResultCount below.
            val platformList = androidx.compose.foundation.lazy.rememberLazyListState()
            LazyColumn(Modifier.weight(1f).clipToBounds().fadeWhenMoreBelow(platformList), state = platformList,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Hidden and All platforms lead the list (INV-479 as amended 2026-11-05): with only Favorites pinned the
                // list keeps its height in a short landscape panel, so the way back is always composed and reachable.
                item(key = ROW_VIEWS) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // Hidden is a durable choice, never a temporary filter. It is offered while games are hidden, while
                        // its count cannot be read (null shows no invented number, 250/252) and while it is the view shown,
                        // so nobody is left in it; with nothing hidden it is not offered (decision 21, October 13).
                        if (hiddenCount == null || hiddenCount != 0L || choiceView == hidView) {
                            EntryRow(stringResource(R.string.browser_hidden_row), hiddenCount, choiceView == hidView) { pick(hidView) }
                        }
                        // All platforms is always drawn: the way back from every view. Its count shows only when this read
                        // succeeded (baseline 245). Hold or Select on it opens the menu for every game shown (baseline 611).
                        EntryRow(theme.label(com.goldenageretro.theme.ThemeLabel.ALL_PLATFORMS) ?: stringResource(R.string.browser_all_platforms),
                            unifiedAll.takeIf { ordinary }, view == null,
                            onMore = { platformOwner.abandonOpening(); jumpOwner.pause(); platformMenu = ALL_MENU; picking = false }) { pick(null) }
                    }
                }
                // The other places open from the head of the list, never pinned (INV-610): pinned beside Favorites, Hidden
                // and All platforms they filled the Thor's panel (3-button navigation, Oct 25), so no platform row was
                // drawn and the count beneath was cut in half.
                item(key = ROW_PLACES) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // The optional panels (IMP-26.07), as ordinary rows above the platforms.
                        LibraryPanels(theme) { label, onClick -> EntryRow(label, null, false) { onClick() } }
                        // Random game (IMP-26.04): the slot machine over the playable, unhidden games.
                        onRandomGame?.let { open -> EntryRow(stringResource(R.string.reel_title), null, false) { open() } }
                        // Android (IMP-07.07): the installed Android games, in their own view.
                        onAndroidGames?.let { open -> EntryRow(stringResource(R.string.android_games_title), null, false) { open() } }
                        // Collections (IMP-07.03): the person's own groups of games.
                        onCollections?.let { open -> EntryRow(stringResource(R.string.collections_title), null, false) { open() } }
                        // Discover (IMP-18): releases whether or not they are in the Library.
                        onDiscover?.let { open -> EntryRow(stringResource(R.string.discover_title), null, false) { open() } }
                        // PC and Steam (IMP-30.03, IMP-30.04): other apps' game shortcuts.
                        onShortcuts?.let { open -> EntryRow(stringResource(R.string.shortcuts_title), null, false) { open() } }
                    }
                }
                // The rows last read, kept while they are read again or cannot be read, but counted only when this read
                // succeeded (baseline 245). When they could never be read, All and Hidden still stay, so another view is
                // always in reach.
                val list = platformsRead.last
                if (list != null || platformsRead is LibraryRead.Unavailable) {
                    // The person's own order, and the platforms they took off the list (INV-826).
                    val arranged = PlatformArrangement.arrange(list?.second.orEmpty(), { it.platformId }, arrangement)
                    // Keys are prefixed so a stored platform key can never equal another kind's.
                    items(arranged.shown, key = { entry -> entry.platformId?.let { ROW_PLATFORM + it } ?: ROW_UNCLASSIFIED }) { entry ->
                        val rowView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(entry.platformId), choiceView.collection)
                        EntryRow(platformViewName(rowView), entry.games.takeIf { platforms != null }, choiceView == rowView,
                            onMore = entry.platformId?.let { { platformOwner.abandonOpening(); jumpOwner.pause(); platformMenu = it; picking = false } }) {
                            if (ordinary || selectedPlatformsRead.readyFor(reload)?.let {
                                collectionFence?.admits(it.collection) == true
                            } == true) pick(rowView)
                        }
                    }
                    // A provider's row has no menu of its own: its games are another app's (step 3).
                    items(providerRows, key = { (key, _) -> ROW_PROVIDER + key }) { (key, count) ->
                        val rowView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(key), choiceView.collection)
                        EntryRow(platformViewName(rowView), count, choiceView == rowView) { pick(rowView) }
                    }
                    // The platforms taken off the list, behind one row; opened, each is listed with its games as before
                    // and its menu puts it back (INV-826).
                    if (arranged.hidden.isNotEmpty()) {
                        item(key = ROW_ARRANGED_HIDDEN) {
                            EntryRow(stringResource(if (hiddenPlatformsOpen) R.string.arrange_hidden_row_open else R.string.arrange_hidden_row),
                                arranged.hidden.size.toLong(), false) { hiddenPlatformsOpen = !hiddenPlatformsOpen }
                        }
                        if (hiddenPlatformsOpen) items(arranged.hidden, key = { entry -> ROW_ARRANGED_HIDDEN + entry.platformId }) { entry ->
                            val rowView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter(entry.platformId), choiceView.collection)
                            EntryRow(platformViewName(rowView), entry.games.takeIf { platforms != null }, choiceView == rowView,
                                onMore = entry.platformId?.let { { platformOwner.abandonOpening(); jumpOwner.pause(); platformMenu = it; picking = false } }) {
                                pick(rowView)
                            }
                        }
                    }
                }
            }
            if (!sheet) {
                Box(Modifier.fillMaxWidth().padding(top = 4.dp)
                    .background(theme.ink(ColorRole.INSET).copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp)) {
                    ResultCount(sidebarCountHeights)
                }
            }
        }
    }
    // The list cannot be shown when its removed and unticked folders, or its own first read, cannot be read; it is still
    // on its way while either is being read. A failed later page keeps the cards and says so.
    val gridFailed = exclusionsFailed || (pageFailed && shownGames.isEmpty())
    val gridLoading = !gridFailed && (pageLoading || exclusions == null)
    val countsLoading = (platforms == null && !platformsRead.failedFor(reload)) ||
        (hiddenCount == null && !hiddenRead.failedFor(reload))
    val partlyFailed = readFailed || (pageFailed && shownGames.isNotEmpty())
    // Retry reads everything for the current view again (baseline 245): words and platform stay as they are, nothing is
    // launched and nothing saved is changed.
    // Retry also checks the library's changes again (baseline 250); it alone never resets the filter.
    fun retry() { jumpOwner.pause(); reload++; changes.retry() }
    // Committed changes that cannot be checked now keep the filter and say so, with Retry; never "unchanged".
    val changesUnknown = changes.unavailable && !localOnly
    // Only this admitted All-platforms page proves a published empty view; sidebar zero also means never built.
    val publishedEmptyLibrary = ordinary && choiceView.scope == LibraryBrowseScope.LIBRARY_VISIBLE &&
        choiceView.filter == null && letter == null && pages.countFor(browseView) == 0L
    val emptyLibraryCopy = if (publishedEmptyLibrary) R.string.browser_empty_published else R.string.browser_empty
    // The one action the page offers (baseline 179), decided once, by the cards' own branches in their order (the cards
    // below use it): shown at the head of the footer, never inside the cards' fixed reserve. A truly empty library keeps
    // its own action; anything unread offers Retry (baseline 245).
    fun offer(): Offer? = when {
        talk.asking() -> null
        // A pages, settings or help search shows its own explanations; the browse page's offers are not for it.
        localOnly -> null
        // A search in a library never built keeps the empty library's own action (baseline 560).
        query is LibraryQuery.NoLibrary -> Offer.ADD_FOLDERS
        query != null -> Offer.RETRY.takeIf { query is LibraryQuery.Unavailable || partlyFailed || changesUnknown }
        gridFailed -> Offer.RETRY
        shownGames.isEmpty() && (gridLoading || platforms == null) -> Offer.RETRY.takeIf { platformsRead.failedFor(reload) }
        shownGames.isEmpty() && platforms?.first == 0L && !hiddenOnly && hiddenCount == null ->
            Offer.RETRY.takeIf { hiddenRead.failedFor(reload) }
        shownGames.isEmpty() && platforms?.first == 0L && !hiddenOnly && (hiddenCount ?: 0L) > 0L -> Offer.OPEN_HIDDEN
        shownGames.isEmpty() && platforms?.first == 0L && !favoritesOnly -> Offer.ADD_FOLDERS
        partlyFailed || changesUnknown -> Offer.RETRY
        else -> null
    }
    // A paragraph in the cards' place reads line by line in its own bounded scroller, never clipped (baseline 179).
    @Composable fun Placeholder(text: String, color: ColorRole = ColorRole.MUTED) =
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Copy(text, theme, color = color) }
    val preview = proofSearchPreview
    val previewPicture = preview?.pictureFor(liveProofFocusScope(), letter, anchorInput.value, query,
        readHealthy = started && windowInfo.isWindowFocused && !proofFocusCovered && !genreRefreshPending && !changesUnknown &&
            changes.uncertain == null && !gridFailed && !partlyFailed)
    val primaryActivity = androidx.activity.compose.LocalActivity.current as? MainActivity
    DisposableEffect(primaryActivity, preview, previewPicture != null) {
        val retire = if (primaryActivity != null && preview != null && previewPicture != null) {
            primaryActivity.bindProofRefreshKeyDown {
                if (proofSearchPreview === preview) {
                    if (BuildConfig.DEBUG) FilterVerificationProbe.current?.observedPreviewKey()
                    anchorInput.bump()
                    proofSearchPreview = null
                    proofSearchFocus = null
                    true
                } else false
            }
        } else null
        onDispose { retire?.invoke() }
    }
    LaunchedEffect(preview, previewPicture) {
        if (preview == null) return@LaunchedEffect
        if (previewPicture != null) delay(PROOF_PREVIEW_MS)
        if (proofSearchPreview === preview) proofSearchPreview = null
    }
    @Composable fun ColumnScope.Cards() {
        // No title line over the cards: the sidebar already names and counts the platform (Doug, 2026-09-27).
        talkLine(talk)?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
        // A PC still streaming a title Goldenage sent through Moonlight, with Quit it (baseline 1149, INV-838).
        com.goldenageretro.launcher.shortcuts.StreamLeftRunning(theme)
        message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2) }
        // Cards shown while part of the library could not be read say so; Retry is in the footer (baseline 245).
        if (partlyFailed && !gridFailed && query !is LibraryQuery.Unavailable) {
            Copy(stringResource(R.string.browser_partly_unavailable), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2)
        }
        if (changesUnknown) Copy(stringResource(R.string.browser_changes_unavailable), theme, MetricRole.CAPTION,
            ColorRole.ACCENT, maxLines = 2)
        // Broader membership-only movement (including scan staging) proves no published change (252);
        // each narrowing is undone by its own control (owner 397): All platforms, Clear, the chosen letter.
        if (changes.uncertain != null && filterActive && !localOnly) Copy(stringResource(R.string.browser_changes_uncertain),
            theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2)
        val freshGenreCoverage = genreSearch?.genres as? GenreSearchCoverage.Coverage.Counted
        val genreCoverage = freshGenreCoverage ?: lastCount?.takeIf { it.first === genreSearch?.occurrence }?.second
        val genreUnknown = freshGenreCoverage != null && freshGenreCoverage.missing > 0 &&
            freshGenreCoverage.missing == freshGenreCoverage.eligible && matched?.isEmpty() == true
        // A measured Column sibling reserves space above the grid; placing it inside the grid's Box overlays cards.
        if (genreCoverage != null && genreCoverage.missing > 0) {
            val count = java.text.NumberFormat.getIntegerInstance().format(genreCoverage.missing)
            Copy(androidx.compose.ui.res.pluralStringResource(
                when {
                    genreUnknown -> R.plurals.voice_genre_all_missing
                    freshGenreCoverage != null -> R.plurals.voice_genre_some_missing
                    else -> R.plurals.browser_genre_last_checked
                },
                genreCoverage.missing, count), theme, MetricRole.CAPTION, ColorRole.MUTED)
        } else if (genreSearch != null && genreCoverage == null) {
            Copy(stringResource(R.string.browser_genre_coverage_pending), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        // Typed or heard words also find the device's own Android games and PC and Steam shortcuts (baseline 612).
        if (words.isNotBlank() && !selecting) com.goldenageretro.launcher.apps.DeviceGameMatches(theme, words)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val cardHeight = if (narrow) NARROW_CARD else maxHeight
            // The Library view the look keeps for the platform shown, else its default (IMP-32.05, INV-690). Favorites,
            // Hidden and collections take the default.
            val layout = theme.view(view?.filter?.platformId)
            // Title A–Z when a game query's matches are sorted (baseline 255), else the relevance ranking or the browse
            // list. The sorted projection holds the same identities, so counts and Select all are unchanged.
            val cards = when {
                query != null && matchSorted && orderedMatches != null -> orderedMatches.games
                query != null -> matched.orEmpty()
                else -> shownGames
            }
            // The game search's own line beside local results: still on its way, unreadable, or nothing matched.
            val gameStatus = when {
                query is LibraryQuery.Loading -> stringResource(R.string.browser_searching)
                query is LibraryQuery.Unavailable -> stringResource(R.string.browser_unavailable)
                query is LibraryQuery.NoLibrary -> stringResource(emptyLibraryCopy)
                genreUnknown && cards.isEmpty() -> stringResource(R.string.voice_genre_none)
                genreSearch != null && freshGenreCoverage == null && cards.isEmpty() ->
                    stringResource(R.string.browser_genre_no_matches)
                query != null && cards.isEmpty() -> stringResource(R.string.browser_no_matches, query.context.words)
                else -> null
            }
            // The game cards, the same in the browse grid and beside local results.
            fun LazyGridScope.gameCards(shown: List<LibraryGamePreview>) =
                itemsIndexed(shown, key = { _, g -> g.gameId.toString() }) { index, game ->
                    val gameKey = game.gameId.toString()
                    val renderOccurrence = (query as? LibraryQuery.Ready)?.occurrence
                    val proofRender = remember(renderOccurrence, gameKey) { renderOccurrence?.let(::ProofCardRender) }
                    DisposableEffect(proofRender, gameKey) {
                        if (proofRender != null) proofCardRenders[gameKey] = proofRender
                        onDispose {
                            if (proofCardRenders[gameKey] === proofRender) proofCardRenders.remove(gameKey)
                        }
                    }
                    val selectionSnapshot=selection?.snapshot
                    DisposableEffect(selection,game.gameId,selecting) {
                        if(selecting)composedSelections[game.gameId]=(composedSelections[game.gameId]?:0)+1
                        onDispose { if(selecting) {
                            val count=(composedSelections[game.gameId]?:1)-1
                            if(count<=0)composedSelections.remove(game.gameId) else composedSelections[game.gameId]=count
                        } }
                    }
                    // Only the card of the current focus-return request holds the focus target (260 C2).
                    val focusChain = Modifier
                        .then(if (gameKey == cardReturn?.gameKey) Modifier.focusRequester(cardFocus) else Modifier)
                        // The restored anchor's focus target, only on its saved card while that return is pending or that
                        // card still holds the focus it restored (327).
                        .then(if (gameKey == anchorFocusKey) Modifier.focusRequester(anchorCardFocus) else Modifier)
                        // Which card holds focus, for the session's saved anchor (closure 327, INV-21).
                        .onFocusChanged {
                            anchor.cardFocus(gameKey, it.isFocused)
                            if (it.isFocused) focusedGameKey = gameKey
                            // A settled restore's requester leaves its card once focus has left that card entirely.
                            if (!it.hasFocus && anchorSettled && anchorFocusKey == gameKey &&
                                proofSearchFocus?.gameKey != gameKey) anchorFocusKey = null
                        }
                    // While a saved anchor is still being restored, or after it restored focus, the first card is not
                    // the shell's first-entry target, so that steer cannot take the restored focus (327).
                    val primaryCard = index == 0 && !searchFirst && !focusRestored && anchorSettled
                    val cardSelection = if(selecting)selection?.token ?: renderedAuthority else null
                    val cardTicked = if (selecting && game.gameId in selection?.knownIds.orEmpty()) game.gameId in selection?.visible.orEmpty() else null
                    // A dialog or game view takes over the page: a pending platform opening ends first (254 R1), and so
                    // does any pending focus return. Nothing opens underneath an open Play with sheet (260 C2). The
                    // options open as one exact opening under the authority this card was rendered with, only while
                    // that authority is still the live one and this exact game is still shown (260 C4).
                    val cardOptions: () -> Unit = {
                        val cardAuthority = renderedAuthority
                        val owner=selection
                        if(selecting && owner!=null && selectionSnapshot!=null && owner.snapshot==selectionSnapshot &&
                            liveSelection(owner,cardAuthority) && currentGames.any { it===game }) {
                            owner.stop(); platformOwner.abandonOpening(); jumpOwner.pause(); viewing=gameKey
                        } else if (!selecting && playWith == null && cardAuthority.matches(liveAuthority()) &&
                            currentGames.any { it === game }) {
                            platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                            options = OptionsOpening(game, cardAuthority)
                        }
                    }
                    val cardOpen: () -> Unit = {
                        if (playWith != null) Unit
                        else if (selecting) toggle(game,renderedAuthority,selectionSnapshot)
                        else {
                            platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                            viewing = gameKey
                        }
                    }
                    // The list keeps its own card; the grid and the carousel draw covers (IMP-32.05).
                    val isViewingThis = gameKey == viewing
                    if (layout == com.goldenageretro.theme.LibraryView.LIST) ShelfCard(theme, game, art, coverStyle,
                        index.toLong() + 1L, Modifier.height(cardHeight).then(focusChain), primary = primaryCard,
                        footerHeights = cardFooterHeights, selectionOccurrence = cardSelection,
                        ticked = cardTicked, active = isViewingThis, onOptions = cardOptions, onOpen = cardOpen,
                        onPlay = { play(game, renderedAuthority, PlayWithOrigin.OPTIONS, hostView) },
                        onFavorite = { favorite(game) }, proofRender = proofRender)
                    else CoverCell(theme, game, art, coverStyle, index.toLong() + 1L, layout,
                        Modifier.coverCellSize(layout).then(focusChain),
                        primary = primaryCard, ticked = cardTicked, selectionOccurrence = cardSelection,
                        active = isViewingThis, onOptions = cardOptions, onOpen = cardOpen, proofRender = proofRender)
                }
            when {
                // A microphone or network question takes the cards' place, so its answers are in view (INV-175).
                talk.asking() -> Column(Modifier.fillMaxSize().background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                    .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    TalkQuestion(theme, talk, voice.controller, voice.allow)
                }
                // Pages, settings or help only (baseline 248): their own lazy list, at most 48 rows; no game is searched.
                localOnly && localShown -> LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    localItems(theme, section)
                }
                localOnly && local.lookup == null -> Placeholder(stringResource(R.string.browser_searching))
                localOnly -> Placeholder(stringResource(R.string.browser_no_matches, words.trim()))
                // All (baseline 248): the places found head the same grid as full-width rows, the games follow, still
                // counted, numbered and selected on their own; a game search still on its way or unreadable says so there.
                previewPicture != null -> ProofRefreshPicture(theme, previewPicture)
                 query != null && localShown -> LazyVerticalGrid(GridCells.Fixed(if (narrow) 1 else 2),
                    Modifier.testTag(BROWSER_GRID), state = grid, horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    localItems(theme, section)
                    item(key = LibraryGridAnchor.HEADER, span = { GridItemSpan(maxLineSpan) }) {
                        Copy(stringResource(R.string.search_group_games, matched?.size?.let(numbers::format) ?: "—"),
                            theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
                    }
                    if (gameStatus != null) item(key = GAMES_STATUS, span = { GridItemSpan(maxLineSpan) }) {
                        Copy(gameStatus, theme, MetricRole.CAPTION,
                            if (query is LibraryQuery.Unavailable) ColorRole.ACCENT else ColorRole.MUTED)
                    } else gameCards(cards)
                }
                // Never a blank area while something is on its way (found on the Flip 2 2026-09-28: 2,543 games took over ten
                // seconds to appear with nothing on screen).
                query is LibraryQuery.Loading -> Placeholder(stringResource(R.string.browser_searching))
                query is LibraryQuery.Unavailable -> Placeholder(stringResource(R.string.browser_unavailable), ColorRole.ACCENT)
                query is LibraryQuery.NoLibrary -> Placeholder(stringResource(emptyLibraryCopy))
                query != null && cards.isEmpty() -> Placeholder(checkNotNull(gameStatus))
                query == null && gridFailed -> Placeholder(stringResource(R.string.browser_unavailable), ColorRole.ACCENT)
                query == null && shownGames.isEmpty() && (gridLoading || countsLoading) ->
                    Placeholder(stringResource(R.string.browser_loading))
                // Every game hidden is not "no games": it says so and opens Hidden (found 2026-09-28 after Hide platform on the only
                // platform: the page asked the user to add game folders).
                // Its action is at the head of the footer (baseline 179), so the cards keep their reserve.
                offer() == Offer.OPEN_HIDDEN -> Placeholder(stringResource(R.string.browser_all_hidden), ColorRole.TEXT)
                offer() == Offer.ADD_FOLDERS -> Placeholder(stringResource(emptyLibraryCopy), ColorRole.TEXT)
                query == null && !pageLoading && shownGames.isEmpty() -> Placeholder(stringResource(when {
                    favoritesOnly -> R.string.browser_no_favorites
                    hiddenOnly -> R.string.browser_no_hidden
                    else -> R.string.browser_none_here }))
                // The view the look keeps for this platform (IMP-32.05): the same grid state in each, so the place, focus
                // returns and picking carry over when the view changes.
                layout == com.goldenageretro.theme.LibraryView.CAROUSEL -> LazyHorizontalGrid(GridCells.Fixed(1),
                    Modifier.testTag(BROWSER_GRID).align(Alignment.Center).fillMaxWidth()
                        .height(carouselHeight(maxWidth, maxHeight)).padding(vertical = gap), state = grid,
                    horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    gameCards(cards)
                }
                layout == com.goldenageretro.theme.LibraryView.GRID -> LazyVerticalGrid(GridCells.Adaptive(GRID_CELL_MIN),
                    Modifier.testTag(BROWSER_GRID), state = grid, horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    gameCards(cards)
                }
                else -> {
                    val listCols = when {
                        narrow -> 1
                        maxWidth >= 680.dp -> 3
                        else -> 2
                    }
                    LazyVerticalGrid(GridCells.Fixed(listCols), Modifier.testTag(BROWSER_GRID), state = grid,
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        gameCards(cards)
                    }
                }
            }
        }
        viewing?.let { id -> (if (query != null) matched.orEmpty() else shownGames).firstOrNull { it.gameId.toString() == id } }?.let { game ->
            // The details' Play with entry carries the exact rendered game and authority (260 C3): one callback object per
            // game and authority, so GameView can hold an armed X to that exact entry; it focuses its Play with action again
            // only for a fresh return request.
            val entryAuthority = renderedAuthority
            val entry = remember(game, entryAuthority) {
                if (game.platformId == null || PlayBlock.reason(game.platformId) == null)
                    ({ openPlayWith(game, entryAuthority, PlayWithOrigin.DETAILS) })
                else null
            }
            val launchNotice = gameLaunchNotice?.takeIf {
                it.gameId == game.gameId.toString() && it.authority.matches(entryAuthority)
            }
            // Play with was open from this view before Android rebuilt the screen: open it again (INV-659).
            LaunchedEffect(entry, started, playWithFor.value) {
                if (playWithSlot.reopensFor(game.gameId.toString())) entry?.invoke()
            }
            GameView(theme, game, art, onPlay = {}, onFavorite = { favorite(game) },
                onClose = {
                    if (playWith == null) { detailsReturn = null; viewing = null; gameLaunchNotice = null }
                },
                onPlayWith = entry, playWithOpen = playWith != null, playWithOwner = entryAuthority, playWithReturn = detailsReturn,
                onLaunch = { window -> play(game, entryAuthority, PlayWithOrigin.DETAILS, window) },
                launchStatus = launchNotice?.text, installHelp = launchNotice?.help, copyAndPlay = launchNotice?.copyAndPlay == true)
        }
        options?.let { opening ->
            // Play with and Hide from exactly this opening (260 C4): its own game and the authority its card was rendered
            // under; each acts only for this opening while its window is in front.
            val game = opening.game
            val entry = remember(opening) {
                if (game.platformId == null || PlayBlock.reason(game.platformId) == null)
                    ({ openPlayWith(game, opening.authority, PlayWithOrigin.OPTIONS) })
                else null
            }
            GameOptions(theme, opening, game, hidden = hiddenOnly,
                onDismiss = { if (options === opening) options = null },
                onPlayWith = entry?.let { open -> { pressed: Any -> if (pressed === options) open() } },
                onSelect = if (selection != null && !selecting) ({ pressed -> startSelecting(pressed) }) else null,
                onHide = { pressed -> if (pressed === opening) hideFromOptions(opening) })
        }
        // The Play with sheet (260), composed after the game view and options so its window is on top and owns input.
        playWith?.let { sheet ->
            val chooser: @Composable () -> Unit = {
            LibraryPlayWithDialog(theme, sheet, GameTitles.clean(sheet.game.title ?: ""),
                onPick = { rendered, option -> pickPlayWith(sheet, rendered, option) },
                onConfirm = { rendered -> confirmPlayWith(sheet, rendered) },
                onScope = { rendered, scope -> editPlayWith(sheet, rendered, scope) },
                onAsk = { rendered -> editPlayWith(sheet, rendered) },
                onInputLost = { playWithInputLost(sheet) },
                onRetryRead = { rendered ->
                    if (livePlayWith(sheet) && sheet.inFront() &&
                        (sheet.state is LibraryPlayWithState.Ready ||
                            sheet.state == LibraryPlayWithState.Unavailable ||
                            sheet.state == LibraryPlayWithState.ChoiceChanged ||
                            sheet.state is LibraryPlayWithState.ChoiceFailed) &&
                        sheet.admit(rendered)) readPlayWith(sheet)
                },
                onClose = { rendered -> closePlayWith(sheet, rendered) },
                onCoreAccess = { rendered, request -> requestCoreAccess(sheet, rendered, request) },
                providerContent = if (sheet.game.platformId != null && sheet.state !is LibraryPlayWithState.Provider &&
                    (sheet.mixedProviders == null || sheet.state !is LibraryPlayWithState.Ready &&
                        sheet.state != LibraryPlayWithState.Unavailable)) null else { rendered ->
                    val mixed = sheet.mixedProviders
                    if (mixed != null && sheet.state !is LibraryPlayWithState.Provider) {
                        PlayWithBody(theme, sheet.state, rendered,
                            onPick = { token, option -> pickPlayWith(sheet, token, option) },
                            onConfirm = { token -> confirmPlayWith(sheet, token) },
                            onScope = { token, scope -> editPlayWith(sheet, token, scope) },
                            onAsk = { token -> editPlayWith(sheet, token) },
                            onRetryRead = { token ->
                                if (livePlayWith(sheet) && sheet.inFront() && sheet.admit(token)) readPlayWith(sheet)
                            }, onCoreAccess = { token, request -> requestCoreAccess(sheet, token, request) })
                    }
                    val state = (sheet.state as? LibraryPlayWithState.Provider)?.value ?:
                        mixed?.let { ProviderPlayWithState.Ready(it, hideLocal = true) } ?: ProviderPlayWithState.Loading
                    ProviderPlayWithBody(theme, state, rendered,
                        onPick = { token, option -> providerPick(sheet, token, option) },
                        onAsk = { token -> providerAsk(sheet, token) },
                        onConfirm = { token -> providerConfirm(sheet, token) },
                        onRead = { token ->
                            if (livePlayWith(sheet) && sheet.inFront() && sheet.admit(token)) readPlayWith(sheet)
                        },
                        onResolve = { token -> providerConfirm(sheet, token, resolveOnly = true) })
                })
            }
            if (sheet.origin == PlayWithOrigin.DETAILS) CompanionGameDetails(content = chooser) else chooser()
        }
    }
    @Composable fun SelectionBar() {
        // As many as Select all would tick, from the same current outcome; unknown offers no Select all (baseline 245),
        // and a pages, settings or help search offers none (baseline 248).
        val all = when {
            localOnly -> null
            query != null -> matched?.size?.toLong()
            else -> viewCount()?.takeIf { exclusions != null }
        }
        // It wraps where a phone cannot hold it on one line, so Done is always in reach (found on the 392 dp emulator).
        // Match intrinsic row packing to placement before the footer receives its viewport (INV-568; baseline 689).
        WrapRow(gap = 8.dp, lineGap = 4.dp, modifier = Modifier.fillMaxWidth()
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.95f), RoundedCornerShape(10.dp))
            .border(1.dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp)) {
            val owner=selection
            val amount=owner?.snapshot?.selectedCount
            val selected=(amount?:0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val token=owner?.token ?: renderedAuthority
            fun owned(at:Any, act:()->Unit) {
                if(owner!=null && at===owner.token && liveSelection(owner,renderedAuthority))act()
            }
            Copy(if(amount==null)stringResource(R.string.selection266_loading) else
                pluralStringResource(R.plurals.batch_selected, selected, numbers.format(amount)), theme, color = ColorRole.ACCENT,
                weight = 700, maxLines = 1)
            if(owner?.busy==true) {
                Copy(stringResource(R.string.selection266_copying,numbers.format(owner.copied)),theme,MetricRole.CAPTION,ColorRole.MUTED)
                OwnedAction(stringResource(R.string.selection266_stop),theme,token,compact=true) { at -> owned(at) { owner.stop() } }
            } else if(owner?.uncertain==true) {
                OwnedAction(stringResource(R.string.play_with_retry),theme,token,compact=true) { at ->
                    owned(at) { owner.resolve { liveSelection(owner,renderedAuthority) } }
                }
            } else if(owner!=null && amount!=null) {
                if(all!=null && all>0)OwnedAction(stringResource(R.string.batch_select_all,numbers.format(all)),theme,token,compact=true) { at ->
                    owned(at) { captureSelection(LibraryCaptureMode.AllMatches,true) }
                }
                if(amount>0) {
                    if(LibraryFavoriteWork.active==null && !LibraryFavoriteWork.pending)
                        OwnedAction(stringResource(R.string.favorite266_add_selected),theme,token,compact=true) { at ->
                            owned(at) { captureSelection(LibraryCaptureMode.Selected,false,favorite=true) }
                        }
                    OwnedAction(stringResource(R.string.freeart_selected),theme,token,primary=true,compact=true) { at ->
                        owned(at) { captureSelection(LibraryCaptureMode.Selected,false,freeArt=true) }
                    }
                    if (screenScraperReady) {
                        OwnedAction(stringResource(R.string.batch_scrape_titles),theme,token,compact=true) { at ->
                            owned(at) { captureSelection(LibraryCaptureMode.Selected,false) }
                        }
                    }
                    OwnedAction(stringResource(R.string.selection266_clear),theme,token,compact=true) { at ->
                        owned(at) { owner.edit(LibrarySelectionAction.Clear,live={liveSelection(owner,renderedAuthority)}) }
                    }
                }
                if(all!=null && all>0 && LibraryFavoriteWork.active==null && !LibraryFavoriteWork.pending)
                    OwnedAction(stringResource(R.string.favorite266_add_all,numbers.format(all)),theme,token,compact=true) { at ->
                        owned(at) { captureSelection(LibraryCaptureMode.AllMatches,false,favorite=true) }
                    }
            }
            OwnedAction(stringResource(R.string.favorite266_jobs),theme,renderedAuthority,compact=true) { at ->
                if(at===renderedAuthority && started && hostView.hasWindowFocus() &&
                    renderedAuthority.matches(liveAuthority()) && favoriteOpening==null && captureOpening==null) {
                    owner?.let { LibraryFavoriteWork.abandon(it) }
                    favoriteOpening = FavoriteJobsOpening(Any(), LibraryFavoriteWork.active?.jobId)
                }
            }
            if(owner != null && !owner.busy && !owner.uncertain)
                OwnedAction(stringResource(R.string.capture276_history),theme,token,compact=true) { at ->
                    owned(at) { captureOpening = CaptureHistoryOpening(Any(), owner, renderedAuthority) }
                }
            OwnedAction(stringResource(R.string.batch_done), theme, token, compact = true) { at ->
                if(at===token && currentSelection===owner && selecting && started && hostView.hasWindowFocus() &&
                    renderedAuthority.matches(liveAuthority()))endSelecting()
            }
            owner?.note?.let { Copy(stringResource(it),theme,MetricRole.CAPTION,ColorRole.MUTED,maxLines=2) }
            if (!narrow) Copy(stringResource(R.string.batch_select_keys), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        }
    }
    // The offered action's and the platform button's measured heights (baseline 179): each is one indivisible target.
    var offered by remember { mutableIntStateOf(0) }
    var platformTall by remember { mutableIntStateOf(0) }
    @Composable fun FooterLine() {
        val current = run
        if (selecting) { SelectionBar(); return }
        if (current != null && !showProgress) {
            BatchStrip(theme, current, onShow = { batch.started() },
                onStop = BatchScrape::stop, onClose = BatchScrape::dismiss)
            return
        }
        selectedFreeArt?.takeIf { it.label == selectedFreeArtLabel }?.let { progress ->
            Copy(com.goldenageretro.launcher.scrape.freeArtProgressLine(progress, numbers), theme, MetricRole.CAPTION)
            if (progress.running) {
                Action(stringResource(R.string.batch_stop), theme, compact = true,
                    action = com.goldenageretro.launcher.art.FreeArtBatch::stop)
            }
        }
        // A narrow page keeps only its count. Wide pages put it beneath the platform list.
        if (narrow) ResultCount()
    }
    @Composable fun Footer() = Column(verticalArrangement = Arrangement.spacedBy(STACK_GAP)) {
        when (offer()) {
            Offer.ADD_FOLDERS -> Box(Modifier.onSizeChanged { offered = it.height }) {
                if (!publishedEmptyLibrary && onOpenEmulators != null) {
                    LibraryEmptyOnboarding(theme, onOpenFolders,
                        onOpenEmulators = onOpenEmulators, onOpenSettings = onOpenSettings)
                } else {
                    Action(stringResource(
                        if (publishedEmptyLibrary) R.string.browser_check_folders else R.string.browser_add_folders),
                        theme, primary = true, action = onOpenFolders)
                }
            }
            Offer.OPEN_HIDDEN -> Box(Modifier.onSizeChanged { offered = it.height }) {
                Action(stringResource(R.string.browser_open_hidden), theme, primary = true) {
                    pick(PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null, choiceView.collection))
                }
            }
            Offer.RETRY -> Box(Modifier.onSizeChanged { offered = it.height }) {
                Action(stringResource(R.string.browser_retry), theme, primary = true) { retry() }
            }
            null -> Unit
        }
        FooterLine()
    }
    // The top chrome and the footer keep their natural heights while they fit; on a page too short for them they become
    // separate scrolling viewports, and the cards always keep at least a touch target's height (baseline 176 C2).
    val reserve = theme.metric(MetricRole.ACTION).dp
    // Search chrome shares rows instead of consuming the artwork viewport (baseline393). Keep the theme's text and
    // action dimensions; only the space between these bands is tighter, still derived from the same theme gap.
    val chromeGap = gap / 4
    @Composable fun TopChrome() {
        Column(verticalArrangement = Arrangement.spacedBy(chromeGap)) {
            // With no game query, switching to the letters clears a typed search, so hidden words never filter the list
            // (found on the Odin tour 2026-09-28: letter mode showed "12 games found" for a search no longer in view).
            // With a ready game query the letters instead sort and jump over its matches, keeping the words (255).
            // One row that is the search or the letters, never both (Doug 2026-09-28, approved: "the search row becomes
            // the letter row ... a magnifying glass the switches back to search"; "Less cognative overload this way
            // too"). The cards get the old letter row's height.
            if (lettersMode) {
                // Within a game query the letters sort the whole match list Title A–Z and jump to a group, keeping the
                // words (baseline 255). For a game query the match initials are the authority: a known-empty group is
                // dimmed AND disabled, so it cannot be picked (255 C2); while the order is still unknown nothing is
                // dimmed or disabled, so loading/unavailable is never shown as all-empty. With no query the letters stay
                // the existing indexed browse seek, clearing stray words, and every key stays pickable as before.
                val activeKey = if (query != null) matchGroup else letter
                val known = if (query != null) orderedMatches?.initials else lettersWithGames
                val enabled = if (query != null) orderedMatches?.initials else null
                // The words the letters sort and jump over stay in view beside the magnifier (decision 20, October 13).
                LetterRow(theme, activeKey, known, narrow, enabled = enabled, words = words.takeIf { query != null },
                    onSearch = { jumpOwner.pause(); matchSort.hideLetters(); letter = null }) { key ->
                    if (query != null) { matchSort.choose(key); jumpOwner.jump(key, queryOccurrence) }
                    else { stopPlayWith(); letter = if (letter == key) null else key; setWords("") }
                }
            }
            else SearchBox(theme, words, talk, voice, onFocus = { preparePool() },
                onLetters = {
                    platformOwner.abandonOpening(); preparePool(); if (query == null) setWords("")
                    matchSort.showLetters()
                }, onSubmit = ::submit,
                primary = searchFirst) {
                setWords(it); if (it.isNotBlank()) letter = null
            }
            // Owner397: no scope chips or extra Show all band. Clear belongs to the field; the sidebar remains
            // the authority for platform/Favorites/Hidden selection rather than silently resetting that choice.
            // The explicit sort switch and Restore ranking (baseline 255): shown only while a game query's matches are
            // sorted Title A–Z. Restore brings back the best-match ranking; the words and scope above stay as they are.
            // A still-preparing or unavailable order says so and keeps the ranking, never an empty list.
            if (query != null && matchSorted && !matched.isNullOrEmpty()) RankingLine(theme, order) {
                matchSort.ranking(); jumpOwner.pause()
            }
            // The narrow button names the same exact view and counts exactly it; unknown shows no number.
            if (narrow) Box(Modifier.onSizeChanged { platformTall = it.height }) {
                val count = viewCount()
                PlatformButton(theme, platformViewName(view) to count?.let { pluralStringResource(R.plurals.browser_platform_games,
                    it.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), numbers.format(it)) }) {
                    if (!picking) {
                        platformOwner.abandonOpening(); jumpOwner.pause(); pickerEpoch = Any(); picking = true
                    }
                }
            }
        }
    }
    // What this page needs below the shell's header (baseline 179): the top chrome's and the footer's tallest
    // indivisible targets as measured (at least one action height each), the cards' fixed reserve, and the gaps.
    val reportFloor = LocalPageFloor.current
    val density = LocalDensity.current
    val topUnit = if (narrow) maxOf(reserve, with(density) { platformTall.toDp() }) else reserve
    val footerNeeded = narrow || offer() != null || selecting || (run != null && !showProgress)
    val footerUnit = if (!footerNeeded) 0.dp else if (offer() != null) maxOf(reserve, with(density) { offered.toDp() }) else reserve
    // A real footer and one real sidebar row must fit, not only the unscaled ACTION metric (1206).
    // Round each actual inset/gap before adding, as their padding/spacing modifiers do.
    val bodyReserve = with(density) {
        val cardFloor = cardFooterHeights.tallest + (theme.tight() / 1.5f).roundToPx() * 3
        val sidebarRow = maxOf(reserve.roundToPx(), sidebarPinnedHeights.tallest, sidebarRowHeights.tallest)
        val sidebarFloor = sidebarPinnedHeights.tallest + sidebarCountHeights.tallest + sidebarRow +
            8.dp.roundToPx() * 2 + 3.dp.roundToPx() * (if (sidebarCountHeights.tallest > 0) 2 else 1)
        maxOf(reserve, cardFloor.toDp(), if (narrow) 0.dp else sidebarFloor.toDp())
    }
    val floor = topUnit + bodyReserve + footerUnit + chromeGap * (if (footerNeeded) 2 else 1)
    SideEffect { reportFloor(floor) }
    // Read from the window's own insets (INV-557): Compose's isImeVisible stayed false on the Odin and the Thor.
    val keyboardShown = rememberKeyboardShown()
    @Composable fun Body() {
        if (narrow) Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) { Cards() }
        else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            // The platforms sidebar: every platform with games, most first; the list scrolls (Doug, 2026-09-27).
            PlatformPanel(Modifier.width(SIDEBAR).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) { Cards() }
        }
    }
    // Publish live read-only snapshot + existing callbacks to the Thor Lower Command Deck (Library400).
    if (deckBus != null) {
        val deckPlatforms = platformsRead.last?.second.orEmpty().map { entry ->
            val filter = LibraryPlatformFilter(entry.platformId)
            val rowView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, filter, choiceView.collection)
            ThorDeckPlatform(
                id = entry.platformId,
                name = platformViewName(rowView),
                count = entry.games.takeIf { platforms != null },
                selected = choiceView == rowView,
            )
        }
        val activeCards = if (query != null) matched.orEmpty() else shownGames
        val highlighted = activeCards.firstOrNull { it.gameId.toString() == focusedGameKey }
            ?: activeCards.firstOrNull()
        val deckHighlight = highlighted?.let { g ->
            val clean = GameTitles.release(g.title ?: "", null)
            ThorDeckHighlight(
                title = clean.title,
                system = libraryGameSourceLabel(resources, g),
                subtitle = clean.qualifiers,
                favorite = g.favorite == true,
                onOpen = {
                    if (playWith == null && !selecting) {
                        platformOwner.abandonOpening(); jumpOwner.pause(); cardReturn = null; detailsReturn = null
                        viewing = g.gameId.toString()
                    }
                },
                onPlay = { play(g, renderedAuthority, PlayWithOrigin.OPTIONS, hostView) },
            )
        }
        val deckViewName = platformViewName(view)
        val deckTotal = if (query != null) matched?.size?.toLong() else viewCount()
        SideEffect {
            deckBus.library = ThorLibraryDeckState(
                viewName = deckViewName,
                searchWords = words,
                shownCount = activeCards.size,
                totalCount = deckTotal,
                favoritesCount = favorites,
                lettersMode = lettersMode,
                platforms = deckPlatforms,
                highlight = deckHighlight,
                onSelectAll = { pick(null) },
                onSelectFavorites = {
                    pick(PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null, choiceView.collection))
                },
                onSelectPlatform = { pid ->
                    val filter = LibraryPlatformFilter(pid)
                    pick(PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, filter, choiceView.collection))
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
                onOpenRandom = onRandomGame,
                onOpenCollections = onCollections,
                onOpenDiscover = onDiscover,
                onOpenAndroidGames = onAndroidGames,
                onOpenShortcuts = onShortcuts,
            )
        }
    }
    // Every key, pointer and focus entry on the page is explicit input a pending card focus return must not override
    // (260 C3); counted first, never consumed. A saved anchor's restore counts key and pointer input alone, and the page's
    // own focus is observed for that anchor (327).
    // While a saved anchor's restore is pending, or its card still holds the focus it restored, the page offers the
    // shell's first-entry steer no target: its own primary controls attach to an inert requester nothing ever requests.
    // On recreation the restored focus is the first to enter the shell, so that steer would otherwise move it one frame
    // later; on Settings/Back the shell already held focus and never steered (327).
    androidx.compose.runtime.CompositionLocalProvider(
        LocalPrimary provides (if (!anchorSettled || anchorFocusKey != null) anchorPrimary else LocalPrimary.current)) {
    ChromeViewports(Modifier.fillMaxSize().countsInput(pageInput)
        .onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) {
                anchorInput.bump()
                proofSearchPreview = null
            }
            false
        }
        .pointerInput(anchorInput) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    anchorInput.bump()
                    proofSearchPreview = null
                }
            }
        }
        .onFocusChanged { anchor.pageFocused = it.hasFocus }.onPreviewKeyEvent { event ->
        // Y held anywhere on the page talks, as the search box says; no control on the page uses Y.
        if (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
            // While Play with is open (260), Y does nothing underneath it; its window owns input.
            if (playWith != null) return@onPreviewKeyEvent true
            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                // A new capture ends a pending platform opening before it starts (254 R1).
                // Before this capture path starts (255 C3): abandon a platform opening and retire a pending jump, so the
                // sort never scrolls behind a capture; the owner also compares the capture revision across its own work.
                platformOwner.abandonOpening(); jumpOwner.pause(); preparePool(); voice.down()
            }
            if (event.type == KeyEventType.KeyUp) voice.controller.release()
            return@onPreviewKeyEvent true
        }
        // L1 and R1 step through the JUMP letters on a controller (C27).
        val by = when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> -1
            KeyEvent.KEYCODE_BUTTON_R1 -> 1
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown) step(by)
        true
    // While the keyboard is open the cards give way first, so the search keeps the field being typed in and its
    // controls (decision 31A, October 13; INV-519): on a short page with large text the reserve would leave the
    // search no height at all. The reserve returns when the keyboard closes; the floor the shell reads is unchanged.
    }, chromeGap, if (keyboardShown) 0.dp else bodyReserve,
        top = { TopChrome() }, body = { Body() },
        footer = if (footerNeeded) ({ Footer() }) else null)
    }
    // A platform's intro video over the whole screen until it ends, fails or is skipped (IMP-32.08, INV-705).
    intro?.let { video ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { intro = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false)) {
            PlatformIntroVideo(video) { intro = null }
        }
    }
    platformMenu?.let { id ->
        val name = if (id == ALL_MENU) stringResource(R.string.browser_all_platforms) else SearchLibrary.systemName(id)
        // Read only with the current removed and unticked folders known, so Scrape and Hide platform never reach a game
        // taken out of the library (baseline 245); until then, or when it cannot be read, the menu has no games. The games
        // are kept with the occurrence they were read for (245 C1) and used only while it is this menu's current one and
        // the live platform menu, reload and exclusions still match it, checked again at the moment of each action.
        val menuView = remember(id, reload, exclusions, choiceView, collectionFence?.proof) {
            MenuView(id, reload, exclusions, choiceView, collectionFence?.proof)
        }
        val menuRead by produceState<Pair<MenuView, List<LibraryGamePreview>?>?>(null, menuView) {
            val asked = menuView
            val ids = asked.exclusions ?: return@produceState
            value = asked to resultOrNull { readView(context, asked, ids) }
        }
        fun menuTarget(): List<LibraryGamePreview>? = menuRead?.takeIf { (view, _) ->
            view === menuView && platformMenu == view.id && reload == view.reload &&
                excluded.readyFor(reload) === view.exclusions && liveChoice() == view.choice &&
                (view.choice.collection == null || collectionFence?.admits(view.proof) == true)
        }?.second
        val reopening = menuTarget()
        LaunchedEffect(reopening, batch.offeredFor, screenScraperReady) {
            if (screenScraperReady && batch.reopens(id) && reopening != null) {
                batch.offer(BatchScrapeOffer(name, reopening, counted = true), id); platformMenu = null
            }
        }
        // The view kept in the look for this platform, or the default on All platforms (IMP-32.05).
        val viewPlatform = if (id == ALL_MENU) null else id
        // Where this platform sits in the person's own order, and whether it is off the list (INV-826).
        val arrangedNow = PlatformArrangement.arrange(platformsRead.last?.second.orEmpty().filter { it.platformId != null },
            { it.platformId }, arrangement)
        val shownKeys = arrangedNow.shown.mapNotNull { it.platformId }
        com.goldenageretro.launcher.scrape.PlatformMenu(theme, name, menuTarget(),
            arrange = viewPlatform?.let { platform ->
                com.goldenageretro.launcher.scrape.PlatformArrange(hidden = platform in arrangement.hidden,
                    first = shownKeys.firstOrNull() == platform, last = shownKeys.lastOrNull() == platform) { change ->
                    platformMenu = null
                    val kept = when (change) {
                        null -> PlatformArrangement.setHidden(context, platform, platform !in arrangement.hidden)
                        else -> PlatformArrangement.move(context, shownKeys, platform, change)
                    }
                    if (!kept) message = resources.getString(R.string.arrange_not_saved)
                }
            },
            view = theme.view(viewPlatform), ownsView = viewPlatform?.let(theme::ownsView) ?: false,
            allPlatforms = viewPlatform == null,
            onView = { chosen ->
                platformMenu = null
                val kept = com.goldenageretro.launcher.appearance.Appearance.set(
                    com.goldenageretro.theme.ThemeResolver.viewKey(viewPlatform), chosen?.key)
                if (!kept) message = resources.getString(R.string.views1075_not_saved)
            },
            hasIntro = viewPlatform?.let { PlatformIntros.video(context, it) } != null,
            customSystem = viewPlatform,
            onIntro = viewPlatform?.let { platform -> { uri: android.net.Uri? ->
                platformMenu = null
                if (!PlatformIntros.set(context.applicationContext, platform, uri)) {
                    message = resources.getString(R.string.intro1085_not_saved)
                }
            } },
            hasOverlay = viewPlatform?.let(theme::overlay) != null,
            onOverlay = viewPlatform?.let { platform -> { uri: android.net.Uri? ->
                platformMenu = null
                scope.launch {
                    val refusal = withContext(Dispatchers.IO) { PlatformOverlays.set(context.applicationContext, platform, uri) }
                    message = refusal?.let { resources.getString(overlayRefusal(it)) }
                }
            } },
            onScrape = {
                menuTarget()?.let { batch.offer(BatchScrapeOffer(name, it, counted = true), id) }
                platformMenu = null
            },
            onHide = if (id == ALL_MENU) null else ({
                val hide = menuTarget()
                platformMenu = null
                val starting = changes.checkpoint.stamp
                if (hide != null) scope.launch {
                    // Hide platform: every game on it is hidden through the store's own revision-checked write, as Hide does
                    // for one; no file is touched. A big platform takes a while, so the line says how far it is.
                    val results = hide.mapIndexed { index, game ->
                        if (index % HIDE_REPORT == 0) message = resources.getString(R.string.batch_hiding, name, numbers.format(index), numbers.format(hide.size))
                        resultOrNull { withContext(Dispatchers.IO) { shelf.hideStamped(game, true) } } ?: ShelfChange(ShelfWrite.NotSaved)
                    }
                    message = if (results.all { it.write == ShelfWrite.Saved }) null else resources.getString(R.string.batch_hide_not_saved)
                    reload++
                    // Any game hidden is a library change of the page's own (baseline 250).
                    results.lastOrNull { it.write == ShelfWrite.Saved && (it.before == null || it.after == null ||
                        it.before?.gameState != it.after?.gameState) }?.let { ownChange(it, starting) }
                }
            }),
            onDismiss = { platformMenu = null }, screenScraperReady = screenScraperReady,
            onRescan = {
                platformMenu = null
                val beforeAccepted = ScanSession.accepted.get()
                val beforeSeq = ScanSession.finished.value?.sequence ?: 0L
                val isAll = viewPlatform == null
                val startedText = if (isAll) resources.getString(R.string.batch_rescan_all_started)
                    else resources.getString(R.string.batch_rescan_started, name)
                if (viewPlatform != null) ScanSession.startPlatform(context, viewPlatform)
                else ScanSession.start(context, fresh = false)
                if (ScanSession.accepted.get() > beforeAccepted) {
                    message = startedText
                    rescanWatch = RescanWatch(name, isAll, beforeSeq, startedText)
                } else {
                    showTransientMessage(resources.getString(R.string.batch_rescan_running))
                }
            })
    }
    batchOffer?.takeIf { screenScraperReady }?.let { (label, offered, count) ->
        ScrapeChooser(theme, if (count) label + " · " + pluralStringResource(R.plurals.batch_games, offered.size,
            numbers.format(offered.size)) else label, SCRAPE_ORDER, emptyMap(), hasDetails = true, file = null,
            onGet = { choice ->
                batch.closeOffer()
                if (BatchScrape.start(context, label, offered, choice)) {
                    batch.started(); endSelecting()
                }
                else message = resources.getString(R.string.batch_busy)
            }, onCancel = { batch.closeOffer() })
    }
    capturedOffer?.takeIf { it.freeArt || screenScraperReady }?.let { offered ->
        val (owner, sealed, offeredAuthority, freeArt) = offered
        val count = Math.toIntExact(sealed.expectedCount)
        val label = resources.getQuantityString(R.plurals.batch_picked_games, count, numbers.format(count))
        val close = { batch.closeCaptured(offered) }
        val allowed = {
            capturedOffer === offered && currentSelection === owner && selecting && started && liveStarted(lifecycle) &&
                offeredAuthority.matches(liveAuthority()) && playWith == null && options == null && viewing == null &&
                captureOpening == null
        }
        if (freeArt) androidx.compose.ui.window.Dialog(onDismissRequest = close,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            com.goldenageretro.launcher.scrape.MenuCard(theme, close) {
                Copy(label, theme, weight = 700)
                Copy(stringResource(R.string.freeart_batch_line), theme, MetricRole.CAPTION)
                Action(stringResource(R.string.freeart_selected), theme, primary = true) {
                    if (allowed()) {
                        batch.dropCaptured()
                        val input = com.goldenageretro.launcher.scrape.CapturedScrapeInput(owner.captures, sealed)
                        if (com.goldenageretro.launcher.art.FreeArtBatch.start(context, input, selectedFreeArtLabel)) {
                            endSelecting()
                        } else message = resources.getString(R.string.batch_busy)
                    }
                }
            }
        } else ScrapeChooser(theme, label, SCRAPE_ORDER, emptyMap(), hasDetails = true, file = null,
            inputOwner = offered, allowed = allowed, onGet = { choice ->
                if (!allowed()) return@ScrapeChooser
                batch.dropCaptured()
                val input = com.goldenageretro.launcher.scrape.CapturedScrapeInput(owner.captures, sealed)
                if (BatchScrape.start(context, label, input, choice)) {
                    batch.started()
                    endSelecting()
                } else message = resources.getString(R.string.batch_busy)
            }, onCancel = close)
    }
    favoriteOpening?.let { opening ->
        FavoriteJobsPanel(theme, shelf, opening.token, opening.job,
            allowed={ favoriteOpening===opening && liveStarted(lifecycle) && playWith==null && options==null &&
                viewing==null && capturedOffer==null && captureOpening==null },onClose={
                if(favoriteOpening===opening) { favoriteOpening=null; selectionRead++ }
            })
    }
    captureOpening?.let { opening ->
        CaptureHistoryPanel(theme, shelf, opening.owner.query, opening.token,
            allowed={ captureOpening===opening && currentSelection===opening.owner && selecting &&
                liveStarted(lifecycle) && opening.authority.matches(liveAuthority()) && favoriteOpening==null &&
                playWith==null && options==null && viewing==null && capturedOffer==null },
            onClose={
                if(captureOpening===opening) { captureOpening=null; selectionRead++ }
            })
    }
    val current = run
    if (showProgress && current != null) {
        val names = com.goldenageretro.launcher.scrape.batchChoiceNames(current)
        com.goldenageretro.launcher.scrape.BatchProgressPanel(theme, current, names,
            onKeepBrowsing = { batch.hideProgress() }, onStop = BatchScrape::stop,
            onClose = { batch.hideProgress(); BatchScrape.dismiss() })
    }
    // The narrow layout's platform pull-down: the same list, Favorites pinned first, over the page.
    if (narrow && picking) androidx.compose.ui.window.Dialog(onDismissRequest = { picking = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.runtime.key(pickerEpoch) {
            PlatformPanel(Modifier.fillMaxWidth().fillMaxHeight(PICKER_HEIGHT).padding(horizontal = 12.dp), sheet = true)
        }
    }
    }
}

/** The typed search: filters the cards as the words change; clearing it brings the whole list back. */
