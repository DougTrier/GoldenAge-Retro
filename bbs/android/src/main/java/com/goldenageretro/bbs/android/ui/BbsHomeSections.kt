/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.bbs.BbsDesk
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.android.AndroidBbs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.goldenageretro.bbs.android.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.DisposableEffect
import com.goldenageretro.bbs.BbsSounds
import com.goldenageretro.bbs.ConnectPacing
import com.goldenageretro.bbs.ModemChoreography
import com.goldenageretro.bbs.ModemTimingProfile
import com.goldenageretro.bbs.android.CallSounds
import androidx.compose.foundation.focusGroup
import com.goldenageretro.bbs.BbsGuest
import com.goldenageretro.bbs.VoiceMail
import com.goldenageretro.bbs.android.DebugHookGuard
import com.goldenageretro.bbs.android.HotlineVoice
import com.goldenageretro.bbs.android.VoicePlayer
import com.goldenageretro.bbs.android.VoiceRecorder
import com.goldenageretro.peer.relay.NostrEvent

/**
 * The hotline opened from Home's button (INV-758): its own call sounds, released when it closes; leaving the front ends
 * the call, so nothing plays over a game (INV-213).
 */
@Composable
internal fun ColumnScope.HotlineSection(theme: Theme, onBack: () -> Unit) {
    val context = LocalContext.current
    val sounds = remember { CallSounds(context.applicationContext) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                sounds.setForeground(false)
                onBack()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); sounds.release() }
    }
    HotlineCall(theme, sounds, onBack)
}

/** Where the hotline call is. */
internal enum class HotlineStage { DIALING, CONNECTING, PLAYING, NO_VOICE, SOUNDS_OFF, ENDED }

/**
 * The App Abuse Hotline's call (IMP-25.09): the recorded dial and connection sounds, then the message spoken on the
 * device through a telephone filter, its words shown as it plays. With call sounds off it is shown, not spoken. Local
 * only; hanging up stops every sound at once.
 */
@Composable
internal fun ColumnScope.HotlineCall(theme: Theme, sounds: CallSounds, onHangUp: () -> Unit) {
    val context = LocalContext.current
    val voice = remember { HotlineVoice(context.applicationContext) }
    val words = stringResource(R.string.hotline_message)
    val modem = com.goldenageretro.bbs.android.ui.modem.LocalModemController.current
    val modemCfg = com.goldenageretro.bbs.android.ui.modem.ModemSettingsStore.rememberConfig()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var stage by remember { mutableStateOf(HotlineStage.DIALING) }
    // Enforce foreground-only audio & mute sync for typed hotline calls too (INV-213 / ASTRA-BBS-03).
    DisposableEffect(lifecycle, voice, sounds) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            val stopped = event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                event == androidx.lifecycle.Lifecycle.Event.ON_STOP
            if (stopped) {
                voice.release()
                sounds.setForeground(false)
                onHangUp()
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    DisposableEffect(modem, sounds, voice) {
        val hotlineSessionId = modem?.beginSession() ?: 0L
        val prevPos = modem?.activeAudioPositionProvider
        val prevMute = modem?.onToggleMuteCallback
        val prevHangUp = modem?.onHangUpCall
        val posProvider: (ConnectPacing.Phase) -> Long = { phase -> sounds.playbackPositionMs(phase) }
        val muteHandler: (Boolean) -> Unit = { muted ->
            sounds.setMuted(muted)
            if (muted) voice.release()
        }
        modem?.activeAudioPositionProvider = posProvider
        modem?.onToggleMuteCallback = muteHandler
        modem?.onHangUpCall = onHangUp
        onDispose {
            voice.release()
            sounds.stop()
            if (modem != null) {
                modem.noteHangUp(expectedSessionId = hotlineSessionId, clearGlobalMeter = false)
                modem.clearSessionIfCurrent(hotlineSessionId)
                if (modem.activeAudioPositionProvider === posProvider) modem.activeAudioPositionProvider = prevPos
                if (modem.onToggleMuteCallback === muteHandler) modem.onToggleMuteCallback = prevMute
                if (modem.onHangUpCall === onHangUp) modem.onHangUpCall = prevHangUp
            }
        }
    }
    LaunchedEffect(Unit) {
        val on = withContext(Dispatchers.IO) { AndroidBbs.view(context).sounds }
        val activeSession = modem?.currentSessionId() ?: 0L
        sounds.setVolume(if (modemCfg.enabled) modemCfg.volume else 1.0f)
        sounds.setMuted(modemCfg.enabled && modem?.speakerMuted == true)
        if (on) {
            val useReduced = modemCfg.enabled && modemCfg.timingProfile == ModemTimingProfile.REDUCED
            val skipPacing = modemCfg.enabled && (
                modemCfg.timingProfile == ModemTimingProfile.INSTANT ||
                    modemCfg.timingProfile == ModemTimingProfile.DISABLED
                )
            modem?.activeCallTarget = "ABUSE HOTLINE · 800-555-0199"
            if (!skipPacing) {
                modem?.activeCallStatus = BbsDialer.Status.LOOKING
                modem?.activePacingPhase = ConnectPacing.Phase.DIALING
                withContext(Dispatchers.IO) {
                    runCatching { sounds.playOneShot(BbsSounds.relayClick()) }
                    runCatching { sounds.play(ConnectPacing.Phase.DIALING, reduced = useReduced) }
                }
                val dialWait = if (useReduced) {
                    ModemChoreography.REDUCED_DIAL_MS
                } else {
                    withContext(Dispatchers.IO) { sounds.dialMs }
                }
                delay(dialWait)
                stage = HotlineStage.CONNECTING
                modem?.activeCallStatus = BbsDialer.Status.CONNECTING
                modem?.activePacingPhase = ConnectPacing.Phase.HANDSHAKE
                withContext(Dispatchers.IO) {
                    runCatching { sounds.play(ConnectPacing.Phase.HANDSHAKE, reduced = useReduced) }
                }
                val handshakeWait = if (useReduced) {
                    ModemChoreography.REDUCED_HANDSHAKE_MS
                } else {
                    withContext(Dispatchers.IO) { sounds.handshakeMs }
                }
                delay(handshakeWait)
                sounds.stop()
            }
            stage = HotlineStage.PLAYING
            // Local voice skit keeps CD strictly dark (never fakes authenticated network carrier) and
            // drives RD directly from live PCM speech energy while OH remains lit and SD stays dark.
            modem?.localAudioPlaybackActive = true
            modem?.activePacingPhase = ConnectPacing.Phase.DONE
            modem?.activeCallStatus = BbsDialer.Status.CONNECTING
            val spoke = try {
                if (modem?.speakerMuted == true) {
                    false
                } else {
                    voice.speak(words) { active -> modem?.simulatedRxActive = active }
                }
            } finally {
                modem?.simulatedRxActive = false
                modem?.localAudioPlaybackActive = false
            }
            stage = if (spoke) HotlineStage.ENDED else HotlineStage.NO_VOICE
            modem?.noteHangUp(expectedSessionId = activeSession, clearGlobalMeter = false)
            modem?.clearSessionIfCurrent(activeSession)
            if (modemCfg.enabled && modemCfg.disconnectSoundsEnabled && modemCfg.soundsEnabled) {
                withContext(Dispatchers.IO) {
                    runCatching { sounds.playOneShot(com.goldenageretro.bbs.BbsSounds.carrierDrop()) }
                }
            }
        } else stage = HotlineStage.SOUNDS_OFF
    }
    Term(stringResource(R.string.hotline_title), theme, bold = true)
    Term(stringResource(when (stage) {
        HotlineStage.DIALING -> R.string.hotline_dialing
        HotlineStage.CONNECTING -> R.string.hotline_connecting
        HotlineStage.PLAYING -> R.string.hotline_playing
        HotlineStage.NO_VOICE -> R.string.hotline_no_voice
        HotlineStage.SOUNDS_OFF -> R.string.hotline_sounds_off
        HotlineStage.ENDED -> R.string.hotline_ended
    }), theme)
    if (stage >= HotlineStage.PLAYING) Column(Modifier.weight(1f).fillMaxWidth()
        .verticalScroll(rememberScrollState())) {
        Term(words, theme)
    } else Spacer(Modifier.weight(1f))
    TermButton(stringResource(if (stage >= HotlineStage.NO_VOICE) R.string.bbs_call_done
        else R.string.bbs_hang_up), theme, primary = true, onClick = onHangUp)
}

/** A classic CRT terminal button: crisp sharp bevel, subtle phosphor tint, inverted highlight when focused/selected. */
@Composable
internal fun TermButton(
    label: String,
    theme: Theme,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    centred: Boolean = false,
    selected: Boolean = false,
    compact: Boolean = false,
    fillWidth: Boolean = false,
    prefix: String? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val text = LocalTermText.current
    val active = focused || selected
    val shape = RoundedCornerShape(4.dp)
    val visualHeight = if (compact) 40.dp else maxOf(42.dp, theme.metric(MetricRole.COMPACT).dp)
    val touchHeight = maxOf(48.dp, visualHeight)
    val touchWidth = maxOf(48.dp, theme.metric(MetricRole.ACTION).dp)
    val bgColor = when {
        active -> theme.ink(text)
        primary -> theme.ink(text).copy(alpha = 0.14f)
        else -> theme.ink(text).copy(alpha = 0.05f)
    }
    val borderColor = when {
        focused -> theme.ink(ColorRole.FOCUS)
        selected || primary -> theme.ink(text)
        else -> theme.ink(text).copy(alpha = 0.55f)
    }
    val borderWidth = if (focused || primary) 1.5.dp else 1.dp
    Box(
        modifier.defaultMinSize(minWidth = touchWidth, minHeight = touchHeight)
            .then(if (primary) LocalBbsUiHost.current.primaryFocus else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val innerMod = if (fillWidth) Modifier.fillMaxWidth() else Modifier
        Row(
            innerMod.defaultMinSize(minWidth = theme.metric(MetricRole.ACTION).dp, minHeight = visualHeight)
                .background(bgColor, shape)
                .border(borderWidth, borderColor, shape)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = if (prefix != null && !centred) Arrangement.spacedBy(8.dp) else Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val type = theme.typography(TypeRole.BODY)
            val ink = theme.ink(if (active) ColorRole.TERMINAL else text).copy(alpha = if (enabled) 1f else 0.55f)
            if (prefix != null) {
                Box(Modifier.clearAndSetSemantics {}) {
                    androidx.compose.foundation.text.BasicText(
                        prefix,
                        style = TextStyle(
                            color = if (active) ink else theme.ink(text).copy(alpha = 0.70f),
                            fontSize = (theme.metric(MetricRole.CAPTION) * 0.92f).sp,
                            fontFamily = LocalBbsUiHost.current.fontFamily(type),
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
            androidx.compose.foundation.text.BasicText(
                label,
                style = TextStyle(
                    color = ink,
                    fontSize = (theme.metric(MetricRole.BODY) * if (compact) 0.90f else 0.95f).sp,
                    fontFamily = LocalBbsUiHost.current.fontFamily(type),
                    fontWeight = FontWeight(if (active || primary) 700 else 600),
                    textAlign = if (centred || prefix == null) {
                        androidx.compose.ui.text.style.TextAlign.Center
                    } else {
                        androidx.compose.ui.text.style.TextAlign.Start
                    },
                ),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun Boxed(theme: Theme, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    val ink = theme.ink(LocalTermText.current)
    Column(
        modifier.background(ink.copy(alpha = 0.04f), shape)
            .border(1.dp, ink.copy(alpha = 0.42f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Home(theme: Theme, view: AndroidBbs.View, refused: Boolean, onSwitch: () -> Unit,
    onManage: () -> Unit,
    onDevices: () -> Unit, onConnect: () -> Unit, onChat: () -> Unit, onVoice: () -> Unit, onBoards: () -> Unit,
        onFiles: () -> Unit,
    onHotline: () -> Unit) {
    val termInk = theme.ink(LocalTermText.current)
    // Masthead banner: board name, subtitle, and Abuse Hotline seated cleanly at the right edge (INV-758, INV-876).
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val besideTitle = hotlineBesideTitle(maxWidth, theme)
        val title: @Composable () -> Unit = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = if (besideTitle) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Term(
                    view.name, theme,
                    modifier = Modifier.semantics { heading() },
                    size = MetricRole.HEAD, bold = true, centred = !besideTitle,
                )
                Term(stringResource(R.string.bbs_private), theme, size = MetricRole.CAPTION, centred = !besideTitle)
            }
        }
        if (besideTitle) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.weight(1f)) { title() }
                TermButton(stringResource(R.string.hotline_quick_dial), theme, compact = true, onClick = onHotline)
            }
        } else {
            title()
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(termInk.copy(alpha = 0.35f)))
    // Unified Modem Power & Status Strip: fixed above scroll so the switch and state stay immediately visible.
    Boxed(theme, Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Term(
                    stringResource(if (view.on) R.string.bbs_state_on else R.string.bbs_state_off),
                    theme, bold = true,
                )
                if (!view.on) {
                    Term(stringResource(R.string.bbs_off_note), theme, size = MetricRole.CAPTION)
                } else if (!view.network) {
                    Term(stringResource(R.string.bbs_network_lost), theme, size = MetricRole.CAPTION, bold = true)
                }
            }
            TermButton(
                stringResource(if (view.on) R.string.bbs_turn_off else R.string.bbs_turn_on),
                theme, primary = true, compact = true, onClick = onSwitch,
            )
        }
    }
    val connected = if (view.network) view.connected else emptyList()
    // The choices and activity scroll together so short screens never clip content (INV-309).
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (refused) Term(stringResource(R.string.bbs_start_refused), theme, bold = true)
        Diagnostics(theme, view)
        // Uniform equal-width terminal menu grid with classic [1]..[7] keycap prefixes (INV-44).
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scaledWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = when {
                scaledWidth >= 660.dp -> 3
                scaledWidth >= 460.dp -> 2
                else -> 1
            }
            val actions = listOf(
                R.string.bbs_chat to onChat,
                R.string.bbs_files to onFiles,
                R.string.bbs_connect to onConnect,
                R.string.bbs_boards to onBoards,
                R.string.bbs_voice to onVoice,
                R.string.bbs_manage to onManage,
                R.string.bbs_devices to onDevices,
            ) + if (!hotlineBesideTitle(maxWidth, theme)) listOf(R.string.hotline_quick_dial to onHotline) else emptyList()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                actions.chunked(columns).forEachIndexed { rowIdx, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { colIdx, (label, action) ->
                            val num = rowIdx * columns + colIdx + 1
                            TermButton(
                                label = stringResource(label),
                                theme = theme,
                                modifier = Modifier.weight(1f),
                                compact = columns >= 3,
                                fillWidth = true,
                                prefix = "[$num]",
                                onClick = action,
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Boxed(theme, Modifier.fillMaxWidth()) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Term(
                    view.number?.let { stringResource(R.string.bbs_number, it) }
                        ?: stringResource(R.string.bbs_no_number),
                    theme, size = MetricRole.CAPTION, bold = true,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Term(
                    if (view.on) stringResource(R.string.bbs_friends_on, view.friendsOn, view.limit)
                    else stringResource(R.string.bbs_friends_none),
                    theme, size = MetricRole.CAPTION,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                Term(
                    stringResource(R.string.bbs_missed, view.missed.size),
                    theme, size = MetricRole.CAPTION,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                val stampFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                val stamp = remember(view.on, view.friendsOn, view.missed.size) { stampFormatter.format(Date()) }
                Term(
                    stamp,
                    theme, size = MetricRole.CAPTION,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        if (view.on && view.hostReceivingUnavailable) {
            Term(stringResource(R.string.bbs_relay_host_receiving_unavailable), theme, size = MetricRole.CAPTION)
        }
        if (connected.isNotEmpty() || view.missed.isNotEmpty()) {
            Boxed(theme, Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (connected.isNotEmpty()) {
                        Term(stringResource(R.string.bbs_connected), theme, bold = true)
                        connected.forEach { Term("● $it", theme, size = MetricRole.CAPTION) }
                    }
                    if (view.missed.isNotEmpty()) {
                        Term(stringResource(R.string.bbs_missed, view.missed.size), theme, bold = true)
                    }
                    view.missed.forEach {
                        val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.lastAt))
                        Term("${it.name}  ${it.number}  $at", theme, size = MetricRole.CAPTION)
                    }
                }
            }
        }
    }
}

/** The title and the hotline button share one line from this many action widths (INV-758). */
internal const val TITLE_ROW_WIDTHS = 8

/** True when the Abuse Hotline fits beside the BBS's title in [width]; otherwise it is the last of the choices. */
@Composable
internal fun hotlineBesideTitle(width: Dp, theme: Theme): Boolean =
    width / LocalDensity.current.fontScale.coerceAtLeast(1f) >= theme.metric(MetricRole.ACTION).dp * TITLE_ROW_WIDTHS

/**
 * A Home choice's share of its row: the characters its longer line needs when its words are split over two lines, plus
 * a margin for the button's padding (INV-759).
 */
fun twoLineShare(label: String): Float {
    val words = label.split(' ').filter { it.isNotEmpty() }
    val longest = words.maxOfOrNull { it.length } ?: 0
    var best = label.length
    for (cut in 1 until words.size) {
        val first = words.take(cut).joinToString(" ").length
        val second = words.drop(cut).joinToString(" ").length
        best = minOf(best, maxOf(first, second))
    }
    return (maxOf(longest, best) + 2).toFloat()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Incoming(theme: Theme, view: AndroidBbs.View, onChoose: (BbsDesk.Waiting, Choice) -> Unit) {
    val caller = view.waiting.first()
    // While this panel is up, the prompt over the rest of Goldenage stays away: the call is shown once.
    DisposableEffect(Unit) { incomingOnPage.value = true; onDispose { incomingOnPage.value = false } }
    // INV-286: focus arrives on the caller, never on a choice, so the first press lets nobody in.
    val here = remember(caller.number) { FocusRequester() }
    val inputModes = LocalInputModeManager.current
    val inputMode = inputModes.inputMode
    var panelHasFocus by remember(caller.number) { mutableStateOf(false) }
    val bindAnyButton = LocalBbsUiHost.current.bindAnyButton
    LaunchedEffect(caller.number, inputMode) { runCatching { here.requestFocus() } }
    DisposableEffect(caller.number, bindAnyButton, inputModes) {
        // Android can assign default focus while switching out of touch mode. That first press may only
        // restore caller focus; it must not activate a header action or an approval outside this panel.
        val unbind = bindAnyButton {
            if (inputModes.inputMode != InputMode.Keyboard || !panelHasFocus) {
                inputModes.requestInputMode(InputMode.Keyboard)
                runCatching { here.requestFocus() }
                true
            } else false
        }
        onDispose { unbind() }
    }
    val waited = ((AndroidBbs.elapsed() - caller.since) / 1000).coerceAtLeast(0)
    Term(stringResource(R.string.bbs_incoming), theme, size = MetricRole.HEAD, bold = true)
    Column(Modifier.weight(1f).fillMaxWidth().onFocusChanged { panelHasFocus = it.hasFocus }
        .focusGroup().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
    Boxed(theme, Modifier.fillMaxWidth().then(LocalBbsUiHost.current.primaryFocus).focusRequester(here).focusable()
        .semantics { contentDescription = "${caller.name} ${caller.number}" }) {
        Term(caller.name, theme, size = MetricRole.TITLE, bold = true)
        Term(stringResource(R.string.bbs_caller_number, caller.number), theme)
        Term(stringResource(R.string.bbs_waiting_for, waited / 60, waited % 60), theme)
        Term(stringResource(R.string.bbs_nothing_shared, view.friendsOn, view.limit), theme)
    }
    Term(stringResource(R.string.bbs_let_in_for, caller.name), theme, bold = true)
    // Letting someone into a full BBS tells them it is full: said before the choice, never learned afterwards
    // (INV-318).
    if (view.friendsOn >= view.limit) Term(stringResource(R.string.bbs_incoming_full, view.limit), theme, bold = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        TermButton(stringResource(R.string.bbs_one_hour), theme) { onChoose(caller, Choice.HOUR) }
        TermButton(stringResource(R.string.bbs_one_day), theme) { onChoose(caller, Choice.DAY) }
        TermButton(stringResource(R.string.bbs_always), theme) { onChoose(caller, Choice.ALWAYS) }
        TermButton(stringResource(R.string.bbs_decline), theme) { onChoose(caller, Choice.DECLINE) }
        TermButton(stringResource(R.string.bbs_block), theme) { onChoose(caller, Choice.BLOCK) }
    }
    view.messages.firstOrNull { it.fingerprint == NostrEvent.hex(caller.fingerprint) }?.let { message ->
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
            Term(stringResource(R.string.bbs_left_message, caller.name, message.durationMs / 1000 / 60,
                message.durationMs / 1000 % 60), theme)
            PlayButton(theme, message.audio)
        }
    }
    if (view.waiting.size > 1) {
        Term(stringResource(R.string.bbs_also_waiting, view.waiting.size - 1), theme, bold = true)
        view.waiting.drop(1).forEach { Term("${it.name}  ${it.number}", theme) }
    }
    Term(stringResource(R.string.bbs_incoming_foot), theme)
    }
}

/**
 * While waiting for the SYSOP (baseline 82): their greeting, played only when chosen, and this call's one voice
 * message —
 * recorded here (the microphone open only while recording, INV-295), checked, then sent. The BBS's answer is said.
 */
@Composable
internal fun WaitingVoice(theme: Theme, call: BbsDialer.View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // This call's one message (INV-869): hidden, the recording ends and nothing of it is sent (baseline 548; INV-161);
    // leaving the page stops it (INV-295).
    val recording = remember { VoiceNoteRecording() }
    RecordingFollowsThePage(recording)
    fun record() {
        val r = VoiceRecorder(context.cacheDir)
        recording.started(r)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (r.isCancelled) VoiceRecorder.Result.Cancelled else AndroidBbs.pcm(context)?.let(r::record)
            }
            recording.ended(result, R.string.bbs_message_refused)?.let { made ->
                val sent = AndroidBbs.call?.leaveMessage(made.audio) == true
                recording.kept(if (sent) null else R.string.bbs_message_refused)
            }
        }
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else recording.noMicrophone()
    }
    call.greeting?.let { g ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            Term(stringResource(R.string.bbs_greeting_waiting), theme)
            PlayButton(theme, g)
        }
    }
    val r = recording.recorder
    when {
        call.messageResult != null -> Term(stringResource(when (call.messageResult) {
            VoiceMail.Result.KEPT -> R.string.bbs_message_kept
            VoiceMail.Result.OFF -> R.string.bbs_message_off
            VoiceMail.Result.FULL -> R.string.bbs_message_full
            else -> R.string.bbs_message_refused
        }), theme, bold = true)
        call.messageSent -> Term(stringResource(R.string.bbs_message_sending), theme)
        r != null -> Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            val left = recording.secondsLeft()
            Term(androidx.compose.ui.res.pluralStringResource(R.plurals.bbs_recording_left, left, left), theme,
                bold = true)
            TermButton(stringResource(R.string.bbs_stop), theme) { r.stop() }
        }
        else -> TermButton(stringResource(R.string.bbs_leave_message), theme) {
            val allowed = (DebugHookGuard.isDebuggable(context) && AndroidBbs.pcmForTesting != null) ||
                context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (allowed) record() else permission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    recording.note?.let { Term(stringResource(it), theme) }
}

/**
 * A recording on this page follows it (INV-295): Goldenage hidden ends it and keeps nothing (baseline 548; INV-161);
 * the page going away stops it at once. While it runs, the time it has run is read for the time left.
 */
@Composable
internal fun RecordingFollowsThePage(recording: VoiceNoteRecording) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) recording.hidden()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); recording.leftPage() }
    }
    val following = recording.recorder
    LaunchedEffect(following) {
        val r = following ?: return@LaunchedEffect
        while (recording.follow(r, r.elapsedMs)) delay(RECORDING_POLL_MS)
    }
}

internal const val RECORDING_POLL_MS = 200L

/**
 * Plays [audio] when chosen, never by itself (INV-212), and only if Goldenage's check accepts it now (INV-294). A
 * refused
 * or unplayable file says so.
 */
@Composable
internal fun PlayButton(theme: Theme, audio: ByteArray) {
    val context = LocalContext.current
    val player = remember { VoicePlayer(context.cacheDir) }
    androidx.compose.runtime.DisposableEffect(player) { onDispose { player.stop() } }
    var failed by remember { mutableStateOf(false) }
    TermButton(stringResource(R.string.bbs_play), theme) { failed = !player.play(audio) }
    if (failed) Term(stringResource(R.string.bbs_cannot_play), theme)
}

/**
 * Voice mail (baseline 81): the greeting — Record (the microphone open only until Stop, 30 seconds or leaving the page,
 * with the time left shown; INV-295), Play, Delete — voice mail on or off (only with a greeting), and the messages.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Voice(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // The greeting's recording (INV-869): leaving the page stops it at once (INV-295). Goldenage hidden ends it and
    // keeps nothing of it: the greeting already kept stays as it was (baseline 548; INV-161), and the person is told on
    // return.
    val recording = remember { VoiceNoteRecording() }
    RecordingFollowsThePage(recording)
    fun record() {
        val r = VoiceRecorder(context.cacheDir)
        recording.started(r)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (r.isCancelled) return@withContext VoiceRecorder.Result.Cancelled
                val source = AndroidBbs.pcm(context) ?: return@withContext null
                r.record(source)
            }
            recording.ended(result, R.string.bbs_greeting_refused)?.let { made ->
                val saved = withContext(Dispatchers.IO) { AndroidBbs.setGreeting(context, made.audio) }
                recording.kept(if (saved) R.string.bbs_greeting_saved else R.string.bbs_greeting_refused)
            }
            onChanged()
        }
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else recording.noMicrophone()
    }
    fun act(block: () -> Unit) = scope.launch { performStateAction(block); onChanged() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_voice), theme, size = MetricRole.HEAD, bold = true)
    }
    Boxed(theme, Modifier.fillMaxWidth()) {
        Term(if (view.greeting != null) stringResource(R.string.bbs_greeting_length, view.greetingMs / 1000 / 60,
            view.greetingMs / 1000 % 60)
            else stringResource(R.string.bbs_no_greeting), theme, bold = true)
        val r = recording.recorder
        if (r != null) recording.secondsLeft().let { left ->
            Term(androidx.compose.ui.res.pluralStringResource(R.plurals.bbs_recording_left, left, left), theme,
                bold = true)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
            verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            if (r != null) TermButton(stringResource(R.string.bbs_stop), theme) { r.stop() }
            else TermButton(stringResource(R.string.bbs_record), theme) {
                val allowed = (DebugHookGuard.isDebuggable(context) && AndroidBbs.pcmForTesting != null) ||
                    context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (allowed) record() else permission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
            view.greeting?.let { g ->
                PlayButton(theme, g)
                TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.clearGreeting(context) } }
            }
        }
        recording.note?.let { Term(stringResource(it), theme) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        Term(stringResource(if (view.voiceOn) R.string.bbs_voice_on else R.string.bbs_voice_off), theme, bold = true)
        if (view.voiceOn) TermButton(stringResource(R.string.bbs_turn_off),
            theme) { act { AndroidBbs.setVoiceOn(context, false) } }
        else if (view.greeting != null) TermButton(stringResource(R.string.bbs_turn_on),
            theme) { act { AndroidBbs.setVoiceOn(context, true) } }
    }
    if (view.greeting == null) Term(stringResource(R.string.bbs_voice_needs_greeting), theme)
    Term(stringResource(R.string.bbs_messages, view.messages.size), theme, bold = true)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        view.messages.forEach { message ->
            androidx.compose.runtime.key(message.fingerprint) {
                Boxed(theme, Modifier.fillMaxWidth()) {
                    Term("${message.name}  ${message.number}  ${DateFormat.getDateTimeInstance(DateFormat.SHORT,
                        DateFormat.SHORT).format(Date(message.at))}  " +
                        "${message.durationMs / 1000 / 60}:${"%02d".format(message.durationMs / 1000 % 60)}", theme)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                        PlayButton(theme, message.audio)
                        TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.deleteMessage(context,
                            message.fingerprint) } }
                    }
                }
            }
        }
    }
}

/**
 * The BBS chat as the SYSOP sees it (baseline 80; the approved chat drawing): every line from connected friends and the
 * SYSOP, and the SYSOP's own line to all of them. Text only, at most 500 characters (INV-145); the BBS must be on.
 */
@Composable
internal fun ColumnScope.Chat(theme: Theme, view: AndroidBbs.View, onSend: (String) -> Unit, onBack: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    // The SYSOP's unsent line is typed text: a font, language, display-size or dark-mode change keeps it (INV-324,
    // baseline
    // 552). Sent lines are never saved here.
    var line by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    Term(stringResource(R.string.bbs_chat), theme, size = MetricRole.HEAD, bold = true)
    // Input and choices above the conversation: an on-screen keyboard can only ever cover conversation (INV-292).
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        fun send() { val text = line.trim(); if (text.isNotEmpty()) { onSend(text); line = "" } }
        if (view.on) Field(line, stringResource(R.string.bbs_field_chat), theme, Modifier.weight(1f),
            onAction = ::send) { line = it }
        if (view.on) TermButton(stringResource(R.string.bbs_send), theme) { send() }
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
    }
    Boxed(theme, Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            if (!view.on) Term(stringResource(R.string.bbs_chat_off), theme)
            else if (view.chat.isEmpty()) Term(stringResource(R.string.bbs_chat_empty), theme)
            view.chat.asReversed()
                .forEach {
                    val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.at))
                    Term("$at ${it.fromName}: ${it.text}", theme)
                }
        }
    }
}

/**
 * The caller's boards (baseline 86): the boards this friend may see; a board's posts newest first, and a post of
 * their own,
 * the field and its choices at the top (INV-293). Text only, cleaned by the BBS (INV-145, INV-300).
 */
@Composable
internal fun ColumnScope.CallerBoards(theme: Theme, call: BbsDialer.View, onHangUp: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    var board by rememberSaveable { mutableStateOf<String?>(null) }
    val open = board?.let { id -> call.boards.firstOrNull { it.id == id } }
    if (open == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(gap / 2)) { TermButton(stringResource(R.string.bbs_hang_up),
            theme, onClick = onHangUp) }
        if (call.boards.isEmpty()) Term(stringResource(R.string.bbs_no_boards_caller), theme)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(gap / 3)) {
            call.boards.forEach { b -> TermButton(b.name, theme) { board = b.id; AndroidBbs.call?.read(b.id) } }
        }
    } else OpenBoard(theme, open, call.posts[open.id].orEmpty(), onBack = { board = null })
}

@Composable
internal fun ColumnScope.OpenBoard(theme: Theme, open: BbsGuest.Board,
    posts: List<BbsGuest.Post>, onBack: () -> Unit) {
    val gap = theme.metric(MetricRole.GAP).dp
    val line = remember { TypedLine() }
    Term(open.name, theme, bold = true)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        fun post() { line.take()?.let { AndroidBbs.call?.post(open.id, it) } }
        Field(line.text, stringResource(R.string.bbs_field_post), theme, Modifier.weight(1f), onAction = ::post) {
            line.edit(it)
        }
        TermButton(stringResource(R.string.bbs_post), theme) { post() }
        TermButton(stringResource(R.string.bbs_back), theme, onClick = onBack)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        if (posts.isEmpty()) Term(stringResource(R.string.bbs_no_posts), theme)
        posts.sortedByDescending { it.at }.forEach { Term("${it.from}: ${it.text}", theme) }
    }
}

/**
 * The SYSOP's message boards (baseline 86; the approved Manage drawing): new boards, open or private; rename and
 * remove;
 * who may see a private board (access removed takes effect at once, INV-211); every post, newest first, with Delete.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Boards(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    // The board name being typed (INV-869): taken trimmed by New board, New private board or Rename.
    val name = remember { TypedLine() }
    fun act(block: () -> Unit) = scope.launch { performStateAction(block); onChanged() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_boards), theme, size = MetricRole.HEAD, bold = true)
    }
    Term(stringResource(R.string.bbs_board_name), theme, bold = true)
    // The name on its own line, its choices wrapping beneath: on one row a portrait screen squeezed the field to a
    // sliver.
    Field(name.text, stringResource(R.string.bbs_board_name), theme, Modifier.fillMaxWidth()) { name.edit(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        TermButton(stringResource(R.string.bbs_new_board), theme) {
            name.take()?.let { n -> act { AndroidBbs.createBoard(context, n, false) } }
        }
        TermButton(stringResource(R.string.bbs_new_private_board), theme) {
            name.take()?.let { n -> act { AndroidBbs.createBoard(context, n, true) } }
        }
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        if (view.boards.isEmpty()) Term(stringResource(R.string.bbs_no_boards), theme)
        view.boards.forEach { board ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                val kind = stringResource(if (board.isPrivate) R.string.bbs_board_private else R.string.bbs_board_open)
                Term("${board.name} · $kind", theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_rename_board), theme) {
                        name.take()?.let { n -> act { AndroidBbs.renameBoard(context, board.id, n) } }
                    }
                    TermButton(stringResource(R.string.bbs_remove_board),
                        theme) { act { AndroidBbs.removeBoard(context, board.id) } }
                }
                if (board.isPrivate) FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    view.devices.filter { !it.blocked }.forEach { device ->
                        val member = device.fingerprint in board.members
                        TermButton("${if (member) "✓" else "+"} ${device.name.ifEmpty { device.number }}", theme) {
                            act { AndroidBbs.setMember(context, board.id, device.fingerprint, !member) }
                        }
                    }
                }
                view.posts[board.id].orEmpty().sortedByDescending { it.at }.forEach { post ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                        Term("${post.fromName}: ${post.text}", theme, modifier = Modifier.weight(1f))
                        TermButton(stringResource(R.string.bbs_delete), theme) { act { AndroidBbs.deletePost(context,
                            board.id, post.id) } }
                    }
                }
            }
        }
    }
}
