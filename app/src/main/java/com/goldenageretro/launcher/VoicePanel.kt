/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.VoiceChoice
import com.goldenageretro.hardware.VoiceChoiceState
import com.goldenageretro.hardware.VoiceChoiceStep
import com.goldenageretro.hardware.VoiceDecision
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchPool
import com.goldenageretro.persistence.SearchIntent
import com.goldenageretro.persistence.SearchQuery
import com.goldenageretro.persistence.GenreSearchCoverage
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import com.goldenageretro.persistence.SearchResult
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import com.goldenageretro.hardware.NetworkChoice
import androidx.compose.foundation.gestures.PressGestureScope
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.TalkStep
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPage
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the heard text found: the same search typed text will use (INV-164, INV-166). */
internal sealed interface VoiceOutcome {
    /**
     * [all] is every match, numbered through the list; [page] is its first page (the typed-search shape).
     * [returned]: the one game the user came back from, found again by its stable identity — not a search and not
     * the earlier list. [genres]: for a genre search, how many games in its scope have no genre details, worked out
     * from the same library read as [all] (baseline 118).
     */
    data class Results(val page: SearchPage, val all: List<SearchResult> = page.results, val returned: Boolean = false,
        val genres: GenreSearchCoverage.Coverage = GenreSearchCoverage.Coverage.NotAsked) : VoiceOutcome
    data object NoLibrary : VoiceOutcome
    data object Unavailable : VoiceOutcome
    /** The returned game is missing, hidden, listed twice or on another platform now: nothing replaces it. */
    data object ReturnMissing : VoiceOutcome
}

/**
 * A voice launch the user came back from, by its stable identity only (INV-21, INV-162; baseline 116): never what
 * was said, a title, the list it was chosen from, or anything derived from them. Small enough for saved state.
 */
internal data class VoiceReturn(val launchId: String, val gameId: String, val platformId: String)

/** Saved state holds the three identifiers and nothing else. */
internal val VoiceReturnSaver: Saver<VoiceReturn?, ArrayList<String>> = Saver(
    save = { value -> value?.let { arrayListOf(it.launchId, it.gameId, it.platformId) } },
    restore = { saved -> saved.takeIf { it.size == 3 }?.let { VoiceReturn(it[0], it[1], it[2]) } },
)

/**
 * Voice search's steps outside its composition (baselines 114 and 116): what is shown for a spoken choice, finding a
 * returned game again, acting on a spoken decision, and moving a controller's focus to a row once that row exists.
 * The screen keeps all of its own state; each step changes it only through the functions it is given.
 */
internal object VoiceSteps {
    /** Frames to wait for a newly shown row to be composed before a controller's focus can move to it. */
    private const val FOCUS_FRAMES = 10

    /** Pure: the numbered list now shown, as [VoiceChoice] binds a spoken choice to it; null with no results. */
    fun shown(outcome: VoiceOutcome?, occurrence: Long, highlighted: String?): ShownResults? =
        (outcome as? VoiceOutcome.Results)?.all?.takeIf { it.isNotEmpty() }?.map { it.game.gameId }
            ?.let { ids -> ShownResults(occurrence, ids, highlighted?.takeIf { it in ids }) }

    /**
     * [VoiceChoice.heard] for one hold's final words ([heard]): the search's own strong-title policy over [pool], the
     * list [shown] now (compared with the hold's capture) and the rows visible in [list] (baseline 114).
     */
    fun decide(state: VoiceChoiceState, heard: HeardWords, pool: SearchPool, shown: ShownResults?,
        list: LazyListState, offset: Int = 0): VoiceChoiceStep =
        VoiceChoice.heard(state, heard.session, heard.text, SearchInterpreter.isStrongTitle(heard.text, pool), shown,
            // Legacy callers supply a bare game list. The headed screen restricts observations to real game rows.
            lastSeen(list, offset, if (offset == 0) Int.MAX_VALUE else shown?.ids?.size ?: 0))

    /**
     * The search hint for a library read as [games]: a general genre invitation only once a visible game has genre
     * details of its own; otherwise games and systems only. Never names a particular genre (baseline 118; INV-332).
     */
    fun hint(games: List<SearchGame>): Int =
        if (GenreSearchCoverage.known(games)) R.string.voice_say_genres else R.string.voice_say

    /** The talk panel's line with no question open: the [words] searched, or the [hint] for the library read. */
    @Composable
    fun said(words: String?, games: List<SearchGame>): String =
        words?.let { stringResource(R.string.voice_you_said, it) } ?: stringResource(hint(games))

    /** The logical index of the last fully visible row of [list], or -1: what "more" reveals after. */
    fun lastSeen(list: LazyListState, offset: Int = 0, gameCount: Int = Int.MAX_VALUE): Int = list.layoutInfo.let { layout ->
        val index = layout.visibleItemsInfo.lastOrNull {
            it.index.toLong() - offset in 0L until gameCount.toLong() &&
                it.offset + it.size <= layout.viewportEndOffset
        }?.index ?: -1
        if (index >= offset) index - offset else -1
    }

    /**
     * Pure: the returned game in the current library by its exact stable ID and platform only. Missing, hidden,
     * listed more than once or on another platform is [VoiceOutcome.ReturnMissing]: no title, near or first-game
     * fallback, and a hidden game stays hidden. A library that cannot be read keeps its own truthful outcome.
     */
    fun returnOutcome(read: SearchLibraryRead, target: VoiceReturn): VoiceOutcome = when (read) {
        is SearchLibraryRead.Ready -> read.games.filter { it.gameId == target.gameId }.singleOrNull()
            ?.takeIf { !it.hidden && it.platformId == target.platformId }
            ?.let { game ->
                val result = SearchResult(game, 0, 1)
                val query = SearchQuery(SearchIntent.Find, "", emptySet(), emptySet(), "")
                VoiceOutcome.Results(SearchPage(query, listOf(result), 0, 1), listOf(result), returned = true)
            } ?: VoiceOutcome.ReturnMissing
        SearchLibraryRead.NoLibrary -> VoiceOutcome.NoLibrary
        SearchLibraryRead.Unavailable -> VoiceOutcome.Unavailable
    }

    /**
     * Finds the returned game again for a fresh Voice search (baseline 116). [read]s the library and, only while
     * [current] holds (no newer search, cancel, hiding or return since), [show]s what was found; [show] gives back the
     * game when there is one. Then the list goes to its [top] and, while the focus [key] it then has stands, [focus]
     * moves a controller to the game's row once composed. Never searches, speaks for the user or launches; a stale read
     * is simply dropped.
     */
    suspend fun restore(target: VoiceReturn, read: suspend () -> SearchLibraryRead, current: () -> Boolean,
        show: (SearchLibraryRead, VoiceOutcome) -> SearchGame?, top: suspend () -> Unit, key: () -> FocusKey,
        focus: () -> Boolean) {
        val library = read()
        val game = (if (current()) show(library, returnOutcome(library, target)) else null) ?: return
        // Authorized now, before the scroll can suspend: anything that happens during it is a newer operation.
        val start = key()
        top()
        focusWhenComposed(start, key, game, focus)
    }

    /**
     * A spoken [decision] on the rows [shown] now (baseline 114): a [search], the shared [choose] of one game,
     * [reveal]ing a row ("more"; it then takes a controller's focus once composed) or [close]ing the list ("cancel").
     * Anything else does nothing.
     */
    suspend fun act(decision: VoiceDecision, shown: VoiceOutcome?, search: () -> Unit, choose: (SearchGame) -> Unit,
        reveal: (SearchGame) -> Unit, scroll: suspend (Int) -> Unit, close: () -> Unit, key: () -> FocusKey,
        focus: () -> Boolean) {
        val rows = (shown as? VoiceOutcome.Results)?.all.orEmpty()
        when (decision) {
            VoiceDecision.Search -> search()
            is VoiceDecision.Choose -> rows.firstOrNull { it.game.gameId == decision.id }?.game?.let(choose)
            is VoiceDecision.Reveal -> rows.indexOfFirst { it.game.gameId == decision.id }.takeIf { it >= 0 }
                ?.let { index ->
                    val game = rows[index].game
                    reveal(game)
                    // Authorized with the revealed row selected, before the scroll can suspend (116 C1).
                    val start = key()
                    scroll(index)
                    focusWhenComposed(start, key, game, focus)
                }
            VoiceDecision.Close -> close()
            VoiceDecision.AtEnd, VoiceDecision.Ignore -> Unit
        }
    }

    /**
     * Moves a controller's focus to [game]'s row once that row is composed, trying after each frame, but only while
     * the [start] key captured when the move was authorized (before any scroll) still stands: the same list, the same
     * operation, [game] still selected and a controller still in use. A newer search, cancel, hide, return or
     * selection, or a switch to touch, ends it, including one made while the scroll was suspended (116 C1).
     */
    internal suspend fun focusWhenComposed(start: FocusKey, key: () -> FocusKey, game: SearchGame,
        focus: () -> Boolean) {
        if (!start.keyboard || start.selected != game.gameId || key() != start) return
        repeat(FOCUS_FRAMES) {
            withFrameNanos { }
            if (key() != start || requested(focus)) return
        }
    }

    /**
     * [focus] once. Until the row is composed its FocusRequester has no focus target, which Compose reports with an
     * IllegalStateException: that alone means "not yet" (false). Cancellation, itself an IllegalStateException, and
     * every other failure propagate.
     */
    private fun requested(focus: () -> Boolean): Boolean = try {
        focus()
    } catch (notAttached: IllegalStateException) {
        if (notAttached is CancellationException) throw notAttached
        false
    }
}

/**
 * Who may still move a controller's focus to a shown row: the list shown ([list], its occurrence), the operation
 * ([operation]; moved on by a new search, cancel, hide or return), the [selected] game's ID and whether a controller is
 * in use. Any change ends a delayed focus move. In memory only; holds no words.
 */
internal data class FocusKey(val list: Long, val operation: Int, val selected: String?, val keyboard: Boolean)

/**
 * Pure: heard text plus the library read give the outcome shown, with what that same read says about any genre
 * asked for (baseline 118), so a count can never belong to another search or an older read.
 */
internal fun voiceSearch(heard: String, read: SearchLibraryRead): VoiceOutcome = when (read) {
    is SearchLibraryRead.Ready -> SearchInterpreter.parse(heard, SearchPool(read.games)).let { query ->
        VoiceOutcome.Results(SearchMatcher.page(query, read.games), SearchMatcher.all(query, read.games),
            genres = GenreSearchCoverage.of(query, read.games))
    }
    SearchLibraryRead.NoLibrary -> VoiceOutcome.NoLibrary
    SearchLibraryRead.Unavailable -> VoiceOutcome.Unavailable
}

/** Final words and the talk session that heard them; kept in memory only (INV-162). */
internal data class HeardWords(val session: Long, val text: String)

/** Effective process choice; explicit network approval is restored from this device's private receipt (417). */
internal var sessionChoice by mutableStateOf(NetworkChoice.Unasked)
private val consentChoiceOwner = Any()
private var consentChoiceRevision = 0L

/** Holds the talk state machine and applies its effects to the recognizer. */
internal class VoiceController(
    context: Context,
    private val clock: () -> Long,
    private val sink: ((TalkEffect) -> Unit)?,
    inputCheck: (() -> VoiceInput)? = null,
) {
    private val networkConsent = NetworkSpeechConsent(context.noBackupFilesDir)
    init {
        synchronized(consentChoiceOwner) {
            if (sessionChoice == NetworkChoice.Unasked) sessionChoice = networkConsent.read()
        }
    }
    var talk by mutableStateOf<TalkState>(TalkState.Idle)
        private set
    // Accepted approval survives process loss. Not now remains the current process's refusal; Voice Off still wins.
    var choice: NetworkChoice
        get() = sessionChoice
        set(value) { synchronized(consentChoiceOwner) { sessionChoice = value; consentChoiceRevision++ } }

    /** No capture here. A later answer wins over an approval completing for a retired question. */
    suspend fun rememberNetworkApproval(): Boolean {
        val expected = synchronized(consentChoiceOwner) { consentChoiceRevision }
        return withContext(Dispatchers.IO) {
            if (!networkConsent.approve()) false else synchronized(consentChoiceOwner) {
                if (expected != consentChoiceRevision) false else {
                    sessionChoice = NetworkChoice.Accepted
                    consentChoiceRevision++
                    true
                }
            }
        }
    }
    private var next = 1L
    /** Changes whenever another capture begins, even if its words have already arrived (baseline251 root C3). */
    val captureRevision: Long get() = next
    /** The latest final words with the session that heard them: the same words in a later hold count again, once each. */
    var heard by mutableStateOf<HeardWords?>(null)
        private set
    val capture = VoiceCapture(context, ::deliver, { id, failure -> step(TalkSession.error(talk, next, id, failure)) }, inputCheck)

    /** A final result through the session check (INV-163); the wiring tests deliver theirs through this same path. */
    fun deliver(session: Long, text: String) {
        val before = talk
        step(TalkSession.result(talk, next, session, text))
        val now = talk
        if (now is TalkState.Heard && (before is TalkState.Listening || before is TalkState.Finishing)) heard = HeardWords(session, now.text)
    }

    fun step(step: TalkStep) {
        talk = step.state; next = step.nextSession
        step.effects.forEach { sink?.invoke(it) ?: capture.apply(it) }
    }
    fun press(permitted: Boolean, recognizer: Recognizer, input: VoiceInput) =
        step(TalkSession.press(talk, next, clock(), permitted, recognizer, choice, input))
    fun release() = step(TalkSession.release(talk, next, clock()))
    fun tick() = step(TalkSession.tick(talk, next, clock()))
    fun cancel() = step(TalkSession.cancel(talk, next))
    /** Microphone source disconnected while capturing: retire session, reject late results, and show refusal. */
    fun disconnectMicrophone(reason: Unavailability = Unavailability.NoMicrophone) {
        val open = (talk as? TalkState.Listening)?.session ?: (talk as? TalkState.Finishing)?.session
        if (open != null) {
            step(TalkStep(TalkState.Unavailable(reason), listOf(TalkEffect.Cancel(open)), next))
        }
    }
    /** Device observation supervision failed: retire active capture and show unknown refusal. */
    fun supervisionFailed() {
        val open = (talk as? TalkState.Listening)?.session ?: (talk as? TalkState.Finishing)?.session
        if (open != null) {
            step(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneUnknown), listOf(TalkEffect.Cancel(open)), next))
        }
    }
    /** Leaves a message state; never touches an open microphone. */
    fun dismiss() { if (talk !is TalkState.Listening && talk !is TalkState.Finishing) talk = TalkState.Idle }
}

/**
 * Voice search in concept R001's two panels (IMPLEMENTATION-BASELINE-50; VS-01/02/04): the talk control and what was
 * heard on the left, the results on the right, four to a page. Hold Y or touch and hold the control to talk; the
 * microphone closes on release, after 10 seconds, when this screen closes or the app is hidden. With results shown, the next
 * hold may instead say a number, "yes", "more" or "cancel" (IMP-28.03, baseline 114): [VoiceChoice] binds those words to
 * the list and highlight shown when that hold began, and a choice goes through the same [choose] a button uses, once.
 */
@Composable
internal fun VoiceScreen(
    theme: Theme,
    clock: () -> Long = SystemClock::elapsedRealtime,
    // Wiring-test hooks only (IMPLEMENTATION-BASELINE-29): the real permission check, recognizer lookup and recognizer by default.
    permittedCheck: (() -> Boolean)? = null,
    recognizerCheck: (() -> Recognizer)? = null,
    inputCheck: (() -> VoiceInput)? = null,
    observer: AudioDeviceObserver = DefaultAudioDeviceObserver,
    effects: ((TalkEffect) -> Unit)? = null,
    // Words searched once when this screen opens, held in memory: fixture input (OdinLaunchProof), or the words a
    // navigation Back hands back once (baseline 248), with no recognizer session, so they never act by themselves. A
    // voice launch still stores no query, and a return is found again by [returned]'s stable identity.
    restoreQuery: String? = null,
    // The voice launch the user came back from, by stable identity only (baseline 116). A fresh screen shows that
    // exact game; a screen already showing a live search keeps it (same task). Never a relaunch (INV-21/162/177).
    returned: VoiceReturn? = null,
    // Wiring-test hooks only (baseline 114): the real library read and the real launch by default. [onController] lets a
    // test deliver final words through the controller's own session check; [onChosen] receives, in place of the launch
    // call itself, the game and the exact return query that call would store, so such a test proves which game the shared
    // choice reached and what it would hand the launch journal, never that a game started or what SQLite holds.
    library: (suspend () -> SearchLibraryRead)? = null,
    onChosen: ((SearchGame, String?) -> Unit)? = null,
    onController: ((VoiceController) -> Unit)? = null,
    // Look up details beside games without genre details (baseline 118): the shell opens Settings; nothing is fetched.
    onLookUpDetails: (() -> Unit)? = null,
    // The scope a navigation Back hands back with [restoreQuery] (baseline 248 C1); All otherwise.
    restoreScope: LocalSearchScope? = null,
    // The exact origin object applied; acknowledge it only after actual adoption.
    restoreRequest: LocalReturn? = null,
    onRestoreTaken: (LocalReturn) -> Unit = {},
    // Wiring-test observation only (baseline 455 C1), a no-op by default: runs once a production effective match is
    // computed and before its authority is verified. It grants nothing and replaces no read or check.
    effectiveMatched: suspend () -> Unit = {},
    // Wiring-test hook only (baseline 527), null by default: the real launcher ([GameLauncher.open]). A test hands in
    // the same GameLauncher class over its own journal and a recorder of what would be started, so a spoken choice is
    // followed, with [onChosen] left null, into the very launch call Library's Play makes. It replaces no choice, check
    // or send.
    gameLauncher: GameLauncher? = null,
) {
    val context = LocalContext.current
    val launchHost = LocalView.current
    val launchLifecycle = LocalLifecycleOwner.current.lifecycle
    val launchWindow = LocalWindowInfo.current
    val pageInput = remember { InputTurn() }
    val controller = remember { VoiceController(context.applicationContext, clock, effects, inputCheck) }
    val platformOwner = remember { PlatformSearchOwner() }
    val workScope = rememberCoroutineScope()
    val dataPool = remember { OwnedPreparation<VoicePlatformSource, VoiceSearchData>(workScope) }
    val launcher = remember { gameLauncher ?: GameLauncher.open(context) }
    val mixedRoutes = remember(context) { MixedGameRoutes(context) }
    val providerChoices = remember(context) { ProviderPlayWithStore(context) }
    val providerPlay = remember(context, launchLifecycle) { UnifiedProviderPlay(context) {
        launchLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    } }
    LaunchedEffect(controller) { onController?.invoke(controller) }
    var outcome by remember { mutableStateOf<VoiceOutcome?>(null) }
    // The library the shown results came from, so another page is the same search's next four (INV-163 numbering).
    var games by remember { mutableStateOf<List<SearchGame>>(emptyList()) }
    var voiceOn by remember { mutableStateOf(VoiceSwitch.on(context)) }
    // The permission, asked once by a press; after repeated denials Android stops asking, and then the only route is
    // the app's own settings page (INV-164). And the audio-device watch (INV-869).
    val microphone = remember { MicrophoneAccess() }
    val permission = rememberMicrophonePermission(controller, microphone)
    fun permitted() = permittedCheck?.invoke() ?: (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    // The selected result: its card is on the left and its row is highlighted; "yes" means this game (baseline 53 slice B).
    // The list shown, its card and the row "more" revealed, with their rules (INV-869).
    val shownList = remember { VoiceShownList() }
    val cardGame by shownList::card
    var holding by remember { mutableStateOf(false) }
    // A spoken choice acts only on the list and highlight shown when its hold began, and once (baseline 114; INV-163).
    var choice by remember { mutableStateOf(VoiceChoiceState()) }
    // Names the shown list: every new outcome, or a closed one, is another list, so an earlier capture never acts on it.
    val occurrence by shownList::occurrence
    // Names the return being found again: a new search, cancel, hiding or a newer return moves it on, so an older
    // library read that completes late never replaces what the user did since (baseline 116).
    var restoring by remember { mutableIntStateOf(0) }
    // Counts the screen's stops (baseline 248 C2): a game read begun before a stop never publishes after it. Such an
    // interrupted read is made once more when the screen starts again ([rereads]), so the search still shows.
    // The screen's runs, and the game read under way, with their rules (INV-869).
    val run = remember { VoiceScreenRun(launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    // Keyed on the lifecycle owner, as visibility was: a new owner sets only visibility; the counts stay.
    remember(launchLifecycle) {
        run.apply { rehosted(launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    }
    val visible by run::visible
    val stops by run::stops
    val rereads by run::rereads
    var actionJob by remember { mutableStateOf<Job?>(null) }
    // Transient modal authority is live before microphone and lifecycle handlers; it is never saved or replayed.
    var playWith by remember { mutableStateOf<VoicePlayWith?>(null) }
    var coreAccess by remember { mutableStateOf<VoiceCoreAccess?>(null) }
    fun shown(): ShownResults? = VoiceSteps.shown(outcome, occurrence, cardGame?.gameId)
    fun down() {
        if (!visible || playWith != null) return
        // Voice switched off in Settings: Y does nothing and nothing is asked (Doug 2026-09-28).
        if (!VoiceSwitch.on(context)) return
        platformOwner.abandonOpening()
        val before = controller.talk
        val input = inputCheck?.invoke() ?: microphone.input { VoiceInputCapability.check(context) }
        controller.press(permitted(), recognizerCheck?.invoke() ?: VoiceCapture.available(context), input)
        // The results stay in view while this hold listens: what is shown and highlighted now is what a number or "yes" means.
        val listening = controller.talk as? TalkState.Listening
        if (listening != null && before !is TalkState.Listening && before !is TalkState.Finishing) {
            choice = VoiceChoice.begin(choice, listening.session, shown())
        }
        if (controller.talk == TalkState.NeedsPermission && microphone.askOnce()) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(controller, launchLifecycle, observer) {
        val lifecycle = launchLifecycle
        var observing = false
        val listener = object : AudioDeviceListener {
            override fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicRemoved = devices.any { it.isEligibleMicrophone }
                if (hasMicRemoved && (controller.talk is TalkState.Listening || controller.talk is TalkState.Finishing)) {
                    val input = inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    controller.disconnectMicrophone(MicrophoneAccess.lostReason(input))
                    choice = VoiceChoice.revoke(choice)
                    holding = false
                }
            }
            override fun onAudioDevicesAdded(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicAdded = devices.any { it.isEligibleMicrophone }
                if (hasMicAdded && MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
        }
        fun registerCallback() {
            val result = microphone.register { observer.register(context, listener) } ?: return
            observing = result
            if (!result) controller.supervisionFailed()
        }
        fun unregisterCallback() {
            observing = false
            microphone.unregister { observer.unregister(context, listener) }
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            registerCallback()
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            // Hidden: the microphone closes and nothing heard for this hold may choose a game later (INV-161).
            if (event == Lifecycle.Event.ON_STOP) {
                run.stopped()
                playWith = null; holding = false
                if (launcher.retireBeforeDispatch()) actionJob?.cancel()
                controller.cancel(); choice = VoiceChoice.revoke(choice); restoring++
                unregisterCallback()
            }
            if (event == Lifecycle.Event.ON_START) {
                run.started()
                registerCallback()
                if (MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
        }
        lifecycle.addObserver(lifecycleObserver)
        onDispose {
            run.disposed()
            coreAccess = null
            playWith = null; holding = false
            if (launcher.retireBeforeDispatch()) actionJob?.cancel()
            lifecycle.removeObserver(lifecycleObserver)
            unregisterCallback()
            controller.cancel()
            controller.capture.close()
        }
    }
    val talk = controller.talk
    val open = talk is TalkState.Listening || talk is TalkState.Finishing
    LaunchedEffect(open) { while (open) { delay(100); controller.tick() } }
    // The search and its authority (baseline 248, INV-869): the words the shown results came from, heard now or
    // restored after a game (search is deterministic, INV-166); the recognizer session whose hold searched them, so
    // only that hold's own exact "go to" may open a place by itself; the token naming each search, new for every
    // search, cancel or restore, also for the same words again, so a title check can only ever use the read made for
    // its own search; what it looks through, the same five scopes as the Library, All by default (Pages, Settings and
    // Help read no game library, catalog or storage at all; changed only through [changeScope], C2); and the library
    // read made for the search its token names, so a "go to" is checked against that very read.
    val voiceWords = remember {
        VoiceSearchWords(if (restoreRequest != null) restoreRequest.query else restoreQuery,
            restoreRequest?.scope ?: restoreScope ?: LocalSearchScope.ALL)
    }
    val words by voiceWords::words
    val wordsSession by voiceWords::session
    val wordsToken by voiceWords::token
    val searchScope by voiceWords::scope
    val readFor by voiceWords::readFor
    val revealed by shownList::revealed
    var restoreTaken by remember { mutableStateOf<LocalReturn?>(null) }
    LaunchedEffect(restoreRequest, visible) {
        val origin = restoreRequest ?: return@LaunchedEffect
        if (!visible || restoreTaken === origin) return@LaunchedEffect
        // Apply this exact memory-only origin before acknowledging it, including same-page redelivery.
        // A dispatch that has started retains its authority; this handoff remains unapplied in that case.
        if (!launcher.retireBeforeDispatch()) return@LaunchedEffect
        actionJob?.cancel(); platformOwner.retire(); controller.cancel(); holding = false
        choice = VoiceChoice.revoke(choice); playWith = null; outcome = null
        shownList.closed(); restoring++
        voiceWords.restore(origin.query, origin.scope)
        restoreTaken = origin
        onRestoreTaken(origin)
    }
    val dataKey = remember(wordsToken, rereads, stops) { VoicePlatformSource(wordsToken, rereads, stops) }
    DisposableEffect(dataPool, dataKey) { onDispose { dataPool.retire(dataKey) } }
    // The shared input's producer is the charged operation (baseline 277); the game search and the Platforms lookup only
    // await it and hold no slot. At capacity the preparation fails like an unreadable one: Unavailable, never empty.
    // Baseline 455: the production input is the effective-genre voice read (user choice or enabled source), with the
    // same hidden-marked games, folder exclusion and visible platform inventory the legacy voice input had.
    suspend fun readData(): VoiceSearchData = LibraryBackgroundWork.run {
        EffectiveVoiceSearch.read(context.applicationContext).let { VoiceSearchData(it.games, it.platforms, it.input) }
    }
    val list = rememberLazyListState()
    val reveal = remember { FocusRequester() }
    // The wiring hook keeps its exact thread/call contract and is never charged; the production read is one charged
    // operation, and a full budget is the library's own truthful Unavailable. A returned game is found again in the
    // same effective production input, by the unchanged identity, hidden and platform rules.
    suspend fun readLibrary(): SearchLibraryRead = library?.invoke() ?: try {
        LibraryBackgroundWork.run { withContext(Dispatchers.IO) { EffectiveVoiceSearch.read(context.applicationContext).games } }
    } catch (_: LibraryBackgroundBusyException) { SearchLibraryRead.Unavailable }
    LaunchedEffect(wordsToken, searchScope.games, rereads, dataKey) {
        val heard = words ?: return@LaunchedEffect
        val token = wordsToken
        restoring++
        if (!searchScope.games) {
            // No game search in a pages, settings or help scope: the game list closes, so a number means nothing.
            outcome = null
            shownList.noGames()
            return@LaunchedEffect
        }
        // A hidden screen owes the read until it starts again.
        val reader = run.readBegins() ?: return@LaunchedEffect
        // Published only for the search, game scope and run of the screen it began in (baseline 248 C2), read live now:
        // a newer search or scope publishes its own, and a read interrupted by a stop is made again on the next start.
        fun owns() = wordsToken === token && searchScope.games && run.owns(reader)
        val (read, found) = try {
            // Wiring hooks keep their original thread/call contract; only production shares game/platform input. Awaiting
            // the shared input holds no slot: its producer is the charged operation (baseline 277).
            val data = if (library != null) null else dataPool.await(dataKey, ::readData)
            val read = if (library != null) readLibrary() else data?.games ?: SearchLibraryRead.Unavailable
            if (!owns()) return@LaunchedEffect
            // Matching a readable library is a separate charged operation, on the same thread as before. A full budget is
            // the truthful Unavailable outcome, never an empty result; an unreadable or absent library keeps its own.
            // Production matches exactly the effective input it read (455); title queries skip offline ROM hashing,
            // while spoken genre queries upgrade to an offline-inclusive read before matching (Baseline 455 / INV-776).
            var effective = data?.effective
            var effectiveGames = read
            if (library == null && effectiveGames is SearchLibraryRead.Ready &&
                EffectiveVoiceSearch.needsOfflineGenres(heard, effective)) {
                val full = try {
                    LibraryBackgroundWork.run {
                        withContext(Dispatchers.IO) {
                            EffectiveVoiceSearch.read(context.applicationContext, includeOffline = true)
                        }
                    }
                } catch (_: LibraryBackgroundBusyException) {
                    EffectiveVoiceData(SearchLibraryRead.Unavailable,
                        LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), null)
                }
                if (!owns()) return@LaunchedEffect
                effective = full.input
                effectiveGames = full.games
            }
            val matched: VoiceOutcome = if (effectiveGames is SearchLibraryRead.Ready) {
                try { LibraryBackgroundWork.run {
                    if (library != null) voiceSearch(heard, effectiveGames)
                    else EffectiveVoiceSearch.search(heard, effective)
                } }
                catch (_: LibraryBackgroundBusyException) { VoiceOutcome.Unavailable }
            } else voiceSearch(heard, effectiveGames)
            // 455: the effective authority the input was read under must still be current before publication; a
            // source-only change since then is the truthful Unavailable, never a stale list. The live owner checks follow.
            if (effective != null) effectiveMatched()
            if (effective != null && !EffectiveVoiceSearch.current(context.applicationContext, effective))
                SearchLibraryRead.Unavailable to VoiceOutcome.Unavailable
            else effectiveGames to matched
        } finally { run.readEnds(reader) }
        // Ownership again after the wait and the computation, before anything is published.
        if (!owns()) return@LaunchedEffect
        if (launcher.retireBeforeDispatch()) actionJob?.cancel()
        playWith = null
        // A stop requires a fresh read, but an identical result for the same search keeps the user's place (457).
        // Fresh authority/ownership were checked above; the new occurrence still revokes every old action owner.
        val sameResults = readFor?.token === token && outcome is VoiceOutcome.Results && outcome == found
        games = (read as? SearchLibraryRead.Ready)?.games.orEmpty()
        voiceWords.readMade(token, read)
        outcome = found
        shownList.published(sameResults)
        // A changed result or a new search starts at its first result; return alone is not a new search.
        if (!sameResults) {
            list.scrollToItem(0)
        }
    }
    // Titles worked out once per library read, not for every hold.
    val pool = remember(games) { SearchPool(games) }
    val input = LocalInputModeManager.current
    // A delayed focus move belongs to the list, operation and selection that asked for it, and to a controller (C1).
    fun focusKey() = FocusKey(occurrence, restoring, cardGame?.gameId, input.inputMode == InputMode.Keyboard)
    // Back from a voice launch on a fresh screen: the exact returned game (baseline 116). A screen already showing a
    // search (same task) keeps it untouched.
    LaunchedEffect(returned?.launchId) {
        val target = returned?.takeIf { outcome == null && words == null } ?: return@LaunchedEffect
        val mine = ++restoring
        // A returned game is shown only in a scope that includes games (baseline 248 C2).
        VoiceSteps.restore(target, { readLibrary() }, { mine == restoring && words == null && searchScope.games && visible }, { read, found ->
            games = (read as? SearchLibraryRead.Ready)?.games.orEmpty(); outcome = found; shownList.found()
            (found as? VoiceOutcome.Results)?.all?.singleOrNull()?.game?.also(shownList::reveal)
        }, { list.scrollToItem(0) }, ::focusKey) { reveal.requestFocus() }
    }
    var launchMessage by remember(outcome) { mutableStateOf<String?>(null) }
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    // Who may act on a game row or card now (baseline 248 C2): this very list (its occurrence), this search (its token)
    // in a scope that includes games, and only while a game list is shown. Read live, before and after every
    // suspension, so a late callback or a completion after a scope, search or list change does nothing.
    fun listOwner(): VoiceGameOwner? =
        if (visible && searchScope.games && outcome is VoiceOutcome.Results)
            VoiceGameOwner(occurrence, wordsToken, searchScope, stops) else null
    // Every rendered callback carries this snapshot; it cannot adopt a newer list's authority at press time.
    val renderedOwner = listOwner()
    fun inList(game: SearchGame): Boolean =
        (outcome as? VoiceOutcome.Results)?.all?.any { it.game.gameId == game.gameId } == true
    // Admission replaces only its exact predecessor; the following options read cannot adopt another sheet.
    fun openRoutes(game: SearchGame, quick: Boolean, owner: Any, replacing: VoicePlayWith? = null,
        initial: RouteChoices? = null): VoicePlayWith? {
        if (coreAccess != null || listOwner() != owner || playWith !== replacing || !inList(game)) return null
        platformOwner.abandonOpening()
        controller.cancel()
        holding = false
        choice = VoiceChoice.revoke(choice)
        val loadingSheet = VoicePlayWith(game, LibraryPlayWithState.Loading, quick, owner,
            controller.captureRevision, initial = initial)
        playWith = loadingSheet
        return loadingSheet
    }
    fun liveRoutes(sheet: VoicePlayWith, input: Boolean = false): Boolean = listOwner() == sheet.owner &&
        playWith === sheet && inList(sheet.game) && controller.captureRevision == sheet.capture &&
        launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        (!input || sheet.window.press.host?.hasWindowFocus() == true)
    suspend fun readRoutes(loadingSheet: VoicePlayWith) {
        if (!liveRoutes(loadingSheet)) return
        val read = loadingSheet.initial?.let { OptionsOutcome.Ready(it) } ?:
            launcher.readOptions(LaunchTarget(loadingSheet.game.gameId, loadingSheet.game.platformId))
        if (!liveRoutes(loadingSheet)) return
        val route = mixedRoutes.lookup(loadingSheet.game.gameId, loadingSheet.game.platformId)
        if (!liveRoutes(loadingSheet)) return
        val shared = (route as? MixedRouteRead.Shared)?.choices
        val coherent = shared == null || read !is OptionsOutcome.Ready || shared.localExpected == read.choices.preferences
        val state = if (route == MixedRouteRead.Unavailable || !coherent) LibraryPlayWithState.Unavailable else when (read) {
            is OptionsOutcome.Ready -> LibraryPlayWithState.Ready(read.choices)
            OptionsOutcome.Unavailable -> LibraryPlayWithState.Unavailable
        }
        playWith = loadingSheet.copy(state = state, mixedProviders = if (coherent) shared else null, initial = null)
    }
    suspend fun offerRoutes(game: SearchGame, quick: Boolean, owner: Any) {
        openRoutes(game, quick, owner)?.let { readRoutes(it) }
    }
    suspend fun send(game: SearchGame, routeId: String? = null, owner: Any, sheet: VoicePlayWith? = null,
        confirmation: RouteConfirmation? = null) {
        fun current() = coreAccess == null && listOwner() == owner && playWith === sheet && inList(game) &&
            launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            (if (sheet != null) liveRoutes(sheet, input = true) else launchHost.hasWindowFocus())
        if (!current()) return
        // INV-162: what was heard is never stored. The launch journal gets no return query; the heard words, their
        // results and the selected game stay in this screen's memory only (baseline 114 privacy finding).
        val returnQuery: String? = null
        onChosen?.let { it(game, returnQuery); if (playWith === sheet) playWith = null; return }
        // A game with no system yet is told so, exactly as Library's Play does, and nothing is sent (baseline 527,
        // INV-439): the launcher's own refusal would only say to try again, which cannot work.
        PlayBlock.reason(game.platformId)?.let {
            launchMessage = resources.getString(it)
            if (playWith === sheet) playWith = null
            return
        }
        val shownBefore = launchMessage
        val routes = if (confirmation == null) mixedRoutes.lookup(game.gameId, game.platformId) else null
        if (!current()) return
        if (routes == MixedRouteRead.Unavailable) {
            launchMessage = resources.getString(R.string.provider847_unreadable); return
        }
        val shared = (routes as? MixedRouteRead.Shared)?.choices
        if (shared != null && mixedRouteFamily(shared) != MixedRouteFamily.Local) {
            if (mixedRouteFamily(shared) == MixedRouteFamily.Provider) {
                val result = providerPlay.startCurrent(shared.gameId, shared, ::current)
                if (!current()) return
                launchMessage = result.text()?.let(resources::getString)
                if (result !is UnifiedProviderStart.NeedsChoice) { playWith = null; return }
            }
            openRoutes(game, false, owner, sheet)?.let { readRoutes(it) }
            return
        }
        val target = LaunchTarget(game.gameId, game.platformId)
        val combined = sheet?.mixedCommand
        val sent = if (combined != null) launcher.launchCanonical(target, RETURN_VOICE, returnQuery,
            canonicalCurrent = { mixedRoutes.current(combined) }, routeId = routeId,
            confirmation = confirmation, ownsInput = ::current)
        else if (shared != null) launcher.launchCanonical(target, RETURN_VOICE, returnQuery,
            canonicalCurrent = { mixedRoutes.currentLocal(shared) }, routeId = routeId,
            confirmation = confirmation, ownsInput = ::current)
        else launcher.launch(target, RETURN_VOICE, returnQuery, routeId, confirmation, ownsInput = ::current)
        if (sent is LaunchOutcome.Sent && (listOwner() == owner && playWith === sheet || launchMessage == shownBefore)) {
            launchMessage = launchMessage(resources, sent, SearchLibrary.systemName(game.platformId))
        }
        if (listOwner() != owner || playWith !== sheet) return
        launchMessage = launchMessage(resources, sent, SearchLibrary.systemName(game.platformId))
        // A fresh choice outcome is displayed, never silently substituted or sent (INV-148).
        if (sent is LaunchOutcome.NeedsChoice) {
            if (current()) openRoutes(game, false, owner, sheet, sent.choices)?.let { readRoutes(it) }
        } else playWith = null
    }
    /** Confirm one exact rendered choice, retaining its operation identity through an uncertain acknowledgment. */
    fun confirmRoutes(sheet: VoicePlayWith) {
        if (!liveRoutes(sheet, input = true)) return
        val option: RouteOption
        val choices: RouteChoices
        val command: LaunchChoiceCommand
        val acknowledged: RouteConfirmation?
        when (val state = sheet.state) {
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
            if (sheet.state is LibraryPlayWithState.Review) mixedRoutes.localCommand(shown, command)
                ?: return else sheet.mixedCommand ?: return
        }
        val resolveOnly = mixed != null && sheet.state is LibraryPlayWithState.ChoiceFailed
        val pending = sheet.copy(state = LibraryPlayWithState.PendingChoice(option, choices, command), mixedCommand = mixed)
        playWith = pending
        actionJob?.cancel()
        actionJob = workScope.launch {
            if (!liveRoutes(pending, input = true)) return@launch
            val result = acknowledged?.saved ?: if (mixed == null) launcher.choose(command)
                else if (resolveOnly) mixedRoutes.saveLocal(mixed, resolveOnly = true)
                else launcher.chooseCanonical(command) { checked ->
                    if (checked != mixed.local) LaunchChoiceResult.InvalidCommand
                    else mixedRoutes.saveLocal(mixed, resolveOnly = false)
                }
            if (!liveRoutes(pending)) return@launch
            if (result !is LaunchChoiceResult.Durable) {
                playWith = pending.copy(state = if (result is LaunchChoiceResult.Unknown)
                    LibraryPlayWithState.ChoiceFailed(option, choices, command) else LibraryPlayWithState.ChoiceChanged)
                return@launch
            }
            val confirmation = acknowledged ?: RouteConfirmation(command, result)
            if (!liveRoutes(pending, input = true) || resolveOnly) {
                playWith = pending.copy(state = LibraryPlayWithState.SavedNotSent(option, choices, confirmation))
                return@launch
            }
            val dispatching = pending.copy(state = LibraryPlayWithState.Dispatching(option, choices, confirmation))
            playWith = dispatching
            send(dispatching.game, option.routeId, dispatching.owner, dispatching, confirmation)
        }
    }
    fun providerPick(sheet: VoicePlayWith, rendered: Any, option: ProviderPlayOption) {
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        val shown = ((sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Ready)?.choices
            ?: sheet.mixedProviders?.takeIf { sheet.state is LibraryPlayWithState.Ready ||
                sheet.state == LibraryPlayWithState.Unavailable } ?: return
        if (!option.available || shown.options.none { it === option }) return
        playWith = sheet.copy(state = LibraryPlayWithState.Provider(ProviderPlayWithState.Review(shown, option, shown.ask)))
    }
    fun providerAsk(sheet: VoicePlayWith, rendered: Any) {
        val review = (sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Review ?: return
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        playWith = sheet.copy(state = LibraryPlayWithState.Provider(review.copy(ask = !review.ask)))
    }
    fun providerConfirm(sheet: VoicePlayWith, rendered: Any, resolveOnly: Boolean = false) {
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        val saving = (sheet.state as? LibraryPlayWithState.Provider)?.value?.pending(resolveOnly) ?: return
        val pending = sheet.copy(state = LibraryPlayWithState.Provider(saving))
        playWith = pending
        actionJob?.cancel()
        actionJob = workScope.launch {
            if (!liveRoutes(pending, input = true)) return@launch
            val result = if (resolveOnly) providerChoices.resolve(saving.choices, saving.option, saving.command)
                else providerChoices.choose(saving.choices, saving.option, saving.command)
            if (!liveRoutes(pending)) return@launch
            if (result !is ProviderPlaySave.Saved) {
                val state = when (result) {
                    ProviderPlaySave.Unknown -> ProviderPlayWithState.Failed(saving)
                    ProviderPlaySave.SavedNotSent -> ProviderPlayWithState.SavedNotSent()
                    else -> ProviderPlayWithState.Changed
                }
                playWith = pending.copy(state = LibraryPlayWithState.Provider(state))
                return@launch
            }
            if (resolveOnly || !liveRoutes(pending, input = true)) {
                playWith = pending.copy(state = LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent()))
                return@launch
            }
            val sent = providerPlay.startSelected(result.value) { liveRoutes(pending, input = true) }
            if (!liveRoutes(pending)) return@launch
            launchMessage = sent.text()?.let(resources::getString)
            playWith = if (sent == UnifiedProviderStart.Sent || sent is UnifiedProviderStart.Said) null else
                pending.copy(state = LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent(sent.text())))
        }
    }
    fun requestCoreAccess(sheet: VoicePlayWith, rendered: Any, request: RetroArchCoreAccessRequest) {
        if (coreAccess != null || !liveRoutes(sheet, input = true) || rendered !== sheet.state) return
        val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return
        if (choices.coreAccessRequests.none { it === request } || !launcher.retireBeforeDispatch()) return
        actionJob?.cancel()
        playWith = null
        coreAccess = VoiceCoreAccess(sheet, request, wordsToken, searchScope, cardGame?.gameId)
    }
    fun routesInputLost(sheet: VoicePlayWith) {
        if (!liveRoutes(sheet) || !launcher.retireBeforeDispatch()) return
        when (val state = sheet.state) {
            is LibraryPlayWithState.PendingChoice -> {
                actionJob?.cancel()
                playWith = sheet.copy(state = LibraryPlayWithState.ChoiceFailed(state.option, state.choices, state.command))
            }
            is LibraryPlayWithState.Dispatching -> {
                actionJob?.cancel()
                playWith = sheet.copy(state = LibraryPlayWithState.SavedNotSent(state.option, state.choices, state.confirmation))
            }
            else -> Unit
        }
    }
    fun choose(game: SearchGame) {
        if (coreAccess != null || playWith != null) return
        val owner = renderedOwner?.takeIf { listOwner() == it && inList(game) } ?: return
        if (!launcher.retireBeforeDispatch()) return
        platformOwner.abandonOpening()
        actionJob?.cancel()
        actionJob = workScope.launch {
            // After a game came straight back, the next choice of it offers another emulator first.
            val quick = launcher.lastWasQuick(game.gameId)
            if (listOwner() != owner || playWith != null) return@launch
            if (quick) offerRoutes(game, true, owner) else send(game, owner = owner)
        }
    }
    fun more(game: SearchGame) {
        if (coreAccess != null || playWith != null) return
        val owner = renderedOwner?.takeIf { listOwner() == it && inList(game) } ?: return
        if (!launcher.retireBeforeDispatch()) return
        platformOwner.abandonOpening()
        actionJob?.cancel()
        val loading = openRoutes(game, false, owner) ?: return
        actionJob = workScope.launch { readRoutes(loading) }
    }
    // Each hold's final words, once: a strong title is always a search; otherwise an exact number or command may act on the
    // list captured when that hold began (baseline 114). Search, play and start words only ever search.
    val heardWords = controller.heard
    val globalCommand by rememberUpdatedState(LocalGlobalVoiceCommand.current)
    LaunchedEffect(heardWords) {
        val heard = heardWords ?: return@LaunchedEffect
        if (playWith != null) return@LaunchedEffect
        if (globalCommand?.invoke(heard.text) == true) {
            actionJob?.cancel()
            platformOwner.retire()
            choice = VoiceChoice.revoke(choice)
            return@LaunchedEffect
        }
        val offset = if ((outcome as? VoiceOutcome.Results)?.all?.isNotEmpty() == true) 1 else 0
        val step = VoiceSteps.decide(choice, heard, pool, shown(), list, offset)
        choice = step.state
        // A new search moves the operation on at once, so no earlier focus move or return acts on it.
        VoiceSteps.act(step.decision, outcome,
            search = {
                actionJob?.cancel(); playWith = null; voiceWords.searchHeard(heard.text, heard.session)
                platformOwner.retire(); restoring++
            },
            // The next unseen part of the same list, its first row selected; nothing starts and the order is unchanged.
            reveal = shownList::reveal, scroll = { list.scrollToItem(it + offset) },
            // "cancel": the list and its selection close, as Back would close the screen.
            close = {
                actionJob?.cancel(); playWith = null; outcome = null; voiceWords.cancel(); platformOwner.retire()
                shownList.closed(); restoring++
            },
            choose = { shownList.choose(it); choose(it) }, key = ::focusKey, focus = { reveal.requestFocus() })
    }
    // The same words among Goldenage's pages, settings and help (baseline 248), through the one lookup typed words use.
    // A "go to" is checked only against the read made for this very search, by its token (baseline 248 C1): a read for
    // other words, or for the same words before, never counts. Only a successful read with no strong title (an empty
    // library has none) lets it open a place; an unreadable library never does.
    val local = rememberLocalLookup(words.orEmpty(), searchScope, wordsSession, wordsToken, settle = false) { occurrence ->
        val token = occurrence.evidence
        when (val read = snapshotFlow { readFor }.first { it?.token === token }?.read) {
            // The title check is its own charged match operation, after the wait for this search's read (baseline 277);
            // a full budget leaves it uncertain, exactly as an unreadable library does, and never opens a place.
            is SearchLibraryRead.Ready -> if (resultOrNull { LibraryBackgroundWork.run {
                    SearchInterpreter.isStrongTitle(occurrence.text, SearchPool(read.games))
                } } != false) TitleEvidence.MAYBE_A_TITLE else TitleEvidence.NOT_A_TITLE
            SearchLibraryRead.NoLibrary -> TitleEvidence.NOT_A_TITLE
            else -> TitleEvidence.MAYBE_A_TITLE
        }
    }
    val shell = LocalShellNavigation.current
    var refusedFor by remember { mutableStateOf<LocalOccurrence?>(null) }
    // Opens one row of the lookup shown now, only when the owner admits it against the state in force at this very
    // moment (baseline 248 C1): the same search, scope, hold and catalog, and no newer hold listening. The microphone
    // closes first and the hold's capture is revoked, so nothing heard can choose a game afterwards; the shell checks
    // the place again and opens nothing when it is gone.
    fun openLocal(row: LocalRow, answer: LocalAnswer) {
        val navigation = shell ?: return
        val talking = controller.talk.let { it is TalkState.Listening || it is TalkState.Finishing }
        val live = LocalLive(words.orEmpty(), searchScope, wordsSession, wordsToken, navigation.current(), talking)
        if (playWith != null || !visible || !local.admits(answer, live)) return
        platformOwner.abandonOpening()
        controller.cancel()
        choice = VoiceChoice.revoke(choice)
        val admitted = (LocalQueryAdmission.admit(live.text) as? LocalAdmission.Admitted)?.text
        if (!navigation.go(row.place, answer.occurrence.projection, admitted, true, searchScope)) {
            refusedFor = answer.occurrence
        }
    }
    // A hold's own exact "go to" opens its place once, as delivered; restored words only list it.
    val delivered = local.answer
    LaunchedEffect(delivered) {
        val answer = delivered ?: return@LaunchedEffect
        val goTo = answer.lookup as? LocalLookup.GoTo ?: return@LaunchedEffect
        if (answer.heard) openLocal(goTo.row, answer)
    }
    fun platformKey() = PlatformQueryKey(words.orEmpty(), searchScope,
        VoicePlatformSource(wordsToken, rereads, stops), configuration.locales.toLanguageTags(), platformOwner.turn)
    val platforms = rememberPlatformLookup(platformOwner, words.orEmpty(), searchScope, dataKey) {
        if (library != null) LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        else if (searchScope.games) dataPool.await(dataKey, ::readData)?.platforms
            ?: LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        // A physical Platforms read is charged by itself; the shared-input branch only awaits its charged producer. A full
        // budget fails the read, shown as unavailable with Retry.
        else LibraryBackgroundWork.run { withContext(Dispatchers.IO) { LibrarySearchInput.platforms(context.applicationContext) } }
    }
    fun platformCanOpen(): Boolean = visible && playWith == null && !holding &&
        controller.talk !is TalkState.Listening && controller.talk !is TalkState.Finishing &&
        !controller.talk.asking()
    fun openPlatform(answer: PlatformAnswer.Ready, row: PlatformMatch) {
        val navigation = shell ?: return
        if (!platformCanOpen() || !launcher.retireBeforeDispatch()) return
        val opening = platformOwner.begin(answer, row, platformKey()) ?: return
        controller.cancel(); holding = false; choice = VoiceChoice.revoke(choice)
        actionJob?.cancel()
        val capture = controller.captureRevision
        val originQuery = words
        val originScope = searchScope
        val job = workScope.launch {
            val checked = resultOrNull { withContext(Dispatchers.IO) {
                LibrarySearchInput.current(context.applicationContext, answer.proof, row.group)
            } }
            if (!platformOwner.current(opening, platformKey())) return@launch
            if (!platformCanOpen() || controller.captureRevision != capture) { platformOwner.abandon(opening); return@launch }
            val ready = checked as? LibraryPlatformRead.Ready
            if (ready == null) {
                platformOwner.refused(opening, if ((checked as? LibraryPlatformRead.Refused)?.reason == LibraryPlatformRefusal.CHANGED)
                    R.string.platform_search_stale else R.string.platform_search_unavailable)
                return@launch
            }
            val target = PlatformLibraryView(ready.summary.scope, LibraryPlatformFilter(row.group.platformId))
            if (navigation.goPlatform(target, originQuery, heard = true, originScope)) platformOwner.retire()
            else platformOwner.refused(opening)
        }
        platformOwner.attach(opening, job)
    }
    val section = LocalSection(local.lookup, typedGoTo = false,
        refused = refusedFor != null && refusedFor === local.occurrence,
        onOpen = { row -> local.answer?.let { openLocal(row, it) } },
        onSettings = { shell?.openSettings() }, onManual = { shell?.openManual() },
        platforms = PlatformSection(platforms, ::openPlatform, onRetry = { dataPool.retire(dataKey) }))
    // A different scope, chosen by its chip, is a new search occurrence at once (baseline 248 C2): before any effect
    // runs, the hold ends and its capture is revoked, the numbered list, card, play-with sheet and revealed row close,
    // the list and operation move on (so no focus move, return or late read acts), and the search gets a fresh token
    // with no heard session, so a scope change never acts by itself. The same scope again changes nothing.
    fun changeScope(next: LocalSearchScope) {
        if (next == searchScope) return
        if (launcher.retireBeforeDispatch()) actionJob?.cancel()
        platformOwner.abandonOpening()
        controller.cancel()
        holding = false
        choice = VoiceChoice.revoke(choice)
        outcome = null
        shownList.closed()
        playWith = null
        restoring++
        platformOwner.retire()
        voiceWords.changeScope(next)
    }
    var focusReturn by remember { mutableStateOf<VoiceFocusReturn?>(null) }
    LaunchedEffect(focusReturn) {
        val request = focusReturn ?: return@LaunchedEffect
        val owner = request.owner
        val game = request.game
        fun current() = focusReturn === request && listOwner() == owner && playWith == null && inList(game) &&
            launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!current() || input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        val index = (outcome as? VoiceOutcome.Results)?.all?.indexOfFirst { it.game.gameId == game.gameId } ?: -1
        if (index < 0) return@LaunchedEffect
        returnFocus(reveal, pageInput, request.since, launchWindow, launchHost, ::current,
            placed = { list.layoutInfo.visibleItemsInfo.any { it.index == index + 1 } },
            bringIntoView = { if (current()) list.scrollToItem(index + 1) })
    }
    coreAccess?.let { pending ->
        // The access grant has no voice/capture/launch privilege. The original query, scope and canonical game own it;
        // stop still cancels listening, old sheets and unsent launch work through the unchanged lifecycle observer.
        fun currentQuery() = coreAccess === pending && wordsToken === pending.query && searchScope == pending.scope && cardGame?.gameId == pending.selected &&
            (outcome as? VoiceOutcome.Results)?.all?.any {
                it.game.gameId == pending.sheet.game.gameId && it.game.platformId == pending.sheet.game.platformId
            } == true
        if (currentQuery()) androidx.compose.runtime.key(pending) {
            CoreAccessSelection(theme, pending.request, owns = {
                currentQuery() && launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }) { result ->
                if (currentQuery()) {
                    coreAccess = null
                    launchMessage = resources.getString(coreAccessMessage(result))
                }
            }
        } else LaunchedEffect(pending) { if (coreAccess === pending) coreAccess = null }
    }
    playWith?.let { sheet ->
        PlayWithSheet(theme, sheet.game.title, sheet.quick, sheet.state, sheet.window.press, onPick = { option ->
            if (!liveRoutes(sheet, input = true)) return@PlayWithSheet
            val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return@PlayWithSheet
            if (choices.options.none { it === option } || option.fingerprint == null) return@PlayWithSheet
            playWith = sheet.copy(state = LibraryPlayWithState.Review(choices, option,
                choices.initialScope, choices.preferences.askEveryTime))
        }, onConfirm = { confirmRoutes(sheet) }, onScope = { scope ->
            if (liveRoutes(sheet, input = true)) {
                (sheet.state as? LibraryPlayWithState.Review)?.let { playWith = sheet.copy(state = it.copy(scope = scope)) }
            }
        }, onAsk = {
            if (liveRoutes(sheet, input = true)) {
                (sheet.state as? LibraryPlayWithState.Review)?.let {
                    playWith = sheet.copy(state = it.copy(askEveryTime = !it.askEveryTime))
                }
            }
        }, onInputLost = { routesInputLost(sheet) }, onDismiss = {
            if (liveRoutes(sheet, input = true)) {
                if (launcher.retireBeforeDispatch()) actionJob?.cancel()
                coreAccess = null
                playWith = null
                val selected = cardGame?.takeIf { inList(it) } ?: sheet.game
                if (listOwner() == sheet.owner && inList(selected)) {
                    shownList.reveal(selected)
                    focusReturn = VoiceFocusReturn(sheet.owner, selected, pageInput.value)
                }
            }
        }, onRetry = {
            if (liveRoutes(sheet, input = true) && (sheet.state == LibraryPlayWithState.Unavailable ||
                sheet.state == LibraryPlayWithState.ChoiceChanged || sheet.state is LibraryPlayWithState.ChoiceFailed)) {
                actionJob?.cancel()
                val loading = openRoutes(sheet.game, sheet.quick, sheet.owner, sheet) ?: return@PlayWithSheet
                actionJob = workScope.launch { readRoutes(loading) }
            }
        }, onCoreAccess = { rendered, request -> requestCoreAccess(sheet, rendered, request) },
            providerContent = if (sheet.state !is LibraryPlayWithState.Provider &&
                (sheet.mixedProviders == null || sheet.state !is LibraryPlayWithState.Ready &&
                    sheet.state != LibraryPlayWithState.Unavailable)) null else { rendered ->
                val state = (sheet.state as? LibraryPlayWithState.Provider)?.value ?:
                    sheet.mixedProviders?.let { ProviderPlayWithState.Ready(it, hideLocal = true) } ?:
                    ProviderPlayWithState.Unavailable
                ProviderPlayWithBody(theme, state, rendered,
                    onPick = { token, option -> providerPick(sheet, token, option) },
                    onAsk = { token -> providerAsk(sheet, token) },
                    onConfirm = { token -> providerConfirm(sheet, token) },
                    onRead = { token ->
                        if (token === sheet.state && liveRoutes(sheet, input = true)) {
                            actionJob?.cancel()
                            val loading = openRoutes(sheet.game, sheet.quick, sheet.owner, sheet)
                            if (loading != null) actionJob = workScope.launch { readRoutes(loading) }
                        }
                    }, onResolve = { token -> providerConfirm(sheet, token, resolveOnly = true) })
            })
    }
    val onDevice = (talk as? TalkState.Listening)?.onDevice ?: (talk as? TalkState.Finishing)?.onDevice ?: true
    // The focused result's card replaces the talk control while results are shown (baseline 53 slice B); a hold that
    // starts from the card keeps it in place until the hold ends.
    val art = remember { GameArt.shared(context) }
    val firstResult = (outcome as? VoiceOutcome.Results)?.page?.results?.firstOrNull()?.game
    LaunchedEffect(firstResult) { shownList.follow(firstResult, holding) }
    val showCard = shownList.showsCard(holding, open, firstResult)
    val liveDown by rememberUpdatedState(::down)
    val cardHold: suspend PressGestureScope.() -> Unit = remember(renderedOwner, controller) {
        hold@{
            val owner = renderedOwner ?: return@hold
            if (listOwner() != owner || playWith != null || controller.talk is TalkState.Listening ||
                controller.talk is TalkState.Finishing) return@hold
            holding = true
            liveDown()
            val session = (controller.talk as? TalkState.Listening)?.session
            val captureRevision = controller.captureRevision
            var released = false
            try {
                released = tryAwaitRelease()
                if (session != null && (controller.talk as? TalkState.Listening)?.session == session) {
                    if (released && listOwner() == owner && playWith == null) controller.release() else controller.cancel()
                }
            } finally {
                if (!released && session != null && (controller.talk as? TalkState.Listening)?.session == session) controller.cancel()
                if (listOwner() == owner && controller.captureRevision == captureRevision) holding = false
            }
        }
    }
    // Y held while nothing on the screen is focused reaches the activity instead of a control (see MainActivity.unhandledY).
    val holdY by rememberUpdatedState<(Boolean) -> Unit> { pressed ->
        if (playWith != null) return@rememberUpdatedState
        if (pressed) { holding = showCard; down() } else { controller.release(); holding = false }
    }
    DisposableEffect(context) {
        val activity = context as? MainActivity
        val handler: (Boolean) -> Unit = { holdY(it) }
        activity?.unhandledY = handler
        onDispose { if (activity?.unhandledY === handler) activity.unhandledY = null }
    }
    EndsOnWithheldRelease { controller.release(); holding = false }

    val keys = Modifier.fillMaxSize().countsInput(pageInput).onKeyEvent {
        // Hold Y to search from anywhere on the screen, as the card's hint says; the talk control handles its own Y first.
        if (playWith != null) return@onKeyEvent false
        if (it.key != Key.ButtonY || !showCard && !holding) return@onKeyEvent false
        if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) { holding = true; down() }
        if (it.type == KeyEventType.KeyUp) { controller.release(); holding = false }
        true
    }
    // The two panels, laid out by the caller: the talk panel (or a chosen game's card in its place), then the results;
    // [stacked] keeps the talk panel to its content's height.
    @Composable fun VoicePanes(talkModifier: Modifier, cardModifier: Modifier, resultsModifier: Modifier, stacked: Boolean,
        scrollTalkTitle: Boolean = false) {
        val shown = cardGame
        // A question replaces the talk control and the hold hint, in compact type and buttons, so its answers are always in
        // view on the smallest screen without scrolling (INV-175; found on the Odin 2026-09-27: Use it sat below the fold).
        val question = talk == TalkState.NeedsPermission || talk == TalkState.NeedsNetworkChoice ||
            talk == TalkState.Unavailable(Unavailability.NetworkDeclined)
        if (showCard && shown != null) GameCard(theme, shown, art, open, cardHold, onPlay = { choose(shown) }, onMore = { more(shown) },
            modifier = cardModifier)
        else Pane(theme, stringResource(R.string.voice_title), talkModifier, fill = !stacked,
            scrollTitle = scrollTalkTitle, trailing = {
            // On by default; off stops Hold Y everywhere and never asks for the microphone (Doug 2026-09-28).
            Action(stringResource(if (voiceOn) R.string.voice_switch_on else R.string.voice_switch_off), theme, compact = true) {
                voiceOn = !voiceOn; VoiceSwitch.set(context, voiceOn)
            }
        }, actions = {
            when {
                question -> Unit
                open && onDevice -> Copy(stringResource(R.string.voice_let_go), theme, MetricRole.CAPTION, ColorRole.MUTED)
                open -> Copy(stringResource(R.string.voice_network_in_use), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                (outcome as? VoiceOutcome.Results)?.page?.totalMatches?.let { it > 0 } == true ->
                    Copy(stringResource(R.string.voice_choose_or_again), theme, MetricRole.CAPTION, ColorRole.MUTED)
                outcome != null -> Copy(stringResource(R.string.voice_again), theme, MetricRole.CAPTION, ColorRole.MUTED)
                else -> Copy(stringResource(R.string.voice_hold_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }) {
            if (!question) TalkButton(theme, open, ::down, controller::release, compact = stacked)
            when (talk) {
                TalkState.NeedsPermission, TalkState.NeedsNetworkChoice, TalkState.Unavailable(Unavailability.NetworkDeclined) ->
                    TalkQuestion(theme, talk, controller) { allowMicrophone(context, microphone, permission) }
                TalkState.Unavailable(Unavailability.NoRecognizer) -> Copy(stringResource(R.string.voice_no_recognizer), theme, color = ColorRole.ACCENT)
                TalkState.Unavailable(Unavailability.NoMicrophone) -> Copy(stringResource(R.string.voice_no_microphone), theme, color = ColorRole.ACCENT)
                TalkState.Unavailable(Unavailability.MicrophoneMuted) -> Copy(stringResource(R.string.voice_microphone_muted), theme, color = ColorRole.ACCENT)
                TalkState.Unavailable(Unavailability.MicrophoneUnknown) -> Copy(stringResource(R.string.voice_microphone_unknown), theme, color = ColorRole.ACCENT)
                TalkState.Unavailable(Unavailability.MicrophoneDisconnected) -> Copy(stringResource(R.string.voice_microphone_disconnected), theme, color = ColorRole.ACCENT)
                is TalkState.Failed -> Copy(stringResource(
                    when (talk.reason) {
                        TalkFailure.NoResult -> R.string.voice_no_result
                        TalkFailure.AudioError -> R.string.voice_audio_error
                        TalkFailure.RecognizerError -> R.string.voice_error
                    }
                ), theme, color = ColorRole.ACCENT)
                is TalkState.Heard -> Copy(stringResource(R.string.voice_you_said, talk.text), theme)
                else -> Copy(VoiceSteps.said(words, games), theme)
            }
        }
        // A row's touch or focus shows its card only on the list it was drawn for, with no Play with open.
        fun rowAdmitted(game: SearchGame) =
            playWith == null && listOwner() == renderedOwner && renderedOwner != null && inList(game)
        VoiceResultsPane(theme, outcome, resultsModifier, ::choose, launchMessage, ::more,
            onFocus = { shownList.focus(it, rowAdmitted(it)) }, primaryRow = showCard,
            selected = cardGame?.gameId, onSelect = { shownList.focus(it, rowAdmitted(it)) }, list, revealed, reveal,
            onLookUpDetails, local = section,
            scope = searchScope.takeIf { words != null }, onScope = ::changeScope)
    }
    val gap = theme.metric(MetricRole.GAP).dp
    // Reserve a results heading and two action rows before the shell measures its scrolling header (INV-571).
    // Text scaling and custom theme metrics remain authoritative; no alternate compact visual theme is introduced.
    val textRow = (theme.metric(MetricRole.BODY) * LocalDensity.current.fontScale * 1.5f).dp
    val actionRow = maxOf(theme.metric(MetricRole.ACTION).dp, textRow)
    val resultsFloor = maxOf(theme.metric(MetricRole.COMPACT).dp, textRow) + actionRow * 2 + gap * 4
    val reportFloor = LocalPageFloor.current
    val ordinaryFloor = theme.metric(MetricRole.ACTION).dp
    androidx.compose.runtime.DisposableEffect(reportFloor, ordinaryFloor) {
        onDispose { reportFloor(ordinaryFloor) }
    }
    // Narrower than {NARROW} (a phone held upright), the results go under the talk control so every result keeps room
    // to be reached and read (Doug's decision 27, October 12, 2026; INV-495): the talk panel only as tall as it needs,
    // the results the rest. Side by side, the two share the width.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        androidx.compose.runtime.SideEffect {
            reportFloor(if (maxWidth < NARROW) resultsFloor else ordinaryFloor)
        }
        val talkLimit = maxHeight * TALK_SHARE
        // A short stack scrolls as well as its bounded panels: the talk panel can move out of the way when results
        // take focus. Neither pane is squeezed below its controls just to keep both on screen (INV-571).
        if (maxWidth < NARROW && maxHeight < SHORT_VOICE) Column(keys.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            VoicePanes(Modifier.fillMaxWidth().heightIn(max = resultsFloor), Modifier.fillMaxWidth().height(resultsFloor),
                Modifier.fillMaxWidth().height(resultsFloor), stacked = true, scrollTalkTitle = true)
        }
        else if (maxWidth < NARROW) Column(keys, verticalArrangement = Arrangement.spacedBy(gap)) {
            VoicePanes(Modifier.fillMaxWidth().heightIn(max = talkLimit), Modifier.fillMaxWidth().weight(1f),
                Modifier.fillMaxWidth().weight(1f), stacked = true)
        }
        else Row(keys, horizontalArrangement = Arrangement.spacedBy(gap)) {
            val half = Modifier.weight(1f).fillMaxSize()
            VoicePanes(half, half, half, stacked = false)
        }
    }
}

/** The most of a narrow screen's height the talk panel takes; past it the panel scrolls (INV-495). */
private const val TALK_SHARE = 0.5f

/** Android's compact-height boundary; the available Voice viewport may be shorter still after shell chrome. */
private val SHORT_VOICE = 480.dp

/**
 * The Results panel: every match in one scrolling list, numbered through the list (Doug, 2026-09-27: "that whole list
 * should be scrollable as they are games"). The games list is the one thing that scrolls (INV-175); a selected game's
 * card is on the left, and its number stays its place in this list for choosing by number (INV-163).
 */
@Composable
internal fun VoiceResultsPane(theme: Theme, outcome: VoiceOutcome?,
    // Its place on the screen: half the width beside the talk panel, or the height under it when stacked (INV-495).
    modifier: Modifier = Modifier,
    onChoose: ((SearchGame) -> Unit)? = null, message: String? = null, onMore: ((SearchGame) -> Unit)? = null,
    onFocus: ((SearchGame) -> Unit)? = null, primaryRow: Boolean = false, selected: String? = null,
    onSelect: ((SearchGame) -> Unit)? = null, list: LazyListState? = null, revealedId: String? = null,
    reveal: FocusRequester? = null, onLookUp: (() -> Unit)? = null,
    // The same words' pages, settings and help (baseline 248): after the numbered games, unnumbered, never counted here.
    local: LocalSection? = null,
    // The search's scope and its chips (baseline 248 C1), shown while there are words; none by default.
    scope: LocalSearchScope? = null, onScope: ((LocalSearchScope) -> Unit)? = null) {
    val results = (outcome as? VoiceOutcome.Results)?.all
    val genreResult = outcome as? VoiceOutcome.Results
    val coverage = genreResult?.genres as? GenreSearchCoverage.Coverage.Counted
    val missingOnly = genreResult != null && coverage != null && coverage.missing > 0 &&
        coverage.missing == coverage.eligible && genreResult.all.isEmpty()
    Pane(theme, stringResource(R.string.voice_results), modifier, scroll = false, trailing = {
        if (!results.isNullOrEmpty()) Copy(pluralStringResource(R.plurals.voice_count, results.size,
            NumberFormat.getIntegerInstance().format(results.size)), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
    }) {
        if (missingOnly) {
            MissingGenrePane(theme, local) {
                if (scope != null && onScope != null) ScopeChips(theme, scope, onScope)
                val returned = if (requireNotNull(genreResult).returned)
                    stringResource(R.string.voice_returned) else null
                (message ?: returned)?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                genreDetails(theme, genreResult, onLookUp)
            }
            return@Pane
        }
        if (scope != null && onScope != null) ScopeChips(theme, scope, onScope)
        when (outcome) {
            is VoiceOutcome.Results -> {
                // Back from a game: said as such, never as a search the user made or the list they chose from.
                val returned = if (outcome.returned) stringResource(R.string.voice_returned) else null
                (message ?: returned)?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                // An unanswerable genre search is explained in place of "no games match", which would be untrue.
                val explained = genreDetails(theme, outcome, onLookUp)
                if (!explained) VoiceResults(outcome.all, outcome.page.query.heard, theme, onChoose, onMore, onFocus,
                    primaryRow, selected, onSelect, list, revealedId, reveal, local)
                else PlacesList(theme, local)
            }
            // Pages, settings and help need no game library: they are still listed when it is empty or unreadable.
            VoiceOutcome.NoLibrary -> {
                Copy(stringResource(R.string.voice_no_library), theme, color = ColorRole.ACCENT)
                PlacesList(theme, local)
            }
            VoiceOutcome.Unavailable -> {
                Copy(stringResource(R.string.voice_library_unavailable), theme, color = ColorRole.ACCENT)
                PlacesList(theme, local)
            }
            VoiceOutcome.ReturnMissing ->
                Copy(stringResource(R.string.voice_return_missing), theme, color = ColorRole.ACCENT)
            // No game search (nothing said yet, or a pages, settings or help scope): only the places found, if any.
            null -> if (local != null && local.entries.isNotEmpty()) PlacesList(theme, local)
                else Copy(stringResource(R.string.voice_results_later), theme, color = ColorRole.MUTED)
        }
    }
}

/** Scroll an oversized genre explanation while reserving one themed action for the separate local-results list. */
@Composable
private fun ColumnScope.MissingGenrePane(theme: Theme, local: LocalSection?,
    content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val reserve = if (local != null && local.entries.isNotEmpty())
            theme.metric(MetricRole.ACTION).dp + theme.tight() else 0.dp
        val explanationHeight = (maxHeight - reserve).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Column(Modifier.fillMaxWidth().heightIn(max = explanationHeight).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(theme.tight()), content = content)
            PlacesList(theme, local)
        }
    }
}

/** A local section's rows in their own lazy list, where there is no game list to follow (baseline 248). */
@Composable
private fun ColumnScope.PlacesList(theme: Theme, local: LocalSection?) {
    if (local == null || local.entries.isEmpty()) return
    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        localItems(theme, local)
    }
}

/**
 * What a genre search could not check (baseline 118; INV-332): when games in its scope have no genre details, says so
 * and how many, with Look up details beside the count when [onLookUp] is given. Says nothing for a title or system
 * search, an ambiguous library or complete genres. True when every game in scope lacks details and none matched: then
 * this explanation stands in place of "no games match".
 */
@Composable
private fun ColumnScope.genreDetails(theme: Theme, outcome: VoiceOutcome.Results, onLookUp: (() -> Unit)?): Boolean {
    val counted = outcome.genres as? GenreSearchCoverage.Coverage.Counted
    val missing = counted?.missing ?: 0
    if (missing == 0) return false
    val count = NumberFormat.getIntegerInstance().format(missing)
    val unknown = outcome.all.isEmpty() && missing == counted?.eligible
    if (unknown) {
        Copy(stringResource(R.string.voice_genre_none), theme, MetricRole.HEAD, weight = 600)
        Copy(pluralStringResource(R.plurals.voice_genre_all_missing, missing, count), theme)
    } else {
        Copy(pluralStringResource(R.plurals.voice_genre_some_missing, missing, count), theme, MetricRole.CAPTION,
            ColorRole.MUTED)
    }
    // Opens Settings only; nothing is fetched, scraped or signed in to from here.
    onLookUp?.let { Action(stringResource(R.string.voice_look_up_details), theme, compact = true, action = it) }
    return unknown
}

/**
 * VS-02 rows in [SearchMatcher] order, as one lazily drawn scrolling list; or, with no match, what was searched and what
 * to try. With [onSelect], a touch shows the game's card and the card plays it; a controller's A plays the highlighted
 * game, whose card already follows the highlight. Without it, choosing a row plays it.
 */
@Composable
internal fun ColumnScope.VoiceResults(results: List<SearchResult>, heard: String, theme: Theme, onChoose: ((SearchGame) -> Unit)? = null,
    onMore: ((SearchGame) -> Unit)? = null, onFocus: ((SearchGame) -> Unit)? = null, primaryRow: Boolean = false,
    selected: String? = null, onSelect: ((SearchGame) -> Unit)? = null, list: LazyListState? = null, revealedId: String? = null,
    reveal: FocusRequester? = null, local: LocalSection? = null) {
    if (results.isEmpty()) {
        // One list: what was searched scrolls with the places under it, so a short pane never leaves the places no
        // height (INV-495; baseline 568, where these lines above a separate list took all of a stacked pane).
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            item(key = "nomatch:head") { Copy(stringResource(R.string.voice_no_match), theme, MetricRole.HEAD, weight = 600) }
            item(key = "nomatch:line") { Copy(stringResource(R.string.voice_no_match_line, heard), theme) }
            local?.let { localItems(theme, it) }
        }
        return
    }
    val numbers = NumberFormat.getIntegerInstance()
    val input = LocalInputModeManager.current
    // The screen's own list state when it reveals rows by voice ("more"); a list of its own otherwise.
    val own = rememberLazyListState()
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list ?: own, verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        item(key = "games:header") {
            Copy(stringResource(R.string.search_group_games, numbers.format(results.size)), theme,
                MetricRole.CAPTION, ColorRole.FOCUS, weight = 600)
        }
        itemsIndexed(results, key = { _, r -> r.game.gameId }) { i, result ->
            val game = result.game
            val releaseName = releaseSelectionName(GameTitles.release(game.title, game.title), result.number.toLong())
            val press: (() -> Unit)? = onChoose?.let { choose -> {
                if (onSelect == null || input.inputMode == InputMode.Keyboard) choose(game) else onSelect(game)
            } }
            // The row "more" revealed takes a controller's focus; the wrapper adds no size or look of its own.
            Box(if (reveal != null && game.gameId == revealedId) Modifier.focusRequester(reveal) else Modifier) {
                // With the card shown, the first result is where a controller user's first D-pad press lands.
                InsetRow(theme, onClick = press, onMore = onMore?.let { { it(game) } },
                    onFocused = onFocus?.let { { it(game) } }, primary = primaryRow && i == 0, selected = game.gameId == selected) {
                    Copy(numbers.format(result.number), theme, color = ColorRole.ACCENT, weight = 600)
                    // Title and system share the available width; a long system never crowds out the title (118 C3).
                    Column(Modifier.weight(1f).semantics { contentDescription = releaseName }) {
                        // The column's own finite width for the title's text and paragraph alike (118 C5).
                        Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                            Copy(game.title, theme, maxLines = 2)
                        }
                        Copy(SearchLibrary.systemName(game.platformId), theme, MetricRole.CAPTION, ColorRole.MUTED,
                            maxLines = 1)
                    }
                }
            }
        }
        // After every game row, so a game's number and "more" keep their places in the list (VoiceChoice, INV-163).
        local?.let { localItems(theme, it) }
    }
}

/**
 * Hold to talk: touch and hold, or hold Y on a controller while it has focus. The control keeps one accessible name while
 * its label changes to Listening, so it is the same control throughout a hold.
 */
/**
 * The microphone and network questions, in compact type with their answers wrapping, so they are always in view on the
 * smallest screen (INV-44, INV-175). Shared by Voice search and the game browser so both ask the same way. [allow] opens
 * the permission request, or the app's settings page once Android has stopped asking (INV-164).
 */
@Composable
internal fun ColumnScope.TalkQuestion(theme: Theme, talk: TalkState, controller: VoiceController, allow: () -> Unit) {
    val scope = rememberCoroutineScope()
    // The answer to the network question: remembering the approval, and whether it failed (baseline 417, INV-869).
    val answer = remember(controller) { NetworkApprovalAnswer() }
    val promptWindow = LocalWindowInfo.current
    val promptView = LocalView.current
    val promptLifecycle = LocalLifecycleOwner.current.lifecycle
    fun ownsQuestion() = controller.talk == talk && promptWindow.isWindowFocused && promptView.hasWindowFocus() &&
        promptLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    if (talk == TalkState.NeedsPermission) {
        Copy(stringResource(R.string.voice_unavailable), theme, weight = 600)
        Copy(stringResource(R.string.voice_permission_off), theme, MetricRole.CAPTION)
        Copy(stringResource(R.string.voice_only_listens), theme, MetricRole.CAPTION, ColorRole.MUTED)
        // Android 11+'s "Only this time" is taken back whenever a game starts, so the question came back again and again
        // (Doug on the Odin 2026-09-28: "I was constantly prompted to accept"); "While using the app" is asked once.
        Copy(stringResource(R.string.voice_choose_while_using), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.voice_allow), theme, primary = true, compact = true, action = allow)
            Action(stringResource(R.string.voice_not_now), theme, compact = true) { controller.dismiss() }
        }
        return
    }
    val refusalRes = when (talk) {
        TalkState.Unavailable(Unavailability.NoMicrophone) -> R.string.voice_no_microphone
        TalkState.Unavailable(Unavailability.MicrophoneMuted) -> R.string.voice_microphone_muted
        TalkState.Unavailable(Unavailability.MicrophoneUnknown) -> R.string.voice_microphone_unknown
        TalkState.Unavailable(Unavailability.MicrophoneDisconnected) -> R.string.voice_microphone_disconnected
        TalkState.Failed(TalkFailure.AudioError) -> R.string.voice_audio_error
        else -> null
    }
    if (refusalRes != null) {
        Copy(stringResource(R.string.voice_unavailable), theme, weight = 600)
        Copy(stringResource(refusalRes), theme, MetricRole.CAPTION)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.voice_not_now), theme, compact = true) { controller.dismiss() }
        }
        return
    }
    // Declined before: that answer takes the heading's place, so the longer form still fits (INV-175).
    if (talk != TalkState.NeedsNetworkChoice) Copy(stringResource(R.string.voice_network_declined), theme, color = ColorRole.ACCENT, weight = 600)
    else Copy(stringResource(R.string.voice_network_title), theme, weight = 600)
    Copy(stringResource(R.string.voice_network_body), theme, MetricRole.CAPTION)
    if (answer.remembering) Copy(stringResource(R.string.voice417_remembering), theme, color = ColorRole.ACCENT)
    if (answer.failed) Copy(stringResource(R.string.voice417_remember_failed), theme, color = ColorRole.ACCENT)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Action(stringResource(R.string.voice_network_use), theme, primary = true, compact = true) {
            if (answer.approve(ownsQuestion())) {
                scope.launch {
                    try {
                        val remembered = controller.rememberNetworkApproval()
                        if (answer.remembered(remembered, ownsQuestion())) controller.dismiss()
                    } finally { answer.ended() }
                }
            }
        }
        Action(stringResource(R.string.voice_not_now), theme, compact = true) {
            if (answer.canAnswer(ownsQuestion())) { controller.choice = NetworkChoice.Declined; controller.dismiss() }
        }
    }
}

/** Whether [talk] is a question or refusal the screen must answer or explain before listening. */
internal fun TalkState.asking() = this == TalkState.NeedsPermission || this == TalkState.NeedsNetworkChoice ||
    this == TalkState.Unavailable(Unavailability.NetworkDeclined) ||
    this == TalkState.Unavailable(Unavailability.NoMicrophone) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneMuted) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneUnknown) ||
    this == TalkState.Unavailable(Unavailability.MicrophoneDisconnected) ||
    this == TalkState.Failed(TalkFailure.AudioError)

/**
 * Hold-to-talk for a screen with its own search (the game browser, baseline 55 slice B): the same talk session, permission
 * request and lifecycle as Voice search; what is heard goes to [onHeard]. Y held while no control took the key reaches it
 * through MainActivity.unhandledY. The microphone closes on release, after 10 seconds, or when the screen or app goes.
 */
internal class TalkHold(val controller: VoiceController, val down: () -> Unit, val allow: () -> Unit)

/**
 * Android's microphone permission request for a hold-to-talk screen: granted, the question goes; refused, [microphone]
 * learns whether Android still asks (INV-164).
 */
@Composable
private fun rememberMicrophonePermission(controller: VoiceController, microphone: MicrophoneAccess):
    androidx.activity.result.ActivityResultLauncher<String> {
    val context = LocalContext.current
    return rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.dismiss()
        else microphone.refused(
            (context as? ComponentActivity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
    }
}

/** Allow: Android's question, or the app's own settings page once Android has stopped asking (INV-164). */
private fun allowMicrophone(context: android.content.Context, microphone: MicrophoneAccess,
    permission: androidx.activity.result.ActivityResultLauncher<String>) {
    if (microphone.blocked) {
        CompanionLaunches.start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)))
    } else {
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/**
 * Wiring-test hooks for the shell's own holds (baseline 537): the permission check, recognizer lookup and input check,
 * an effect sink in place of the recognizer, and [onController], which hands a test each hold's controller so final
 * words go through its own session check (INV-163), as VoiceScreen's hooks already allow. Production passes none.
 */
internal class TalkHooks(val permitted: () -> Boolean, val recognizer: () -> Recognizer, val input: () -> VoiceInput,
    val effects: (TalkEffect) -> Unit, val onController: (VoiceController) -> Unit)

@Composable
internal fun rememberTalkHold(
    clock: () -> Long = SystemClock::elapsedRealtime,
    // Wiring-test hooks only: the real permission check, recognizer lookup and recognizer by default.
    permittedCheck: (() -> Boolean)? = null,
    recognizerCheck: (() -> Recognizer)? = null,
    inputCheck: (() -> VoiceInput)? = null,
    observer: AudioDeviceObserver = DefaultAudioDeviceObserver,
    effects: ((TalkEffect) -> Unit)? = null,
    // Retire the caller's pending navigation synchronously on every press route, including unhandled Y.
    beforePress: () -> Unit = {},
    // Live modal admission belongs to the calling page; default callers retain existing capture behavior.
    enabled: () -> Boolean = { true },
    onHeard: (String) -> Unit,
): TalkHold {
    val context = LocalContext.current
    val controller = remember { VoiceController(context.applicationContext, clock, effects, inputCheck) }
    val currentBeforePress by rememberUpdatedState(beforePress)
    val currentEnabled by rememberUpdatedState(enabled)
    val microphone = remember { MicrophoneAccess() }
    val permission = rememberMicrophonePermission(controller, microphone)
    val allow = allow@{
        if (!currentEnabled()) return@allow
        allowMicrophone(context, microphone, permission)
    }
    val down = down@{
        if (!currentEnabled()) return@down
        if (!VoiceSwitch.on(context)) return@down
        currentBeforePress()
        val permitted = permittedCheck?.invoke() ?: (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val input = inputCheck?.invoke() ?: microphone.input { VoiceInputCapability.check(context) }
        controller.press(permitted, recognizerCheck?.invoke() ?: VoiceCapture.available(context), input)
        if (controller.talk == TalkState.NeedsPermission && microphone.askOnce()) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    DisposableEffect(controller, observer) {
        val lifecycle = (context as? ComponentActivity)?.lifecycle
        var observing = false
        val listener = object : AudioDeviceListener {
            override fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicRemoved = devices.any { it.isEligibleMicrophone }
                if (hasMicRemoved && (controller.talk is TalkState.Listening || controller.talk is TalkState.Finishing)) {
                    val input = inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    controller.disconnectMicrophone(MicrophoneAccess.lostReason(input))
                }
            }
            override fun onAudioDevicesAdded(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicAdded = devices.any { it.isEligibleMicrophone }
                if (hasMicAdded && MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
        }
        fun registerCallback() {
            val result = microphone.register { observer.register(context, listener) } ?: return
            observing = result
            if (!result) controller.supervisionFailed()
        }
        fun unregisterCallback() {
            observing = false
            microphone.unregister { observer.unregister(context, listener) }
        }
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) {
            registerCallback()
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                registerCallback()
                if (MicrophoneAccess.liftsOnRecheck(controller.talk) {
                        inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    }) controller.dismiss()
            }
            if (event == Lifecycle.Event.ON_STOP) {
                controller.cancel()
                unregisterCallback()
            }
        }
        lifecycle?.addObserver(lifecycleObserver)
        onDispose {
            lifecycle?.removeObserver(lifecycleObserver)
            unregisterCallback()
            controller.cancel()
            controller.capture.close()
        }
    }
    val talk = controller.talk
    val open = talk is TalkState.Listening || talk is TalkState.Finishing
    LaunchedEffect(open) { while (open) { delay(100); controller.tick() } }
    val heard by rememberUpdatedState(onHeard)
    val globalCommand by rememberUpdatedState(LocalGlobalVoiceCommand.current)
    LaunchedEffect(talk) {
        if (talk is TalkState.Heard && currentEnabled() && globalCommand?.invoke(talk.text) != true) heard(talk.text)
    }
    val hold = remember(controller) { TalkHold(controller, down, allow) }
    DisposableEffect(context) {
        val activity = context as? MainActivity
        val handler: (Boolean) -> Unit = { pressed -> if (pressed) hold.down() else controller.release() }
        activity?.unhandledY = handler
        // A retiring page must not clear the next page's capture subscription.
        onDispose { if (activity?.unhandledY === handler) activity.unhandledY = null }
    }
    EndsOnWithheldRelease { controller.release() }
    return hold
}

@Composable
private fun TalkButton(theme: Theme, listening: Boolean, down: () -> Unit, up: () -> Unit, compact: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    val name = stringResource(R.string.voice_hold)
    val ink = theme.ink(if (focused || listening) ColorRole.FOCUS else ColorRole.ACCENT)
    val label = if (listening) ColorRole.FOCUS else ColorRole.TEXT
    Box(
        // Stacked on a narrow screen it is one action tall, as the approved design shows, leaving the results the room.
        Modifier.fillMaxWidth().defaultMinSize(minHeight = (theme.metric(MetricRole.ACTION) * if (compact) 1 else 2).dp)
            .border(theme.metric(MetricRole.OUTLINE).dp, ink, RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .primaryFocus(LocalPrimary.current)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent {
                if (it.key != Key.ButtonY) return@onKeyEvent false
                if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) down()
                if (it.type == KeyEventType.KeyUp) up()
                true
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onPress = { down(); tryAwaitRelease(); up() }) }
            .semantics { role = Role.Button; contentDescription = name }
            .padding(theme.metric(MetricRole.GAP).dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(theme.metric(MetricRole.COMPACT).dp).border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(label), CircleShape),
                contentAlignment = Alignment.Center) { Copy(stringResource(R.string.voice_y), theme, color = label, weight = 600) }
            Copy(stringResource(if (listening) R.string.voice_listening else R.string.voice_hold), theme, MetricRole.HEAD, label, weight = 600)
        }
    }
}

/** The return surface recorded with a launch from voice results (IMPLEMENTATION-BASELINE-52). */
internal const val RETURN_VOICE = "voice"

/**
 * What the user reads after choosing a game. A sent game needs no message (the emulator is in front); a refusal says what
 * happened and whose it was, never blaming Goldenage for the emulator (INV-177), never claiming the game ran (INV-18).
 */
internal fun launchMessage(resources: Resources, outcome: LaunchOutcome, system: String): String? = when (outcome) {
    is LaunchOutcome.NeedsChoice -> resources.getString(R.string.play_with_title, system)
    is LaunchOutcome.Sent -> if (outcome.returnRecorded) null
        else resources.getString(R.string.launch_return_not_recorded, outcome.emulator)
    LaunchOutcome.Busy -> null
    is LaunchOutcome.Refused -> when (outcome.reason) {
        LaunchOutcome.Reason.NoEmulator -> resources.getString(R.string.launch_no_emulator, system)
        LaunchOutcome.Reason.CoreMissing -> outcome.emulator?.let { resources.getString(R.string.launch1154_core_missing, system, it) }
            ?: resources.getString(R.string.launch280_core_missing)
        LaunchOutcome.Reason.CoreUnknown -> resources.getString(R.string.launch280_core_unknown)
        LaunchOutcome.Reason.NotInLibrary -> resources.getString(R.string.launch_not_in_library)
        LaunchOutcome.Reason.FolderUnavailable -> resources.getString(R.string.launch_folder_unavailable)
        LaunchOutcome.Reason.ShareAway -> resources.getString(R.string.smb_play_share_away)
        LaunchOutcome.Reason.EmulatorRefused -> resources.getString(R.string.launch_refused, outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsDeviceStorage -> resources.getString(R.string.launch_needs_device_storage, outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsTitleFolder -> resources.getString(R.string.launch_needs_title_folder,
            outcome.emulator ?: system)
        LaunchOutcome.Reason.NeedsEmulatorPackage -> resources.getString(R.string.launch_needs_emulator_package)
        LaunchOutcome.Reason.NeedsSymbianLaunchFile -> resources.getString(R.string.launch_needs_symbian_file)
        LaunchOutcome.Reason.NeedsConvertedJava -> resources.getString(R.string.launch_needs_converted_java)
        LaunchOutcome.Reason.NeedsJavaJar -> resources.getString(R.string.launch_needs_java_jar)
        LaunchOutcome.Reason.NeedsPandaLibrary -> resources.getString(R.string.launch_needs_panda_library)
        LaunchOutcome.Reason.NeedsNativeTarget -> resources.getString(R.string.launch_needs_native_target)
        LaunchOutcome.Reason.NeedsPs3Folder -> resources.getString(R.string.launch_needs_ps3_folder)
        LaunchOutcome.Reason.Unavailable -> resources.getString(R.string.launch_unavailable)
        LaunchOutcome.Reason.UnsupportedFormat -> formatMessage(resources, outcome.emulator ?: system, outcome.format)
        LaunchOutcome.Reason.Encrypted -> resources.getString(R.string.launch1103_encrypted, outcome.emulator ?: system)
        LaunchOutcome.Reason.TimedOut -> resources.getString(R.string.launch503_timed_out)
        LaunchOutcome.Reason.FileMissing -> resources.getString(R.string.launch504_file_missing)
        LaunchOutcome.Reason.Incomplete -> resources.getString(R.string.launch516_incomplete)
        LaunchOutcome.Reason.GraphicsPaused -> resources.getString(R.string.graphics550_play_paused, outcome.emulator ?: "")
        // The file the core needs, by name; never where to get one (INV-630; Doug, 2026-10-28).
        LaunchOutcome.Reason.BiosMissing -> resources.getString(
            if (outcome.format.orEmpty().contains(", ")) R.string.bios1050_missing_one_of else R.string.bios1050_missing,
            outcome.emulator.orEmpty(), outcome.format.orEmpty())
    }
}

/** An emulator that cannot open a file type, and the next step: extract an archive, or use another emulator (INV-13). */
internal fun formatMessage(resources: Resources, emulator: String, format: String?): String = when {
    format == null -> resources.getString(R.string.launch_unavailable)
    format in com.goldenageretro.launcher.launch.RouteFormats.ARCHIVES ->
        resources.getString(R.string.launch498_cannot_open_archive, emulator, format)
    else -> resources.getString(R.string.launch498_cannot_open, emulator, format)
}

/** A rendered Voice game list's authority; its opaque search token and stop epoch prevent reuse after replacement. */
private data class VoiceGameOwner(val occurrence: Long, val token: Any, val scope: LocalSearchScope, val stops: Int)

/** Each modal dismissal owns a distinct focus request, even for the same list and game (baseline251 root C3). */
private class VoiceFocusReturn(val owner: Any, val game: SearchGame, val since: Long)

/** One dialog window across its state transitions; Back retains the rendering it began under. */
private class VoiceSheetWindow {
    var rendering: Any = Any()
    val press = DialogPress { rendering }
}

/** A memory-only opening with exact list/capture authority; each state transition retires its old rendering. */
private class VoiceCoreAccess(val sheet: VoicePlayWith, val request: RetroArchCoreAccessRequest,
    val query: Any, val scope: LocalSearchScope, val selected: String?)

private data class VoicePlayWith(val game: SearchGame, val state: LibraryPlayWithState, val quick: Boolean,
    val owner: Any, val capture: Long, val window: VoiceSheetWindow = VoiceSheetWindow(),
    val mixedProviders: ProviderPlayOptions? = null,
    val mixedCommand: com.goldenageretro.persistence.MixedLaunchChoiceCommand? = null,
    val initial: RouteChoices? = null) {
    init { window.rendering = state }
}

/** The same guarded Play with content as Library, inside Voice's own input window (baseline264). */
@Composable
private fun PlayWithSheet(theme: Theme, title: String, quick: Boolean, state: LibraryPlayWithState, press: DialogPress,
    onPick: (RouteOption) -> Unit, onConfirm: () -> Unit, onScope: (LaunchChoiceScope) -> Unit, onAsk: () -> Unit,
    onInputLost: () -> Unit, onDismiss: () -> Unit, onRetry: () -> Unit,
    onCoreAccess: ((Any, RetroArchCoreAccessRequest) -> Unit)? = null,
    providerContent: (@Composable (Any) -> Unit)? = null) {
    val rendered: Any = state
    val close = remember(press) { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = {
        if (press.token(rendered) === rendered) onDismiss()
    }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        LibraryDialogInput(press, onInputLost)
        val host = LocalView.current
        fun admit(token: Any, action: () -> Unit) { if (token === rendered && host.hasWindowFocus()) action() }
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxWidth().padding(horizontal = theme.metric(MetricRole.PADDING).dp)
        ) {
            val pinTitle = maxHeight >= PINNED_TITLE_ROOM * LocalDensity.current.fontScale
            val heading: @Composable () -> Unit = {
                Copy(stringResource(R.string.play_with_title, title), theme, color = ColorRole.ACCENT, weight = 600, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .themedSurface(theme)
                .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (pinTitle) heading()
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    if (!pinTitle) heading()
                    if (quick) Copy(stringResource(R.string.play_with_quick), theme)
                    if (state !is LibraryPlayWithState.Provider || providerContent == null) PlayWithBody(theme, state, rendered,
                        onPick = { token, option -> admit(token) { onPick(option) } },
                        onConfirm = { token -> admit(token, onConfirm) },
                        onScope = { token, scope -> admit(token) { onScope(scope) } },
                        onAsk = { token -> admit(token, onAsk) },
                        onRetryRead = { token -> admit(token, onRetry) },
                        onCoreAccess = onCoreAccess?.let { access -> { token, request -> admit(token) { access(token, request) } } })
                    providerContent?.invoke(rendered)
                }
                OwnedAction(stringResource(R.string.view_close), theme, rendered, modifier = Modifier.focusRequester(close)) {
                    admit(it, onDismiss)
                }
            }
        }
        LaunchedEffect(press) { com.goldenageretro.launcher.apps.focusIfPossible(close) }
    }
}


/**
 * Voice search's own on/off, kept on the device (Doug 2026-09-28: "they can go to setting to turn it off if they want").
 * On unless the user turns it off; off, Hold Y does nothing anywhere and the microphone is never asked for.
 */
internal object VoiceSwitch {
    private const val FILE = "voice-off"

    fun on(context: android.content.Context): Boolean = !java.io.File(context.filesDir, FILE).exists()

    fun set(context: android.content.Context, on: Boolean) {
        val file = java.io.File(context.filesDir, FILE)
        try { if (on) file.delete() else file.createNewFile() } catch (_: java.io.IOException) { /* stays as it was; the switch shows it */ }
    }
}

/** Exact current voice dataset key; words themselves never become a stored/logged preparation key. */
private data class VoicePlatformSource(val token: Any, val rereads: Int, val stops: Int)
private data class VoiceSearchData(val games: SearchLibraryRead, val platforms: LibraryPlatformRead,
    val effective: LibraryEffectiveVoiceRead.Ready? = null)
