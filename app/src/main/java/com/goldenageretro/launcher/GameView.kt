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
                        Copy("Showing $expandedKindLabel full-screen on Upper Display", theme,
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
                                OwnedAction("◀ Previous", theme, viewOccurrence, Modifier.weight(1f), compact = true) {
                                    if (admitted(it)) stepFullScreen(selected, -1)
                                }
                                OwnedAction("Next ▶", theme, viewOccurrence, Modifier.weight(1f), compact = true) {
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
                                    Copy(it, theme, MetricRole.CAPTION, maxLines = DESCRIPTION_LINES)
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
                            val hintText = if (onCompanion) "A Play · X Play with · L1/R1 Media · B Close"
                                else stringResource(R.string.view_keys)
                            Copy(hintText, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = HINT)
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

/**
 * The game view's line for art with the person's keys (IMP-32.03, [GameArtFetchState.keyedLine]): asking, kept beside
 * what it had, none, unreachable, named for its source.
 */
@Composable
private fun keyedArtLine(line: KeyedArtLine?): String? {
    val name = stringResource(line?.source?.name ?: return null)
    return stringResource(when (line.kind) {
        KeyedArtLine.Kind.Asking -> R.string.keyed1086_asking
        KeyedArtLine.Kind.Saved -> R.string.keyed1086_saved
        KeyedArtLine.Kind.NotFound -> R.string.keyed1086_not_found
        KeyedArtLine.Kind.Unavailable -> R.string.keyed1086_unavailable
        KeyedArtLine.Kind.CredentialsRejected -> R.string.keyed1086_wrong
        KeyedArtLine.Kind.RateLimited -> R.string.keyed1086_rate_limited
    }, name)
}

/**
 * The game view's line for its achievements ([GameAchievementsState.line]): asking, its progress, or why there is
 * none; null before any press.
 */
@Composable
private fun achievementsLine(line: AchievementsLine?): String? = when (line) {
    null -> null
    is AchievementsLine.Progress -> stringResource(R.string.ra_game_progress, line.achieved, line.total)
    is AchievementsLine.Text -> stringResource(line.text)
}

/**
 * The game view's line for a scrape ([GameScrapeState.line]): under way, what it saved, or why it could not; or that
 * a lookup found the game while another window owned input, so no chooser was put over it and nothing was fetched
 * (260 C3). Null before any press.
 */
@Composable
private fun scrapeLine(line: ScrapeLine?): String? = when (line) {
    null -> null
    is ScrapeLine.Reading -> stringResource(R.string.scrape_reading, line.percent)
    is ScrapeLine.Working -> stringResource(line.text)
    ScrapeLine.SetAside -> stringResource(R.string.library260_scrape_set_aside)
    is ScrapeLine.Result -> scrapeResultLine(line.outcome)
}

/** What a finished lookup or fetch came to, in words. */
@Composable
private fun scrapeResultLine(outcome: ScrapeOutcome): String = when {
    outcome is ScrapeOutcome.Saved -> savedScrapeLine(outcome)
    outcome == ScrapeOutcome.NoSystem -> stringResource(R.string.scrape_no_system)
    outcome == ScrapeOutcome.NoFile -> stringResource(R.string.scrape_no_file)
    outcome is ScrapeOutcome.BackgroundBusy -> stringResource(R.string.background277_busy)
    else -> when ((outcome as ScrapeOutcome.Failed).result) {
        ScraperResult.NotFound -> stringResource(R.string.scrape_not_found)
        ScraperResult.WrongLogin -> stringResource(R.string.scraper_wrong_login)
        is ScraperResult.Refused -> stringResource(R.string.scraper_refused, (outcome.result as ScraperResult.Refused).message)
        is ScraperResult.Paused -> pausedLine(outcome.result as ScraperResult.Paused)
        ScraperResult.NotInThisBuild -> stringResource(R.string.scraper_free_art_instead)
        else -> stringResource(R.string.scraper_unreachable)
    }
}

/** Media/details feedback uses acknowledged publication; local write refusal has its own truthful message. */
@Composable
private fun savedScrapeLine(outcome: ScrapeOutcome.Saved): String = when {
    outcome.failures > 0 -> stringResource(if (outcome.files > 0 || outcome.details)
        R.string.scrape_save_partial else R.string.scrape_save_failed)
    outcome.files > 0 -> pluralStringResource(if (outcome.details) R.plurals.scrape_saved else R.plurals.scrape_saved_files,
        outcome.files, outcome.files)
    outcome.details -> stringResource(R.string.scrape_saved_details)
    else -> stringResource(R.string.scrape_saved_nothing)
}

/**
 * The scrape chooser: only what ScreenScraper has for this game, each with its size when given, ticked as the user last
 * chose (remembered on the device); Get fetches the ticked ones. A, touch or Enter toggles a row; B or Cancel closes it.
 */
@Composable
private fun ScrapeChooser(theme: Theme, game: ScrapedGame, file: String?, onGet: (ScrapeChoice.Choice) -> Unit, onCancel: () -> Unit) =
    ScrapeChooser(theme, game.title ?: "", SCRAPE_ORDER.filter { it in game.media }, game.media.mapValues { it.value.size },
        hasDetails = game.description != null || game.year != null || game.publisher != null, file = file ?: "", onGet, onCancel)

/**
 * The same chooser for many games at once (approved design 2026-09-28): every kind, without sizes, since each game has its
 * own; [file] null names the physical kind "Cartridge or disc".
 */
@Composable
internal fun ScrapeChooser(theme: Theme, subtitle: String, offered: List<MediaKind>, sizes: Map<MediaKind, Long?>, hasDetails: Boolean,
    file: String?, onGet: (ScrapeChoice.Choice) -> Unit, onCancel: () -> Unit,
    inputOwner:Any? = null, allowed:()->Boolean = {true}, inDialog: Boolean = true) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { ScrapeChoice(context.applicationContext) }
    val start = remember { store.read() }
    // Videos and manuals are always offered, unticked until the person ticks them (Doug, October 29: "they may not want
    // the Videos and Manuals because they take up a lot of space"; INV-649). Ticking one is the explicit request.
    val shown = offered
    val extras = com.goldenageretro.launcher.scrape.MediaExtras.KINDS
    // Each kind's typical size here, for many games at once, where ScreenScraper gives no sizes (INV-650).
    val typical by androidx.compose.runtime.produceState(emptyMap<MediaKind, Long>(), sizes) {
        if (sizes.isEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.goldenageretro.launcher.storage.StorageCare.kindAverages(java.io.File(context.filesDir, "scraped"))
        }
    }
    val windowWidth = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp()
    }
    val across = if (windowWidth >= WIDE_CHOOSER_DP.dp) 3 else 2
    var kinds by remember { mutableStateOf(start.kinds) }
    var details by remember { mutableStateOf(start.details) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun keep() { store.save(ScrapeChoice.Choice(kinds, details)) }
    // Wide enough that each kind's name shows whole, two across (the platform's default width cut "Cartridge" short on the Odin).
    // The card, drawn in its dialog; [inDialog] false draws it in place, for a test that sets its space (INV-656).
    val card: @Composable () -> Unit = {
        val chooserHost=androidx.compose.ui.platform.LocalView.current
        val chooserOccurrence=remember(inputOwner,kinds,details) { Any() }
        // The choices scroll and Get and Cancel stay below them, always on screen (INV-656: on the Thor's lower screen
        // the Video and Manual row pushed both buttons past the edge).
        Column(Modifier.fillMaxWidth(CHOOSER_WIDTH).background(theme.ink(ColorRole.SURFACE), RoundedCornerShape(16.dp))
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), RoundedCornerShape(16.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Copy(stringResource(R.string.scrape_choose_title), theme, color = ColorRole.ACCENT, weight = 700, maxLines = 1)
            Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
            if (shown.any { it in extras }) Copy(stringResource(R.string.scrape_choose_extras_hint), theme, MetricRole.CAPTION,
                ColorRole.MUTED, maxLines = 2)
            // Plain checkboxes, three across where there is room and two otherwise, so every kind fits without scrolling
            // (Doug 2026-09-28: "just checkboxs is fins so we dont need to scroll"); only the focused one is outlined.
            shown.chunked(across).forEachIndexed { row, pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEachIndexed { column, kind ->
                        val on = kind in kinds
                        val size = sizes[kind]?.let(::megabytes)
                            ?: typical[kind]?.let { stringResource(R.string.scrape_choose_each, megabytes(it)) }
                        CheckItem(theme, on, tabLabel(kind, file), size,
                            Modifier.weight(1f).then(if (row == 0 && column == 0) Modifier.focusRequester(first) else Modifier)) {
                            // Ticking a video or manual is the request that lets them download (INV-649).
                            if (!on && kind in extras) com.goldenageretro.launcher.scrape.MediaExtras.set(context, true)
                            kinds = if (on) kinds - kind else kinds + kind; keep()
                        }
                    }
                    repeat(across - pair.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (hasDetails) CheckItem(theme, details, stringResource(R.string.scrape_choose_details), null, Modifier.fillMaxWidth()) {
                details = !details; keep()
            }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val any = kinds.any { it in offered } || details
                if(inputOwner==null) {
                    Action(stringResource(R.string.scrape_get), theme, primary = true) {
                        if (any) onGet(ScrapeChoice.Choice(kinds.filter { it in offered }.toSet(), details))
                    }
                    Action(stringResource(R.string.scrape_cancel), theme) { onCancel() }
                } else {
                    OwnedAction(stringResource(R.string.scrape_get),theme,chooserOccurrence,primary=true) {
                        if(it===chooserOccurrence && any && chooserHost.hasWindowFocus() && allowed())
                            onGet(ScrapeChoice.Choice(kinds.filter { it in offered }.toSet(),details))
                    }
                    OwnedAction(stringResource(R.string.scrape_cancel),theme,chooserOccurrence) {
                        if(it===chooserOccurrence && chooserHost.hasWindowFocus())onCancel()
                    }
                }
                if (!any) Copy(stringResource(R.string.scrape_choose_none), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
            }
        }
    }
    if (inDialog) CompanionDialog(onDismissRequest = onCancel) { card() } else card()
}

/** One chooser checkbox: the box, its label and the size; A, touch or Enter toggles it; the focus ring shows only on focus. */
@Composable
private fun CheckItem(theme: Theme, on: Boolean, label: String, size: String?, modifier: Modifier, onToggle: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Row(modifier.heightIn(min = theme.metric(MetricRole.ACTION).dp)
        .border(theme.metric(MetricRole.OUTLINE).dp, if (focused) theme.ink(ColorRole.FOCUS) else androidx.compose.ui.graphics.Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(role = Role.Checkbox, onClick = onToggle)
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(if (on) "☑" else "☐", theme, color = ColorRole.ACCENT, maxLines = 1)
        // The size sits under the name, so the name keeps the row's width (Doug 2026-09-28: "put the size under each").
        Column(Modifier.weight(1f)) {
            Copy(label, theme, maxLines = 1)
            size?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1) }
        }
    }
}

/** A size in megabytes to one decimal place, as the chooser shows it (1.9 MB). */
private fun megabytes(bytes: Long): String = String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / 1_048_576.0)

/**
 * The shown picture's source and its alternatives (baseline 1058): "From libretro" and a "Use ScreenScraper's" button per
 * copy kept beside it. Shown only for a downloaded picture; the person's own pictures are theirs and have no source line.
 */
@Composable
private fun ArtSourceRow(theme: Theme, gameId: String, kind: MediaKind, shown: android.net.Uri?, media: Any?, occurrence: Any,
    admitted: (Any) -> Boolean, chooseAlternative: Boolean = true, onChosen: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val store = remember { com.goldenageretro.launcher.scrape.ScrapedMedia(context) }
    var revision by remember { mutableStateOf(0) }
    val downloaded = shown?.path?.startsWith(java.io.File(context.filesDir, "scraped").path) == true
    // Read again whenever the shown file changes (a scrape or a choice replaces it under the same name; Thor, October 29).
    val stamp = remember(shown, media, revision) { shown?.path?.let { java.io.File(it).lastModified() } ?: 0L }
    val state by androidx.compose.runtime.produceState<Pair<com.goldenageretro.launcher.scrape.ArtSource?, List<com.goldenageretro.launcher.scrape.ArtSource>>?>(
        null, gameId, kind, revision, downloaded, stamp, media) {
        value = if (!downloaded) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.sources(gameId, kind) }
    }
    val (from, others) = state ?: return
    if (from == null && others.isEmpty()) return
    var failed by remember(gameId, kind) { mutableStateOf(false) }
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        from?.let { Copy(stringResource(R.string.art_source_from, sourceName(it)), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1) }
        if (chooseAlternative) others.forEach { other ->
            ViewTab(theme, stringResource(R.string.art_source_use, sourceName(other)), false, occurrence) {
                if (admitted(it)) scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.choose(gameId, kind, other) }
                    failed = !ok
                    if (ok) { com.goldenageretro.launcher.art.GameArt.shared(context).changed(gameId); revision++; onChosen() }
                }
            }
        }
        if (failed) Copy(stringResource(R.string.art_source_failed), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 2)
    }
}

@Composable
private fun sourceName(source: com.goldenageretro.launcher.scrape.ArtSource): String = stringResource(when (source) {
    com.goldenageretro.launcher.scrape.ArtSource.SCREENSCRAPER -> R.string.art_source_screenscraper
    com.goldenageretro.launcher.scrape.ArtSource.LIBRETRO -> R.string.art_source_libretro
    com.goldenageretro.launcher.scrape.ArtSource.EARLIER -> R.string.art_source_earlier
    com.goldenageretro.launcher.scrape.ArtSource.STEAMGRIDDB -> R.string.sgdb1086_source
    com.goldenageretro.launcher.scrape.ArtSource.THEGAMESDB -> R.string.tgdb1086_source
    com.goldenageretro.launcher.scrape.ArtSource.IGDB -> R.string.igdb1087_source
    com.goldenageretro.launcher.scrape.ArtSource.STEAM -> R.string.steamart1145_source
})

/** How often a rebuilt view checks that its window is in front before putting the chooser back. */
private const val RESTORE_POLL_MS = 50L

/** The chooser's share of the screen's width. */
private const val CHOOSER_WIDTH = 0.72f
/** From this width the chooser shows its kinds three across, so videos and manuals fit without scrolling. */
private const val WIDE_CHOOSER_DP = 640
/** Files smaller than this are read for their fingerprints in well under a second on the Odin: no percentage is shown. */
private const val SHOW_READING_BYTES = 32L * 1024 * 1024

/**
 * One armed X press on the game view (260 C3): its device, source and down time, the entry owner and exact entry
 * callback it went down on, and the press epoch.
 */
private class PlayWithArm(val device: Int, val source: Int, val downTime: Long, val owner: Any?, val entry: () -> Unit,
    val epoch: Int)

/**
 * The game view's one stable input owner (260 C3), remembered once and never keyed, so every retirement reaches the arm
 * actually current: the armed X press, the press epoch a stop advances, the current scrape operation, the view's dialog
 * window, and its explicit-input turn. Main thread only; memory only.
 */
private class GameViewInput {
    var arm: PlayWithArm? = null
    var epoch = 0
        private set
    var scrape: Any? = null
    var view: View? = null
    val turn = InputTurn()
    private var owner: Any? = null

    /** A stop or disposal: no press that went down before it can act after it. */
    fun stop() { epoch++; arm = null }

    /** A new entry owner retires the arm made under the old one. */
    fun owner(now: Any?) { if (owner !== now) { owner = now; arm = null } }
}

/** The chooser's order: pictures first, then the video and the manual, which are larger. */
internal val SCRAPE_ORDER = listOf(MediaKind.BOX, MediaKind.BOX3D, MediaKind.PHYSICAL, MediaKind.SCREENSHOT, MediaKind.FANART, MediaKind.LOGO,
    MediaKind.VIDEO, MediaKind.MANUAL)

/** A kind's name where no game file is in view (the chooser and progress for many games). */
@Composable
internal fun kindName(kind: MediaKind): String = tabLabel(kind, null)

@Composable
private fun tabLabel(kind: MediaKind, file: String?): String = stringResource(when (kind) {
    MediaKind.PICTURE -> R.string.view_tab_picture
    MediaKind.BOX -> R.string.view_tab_box
    MediaKind.BOX3D -> R.string.view_tab_box3d_283
    MediaKind.PHYSICAL -> if (file == null) R.string.scrape_physical_any else if (GameFormat.isDisc(file)) R.string.view_tab_disc else R.string.view_tab_cartridge
    MediaKind.SCREENSHOT -> R.string.view_tab_screenshot
    MediaKind.FANART -> R.string.view_tab_fanart
    MediaKind.LOGO -> R.string.view_tab_logo
    MediaKind.VIDEO -> R.string.view_tab_video
    MediaKind.MANUAL -> R.string.view_tab_manual
})

/** Whether a game file is a disc image, so its physical media tab says Disc rather than Cartridge. */
internal object GameFormat {
    private val DISC = setOf("iso", "cso", "chd", "cue", "gdi", "cdi", "pbp", "rvz", "gcz", "wbfs", "ciso", "m3u", "ecm", "mds", "wia", "nrg")

    fun isDisc(file: String?): Boolean = file?.substringAfterLast('.', "")?.lowercase() in DISC
}

/**
 * A tab or small page control. Its press is owned by [occurrence] (260 C4: the game view's or the manual reader's), so a
 * press that began on a replaced view never acts on the new one; [onClick] receives that occurrence to check.
 */
@Composable
private fun ViewTab(theme: Theme, label: String, on: Boolean, occurrence: Any, solid: Boolean = false, onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val shape = RoundedCornerShape(8.dp)
    // [solid]: drawn over a picture, it takes the theme's surface so its name reads over any art (INV-814).
    Box(Modifier.background(if (solid) theme.ink(ColorRole.SURFACE).copy(alpha = SOLID_CHIP)
        else theme.ink(ColorRole.TEXT).copy(alpha = 0.06f), shape)
        .then(if (solid) Modifier.testTag(SOLID_CHIP_TAG) else Modifier)
        .border(if (on || focused) theme.metric(MetricRole.OUTLINE).dp else 1.dp,
            if (on || focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Tab)
        .padding(horizontal = 12.dp, vertical = 5.dp)) {
        Copy(label, theme, MetricRole.CAPTION, if (on || focused) ColorRole.FOCUS else if (solid) ColorRole.TEXT else ColorRole.MUTED,
            weight = if (on) 600 else null, maxLines = 1)
    }
}

/**
 * The view's primary Play action keeps its approved default and resolves explicit element edits; it takes focus on open. Its press is
 * owned by the view's [occurrence] (260 C4).
 */
@Composable
private fun PlayButton(theme: Theme, modifier: Modifier, occurrence: Any, onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val style = theme.element(ThemeElement.PRIMARY_BUTTON)
    val original = stringResource(R.string.view_play)
    val words = theme.label(ThemeLabel.PLAY)
    val shape = if (style.round != null) elementShape(theme, style.round) else RoundedCornerShape(11.dp)
    val fill = style.fill?.let { Color(it) } ?: Color.Transparent
    val edge = if (focused) theme.ink(ColorRole.FOCUS) else style.border?.let { Color(it) } ?: Color.Transparent
    Box(modifier.height(style.height?.dp ?: theme.metric(MetricRole.ACTION).dp).background(fill, shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Button)
        .then(if (words != null) Modifier.semantics { contentDescription = original } else Modifier),
        contentAlignment = Alignment.Center) {
        Copy(if (words == null) original else stringResource(R.string.theme_details_play_label, words),
            theme, ink = style.content ?: theme.color(ColorRole.BACKGROUND),
            weight = 700, maxLines = 1)
    }
}

/**
 * [content], scrolled into view each time [key] appears or changes (INV-567): a notice an action has just caused, such
 * as a refusal, is shown where it is read, not below the controls' scrolling edge (October 15, 2026: with the actions
 * held below, "no browser" appeared under the official page's button, out of view).
 */
@Composable
private fun InView(key: Any, content: @Composable () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(key) { requester.bringIntoView() }
    Box(Modifier.bringIntoViewRequester(requester)) { content() }
}

/** Favorite or Close, a mark over its name; its press is owned by the view's [occurrence] (260 C4). */
@Composable
private fun ViewButton(theme: Theme, mark: String, label: String, occurrence: Any,
    description: String = label, onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val shape = RoundedCornerShape(11.dp)
    Column(Modifier.width(detailsActionWidth1198()).heightIn(min = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(ColorRole.TEXT).copy(alpha = 0.07f), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp / 2, theme.ink(if (focused) ColorRole.FOCUS else ColorRole.MUTED).copy(alpha = if (focused) 1f else 0.3f), shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Button)
        .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Copy(mark, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
        Copy(label, theme, MetricRole.CAPTION, if (focused) ColorRole.FOCUS else ColorRole.TEXT, maxLines = 1, scale = 0.85f)
    }
}

@Composable
private fun BigPicture(theme: Theme, art: GameArt, uri: android.net.Uri, modifier: Modifier = Modifier, revision: Int = 0,
    turns: Boolean = false) {
    val context = LocalContext.current
    val turning = turns && com.goldenageretro.launcher.appearance.MotionSound.moving(
        com.goldenageretro.launcher.appearance.MotionSound.rememberOn(
            com.goldenageretro.launcher.appearance.MotionSound.Choice.COVER_SPIN), remember(context) { reduceMotion(context) })
    val angle = if (turning) rememberInfiniteTransition(label = "disc-turn").animateFloat(0f, 360f,
        infiniteRepeatable(tween(com.goldenageretro.launcher.appearance.MotionSound.TURN_MS, easing = LinearEasing)),
        label = "disc-turn-angle").value else 0f
    var width by remember { mutableIntStateOf(0) }
    // A choice of source swaps the file under the same name, so its size and time are part of the key (INV-655).
    val file = uri.path?.let { java.io.File(it) }
    val stamp = Triple(revision, file?.length(), file?.lastModified())
    var failed by remember(uri, width, stamp) { mutableStateOf(false) }
    val picture by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, uri, width, stamp) {
        if (width > 0) { value = art.picture(uri, width); failed = value == null }
    }
    Box(modifier.fillMaxSize().onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = angle }) }
            ?: if (width > 0) Copy(stringResource(if (failed) R.string.view401_picture_unreadable else R.string.view_loading),
                theme, MetricRole.CAPTION, ColorRole.MUTED) else Unit
    }
}

/** Library401: one same-display modal; Back restores the exact game/tab, never dispatching or closing Library. */
@Composable
private fun FullScreenMedia(
    theme: Theme,
    art: GameArt,
    uri: android.net.Uri,
    title: String,
    kind: MediaKind,
    tabs: List<MediaKind>,
    gameFileName: String?,
    revision: Int,
    viewOccurrence: Any,
    onStep: (Int) -> Unit,
    onBackToGame: () -> Unit,
) {
    val occurrence = remember(viewOccurrence) { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var host by remember { mutableStateOf<View?>(null) }
    val focus = remember { FocusRequester() }
    fun admitted(pressed: Any) = pressed === occurrence && host?.hasWindowFocus() == true && liveStarted(lifecycle)
    val canStep = tabs.size > 1
    val currentIndex = tabs.indexOf(kind).takeIf { it >= 0 } ?: 0
    val kindLabel = tabLabel(kind, gameFileName)
    val heading = if (canStep) {
        stringResource(R.string.view401_asset_heading, title, kindLabel, currentIndex + 1, tabs.size)
    } else {
        title
    }
    val prevLabel = stringResource(R.string.view401_prev_asset)
    val nextLabel = stringResource(R.string.view401_next_asset)
    CompanionDialog(onDismissRequest = { if (admitted(occurrence)) onBackToGame() }) {
        val view = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(view) { host = view; onDispose { if (host === view) host = null } }
        LaunchedEffect(occurrence, view, window.isWindowFocused) {
            if (window.isWindowFocused) runCatching { focus.requestFocus() }
        }
        Column(
            Modifier.fillMaxSize()
                .testTag("media401-fullscreen")
                .background(theme.ink(ColorRole.BACKGROUND))
                .onPreviewKeyEvent {
                    if (!canStep || !admitted(occurrence)) return@onPreviewKeyEvent false
                    val delta = when (it.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) onStep(delta)
                    true
                }
                .focusRequester(focus)
                .focusable()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ViewTab(theme, stringResource(R.string.view_back_to_game), false, occurrence) {
                    if (admitted(it)) onBackToGame()
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Copy(heading, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (kind == MediaKind.VIDEO) {
                    androidx.compose.runtime.key(uri) {
                        VideoPreview(theme, uri, occurrence, ::admitted)
                    }
                } else {
                    BigPicture(
                        theme,
                        art,
                        uri,
                        revision = revision,
                        turns = kind == MediaKind.PHYSICAL && GameFormat.isDisc(gameFileName ?: ""),
                    )
                }
                if (canStep) {
                    FullScreenStepArrow(
                        theme = theme,
                        symbol = "◀",
                        label = prevLabel,
                        tag = "media401-prev",
                        occurrence = occurrence,
                        modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 6.dp),
                    ) { if (admitted(it)) onStep(-1) }
                    FullScreenStepArrow(
                        theme = theme,
                        symbol = "▶",
                        label = nextLabel,
                        tag = "media401-next",
                        occurrence = occurrence,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(horizontal = 6.dp),
                    ) { if (admitted(it)) onStep(1) }
                }
            }
        }
    }
}

/** Touch arrow overlay for stepping through a game's assets in full screen (controller uses D-pad/L1/R1). */
@Composable
private fun FullScreenStepArrow(
    theme: Theme,
    symbol: String,
    label: String,
    tag: String,
    occurrence: Any,
    modifier: Modifier = Modifier,
    onClick: (Any) -> Unit,
) {
    val border = theme.ink(ColorRole.ACCENT).copy(alpha = 0.72f)
    val fill = theme.ink(ColorRole.SURFACE).copy(alpha = 0.86f)
    Box(
        modifier = modifier
            .testTag(tag)
            .size(width = 48.dp, height = 64.dp)
            .background(fill, RoundedCornerShape(12.dp))
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { onClick(occurrence) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Copy(symbol, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1)
    }
}

/**
 * A scraper's video, playing on a loop while its tab is shown (IMP-09.12), with its sound (Doug 2026-09-28: "Where is the
 * audio on the video?") and a Sound on/off that the device remembers. Drawn inside the view through a TextureView: a
 * VideoView's SurfaceView cut a hole through the full-screen game view and the library showed through it (found on the
 * Odin 2026-09-28; INV-206). The user's file is only read; Android's own player, so no new library. Sound on/off is
 * owned by the view's [occurrence] and acts only when [admitted] (260 C4).
 */
@Composable
private fun VideoPreview(theme: Theme, uri: android.net.Uri, occurrence: Any, admitted: (Any) -> Boolean,
    onExpand: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var sound by remember { mutableStateOf(VideoSound.on(context)) }
    var aspect by remember(uri) { mutableStateOf<Float?>(null) }
    val player = remember(uri) { android.media.MediaPlayer() }
    // The preview's sound asks for focus while it plays and gives it back at once (IMP-16.06).
    val focus = remember(player) { com.goldenageretro.launcher.transfer.LauncherAudioFocus(context) { runCatching { if (player.isPlaying) player.pause() } } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    var prepared by remember(player) { mutableStateOf(false) }
    var started by remember(lifecycle) { mutableStateOf(liveStarted(lifecycle)) }
    var failed by remember(player) { mutableStateOf(false) }
    val liveSound by rememberUpdatedState(sound)
    val liveAdmission by rememberUpdatedState(admitted)
    val expand = rememberOwnedPress(occurrence) { if (admitted(it)) onExpand?.invoke() }
    val expandLabel = stringResource(R.string.view401_full_screen)
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            started = liveStarted(lifecycle)
            // Prepared is not Paused: Android rejects pause() before the first start (physical Thor401).
            if (!started && prepared) runCatching { if (player.isPlaying) player.pause() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, prepared, started, window.isWindowFocused) {
        if (prepared) runCatching {
            if (started && window.isWindowFocused && liveAdmission(occurrence)) { if (liveSound) focus.take(); player.start() }
            else { if (player.isPlaying) player.pause(); focus.release() }
        }
    }
    DisposableEffect(player) { onDispose { focus.release(); player.release() } }
    LaunchedEffect(sound) {
        runCatching { player.setVolume(if (sound) 1f else 0f, if (sound) 1f else 0f) }
        if (!sound) focus.release() else if (runCatching { player.isPlaying }.getOrDefault(false)) focus.take()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.ui.viewinterop.AndroidView(factory = { viewContext ->
            android.view.TextureView(viewContext).apply {
                surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
                        try {
                            player.setSurface(android.view.Surface(texture))
                            player.setDataSource(viewContext, uri)
                            player.isLooping = true
                            player.setOnPreparedListener { ready ->
                                if (ready.videoHeight > 0) aspect = ready.videoWidth.toFloat() / ready.videoHeight
                                ready.setVolume(if (liveSound) 1f else 0f, if (liveSound) 1f else 0f)
                                prepared = true
                                if (started && window.isWindowFocused && liveAdmission(occurrence)) {
                                    if (liveSound) focus.take()
                                    ready.start()
                                }
                            }
                            // An unreadable file is explained without closing the game or falling back to another title.
                            player.setOnErrorListener { _, _, _ -> failed = true; prepared = false; true }
                            player.prepareAsync()
                        } catch (_: Exception) { failed = true }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean { runCatching { player.stop() }; return true }
                    override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) = Unit
                }
            }
        }, modifier = (aspect?.let { Modifier.fillMaxSize().wrapContentSize().aspectRatio(it) } ?: Modifier.fillMaxSize())
            .then(if (onExpand != null) Modifier.testTag("media403-video-surface").ownedPress(expand, Role.Button)
                .semantics { contentDescription = expandLabel } else Modifier))
        if (failed) Copy(stringResource(R.string.view401_video_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            OwnedAction(stringResource(if (sound) R.string.video_sound_on else R.string.video_sound_off), theme, occurrence,
                compact = true) {
                if (admitted(it)) { sound = !sound; VideoSound.set(context, sound) }
            }
        }
    }
}

/** The video tab's Sound on/off, kept on the device; on unless the user turns it off. */
internal object VideoSound {
    private const val FILE = "video-sound-off"
    fun on(context: android.content.Context): Boolean = !java.io.File(context.filesDir, FILE).exists()
    fun set(context: android.content.Context, on: Boolean) {
        val file = java.io.File(context.filesDir, FILE)
        try { if (on) file.delete() else file.createNewFile() } catch (_: java.io.IOException) { /* stays as it was; the button shows it */ }
    }
}

/**
 * The manual, a page at a time; the page buttons work by touch and D-pad; Read opens it full screen at this page. Every
 * control is owned by the view's [occurrence] and acts only when [admitted] (260 C4).
 */
@Composable
private fun ManualPages(theme: Theme, art: GameArt, uri: android.net.Uri, occurrence: Any, admitted: (Any) -> Boolean,
    onRead: (Int) -> Unit) {
    // The page asked for, and whether it could be read, one per manual (INV-869).
    val pages = remember(uri) { ManualPageCursor() }
    val index by pages::index
    val failed by pages::failed
    val picture = rememberOwnedPress(occurrence) { if (admitted(it)) onRead(index) }
    var width by remember { mutableIntStateOf(0) }
    val page by produceState<ManualPage?>(null, uri, index, width) {
        if (width > 0) { val read = art.manualPage(uri, index, width); pages.read(read != null); value = read ?: value }
    }
    Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
            when {
                failed -> Copy(stringResource(R.string.view_manual_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                page != null -> Image(page!!.image, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().ownedPress(picture, Role.Button))
            }
        }
        page?.let { p ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_page_back), false, occurrence) {
                    if (admitted(it)) pages.back(p.index)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ViewTab(theme, stringResource(R.string.view_read, p.index + 1, p.count), false, occurrence) {
                        if (admitted(it)) onRead(p.index)
                    }
                }
                ViewTab(theme, stringResource(R.string.view_page_next), false, occurrence) {
                    if (admitted(it)) pages.next(p.index, p.count)
                }
            }
        }
    }
}

/**
 * The manual full screen, readable: each page drawn at the screen's width and scrolled when taller than the screen (Doug,
 * 2026-09-27: "open up full so it is readable but we have a return to card and return to game list options"). Back to game
 * returns to the game view; Back to games closes both. L1/R1 or the D-pad's left and right turn pages; B is Back to game.
 */
@Composable
private fun ManualReader(
    theme: Theme,
    art: GameArt,
    uri: android.net.Uri,
    title: String,
    start: Int,
    hasOtherAssets: Boolean = false,
    onPrevAsset: (() -> Unit)? = null,
    onNextAsset: (() -> Unit)? = null,
    onBackToGame: () -> Unit,
    onBackToList: () -> Unit,
) {
    // The page asked for, from the one the view was on, and whether it could be read (INV-869).
    val pages = remember(uri) { ManualPageCursor(start) }
    val index by pages::index
    val failed by pages::failed
    var width by remember { mutableIntStateOf(0) }
    val page by produceState<ManualPage?>(null, uri, index, width) {
        if (width > 0) { val read = art.manualPage(uri, index, width); pages.read(read != null); value = read ?: value }
    }
    // Pinch to zoom and drag to move (Doug, 2026-09-27); a double tap zooms in or back out; each page starts as the
    // whole page. Its zoom and position, one per page, with their rules (INV-869); the screen's measured size stays
    // here.
    val pageZoom = remember(index) { ManualZoom() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    fun size() = page?.let { PageSize(it.image.width, it.image.height) }
    LaunchedEffect(page, box) { pageZoom.fit(box, size()) }
    // Zoom by a step about the screen's centre: the buttons and L2/R2 (Doug: "a zoom in / zoom out").
    fun zoomBy(factor: Float) = pageZoom.zoomBy(factor, box, size())
    // The reader itself takes focus when it opens, so the controller's keys reach it before any button is chosen.
    val reader = remember { FocusRequester() }
    fun turn(by: Int) = pages.turn(by, page?.count)
    val prevAssetLabel = stringResource(R.string.view401_prev_asset)
    val nextAssetLabel = stringResource(R.string.view401_next_asset)
    // The reader owns its own window and controls (260 C4): one occurrence per opening, and its own window in front with
    // the page started, never the game view's window it covers.
    val occurrence = remember { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var host by remember { mutableStateOf<View?>(null) }
    fun admitted(pressed: Any): Boolean = pressed === occurrence && host?.hasWindowFocus() == true && liveStarted(lifecycle)
    CompanionDialog(onDismissRequest = { if (admitted(occurrence)) onBackToGame() },
        dismissOnClickOutside = true) {
        val view = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(view) {
            host = view
            onDispose { if (host === view) host = null }
        }
        LaunchedEffect(occurrence, view, window.isWindowFocused) {
            if (window.isWindowFocused) runCatching { reader.requestFocus() }
        }
        Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND))
            .onPreviewKeyEvent {
                val down = it.type == KeyEventType.KeyDown
                when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L2 -> {
                        if (down) zoomBy(1f / ManualZoom.STEP); return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_BUTTON_R2 -> { if (down) zoomBy(ManualZoom.STEP); return@onPreviewKeyEvent true }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        // When zoomed out, allow DPAD_UP to reach the top bar (Back / Prev / Next asset buttons).
                        if (pageZoom.zoom <= 1.001f) return@onPreviewKeyEvent false
                        if (down) pageZoom.scroll(up = true, box, size()); return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (pageZoom.zoom <= 1.001f) return@onPreviewKeyEvent false
                        if (down) pageZoom.scroll(up = false, box, size()); return@onPreviewKeyEvent true
                    }
                }
                val by = when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) turn(by)
                true
            }
            .focusRequester(reader).focusable()
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_back_to_game), false, occurrence) { if (admitted(it)) onBackToGame() }
                if (hasOtherAssets && onPrevAsset != null) {
                    Box(Modifier.testTag("media401-manual-prev").semantics { contentDescription = prevAssetLabel }) {
                        ViewTab(theme, "◀", false, occurrence) { if (admitted(it)) onPrevAsset() }
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Copy(page?.let { stringResource(R.string.view_manual_page, title, it.index + 1, it.count) } ?: title, theme,
                        MetricRole.CAPTION, ColorRole.ACCENT, weight = 600, maxLines = 1)
                }
                if (hasOtherAssets && onNextAsset != null) {
                    Box(Modifier.testTag("media401-manual-next").semantics { contentDescription = nextAssetLabel }) {
                        ViewTab(theme, "▶", false, occurrence) { if (admitted(it)) onNextAsset() }
                    }
                }
                ViewTab(theme, stringResource(R.string.view_back_to_list), false, occurrence) { if (admitted(it)) onBackToList() }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { width = it.width; box = it }
                .pointerInput(index) {
                    // Zoom about the fingers: the point under them stays under them.
                    detectTransformGestures { centroid, pan, gesture, _ ->
                        pageZoom.pinch(centroid, pan, gesture, box, size())
                    }
                }
                .pointerInput(index) {
                    // A double tap zooms in to read, or back out to the whole page.
                    detectTapGestures(onDoubleTap = { tap -> pageZoom.doubleTap(tap, box, size()) })
                }, contentAlignment = Alignment.TopStart) {
                when {
                    failed -> Copy(stringResource(R.string.view_manual_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                    page != null -> Image(page!!.image, contentDescription = null, contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = pageZoom.zoom; scaleY = pageZoom.zoom
                                alpha = if (pageZoom.zoom == 0f) 0f else 1f
                                translationX = pageZoom.offset.x; translationY = pageZoom.offset.y
                            })
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_page_back), false, occurrence) { if (admitted(it)) turn(-1) }
                ViewTab(theme, stringResource(R.string.view_zoom_out), false, occurrence) {
                    if (admitted(it)) zoomBy(1f / ManualZoom.STEP)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Copy(stringResource(R.string.view_reader_keys), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = HINT)
                }
                ViewTab(theme, stringResource(R.string.view_zoom_in), false, occurrence) {
                    if (admitted(it)) zoomBy(ManualZoom.STEP)
                }
                ViewTab(theme, stringResource(R.string.view_page_next), false, occurrence) { if (admitted(it)) turn(1) }
            }
        }
    }
}

/** The tabs in the approved order; only the kinds the user has appear. */
private val TAB_ORDER = listOf(MediaKind.PICTURE, MediaKind.BOX, MediaKind.BOX3D, MediaKind.PHYSICAL, MediaKind.SCREENSHOT, MediaKind.FANART,
    MediaKind.LOGO, MediaKind.VIDEO, MediaKind.MANUAL)

/** The card's picture width used for the view's details lookup; the view's own pictures are decoded at their box's width. */
private const val CARD_WIDTH = 480

/** The view's panel over the dimmed list: nearly opaque, as the approved render shows it. */
private const val VIEW_GLASS = 0.96f
/** The view's title: 22 sp at the default theme's 26 sp heading. */
private const val VIEW_TITLE = 22f / 26f
private const val HINT = 11f / 15f
private const val DESCRIPTION_LINES = 8
/** The space between Play, Favorite and Close. */


private val ACTION_GRID_GAP = 8.dp
/** The picture's share of the view's width against the details' 1 (baseline 1133; it was 1.05 beside two button rows). */
private const val ART_SHARE = 1.4f
/** The fade at the foot of the view's controls while more of them are below (INV-817). */
private val MORE_BELOW_FADE = 28.dp
internal const val MORE_BELOW_TAG = "view1133-more-below"
/** The Full screen chip over a picture: the theme's surface, nearly opaque (INV-814). */
internal const val SOLID_CHIP = 0.92f
internal const val SOLID_CHIP_TAG = "view1133-solid-chip"
internal const val GAME_HEADING = "view1133-heading"
internal const val GAME_DROPDOWNS = "view1133-dropdowns"
/** How long a More choice waits for the view to own input again after the list closes. */
private const val MORE_WAIT_MS = 2_000L

/** One of the view's More choices: its name and owned press (260 C4). */
private class GridAction(val label: String, val icon: String = "•", val onPress: (Any) -> Unit)

/**
 * The game view's Pictures dropdown (baseline 1133): the current kind's name and a mark; pressed, its list opens just
 * under it, over the buttons and never over the picture, and a choice changes the picture at once (INV-205). The list
 * takes the controller until it closes, with the current kind focused first; Back or a touch outside closes it unchanged.
 * Its rows are owned by the list's own opening (260 C4), so a press that began before it opened never chooses.
 */
@Composable
private fun PicturesDropdown(theme: Theme, labels: List<String>, selected: Int, occurrence: Any, modifier: Modifier,
    admitted: (Any) -> Boolean, onOpen: (Boolean) -> Unit, onPick: (Int) -> Unit) {
    var opening by remember { mutableStateOf<Any?>(null) }
    var width by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }
    val current = remember { FocusRequester() }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val windowHeight = androidx.compose.ui.platform.LocalView.current.rootView.height
    fun close() { opening = null; onOpen(false) }
    // Always under its button, never moved up over it: the list takes the room left below and scrolls in it.
    val below = remember {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize) =
                androidx.compose.ui.unit.IntOffset(anchorBounds.left, anchorBounds.bottom)
        }
    }
    Box(modifier.onSizeChanged { width = it.width }
        .onGloballyPositioned { bottom = it.boundsInWindow().bottom.toInt() }.testTag(PICTURES_DROPDOWN)) {
        OwnedAction(stringResource(R.string.look872_dropdown, labels.getOrElse(selected) { labels.first() }), theme, occurrence,
            Modifier.fillMaxWidth(), compact = true, fill = true,
            description = stringResource(R.string.view1133_pictures)) {
            if (admitted(it)) { opening = Any(); onOpen(true) }
        }
        // L1 and R1 step through the kinds: said on the control they step, so it takes no line of its own (baseline 1133).
        Box(Modifier.align(Alignment.CenterEnd).padding(end = PICTURES_HINT_INSET)) {
            Copy(stringResource(R.string.view_tabs_keys), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = HINT)
        }
        val shown = opening
        if (shown != null) androidx.compose.ui.window.Popup(popupPositionProvider = below, onDismissRequest = ::close,
            properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
            val room = with(density) { (windowHeight - bottom).coerceAtLeast(0).toDp() } - PICTURES_LIST_MARGIN
            val scroll = rememberScrollState()
            Box(Modifier.width(with(density) { width.toDp() }).testTag(PICTURES_LIST)
                .background(theme.ink(ColorRole.SURFACE), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))) {
                Column(Modifier.heightIn(max = minOf(PICTURES_LIST_MAX, room.coerceAtLeast(PICTURES_LIST_MIN))).verticalScroll(scroll).padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    labels.forEachIndexed { index, label ->
                        Box(Modifier.then(if (index == selected) Modifier.focusRequester(current) else Modifier)) {
                            OwnedRow(theme, shown, primary = index == selected, onPress = { token ->
                                if (token === opening) { close(); onPick(index) }
                            }) { Copy(label, theme, MetricRole.CAPTION) }
                        }
                    }
                }
                if (scroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE)
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
            }
            LaunchedEffect(shown) { runCatching { current.requestFocus() } }
        }
    }
}

/** The tallest the Pictures list grows before it scrolls, with its fade. */
private val PICTURES_LIST_MAX = 300.dp
/** The least the list keeps, and the space it leaves at the window's foot. */
private val PICTURES_LIST_MIN = 96.dp
private val PICTURES_LIST_MARGIN = 8.dp
/** The L1 / R1 hint's distance from the Pictures button's right edge, inside its outline. */
private val PICTURES_HINT_INSET = 14.dp
internal const val PICTURES_DROPDOWN = "view1133-pictures"
internal const val PICTURES_LIST = "view1133-pictures-list"

/**
 * One game's settings window (baseline 1133; Doug, 2026-11-04: "a setting button for that game that open a new window"):
 * every action that was a button on the view, two columns where each keeps SETTINGS_CELL_MIN, then the game's system,
 * the screen it starts on and a kept copy (INV-794, IMP-05.05, baseline 613; not in 1.33.0.0), and Close, focused
 * first as the shared dropdown's Cancel is. Its rows are owned by this window's opening (260 C4) and act only while
 * its window is in front; an action closes the window and runs once the view owns input again. A fade says more is
 * below (INV-817).
 */
@Composable
private fun GameSettingsWindow(theme: Theme, heading: String, game: LibraryGamePreview, gameId: String, title: String,
    actions: List<GridAction>, onChoose: (GridAction) -> Unit, onClose: () -> Unit) {
    val opening = remember { Any() }
    val press = remember { DialogPress { opening } }
    val close = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { press.ended() } }
    CompanionDialog(onDismissRequest = { press.token(opening)?.let { onClose() } }, dismissOnClickOutside = false) {
        LibraryDialogInput(press, onClose)
        val host = androidx.compose.ui.platform.LocalView.current
        fun mine(token: Any) = token === opening && host.hasWindowFocus()
        BoxWithConstraints(Modifier.fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp).testTag(GAME_SETTINGS)) {
            val columns = if (maxWidth >= SETTINGS_CELL_MIN * 2) 2 else 1
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).themedSurface(theme).padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Box(Modifier.weight(1f, fill = false)) {
                    Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Copy(heading, theme, MetricRole.HEAD, ColorRole.ACCENT, maxLines = 2)
                        actions.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                                row.forEach { action ->
                                    Box(Modifier.weight(1f).fillMaxHeight()) {
                                        OwnedRow(theme, opening, onPress = { if (mine(it)) onChoose(action) },
                                            modifier = Modifier.fillMaxHeight()) {
                                            Copy(action.icon, theme, MetricRole.BODY, ColorRole.ACCENT,
                                                weight = 700, maxLines = 1)
                                            Copy(action.label, theme)
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        // The game's system, changed here if it is wrong (INV-794).
                        GameSystemChoice(theme, game)
                        // Which screen this game starts on, on two screens (IMP-05.02, IMP-05.05).
                        GameScreenChoice(theme, gameId, opening) { mine(it) }
                        // Keep a copy on this device, for a game in a network folder (baseline 613); not in 1.33.0.0
                        // (keptCopiesOffered, Doug: "Turn it off").
                        if (keptCopiesOffered) GameCopyChoice(theme, gameId, title, opening, admitted = { mine(it) })
                    }
                    if (scroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE)
                        .testTag(MORE_BELOW_TAG)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                }
                OwnedAction(stringResource(R.string.view_close), theme, opening, Modifier.focusRequester(close)) {
                    if (mine(it)) onClose()
                }
            }
        }
        LaunchedEffect(Unit) { com.goldenageretro.launcher.apps.focusIfPossible(close) }
    }
}

/** A settings row keeps this width; narrower than two of them, the window is one column. */
private val SETTINGS_CELL_MIN = 200.dp
internal const val GAME_SETTINGS = "view1133-settings"
