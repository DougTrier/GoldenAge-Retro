/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import android.view.View
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Live callbacks bridged into [VoicePlayWithController] on every composition via `SideEffect`. */
internal class VoicePlayWithHost(
    val vm: VoiceScreenViewModel,
    val controller: VoiceController,
    val platformOwner: PlatformSearchOwner,
    val launcher: GameLauncher,
    val mixedRoutes: MixedGameRoutes,
    val providerChoices: ProviderPlayWithStore,
    val providerPlay: UnifiedProviderPlay,
    val workScope: CoroutineScope,
    val resources: Resources,
    val launchHost: View,
    val launchLifecycle: Lifecycle,
    val shownList: VoiceShownList,
    val pageInput: InputTurn,
    val onChosen: ((SearchGame, String?) -> Unit)?,
    val listOwner: () -> VoiceGameOwner?,
    val renderedOwner: () -> VoiceGameOwner?,
    val wordsToken: () -> Any,
    val searchScope: () -> LocalSearchScope,
    val cardGame: () -> SearchGame?,
)

/**
 * Non-composable coordinator for Voice Play-With route discovery, provider selection, RetroArch core access,
 * and guarded game launches, extracted from [VoiceScreen].
 */
internal class VoicePlayWithController(var host: VoicePlayWithHost) {
    var actionJob: Job? = null

    fun cancelAction() {
        actionJob?.cancel()
    }

    fun openRoutes(
        game: SearchGame,
        quick: Boolean,
        owner: Any,
        replacing: VoicePlayWith? = null,
        initial: RouteChoices? = null,
    ): VoicePlayWith? {
        val h = host
        val ui = h.vm.current
        if (ui.coreAccess != null || h.listOwner() != owner || ui.playWith !== replacing || !h.vm.inList(game)) {
            return null
        }
        h.platformOwner.abandonOpening()
        h.controller.cancel()
        val loadingSheet = VoicePlayWith(
            game, LibraryPlayWithState.Loading, quick, owner, h.controller.captureRevision, initial = initial,
        )
        h.vm.openRoutesSheet(loadingSheet)
        return loadingSheet
    }

    fun liveRoutes(sheet: VoicePlayWith, input: Boolean = false): Boolean {
        val h = host
        val ui = h.vm.current
        return h.listOwner() == sheet.owner && ui.playWith === sheet && h.vm.inList(sheet.game) &&
            h.controller.captureRevision == sheet.capture &&
            h.launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            (!input || sheet.window.press.host?.hasWindowFocus() == true)
    }

    suspend fun readRoutes(loadingSheet: VoicePlayWith) {
        val h = host
        if (!liveRoutes(loadingSheet)) return
        val read = loadingSheet.initial?.let { OptionsOutcome.Ready(it) }
            ?: h.launcher.readOptions(LaunchTarget(loadingSheet.game.gameId, loadingSheet.game.platformId))
        if (!liveRoutes(loadingSheet)) return
        val route = h.mixedRoutes.lookup(loadingSheet.game.gameId, loadingSheet.game.platformId)
        if (!liveRoutes(loadingSheet)) return
        val shared = (route as? MixedRouteRead.Shared)?.choices
        val coherent = shared == null || read !is OptionsOutcome.Ready ||
            shared.localExpected == read.choices.preferences
        val state = if (route == MixedRouteRead.Unavailable || !coherent) LibraryPlayWithState.Unavailable
        else when (read) {
            is OptionsOutcome.Ready -> LibraryPlayWithState.Ready(read.choices)
            OptionsOutcome.Unavailable -> LibraryPlayWithState.Unavailable
        }
        h.vm.setPlayWith(
            loadingSheet.copy(state = state, mixedProviders = if (coherent) shared else null, initial = null),
        )
    }

    suspend fun send(
        game: SearchGame,
        routeId: String? = null,
        owner: Any,
        sheet: VoicePlayWith? = null,
        confirmation: RouteConfirmation? = null,
    ) {
        val h = host
        fun current() = h.vm.current.coreAccess == null && h.listOwner() == owner && h.vm.current.playWith === sheet &&
            h.vm.inList(game) && h.launchLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            (if (sheet != null) liveRoutes(sheet, input = true) else h.launchHost.hasWindowFocus())
        if (!current()) return
        val returnQuery: String? = null
        h.onChosen?.let {
            it(game, returnQuery)
            if (h.vm.current.playWith === sheet) h.vm.setPlayWith(null)
            return
        }
        PlayBlock.reason(game.platformId)?.let {
            h.vm.setLaunchMessage(h.resources.getString(it))
            if (h.vm.current.playWith === sheet) h.vm.setPlayWith(null)
            return
        }
        val shownBefore = h.vm.current.launchMessage
        val routes = if (confirmation == null) h.mixedRoutes.lookup(game.gameId, game.platformId) else null
        if (!current()) return
        if (routes == MixedRouteRead.Unavailable) {
            h.vm.setLaunchMessage(h.resources.getString(R.string.provider847_unreadable))
            return
        }
        val shared = (routes as? MixedRouteRead.Shared)?.choices
        if (shared != null && mixedRouteFamily(shared) != MixedRouteFamily.Local) {
            if (mixedRouteFamily(shared) == MixedRouteFamily.Provider) {
                val result = h.providerPlay.startCurrent(shared.gameId, shared, ::current)
                if (!current()) return
                h.vm.setLaunchMessage(result.text()?.let(h.resources::getString))
                if (result !is UnifiedProviderStart.NeedsChoice) {
                    h.vm.setPlayWith(null)
                    return
                }
            }
            openRoutes(game, false, owner, sheet)?.let { readRoutes(it) }
            return
        }
        val target = LaunchTarget(game.gameId, game.platformId)
        val combined = sheet?.mixedCommand
        val sent = if (combined != null) h.launcher.launchCanonical(
            target, RETURN_VOICE, returnQuery, canonicalCurrent = { h.mixedRoutes.current(combined) },
            routeId = routeId, confirmation = confirmation, ownsInput = ::current,
        ) else if (shared != null) h.launcher.launchCanonical(
            target, RETURN_VOICE, returnQuery, canonicalCurrent = { h.mixedRoutes.currentLocal(shared) },
            routeId = routeId, confirmation = confirmation, ownsInput = ::current,
        ) else h.launcher.launch(target, RETURN_VOICE, returnQuery, routeId, confirmation, ownsInput = ::current)
        if (sent is LaunchOutcome.Sent &&
            (h.listOwner() == owner && h.vm.current.playWith === sheet || h.vm.current.launchMessage == shownBefore)
        ) {
            h.vm.setLaunchMessage(launchMessage(h.resources, sent, SearchLibrary.systemName(game.platformId)))
        }
        if (h.listOwner() != owner || h.vm.current.playWith !== sheet) return
        h.vm.setLaunchMessage(launchMessage(h.resources, sent, SearchLibrary.systemName(game.platformId)))
        if (sent is LaunchOutcome.NeedsChoice) {
            if (current()) openRoutes(game, false, owner, sheet, sent.choices)?.let { readRoutes(it) }
        } else h.vm.setPlayWith(null)
    }

    fun confirmRoutes(sheet: VoicePlayWith) {
        val h = host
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
            if (sheet.state is LibraryPlayWithState.Review) h.mixedRoutes.localCommand(shown, command) ?: return
            else sheet.mixedCommand ?: return
        }
        val resolveOnly = mixed != null && sheet.state is LibraryPlayWithState.ChoiceFailed
        val pending = sheet.copy(
            state = LibraryPlayWithState.PendingChoice(option, choices, command), mixedCommand = mixed,
        )
        h.vm.setPlayWith(pending)
        actionJob?.cancel()
        actionJob = h.workScope.launch {
            if (!liveRoutes(pending, input = true)) return@launch
            val result = acknowledged?.saved ?: if (mixed == null) h.launcher.choose(command)
                else if (resolveOnly) h.mixedRoutes.saveLocal(mixed, resolveOnly = true)
                else h.launcher.chooseCanonical(command) { checked ->
                    if (checked != mixed.local) LaunchChoiceResult.InvalidCommand
                    else h.mixedRoutes.saveLocal(mixed, resolveOnly = false)
                }
            if (!liveRoutes(pending)) return@launch
            if (result !is LaunchChoiceResult.Durable) {
                val nextState = if (result is LaunchChoiceResult.Unknown) {
                    LibraryPlayWithState.ChoiceFailed(option, choices, command)
                } else LibraryPlayWithState.ChoiceChanged
                h.vm.setPlayWith(pending.copy(state = nextState))
                return@launch
            }
            val confirmation = acknowledged ?: RouteConfirmation(command, result)
            if (!liveRoutes(pending, input = true) || resolveOnly) {
                h.vm.setPlayWith(pending.copy(state = LibraryPlayWithState.SavedNotSent(option, choices, confirmation)))
                return@launch
            }
            val dispatching = pending.copy(state = LibraryPlayWithState.Dispatching(option, choices, confirmation))
            h.vm.setPlayWith(dispatching)
            send(dispatching.game, option.routeId, dispatching.owner, dispatching, confirmation)
        }
    }

    fun providerPick(sheet: VoicePlayWith, rendered: Any, option: ProviderPlayOption) {
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        val shown = ((sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Ready)?.choices
            ?: sheet.mixedProviders?.takeIf {
                sheet.state is LibraryPlayWithState.Ready || sheet.state == LibraryPlayWithState.Unavailable
            } ?: return
        if (!option.available || shown.options.none { it === option }) return
        host.vm.setPlayWith(
            sheet.copy(state = LibraryPlayWithState.Provider(ProviderPlayWithState.Review(shown, option, shown.ask))),
        )
    }

    fun providerAsk(sheet: VoicePlayWith, rendered: Any) {
        val review = (sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Review ?: return
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        host.vm.setPlayWith(sheet.copy(state = LibraryPlayWithState.Provider(review.copy(ask = !review.ask))))
    }

    fun providerConfirm(sheet: VoicePlayWith, rendered: Any, resolveOnly: Boolean = false) {
        val h = host
        if (rendered !== sheet.state || !liveRoutes(sheet, input = true)) return
        val saving = (sheet.state as? LibraryPlayWithState.Provider)?.value?.pending(resolveOnly) ?: return
        val pending = sheet.copy(state = LibraryPlayWithState.Provider(saving))
        h.vm.setPlayWith(pending)
        actionJob?.cancel()
        actionJob = h.workScope.launch {
            if (!liveRoutes(pending, input = true)) return@launch
            val result = if (resolveOnly) h.providerChoices.resolve(saving.choices, saving.option, saving.command)
                else h.providerChoices.choose(saving.choices, saving.option, saving.command)
            if (!liveRoutes(pending)) return@launch
            if (result !is ProviderPlaySave.Saved) {
                val state = when (result) {
                    ProviderPlaySave.Unknown -> ProviderPlayWithState.Failed(saving)
                    ProviderPlaySave.SavedNotSent -> ProviderPlayWithState.SavedNotSent()
                    else -> ProviderPlayWithState.Changed
                }
                h.vm.setPlayWith(pending.copy(state = LibraryPlayWithState.Provider(state)))
                return@launch
            }
            if (resolveOnly || !liveRoutes(pending, input = true)) {
                h.vm.setPlayWith(
                    pending.copy(state = LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent())),
                )
                return@launch
            }
            val sent = h.providerPlay.startSelected(result.value) { liveRoutes(pending, input = true) }
            if (!liveRoutes(pending)) return@launch
            h.vm.setLaunchMessage(sent.text()?.let(h.resources::getString))
            h.vm.setPlayWith(
                if (sent == UnifiedProviderStart.Sent || sent is UnifiedProviderStart.Said) null
                else pending.copy(
                    state = LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent(sent.text())),
                ),
            )
        }
    }

    fun requestCoreAccess(sheet: VoicePlayWith, rendered: Any, request: RetroArchCoreAccessRequest) {
        val h = host
        if (h.vm.current.coreAccess != null || !liveRoutes(sheet, input = true) || rendered !== sheet.state) return
        val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return
        if (choices.coreAccessRequests.none { it === request } || !h.launcher.retireBeforeDispatch()) return
        actionJob?.cancel()
        h.vm.startCoreAccess(VoiceCoreAccess(sheet, request, h.wordsToken(), h.searchScope(), h.cardGame()?.gameId))
    }

    fun routesInputLost(sheet: VoicePlayWith) {
        val h = host
        if (!liveRoutes(sheet) || !h.launcher.retireBeforeDispatch()) return
        when (val state = sheet.state) {
            is LibraryPlayWithState.PendingChoice -> {
                actionJob?.cancel()
                h.vm.setPlayWith(
                    sheet.copy(state = LibraryPlayWithState.ChoiceFailed(state.option, state.choices, state.command)),
                )
            }
            is LibraryPlayWithState.Dispatching -> {
                actionJob?.cancel()
                h.vm.setPlayWith(
                    sheet.copy(
                        state = LibraryPlayWithState.SavedNotSent(state.option, state.choices, state.confirmation),
                    ),
                )
            }
            else -> Unit
        }
    }

    fun choose(game: SearchGame) {
        val h = host
        if (h.vm.current.coreAccess != null || h.vm.current.playWith != null) return
        val owner = h.renderedOwner()?.takeIf { h.listOwner() == it && h.vm.inList(game) } ?: return
        if (!h.launcher.retireBeforeDispatch()) return
        h.platformOwner.abandonOpening()
        actionJob?.cancel()
        actionJob = h.workScope.launch {
            val quick = h.launcher.lastWasQuick(game.gameId)
            if (h.listOwner() != owner || h.vm.current.playWith != null) return@launch
            if (quick) openRoutes(game, true, owner)?.let { readRoutes(it) } else send(game, owner = owner)
        }
    }

    fun more(game: SearchGame) {
        val h = host
        if (h.vm.current.coreAccess != null || h.vm.current.playWith != null) return
        val owner = h.renderedOwner()?.takeIf { h.listOwner() == it && h.vm.inList(game) } ?: return
        if (!h.launcher.retireBeforeDispatch()) return
        h.platformOwner.abandonOpening()
        actionJob?.cancel()
        val loading = openRoutes(game, false, owner) ?: return
        actionJob = h.workScope.launch { readRoutes(loading) }
    }

    fun dismissSheet(sheet: VoicePlayWith) {
        val h = host
        if (!liveRoutes(sheet, input = true)) return
        if (h.launcher.retireBeforeDispatch()) actionJob?.cancel()
        h.vm.clearPlayWithAndCoreAccess()
        val selected = h.cardGame()?.takeIf { h.vm.inList(it) } ?: sheet.game
        if (h.listOwner() == sheet.owner && h.vm.inList(selected)) {
            h.shownList.reveal(selected)
            h.vm.setFocusReturn(VoiceFocusReturn(sheet.owner, selected, h.pageInput.value))
        }
    }

    fun retrySheet(sheet: VoicePlayWith) {
        val h = host
        val retryable = sheet.state == LibraryPlayWithState.Unavailable ||
            sheet.state == LibraryPlayWithState.ChoiceChanged ||
            sheet.state is LibraryPlayWithState.ChoiceFailed
        if (liveRoutes(sheet, input = true) && retryable) {
            actionJob?.cancel()
            val loading = openRoutes(sheet.game, sheet.quick, sheet.owner, sheet)
            if (loading != null) actionJob = h.workScope.launch { readRoutes(loading) }
        }
    }

    fun retryProviderRead(sheet: VoicePlayWith, token: Any) {
        val h = host
        if (token === sheet.state && liveRoutes(sheet, input = true)) {
            actionJob?.cancel()
            val loading = openRoutes(sheet.game, sheet.quick, sheet.owner, sheet)
            if (loading != null) actionJob = h.workScope.launch { readRoutes(loading) }
        }
    }
}
