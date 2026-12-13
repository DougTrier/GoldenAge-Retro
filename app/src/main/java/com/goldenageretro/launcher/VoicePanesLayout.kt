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
import androidx.compose.foundation.gestures.PressGestureScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Core-access and Play With overlays rendered above [VoiceScreen]. */
@Composable
internal fun VoicePlayWithOverlays(
    theme: Theme,
    resources: Resources,
    lifecycle: Lifecycle,
    coreAccess: VoiceCoreAccess?,
    playWith: VoicePlayWith?,
    isCoreAccessCurrent: (VoiceCoreAccess) -> Boolean,
    onClearCoreAccess: (VoiceCoreAccess) -> Unit,
    onCoreAccessResult: (VoiceCoreAccess, Int) -> Unit,
    isSheetLive: (VoicePlayWith) -> Boolean,
    onUpdateSheet: (VoicePlayWith) -> Unit,
    onConfirm: (VoicePlayWith) -> Unit,
    onInputLost: (VoicePlayWith) -> Unit,
    onDismiss: (VoicePlayWith) -> Unit,
    onRetry: (VoicePlayWith) -> Unit,
    onRequestCoreAccess: (VoicePlayWith, Any, RetroArchCoreAccessRequest) -> Unit,
    onProviderPick: (VoicePlayWith, Any, ProviderPlayOption) -> Unit,
    onProviderAsk: (VoicePlayWith, Any) -> Unit,
    onProviderConfirm: (VoicePlayWith, Any, Boolean) -> Unit,
    onProviderRead: (VoicePlayWith, Any) -> Unit,
) {
    coreAccess?.let { pending ->
        if (isCoreAccessCurrent(pending)) key(pending) {
            CoreAccessSelection(theme, pending.request, owns = {
                isCoreAccessCurrent(pending) && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }) { result ->
                if (isCoreAccessCurrent(pending)) onCoreAccessResult(pending, coreAccessMessage(result))
            }
        } else {
            LaunchedEffect(pending) { onClearCoreAccess(pending) }
        }
    }
    playWith?.let { sheet ->
        PlayWithSheet(
            theme, sheet.game.title, sheet.quick, sheet.state, sheet.window.press,
            onPick = { option: RouteOption ->
                if (!isSheetLive(sheet)) return@PlayWithSheet
                val choices = (sheet.state as? LibraryPlayWithState.Ready)?.choices ?: return@PlayWithSheet
                if (choices.options.none { it === option } || option.fingerprint == null) return@PlayWithSheet
                onUpdateSheet(
                    sheet.copy(
                        state = LibraryPlayWithState.Review(
                            choices, option, choices.initialScope, choices.preferences.askEveryTime,
                        ),
                    ),
                )
            },
            onConfirm = { onConfirm(sheet) },
            onScope = { scope: LaunchChoiceScope ->
                if (isSheetLive(sheet)) {
                    (sheet.state as? LibraryPlayWithState.Review)?.let {
                        onUpdateSheet(sheet.copy(state = it.copy(scope = scope)))
                    }
                }
            },
            onAsk = {
                if (isSheetLive(sheet)) {
                    (sheet.state as? LibraryPlayWithState.Review)?.let {
                        onUpdateSheet(sheet.copy(state = it.copy(askEveryTime = !it.askEveryTime)))
                    }
                }
            },
            onInputLost = { onInputLost(sheet) },
            onDismiss = { onDismiss(sheet) },
            onRetry = { onRetry(sheet) },
            onCoreAccess = { rendered, request -> onRequestCoreAccess(sheet, rendered, request) },
            providerContent = if (sheet.state !is LibraryPlayWithState.Provider &&
                (sheet.mixedProviders == null || sheet.state !is LibraryPlayWithState.Ready &&
                    sheet.state != LibraryPlayWithState.Unavailable)
            ) null else { rendered ->
                val state = (sheet.state as? LibraryPlayWithState.Provider)?.value
                    ?: sheet.mixedProviders?.let { ProviderPlayWithState.Ready(it, hideLocal = true) }
                    ?: ProviderPlayWithState.Unavailable
                ProviderPlayWithBody(
                    theme, state, rendered,
                    onPick = { token, option -> onProviderPick(sheet, token, option) },
                    onAsk = { token -> onProviderAsk(sheet, token) },
                    onConfirm = { token -> onProviderConfirm(sheet, token, false) },
                    onRead = { token -> onProviderRead(sheet, token) },
                    onResolve = { token -> onProviderConfirm(sheet, token, true) },
                )
            },
        )
    }
}

/** Responsive voice talk/card + results split/stack layout extracted from [VoiceScreen]. */
@Composable
internal fun VoiceAdaptivePanes(
    theme: Theme,
    context: Context,
    modifier: Modifier,
    talk: TalkState,
    open: Boolean,
    onDevice: Boolean,
    voiceOn: Boolean,
    onToggleVoice: () -> Unit,
    controller: VoiceController,
    onDown: () -> Unit,
    onAllowMicrophone: () -> Unit,
    words: String?,
    games: List<SearchGame>,
    outcome: VoiceOutcome?,
    showCard: Boolean,
    cardGame: SearchGame?,
    art: GameArt,
    cardHold: suspend PressGestureScope.() -> Unit,
    launchMessage: String?,
    list: LazyListState,
    revealed: String?,
    reveal: FocusRequester,
    onLookUpDetails: (() -> Unit)?,
    localSection: LocalSection,
    searchScope: LocalSearchScope,
    onChangeScope: (LocalSearchScope) -> Unit,
    onChoose: (SearchGame) -> Unit,
    onMore: (SearchGame) -> Unit,
    onFocusGame: (SearchGame) -> Unit,
) {
    @Composable
    fun VoicePanes(
        talkModifier: Modifier,
        cardModifier: Modifier,
        resultsModifier: Modifier,
        stacked: Boolean,
        scrollTalkTitle: Boolean = false,
    ) {
        val shown = cardGame
        // A question replaces the talk control and the hold hint, in compact type and buttons, so its answers are
        // always in view on the smallest screen without scrolling (INV-175).
        val question = talk == TalkState.NeedsPermission || talk == TalkState.NeedsNetworkChoice ||
            talk == TalkState.Unavailable(Unavailability.NetworkDeclined)
        if (showCard && shown != null) {
            GameCard(
                theme, shown, art, open, cardHold,
                onPlay = { onChoose(shown) },
                onMore = { onMore(shown) },
                onToggleTalk = { if (talk is TalkState.Listening) controller.release() else onDown() },
                modifier = cardModifier,
            )
        } else {
            Pane(
                theme, stringResource(R.string.voice_title), talkModifier, fill = !stacked,
                scrollTitle = scrollTalkTitle,
                trailing = {
                    // On by default; off stops Hold Y everywhere and never asks for the microphone (Doug 2026-09-28).
                    Action(
                        stringResource(if (voiceOn) R.string.voice_switch_on else R.string.voice_switch_off),
                        theme, compact = true,
                    ) { onToggleVoice() }
                },
                actions = {
                    when {
                        question -> Unit
                        open && onDevice ->
                            Copy(stringResource(R.string.voice_let_go), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        open -> Copy(
                            stringResource(R.string.voice_network_in_use), theme, MetricRole.CAPTION, ColorRole.ACCENT,
                        )
                        (outcome as? VoiceOutcome.Results)?.page?.totalMatches?.let { it > 0 } == true -> Copy(
                            stringResource(R.string.voice_choose_or_again), theme, MetricRole.CAPTION, ColorRole.MUTED,
                        )
                        outcome != null ->
                            Copy(stringResource(R.string.voice_again), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        else ->
                            Copy(stringResource(R.string.voice_hold_hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    }
                },
            ) {
                if (!question) TalkButton(theme, open, onDown, controller::release, compact = stacked)
                when (talk) {
                    TalkState.NeedsPermission,
                    TalkState.NeedsNetworkChoice,
                    TalkState.Unavailable(Unavailability.NetworkDeclined),
                    -> TalkQuestion(theme, talk, controller, onAllowMicrophone)
                    TalkState.Unavailable(Unavailability.NoRecognizer) ->
                        Copy(stringResource(R.string.voice_no_recognizer), theme, color = ColorRole.ACCENT)
                    TalkState.Unavailable(Unavailability.NoMicrophone) ->
                        Copy(stringResource(R.string.voice_no_microphone), theme, color = ColorRole.ACCENT)
                    TalkState.Unavailable(Unavailability.MicrophoneMuted) ->
                        Copy(stringResource(R.string.voice_microphone_muted), theme, color = ColorRole.ACCENT)
                    TalkState.Unavailable(Unavailability.MicrophoneUnknown) ->
                        Copy(stringResource(R.string.voice_microphone_unknown), theme, color = ColorRole.ACCENT)
                    TalkState.Unavailable(Unavailability.MicrophoneDisconnected) ->
                        Copy(stringResource(R.string.voice_microphone_disconnected), theme, color = ColorRole.ACCENT)
                    is TalkState.Failed -> Copy(
                        stringResource(
                            when (talk.reason) {
                                TalkFailure.NoResult -> R.string.voice_no_result
                                TalkFailure.AudioError -> R.string.voice_audio_error
                                TalkFailure.RecognizerError -> R.string.voice_error
                            },
                        ),
                        theme, color = ColorRole.ACCENT,
                    )
                    is TalkState.Heard -> Copy(stringResource(R.string.voice_you_said, talk.text), theme)
                    else -> Copy(VoiceSteps.said(words, games), theme)
                }
            }
        }
        VoiceResultsPane(
            theme, outcome, resultsModifier, onChoose, launchMessage, onMore,
            onFocus = onFocusGame, primaryRow = showCard,
            selected = cardGame?.gameId, onSelect = onFocusGame, list, revealed, reveal,
            onLookUpDetails, local = localSection,
            scope = searchScope.takeIf { words != null }, onScope = onChangeScope,
        )
    }

    val gap = theme.metric(MetricRole.GAP).dp
    // Reserve a results heading and two action rows before the shell measures its scrolling header (INV-571).
    val textRow = (theme.metric(MetricRole.BODY) * LocalDensity.current.fontScale * 1.5f).dp
    val actionRow = maxOf(theme.metric(MetricRole.ACTION).dp, textRow)
    val resultsFloor = maxOf(theme.metric(MetricRole.COMPACT).dp, textRow) + actionRow * 2 + gap * 4
    val reportFloor = LocalPageFloor.current
    val ordinaryFloor = theme.metric(MetricRole.ACTION).dp
    DisposableEffect(reportFloor, ordinaryFloor) {
        onDispose { reportFloor(ordinaryFloor) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        SideEffect {
            reportFloor(if (maxWidth < NARROW) resultsFloor else ordinaryFloor)
        }
        val talkLimit = maxHeight * TALK_SHARE
        if (maxWidth < NARROW && maxHeight < SHORT_VOICE) {
            Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap)) {
                VoicePanes(
                    Modifier.fillMaxWidth().heightIn(max = resultsFloor),
                    Modifier.fillMaxWidth().height(resultsFloor),
                    Modifier.fillMaxWidth().height(resultsFloor),
                    stacked = true,
                    scrollTalkTitle = true,
                )
            }
        } else if (maxWidth < NARROW) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                VoicePanes(
                    Modifier.fillMaxWidth().heightIn(max = talkLimit),
                    Modifier.fillMaxWidth().weight(1f),
                    Modifier.fillMaxWidth().weight(1f),
                    stacked = true,
                )
            }
        } else {
            Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
                val half = Modifier.weight(1f).fillMaxSize()
                VoicePanes(half, half, half, stacked = false)
            }
        }
    }
}
