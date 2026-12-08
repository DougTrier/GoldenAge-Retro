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
import android.view.KeyEvent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import android.view.View
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.ManualPage
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.fetch
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.pausedLine
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import androidx.compose.ui.graphics.Color
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The game view a card opens (Doug, 2026-09-27, approved at the Odin's size: "a nice big pop up view of the game with tabs
 * ... have a way to return to where we came from"). The picture is large, with a tab for each kind of media the user's
 * scraper saved (only those there are; L1 and R1 step through them); the name, system, year, publisher and description;
 * Play, Favorite and Close. Back or Close returns to the list exactly where it was, which stays behind the view.
 *
 * Play with (baseline 260 C3): when [onPlayWith] is given, a "Play with…" action beside Scrape, and X released on the view,
 * open the caller's chooser. Everything here acts only while this view owns input: the page actually started, this
 * view's window in front, and no inner dialog (Play with [playWithOpen], the scrape chooser, the manual reader or
 * Genres). X counts only for the unrepeated press that went down here with the same device, source and down time, on the
 * same live [playWithOwner] and exact [onPlayWith] callback, in the same press epoch, not cancelled; a stop, losing
 * focus, a repeat, an inner dialog or a new owner retires it at once, on the view's one stable input owner. A fresh
 * [playWithReturn] request brings focus back to Play with only while nobody has used the view since (keys, touch or
 * focus), once its own window is in front and the action is laid out (shared [returnFocus]). All are defaulted, so
 * existing callers are unchanged.
 */
@Composable
internal fun GameView(theme: Theme, game: LibraryGamePreview, art: GameArt, onPlay: () -> Unit, onFavorite: () -> Unit,
    onClose: () -> Unit, onPlayWith: (() -> Unit)? = null, playWithOpen: Boolean = false, playWithOwner: Any? = null,
    playWithReturn: Any? = null, onLaunch: ((android.view.View) -> Unit)? = null,
    launchStatus: String? = null,
    installHelp: EmulatorInstallHelp? = null, copyAndPlay: Boolean = false) {
    //402: presentation survives a window move; native input/player leases are recreated, never carried over.
    // It also survives Android rebuilding the screen (a rotation, dark mode, font size): INV-659. It is held by game in
    // [GameViewHeld], not saved by position: a phone lays the view out in another place when it turns.
    val held = remember(game.gameId) { GameViewHeld.of(game.gameId.toString()) }
    val mediaState = remember(game.gameId) { GameMediaState(held.tab, held.reading, held.expanded) }
    val isRebuilding = rebuilding()
    androidx.compose.runtime.DisposableEffect(game.gameId) {
        onDispose { if (!isRebuilding()) GameViewHeld.drop(game.gameId.toString()) }
    }
    CompanionGameDetails {
        GameDetailsContent(theme, game, art, onPlay, onFavorite, onClose, onPlayWith, playWithOpen, playWithOwner,
            playWithReturn, onLaunch, launchStatus, installHelp, mediaState, copyAndPlay)
    }
}

/** Source-owned presentation only, with no launch, foreground, input or persisted permission authority. */
internal class GameMediaState(val tab: androidx.compose.runtime.MutableIntState,
    val reading: androidx.compose.runtime.MutableState<Int?>, val expanded: androidx.compose.runtime.MutableState<MediaKind?>)

/**
 * One game view's presentation and open dialogs, by game, kept while Android rebuilds the screen (INV-659): the tab,
 * the manual page, full screen, Controls, Collections, Genres and Edit details with its drafts. Dropped when the view
 * closes for real.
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
        private val held = java.util.concurrent.ConcurrentHashMap<String, GameViewHeld>()
        fun of(gameId: String): GameViewHeld = held.getOrPut(gameId) { GameViewHeld() }
        fun drop(gameId: String) { held.remove(gameId) }
    }
}

/**
 * The scrape chooser's offer while it is open, by game (INV-659). The offer is ScreenScraper's answer and cannot be
 * saved with the screen; held here, a view rebuilt by a rotation shows the same chooser instead of closing it, which
 * would cost another request of the day's allowance. It goes when the chooser closes or the view closes for real.
 */
internal object OpenScrapeOffers {
    private val offers = java.util.concurrent.ConcurrentHashMap<String, ScrapeLookup.Found>()
    fun get(gameId: String): ScrapeLookup.Found? = offers[gameId]
    fun set(gameId: String, offer: ScrapeLookup.Found?) { if (offer == null) offers.remove(gameId) else offers[gameId] = offer }
}

/** Whether the screen showing this composition is being rebuilt by Android (a rotation), not closed. */
@Composable
internal fun rebuilding(): () -> Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(context) {
        var c: android.content.Context? = context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val activity = c as? android.app.Activity
        ({ activity?.isChangingConfigurations == true })
    }
}

/** The existing game/input/scrape owner is shared by local and companion windows (Library400). */
@Composable
internal fun GameDetailsContent(theme: Theme, game: LibraryGamePreview, art: GameArt, onPlay: () -> Unit, onFavorite: () -> Unit,
    onClose: () -> Unit, onPlayWith: (() -> Unit)?, playWithOpen: Boolean, playWithOwner: Any?,
    playWithReturn: Any?, onLaunch: ((android.view.View) -> Unit)?, launchStatus: String?, installHelp: EmulatorInstallHelp?,
    mediaState: GameMediaState, copyAndPlay: Boolean = false, showPreviewControls: Boolean = true) {
    val preview = LocalGameDetailsReadOnly.current
    val controlsVisible = !preview || showPreviewControls
    val id = game.gameId.toString()
    // A finished scrape changes the art's version, which reads the card again here and in the list.
    val coverStyle = rememberCoverStyle()
    val card by produceState<GameCardArt?>(null, id, art.version(id), coverStyle) { value = art.cardOrEmpty(id, CARD_WIDTH, coverStyle) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var websiteRefused by remember(id, launchStatus, installHelp) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // This game's scrape (INV-869): the step under way; while a big game file is read for its fingerprints
    // (IMP-09.11), how far it is (small files are read too fast to show); what it came to; whether a find was set
    // aside; and the chooser offered.
    val scrapes = remember(id) { GameScrapeState() }
    val scraping by scrapes::working
    val screenScraperReady = com.goldenageretro.launcher.scrape.rememberScreenScraperArtworkReady(!preview)
    // Free box art (IMP-09.01) and art with the person's own keys (IMP-32.03, one source, this one game): each asked
    // for only from this view's own button; their lines say what came of it (INV-869).
    val artAsks = remember(id) { GameArtFetchState() }
    var reportOpen by remember { mutableStateOf(false) }
    // A More choice, run once this view owns input again after the dropdown's list closes (baseline 1133).
    var pendingMore by remember(id) { mutableStateOf<GridAction?>(null) }
    // The Pictures list open under its button: it owns the controller until it closes (baseline 1133).
    var picturesOpen by remember(id) { mutableStateOf(false) }
    // The game's settings window (baseline 1133): a dialog over the view while it is open.
    var settingsOpen by remember(id) { mutableStateOf(false) }
    // Fetches run past a rotation and leave their outcome for this game's view, rebuilt or not (INV-657).
    val fetches by com.goldenageretro.launcher.art.ArtFetches.states.collectAsState()
    val freeKey = "free:$id"
    val scrapeKey = "scrape:$id"
    val freeArtAsking = fetches[freeKey] is com.goldenageretro.launcher.art.ArtFetches.State.Working
    val keyedKey = "keyed:$id"
    val keyedAsking = fetches[keyedKey] is com.goldenageretro.launcher.art.ArtFetches.State.Working
    LaunchedEffect(fetches[keyedKey], preview) {
        if (!preview && fetches[keyedKey] is ArtFetches.State.Done) artAsks.keyedFinished(ArtFetches.take(keyedKey))
    }
    LaunchedEffect(fetches[freeKey], preview) {
        if (!preview && fetches[freeKey] is ArtFetches.State.Done) artAsks.freeFinished(ArtFetches.take(freeKey))
    }
    // This game's RetroAchievements progress, asked only on a press (IMP-26.06, INV-869).
    val achievements = remember(id) { GameAchievementsState() }
    // Controls for this game (IMP-26.08): the emulator's own guidance, read when opened.
    val held = rememberGameDetailsHeld(id)
    var controlsOpen by held.controls
    // This game's collections (IMP-07.03).
    var collectionsOpen by held.collections
    // A lookup that found the game while another window owned input: no chooser was put over it (260 C3). What
    // ScreenScraper has for the game, shown in the chooser until the user picks (Doug 2026-09-28: "option on what they
    // want to pull"). The offer keeps the genre scope its lookup froze for this preview (435), paired until it is fetched.
    val offer by scrapes::offer
    // Held while open, so a rebuilt view shows the same chooser (INV-659); dropped when the view closes for real. It is
    // shown again only once this view's window is in front: a chooser composed in the rebuilt screen's first frame got a
    // window that never drew, and blocked the view (emulator, API 30).
    var restored by remember(id, preview) { mutableStateOf(preview || OpenScrapeOffers.get(id) == null) }
    LaunchedEffect(id, offer, restored, preview) { if (!preview && restored) OpenScrapeOffers.set(id, offer) }
    val isRebuilding = rebuilding()
    androidx.compose.runtime.DisposableEffect(id, preview) {
        onDispose { if (!preview && !isRebuilding()) OpenScrapeOffers.set(id, null) }
    }
    val scraper by remember { lazy { OneGameScrape(context.applicationContext) } }
    // The manual open full screen, at this page (Doug, 2026-09-27: "open up full so it is readable").
    var reading by mediaState.reading
    var expanded by mediaState.expanded
    // Whether the Genres editor of this game is shown (root's additive GenreEntry callback, 260 C3).
    var genresOpen by held.genres
    // The view's one stable input owner (260 C3), never keyed, so the lifecycle observer, focus loss, an inner dialog and
    // an owner change all retire the same arm; and the live values a delayed callback is checked against.
    val input = remember { GameViewInput() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val chooserOpen by rememberUpdatedState(playWithOpen)
    val liveOwner by rememberUpdatedState(playWithOwner)
    val liveEntry by rememberUpdatedState(onPlayWith)
    val liveReturn by rememberUpdatedState(playWithReturn)
    val liveId by rememberUpdatedState(id)
    SideEffect {
        input.owner(playWithOwner)
        if (playWithOpen) input.arm = null
    }
    DisposableEffect(lifecycle, input) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) input.stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); input.stop() }
    }
    /** No dialog over this view owns input and the page is actually started (read live, at the moment of use). */
    fun modalFree(): Boolean = !preview && liveStarted(lifecycle) && !chooserOpen && offer == null && reading == null && expanded == null && !genresOpen &&
        !picturesOpen && !settingsOpen
    /** This view itself owns input now: [modalFree] and its own window actually in front. */
    fun inputFree(): Boolean = modalFree() && input.view?.hasWindowFocus() == true
    LaunchedEffect(id) {
        if (restored) return@LaunchedEffect
        val held = OpenScrapeOffers.get(id)
        // Wait for this view's own window to be in front, then put the same chooser back.
        while (held != null && !inputFree()) kotlinx.coroutines.delay(RESTORE_POLL_MS)
        if (held != null) scrapes.restore(held)
        restored = true
    }
    // This view's occurrence (260 C4): one per game and entry owner. Every control of the view is owned by it, so a press
    // that began on a replaced game or owner never acts on the new one; [admitted] is the check every control makes.
    val viewOccurrence = remember(id, playWithOwner) { Any() }
    val liveOccurrence by rememberUpdatedState(viewOccurrence)
    fun admitted(occurrence: Any): Boolean = occurrence === liveOccurrence && inputFree()
    LaunchedEffect(pendingMore) {
        val action = pendingMore ?: return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(MORE_WAIT_MS) { while (!inputFree()) kotlinx.coroutines.delay(RESTORE_POLL_MS) }
        pendingMore = null
        // Its own admission still decides: a view that never owned input again refuses it, as a stale press would be.
        action.onPress(viewOccurrence)
    }
    fun getFreeArt() {
        if (freeArtAsking || !inputFree()) return
        val forId = id
        val app = context.applicationContext
        val platform = game.platformId
        val title = game.title
        artAsks.freeStarted()
        com.goldenageretro.launcher.art.ArtFetches.start("free:$forId") {
            val outcome = try {
                com.goldenageretro.launcher.art.FreeBoxArt.fetch(app, forId, platform, title, AppProviderPauses.client(app))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                com.goldenageretro.launcher.art.FreeArtOutcome.Unavailable
            }
            if (outcome is com.goldenageretro.launcher.art.FreeArtOutcome.Saved && outcome.kept > 0)
                com.goldenageretro.launcher.art.GameArt.shared(app).changed(forId)
            outcome
        }
    }
    fun getKeyedArt(source: com.goldenageretro.launcher.art.KeyedArt) {
        if (keyedAsking || !inputFree()) return
        val forId = id
        val app = context.applicationContext
        val title = game.title
        val platform = game.platformId
        artAsks.keyedStarted(source)
        com.goldenageretro.launcher.art.ArtFetches.start("keyed:$forId") {
            val outcome = try {
                val login = source.login(app)
                val observed = (login.observe() as? com.goldenageretro.security.CredentialResult.Success)?.value
                if (observed?.signedIn != true) com.goldenageretro.launcher.art.FreeArtOutcome.Unavailable
                else (login.use(observed) { saved ->
                    withContext(Dispatchers.IO) {
                        source.fetch(app, forId, title, platform, AppProviderPauses.client(app), saved.user, saved.key)
                    }
                } as? com.goldenageretro.security.CredentialResult.Success)?.value
                    ?: com.goldenageretro.launcher.art.FreeArtOutcome.Unavailable
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                com.goldenageretro.launcher.art.FreeArtOutcome.Unavailable
            }
            if (outcome is com.goldenageretro.launcher.art.FreeArtOutcome.Saved && outcome.kept > 0)
                com.goldenageretro.launcher.art.GameArt.shared(app).changed(forId)
            outcome
        }
    }
    fun getAchievements() {
        if (!achievements.canAsk || !inputFree()) return
        val forId = id
        achievements.started()
        scope.launch {
            val outcome = try {
                com.goldenageretro.launcher.keys.RaGameLookup.progress(context.applicationContext, forId, game.platformId, game.title.orEmpty())
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                com.goldenageretro.launcher.keys.RaGameOutcome.Unavailable
            }
            if (liveId == forId) achievements.finished(outcome)
        }
    }
    fun scrape() {
        if (!screenScraperReady || scraping != null || !inputFree()) return
        val op = Any()
        val forId = id
        // The preview this press was made on: its canonical ID and identity link scope the lookup's genres (435).
        val forGame = game
        input.scrape = op
        scrapes.lookupStarted()
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) {
                    try {
                        LibraryBackgroundWork.run {
                            scraper.lookup(forGame) { read, of ->
                                if (input.scrape === op && liveId == forId && of >= SHOW_READING_BYTES)
                                    scrapes.reading((read * 100 / of).toInt())
                            }
                        }
                    } catch (_: LibraryBackgroundBusyException) {
                        ScrapeLookup.Stopped(ScrapeOutcome.BackgroundBusy)
                    }
                }
                // Only this lookup, for this game, publishes (260 C3); an equal flag alone never makes an older one current.
                if (input.scrape !== op || liveId != forId) return@launch
                input.scrape = null
                when (found) {
                    // A chooser is put up only while this view owns input; otherwise it says it was set aside, nothing fetched.
                    is ScrapeLookup.Found -> if (scrapes.found(found, inputFree())) input.arm = null
                    is ScrapeLookup.Stopped -> scrapes.stopped(found.outcome)
                }
                scrapes.idle()
            } finally {
                if (input.scrape === op && liveId == forId) {
                    input.scrape = null
                    scrapes.idle()
                }
            }
        }
    }
    fun fetch(found: ScrapeLookup.Found, choice: ScrapeChoice.Choice) {
        // Only from the chooser rendered for exactly this offer, with nothing else owning input.
        if (!screenScraperReady || offer !== found || chooserOpen || reading != null || expanded != null ||
            genresOpen || !liveStarted(lifecycle)) return
        val op = Any()
        val forId = id
        input.scrape = op
        scrapes.fetchStarted()
        val app = context.applicationContext
        val worker = scraper
        // Runs to its end past a rotation; what was saved is told to the cards there, and this game's view, rebuilt or
        // not, shows the line (INV-657).
        com.goldenageretro.launcher.art.ArtFetches.start("scrape:$forId") {
            val outcome = try {
                LibraryBackgroundWork.run {
                    if (com.goldenageretro.launcher.scrape.ScraperLogin(app).artworkAccount() != null)
                        worker.fetch(forId, found, choice.kinds, choice.details)
                    else ScrapeOutcome.Failed(ScraperResult.CredentialsUnavailable)
                }
            } catch (_: LibraryBackgroundBusyException) {
                ScrapeOutcome.BackgroundBusy
            }
            if (outcome !is ScrapeOutcome.BackgroundBusy) com.goldenageretro.launcher.art.GameArt.shared(app).changed(forId)
            outcome
        }
    }
    LaunchedEffect(fetches[scrapeKey], preview) {
        if (preview) return@LaunchedEffect
        when (fetches[scrapeKey]) {
            is ArtFetches.State.Working -> scrapes.fetchRunning()
            is com.goldenageretro.launcher.art.ArtFetches.State.Done -> {
                val taken = ArtFetches.take(scrapeKey) as? ScrapeOutcome
                input.scrape = null; scrapes.fetchDone(taken)
            }
            null -> Unit
        }
    }
    offer?.takeIf { screenScraperReady }?.let { found ->
        ScrapeChooser(theme, found.game, game.title, onGet = { fetch(found, it) }, onCancel = { scrapes.cancel(found) })
    }
    val media = card?.media
    val tabs = TAB_ORDER.filter { media?.kinds?.containsKey(it) == true }
    var tab by mediaState.tab
    // Bumped when the person picks another source for the shown picture, so it is drawn again (INV-655).
    var pictureRevision by remember(id) { mutableIntStateOf(0) }
    val kind = tabs.getOrNull(tab)
    val fullScreenLabel = stringResource(R.string.view401_full_screen)
    val system = libraryGameSourceLabel(androidx.compose.ui.platform.LocalResources.current, game)
    val label = GameTitles.split(game.title ?: "")
    val title = media?.title ?: label.first
    val play = remember { FocusRequester() }
    var playAt by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // Play with's own focus target and where it is laid out now (the focus return's origin, 260 C3).
    val playWithFocus = remember { FocusRequester() }
    var playWithAt by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val manual = media?.kinds?.get(MediaKind.MANUAL)
    fun switchFullScreenKind(nextKind: MediaKind) {
        if (liveOccurrence !== viewOccurrence) return
        val nextIndex = tabs.indexOf(nextKind)
        if (nextIndex >= 0) tab = nextIndex
        if (nextKind == MediaKind.MANUAL) {
            expanded = null
            reading = 0
        } else {
            reading = null
            expanded = nextKind
        }
    }
    fun stepFullScreen(currentKind: MediaKind, delta: Int) {
        if (tabs.size <= 1) return
        val cur = tabs.indexOf(currentKind).takeIf { it >= 0 } ?: 0
        val next = (cur + delta + tabs.size) % tabs.size
        switchFullScreenKind(tabs[next])
    }
    // The manual reader is its own window and owns its own controls and Back (260 C4); its exits act only for this view's
    // occurrence, so a reader left from a replaced game changes nothing of the new one.
    reading?.let { page ->
        if (manual != null) ManualReader(
            theme = theme,
            art = art,
            uri = manual,
            title = title,
            start = page,
            hasOtherAssets = tabs.size > 1,
            onPrevAsset = { stepFullScreen(MediaKind.MANUAL, -1) },
            onNextAsset = { stepFullScreen(MediaKind.MANUAL, 1) },
            onBackToGame = { if (liveOccurrence === viewOccurrence) reading = null },
            onBackToList = { if (liveOccurrence === viewOccurrence) onClose() },
        )
    }
    val onCompanion = LocalCompanionEntry.current != null
    val deckBus = LocalThorDeckBus.current
    val currentExpanded = expanded
    val expandedUri = currentExpanded?.let { media?.kinds?.get(it) }
    val promoteToUpperCinema = onCompanion && deckBus != null && currentExpanded != null &&
        currentExpanded != MediaKind.VIDEO && expandedUri != null
    val cinemaTabLabels = tabs.map { it to tabLabel(it, game.title ?: "") }
    val expandedKindLabel = currentExpanded?.let { tabLabel(it, game.title ?: "") } ?: ""
    DisposableEffect(promoteToUpperCinema, currentExpanded, expandedUri, title, deckBus) {
        if (promoteToUpperCinema) {
            val hostBus = requireNotNull(deckBus)
            val kindVal = requireNotNull(currentExpanded)
            val uriVal = requireNotNull(expandedUri)
            hostBus.cinemaMedia = ThorCinemaMedia(
                title = title,
                kind = kindVal,
                kindLabel = expandedKindLabel,
                uri = uriVal,
                tabs = cinemaTabLabels,
                art = art,
                onSelectKind = { switchFullScreenKind(it) },
                onStep = { stepFullScreen(kindVal, it) },
                onClose = { if (liveOccurrence === viewOccurrence) expanded = null },
            )
        } else {
            deckBus?.cinemaMedia = null
        }
        onDispose { if (deckBus?.cinemaMedia != null) deckBus.cinemaMedia = null }
    }
    expanded?.let { selected ->
        media?.kinds?.get(selected)?.let { uri ->
            if (promoteToUpperCinema) {
                // On dual-screen Thor, full-bleed high-res artwork shines on the larger 6.0" upper display,
                // while this companion dialog keeps controller focus & filmstrip controls on the lower display.
                val closeAction: () -> Unit = { if (liveOccurrence === viewOccurrence) expanded = null }
                CompanionDialog(onDismissRequest = closeAction, dismissOnClickOutside = false) {
                    LibraryDialogInput()
                    val cardShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
                    Column(Modifier.fillMaxWidth().padding(18.dp).themedSurface(theme)
                        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS), cardShape)
                        .padding(16.dp).testTag("media401-fullscreen"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Copy(title, theme, MetricRole.HEAD, ColorRole.TEXT, weight = 700, maxLines = 1)
                        Copy(stringResource(R.string.cinema_showing_upper, expandedKindLabel), theme,
                            MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1)
                        if (tabs.size > 1) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                cinemaTabLabels.forEach { (kindOption, labelText) ->
                                    ViewTab(theme, labelText, kindOption == selected, viewOccurrence, solid = true) {
                                        if (admitted(it)) switchFullScreenKind(kindOption)
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OwnedAction(stringResource(R.string.cinema_prev_short), theme, viewOccurrence,
                                    Modifier.weight(1f), compact = true) {
                                    if (admitted(it)) stepFullScreen(selected, -1)
                                }
                                OwnedAction(stringResource(R.string.cinema_next_short), theme, viewOccurrence,
                                    Modifier.weight(1f), compact = true) {
                                    if (admitted(it)) stepFullScreen(selected, 1)
                                }
                            }
                        }
                        OwnedAction(stringResource(R.string.view_close), theme, viewOccurrence,
                            Modifier.fillMaxWidth(), primary = true) {
                            if (admitted(it)) closeAction()
                        }
                    }
                }
            } else {
                FullScreenMedia(
                    theme = theme,
                    art = art,
                    uri = uri,
                    title = title,
                    kind = selected,
                    tabs = tabs,
                    gameFileName = game.title,
                    revision = pictureRevision,
                    viewOccurrence = viewOccurrence,
                    onStep = { delta -> stepFullScreen(selected, delta) },
                    onBackToGame = { if (liveOccurrence === viewOccurrence) expanded = null },
                )
            }
        }
    }
    // Back closes the view only while the view itself owns input (no chooser, manual or Genres window over it).
    GameDetailsWindow(onDismiss = { if (inputFree()) onClose() }) {
        // This view's own window (260 C3): its focus is what X, touch and the focus return check, not the list's.
        val host = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(host) {
            input.view = host
            onDispose { if (input.view === host) input.view = null }
        }
        //413: Dialog is a separate composition; initial Play focus waits for its own native window and layout.
        // One new-view request only. Explicit input, another modal or lost ownership cancels it without replay.
        val initialPlayTurn = remember(viewOccurrence) { input.turn.value }
        LaunchedEffect(viewOccurrence, host, preview) {
            if (preview) return@LaunchedEffect
            returnFocus(play, input.turn, initialPlayTurn, window, host,
                owns = { liveOccurrence === viewOccurrence && liveId == id && modalFree() && liveReturn == null },
                placed = { playAt?.isAttached == true })
        }
        // Back to Play with for a fresh request only (260 C3): the request, owner, game and entry still current, nothing
        // over the view, and nobody has used the view since the request; see [returnFocus] for the waits and rechecks.
        val since = remember(playWithReturn) { input.turn.value }
        LaunchedEffect(playWithReturn, id) {
            val request = playWithReturn ?: return@LaunchedEffect
            val owner = playWithOwner
            returnFocus(playWithFocus, input.turn, since, window, host,
                owns = { liveReturn === request && liveOwner === owner && liveId == id && liveEntry != null && modalFree() },
                placed = { playWithAt?.isAttached == true })
        }
        val companionEntry = LocalCompanionEntry.current
        val voiceActivity = remember(companionEntry, context) {
            var current: android.content.Context? = companionEntry?.source?.context ?: context
            var found: MainActivity? = null
            while (current is android.content.ContextWrapper) {
                if (current is MainActivity) { found = current; break }
                current = current.baseContext
            }
            found ?: (current as? MainActivity)
        }
        // The whole screen, not a window over the list (Doug 2026-09-28: "it should be full screen size, that would give us
        // more room"); the list waits unchanged behind it.
        Row(Modifier.fillMaxSize()
            .background(theme.ink(ColorRole.BACKGROUND))
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = VIEW_GLASS))
            // Every key, pointer and focus entry here is explicit input a pending focus return must not override (260 C3).
            .countsInput(input.turn)
            // Losing focus within the view ends an armed X press.
            .onFocusChanged { if (!it.hasFocus) input.arm = null }
            .onPreviewKeyEvent {
                val native = it.nativeKeyEvent
                // Both local (LibraryDialogInput) and companion (CompanionActivity) windows already pass through
                // MainActivity.dispatchControllerInput, so native.keyCode is canonical (never re-translated).
                if (modalFree() && voiceActivity != null && native.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                    if (voiceActivity.dispatchGlobalVoiceY(native)) return@onPreviewKeyEvent true
                }
                // X released on the view opens Play with (baseline 260 C3): an unrepeated key-down arms it only while the
                // view owns input; a repeat retires it; the release acts only for the same device, source and down time,
                // the same live owner and exact entry callback, the same epoch, not cancelled, and the view still owning
                // input. A key-down alone never acts.
                if (onPlayWith != null && native.keyCode == KeyEvent.KEYCODE_BUTTON_X) {
                    when (it.type) {
                        KeyEventType.KeyDown -> input.arm = if (native.repeatCount == 0 && inputFree()) {
                            PlayWithArm(native.deviceId, native.source, native.downTime, playWithOwner, onPlayWith, input.epoch)
                        } else null
                        KeyEventType.KeyUp -> {
                            val armed = input.arm
                            input.arm = null
                            val entry = liveEntry
                            val matches = armed != null && entry != null && armed.device == native.deviceId &&
                                armed.source == native.source && armed.downTime == native.downTime &&
                                armed.owner === liveOwner && armed.entry === entry && armed.epoch == input.epoch &&
                                native.flags and KeyEvent.FLAG_CANCELED == 0
                            if (matches && inputFree()) entry.invoke()
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                // L1 and R1 step through the tabs, as the view's hint says; only while the view owns input.
                val by = when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1 -> -1
                    KeyEvent.KEYCODE_BUTTON_R1 -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown && tabs.isNotEmpty() && inputFree()) tab = (tab + by).mod(tabs.size)
                true
            }
            .padding(12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // The art takes the larger share now the buttons are stacked on the right (baseline 1133).
            Column(Modifier.weight(ART_SHARE).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The picture has the whole column (Doug, 2026-11-04: "put both drop downs on the right side which frees up
                // the left side for bigger box art"); its kind is chosen in the Pictures dropdown on the right (INV-205).
                Box(Modifier.weight(1f).fillMaxWidth().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center) {
                    val uri = kind?.takeIf { controlsVisible || (it != MediaKind.MANUAL && it != MediaKind.VIDEO) }
                        ?.let { media?.kinds?.get(it) }
                    when {
                        card == null -> Unit
                        uri == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Copy(system, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
                            Copy(stringResource(R.string.browser_no_picture), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
                        }
                        kind == MediaKind.MANUAL -> ManualPages(theme, art, uri, viewOccurrence, ::admitted) {
                            reading = it; input.arm = null
                        }
                        kind == MediaKind.VIDEO -> if (modalFree()) VideoPreview(theme, uri, viewOccurrence, ::admitted) {
                            if (admitted(viewOccurrence)) { expanded = kind; input.arm = null }
                        }
                        else -> {
                            val pictureModifier = if (controlsVisible) {
                                val picturePress = rememberOwnedPress(viewOccurrence) {
                                    if (admitted(it)) { expanded = kind; input.arm = null }
                                }
                                Modifier.ownedPress(picturePress, Role.Button)
                                    .semantics { contentDescription = fullScreenLabel }
                            } else Modifier
                            BigPicture(theme, art, uri, pictureModifier, revision = pictureRevision,
                                turns = kind == MediaKind.PHYSICAL && GameFormat.isDisc(game.title ?: ""))
                        }
                    }
                    // Every available picture/video has the same explicit controller route; Manual keeps its reader.
                    if (controlsVisible && uri != null && kind != MediaKind.MANUAL) Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                        ViewTab(theme, stringResource(R.string.view401_full_screen), false, viewOccurrence, solid = true) {
                            if (admitted(it)) { expanded = kind; input.arm = null }
                        }
                    }
                }
                // Quick media asset strip for one-tap switching between Cover, 3D Box, Screenshot, Video & Manual.
                if (controlsVisible && tabs.size > 1) {
                    val quickGameTitle = game.title ?: ""
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        tabs.forEachIndexed { idx, mediaKind ->
                            ViewTab(theme, tabLabel(mediaKind, quickGameTitle), idx == tab.coerceIn(0, tabs.size - 1),
                                viewOccurrence, solid = true) {
                                if (admitted(it)) tab = idx
                            }
                        }
                    }
                }
                // Where the shown picture came from, and the other sources kept beside it to choose (INV-654, INV-655).
                kind?.takeIf { it !in com.goldenageretro.launcher.scrape.MediaExtras.KINDS }?.let { shownKind ->
                    ArtSourceRow(theme, id, shownKind, media?.kinds?.get(shownKind), media, viewOccurrence, ::admitted,
                        chooseAlternative = controlsVisible) { pictureRevision++ }
                }
            }
            // Library401: metadata scrolls above the reserved actions, never pushing Play/Favorite/Close below the fold.
            // Large-font action overflow has its own bounded scroller; focused controls remain reachable. The actions
            // and their key line are measured first and always shown whole (INV-567): the controls above them scroll in
            // at most 65% of the column and what the actions leave, and the details take the rest (October 15, 2026: on
            // the small companion the actions were the end of that scroller and fell below it).
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val viewport = maxHeight
                Layout(contents = listOf({
                    // The heading is measured before everything else and always shown whole (INV-812): on the Thor's
                    // bottom screen the controls and actions left the title a sliver (November 4, 2026).
                    Column(Modifier.fillMaxWidth().testTag(GAME_HEADING), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Copy(title, theme, MetricRole.HEAD, weight = 700, maxLines = 2, scale = VIEW_TITLE)
                        Copy(listOfNotNull(system, label.second).joinToString(" · "), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
                    }
                }, {
                    val detailsScroll = rememberScrollState()
                    Box(Modifier.fillMaxWidth().clipToBounds()) {
                        Column(Modifier.fillMaxWidth().verticalScroll(detailsScroll).padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val details = listOfNotNull(media?.year, media?.publisher).joinToString(" · ")
                            if (details.isNotEmpty()) {
                                Copy(details, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
                            }
                            if (game.unavailable) {
                                Copy(stringResource(R.string.browser_unavailable_game), theme,
                                    MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
                            }
                            media?.description?.let {
                                Box(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                    Copy(it, theme, MetricRole.CAPTION, maxLines = GAME_VIEW_DESCRIPTION_LINES)
                                }
                            }
                        }
                        if (detailsScroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .height(MORE_BELOW_FADE)
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                    }
                }, controls@{
                    if (!controlsVisible) {
                        Spacer(Modifier)
                        return@controls
                    }
                    // More controls below than the column shows: a fade at its foot says so (INV-817; on the Thor's bottom
                    // screen six of the nine buttons were out of sight with nothing to show it, November 4, 2026).
                    val controlsScroll = rememberScrollState()
                    Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().verticalScroll(controlsScroll), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // Genres opens only while this view owns input (no Play with, scrape chooser or manual over it,
                        // the page started and this window in front), and its editor being shown counts as a dialog
                        // over the view: X and Play with refuse then, and an armed X is retired (260 C3).
                        GenreEntry(theme, game, allowed = { liveId == id && inputFree() },
                            onVisibilityChanged = { shown ->
                                if (liveOccurrence === viewOccurrence) { genresOpen = shown; if (shown) input.arm = null }
                            }, entryOwner = viewOccurrence, openState = held.genresEditor)
                        // Two dropdowns under the title hold what were tabs and a wall of buttons (Doug, 2026-11-04: "move
                        // everything into drop down list to make it cleaner", "put both drop downs on the right side which
                        // frees up the left side for bigger box art"). Pictures picks the kind shown on the left (INV-205;
                        // L1 and R1 still step through them); More holds the actions (INV-813). Play with keeps a button of
                        // its own (260). Every choice is owned (260 C4): a More choice waits for this view to own input
                        // again once its list has closed, then acts as its button did, under the same admission.
                        val steam = game.platformId?.let(SearchLibrary::canonicalSystem) == "windows"
                        val eligibleKeys = com.goldenageretro.launcher.art.rememberEligibleArtworkKeys(settingsOpen && !preview)
                        val moreActions = buildList {
                            if (steam || com.goldenageretro.launcher.art.FreeBoxArt.system(game.platformId) != null) {
                                val source = if (steam) R.string.steamart_store_get else R.string.freeart_get
                                add(GridAction(stringResource(source), "↓") { if (admitted(it)) getFreeArt() })
                            }
                            if (screenScraperReady) {
                                val scrapeLabel = stringResource(R.string.view_scrape)
                                add(GridAction(scrapeLabel, "↓") { if (admitted(it)) scrape() })
                            }
                            for (source in eligibleKeys) {
                                val label = stringResource(R.string.keyed1086_find, stringResource(source.name))
                                add(GridAction(label, "✦") {
                                    if (admitted(it)) getKeyedArt(source)
                                })
                            }
                            if (game.platformId != null) {
                                val label = stringResource(R.string.controls_open)
                                add(GridAction(label, "🎮") { if (admitted(it)) controlsOpen = true })
                            }
                            val colLabel = stringResource(R.string.collections_title)
                            add(GridAction(colLabel, "▤") { if (admitted(it)) collectionsOpen = true })
                            // The game's title, description and cover by hand (IMP-32.04).
                            val editLabel = stringResource(R.string.edit1073_open)
                            add(GridAction(editLabel, "✎") { if (admitted(it)) held.edit.value = true })
                            val raLabel = stringResource(R.string.ra_game_get)
                            add(GridAction(raLabel, "★") { if (admitted(it)) getAchievements() })
                            // Whether each recent launch reached its emulator, or what stopped it first (IMP-32.20).
                            val repLabel = stringResource(R.string.report1118_open)
                            add(GridAction(repLabel, "≡") { if (admitted(it)) reportOpen = true })
                            // Keep a balanced 2-column grid with zero awkward orphan cell.
                            if (size % 2 == 1) {
                                add(GridAction(stringResource(R.string.browser_favorite),
                                    if (game.favorite == true) "★" else "☆") { if (admitted(it)) onFavorite() })
                            }
                        }
                        // The game's settings window: every action, and the game's system, screen and copy choices, so
                        // nothing on the view is left below Play with to scroll to (Doug, 2026-11-04: "there is still more
                        // that you have to scroll for underneath Play With").
                        if (settingsOpen) GameSettingsWindow(theme, stringResource(R.string.view1133_more_title, title), game, id,
                            title, moreActions, onChoose = { settingsOpen = false; pendingMore = it }) { settingsOpen = false }
                        val gameTitle = game.title ?: ""
                        val tabLabels = tabs.map { tabLabel(it, gameTitle) }
                        // Settings on top and Pictures under it, one above the other, so the column stays narrow and the
                        // art has the room (Doug, 2026-11-04: "settings on top and the screenshot dropdown below that").
                        // Pictures opens in place under its button and the picture changes at once ("should not open a
                        // new screen but allow you to drop down and select and see the change right away"); Settings opens
                        // its own window, as settings do.
                        // Their touch areas already keep the faces apart, so they stack without a further gap.
                        Column(Modifier.fillMaxWidth().testTag(GAME_DROPDOWNS)) {
                            OwnedAction(stringResource(R.string.view1133_more), theme, viewOccurrence, Modifier.fillMaxWidth(),
                                compact = true, fill = true) { if (admitted(it)) { settingsOpen = true; input.arm = null } }
                            if (tabs.size > 1) PicturesDropdown(theme, tabLabels, tab.coerceIn(0, tabs.size - 1), viewOccurrence,
                                Modifier.fillMaxWidth(), admitted = ::admitted, onOpen = { picturesOpen = it; if (it) input.arm = null }) {
                                if (it in tabs.indices) tab = it
                            }
                        }
                        if (onPlayWith != null) OwnedAction(stringResource(R.string.card_play_with), theme, viewOccurrence,
                            Modifier.fillMaxWidth().focusRequester(playWithFocus).onGloballyPositioned { playWithAt = it },
                            compact = true, description = stringResource(R.string.library260_play_with_name, title), fill = true) {
                            if (admitted(it)) liveEntry?.invoke()
                        }
                        game.platformId?.let { platform ->
                            if (controlsOpen) com.goldenageretro.launcher.controls.ControlsForGameDialog(theme, id, platform) {
                                controlsOpen = false
                            }
                        }
                        if (collectionsOpen) GameCollectionsDialog(theme, game) { collectionsOpen = false }
                        if (held.edit.value) GameEditDialog(theme, game, art, held.editDrafts, held.edit) { pictureRevision++ }
                        if (reportOpen) LaunchReportDialog(theme, id) { reportOpen = false }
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
                        // Refusals belong in this foreground window (398).
                        launchStatus?.let { InView(it) { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) } }
                        installHelp?.let { help ->
                            Copy(stringResource(help.explanation), theme, MetricRole.CAPTION, ColorRole.MUTED)
                            OwnedAction(stringResource(help.label), theme, viewOccurrence, compact = true) {
                                if (admitted(it)) websiteRefused = !help.open(context)
                            }
                            if (websiteRefused) InView(websiteRefused) {
                                Copy(stringResource(R.string.launch398_browser_refused), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                            }
                        }
                    }
                    if (controlsScroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .height(MORE_BELOW_FADE).testTag(MORE_BELOW_TAG)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                    }
                }, actions@{
                    if (!controlsVisible) {
                        Spacer(Modifier)
                        return@actions
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // The emulator needs the game on this device: one press copies it and plays (INV-827). It sits
                        // with Play, never in the scrolling details, so it is in view the moment the refusal is (found on
                        // the Thor 2026-11-05: below the fold, with nothing to show it was there).
                        // Not in 1.33.0.0 (keptCopiesOffered, Doug: "Turn it off").
                        if (keptCopiesOffered && copyAndPlay && onLaunch != null) {
                            GameCopyChoice(theme, id, GameTitles.clean(game.title ?: ""), viewOccurrence, { admitted(it) },
                                andPlay = { onLaunch(host) })
                        }
                        // Play, Favorite and Close act only for this view's live occurrence while it owns input
                        // (260 C4); the parent's own Play/Favorite guards still apply after that.
                        @Composable fun Play(modifier: Modifier) = PlayButton(theme, modifier.focusRequester(play)
                            .onGloballyPositioned { playAt = it }, viewOccurrence) {
                            if (admitted(it)) { if (onLaunch != null) onLaunch(host) else onPlay() }
                        }
                        @Composable fun Others() {
                            ViewButton(theme, if (game.favorite == true) "★" else "☆",
                                theme.label(ThemeLabel.FAVORITE) ?: stringResource(R.string.browser_favorite),
                                viewOccurrence, description = stringResource(R.string.browser_favorite)) {
                                if (admitted(it)) onFavorite()
                            }
                            ViewButton(theme, "✕", stringResource(R.string.view_close), viewOccurrence) { if (admitted(it)) onClose() }
                        }
                        // Play stays wide (INV-566): beside Favorite and Close only while it keeps two action heights
                        // of width there; a narrower column gives it a full row above them (October 15, 2026: at 411 dp
                        // portrait the details column left Play a sliver, its name unreadable).
                        GameDetailsActions1198(theme, { Play(it) }, { Others() })
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            Copy(stringResource(R.string.view_keys), theme, MetricRole.CAPTION, ColorRole.MUTED,
                                maxLines = 1, scale = HINT)
                        }
                    }
                }), Modifier.fillMaxSize()) { (heading, details, controls, actions), constraints ->
                    val width = constraints.maxWidth
                    val height = constraints.maxHeight
                    val bottom = actions.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
                    val head = heading.single().measure(Constraints(minWidth = width, maxWidth = width,
                        maxHeight = (height - bottom.height).coerceAtLeast(0)))
                    val remaining = (height - bottom.height - head.height).coerceAtLeast(0)
                    val desiredDetails = if (!media?.description.isNullOrBlank()) {
                        minOf(76.dp.roundToPx(), remaining / 3)
                    } else 0
                    val cap = (remaining - desiredDetails).coerceAtLeast(0)
                    val middleCap = minOf((viewport * 0.58f).roundToPx(), cap).coerceAtLeast(0)
                    val middle = controls.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = middleCap))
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
    }
}
