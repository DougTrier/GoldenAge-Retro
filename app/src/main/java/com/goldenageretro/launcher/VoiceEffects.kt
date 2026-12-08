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
import android.view.View
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.WindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Audio-device monitoring, lifecycle stop/start cleanup, and listening tick effects for [VoiceScreen]. */
@Composable
internal fun VoiceAudioAndLifecycleEffects(
    context: Context,
    controller: VoiceController,
    launchLifecycle: Lifecycle,
    observer: AudioDeviceObserver,
    inputCheck: (() -> VoiceInput)?,
    microphone: MicrophoneAccess,
    run: VoiceScreenRun,
    launcher: GameLauncher,
    vm: VoiceScreenViewModel,
    playWithController: VoicePlayWithController,
    open: Boolean,
) {
    DisposableEffect(controller, launchLifecycle, observer) {
        var observing = false
        val listener = object : AudioDeviceListener {
            override fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>) {
                if (!observing) return
                val hasMicRemoved = devices.any { it.isEligibleMicrophone }
                if (hasMicRemoved &&
                    (controller.talk is TalkState.Listening || controller.talk is TalkState.Finishing)
                ) {
                    val input = inputCheck?.invoke() ?: VoiceInputCapability.check(context)
                    controller.disconnectMicrophone(MicrophoneAccess.lostReason(input))
                    vm.disconnectMicrophone()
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
        if (launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) registerCallback()
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                run.stopped()
                if (launcher.retireBeforeDispatch()) playWithController.cancelAction()
                controller.cancel()
                vm.onStopped()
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
        launchLifecycle.addObserver(lifecycleObserver)
        onDispose {
            run.disposed()
            if (launcher.retireBeforeDispatch()) playWithController.cancelAction()
            launchLifecycle.removeObserver(lifecycleObserver)
            unregisterCallback()
            controller.cancel()
            controller.capture.close()
            vm.onDisposed()
        }
    }
    LaunchedEffect(open) { while (open) { delay(100); controller.tick() } }
}

/** Search execution, return-origin restoration, spoken-decision handling, and focus return for [VoiceScreen]. */
@Composable
internal fun VoiceSearchAndRestoreEffects(
    context: Context,
    vm: VoiceScreenViewModel,
    uiState: VoiceScreenUiState,
    controller: VoiceController,
    voiceWords: VoiceSearchWords,
    shownList: VoiceShownList,
    run: VoiceScreenRun,
    launcher: GameLauncher,
    platformOwner: PlatformSearchOwner,
    playWithController: VoicePlayWithController,
    dataPool: OwnedPreparation<VoicePlatformSource, VoiceSearchData>,
    dataKey: VoicePlatformSource,
    list: LazyListState,
    reveal: FocusRequester,
    pool: SearchPool,
    pageInput: InputTurn,
    input: InputModeManager,
    launchWindow: WindowInfo,
    launchHost: View,
    launchLifecycle: Lifecycle,
    library: (suspend () -> SearchLibraryRead)?,
    effectiveMatched: suspend () -> Unit,
    restoreRequest: LocalReturn?,
    returned: VoiceReturn?,
    delivered: LocalAnswer?,
    readData: suspend () -> VoiceSearchData,
    readLibrary: suspend () -> SearchLibraryRead,
    shown: () -> ShownResults?,
    focusKey: () -> FocusKey,
    listOwner: () -> VoiceGameOwner?,
    onRestoreTaken: (LocalReturn) -> Unit,
    onChooseGame: (SearchGame) -> Unit,
    onOpenLocal: (LocalRow, LocalAnswer) -> Unit,
) {
    LaunchedEffect(restoreRequest, run.visible) {
        val origin = restoreRequest ?: return@LaunchedEffect
        if (!run.visible || vm.current.restoreTaken === origin) return@LaunchedEffect
        if (!launcher.retireBeforeDispatch()) return@LaunchedEffect
        playWithController.cancelAction(); platformOwner.retire(); controller.cancel()
        shownList.closed(); vm.onRestoreApplied(origin)
        voiceWords.restore(origin.query, origin.scope)
        onRestoreTaken(origin)
    }
    LaunchedEffect(voiceWords.token, voiceWords.scope.games, run.rereads, dataKey) {
        val heard = voiceWords.words ?: return@LaunchedEffect
        val token = voiceWords.token
        vm.bumpRestoring()
        if (!voiceWords.scope.games) {
            vm.clearOutcomeForNonGameScope(); shownList.noGames()
            return@LaunchedEffect
        }
        val reader = run.readBegins() ?: return@LaunchedEffect
        fun owns() = voiceWords.token === token && voiceWords.scope.games && run.owns(reader)
        val (read, found) = try {
            val data = if (library != null) null else dataPool.await(dataKey, readData)
            val initialRead = if (library != null) readLibrary() else data?.games ?: SearchLibraryRead.Unavailable
            if (!owns()) return@LaunchedEffect
            var effective = data?.effective
            var effectiveGames = initialRead
            if (library == null && effectiveGames is SearchLibraryRead.Ready &&
                EffectiveVoiceSearch.needsOfflineGenres(heard, effective)
            ) {
                val full = try {
                    LibraryBackgroundWork.run {
                        withContext(Dispatchers.IO) {
                            EffectiveVoiceSearch.read(context.applicationContext, includeOffline = true)
                        }
                    }
                } catch (_: LibraryBackgroundBusyException) {
                    EffectiveVoiceData(
                        SearchLibraryRead.Unavailable,
                        LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), null,
                    )
                }
                if (!owns()) return@LaunchedEffect
                effective = full.input; effectiveGames = full.games
            }
            val matched: VoiceOutcome = if (effectiveGames is SearchLibraryRead.Ready) {
                try {
                    LibraryBackgroundWork.run {
                        if (library != null) voiceSearch(heard, effectiveGames)
                        else EffectiveVoiceSearch.search(heard, effective)
                    }
                } catch (_: LibraryBackgroundBusyException) { VoiceOutcome.Unavailable }
            } else voiceSearch(heard, effectiveGames)
            if (effective != null) effectiveMatched()
            if (effective != null && !EffectiveVoiceSearch.current(context.applicationContext, effective)) {
                SearchLibraryRead.Unavailable to VoiceOutcome.Unavailable
            } else effectiveGames to matched
        } finally { run.readEnds(reader) }
        if (!owns()) return@LaunchedEffect
        if (launcher.retireBeforeDispatch()) playWithController.cancelAction()
        val sameResults = voiceWords.readFor?.token === token &&
            vm.current.outcome is VoiceOutcome.Results && vm.current.outcome == found
        voiceWords.readMade(token, read)
        vm.publishSearch((read as? SearchLibraryRead.Ready)?.games.orEmpty(), found)
        shownList.published(sameResults)
        if (!sameResults) list.scrollToItem(0)
    }
    LaunchedEffect(returned?.launchId) {
        val target = returned?.takeIf { vm.current.outcome == null && voiceWords.words == null }
            ?: return@LaunchedEffect
        val mine = vm.bumpRestoring()
        VoiceSteps.restore(
            target, readLibrary,
            { mine == vm.current.restoring && voiceWords.words == null && voiceWords.scope.games && run.visible },
            { read, found ->
                vm.publishRestored((read as? SearchLibraryRead.Ready)?.games.orEmpty(), found)
                shownList.found()
                (found as? VoiceOutcome.Results)?.all?.singleOrNull()?.game?.also(shownList::reveal)
            },
            { list.scrollToItem(0) }, focusKey,
        ) { reveal.requestFocus() }
    }
    val heardWords = controller.heard
    val globalCommand by rememberUpdatedState(LocalGlobalVoiceCommand.current)
    LaunchedEffect(heardWords) {
        val heard = heardWords ?: return@LaunchedEffect
        if (vm.current.playWith != null) return@LaunchedEffect
        if (globalCommand?.invoke(heard.text) == true) {
            playWithController.cancelAction(); platformOwner.retire(); vm.revokeChoice()
            return@LaunchedEffect
        }
        val offset = if ((vm.current.outcome as? VoiceOutcome.Results)?.all?.isNotEmpty() == true) 1 else 0
        val step = VoiceSteps.decide(vm.current.choice, heard, pool, shown(), list, offset)
        vm.setChoice(step.state)
        VoiceSteps.act(
            step.decision, vm.current.outcome,
            search = {
                playWithController.cancelAction(); vm.onHeardSearch()
                voiceWords.searchHeard(heard.text, heard.session); platformOwner.retire()
            },
            reveal = shownList::reveal, scroll = { list.scrollToItem(it + offset) },
            close = {
                playWithController.cancelAction(); vm.onHeardClose()
                voiceWords.cancel(); platformOwner.retire(); shownList.closed()
            },
            choose = { shownList.choose(it); onChooseGame(it) }, key = focusKey, focus = { reveal.requestFocus() },
        )
    }
    LaunchedEffect(delivered) {
        val answer = delivered ?: return@LaunchedEffect
        val goTo = answer.lookup as? LocalLookup.GoTo ?: return@LaunchedEffect
        if (answer.heard) onOpenLocal(goTo.row, answer)
    }
    LaunchedEffect(uiState.focusReturn) {
        val request = uiState.focusReturn ?: return@LaunchedEffect
        val owner = request.owner; val game = request.game
        fun current() = vm.current.focusReturn === request && listOwner() == owner && vm.current.playWith == null &&
            vm.inList(game) && launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!current() || input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        val results = vm.current.outcome as? VoiceOutcome.Results
        val index = results?.all?.indexOfFirst { it.game.gameId == game.gameId } ?: -1
        if (index < 0) return@LaunchedEffect
        returnFocus(
            reveal, pageInput, request.since, launchWindow, launchHost, ::current,
            placed = { list.layoutInfo.visibleItemsInfo.any { it.index == index + 1 } },
            bringIntoView = { if (current()) list.scrollToItem(index + 1) },
        )
    }
}
