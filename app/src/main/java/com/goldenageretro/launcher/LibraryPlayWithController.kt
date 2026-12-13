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
import android.content.res.Resources
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.setup.PendingPreLaunchPrompt
import com.goldenageretro.launcher.setup.PreLaunchAutomationPromptHost
import com.goldenageretro.launcher.setup.PreLaunchGateDecision
import com.goldenageretro.launcher.setup.PreLaunchReview
import com.goldenageretro.launcher.setup.evaluatePreLaunchForRoute
import com.goldenageretro.launcher.storage.keptCopiesOffered
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Live host bridge supplied by [LibraryBrowser] to [LibraryPlayWithController]. */
internal class LibraryPlayWithHost(
    val context: Context,
    val resources: Resources,
    val scope: CoroutineScope,
    val lifecycle: Lifecycle,
    val launcher: GameLauncher,
    val providerPlay: UnifiedProviderPlay,
    val providerChoices: ProviderPlayWithStore,
    val mixedRoutes: MixedGameRoutes,
    val playWithSlot: LibraryPlayWithSlot<LibraryCoreAccess>,
    val isStarted: () -> Boolean,
    val isSelecting: () -> Boolean,
    val liveAuthority: () -> PlayWithAuthority,
    val currentGames: () -> List<LibraryGamePreview>,
    val viewingGameId: () -> String?,
    val getMessage: () -> String?,
    val setMessage: (String?) -> Unit,
    val setLaunchNotice: (LibraryLaunchNotice?, String?) -> Unit,
    val onOpenPrepare: () -> Unit,
    val onReturnDetails: () -> Unit,
    val onReturnCard: (String, PlayWithAuthority) -> Unit,
)

/**
 * Owns the Library's Play With & direct launch state machine (baseline 260, INV-148, INV-659, INV-827).
 * Keeps authority checks, durable route saves, provider/mixed-route resolution, and RetroArch core access
 * out of the [LibraryBrowser] composable body.
 */
@Stable
internal class LibraryPlayWithController(initialHost: LibraryPlayWithHost) {
    internal var host: LibraryPlayWithHost = initialHost
    internal val pendingPreLaunch get() = host.playWithSlot.prompt

    fun live(sheet: LibraryPlayWithSheet): Boolean =
        host.playWithSlot.owns(sheet) && host.isStarted() && liveStarted(host.lifecycle) &&
            sheet.authority.matches(host.liveAuthority()) && host.currentGames().any { it === sheet.game }

    fun read(sheet: LibraryPlayWithSheet, fromOwnJob: Boolean = false) {
        if (!live(sheet)) return
        if (!fromOwnJob) sheet.job?.cancel()
        sheet.mixedProviders = null
        sheet.mixedCommand = null
        val mixed = sheet.game.hasCurrentLocalSource && sheet.game.platformId != null &&
            sheet.game.providerKinds.any { it != GameProviderKind.LOCAL }
        if (mixed) {
            val op = sheet.begin(LibraryPlayWithState.Loading)
            sheet.job = host.scope.launch {
                val local = host.launcher.readOptions(LaunchTarget(sheet.game.gameId.toString(), sheet.platformId))
                if (!live(sheet) || !sheet.owns(op) { it == LibraryPlayWithState.Loading }) return@launch
                val policy = (local as? OptionsOutcome.Ready)?.choices?.preferences ?: resultOrNull {
                    GameLaunches.open(host.context).preferences()
                        .read(sheet.game.gameId.toString(), sheet.platformId)
                }
                val providers = policy?.let { host.providerChoices.read(sheet.game.gameId, it) }
                if (!live(sheet) || !sheet.owns(op) { it == LibraryPlayWithState.Loading }) return@launch
                if (providers?.identity != sheet.game.identityLinkRevision) {
                    sheet.finish(op, LibraryPlayWithState.Unavailable)
                    return@launch
                }
                sheet.mixedProviders = providers
                sheet.finish(
                    op,
                    if (local is OptionsOutcome.Ready) LibraryPlayWithState.Ready(local.choices)
                    else LibraryPlayWithState.Unavailable,
                )
            }
            return
        }
        if (sheet.game.platformId == null) {
            val op = sheet.begin(LibraryPlayWithState.Provider(ProviderPlayWithState.Loading))
            sheet.job = host.scope.launch {
                val choices = host.providerChoices.read(sheet.game.gameId)
                if (!live(sheet) || !sheet.owns(op) {
                        it is LibraryPlayWithState.Provider && it.value == ProviderPlayWithState.Loading
                    }
                ) return@launch
                sheet.finish(
                    op,
                    LibraryPlayWithState.Provider(
                        choices?.let { ProviderPlayWithState.Ready(it) } ?: ProviderPlayWithState.Unavailable,
                    ),
                )
            }
            return
        }
        val op = sheet.begin(LibraryPlayWithState.Loading)
        val reading: (LibraryPlayWithState) -> Boolean = { it == LibraryPlayWithState.Loading }
        sheet.job = host.scope.launch {
            val target = LaunchTarget(sheet.game.gameId.toString(), sheet.platformId)
            val quick = host.launcher.lastWasQuick(target.gameId)
            if (!live(sheet) || !sheet.owns(op, reading)) return@launch
            sheet.quickReturn(op, quick)
            val read = host.launcher.readOptions(target)
            if (!live(sheet) || !sheet.owns(op, reading)) return@launch
            sheet.finish(
                op,
                when (read) {
                    is OptionsOutcome.Ready -> LibraryPlayWithState.Ready(read.choices)
                    OptionsOutcome.Unavailable -> LibraryPlayWithState.Unavailable
                },
            )
        }
    }

    fun open(
        game: LibraryGamePreview,
        authority: PlayWithAuthority,
        origin: PlayWithOrigin,
        initial: RouteChoices? = null,
        providerInitial: ProviderPlayOptions? = null,
    ) {
        if (!host.playWithSlot.canOpen(host.isSelecting(), host.isStarted() && liveStarted(host.lifecycle))) return
        if (!authority.matches(host.liveAuthority()) || host.currentGames().none { it === game }) return
        if (game.platformId != null) PlayBlock.reason(game.platformId)?.let {
            host.setMessage(host.resources.getString(it)); return
        }
        val platformId = game.platformId.orEmpty()
        if (!host.launcher.retireBeforeDispatch()) return
        host.onOpenPrepare()
        val sheet = LibraryPlayWithSheet(game, platformId, authority, origin)
        host.playWithSlot.open(sheet)
        if (providerInitial != null) {
            val op = sheet.begin(LibraryPlayWithState.Provider(ProviderPlayWithState.Loading))
            sheet.finish(op, LibraryPlayWithState.Provider(ProviderPlayWithState.Ready(providerInitial)))
        } else if (initial == null || game.hasCurrentLocalSource && game.providerKinds.any {
                it != GameProviderKind.LOCAL
            }
        ) {
            read(sheet)
        } else {
            val op = sheet.begin(LibraryPlayWithState.Loading)
            sheet.finish(op, LibraryPlayWithState.Ready(initial))
        }
    }

    fun play(
        game: LibraryGamePreview,
        authority: PlayWithAuthority,
        origin: PlayWithOrigin,
        window: View,
    ) {
        val slot = host.playWithSlot
        val source = LibraryPlaySource(game, authority, origin, host.viewingGameId())
        fun ownsSource() = slot === host.playWithSlot && !host.isSelecting() && window.isAttachedToWindow &&
            source.matches(host.liveAuthority(), host.currentGames(), host.viewingGameId())
        fun eligible() = slot.canOpen(host.isSelecting(), host.isStarted() && liveStarted(host.lifecycle)) &&
            window.hasWindowFocus() && ownsSource()
        if (!eligible()) return
        val token = slot.beginPlay() ?: return
        fun current() = slot.ownsPlay(token) && eligible()
        host.setLaunchNotice(null, null)
        fun report(text: String?, outcome: LaunchOutcome? = null) {
            val copyAndPlay = keptCopiesOffered && outcome is LaunchOutcome.Refused &&
                outcome.reason == LaunchOutcome.Reason.NeedsDeviceStorage
            host.setLaunchNotice(
                text?.let {
                    LibraryLaunchNotice(
                        game.gameId.toString(), authority, it,
                        if (outcome is LaunchOutcome.Refused && outcome.reason == LaunchOutcome.Reason.NoEmulator) {
                            EmulatorInstallHelp.forPlatform(game.platformId)
                        } else null,
                        copyAndPlay = copyAndPlay,
                    )
                },
                if (copyAndPlay && text != null) {
                    host.resources.getString(R.string.copies_open_for_copy_and_play, text)
                } else text,
            )
        }
        if (game.platformId == null) {
            host.scope.launch {
                val started = host.providerPlay.start(game.gameId, ::current)
                if (!current()) return@launch
                when (started) {
                    UnifiedProviderStart.Sent -> host.setMessage(null)
                    UnifiedProviderStart.NotInFront -> Unit
                    is UnifiedProviderStart.NeedsChoice ->
                        open(game, authority, origin, providerInitial = started.choices)
                    else -> started.text()?.let { report(host.resources.getString(it)) }
                }
            }
            return
        }
        fun local(canonical: ProviderPlayOptions? = null, resumed: RouteChoices? = null) {
            PlayBlock.reason(game.platformId)?.let { report(host.resources.getString(it)); return }
            val platformId = game.platformId ?: return
            val shownBefore = host.getMessage()
            host.scope.launch {
                if (!current()) return@launch
                val target = LaunchTarget(game.gameId.toString(), platformId)
                val review = PreLaunchReview(resumed)
                val context = host.context.applicationContext
                val verify = if (canonical == null) null else suspend { host.mixedRoutes.currentLocal(canonical) }
                val sent = host.launcher.launchReviewed(target, RETURN_LIBRARY, verify, ::current) { choices, id ->
                    review.allows(choices) { pkg -> evaluatePreLaunchForRoute(context, platformId, pkg, id) }
                }
                if (sent is LaunchOutcome.Sent) {
                    if (slot.ownsPlay(token) && (current() || host.getMessage() == shownBefore)) {
                        host.setMessage(launchMessage(host.resources, sent, SearchLibrary.systemName(platformId)))
                    }
                } else if (current()) {
                    if (sent is LaunchOutcome.NeedsChoice) {
                        val gate = review.offerFor(sent.choices)
                        if (gate == null) {
                            open(game, authority, origin, sent.choices)
                            return@launch
                        }
                        slot.offer(token, PendingPreLaunchPrompt(gate, origin == PlayWithOrigin.DETAILS, ::ownsSource) {
                            host.scope.launch {
                                var waitedMs = 0L
                                while (slot.ownsPlay(token) && !window.hasWindowFocus() && waitedMs < 1_500L) {
                                    kotlinx.coroutines.delay(25L)
                                    waitedMs += 25L
                                }
                                if (current()) local(canonical, sent.choices)
                            }
                        })
                    } else if (sent is LaunchOutcome.Refused && sent.reason == LaunchOutcome.Reason.NoEmulator) {
                        open(game, authority, origin)
                    } else {
                        report(launchMessage(host.resources, sent, SearchLibrary.systemName(platformId)), sent)
                    }
                }
            }
        }
        val platform = game.platformId ?: return
        val mixed = game.hasCurrentLocalSource && game.providerKinds.any { it != GameProviderKind.LOCAL }
        if (!mixed) { local(); return }
        host.scope.launch {
            val shown = host.mixedRoutes.read(game.gameId, platform)
            if (!current()) return@launch
            if (shown == null || shown.identity != game.identityLinkRevision) {
                report(host.resources.getString(R.string.provider847_unreadable)); return@launch
            }
            when (mixedRouteFamily(shown)) {
                MixedRouteFamily.Local -> local(shown)
                MixedRouteFamily.Choose -> open(game, authority, origin)
                MixedRouteFamily.Unavailable -> report(host.resources.getString(R.string.provider847_unreadable))
                MixedRouteFamily.Provider -> {
                    val result = host.providerPlay.startCurrent(game.gameId, shown, ::current)
                    if (!current()) return@launch
                    when (result) {
                        UnifiedProviderStart.Sent -> host.setMessage(null)
                        UnifiedProviderStart.NotInFront -> Unit
                        is UnifiedProviderStart.NeedsChoice -> open(game, authority, origin)
                        else -> result.text()?.let { report(host.resources.getString(it)) }
                    }
                }
            }
        }
    }

    fun close(sheet: LibraryPlayWithSheet, rendered: Any? = null) {
        if (host.playWithSlot.sheet !== sheet) return
        if (rendered != null && (!host.isStarted() || !liveStarted(host.lifecycle) || !sheet.inFront() ||
                !sheet.admit(rendered))
        ) return
        host.playWithSlot.close(sheet) { host.launcher.retireBeforeDispatch() }
        when (sheet.origin) {
            PlayWithOrigin.DETAILS -> host.onReturnDetails()
            PlayWithOrigin.OPTIONS -> host.onReturnCard(sheet.game.gameId.toString(), sheet.authority)
        }
    }

    fun pick(sheet: LibraryPlayWithSheet, rendered: Any, option: RouteOption) {
        if (!live(sheet) || !sheet.inFront()) return
        val offered = sheet.choosable() ?: return
        if (offered.none { it === option } || !sheet.admit(rendered)) return
        val choices = when (val state = sheet.state) {
            is LibraryPlayWithState.Ready -> state.choices
            is LibraryPlayWithState.Review -> state.choices
            else -> return
        }
        sheet.job?.cancel()
        sheet.begin(
            LibraryPlayWithState.Review(choices, option, choices.initialScope, choices.preferences.askEveryTime),
        )
    }

    fun edit(sheet: LibraryPlayWithSheet, rendered: Any, scope: LaunchChoiceScope? = null) {
        if (!live(sheet) || !sheet.inFront()) return
        val review = sheet.state as? LibraryPlayWithState.Review ?: return
        if (!sheet.admit(rendered)) return
        sheet.begin(
            if (scope != null) review.copy(scope = scope) else review.copy(askEveryTime = !review.askEveryTime),
        )
    }

    fun confirm(sheet: LibraryPlayWithSheet, rendered: Any) {
        confirmChoice(sheet, rendered, null)
    }

    private fun confirmChoice(
        sheet: LibraryPlayWithSheet,
        rendered: Any,
        resumed: LibraryPlayWithState.SavedNotSent?,
    ) {
        if (host.playWithSlot.prompt != null || !live(sheet) || !sheet.inFront()) return
        val state = sheet.state
        if (resumed != null && state !== resumed) return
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
            if (state is LibraryPlayWithState.Review) host.mixedRoutes.localCommand(shown, command) ?: return
            else sheet.mixedCommand ?: return
        }
        val resolveOnly = mixed != null && state is LibraryPlayWithState.ChoiceFailed
        if (!sheet.admit(rendered)) return
        sheet.mixedCommand = mixed
        sheet.job?.cancel()
        val op = sheet.begin(LibraryPlayWithState.PendingChoice(option, choices, command))
        sheet.job = host.scope.launch {
            val gameId = sheet.game.gameId.toString()
            val result = acknowledged?.saved ?: if (mixed == null) host.launcher.choose(command)
            else if (resolveOnly) host.mixedRoutes.saveLocal(mixed, resolveOnly = true)
            else host.launcher.chooseCanonical(command) { checked ->
                if (checked != mixed.local) LaunchChoiceResult.InvalidCommand
                else host.mixedRoutes.saveLocal(mixed, resolveOnly = false)
            }
            if (!live(sheet) ||
                !sheet.owns(op) { it is LibraryPlayWithState.PendingChoice && it.command === command }
            ) return@launch
            if (result !is LaunchChoiceResult.Durable) {
                sheet.finish(
                    op,
                    if (result is LaunchChoiceResult.Unknown) {
                        LibraryPlayWithState.ChoiceFailed(option, choices, command)
                    } else LibraryPlayWithState.ChoiceChanged,
                )
                return@launch
            }
            val confirmation = acknowledged ?: RouteConfirmation(command, result)
            if (!sheet.inFront() || resolveOnly) {
                sheet.finish(op, LibraryPlayWithState.SavedNotSent(option, choices, confirmation)); return@launch
            }
            sheet.publish(op, LibraryPlayWithState.Dispatching(option, choices, confirmation))
            val shownBefore = host.getMessage()
            val owns = {
                live(sheet) && sheet.inFront() && sheet.owns(op) { it is LibraryPlayWithState.Dispatching }
            }
            val target = LaunchTarget(gameId, sheet.platformId)
            val review = PreLaunchReview()
            val context = host.context.applicationContext
            fun evaluate(checked: RouteChoices, identity: String) = review.allowsConfirmed(checked, option) { pkg ->
                evaluatePreLaunchForRoute(context, target.platformId, pkg, identity)
            }
            val verify = if (mixed == null) null else suspend { host.mixedRoutes.current(mixed) }
            val sent = host.launcher.launchConfirmedReviewed(
                target, RETURN_LIBRARY, option.routeId, confirmation, verify, owns,
                review = if (resumed == null) ::evaluate else null,
            )
            val system = SearchLibrary.systemName(sheet.platformId)
            val current = live(sheet) && sheet.owns(op) { it is LibraryPlayWithState.Dispatching }
            if (sent is LaunchOutcome.Sent) {
                if (current || host.getMessage() == shownBefore) {
                    host.setMessage(launchMessage(host.resources, sent, system))
                }
            }
            if (!current) return@launch
            if (sent is LaunchOutcome.NeedsChoice) {
                val gate = review.offerFor(sent.choices)
                if (gate == null || mixed != null && !host.mixedRoutes.current(mixed)) {
                    // Saving changed both halves of a mixed choice. Only a fresh joint read can offer them again.
                    sheet.finish(op, if (mixed == null) LibraryPlayWithState.Ready(sent.choices)
                        else LibraryPlayWithState.ChoiceChanged)
                    return@launch
                }
                val show = owns()
                val saved = LibraryPlayWithState.SavedNotSent(option, choices, confirmation)
                // The prompt takes focus. End Dispatching first so inputLost cannot retire this saved choice.
                sheet.finish(op, saved)
                if (show) offerAfterChoice(sheet, saved, gate)
                return@launch
            }
            if (sent !is LaunchOutcome.Sent) {
                val msg = launchMessage(host.resources, sent, system)
                host.setLaunchNotice(
                    msg?.let {
                        LibraryLaunchNotice(
                            gameId, sheet.authority, it,
                            if (sent is LaunchOutcome.Refused && sent.reason == LaunchOutcome.Reason.NoEmulator) {
                                EmulatorInstallHelp.forPlatform(sheet.platformId)
                            } else null,
                            copyAndPlay = keptCopiesOffered && sent is LaunchOutcome.Refused &&
                                sent.reason == LaunchOutcome.Reason.NeedsDeviceStorage,
                        )
                    },
                    msg,
                )
            }
            close(sheet)
        }
    }

    private fun offerAfterChoice(
        sheet: LibraryPlayWithSheet,
        saved: LibraryPlayWithState.SavedNotSent,
        gate: PreLaunchGateDecision,
    ) {
        val slot = host.playWithSlot
        val window = sheet.press.host ?: return
        val source = LibraryPlaySource(sheet.game, sheet.authority, sheet.origin, host.viewingGameId())
        slot.offerForSheet(sheet, gate, ownsSource = {
            slot === host.playWithSlot && !host.isSelecting() && window.isAttachedToWindow &&
                sheet.press.host === window &&
                source.matches(host.liveAuthority(), host.currentGames(), host.viewingGameId())
        }) { rendered, current ->
            host.scope.whenInFront(window, current) {
                if (current()) confirmChoice(sheet, rendered, saved)
            }
        }
    }

    fun providerPick(sheet: LibraryPlayWithSheet, rendered: Any, option: ProviderPlayOption) {
        val ready = ((sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Ready)
            ?: sheet.mixedProviders?.takeIf {
                sheet.state is LibraryPlayWithState.Ready || sheet.state == LibraryPlayWithState.Unavailable
            }?.let { ProviderPlayWithState.Ready(it) } ?: return
        val offered = ready.choices.options.any { it === option } && option.available
        if (!offered || !live(sheet) || !sheet.inFront()) return
        if (!sheet.admit(rendered)) return
        val review = ProviderPlayWithState.Review(ready.choices, option, ready.choices.ask)
        sheet.begin(LibraryPlayWithState.Provider(review))
    }

    fun providerAsk(sheet: LibraryPlayWithSheet, rendered: Any) {
        val review = (sheet.state as? LibraryPlayWithState.Provider)?.value as? ProviderPlayWithState.Review ?: return
        if (!live(sheet) || !sheet.inFront() || !sheet.admit(rendered)) return
        sheet.begin(LibraryPlayWithState.Provider(review.copy(ask = !review.ask)))
    }

    fun providerConfirm(sheet: LibraryPlayWithSheet, rendered: Any, resolveOnly: Boolean = false) {
        val pending = (sheet.state as? LibraryPlayWithState.Provider)?.value?.pending(resolveOnly) ?: return
        if (!live(sheet) || !sheet.inFront() || !sheet.admit(rendered)) return
        val op = sheet.begin(LibraryPlayWithState.Provider(pending))
        fun owns() = live(sheet) && sheet.owns(op) {
            it is LibraryPlayWithState.Provider && it.value === pending
        }
        sheet.job = host.scope.launch {
            val result = if (resolveOnly) host.providerChoices.resolve(pending.choices, pending.option, pending.command)
            else host.providerChoices.choose(pending.choices, pending.option, pending.command)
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
            val started = host.providerPlay.startSelected(result.value) { owns() && sheet.inFront() }
            if (!owns()) return@launch
            val msg = started.text()?.let(host.resources::getString)
            host.setLaunchNotice(
                msg?.let { LibraryLaunchNotice(sheet.game.gameId.toString(), sheet.authority, it, null) },
                msg,
            )
            if (started == UnifiedProviderStart.Sent || started is UnifiedProviderStart.Said) close(sheet)
            else sheet.finish(op, LibraryPlayWithState.Provider(ProviderPlayWithState.SavedNotSent(started.text())))
        }
    }

    fun requestCoreAccess(sheet: LibraryPlayWithSheet, rendered: Any, request: RetroArchCoreAccessRequest) {
        if (host.playWithSlot.coreAccess != null || !live(sheet) || !sheet.inFront()) return
        val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return
        if (choices.coreAccessRequests.none { it === request } || !host.launcher.retireBeforeDispatch() ||
            !sheet.admit(rendered)
        ) return
        host.playWithSlot.handToCoreAccess(sheet, LibraryCoreAccess(sheet, request, host.viewingGameId()))
    }

    fun inputLost(sheet: LibraryPlayWithSheet) {
        if (!live(sheet) || !host.launcher.retireBeforeDispatch()) return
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
}

/** Hosts RetroArch core-access selection, GameView details, GameOptions, and the Play With dialog over the grid. */
@Composable
internal fun LibraryPlayWithOverlaysHost(
    theme: Theme,
    art: GameArt,
    controller: LibraryPlayWithController,
    playWithSlot: LibraryPlayWithSlot<LibraryCoreAccess>,
    playWithForValue: String?,
    lifecycle: Lifecycle,
    started: Boolean,
    renderedAuthority: PlayWithAuthority,
    liveAuthority: () -> PlayWithAuthority,
    currentGames: List<LibraryGamePreview>,
    liveCurrentGames: () -> List<LibraryGamePreview>,
    viewing: String?,
    liveViewing: () -> String?,
    detailsReturn: Any?,
    gameLaunchNotice: LibraryLaunchNotice?,
    options: OptionsOpening?,
    hiddenOnly: Boolean,
    canStartSelecting: Boolean,
    onCloseViewing: () -> Unit,
    onFavorite: (LibraryGamePreview) -> Unit,
    onDismissOptions: (OptionsOpening) -> Unit,
    onStartSelecting: (Any) -> Unit,
    onHideFromOptions: (OptionsOpening) -> Unit,
    onCoreAccessMessage: (Int) -> Unit,
) {
    val playWith = playWithSlot.sheet
    val prompt = playWithSlot.prompt
    if (prompt != null) SideEffect { playWithSlot.retireStalePrompt() }
    val coreAccess = playWithSlot.coreAccess
    coreAccess?.let { pending ->
        val sameView = viewing == pending.viewed && coreAccessView(pending.sheet.authority, liveAuthority()) &&
            currentGames.any { it === pending.sheet.game }
        if (sameView) key(pending) {
            CoreAccessSelection(
                theme, pending.request,
                owns = {
                    playWithSlot.coreAccess === pending && liveStarted(lifecycle) && liveViewing() == pending.viewed &&
                        coreAccessView(pending.sheet.authority, liveAuthority()) &&
                        liveCurrentGames().any { it === pending.sheet.game }
                },
            ) { result ->
                if (playWithSlot.endCoreAccess(pending)) {
                    onCoreAccessMessage(coreAccessMessage(result))
                }
            }
        } else LaunchedEffect(pending) { playWithSlot.endCoreAccess(pending) }
    }
    viewing?.let { id -> currentGames.firstOrNull { it.gameId.toString() == id } }?.let { game ->
        val entryAuthority = renderedAuthority
        val entry = remember(game, entryAuthority) {
            if (game.platformId == null || PlayBlock.reason(game.platformId) == null) {
                ({ controller.open(game, entryAuthority, PlayWithOrigin.DETAILS) })
            } else null
        }
        val launchNotice = gameLaunchNotice?.takeIf {
            it.gameId == game.gameId.toString() && it.authority.matches(entryAuthority)
        }
        LaunchedEffect(entry, started, playWithForValue) {
            if (playWithSlot.reopensFor(game.gameId.toString())) entry?.invoke()
        }
        GameView(
            theme, game, art,
            onPlay = {},
            onFavorite = { onFavorite(game) },
            onClose = { if (playWithSlot.sheet == null && playWithSlot.prompt == null) onCloseViewing() },
            onPlayWith = entry,
            playWithOpen = playWith != null,
            playWithOwner = entryAuthority,
            playWithReturn = detailsReturn,
            onLaunch = { window -> controller.play(game, entryAuthority, PlayWithOrigin.DETAILS, window) },
            launchStatus = launchNotice?.text,
            installHelp = launchNotice?.help,
            copyAndPlay = launchNotice?.copyAndPlay == true,
            launchPrompt = if (playWith == null && prompt?.fromDetails == true) {
                { LibraryPreLaunchDialog(theme, playWithSlot, prompt) }
            } else null,
        )
    }
    options?.let { opening ->
        val game = opening.game
        val entry = remember(opening) {
            if (game.platformId == null || PlayBlock.reason(game.platformId) == null) {
                ({ controller.open(game, opening.authority, PlayWithOrigin.OPTIONS) })
            } else null
        }
        GameOptions(
            theme, opening, game, hidden = hiddenOnly,
            onDismiss = { onDismissOptions(opening) },
            onPlayWith = entry?.let { open -> { pressed: Any -> if (pressed === options) open() } },
            onSelect = if (canStartSelecting) onStartSelecting else null,
            onHide = { pressed -> if (pressed === opening) onHideFromOptions(opening) },
        )
    }
    playWith?.let { sheet ->
        val chooser: @Composable () -> Unit = {
            LibraryPlayWithDialog(
                theme, sheet, GameTitles.clean(sheet.game.title ?: ""),
                onPick = { rendered, option -> controller.pick(sheet, rendered, option) },
                onConfirm = { rendered -> controller.confirm(sheet, rendered) },
                onScope = { rendered, scope -> controller.edit(sheet, rendered, scope) },
                onAsk = { rendered -> controller.edit(sheet, rendered) },
                onInputLost = { controller.inputLost(sheet) },
                onRetryRead = { rendered ->
                    if (controller.live(sheet) && sheet.inFront() &&
                        (sheet.state is LibraryPlayWithState.Ready ||
                            sheet.state == LibraryPlayWithState.Unavailable ||
                            sheet.state == LibraryPlayWithState.ChoiceChanged ||
                            sheet.state is LibraryPlayWithState.ChoiceFailed) &&
                        sheet.admit(rendered)
                    ) controller.read(sheet)
                },
                onClose = { rendered -> controller.close(sheet, rendered) },
                onCoreAccess = { rendered, request -> controller.requestCoreAccess(sheet, rendered, request) },
                providerContent = if (sheet.game.platformId != null &&
                    sheet.state !is LibraryPlayWithState.Provider &&
                    (sheet.mixedProviders == null || sheet.state !is LibraryPlayWithState.Ready &&
                        sheet.state != LibraryPlayWithState.Unavailable)
                ) null else { rendered ->
                    val mixed = sheet.mixedProviders
                    if (mixed != null && sheet.state !is LibraryPlayWithState.Provider) {
                        PlayWithBody(
                            theme, sheet.state, rendered,
                            onPick = { token, option -> controller.pick(sheet, token, option) },
                            onConfirm = { token -> controller.confirm(sheet, token) },
                            onScope = { token, scope -> controller.edit(sheet, token, scope) },
                            onAsk = { token -> controller.edit(sheet, token) },
                            onRetryRead = { token ->
                                if (controller.live(sheet) && sheet.inFront() && sheet.admit(token)) {
                                    controller.read(sheet)
                                }
                            },
                            onCoreAccess = { token, request -> controller.requestCoreAccess(sheet, token, request) },
                        )
                    }
                    val state = (sheet.state as? LibraryPlayWithState.Provider)?.value
                        ?: mixed?.let { ProviderPlayWithState.Ready(it, hideLocal = true) }
                        ?: ProviderPlayWithState.Loading
                    ProviderPlayWithBody(
                        theme, state, rendered,
                        onPick = { token, option -> controller.providerPick(sheet, token, option) },
                        onAsk = { token -> controller.providerAsk(sheet, token) },
                        onConfirm = { token -> controller.providerConfirm(sheet, token) },
                        onRead = { token ->
                            if (controller.live(sheet) && sheet.inFront() && sheet.admit(token)) {
                                controller.read(sheet)
                            }
                        },
                        onResolve = { token -> controller.providerConfirm(sheet, token, resolveOnly = true) },
                    )
                },
            )
            if (prompt != null) LibraryPreLaunchDialog(theme, playWithSlot, prompt)
        }
        if (sheet.origin == PlayWithOrigin.DETAILS) CompanionGameDetails(content = chooser) else chooser()
    }
    if (playWith == null && prompt != null && !prompt.fromDetails) LibraryPreLaunchDialog(theme, playWithSlot, prompt)
}

@Composable
internal fun LibraryPreLaunchDialog(theme: Theme, slot: LibraryPlayWithSlot<*>, prompt: PendingPreLaunchPrompt) {
    key(prompt) {
        PreLaunchAutomationPromptHost(theme, prompt, isCurrent = { slot.ownsPrompt(prompt) }) { proceed ->
            slot.finishPrompt(prompt, proceed)
        }
    }
}
