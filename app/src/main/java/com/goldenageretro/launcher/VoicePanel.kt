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
