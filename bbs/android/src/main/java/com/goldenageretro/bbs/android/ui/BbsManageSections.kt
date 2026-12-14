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

import com.goldenageretro.peer.meet.Rendezvous

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.bbs.BbsDesk
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.RelayFileDisposition
import com.goldenageretro.bbs.RelayFileRoute
import com.goldenageretro.bbs.PhoneBook
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.bbs.android.AbuseHotline
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import com.goldenageretro.bbs.ConnectPacing
import com.goldenageretro.bbs.android.CallSounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import com.goldenageretro.bbs.DeviceChoices
import com.goldenageretro.bbs.android.OwnedBbsStorage


/**
 * Trusted Devices (baseline 78; the approved drawing, r2): how many friends at once, every device decided on with how
 * long
 * it is let in, and missed calls that can be let in later. Each choice acts at once and is kept (INV-289).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Devices(theme: Theme, view: AndroidBbs.View, onLimit: (Int) -> Unit,
    onDecide: (String, AndroidBbs.Decision) -> Unit, onBack: () -> Unit) {
    var expanded by remember { mutableStateOf<String?>(null) }
    val gap = theme.metric(MetricRole.GAP).dp
    PageHeading(stringResource(R.string.bbs_devices), theme, onBack)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        Term(stringResource(R.string.bbs_friends_at_once), theme)
        TermButton(stringResource(R.string.bbs_fewer_friends), theme,
            enabled = view.limit > 1) { onLimit(view.limit - 1) }
        Term(view.limit.toString(), theme, bold = true)
        TermButton(stringResource(R.string.bbs_more_friends), theme,
            enabled = view.limit < 10) { onLimit(view.limit + 1) }
        Term(stringResource(R.string.bbs_one_to_ten), theme)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        if (view.devices.isEmpty()) Term(stringResource(R.string.bbs_no_devices), theme)
        view.devices.forEach { device ->
            val connected = device.fingerprint in view.connectedKeys
            Boxed(theme, Modifier.fillMaxWidth()) {
                val statusDot = if (connected) "●" else "○"
                Term("$statusDot ${device.name.ifEmpty { device.number }}  ${device.number}", theme, bold = true)
                Term(allowed(device), theme)
                TermButton(stringResource(R.string.bbs_device_actions), theme,
                    selected = expanded == device.fingerprint) {
                    expanded = if (expanded == device.fingerprint) null else device.fingerprint
                }
                if (expanded == device.fingerprint) {
                // Kick, which comes and goes with the friend, is last: nothing slides under a finger as they leave
                // (INV-558).
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    DeviceChoices.of(device.blocked, device.paused, connected,
                        device.length != null).forEach { choice ->
                        val (label, decision) = when (choice) {
                            DeviceChoices.Choice.UNBLOCK -> R.string.bbs_unblock to AndroidBbs.Decision.UNBLOCK
                            DeviceChoices.Choice.PAUSE -> R.string.bbs_pause to AndroidBbs.Decision.PAUSE
                            DeviceChoices.Choice.RESUME -> R.string.bbs_resume to AndroidBbs.Decision.RESUME
                            DeviceChoices.Choice.REMOVE -> R.string.bbs_remove to AndroidBbs.Decision.REMOVE
                            DeviceChoices.Choice.BLOCK -> R.string.bbs_block to AndroidBbs.Decision.BLOCK
                            DeviceChoices.Choice.KICK -> R.string.bbs_kick to AndroidBbs.Decision.KICK
                        }
                        TermButton(stringResource(label), theme) { onDecide(device.fingerprint, decision) }
                    }
                }
                }
            }
        }
        if (view.missed.isNotEmpty()) Term(stringResource(R.string.bbs_missed, view.missed.size), theme, bold = true)
        view.missed.forEach { call ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${call.name}  ${call.number}  ${DateFormat.getDateTimeInstance(DateFormat.SHORT,
                    DateFormat.SHORT).format(Date(call.lastAt))}", theme)
                Term(stringResource(R.string.bbs_let_in_for, call.name), theme)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_one_hour), theme) { onDecide(call.fingerprint,
                        AndroidBbs.Decision.HOUR) }
                    TermButton(stringResource(R.string.bbs_one_day), theme) { onDecide(call.fingerprint,
                        AndroidBbs.Decision.DAY) }
                    TermButton(stringResource(R.string.bbs_always), theme) { onDecide(call.fingerprint,
                        AndroidBbs.Decision.ALWAYS) }
                    TermButton(stringResource(R.string.bbs_block), theme) { onDecide(call.fingerprint,
                        AndroidBbs.Decision.BLOCK) }
                }
            }
        }
    }
}

/** How long a device is let in, as the drawing says it: Always, time left, not started, Paused, Blocked. */
@Composable
internal fun allowed(device: TrustStore.Device): String = when {
    device.blocked -> stringResource(R.string.bbs_allowed_blocked)
    device.paused -> stringResource(R.string.bbs_allowed_paused)
    device.length == TrustStore.Length.ALWAYS -> stringResource(R.string.bbs_always)
    device.endsAt == null -> stringResource(R.string.bbs_allowed_not_started,
        stringResource(if (device.length == TrustStore.Length.HOUR) R.string.bbs_one_hour else R.string.bbs_one_day))
    // On the trust store's own clock (INV-222): a clock set back never shows more time left than the approval has.
    else -> ((checkNotNull(device.endsAt) - AndroidBbs.steady()) / 60_000).coerceAtLeast(0).let { minutes ->
        if (minutes >= 60) stringResource(R.string.bbs_allowed_hours_left, minutes / 60, minutes % 60)
        else stringResource(R.string.bbs_allowed_minutes_left, minutes)
    }
}

/** An explicit app-owned choice remains reachable even when Android supplies a system tree picker. */
@Composable
internal fun InternalBbsFolderChoice(theme: Theme, updateCall: Boolean = false,
    chosen: (android.net.Uri, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // One choice per press, busy from the press itself: a quick second press never writes the folder twice (INV-879).
    val choosing = remember { BusyAction() }
    TermButton(stringResource(R.string.bbs_folder_internal), theme, enabled = !choosing.busy) {
        if (choosing.start()) scope.launch {
            try {
                val kept = withContext(Dispatchers.IO) {
                    val uri = OwnedBbsStorage.uri(context, "internal", "")
                    if (!AndroidBbs.setFolder(context, uri)) null else {
                        if (updateCall) AndroidBbs.updateCallDownloadFolder(context)
                        uri to AndroidBbs.folderName(context, uri)
                    }
                }
                if (kept == null) choosing.fail() else chosen(kept.first, kept.second)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                choosing.fail()
            } finally {
                choosing.end()
            }
        }
    }
    if (choosing.failed) Term(stringResource(R.string.bbs_folder_internal_failed), theme, bold = true)
}

/**
 * The BBS's name and welcome, saved as soon as typing pauses (INV-283; automatic persistence), with what happened
 * said.
 */
internal enum class SettingsPanel { ROOT, IDENTITY, STORAGE, APPEARANCE, CONNECTION }

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ColumnScope.Manage(theme: Theme, view: AndroidBbs.View, onGreen: (Boolean) -> Unit,
    onSounds: (Boolean) -> Unit,
    onBack: () -> Unit) {
    var panel by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsPanel.ROOT) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun back() { focus.clearFocus(); if (panel == SettingsPanel.ROOT) onBack() else panel = SettingsPanel.ROOT }
    BackHandler(enabled = panel != SettingsPanel.ROOT, onBack = ::back)
    if (panel == SettingsPanel.IDENTITY) { ManageName(theme, view, ::back); return }
    val title = when (panel) {
        SettingsPanel.ROOT -> R.string.bbs_manage
        SettingsPanel.STORAGE -> R.string.bbs_settings_storage
        SettingsPanel.APPEARANCE -> R.string.bbs_settings_appearance
        SettingsPanel.CONNECTION -> R.string.bbs_settings_connection
        SettingsPanel.IDENTITY -> R.string.bbs_settings_identity
    }
    PageHeading(stringResource(title), theme, ::back)
    androidx.compose.runtime.key(panel) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        val context = LocalContext.current
        when (panel) {
            SettingsPanel.ROOT -> listOf(SettingsPanel.IDENTITY to R.string.bbs_settings_identity,
                SettingsPanel.STORAGE to R.string.bbs_settings_storage,
                SettingsPanel.APPEARANCE to R.string.bbs_settings_appearance,
                SettingsPanel.CONNECTION to R.string.bbs_settings_connection).forEach { (destination, label) ->
                TermButton(stringResource(label), theme, Modifier.fillMaxWidth()) { panel = destination }
            }
            SettingsPanel.STORAGE -> {
                // The Goldenage BBS folder, chosen here before any call as well as from a call's
                // Files (baseline 90; INV-314).
                var folderLine by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) {
                    folderLine = withContext(Dispatchers.IO) {
                        AndroidBbs.folder(context)?.let { AndroidBbs.folderName(context, it) }
                    } ?: ""
                }
                val chooseFolder = LocalBbsUiHost.current.selectFolder(theme) { picked ->
                    val name = withContext(Dispatchers.IO) {
                        if (AndroidBbs.setFolder(context, picked)) AndroidBbs.folderName(context, picked) else null
                    }
                    if (name != null) folderLine = name
                    name != null
                }
                Term(stringResource(R.string.bbs_folder_title), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_folder_choose), theme) { chooseFolder() }
                    InternalBbsFolderChoice(theme) { _, name -> folderLine = name }
                    folderLine?.let { Term(if (it.isEmpty()) stringResource(R.string
                        .bbs_folder_none) else stringResource(R.string.bbs_folder_is, it), theme) }
                }
                Term(stringResource(R.string.bbs_folder_internal_note), theme)
            }
            SettingsPanel.APPEARANCE -> {
                Term(stringResource(R.string.bbs_look), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_look_1990s), theme) { onGreen(false) }
                    TermButton(stringResource(R.string.bbs_look_green), theme) { onGreen(true) }
                    Term(stringResource(if (view.green) R.string.bbs_look_now_green else R.string
                        .bbs_look_now_1990s), theme)
                }
                Term(stringResource(R.string.bbs_sounds), theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
                    verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
                    TermButton(stringResource(R.string.bbs_sounds_on), theme) { onSounds(true) }
                    TermButton(stringResource(R.string.bbs_sounds_off), theme) { onSounds(false) }
                    Term(stringResource(if (view.sounds) R.string.bbs_sounds_now_on else R.string
                        .bbs_sounds_now_off), theme)
                }
                KeepOn(theme)
                com.goldenageretro.bbs.android.ui.modem.ModemSettingsSection(theme)
            }
            SettingsPanel.CONNECTION -> RelaySettings(theme, view)
            SettingsPanel.IDENTITY -> Unit
        }
    }
    }
}

@Composable
internal fun ColumnScope.ManageName(theme: Theme, view: AndroidBbs.View, onBack: () -> Unit) {
    val context = LocalContext.current
    // The name and welcome as typed, and what their last write came to (INV-283, INV-91).
    val retained = remember {
        AndroidBbs.nameEditForUi()?.takeIf {
            it.write != AndroidBbs.NameEditWrite.SAVED || view.nameEdit != it
        }
    }
    val draft = remember {
        BbsNameDraft(retained?.edit?.name ?: view.name, retained?.edit?.welcome ?: view.welcome)
    }
    var nameEdit by remember { mutableStateOf(retained?.edit) }
    fun edited() {
        nameEdit = AndroidBbs.editName(draft.name, draft.welcome)
        if (nameEdit != null) draft.saving() else draft.wrote(NameWrite.NOT_SAVED)
    }
    LaunchedEffect(nameEdit) {
        val edit = nameEdit ?: return@LaunchedEffect
        delay(SAVE_AFTER_MS)
        AndroidBbs.readyNameEdit(edit)
    }
    // Read the stable state delegate at disposal, including an edit made before its next recomposition.
    DisposableEffect(draft) { onDispose { nameEdit?.let(AndroidBbs::readyNameEdit) } }
    LaunchedEffect(view.nameEdit) {
        val observed = view.nameEdit
        if (observed != null && observed.edit === nameEdit) when (observed.write) {
            AndroidBbs.NameEditWrite.PENDING -> draft.saving()
            AndroidBbs.NameEditWrite.SAVED -> draft.wrote(NameWrite.SAVED)
            AndroidBbs.NameEditWrite.NOT_SAVED -> draft.wrote(NameWrite.NOT_SAVED)
            AndroidBbs.NameEditWrite.FAILED -> draft.wrote(NameWrite.FAILED)
        }
    }
    LaunchedEffect(view.on, view.writeFailed, view.name, view.welcome, draft.name, draft.welcome) {
        draft.observed(view.writeFailed, view.name, view.welcome)
    }
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
        // Back first: an on-screen keyboard over the lower half never hides the way out (INV-292).
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = onBack)
        Term(stringResource(R.string.bbs_settings_identity), theme, size = MetricRole.HEAD, bold = true)
    }
    // Below Back, everything scrolls: on a short screen (the Odin) the lower choices stay reachable (INV-309).
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        Term(stringResource(R.string.bbs_name_label), theme, bold = true)
        Field(draft.name, stringResource(R.string.bbs_name_label), theme, Modifier.fillMaxWidth()) {
            draft.editName(it)
            edited()
        }
        Term(stringResource(R.string.bbs_welcome_label), theme, bold = true)
        Field(draft.welcome, stringResource(R.string.bbs_welcome_label), theme, Modifier.fillMaxWidth()) {
            draft.editWelcome(it)
            edited()
        }
        draft.status?.let { Term(stringResource(it), theme) }
    }
}

/**
 * Keep my BBS on (baseline 653; INV-45 as amended): off by default, kept at once. On, the BBS turns on each time
 * Goldenage
 * starts and a call reaches the person as a short notice wherever they are; Android 13+ is asked for notifications
 * when it
 * is turned on, and the page says when they are off, so a call is never silently unseen.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun KeepOn(theme: Theme) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Whether it is kept on and whether a call's notice can show, with when to ask and when to warn (INV-869).
    val keepOn = remember { KeepOnState() }
    fun noticesAllowed() =
        context.getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() != false
    LaunchedEffect(Unit) {
        keepOn.loaded(withContext(Dispatchers.IO) { AndroidBbs.keptOn(context) }, noticesAllowed())
    }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        keepOn.noticesChecked(noticesAllowed())
    }
    fun choose(on: Boolean) = scope.launch {
        keepOn.chose(on, withContext(Dispatchers.IO) { AndroidBbs.setKeptOn(context, on) })
        // The version check stays in this condition, where Android lint sees it guard the API 33 permission.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            keepOn.asksForNotices(on, noticesAllowed(), canAsk = true)) {
            ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    Term(stringResource(R.string.bbs_keep_on), theme, bold = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        TermButton(stringResource(R.string.bbs_sounds_on), theme) { choose(true) }
        TermButton(stringResource(R.string.bbs_sounds_off), theme) { choose(false) }
        keepOn.kept?.let {
            Term(stringResource(if (it) R.string.bbs_sounds_now_on else R.string.bbs_sounds_now_off), theme)
        }
    }
    Term(stringResource(R.string.bbs_keep_on_line), theme)
    if (keepOn.warnsNoNotices) Term(stringResource(R.string.bbs_keep_on_no_notices), theme, bold = true)
}

/** Edits reserve at the real input event; the existing process foreground retry owns persistence after disposal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RelaySettings(theme: Theme, view: AndroidBbs.View) {
    var revision by remember { mutableIntStateOf(0) }
    var refusal by remember { mutableStateOf<Int?>(null) }
    val policy = remember(view.relayPolicy, revision) { AndroidBbs.relayPolicyForUi() ?: view.relayPolicy }
    Term(stringResource(R.string.bbs_relay_settings), theme, bold = true)
    Term(stringResource(R.string.bbs_relay_next_lifetime), theme)
    Term(stringResource(R.string.bbs_relay_no_secrets), theme)
    if (policy == null) {
        Term(stringResource(R.string.bbs_relay_settings_unavailable), theme)
        return
    }
    fun edit(text: String, consent: BbsState.RelayConsent) {
        refusal = when (AndroidBbs.editRelayPolicy(text, consent)) {
            AndroidBbs.RelayEditResult.ACCEPTED -> null
            AndroidBbs.RelayEditResult.TOO_LARGE -> R.string.bbs_relay_too_long
            AndroidBbs.RelayEditResult.INVALID_TEXT -> R.string.bbs_relay_invalid_text
            AndroidBbs.RelayEditResult.INVALID_PERMISSION -> R.string.bbs_relay_invalid
            AndroidBbs.RelayEditResult.UNAVAILABLE -> R.string.bbs_relay_settings_unavailable
        }
        revision++
    }
    val addressLabel = stringResource(R.string.bbs_relay_address)
    Term(addressLabel, theme, bold = true)
    Field(policy.draft, addressLabel, theme, Modifier.fillMaxWidth()) {
        edit(it, BbsState.RelayConsent.KEEP)
    }
    refusal?.let { Term(stringResource(it), theme) }
    Term(stringResource(when {
        policy.draft.isEmpty() -> R.string.bbs_relay_disabled
        !policy.valid -> R.string.bbs_relay_invalid
        !policy.permitted -> R.string.bbs_relay_permission_needed
        else -> R.string.bbs_relay_permission_granted
    }), theme)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2),
        verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 3)) {
        TermButton(stringResource(R.string.bbs_relay_permit), theme, enabled = policy.valid && !policy.permitted) {
            edit(policy.draft, BbsState.RelayConsent.PERMIT)
        }
        TermButton(stringResource(R.string.bbs_relay_disable), theme, enabled = policy.permitted) {
            edit(policy.draft, BbsState.RelayConsent.DISABLE)
        }
    }
    Term(stringResource(when (policy.write) {
        BbsState.RelayWrite.DURABLE -> R.string.bbs_relay_saved
        BbsState.RelayWrite.PENDING -> R.string.bbs_relay_saving
        BbsState.RelayWrite.FAILED -> R.string.bbs_relay_save_failed
    }), theme)
    if (view.relaySaveWaiting) Term(stringResource(R.string.bbs_relay_write_waiting), theme)
    if (view.on) HostFileRoutes(theme, view)
}

/** Actual current host settings and exact current friend channels, separately from next-connection configuration. */
@Composable
internal fun HostFileRoutes(theme: Theme, view: AndroidBbs.View) {
    val status = view.hostRelay ?: return
    val relayLine = stringResource(
        if (status.configured) R.string.bbs_relay_host_configured else R.string.bbs_relay_host_unconfigured,
    )
    Term(relayLine, theme)
    if (!status.matchesNext) Term(stringResource(R.string.bbs_relay_host_earlier), theme)
    if (view.hostReceivingUnavailable) Term(stringResource(R.string.bbs_relay_host_receiving_unavailable), theme)
    status.peers.forEach { peer ->
        Term(stringResource(R.string.bbs_relay_peer_route, peer.name,
            fileRouteText(peer.lane, peer.limit != null, peer.limit, peer.refused)), theme)
    }
}

/** Uses only observed core fields: a saved preference is never advertised as a ready live file route. */
@Composable
internal fun fileRouteText(lane: Rendezvous.State?, ready: Boolean,
    limit: Long?, refused: Boolean): String = when {
    lane == Rendezvous.State.DIRECT -> stringResource(R.string.bbs_relay_live_direct)
    refused || lane == Rendezvous.State.ENDED -> stringResource(R.string.bbs_relay_live_unavailable)
    lane == Rendezvous.State.SLOW_LANE && ready && limit != null ->
        pluralStringResource(R.plurals.bbs_relay_live_ready, minOf(limit, Int.MAX_VALUE.toLong()).toInt(), limit)
    else -> stringResource(R.string.bbs_relay_live_unconfirmed)
}

internal const val SAVE_AFTER_MS = 600L

@Composable
internal fun Field(value: String, label: String, theme: Theme, modifier: Modifier = Modifier,
    onAction: (() -> Unit)? = null,
    onChange: (String) -> Unit) {
    val type = theme.typography(TypeRole.TERMINAL)
    // The keyboard opens only when asked: A or a touch on the field, never focus alone (INV-307).
    val entry = LocalBbsUiHost.current.keyboard()
    Box(modifier.then(entry.first)) {
        // A handheld's landscape keyboard fills the screen and hides the button beside the field, so its action key
        // must
        // send, post or dial on its own (found on the Flip 2, 2026-09-29; INV-319).
        // Every field says what it is for: a screen reader announces this name, not just "edit box" (surface run,
        // 2026-10-28).
        BasicTextField(value, onChange,
            Modifier.fillMaxWidth().then(entry.second).semantics { contentDescription = label },
            singleLine = onAction != null,
            keyboardOptions = if (onAction != null) androidx.compose.foundation.text.KeyboardOptions(imeAction =
                androidx.compose.ui.text.input.ImeAction.Send)
                else androidx.compose.foundation.text.KeyboardOptions.Default,
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onAny = { onAction?.invoke() }),
            textStyle = TextStyle(color = theme.ink(LocalTermText.current),
                fontSize = theme.metric(MetricRole.BODY).sp, fontFamily = LocalBbsUiHost.current.fontFamily(type)),
            cursorBrush = SolidColor(theme.ink(LocalTermText.current)),
            decorationBox = { innerTextField ->
                Box(Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(LocalTermText.current))
                    .padding(theme.metric(MetricRole.GAP).dp / 2)) {
                    innerTextField()
                }
            })
    }
}

/** Delegates the screen's colour roles to the unchanged Apache theme renderer. */
@Composable
internal fun Theme.ink(role: ColorRole) = LocalBbsUiHost.current.ink(this, role)

/** Recovery scrolls with the choices; the on/off control stays in Home's fixed region. */
@Composable
internal fun Diagnostics(theme: Theme, view: AndroidBbs.View) {
    val scope = rememberCoroutineScope()
    val acknowledging = remember { BusyAction() }
    if (view.startProblem == BbsService.Problem.NO_IDENTITY) {
        Term(stringResource(R.string.bbs_identity_unavailable), theme, bold = true)
    }
    if (view.startProblem == BbsService.Problem.STORAGE_UNAVAILABLE) {
        Term(stringResource(R.string.bbs_start_storage_failed), theme, bold = true)
    }
    if (view.startProblem == BbsService.Problem.STILL_STOPPING) {
        Term(stringResource(R.string.bbs_still_stopping), theme, bold = true)
    }
    if (view.writeFailed || view.acknowledgmentFailed) Boxed(theme, Modifier.fillMaxWidth()) {
        Term(stringResource(R.string.bbs_write_failed), theme, bold = true)
    }
    if (view.notices.isNotEmpty()) Boxed(theme, Modifier.fillMaxWidth()) {
        Term(stringResource(R.string.bbs_recovery), theme, bold = true)
        view.notices.forEach { notice -> Term(recoveryText(notice), theme) }
        TermButton(stringResource(if (acknowledging.busy) R.string.bbs_acknowledging else R.string.bbs_got_it),
            theme, enabled = !acknowledging.busy) {
            if (acknowledging.start()) scope.launch {
                try { withContext(Dispatchers.IO) { AndroidBbs.acknowledgeNotices(view.notices) } }
                finally { acknowledging.end() }
            }
        }
    }
    NoticeHistoryDiagnostics(theme, view)
}

/**
 * The separate in-game notice record (INV-296, INV-369): damage kept aside is shown with its own explicit, D-pad
 * reachable
 * acknowledgment of exactly the shown occurrence; never automatic and never the BBS state's own notices.
 */
@Composable
internal fun NoticeHistoryDiagnostics(theme: Theme, view: AndroidBbs.View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val acknowledging = remember { BusyAction() }
    when (val history = view.noticeHistory) {
        is AndroidBbs.NoticeHistory.Damaged -> Boxed(theme, Modifier.fillMaxWidth()) {
            Term(stringResource(R.string.bbs_notice_history_damaged), theme, bold = true)
            Term(pluralStringResource(R.plurals.bbs_notice_history_kept_aside, history.recovery.keptAside,
                history.recovery.keptAside), theme)
            Term(stringResource(R.string.bbs_notice_history_after_ack), theme)
            if (view.noticeAcknowledgmentFailed) Term(stringResource(R.string.bbs_notice_history_ack_failed), theme,
                bold = true)
            TermButton(stringResource(if (acknowledging.busy) R.string.bbs_acknowledging
                else R.string.bbs_notice_history_got_it), theme, enabled = !acknowledging.busy) {
                val shown = history.recovery
                if (acknowledging.start()) scope.launch {
                    try { withContext(Dispatchers.IO) { AndroidBbs.acknowledgeNoticeHistory(context, shown) } }
                    finally { acknowledging.end() }
                }
            }
        }
        is AndroidBbs.NoticeHistory.Paused -> Term(stringResource(R.string.bbs_notice_history_paused), theme)
        is AndroidBbs.NoticeHistory.Unavailable -> Term(stringResource(R.string.bbs_notice_history_unavailable),
            theme, bold = true)
        is AndroidBbs.NoticeHistory.Clear -> Unit
    }
    if (view.noticeAdmissionFailed) Term(stringResource(R.string.bbs_notice_admission_failed), theme)
}

@Composable
internal fun recoveryText(notice: BbsState.Notice): String {
    val (resource, count) = when (notice) {
        is BbsState.Notice.Unreadable -> R.plurals.bbs_state_unreadable to notice.keptAside
        is BbsState.Notice.AudioSkipped -> R.plurals.bbs_audio_skipped to notice.count
        is BbsState.Notice.BoardPostsLost -> R.plurals.bbs_posts_lost to notice.boards
    }
    return pluralStringResource(resource, count, count)
}

/** Metadata writes publish their failed state; only those I/O failures are handled here, never cancellation. */
internal suspend fun performStateAction(block: () -> Unit) {
    try { withContext(Dispatchers.IO) { block() } }
    catch (_: java.io.IOException) { /* The shared pending-write marker stays visible. */ }
    catch (e: java.util.concurrent.ExecutionException) {
        if (e.cause !is java.io.IOException) throw e
    }
}
