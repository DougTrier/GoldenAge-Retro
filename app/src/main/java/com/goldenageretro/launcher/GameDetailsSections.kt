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
import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.FreeBoxArt
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.KeyedArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.rememberEligibleArtworkKeys
import com.goldenageretro.launcher.controls.ControlsForGameDialog
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.storage.keptCopiesOffered
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeLabel

/** True when an expanded game asset (images and video alike) should promote to the upper dual-screen display. */
internal fun shouldPromoteToUpperCinema(
    onCompanion: Boolean,
    hasDeckBus: Boolean,
    expanded: MediaKind?,
    hasUri: Boolean,
): Boolean = onCompanion && hasDeckBus && expanded != null && hasUri

/** Full-screen manual reader, Thor upper-cinema promotion, full-screen art/video, and scrape chooser overlays. */
@Composable
internal fun GameDetailsFullScreenOverlays(
    theme: Theme,
    game: LibraryGamePreview,
    art: GameArt,
    title: String,
    media: GameMedia?,
    mediaLoaded: Boolean = true,
    tabs: List<MediaKind>,
    pictureRevision: Int,
    viewOccurrence: Any,
    screenScraperReady: Boolean,
    offer: ScrapeLookup.Found?,
    reading: Int?,
    expanded: MediaKind?,
    onFetchScrape: (ScrapeLookup.Found, ScrapeChoice.Choice) -> Unit,
    onCancelScrape: (ScrapeLookup.Found) -> Unit,
    onSelectKind: (MediaKind) -> Unit,
    onStepKind: (MediaKind, Int) -> Unit,
    onCloseReading: () -> Unit,
    onCloseExpanded: () -> Unit,
    onCloseGame: () -> Unit,
) {
    offer?.takeIf { screenScraperReady }?.let { found ->
        ScrapeChooser(
            theme, found.game, game.title,
            onGet = { onFetchScrape(found, it) }, onCancel = { onCancelScrape(found) },
        )
    }
    val manual = media?.kinds?.get(MediaKind.MANUAL)
    LaunchedEffect(mediaLoaded, reading, manual) {
        if (mediaLoaded && reading != null && manual == null) onCloseReading()
    }
    reading?.let { page ->
        if (manual != null) {
            ManualReader(
                theme = theme, art = art, uri = manual, title = title, start = page,
                hasOtherAssets = tabs.size > 1,
                onPrevAsset = { onStepKind(MediaKind.MANUAL, -1) },
                onNextAsset = { onStepKind(MediaKind.MANUAL, 1) },
                onBackToGame = onCloseReading,
                onBackToList = onCloseGame,
            )
        }
    }
    val context = LocalContext.current
    val onCompanion = LocalCompanionEntry.current != null
    val deckBus = LocalThorDeckBus.current
    val expandedUri = expanded?.let { media?.kinds?.get(it) }
    LaunchedEffect(mediaLoaded, expanded, expandedUri) {
        if (mediaLoaded && expanded != null && expandedUri == null) onCloseExpanded()
    }
    var cinemaSoundOn by remember(expanded != null) { mutableStateOf(VideoSound.on(context)) }
    val toggleCinemaSound: () -> Unit = {
        val next = !cinemaSoundOn
        cinemaSoundOn = next
        VideoSound.set(context, next)
    }
    val promoteToUpperCinema = shouldPromoteToUpperCinema(
        onCompanion = onCompanion,
        hasDeckBus = deckBus != null,
        expanded = expanded,
        hasUri = expandedUri != null,
    )
    val cinemaTabLabels = tabs.map { it to tabLabel(it, game.title ?: "") }
    val expandedKindLabel = expanded?.let { tabLabel(it, game.title ?: "") } ?: ""
    SideEffect {
        if (promoteToUpperCinema) {
            val hostBus = requireNotNull(deckBus)
            val kindVal = requireNotNull(expanded)
            val uriVal = requireNotNull(expandedUri)
            hostBus.cinemaMedia = ThorCinemaMedia(
                title = title, kind = kindVal, kindLabel = expandedKindLabel, uri = uriVal,
                tabs = cinemaTabLabels, art = art, gameFileName = game.title,
                pictureRevision = pictureRevision, soundOn = cinemaSoundOn,
                onToggleSound = if (kindVal == MediaKind.VIDEO) toggleCinemaSound else null,
                onSelectKind = onSelectKind, onStep = { onStepKind(kindVal, it) }, onClose = onCloseExpanded,
            )
        } else if (deckBus?.cinemaMedia != null) {
            deckBus.cinemaMedia = null
        }
    }
    DisposableEffect(promoteToUpperCinema, deckBus) {
        onDispose { if (deckBus?.cinemaMedia != null) deckBus.cinemaMedia = null }
    }
    expanded?.let { selected ->
        media?.kinds?.get(selected)?.let { uri ->
            if (promoteToUpperCinema) {
                GameDetailsCinemaDialog(
                    theme = theme, title = title, expandedKindLabel = expandedKindLabel, selected = selected,
                    tabs = tabs, cinemaTabLabels = cinemaTabLabels, viewOccurrence = viewOccurrence,
                    soundOn = cinemaSoundOn,
                    onToggleSound = if (selected == MediaKind.VIDEO) toggleCinemaSound else null,
                    onSelectKind = onSelectKind, onStepKind = onStepKind, onClose = onCloseExpanded,
                )
            } else {
                FullScreenMedia(
                    theme = theme, art = art, uri = uri, title = title, kind = selected, tabs = tabs,
                    gameFileName = game.title, revision = pictureRevision, viewOccurrence = viewOccurrence,
                    onStep = { delta -> onStepKind(selected, delta) }, onBackToGame = onCloseExpanded,
                )
            }
        }
    }
}

/** Modal admission guard for [GameDetailsCinemaDialog]: bound to the dialog's own window or live companion lease. */
internal fun cinemaDialogAdmitted(
    pressed: Any,
    dialogOccurrence: Any,
    dialogWindowFocused: Boolean,
    lifecycleStarted: Boolean,
): Boolean = pressed === dialogOccurrence && dialogWindowFocused && lifecycleStarted

@Composable
internal fun GameDetailsCinemaDialog(
    theme: Theme,
    title: String,
    expandedKindLabel: String,
    selected: MediaKind,
    tabs: List<MediaKind>,
    cinemaTabLabels: List<Pair<MediaKind, String>>,
    viewOccurrence: Any,
    soundOn: Boolean = true,
    onToggleSound: (() -> Unit)? = null,
    onSelectKind: (MediaKind) -> Unit,
    onStepKind: (MediaKind, Int) -> Unit,
    onClose: () -> Unit,
) {
    val modalOccurrence = remember(viewOccurrence) { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val companionEntry = LocalCompanionEntry.current
    var host by remember { mutableStateOf<View?>(null) }
    var containerFocused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val tabsState = rememberLazyListState()
    LaunchedEffect(selected, cinemaTabLabels) {
        val index = cinemaTabLabels.indexOfFirst { it.first == selected }
        if (index >= 0) tabsState.animateScrollToItem(index)
    }
    val dialogInFront: () -> Boolean = { host?.hasWindowFocus() == true || companionEntry?.inFront() == true }
    fun dialogAdmitted(pressed: Any): Boolean = cinemaDialogAdmitted(
        pressed = pressed,
        dialogOccurrence = modalOccurrence,
        dialogWindowFocused = dialogInFront(),
        lifecycleStarted = liveStarted(lifecycle),
    )
    CompanionDialog(
        onDismissRequest = { if (dialogAdmitted(modalOccurrence)) onClose() },
        dismissOnClickOutside = false,
    ) {
        LibraryDialogInput()
        val view = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(view) { host = view; onDispose { if (host === view) host = null } }
        LaunchedEffect(modalOccurrence, view, window.isWindowFocused) {
            if (window.isWindowFocused && !screenReaderNavigating(view.context)) runCatching { focus.requestFocus() }
        }
        val cardShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
        Column(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(18.dp).themedSurface(theme)
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), cardShape)
                .onPreviewKeyEvent {
                    if (tabs.size <= 1 || !dialogAdmitted(modalOccurrence)) return@onPreviewKeyEvent false
                    val delta = when (it.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_L1 -> -1
                        KeyEvent.KEYCODE_BUTTON_R1 -> 1
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (containerFocused) -1 else return@onPreviewKeyEvent false
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (containerFocused) 1 else return@onPreviewKeyEvent false
                        else -> return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) {
                        onStepKind(selected, delta)
                    }
                    true
                }
                .onFocusChanged { containerFocused = it.isFocused }
                .focusRequester(focus)
                .focusable()
                .verticalScroll(rememberScrollState())
                .padding(16.dp).testTag("media401-fullscreen"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy(title, theme, MetricRole.HEAD, ColorRole.TEXT, weight = 700, maxLines = 1)
            Copy(
                stringResource(R.string.cinema_showing_upper, expandedKindLabel), theme,
                MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1,
            )
            if (tabs.size > 1) {
                LazyRow(
                    state = tabsState,
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(cinemaTabLabels, key = { it.first.name }) { (kindOption, labelText) ->
                        ViewTab(
                            theme, labelText, kindOption == selected, modalOccurrence,
                            solid = true, inFront = dialogInFront,
                        ) {
                            if (dialogAdmitted(it)) onSelectKind(kindOption)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OwnedAction(
                        stringResource(R.string.cinema_prev_short), theme, modalOccurrence,
                        Modifier.weight(1f), compact = true, inFront = dialogInFront,
                    ) { if (dialogAdmitted(it)) onStepKind(selected, -1) }
                    OwnedAction(
                        stringResource(R.string.cinema_next_short), theme, modalOccurrence,
                        Modifier.weight(1f), compact = true, inFront = dialogInFront,
                    ) { if (dialogAdmitted(it)) onStepKind(selected, 1) }
                }
            }
            if (selected == MediaKind.VIDEO && onToggleSound != null) {
                OwnedAction(
                    stringResource(if (soundOn) R.string.video_sound_on else R.string.video_sound_off),
                    theme, modalOccurrence, Modifier.fillMaxWidth(), compact = true, inFront = dialogInFront,
                ) { if (dialogAdmitted(it)) onToggleSound() }
            }
            OwnedAction(
                stringResource(R.string.view_close), theme, modalOccurrence,
                Modifier.fillMaxWidth(), primary = true, inFront = dialogInFront,
            ) { if (dialogAdmitted(it)) onClose() }
        }
    }
}

/** Left art, video, manual, quick asset tab strip, and alternative-art source row. */
@Composable
internal fun GameDetailsMediaColumn(
    theme: Theme,
    game: LibraryGamePreview,
    gameId: String,
    system: String,
    art: GameArt,
    card: GameCardArt?,
    media: GameMedia?,
    tabs: List<MediaKind>,
    tab: Int,
    kind: MediaKind?,
    controlsVisible: Boolean,
    pictureRevision: Int,
    viewOccurrence: Any,
    modalFree: () -> Boolean,
    admitted: (Any) -> Boolean,
    onSelectTab: (Int) -> Unit,
    onOpenManual: (Int) -> Unit,
    onExpandKind: (MediaKind) -> Unit,
    onPictureChanged: () -> Unit,
    modifier: Modifier = Modifier,
    fillHeight: Boolean = true,
) {
    val fullScreenLabel = stringResource(R.string.view401_full_screen)
    Column(if (fillHeight) modifier.fillMaxHeight() else modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            val uri = kind?.takeIf { controlsVisible || (it != MediaKind.MANUAL && it != MediaKind.VIDEO) }
                ?.let { media?.kinds?.get(it) }
            when {
                card == null -> Unit
                uri == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Copy(system, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
                    Copy(
                        stringResource(R.string.browser_no_picture), theme,
                        MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1,
                    )
                }
                kind == MediaKind.MANUAL -> ManualPages(theme, art, uri, viewOccurrence, admitted, onOpenManual)
                kind == MediaKind.VIDEO -> if (modalFree()) VideoPreview(theme, uri, viewOccurrence, admitted) {
                    if (admitted(viewOccurrence)) onExpandKind(kind)
                }
                else -> {
                    val pictureModifier = if (controlsVisible) {
                        val picturePress = rememberOwnedPress(viewOccurrence) {
                            if (admitted(it)) onExpandKind(kind)
                        }
                        Modifier.ownedPress(picturePress, Role.Button)
                            .semantics { contentDescription = fullScreenLabel }
                    } else Modifier
                    BigPicture(
                        theme, art, uri, pictureModifier, revision = pictureRevision,
                        turns = kind == MediaKind.PHYSICAL && GameFormat.isDisc(game.title ?: ""),
                    )
                }
            }
            if (controlsVisible && uri != null && kind != MediaKind.MANUAL) {
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    ViewTab(theme, fullScreenLabel, false, viewOccurrence, solid = true) {
                        if (admitted(it)) onExpandKind(kind)
                    }
                }
            }
        }
        if (controlsVisible && tabs.size > 1) {
            val quickGameTitle = game.title ?: ""
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabs.forEachIndexed { idx, mediaKind ->
                    ViewTab(
                        theme, tabLabel(mediaKind, quickGameTitle), idx == tab.coerceIn(0, tabs.size - 1),
                        viewOccurrence, solid = true,
                    ) { if (admitted(it)) onSelectTab(idx) }
                }
            }
        }
        kind?.takeIf { it !in MediaExtras.KINDS }?.let { shownKind ->
            ArtSourceRow(
                theme, gameId, shownKind, media?.kinds?.get(shownKind), media, viewOccurrence, admitted,
                chooseAlternative = controlsVisible, onChosen = onPictureChanged,
            )
        }
    }
}

/** Right column layout: pinned heading & actions with bounded middle scrollers for details and controls. */
@Composable
internal fun GameDetailsRightColumn(
    theme: Theme,
    title: String,
    system: String,
    subtitle: String?,
    game: LibraryGamePreview,
    media: GameMedia?,
    controlsVisible: Boolean,
    controlsContent: @Composable () -> Unit,
    actionsContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxHeight()) {
        val viewport = maxHeight
        Layout(
            contents = listOf(
                { GameDetailsHeading(theme, title, system, subtitle) },
                { GameDetailsMetadataPane(theme, game, media) },
                { if (!controlsVisible) Spacer(Modifier) else controlsContent() },
                { if (!controlsVisible) Spacer(Modifier) else actionsContent() },
            ),
            modifier = Modifier.fillMaxSize(),
        ) { (heading, details, controls, actions), constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val bottom = actions.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
            val head = heading.single().measure(
                Constraints(minWidth = width, maxWidth = width, maxHeight = (height - bottom.height).coerceAtLeast(0)),
            )
            val remaining = (height - bottom.height - head.height).coerceAtLeast(0)
            val hasDescription = !media?.description.isNullOrBlank()
            val desiredDetails = GameDetailsTimeMachinePolicy.metadataReserve(
                remaining, hasDescription,
                game.unavailable || !media?.year.isNullOrBlank() || !media?.publisher.isNullOrBlank(),
                76.dp.roundToPx(), 36.dp.roundToPx(),
                if (controlsVisible) (172.dp * fontScale.coerceAtLeast(1f)).roundToPx() else 0,
            )
            val cap = (remaining - desiredDetails).coerceAtLeast(0)
            val middleCap = if (hasDescription) {
                minOf((viewport * 0.66f).roundToPx(), cap).coerceAtLeast(0)
            } else cap
            val middle = controls.single().measure(
                Constraints(minWidth = width, maxWidth = width, maxHeight = middleCap),
            )
            val rest = (remaining - middle.height).coerceAtLeast(0)
            val top = details.single().measure(Constraints(width, width, rest, rest))
            layout(width, height) {
                head.placeRelative(0, 0)
                top.placeRelative(0, head.height)
                middle.placeRelative(0, head.height + top.height)
                bottom.placeRelative(0, head.height + top.height + middle.height)
            }
        }
    }
}

@Composable
internal fun GameDetailsHeading(theme: Theme, title: String, system: String, subtitle: String?) {
    Column(Modifier.fillMaxWidth().testTag(GAME_HEADING), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(title, theme, MetricRole.HEAD, weight = 700, maxLines = 2, scale = VIEW_TITLE)
        Copy(
            listOfNotNull(system, subtitle).joinToString(" · "),
            theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1,
        )
    }
}

@Composable
internal fun GameDetailsMetadataPane(
    theme: Theme,
    game: LibraryGamePreview,
    media: GameMedia?,
    scrollable: Boolean = true,
) {
    val detailsScroll = rememberScrollState()
    Box(Modifier.fillMaxWidth().clipToBounds()) {
        Column(
            Modifier.fillMaxWidth()
                .then(if (scrollable) Modifier.verticalScroll(detailsScroll).padding(bottom = 8.dp) else Modifier),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val details = listOfNotNull(media?.year, media?.publisher).joinToString(" · ")
            if (details.isNotEmpty()) {
                Copy(details, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
            }
            if (game.unavailable) {
                Copy(
                    stringResource(R.string.browser_unavailable_game), theme,
                    MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1,
                )
            }
            media?.description?.let {
                Box(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Copy(it, theme, MetricRole.CAPTION, maxLines = GAME_VIEW_DESCRIPTION_LINES)
                }
            }
        }
        if (scrollable && detailsScroll.canScrollForward) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE)
                    .background(Brush.verticalGradient(
                        listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)),
                    )),
            )
        }
    }
}

/** Scrollable middle controls pane: Genres, Settings & Pictures dropdowns, Play With, sub-dialogs, and notices. */
@Composable
internal fun GameDetailsControlsPane(
    theme: Theme,
    context: Context,
    game: LibraryGamePreview,
    gameId: String,
    title: String,
    art: GameArt,
    held: GameViewHeld,
    uiState: GameDetailsUiState,
    tabs: List<MediaKind>,
    tab: Int,
    preview: Boolean,
    screenScraperReady: Boolean,
    freeArtAsking: Boolean,
    keyedAsking: Boolean,
    artAsks: GameArtFetchState,
    achievements: GameAchievementsState,
    scrapes: GameScrapeState,
    viewOccurrence: Any,
    playWithFocus: FocusRequester,
    hasPlayWith: Boolean,
    launchStatus: String?,
    installHelp: EmulatorInstallHelp?,
    canEditGenres: () -> Boolean,
    admitted: (Any) -> Boolean,
    onGenresVisible: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onChooseMore: (GridAction) -> Unit,
    onPicturesOpen: (Boolean) -> Unit,
    onSelectTab: (Int) -> Unit,
    onPlayWithPositioned: (LayoutCoordinates) -> Unit,
    onInvokePlayWith: () -> Unit,
    onGetFreeArt: () -> Unit,
    onScrape: () -> Unit,
    onGetKeyedArt: (KeyedArt) -> Unit,
    onGetAchievements: () -> Unit,
    onFavorite: () -> Unit,
    onClose: () -> Unit = {},
    onSetReportOpen: (Boolean) -> Unit,
    onPictureChanged: () -> Unit,
    onWebsiteRefused: (Boolean) -> Unit,
    mediaYearRaw: String? = null,
    onOpenTimeMachine: (() -> Unit)? = null,
    scrollable: Boolean = true,
) {
    val controlsScroll = rememberScrollState()
    val steam = game.platformId?.let(SearchLibrary::canonicalSystem) == "windows"
    val eligibleKeys = rememberEligibleArtworkKeys(uiState.settingsOpen && !preview)
    val moreActions = buildGameMoreActions(
        game = game, steam = steam, screenScraperReady = screenScraperReady, eligibleKeys = eligibleKeys,
        admitted = admitted, onGetFreeArt = onGetFreeArt, onScrape = onScrape, onGetKeyedArt = onGetKeyedArt,
        onOpenControls = { held.controls.value = true }, onOpenCollections = { held.collections.value = true },
        onOpenEdit = { held.edit.value = true }, onGetAchievements = onGetAchievements,
        onOpenReport = { onSetReportOpen(true) }, onFavorite = onFavorite,
    )
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().then(if (scrollable) Modifier.verticalScroll(controlsScroll) else Modifier),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            GenreEntry(
                theme, game, allowed = canEditGenres, onVisibilityChanged = onGenresVisible,
                entryOwner = viewOccurrence, openState = held.genresEditor,
            )
            if (uiState.settingsOpen) {
                GameSettingsWindow(
                    theme, stringResource(R.string.view1133_more_title, title), game, gameId,
                    title, moreActions, onChoose = onChooseMore, onClose = onCloseSettings,
                )
            }
            val tabLabels = tabs.map { tabLabel(it, game.title ?: "") }
            Column(Modifier.fillMaxWidth().testTag(GAME_DROPDOWNS), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                GameDetailsPrimaryControlsRow(
                    theme = theme, title = title, viewOccurrence = viewOccurrence,
                    playWithFocus = playWithFocus, hasPlayWith = hasPlayWith, admitted = admitted,
                    onOpenSettings = onOpenSettings, onPlayWithPositioned = onPlayWithPositioned,
                    onInvokePlayWith = onInvokePlayWith,
                )
                if (tabs.size > 1) {
                    PicturesDropdown(
                        theme, tabLabels, tab.coerceIn(0, tabs.size - 1), viewOccurrence,
                        Modifier.fillMaxWidth(), admitted = admitted, onOpen = onPicturesOpen,
                    ) { if (it in tabs.indices) onSelectTab(it) }
                }
            }
            com.goldenageretro.launcher.apps.AndroidCardManageStrip(
                theme = theme,
                game = game,
                preview = preview,
                viewOccurrence = viewOccurrence,
                admitted = admitted,
                onRemoved = onClose,
            )
            if (!preview && onOpenTimeMachine != null) {
                GameDetailsTimeMachineBanner(
                    theme = theme,
                    gameTitle = title,
                    mediaYearRaw = mediaYearRaw,
                    viewOccurrence = viewOccurrence,
                    admitted = admitted,
                    onOpenTimeMachine = onOpenTimeMachine,
                )
            }
            game.platformId?.let { platform ->
                if (held.controls.value) ControlsForGameDialog(theme, gameId, platform) { held.controls.value = false }
            }
            if (held.collections.value) GameCollectionsDialog(theme, game) { held.collections.value = false }
            if (held.edit.value) GameEditDialog(theme, game, art, held.editDrafts, held.edit, onPictureChanged)
            if (uiState.reportOpen) LaunchReportDialog(theme, gameId) { onSetReportOpen(false) }
            GameDetailsStatusLines(
                theme = theme, context = context, steam = steam, freeArtAsking = freeArtAsking,
                keyedAsking = keyedAsking, artAsks = artAsks, achievements = achievements, scrapes = scrapes,
                launchStatus = launchStatus, installHelp = installHelp, websiteRefused = uiState.websiteRefused,
                viewOccurrence = viewOccurrence, admitted = admitted, onWebsiteRefused = onWebsiteRefused,
            )
        }
        if (scrollable && controlsScroll.canScrollForward) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE).testTag(MORE_BELOW_TAG)
                    .background(Brush.verticalGradient(
                        listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)),
                    )),
            )
        }
    }
}

@Composable
private fun buildGameMoreActions(
    game: LibraryGamePreview,
    steam: Boolean,
    screenScraperReady: Boolean,
    eligibleKeys: List<KeyedArt>,
    admitted: (Any) -> Boolean,
    onGetFreeArt: () -> Unit,
    onScrape: () -> Unit,
    onGetKeyedArt: (KeyedArt) -> Unit,
    onOpenControls: () -> Unit,
    onOpenCollections: () -> Unit,
    onOpenEdit: () -> Unit,
    onGetAchievements: () -> Unit,
    onOpenReport: () -> Unit,
    onFavorite: () -> Unit,
): List<GridAction> = buildList {
    if (steam || FreeBoxArt.system(game.platformId) != null) {
        val source = if (steam) R.string.steamart_store_get else R.string.freeart_get
        add(GridAction(stringResource(source), "↓") { if (admitted(it)) onGetFreeArt() })
    }
    if (screenScraperReady) {
        add(GridAction(stringResource(R.string.view_scrape), "↓") { if (admitted(it)) onScrape() })
    }
    for (source in eligibleKeys) {
        val label = stringResource(R.string.keyed1086_find, stringResource(source.name))
        add(GridAction(label, "✦") { if (admitted(it)) onGetKeyedArt(source) })
    }
    if (game.platformId != null) {
        add(GridAction(stringResource(R.string.controls_open), "🎮") { if (admitted(it)) onOpenControls() })
    }
    add(GridAction(stringResource(R.string.collections_title), "▤") { if (admitted(it)) onOpenCollections() })
    add(GridAction(stringResource(R.string.edit1073_open), "✎") { if (admitted(it)) onOpenEdit() })
    add(GridAction(stringResource(R.string.ra_game_get), "★") { if (admitted(it)) onGetAchievements() })
    add(GridAction(stringResource(R.string.report1118_open), "≡") { if (admitted(it)) onOpenReport() })
    if (size % 2 == 1) {
        add(GridAction(stringResource(R.string.browser_favorite), if (game.favorite == true) "★" else "☆") {
            if (admitted(it)) onFavorite()
        })
    }
}

@Composable
private fun GameDetailsStatusLines(
    theme: Theme,
    context: Context,
    steam: Boolean,
    freeArtAsking: Boolean,
    keyedAsking: Boolean,
    artAsks: GameArtFetchState,
    achievements: GameAchievementsState,
    scrapes: GameScrapeState,
    launchStatus: String?,
    installHelp: EmulatorInstallHelp?,
    websiteRefused: Boolean,
    viewOccurrence: Any,
    admitted: (Any) -> Boolean,
    onWebsiteRefused: (Boolean) -> Unit,
) {
    artAsks.freeLine(freeArtAsking, steam)?.let {
        Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
    }
    keyedArtLine(artAsks.keyedLine(keyedAsking))?.let {
        Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
    }
    achievementsLine(achievements.line())?.let {
        Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
    }
    scrapeLine(scrapes.line())?.let {
        Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3)
    }
    launchStatus?.let { InView(it) { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) } }
    installHelp?.let { help ->
        Copy(stringResource(help.explanation), theme, MetricRole.CAPTION, ColorRole.MUTED)
        OwnedAction(stringResource(help.label), theme, viewOccurrence, compact = true) {
            if (admitted(it)) onWebsiteRefused(!help.open(context))
        }
        if (websiteRefused) {
            InView(websiteRefused) {
                Copy(stringResource(R.string.launch398_browser_refused), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            }
        }
    }
}

/** Pinned Play, Favorite, Close actions and controller hint bar at the foot of the details column. */
@Composable
internal fun GameDetailsActionsFooter(
    theme: Theme,
    game: LibraryGamePreview,
    gameId: String,
    host: View,
    playFocus: FocusRequester,
    viewOccurrence: Any,
    copyAndPlay: Boolean,
    onLaunch: ((View) -> Unit)?,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onClose: () -> Unit,
    admitted: (Any) -> Boolean,
    onPlayPositioned: (LayoutCoordinates) -> Unit,
    activeEmulatorLabel: String? = null,
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (keptCopiesOffered && copyAndPlay && onLaunch != null) {
            GameCopyChoice(
                theme, gameId, GameTitles.clean(game.title ?: ""), viewOccurrence, admitted,
                andPlay = { onLaunch(host) },
            )
        }
        activeEmulatorLabel?.takeIf { it.isNotBlank() }?.let { routeLabel ->
            Copy(
                stringResource(R.string.view_active_emulator_hint, routeLabel),
                theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1,
            )
        }
        @Composable fun Play(modifier: Modifier) = PlayButton(
            theme, modifier.focusRequester(playFocus).onGloballyPositioned(onPlayPositioned), viewOccurrence,
        ) {
            if (admitted(it)) {
                if (onLaunch != null) onLaunch(host) else onPlay()
            }
        }
        @Composable fun Others() {
            ViewButton(
                theme, if (game.favorite == true) "★" else "☆",
                theme.label(ThemeLabel.FAVORITE) ?: stringResource(R.string.browser_favorite),
                viewOccurrence, description = stringResource(R.string.browser_favorite),
            ) { if (admitted(it)) onFavorite() }
            ViewButton(theme, "✕", stringResource(R.string.view_close), viewOccurrence) {
                if (admitted(it)) onClose()
            }
        }
        GameDetailsActions1198(theme, { Play(it) }, { Others() })
        GamepadHintBar(theme, stringResource(R.string.view_keys))
    }
}
