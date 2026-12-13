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
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.gestures.PressGestureScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchPool
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voice search in concept R001's two panels (IMPLEMENTATION-BASELINE-50; VS-01/02/04): the talk control and what was
 * heard on the left, the results on the right, four to a page. Delegates mutable screen state to
 * [VoiceScreenViewModel], route/launch coordination to [VoicePlayWithController], and side effects to [VoiceEffects].
 */
@Composable
internal fun VoiceScreen(
    theme: Theme,
    clock: () -> Long = SystemClock::elapsedRealtime,
    permittedCheck: (() -> Boolean)? = null,
    recognizerCheck: (() -> Recognizer)? = null,
    inputCheck: (() -> VoiceInput)? = null,
    observer: AudioDeviceObserver = DefaultAudioDeviceObserver,
    effects: ((TalkEffect) -> Unit)? = null,
    restoreQuery: String? = null,
    returned: VoiceReturn? = null,
    library: (suspend () -> SearchLibraryRead)? = null,
    onChosen: ((SearchGame, String?) -> Unit)? = null,
    onController: ((VoiceController) -> Unit)? = null,
    onLookUpDetails: (() -> Unit)? = null,
    restoreScope: LocalSearchScope? = null,
    restoreRequest: LocalReturn? = null,
    onRestoreTaken: (LocalReturn) -> Unit = {},
    effectiveMatched: suspend () -> Unit = {},
    gameLauncher: GameLauncher? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val launchHost = LocalView.current
    val launchLifecycle = LocalLifecycleOwner.current.lifecycle
    val launchWindow = LocalWindowInfo.current
    val input = LocalInputModeManager.current
    val shell = LocalShellNavigation.current
    val workScope = rememberCoroutineScope()

    val pageInput = remember { InputTurn() }
    val controller = remember { VoiceController(context.applicationContext, clock, effects, inputCheck) }
    val platformOwner = remember { PlatformSearchOwner() }
    val dataPool = remember { OwnedPreparation<VoicePlatformSource, VoiceSearchData>(workScope) }
    val ownedLauncher = remember(gameLauncher) { if (gameLauncher == null) GameLauncher.open(context) else null }
    DisposableEffect(ownedLauncher) { onDispose { ownedLauncher?.close() } }
    val launcher = gameLauncher ?: checkNotNull(ownedLauncher) { "Owned GameLauncher expected when none supplied" }
    val mixedRoutes = remember(context) { MixedGameRoutes(context) }
    val providerChoices = remember(context) { ProviderPlayWithStore(context) }
    val providerPlay = remember(context, launchLifecycle) {
        UnifiedProviderPlay(context) { launchLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }
    LaunchedEffect(controller) { onController?.invoke(controller) }

    val initialVoiceOn = remember(context) { VoiceSwitch.on(context) }
    val vm = rememberScreenViewModel(
        modelClass = VoiceScreenViewModel::class.java,
        factory = { VoiceScreenViewModel.factory(initialVoiceOn) },
        onAttach = { it.syncEntryIfNeeded(initialVoiceOn) },
        resetOnExit = VoiceScreenViewModel::resetForExit,
    )
    val uiState by vm.state.collectAsState()
    val microphone = remember { MicrophoneAccess() }
    val permission = rememberMicrophonePermission(controller, microphone)
    val shownList = remember { VoiceShownList() }
    val run = remember { VoiceScreenRun(launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    remember(launchLifecycle) {
        run.apply { rehosted(launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    }
    val voiceWords = remember {
        VoiceSearchWords(
            if (restoreRequest != null) restoreRequest.query else restoreQuery,
            restoreRequest?.scope ?: restoreScope ?: LocalSearchScope.ALL,
        )
    }
    val dataKey = remember(voiceWords.token, run.rereads, run.stops) {
        VoicePlatformSource(voiceWords.token, run.rereads, run.stops)
    }
    DisposableEffect(dataPool, dataKey) { onDispose { dataPool.retire(dataKey) } }

    fun permitted() = permittedCheck?.invoke()
        ?: (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    fun shown(): ShownResults? = VoiceSteps.shown(vm.current.outcome, shownList.occurrence, shownList.card?.gameId)
    fun listOwner(): VoiceGameOwner? =
        if (run.visible && voiceWords.scope.games && vm.current.outcome is VoiceOutcome.Results) {
            VoiceGameOwner(shownList.occurrence, voiceWords.token, voiceWords.scope, run.stops)
        } else null
    val renderedOwner = listOwner()

    val playWithHost = VoicePlayWithHost(
        vm = vm, controller = controller, platformOwner = platformOwner, launcher = launcher,
        mixedRoutes = mixedRoutes, providerChoices = providerChoices, providerPlay = providerPlay,
        workScope = workScope, resources = resources, launchHost = launchHost, launchLifecycle = launchLifecycle,
        shownList = shownList, pageInput = pageInput, onChosen = onChosen, listOwner = ::listOwner,
        renderedOwner = { renderedOwner }, wordsToken = { voiceWords.token }, searchScope = { voiceWords.scope },
        cardGame = { shownList.card },
    )
    val playWithController = remember(launcher, mixedRoutes, providerChoices, providerPlay) {
        VoicePlayWithController(playWithHost)
    }
    SideEffect { playWithController.host = playWithHost }

    val talk = controller.talk
    val open = talk is TalkState.Listening || talk is TalkState.Finishing
    fun down() {
        if (!run.visible || vm.current.playWith != null || !VoiceSwitch.on(context)) return
        platformOwner.abandonOpening()
        val before = controller.talk
        val voiceInput = inputCheck?.invoke() ?: microphone.input { VoiceInputCapability.check(context) }
        controller.press(permitted(), recognizerCheck?.invoke() ?: VoiceCapture.available(context), voiceInput)
        val listening = controller.talk as? TalkState.Listening
        if (listening != null && before !is TalkState.Listening && before !is TalkState.Finishing) {
            vm.beginChoice(listening.session, shown())
        }
        if (controller.talk == TalkState.NeedsPermission && microphone.askOnce()) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    VoiceAudioAndLifecycleEffects(
        context = context, controller = controller, launchLifecycle = launchLifecycle, observer = observer,
        inputCheck = inputCheck, microphone = microphone, run = run, launcher = launcher, vm = vm,
        playWithController = playWithController, open = open,
    )

    val list = rememberLazyListState()
    val reveal = remember { FocusRequester() }
    val pool = remember(uiState.games) { SearchPool(uiState.games) }
    fun focusKey() = FocusKey(
        shownList.occurrence, vm.current.restoring, shownList.card?.gameId, input.inputMode == InputMode.Keyboard,
    )
    suspend fun readData(): VoiceSearchData = LibraryBackgroundWork.run {
        EffectiveVoiceSearch.read(context.applicationContext).let { VoiceSearchData(it.games, it.platforms, it.input) }
    }
    suspend fun readLibrary(): SearchLibraryRead = library?.invoke() ?: try {
        LibraryBackgroundWork.run { withContext(Dispatchers.IO) { EffectiveVoiceSearch.read(context.applicationContext).games } }
    } catch (_: LibraryBackgroundBusyException) { SearchLibraryRead.Unavailable }

    val local = rememberLocalLookup(
        voiceWords.words.orEmpty(), voiceWords.scope, voiceWords.session, voiceWords.token, settle = false,
    ) { occ ->
        val token = occ.evidence
        val stops = run.stops
        val source = snapshotFlow { voiceWords.readFor }.first { it?.token === token }
        fun current() = run.visible && run.stops == stops && voiceWords.token === token && voiceWords.readFor === source
        when (val read = source?.read) {
            is SearchLibraryRead.Ready -> libraryTitleEvidence(::current) {
                SearchInterpreter.isStrongTitle(occ.text, SearchPool(read.games))
            }
            SearchLibraryRead.NoLibrary -> if (current()) TitleEvidence.NOT_A_TITLE else TitleEvidence.MAYBE_A_TITLE
            else -> TitleEvidence.MAYBE_A_TITLE
        }
    }
    fun openLocal(row: LocalRow, answer: LocalAnswer) {
        val navigation = shell ?: return
        val talking = controller.talk is TalkState.Listening || controller.talk is TalkState.Finishing
        val live = LocalLive(
            voiceWords.words.orEmpty(), voiceWords.scope, voiceWords.session,
            voiceWords.token, navigation.current(), talking,
        )
        if (vm.current.playWith != null || !run.visible || !local.admits(answer, live)) return
        platformOwner.abandonOpening(); controller.cancel(); vm.revokeChoice()
        val admitted = (LocalQueryAdmission.admit(live.text) as? LocalAdmission.Admitted)?.text
        if (!navigation.go(row.place, answer.occurrence.projection, admitted, true, voiceWords.scope)) {
            vm.setRefusedFor(answer.occurrence)
        }
    }

    VoiceSearchAndRestoreEffects(
        context = context, vm = vm, uiState = uiState, controller = controller, voiceWords = voiceWords,
        shownList = shownList, run = run, launcher = launcher, platformOwner = platformOwner,
        playWithController = playWithController, dataPool = dataPool, dataKey = dataKey, list = list,
        reveal = reveal, pool = pool, pageInput = pageInput, input = input, launchWindow = launchWindow,
        launchHost = launchHost, launchLifecycle = launchLifecycle, library = library,
        effectiveMatched = effectiveMatched, restoreRequest = restoreRequest, returned = returned,
        delivered = local.answer, readData = ::readData, readLibrary = ::readLibrary, shown = ::shown,
        focusKey = ::focusKey, listOwner = ::listOwner, onRestoreTaken = onRestoreTaken,
        onChooseGame = playWithController::choose, onOpenLocal = ::openLocal,
    )

    val section = rememberVoiceLocalSection(
        context = context, configuration = configuration, workScope = workScope, shell = shell, vm = vm,
        controller = controller, voiceWords = voiceWords, run = run, launcher = launcher,
        platformOwner = platformOwner, playWithController = playWithController, dataPool = dataPool,
        dataKey = dataKey, library = library, local = local, refusedFor = uiState.refusedFor,
        readData = ::readData, onOpenLocal = ::openLocal,
    )

    VoiceScreenOverlaysAndPanes(
        theme = theme, context = context, resources = resources, launchLifecycle = launchLifecycle,
        vm = vm, uiState = uiState, controller = controller, voiceWords = voiceWords, shownList = shownList,
        launcher = launcher, platformOwner = platformOwner, playWithController = playWithController,
        pageInput = pageInput, list = list, reveal = reveal, talk = talk, open = open,
        renderedOwner = renderedOwner, localSection = section, listOwner = ::listOwner,
        onDown = ::down, onAllowMicrophone = { allowMicrophone(context, microphone, permission) },
        onLookUpDetails = onLookUpDetails,
    )
}

@Composable
private fun rememberVoiceLocalSection(
    context: Context,
    configuration: Configuration,
    workScope: CoroutineScope,
    shell: ShellNavigation?,
    vm: VoiceScreenViewModel,
    controller: VoiceController,
    voiceWords: VoiceSearchWords,
    run: VoiceScreenRun,
    launcher: GameLauncher,
    platformOwner: PlatformSearchOwner,
    playWithController: VoicePlayWithController,
    dataPool: OwnedPreparation<VoicePlatformSource, VoiceSearchData>,
    dataKey: VoicePlatformSource,
    library: (suspend () -> SearchLibraryRead)?,
    local: LocalLookupView,
    refusedFor: LocalOccurrence?,
    readData: suspend () -> VoiceSearchData,
    onOpenLocal: (LocalRow, LocalAnswer) -> Unit,
): LocalSection {
    fun platformKey() = PlatformQueryKey(
        voiceWords.words.orEmpty(), voiceWords.scope,
        VoicePlatformSource(voiceWords.token, run.rereads, run.stops),
        configuration.locales.toLanguageTags(), platformOwner.turn,
    )
    val platforms = rememberPlatformLookup(platformOwner, voiceWords.words.orEmpty(), voiceWords.scope, dataKey) {
        if (library != null) LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        else if (voiceWords.scope.games) dataPool.await(dataKey, readData)?.platforms
            ?: LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
        else LibraryBackgroundWork.run { withContext(Dispatchers.IO) { LibrarySearchInput.platforms(context.applicationContext) } }
    }
    fun platformCanOpen(): Boolean = run.visible && vm.current.playWith == null && !vm.current.holding &&
        controller.talk !is TalkState.Listening && controller.talk !is TalkState.Finishing && !controller.talk.asking()
    fun openPlatform(answer: PlatformAnswer.Ready, row: PlatformMatch) {
        val navigation = shell ?: return
        if (!platformCanOpen() || !launcher.retireBeforeDispatch()) return
        val opening = platformOwner.begin(answer, row, platformKey()) ?: return
        controller.cancel(); vm.disconnectMicrophone(); playWithController.cancelAction()
        val capture = controller.captureRevision
        val originQuery = voiceWords.words; val originScope = voiceWords.scope
        val job = workScope.launch {
            val checked = resultOrNull {
                withContext(Dispatchers.IO) {
                    LibrarySearchInput.current(context.applicationContext, answer.proof, row.group)
                }
            }
            if (!platformOwner.current(opening, platformKey())) return@launch
            if (!platformCanOpen() || controller.captureRevision != capture) { platformOwner.abandon(opening); return@launch }
            val ready = checked as? LibraryPlatformRead.Ready
            if (ready == null) {
                val msg = if ((checked as? LibraryPlatformRead.Refused)?.reason == LibraryPlatformRefusal.CHANGED) {
                    R.string.platform_search_stale
                } else R.string.platform_search_unavailable
                platformOwner.refused(opening, msg)
                return@launch
            }
            val target = PlatformLibraryView(ready.summary.scope, LibraryPlatformFilter(row.group.platformId))
            if (navigation.goPlatform(target, originQuery, heard = true, originScope)) platformOwner.retire()
            else platformOwner.refused(opening)
        }
        platformOwner.attach(opening, job)
    }
    return LocalSection(
        local.lookup, typedGoTo = false, refused = refusedFor != null && refusedFor === local.occurrence,
        onOpen = { row -> local.answer?.let { onOpenLocal(row, it) } },
        onSettings = { shell?.openSettings() }, onManual = { shell?.openManual() },
        platforms = PlatformSection(platforms, ::openPlatform, onRetry = { dataPool.retire(dataKey) }),
    )
}

@Composable
private fun VoiceScreenOverlaysAndPanes(
    theme: Theme,
    context: android.content.Context,
    resources: android.content.res.Resources,
    launchLifecycle: Lifecycle,
    vm: VoiceScreenViewModel,
    uiState: VoiceScreenUiState,
    controller: VoiceController,
    voiceWords: VoiceSearchWords,
    shownList: VoiceShownList,
    launcher: GameLauncher,
    platformOwner: PlatformSearchOwner,
    playWithController: VoicePlayWithController,
    pageInput: InputTurn,
    list: androidx.compose.foundation.lazy.LazyListState,
    reveal: FocusRequester,
    talk: TalkState,
    open: Boolean,
    renderedOwner: VoiceGameOwner?,
    localSection: LocalSection,
    listOwner: () -> VoiceGameOwner?,
    onDown: () -> Unit,
    onAllowMicrophone: () -> Unit,
    onLookUpDetails: (() -> Unit)?,
) {
    fun isCoreAccessCurrent(pending: VoiceCoreAccess) =
        vm.current.coreAccess === pending && voiceWords.token === pending.query && voiceWords.scope == pending.scope &&
            shownList.card?.gameId == pending.selected &&
            (vm.current.outcome as? VoiceOutcome.Results)?.all?.any {
                it.game.gameId == pending.sheet.game.gameId && it.game.platformId == pending.sheet.game.platformId
            } == true
    VoicePlayWithOverlays(
        theme = theme, resources = resources, lifecycle = launchLifecycle,
        coreAccess = uiState.coreAccess, playWith = uiState.playWith,
        isCoreAccessCurrent = ::isCoreAccessCurrent,
        onClearCoreAccess = { if (vm.current.coreAccess === it) vm.setCoreAccess(null) },
        onCoreAccessResult = { _, msgId -> vm.setCoreAccess(null); vm.setLaunchMessage(resources.getString(msgId)) },
        isSheetLive = { playWithController.liveRoutes(it, input = true) },
        onUpdateSheet = vm::setPlayWith, onConfirm = playWithController::confirmRoutes,
        onInputLost = playWithController::routesInputLost, onDismiss = playWithController::dismissSheet,
        onRetry = playWithController::retrySheet, onRequestCoreAccess = playWithController::requestCoreAccess,
        onProviderPick = playWithController::providerPick, onProviderAsk = playWithController::providerAsk,
        onProviderConfirm = playWithController::providerConfirm, onProviderRead = playWithController::retryProviderRead,
    )
    val onDevice = (talk as? TalkState.Listening)?.onDevice ?: (talk as? TalkState.Finishing)?.onDevice ?: true
    val art = remember { GameArt.shared(context) }
    val firstResult = (uiState.outcome as? VoiceOutcome.Results)?.page?.results?.firstOrNull()?.game
    LaunchedEffect(firstResult) { shownList.follow(firstResult, vm.current.holding) }
    val showCard = shownList.showsCard(uiState.holding, open, firstResult)
    val liveDown by rememberUpdatedState(onDown)
    val cardHold: suspend PressGestureScope.() -> Unit = remember(renderedOwner, controller) {
        hold@{
            val owner = renderedOwner ?: return@hold
            if (listOwner() != owner || vm.current.playWith != null || controller.talk is TalkState.Listening ||
                controller.talk is TalkState.Finishing
            ) return@hold
            vm.setHolding(true); liveDown()
            val session = (controller.talk as? TalkState.Listening)?.session
            val captureRevision = controller.captureRevision
            var released = false
            try {
                released = tryAwaitRelease()
                if (session != null && (controller.talk as? TalkState.Listening)?.session == session) {
                    if (released && listOwner() == owner && vm.current.playWith == null) controller.release()
                    else controller.cancel()
                }
            } finally {
                if (!released && session != null && (controller.talk as? TalkState.Listening)?.session == session) {
                    controller.cancel()
                }
                if (listOwner() == owner && controller.captureRevision == captureRevision) vm.setHolding(false)
            }
        }
    }
    val holdY by rememberUpdatedState<(Boolean) -> Unit> { pressed ->
        if (vm.current.playWith != null) return@rememberUpdatedState
        if (pressed) { vm.setHolding(showCard); onDown() } else { controller.release(); vm.setHolding(false) }
    }
    DisposableEffect(context) {
        val activity = context as? MainActivity
        val handler: (Boolean) -> Unit = { holdY(it) }
        activity?.unhandledY = handler
        onDispose { if (activity?.unhandledY === handler) activity.unhandledY = null }
    }
    EndsOnWithheldRelease { controller.release(); vm.setHolding(false) }

    val keys = Modifier.fillMaxSize().countsInput(pageInput).onKeyEvent {
        if (vm.current.playWith != null) return@onKeyEvent false
        if (it.key != Key.ButtonY || !showCard && !vm.current.holding) return@onKeyEvent false
        if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) { vm.setHolding(true); onDown() }
        if (it.type == KeyEventType.KeyUp) { controller.release(); vm.setHolding(false) }
        true
    }
    fun rowAdmitted(game: SearchGame) =
        vm.current.playWith == null && listOwner() == renderedOwner && renderedOwner != null && vm.inList(game)
    VoiceAdaptivePanes(
        theme = theme, context = context, modifier = keys, talk = talk, open = open, onDevice = onDevice,
        voiceOn = uiState.voiceOn,
        onToggleVoice = { val next = !vm.current.voiceOn; vm.setVoiceOn(next); VoiceSwitch.set(context, next) },
        controller = controller, onDown = onDown, onAllowMicrophone = onAllowMicrophone,
        words = voiceWords.words, games = uiState.games, outcome = uiState.outcome, showCard = showCard,
        cardGame = shownList.card, art = art, cardHold = cardHold, launchMessage = uiState.launchMessage,
        list = list, revealed = shownList.revealed, reveal = reveal, onLookUpDetails = onLookUpDetails,
        localSection = localSection, searchScope = voiceWords.scope,
        onChangeScope = { next ->
            if (next != voiceWords.scope) {
                if (launcher.retireBeforeDispatch()) playWithController.cancelAction()
                platformOwner.abandonOpening(); controller.cancel(); shownList.closed()
                vm.onScopeChanged(); platformOwner.retire(); voiceWords.changeScope(next)
            }
        },
        onChoose = playWithController::choose, onMore = playWithController::more,
        onFocusGame = { shownList.focus(it, rowAdmitted(it)) },
    )
}
