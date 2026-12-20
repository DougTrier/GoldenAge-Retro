/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.controls.ControlsGuidance
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.rememberScreenScraperArtworkReady
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The game view a card opens (Doug, 2026-09-27, approved at the Odin's size: "a nice big pop up view of the game with
 * tabs ... have a way to return to where we came from").
 */
@Composable
internal fun GameView(
    theme: Theme,
    game: LibraryGamePreview,
    art: GameArt,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onClose: () -> Unit,
    onPlayWith: (() -> Unit)? = null,
    playWithOpen: Boolean = false,
    playWithOwner: Any? = null,
    playWithReturn: Any? = null,
    onLaunch: ((View) -> Unit)? = null,
    launchStatus: String? = null,
    installHelp: EmulatorInstallHelp? = null,
    copyAndPlay: Boolean = false,
    launchPrompt: (@Composable () -> Unit)? = null,
) {
    val held = remember(game.gameId) { GameViewHeld.of(game.gameId.toString()) }
    val mediaState = remember(game.gameId) { GameMediaState(held.tab, held.reading, held.expanded) }
    val isRebuilding = rebuilding()
    val openTimeMachine = com.goldenageretro.launcher.catalog.timemachine.LocalOpenTimeMachineForGame.current
    DisposableEffect(game.gameId) {
        onDispose { if (!isRebuilding()) GameViewHeld.drop(game.gameId.toString()) }
    }
    GameDetailsLease(playWithOpen, launchPrompt) { inputBlocked ->
        GameDetailsContent(
            theme, game, art, onPlay, onFavorite, onClose, onPlayWith, inputBlocked, playWithOwner,
            playWithReturn, onLaunch, launchStatus, installHelp, mediaState, copyAndPlay,
            onOpenTimeMachine = openTimeMachine,
        )
    }
}

/** A prompt opened by Play belongs to the very same dialog stack, including a local display fallback. */
@Composable
internal fun GameDetailsLease(
    playWithOpen: Boolean,
    launchPrompt: (@Composable () -> Unit)?,
    content: @Composable (inputBlocked: Boolean) -> Unit,
) {
    CompanionGameDetails {
        content(playWithOpen || launchPrompt != null)
        launchPrompt?.invoke()
    }
}

/** Source-owned presentation only, with no launch, foreground, input or persisted permission authority. */
internal class GameMediaState(
    val tab: MutableIntState,
    val reading: MutableState<Int?>,
    val expanded: MutableState<MediaKind?>,
)

/**
 * One game view's presentation and open dialogs, by game, kept while Android rebuilds the screen (INV-659).
 */
internal class GameViewHeld {
    val tab = mutableIntStateOf(0)
    val reading = mutableStateOf<Int?>(null)
    val expanded = mutableStateOf<MediaKind?>(null)
    val controls = mutableStateOf(false)
    val collections = mutableStateOf(false)
    val edit = mutableStateOf(false)
    val editDrafts = GameEditDrafts()
    val genres = mutableStateOf(false)
    val genresEditor = mutableStateOf(false)

    companion object {
        private val held = ConcurrentHashMap<String, GameViewHeld>()
        fun of(gameId: String): GameViewHeld = held.getOrPut(gameId) { GameViewHeld() }
        fun drop(gameId: String) { held.remove(gameId) }
    }
}

/** The scrape chooser's offer while it is open, by game (INV-659). */
internal object OpenScrapeOffers {
    private val offers = ConcurrentHashMap<String, ScrapeLookup.Found>()
    fun get(gameId: String): ScrapeLookup.Found? = offers[gameId]
    fun set(gameId: String, offer: ScrapeLookup.Found?) {
        if (offer == null) offers.remove(gameId) else offers[gameId] = offer
    }
}

/** Whether the screen showing this composition is being rebuilt by Android (a rotation), not closed. */
@Composable
internal fun rebuilding(): () -> Boolean {
    val context = LocalContext.current
    return remember(context) {
        var c: Context? = context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        val activity = c as? Activity
        ({ activity?.isChangingConfigurations == true })
    }
}

/** The existing game/input/scrape owner is shared by local and companion windows (Library400). */
@Composable
internal fun GameDetailsContent(
    theme: Theme,
    game: LibraryGamePreview,
    art: GameArt,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onClose: () -> Unit,
    onPlayWith: (() -> Unit)?,
    playWithOpen: Boolean,
    playWithOwner: Any?,
    playWithReturn: Any?,
    onLaunch: ((View) -> Unit)?,
    launchStatus: String?,
    installHelp: EmulatorInstallHelp?,
    mediaState: GameMediaState,
    copyAndPlay: Boolean = false,
    showPreviewControls: Boolean = true,
    onOpenTimeMachine: ((LibraryGamePreview, String?) -> Unit)? =
        com.goldenageretro.launcher.catalog.timemachine.LocalOpenTimeMachineForGame.current,
) {
    val preview = LocalGameDetailsReadOnly.current
    val controlsVisible = !preview || showPreviewControls
    val id = game.gameId.toString()
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val vm = rememberScreenViewModel(
        modelClass = GameDetailsViewModel::class.java,
        factory = { GameDetailsViewModel.factory(app) },
        key = if (preview) "game-details:preview" else "game-details",
        attachKey = id,
        onAttach = { it.bindGame(id) },
        resetOnExit = GameDetailsViewModel::resetForExit,
    )
    val uiState by vm.state.collectAsState()
    LaunchedEffect(id, launchStatus, installHelp) { vm.clearWebsiteRefused() }

    val coverStyle = rememberCoverStyle()
    val card by produceState<GameCardArt?>(null, id, art.version(id), coverStyle) {
        value = art.cardOrEmpty(id, CARD_WIDTH, coverStyle)
    }
    // INV-ONB-14: Surface the active direct-play emulator label right above Play so users see
    // what starter route will launch and can override it per-game or per-system via Play with (X).
    val activeEmulatorLabel by produceState<String?>(null, id, game.platformId, playWithOpen, preview, onPlayWith) {
        val platformId = game.platformId
        if (preview || playWithOpen || onPlayWith == null || platformId.isNullOrBlank()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try { ControlsGuidance.emulatorLabelOf(app, id, platformId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
    }
    val scrapes = remember(id) { GameScrapeState() }
    val artAsks = remember(id) { GameArtFetchState() }
    val achievements = remember(id) { GameAchievementsState() }
    val screenScraperReady = rememberScreenScraperArtworkReady(!preview)
    val fetches by ArtFetches.states.collectAsState()
    val freeArtAsking = fetches["free:$id"] is ArtFetches.State.Working
    val keyedAsking = fetches["keyed:$id"] is ArtFetches.State.Working
    val held = rememberGameDetailsHeld(id)
    val input = remember { GameViewInput() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val isRebuilding = rebuilding()
    val scraper by remember { lazy { OneGameScrape(app) } }

    val chooserOpen by rememberUpdatedState(playWithOpen)
    val liveOwner by rememberUpdatedState(playWithOwner)
    val liveEntry by rememberUpdatedState(onPlayWith)
    val liveReturn by rememberUpdatedState(playWithReturn)
    val liveId by rememberUpdatedState(id)
    val viewOccurrence = remember(id, playWithOwner) { Any() }
    val liveOccurrence by rememberUpdatedState(viewOccurrence)

    fun modalFree(): Boolean = !preview && liveStarted(lifecycle) && !chooserOpen && scrapes.offer == null &&
        mediaState.reading.value == null && mediaState.expanded.value == null && !held.genres.value &&
        !uiState.picturesOpen && !uiState.settingsOpen
    fun inputFree(): Boolean = modalFree() && input.view?.hasWindowFocus() == true
    fun admitted(occurrence: Any): Boolean = occurrence === liveOccurrence && inputFree()

    GameDetailsLifecycleEffects(
        id = id, preview = preview, fetches = fetches, scrapes = scrapes, artAsks = artAsks,
        input = input, lifecycle = lifecycle, playWithOpen = playWithOpen, playWithOwner = playWithOwner,
        isRebuilding = isRebuilding, pendingMore = uiState.pendingMore, viewOccurrence = viewOccurrence,
        inputFree = ::inputFree, onClearPendingMore = vm::clearPendingMore,
    )

    val media = card?.media
    val tabs = TAB_ORDER.filter { media?.kinds?.containsKey(it) == true }
    val kind = tabs.getOrNull(mediaState.tab.intValue)
    val system = libraryGameSourceLabel(LocalResources.current, game)
    val label = GameTitles.split(game.title ?: "")
    val title = media?.title ?: label.first
    fun applyFullScreen(selection: FullScreenMediaSelection?) {
        if (selection == null || liveOccurrence !== viewOccurrence) return
        selection.tabIndex?.let { mediaState.tab.intValue = it }
        mediaState.reading.value = selection.readingPage
        mediaState.expanded.value = selection.expandedKind
    }

    GameDetailsFullScreenOverlays(
        theme = theme, game = game, art = art, title = title, media = media, mediaLoaded = card != null, tabs = tabs,
        pictureRevision = uiState.pictureRevision, viewOccurrence = viewOccurrence,
        screenScraperReady = screenScraperReady, offer = scrapes.offer,
        reading = mediaState.reading.value, expanded = mediaState.expanded.value,
        onFetchScrape = { found, choice ->
            if (screenScraperReady && scrapes.offer === found && !chooserOpen && mediaState.reading.value == null &&
                mediaState.expanded.value == null && !held.genres.value && liveStarted(lifecycle)
            ) vm.startScrapeFetch(id, found, choice, scraper, input, scrapes)
        },
        onCancelScrape = scrapes::cancel,
        onSelectKind = { applyFullScreen(vm.selectFullScreenKind(tabs, it)) },
        onStepKind = { cur, delta -> applyFullScreen(vm.stepFullScreenKind(tabs, cur, delta)) },
        onCloseReading = { if (liveOccurrence === viewOccurrence) mediaState.reading.value = null },
        onCloseExpanded = { if (liveOccurrence === viewOccurrence) mediaState.expanded.value = null },
        onCloseGame = { if (liveOccurrence === viewOccurrence) onClose() },
    )

    GameDetailsWindow(onDismiss = { if (inputFree()) onClose() }) {
        GameDetailsBody(
            theme = theme, context = context, app = app, scope = scope, vm = vm, uiState = uiState,
            game = game, id = id, title = title, system = system, subtitle = label.second, art = art,
            card = card, media = media, tabs = tabs, kind = kind, mediaState = mediaState, held = held,
            input = input, scrapes = scrapes, artAsks = artAsks, achievements = achievements, scraper = scraper,
            preview = preview, controlsVisible = controlsVisible, screenScraperReady = screenScraperReady,
            freeArtAsking = freeArtAsking, keyedAsking = keyedAsking, viewOccurrence = viewOccurrence,
            playWithOwner = playWithOwner, playWithReturn = playWithReturn, hasPlayWith = onPlayWith != null,
            copyAndPlay = copyAndPlay, launchStatus = launchStatus, installHelp = installHelp,
            activeEmulatorLabel = activeEmulatorLabel,
            liveOccurrence = { liveOccurrence }, liveId = { liveId }, liveOwner = { liveOwner },
            liveEntry = { liveEntry }, liveReturn = { liveReturn }, modalFree = ::modalFree,
            inputFree = ::inputFree, admitted = ::admitted, onPlay = onPlay, onFavorite = onFavorite,
            onClose = onClose, onPlayWith = onPlayWith, onLaunch = onLaunch,
            onOpenTimeMachine = onOpenTimeMachine,
        )
    }
}

@Composable
private fun GameDetailsLifecycleEffects(
    id: String,
    preview: Boolean,
    fetches: Map<String, ArtFetches.State>,
    scrapes: GameScrapeState,
    artAsks: GameArtFetchState,
    input: GameViewInput,
    lifecycle: Lifecycle,
    playWithOpen: Boolean,
    playWithOwner: Any?,
    isRebuilding: () -> Boolean,
    pendingMore: GridAction?,
    viewOccurrence: Any,
    inputFree: () -> Boolean,
    onClearPendingMore: () -> Unit,
) {
    val freeKey = "free:$id"
    val keyedKey = "keyed:$id"
    val scrapeKey = "scrape:$id"
    LaunchedEffect(fetches[keyedKey], preview) {
        if (!preview && fetches[keyedKey] is ArtFetches.State.Done) artAsks.keyedFinished(ArtFetches.take(keyedKey))
    }
    LaunchedEffect(fetches[freeKey], preview) {
        if (!preview && fetches[freeKey] is ArtFetches.State.Done) artAsks.freeFinished(ArtFetches.take(freeKey))
    }
    LaunchedEffect(fetches[scrapeKey], preview) {
        if (preview) return@LaunchedEffect
        when (fetches[scrapeKey]) {
            is ArtFetches.State.Working -> scrapes.fetchRunning()
            is ArtFetches.State.Done -> {
                val taken = ArtFetches.take(scrapeKey) as? ScrapeOutcome
                input.scrape = null; scrapes.fetchDone(taken)
            }
            null -> Unit
        }
    }
    var restored by remember(id, preview) { mutableStateOf(preview || OpenScrapeOffers.get(id) == null) }
    LaunchedEffect(id, scrapes.offer, restored, preview) {
        if (!preview && restored) OpenScrapeOffers.set(id, scrapes.offer)
    }
    DisposableEffect(id, preview) {
        onDispose { if (!preview && !isRebuilding()) OpenScrapeOffers.set(id, null) }
    }
    SideEffect {
        input.owner(playWithOwner)
        if (playWithOpen) input.arm = null
    }
    DisposableEffect(lifecycle, input) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) input.stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); input.stop() }
    }
    LaunchedEffect(id) {
        if (restored) return@LaunchedEffect
        val savedOffer = OpenScrapeOffers.get(id)
        while (savedOffer != null && !inputFree()) delay(RESTORE_POLL_MS)
        if (savedOffer != null) scrapes.restore(savedOffer)
        restored = true
    }
    LaunchedEffect(pendingMore) {
        val action = pendingMore ?: return@LaunchedEffect
        withTimeoutOrNull(MORE_WAIT_MS) { while (!inputFree()) delay(RESTORE_POLL_MS) }
        onClearPendingMore()
        action.onPress(viewOccurrence)
    }
}

@Composable
private fun GameDetailsBody(
    theme: Theme,
    context: Context,
    app: Context,
    scope: CoroutineScope,
    vm: GameDetailsViewModel,
    uiState: GameDetailsUiState,
    game: LibraryGamePreview,
    id: String,
    title: String,
    system: String,
    subtitle: String?,
    art: GameArt,
    card: GameCardArt?,
    media: GameMedia?,
    tabs: List<MediaKind>,
    kind: MediaKind?,
    mediaState: GameMediaState,
    held: GameViewHeld,
    input: GameViewInput,
    scrapes: GameScrapeState,
    artAsks: GameArtFetchState,
    achievements: GameAchievementsState,
    scraper: OneGameScrape,
    preview: Boolean,
    controlsVisible: Boolean,
    screenScraperReady: Boolean,
    freeArtAsking: Boolean,
    keyedAsking: Boolean,
    viewOccurrence: Any,
    playWithOwner: Any?,
    playWithReturn: Any?,
    hasPlayWith: Boolean,
    copyAndPlay: Boolean,
    launchStatus: String?,
    installHelp: EmulatorInstallHelp?,
    activeEmulatorLabel: String?,
    liveOccurrence: () -> Any,
    liveId: () -> String,
    liveOwner: () -> Any?,
    liveEntry: () -> (() -> Unit)?,
    liveReturn: () -> Any?,
    modalFree: () -> Boolean,
    inputFree: () -> Boolean,
    admitted: (Any) -> Boolean,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onClose: () -> Unit,
    onPlayWith: (() -> Unit)?,
    onLaunch: ((View) -> Unit)?,
    onOpenTimeMachine: ((LibraryGamePreview, String?) -> Unit)?,
) {
    val host = LocalView.current
    val window = LocalWindowInfo.current
    val play = remember { FocusRequester() }
    var playAt by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val playWithFocus = remember { FocusRequester() }
    var playWithAt by remember { mutableStateOf<LayoutCoordinates?>(null) }
    DisposableEffect(host) {
        input.view = host
        onDispose { if (input.view === host) input.view = null }
    }
    val initialPlayTurn = remember(viewOccurrence) { input.turn.value }
    LaunchedEffect(viewOccurrence, host, preview) {
        if (preview) return@LaunchedEffect
        returnFocus(play, input.turn, initialPlayTurn, window, host,
            owns = { liveOccurrence() === viewOccurrence && liveId() == id && modalFree() && liveReturn() == null },
            placed = { playAt?.isAttached == true })
    }
    val since = remember(playWithReturn) { input.turn.value }
    LaunchedEffect(playWithReturn, id) {
        val request = playWithReturn ?: return@LaunchedEffect
        val owner = playWithOwner
        returnFocus(playWithFocus, input.turn, since, window, host,
            owns = {
                liveReturn() === request && liveOwner() === owner &&
                    liveId() == id && liveEntry() != null && modalFree()
            },
            placed = { playWithAt?.isAttached == true })
    }
    val companionEntry = LocalCompanionEntry.current
    val voiceActivity = remember(companionEntry, context) {
        findMainActivity(companionEntry?.source?.context ?: context)
    }

    GameDetailsResponsiveLayout(
        theme = theme,
        title = title,
        system = system,
        subtitle = subtitle,
        game = game,
        media = media,
        controlsVisible = controlsVisible,
        modifier = Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND))
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = VIEW_GLASS))
            .countsInput(input.turn)
            .onFocusChanged { if (!it.hasFocus) input.arm = null }
            .onPreviewKeyEvent { event ->
                handleGameDetailsKeyEvent(
                    event = event, input = input, voiceActivity = voiceActivity, tabs = tabs,
                    playWithOwner = playWithOwner, onPlayWith = onPlayWith, liveOwner = liveOwner,
                    liveEntry = liveEntry, modalFree = modalFree, inputFree = inputFree,
                    onStepTab = { by -> mediaState.tab.intValue = (mediaState.tab.intValue + by).mod(tabs.size) },
                )
            }
            .padding(12.dp),
        mediaColumn = { mediaModifier, fillHeight ->
            GameDetailsMediaColumn(
                theme = theme, game = game, gameId = id, system = system, art = art, card = card, media = media,
                tabs = tabs, tab = mediaState.tab.intValue, kind = kind, controlsVisible = controlsVisible,
                pictureRevision = uiState.pictureRevision, viewOccurrence = viewOccurrence, modalFree = modalFree,
                admitted = admitted, onSelectTab = { mediaState.tab.intValue = it },
                onOpenManual = { mediaState.reading.value = it; input.arm = null },
                onExpandKind = { mediaState.expanded.value = it; input.arm = null },
                onPictureChanged = vm::bumpPictureRevision, modifier = mediaModifier, fillHeight = fillHeight,
            )
        },
        controlsContent = { scrollable ->
            GameDetailsControlsPane(
                theme = theme, context = context, game = game, gameId = id, title = title, art = art,
                held = held, uiState = uiState, tabs = tabs, tab = mediaState.tab.intValue, preview = preview,
                screenScraperReady = screenScraperReady, freeArtAsking = freeArtAsking, keyedAsking = keyedAsking,
                artAsks = artAsks, achievements = achievements, scrapes = scrapes, viewOccurrence = viewOccurrence,
                playWithFocus = playWithFocus, hasPlayWith = hasPlayWith, launchStatus = launchStatus,
                installHelp = installHelp, canEditGenres = { liveId() == id && inputFree() }, admitted = admitted,
                onGenresVisible = { shown ->
                    if (liveOccurrence() === viewOccurrence) {
                        held.genres.value = shown
                        if (shown) input.arm = null
                    }
                },
                onOpenSettings = { vm.setSettingsOpen(true); input.arm = null },
                onCloseSettings = { vm.setSettingsOpen(false) },
                onChooseMore = vm::chooseMoreAction,
                onPicturesOpen = { open -> vm.setPicturesOpen(open); if (open) input.arm = null },
                onSelectTab = { mediaState.tab.intValue = it },
                onPlayWithPositioned = { playWithAt = it },
                onInvokePlayWith = { liveEntry()?.invoke() },
                onGetFreeArt = { if (!freeArtAsking && inputFree()) vm.startFreeArt(id, game, artAsks) },
                onScrape = {
                    if (screenScraperReady && scrapes.working == null && inputFree()) {
                        vm.startScrapeLookup(
                            scope, id, game, scraper, input, scrapes, { liveId() == id }, inputFree,
                        )
                    }
                },
                onGetKeyedArt = { src ->
                    if (!keyedAsking && inputFree()) vm.startKeyedArt(id, game, src, artAsks)
                },
                onGetAchievements = {
                    if (achievements.canAsk && inputFree()) {
                        vm.startAchievementsLookup(scope, id, game, achievements) { liveId() == id }
                    }
                },
                onFavorite = onFavorite, onClose = onClose, onSetReportOpen = vm::setReportOpen,
                onPictureChanged = vm::bumpPictureRevision, onWebsiteRefused = vm::setWebsiteRefused,
                mediaYearRaw = media?.year,
                onOpenTimeMachine = onOpenTimeMachine?.let { open ->
                    {
                        onClose()
                        open(game, media?.year)
                    }
                },
                scrollable = scrollable,
            )
        },
        actionsContent = {
            GameDetailsActionsFooter(
                theme = theme, game = game, gameId = id, host = host, playFocus = play,
                viewOccurrence = viewOccurrence, copyAndPlay = copyAndPlay, onLaunch = onLaunch,
                onPlay = onPlay, onFavorite = onFavorite, onClose = onClose, admitted = admitted,
                onPlayPositioned = { playAt = it },
                activeEmulatorLabel = activeEmulatorLabel,
            )
        },
    )
}

@Composable
private fun GameDetailsResponsiveLayout(
    theme: Theme,
    title: String,
    system: String,
    subtitle: String?,
    game: LibraryGamePreview,
    media: GameMedia?,
    controlsVisible: Boolean,
    modifier: Modifier,
    mediaColumn: @Composable (Modifier, Boolean) -> Unit,
    controlsContent: @Composable (Boolean) -> Unit,
    actionsContent: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        if (maxWidth < 600.dp && maxHeight > maxWidth) {
            val scroll = rememberScrollState()
            val artHeight = (maxHeight * 0.34f).coerceIn(160.dp, 260.dp)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().fadeWhenMoreBelow(scroll).verticalScroll(scroll)
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    mediaColumn(Modifier.fillMaxWidth().height(artHeight), false)
                    GameDetailsHeading(theme, title, system, subtitle)
                    GameDetailsMetadataPane(theme, game, media, scrollable = false)
                    if (controlsVisible) controlsContent(false)
                }
                if (controlsVisible) actionsContent()
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // A stacked Play footer takes the space needed by the Pocket Watch on short phones.
                val share = if (this@BoxWithConstraints.maxHeight < 400.dp &&
                    this@BoxWithConstraints.maxWidth >= 600.dp) 1f else ART_SHARE
                mediaColumn(Modifier.weight(share), true)
                GameDetailsRightColumn(
                    theme = theme, title = title, system = system, subtitle = subtitle, game = game, media = media,
                    controlsVisible = controlsVisible, modifier = Modifier.weight(1f),
                    controlsContent = { controlsContent(true) },
                    actionsContent = actionsContent,
                )
            }
        }
    }
}

private fun findMainActivity(start: Context?): MainActivity? {
    var current = start
    while (current is ContextWrapper) {
        if (current is MainActivity) return current
        current = current.baseContext
    }
    return current as? MainActivity
}

private fun handleGameDetailsKeyEvent(
    event: androidx.compose.ui.input.key.KeyEvent,
    input: GameViewInput,
    voiceActivity: MainActivity?,
    tabs: List<MediaKind>,
    playWithOwner: Any?,
    onPlayWith: (() -> Unit)?,
    liveOwner: () -> Any?,
    liveEntry: () -> (() -> Unit)?,
    modalFree: () -> Boolean,
    inputFree: () -> Boolean,
    onStepTab: (Int) -> Unit,
): Boolean {
    val native = event.nativeKeyEvent
    if (modalFree() && voiceActivity != null && native.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
        if (voiceActivity.dispatchGlobalVoiceY(native)) return true
    }
    if (onPlayWith != null && native.keyCode == KeyEvent.KEYCODE_BUTTON_X) {
        when (event.type) {
            KeyEventType.KeyDown -> input.arm = if (native.repeatCount == 0 && inputFree()) {
                PlayWithArm(native.deviceId, native.source, native.downTime, playWithOwner, onPlayWith, input.epoch)
            } else null
            KeyEventType.KeyUp -> {
                val armed = input.arm
                input.arm = null
                val entry = liveEntry()
                val matches = armed != null && entry != null && armed.device == native.deviceId &&
                    armed.source == native.source && armed.downTime == native.downTime &&
                    armed.owner === liveOwner() && armed.entry === entry && armed.epoch == input.epoch &&
                    native.flags and KeyEvent.FLAG_CANCELED == 0
                if (matches && inputFree()) entry.invoke()
            }
        }
        return true
    }
    val by = when (native.keyCode) {
        KeyEvent.KEYCODE_BUTTON_L1 -> -1
        KeyEvent.KEYCODE_BUTTON_R1 -> 1
        else -> return false
    }
    if (event.type == KeyEventType.KeyDown && tabs.isNotEmpty() && inputFree()) onStepTab(by)
    return true
}
