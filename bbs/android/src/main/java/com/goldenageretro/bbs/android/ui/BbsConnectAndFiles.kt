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
import com.goldenageretro.bbs.BbsSounds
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

/**
 * The caller's files (baseline 90): the areas this friend may see, an area's files with their sizes, one download at a
 * time into the Goldenage BBS folder picked once — checked and never replacing anything there (INV-143, INV-311,
 * INV-312).
 */
@Composable
internal fun ColumnScope.CallerFiles(theme: Theme, owner: BbsDialer, call: BbsDialer.View, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    var folder by remember(owner) { mutableStateOf<android.net.Uri?>(null) }
    var choosingFolder by remember(owner) { mutableStateOf(false) }
    // The area open, the file being picked to send and its preparation, each checked against the call (INV-869).
    val upload = remember(owner) { CallerUploadState(owner) }
    val sentNotice = remember(owner) { TransferFeedback() }
    val savedNotice = remember(owner) { TransferFeedback() }
    DisposableEffect(owner) { onDispose { upload.dispose() } }
    LaunchedEffect(owner) {
        owner.listAreas()
        folder = withContext(Dispatchers.IO) { AndroidBbs.folder(context) }
    }
    val choose = LocalBbsUiHost.current.selectFolder(theme) { picked ->
        val kept = withContext(Dispatchers.IO) {
            AndroidBbs.setFolder(context, picked).also { ok -> if (ok) AndroidBbs.updateCallDownloadFolder(context) }
        }
        if (kept) { folder = picked; choosingFolder = false }
        kept
    }
    if (choosingFolder) {
        BackHandler { choosingFolder = false }
        TermButton(stringResource(R.string.bbs_back), theme, primary = true) { choosingFolder = false }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(gap / 2)) {
            Term(stringResource(R.string.bbs_download_folder_title), theme, size = MetricRole.HEAD, bold = true)
            Term(stringResource(R.string.bbs_folder_needed), theme)
            TermButton(stringResource(R.string.bbs_folder_choose), theme) { choose() }
            InternalBbsFolderChoice(theme, updateCall = true) { picked, _ -> folder = picked; choosingFolder = false }
        }
        return
    }
    val open = upload.area?.let { id -> call.areas.firstOrNull { it.id == id } }
    val send = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { picked ->
        if (picked == null) { upload.pickerClosed(); sentNotice.cancel(); return@rememberLauncherForActivityResult }
        val sending = upload.picked(AndroidBbs.call) ?: return@rememberLauncherForActivityResult
        upload.preparingIn(scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AndroidBbs.uploadPicked(context, sending.owner, sending.area, picked)
                }
                // Submitted is only async dispatch, never a saved/sent claim.
                upload.prepared(sending, AndroidBbs.call, (result as? AndroidBbs.PickedUploadResult.Refused)?.reason)
            } finally { upload.preparationEnded() }
        })
    }
    fun back() { if (open == null) onBack() else upload.closeArea() }
    BackHandler(onBack = ::back)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        TermButton(stringResource(R.string.bbs_back), theme, primary = true, onClick = ::back)
        Term(open?.name ?: stringResource(R.string.bbs_files_caller), theme, modifier = Modifier.weight(1f),
            size = MetricRole.HEAD, bold = true)
        if (open != null && open.uploads && call.sending == null) TermButton(stringResource(R.string.bbs_send_file),
            theme,
            enabled = upload.canSend) {
            // Bound to this call BEFORE Android opens the picker.
            if (upload.choose(open.id, AndroidBbs.call)) {
                sentNotice.begin(call.sentRevision, call.notSent, call.relayFileDispositions["upload"]?.request)
                send.launch(arrayOf("*/*"))
            }
        }
    }
    call.sending?.let { u ->
        FileProgress(theme, stringResource(R.string.bbs_sending, (fileProgressFraction(u.sent, u.size) * 100).toInt()),
            fileProgressFraction(u.sent, u.size))
    }
    val transferActive = upload.choosing != null || upload.preparing || call.sending != null || call.downloading != null
    sentNotice.completed(call.sent, transferActive,
        upload.refusal != null || call.pickedUploadRefusal != null, revision = call.sentRevision)?.let {
        FileCompleted(theme, stringResource(R.string.bbs_sent_file, it))
    }
    if (upload.preparing) Term(stringResource(R.string.bbs_picked_upload_preparing), theme)
    call.downloading?.let { d ->
        val fraction = fileProgressFraction(d.written, d.size)
        FileProgress(theme, stringResource(R.string.bbs_downloading, d.name, (fraction * 100).toInt()), fraction)
    }
    savedNotice.completed(call.saved, transferActive, revision = call.savedRevision)?.let {
        FileCompleted(theme, stringResource(R.string.bbs_saved_file, it))
    }
    val refusal = upload.refusal ?: call.pickedUploadRefusal ?: call.relayFileRefusal ?: call.refusals.lastOrNull()
    val relayFailure = call.relayFileDispositions.values.firstOrNull { result ->
        val notice = if (result.direction == "upload") sentNotice else savedNotice
        notice.accepts(result.request) && result.result in setOf(
            RelayFileDisposition.Result.FAILED, RelayFileDisposition.Result.UNCONFIRMED)
    }
    // Prefer the observed reason to a second generic failure for the same file.
    if (!transferActive) when {
        refusal != null -> Term(fileRefusalText(refusal), theme)
        relayFailure?.result == RelayFileDisposition.Result.UNCONFIRMED ->
            Term(stringResource(R.string.bbs_relay_transfer_unconfirmed), theme)
        relayFailure != null -> Term(stringResource(
            if (relayFailure.direction == "upload") R.string.bbs_not_sent_file else R.string.bbs_not_saved_file), theme)
        sentNotice.failed(call.notSent, false) -> Term(stringResource(R.string.bbs_not_sent_file), theme)
        savedNotice.failed(call.notSaved, false) -> Term(stringResource(R.string.bbs_not_saved_file), theme)
        call.relayFileRoute == RelayFileRoute.ENDED -> Term(stringResource(R.string.bbs_relay_live_unavailable), theme)
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
        AndroidBbs.callerRelayChoice(owner)?.takeIf { it != AndroidBbs.RelayChoice.PERMITTED && it != AndroidBbs
            .RelayChoice.AUTOMATIC }?.let { choice ->
            Term(stringResource(when (choice) {
                AndroidBbs.RelayChoice.DISABLED -> R.string.bbs_relay_call_disabled
                AndroidBbs.RelayChoice.INVALID -> R.string.bbs_relay_call_invalid
                AndroidBbs.RelayChoice.NOT_PERMITTED -> R.string.bbs_relay_call_not_permitted
                AndroidBbs.RelayChoice.PENDING -> R.string.bbs_relay_call_pending
                AndroidBbs.RelayChoice.FAILED -> R.string.bbs_relay_call_failed
                AndroidBbs.RelayChoice.WAITING -> R.string.bbs_relay_call_waiting
                else -> R.string.bbs_relay_call_unavailable
            }), theme)
        }
        if (AndroidBbs.callerReceivingUnavailable(owner)) {
            Term(stringResource(R.string.bbs_relay_receiving_new_call), theme)
        }
        if (AndroidBbs.callerRelayChoice(owner) == AndroidBbs.RelayChoice.AUTOMATIC &&
            call.effectiveLane == Rendezvous.State.SLOW_LANE &&
            call.relayFileRoute == RelayFileRoute.WAITING)
            Term(stringResource(R.string.bbs_relay_automatic_preparing), theme)
        if (open == null) {
            if (call.areas.isEmpty()) Term(stringResource(R.string.bbs_no_areas_caller), theme)
            call.areas.forEach { a -> TermButton(a.name, theme) {
                if (upload.openArea(a.id, AndroidBbs.call)) owner.listFiles(a.id)
            } }
        } else {
            val files = call.files[open.id]
            if (files == null) Term(stringResource(R.string.bbs_files_reading), theme)
            else if (files.isEmpty()) Term(stringResource(R.string.bbs_no_files), theme)
            files.orEmpty().forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                    Term("${f.name} · ${android.text.format.Formatter.formatShortFileSize(context,
                        f.size)}", theme, modifier = Modifier.weight(1f))
                    if (call.downloading == null) TermButton(stringResource(R.string.bbs_download), theme) {
                        if (folder == null) choosingFolder = true
                        else if (upload.admits(AndroidBbs.call)) {
                            savedNotice.begin(call.savedRevision, call.notSaved,
                                call.relayFileDispositions["download"]?.request)
                            owner.download(f.id)
                        }
                    }
                }
            }
        }
        TermButton(stringResource(R.string.bbs_download_folder_title), theme,
            enabled = !transferActive) { choosingFolder = true }
    }
}

/** The normal transfer display uses progress and a confirmed result, without transport diagnostics. */
@Composable
internal fun FileProgress(theme: Theme, label: String, fraction: Float) {
    Term(label, theme, bold = true)
    val ink = theme.ink(LocalTermText.current)
    Canvas(Modifier.fillMaxWidth().height(theme.metric(MetricRole.GAP).dp / 2).progressSemantics(fraction)) {
        drawRect(ink.copy(alpha = .2f))
        drawRect(ink, size = size.copy(width = size.width * fraction))
    }
}

@Composable
internal fun FileCompleted(theme: Theme, message: String) {
    Term(message, theme, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, bold = true)
}

@Composable
internal fun fileRefusalText(reason: String): String = stringResource(when (reason) {
    "unreadable" -> R.string.bbs_send_unreadable
    "source-changed" -> R.string.bbs_picked_upload_source_changed
    "call-changed" -> R.string.bbs_picked_upload_call_changed
    "preparation-busy" -> R.string.bbs_picked_upload_preparation_busy
    "relay-unavailable" -> R.string.bbs_picked_upload_relay_unavailable
    "relay-too-large" -> R.string.bbs_picked_upload_relay_too_large
    "unknown-size" -> R.string.bbs_picked_upload_unknown_size
    "busy" -> R.string.bbs_files_busy
    "area-unavailable" -> R.string.bbs_picked_upload_area_unavailable
    "malformed-request" -> R.string.bbs_picked_upload_malformed_request
    "needs-direct" -> R.string.bbs_picked_upload_needs_direct
    "target-unqualified" -> R.string.bbs_relay_request_target
    "access-or-target-revoked" -> R.string.bbs_relay_request_revoked
    "not-accepted" -> R.string.bbs_files_not_accepted
    "gone" -> R.string.bbs_files_gone
    else -> R.string.bbs_picked_upload_refused
})

/**
 * The SYSOP's shared files (baseline 88; the approved Manage drawing): areas open to every friend or private; files
 * added
 * from Android's own picker and read where they are, never copied; each shows its size and whether it is still there
 * (INV-304). Nothing is shared until added here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.SharedFiles(theme: Theme, view: AndroidBbs.View, onChanged: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = theme.metric(MetricRole.GAP).dp
    val files = remember { SharedFilesState() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val backFocus = remember { FocusRequester() }
    fun act(after: () -> Unit = {}, block: () -> Unit) = scope.launch {
        performStateAction(block); after(); onChanged()
    }
    fun back() { focus.clearFocus(); if (!files.back()) onBack() }
    BackHandler(enabled = files.panel != SharedFilesPanel.LIST, onBack = ::back)
    LaunchedEffect(view.areas.map { it.id }) { files.reconcile(view.areas.map { it.id }.toSet()) }
    LaunchedEffect(files.panel, files.area) { runCatching { backFocus.requestFocus() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val area = files.picked(uris.size) ?: return@rememberLauncherForActivityResult
        scope.launch {
            files.shared(withContext(Dispatchers.IO) { AndroidBbs.share(context, area, uris) })
            onChanged()
        }
    }
    val area = view.areas.firstOrNull { it.id == files.area }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        TermButton(stringResource(R.string.bbs_back), theme,
            modifier = Modifier.focusRequester(backFocus), primary = true, onClick = ::back)
        Term(when (files.panel) {
            SharedFilesPanel.CREATE -> stringResource(R.string.bbs_area_create_title)
            SharedFilesPanel.RENAME -> stringResource(R.string.bbs_area_rename_title)
            SharedFilesPanel.AREA -> area?.name ?: stringResource(R.string.bbs_files)
            SharedFilesPanel.LIST -> stringResource(R.string.bbs_files)
        }, theme, modifier = Modifier.weight(1f), size = MetricRole.HEAD, bold = true)
    }
    // Only Back and the current title are fixed. Every task remains reachable on a short screen or above the keyboard.
    androidx.compose.runtime.key(files.panel, files.area) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 2)) {
        files.status?.let { Term(shareStatusText(it), theme) }
        when (files.panel) {
            SharedFilesPanel.CREATE, SharedFilesPanel.RENAME -> {
                Term(stringResource(R.string.bbs_area_name), theme, bold = true)
                Field(files.name.text, stringResource(R.string.bbs_area_name), theme, Modifier.fillMaxWidth()) {
                    files.name.edit(it)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    if (files.panel == SharedFilesPanel.CREATE) {
                        TermButton(stringResource(R.string.bbs_new_area), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::created)) { AndroidBbs
                                    .createArea(context, name, false) }
                            }
                        }
                        TermButton(stringResource(R.string.bbs_new_private_area), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::created)) { AndroidBbs
                                    .createArea(context, name, true) }
                            }
                        }
                    } else if (area != null) {
                        TermButton(stringResource(R.string.bbs_area_save_name), theme) {
                            files.name.take()?.let { name ->
                                focus.clearFocus(); act(after = files.ifStillHere(files::renamed)) { AndroidBbs
                                    .renameArea(context, area.id, name) }
                            }
                        }
                    }
                }
            }
            SharedFilesPanel.LIST -> {
                TermButton(stringResource(R.string.bbs_area_create_title), theme) { files.create() }
                if (view.areas.isEmpty()) Term(stringResource(R.string.bbs_no_areas), theme)
                view.areas.forEach { entry ->
                    Boxed(theme, Modifier.fillMaxWidth()) {
                        TermButton(entry.name, theme, modifier = Modifier.fillMaxWidth()) { files.open(entry.id) }
                        val count = view.shared[entry.id].orEmpty().size
                        Term(stringResource(if (entry.isPrivate) R.string.bbs_board_private else R.string
                            .bbs_board_open) +
                            " · " + pluralStringResource(R.plurals.bbs_area_file_count, count, count), theme)
                    }
                }
            }
            SharedFilesPanel.AREA -> if (area != null) {
                Term(stringResource(if (area.isPrivate) R.string.bbs_board_private else R.string.bbs_board_open), theme)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                    TermButton(stringResource(R.string.bbs_add_files), theme) {
                        focus.clearFocus(); files.addTo(area.id); picker.launch(arrayOf("*/*"))
                    }
                    TermButton(stringResource(if (files.settings) R.string.bbs_area_hide_settings else R.string
                        .bbs_area_settings), theme) {
                        files.showSettings()
                    }
                }
                if (files.settings) Boxed(theme, Modifier.fillMaxWidth()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                        TermButton(stringResource(if (area.acceptsUploads) R.string.bbs_uploads_on else R.string
                            .bbs_uploads_off), theme) {
                            val turnOn = !area.acceptsUploads
                            scope.launch {
                                val ready = !turnOn || withContext(Dispatchers.IO) { AndroidBbs
                                    .folder(context) } != null
                                if (ready) { withContext(Dispatchers.IO) { AndroidBbs.setAreaUploads(context,
                                    area.id, turnOn) }; onChanged() }
                                else files.needsFolder()
                            }
                        }
                        TermButton(stringResource(R.string.bbs_area_rename_title), theme) { files.rename(area.name) }
                        TermButton(stringResource(R.string.bbs_remove_board), theme) {
                            act(after = files.ifStillHere(files::created)) { AndroidBbs.removeArea(context, area.id) }
                        }
                    }
                    if (area.isPrivate) FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2),
                        verticalArrangement = Arrangement.spacedBy(gap / 3)) {
                        view.devices.filter { !it.blocked }.forEach { device ->
                            val member = device.fingerprint in area.members
                            TermButton("${if (member) "✓" else "+"} ${device.name.ifEmpty { device.number }}", theme) {
                                act { AndroidBbs.setAreaMember(context, area.id, device.fingerprint, !member) }
                            }
                        }
                    }
                    if (area.acceptsUploads) Term(stringResource(R.string.bbs_uploads_land, area.name), theme)
                }
                val shared = view.shared[area.id].orEmpty()
                if (shared.isEmpty()) Term(stringResource(R.string.bbs_no_files), theme)
                shared.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                        val size = android.text.format.Formatter.formatShortFileSize(context, file.size)
                        val fileText = if (file.available) "${file.name} · $size"
                        else "${file.name} · ${stringResource(R.string.bbs_file_missing)}"
                        Term(fileText,
                            theme, modifier = Modifier.weight(1f))
                        TermButton(stringResource(R.string.bbs_remove_board),
                            theme) { act { AndroidBbs.unshare(context, file.id) } }
                    }
                }
            }
        }
    }
    }
}

/**
 * The shared files screen's status line ([SharedFilesState.status]): adding, what was added and each refusal, or why
 * uploads cannot turn on.
 */
@Composable
internal fun shareStatusText(status: ShareStatus): String = when (status) {
    is ShareStatus.Adding -> stringResource(R.string.bbs_files_adding, status.count)
    ShareStatus.NeedsFolder -> stringResource(R.string.bbs_uploads_need_folder)
    is ShareStatus.Added -> buildString {
        append(stringResource(R.string.bbs_files_added, status.added))
        status.refused.forEach { r ->
            append('\n')
            append(stringResource(when (r.reason) {
                AndroidBbs.Reason.UNREADABLE -> R.string.bbs_files_unreadable
                AndroidBbs.Reason.FULL -> R.string.bbs_files_full
                AndroidBbs.Reason.ALREADY_SHARED -> R.string.bbs_files_already
                AndroidBbs.Reason.BAD_NAME -> R.string.bbs_files_bad_name
            }, r.name))
        }
    }
}

/** XXX-XXX-XXXX from what was typed, or null until it has exactly ten digits. */
internal fun bbsNumber(typed: String): String? = typed.filter(Char::isDigit).takeIf { it.length == 10 }
    ?.let { "${it.substring(0, 3)}-${it.substring(3, 6)}-${it.substring(6)}" }

internal data class CallerPresentation(val owner: BbsDialer, val view: BbsDialer.View)

/**
 * Connect to a Friend and the caller's view (baseline 79; the approved drawings, r2): dial a number or a remembered
 * BBS,
 * the call's status in plain words, then the BBS's name, welcome and chat, and Hang up. A BBS whose key changed is
 * refused
 * with no way on from here; Forget in the list is the only way (INV-290).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.Connect(theme: Theme, onBack: () -> Unit,
    tabState: androidx.compose.runtime.MutableState<CallTab>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val withLocalAccess = rememberLocalNetworkAction()
    val gap = theme.metric(MetricRole.GAP).dp
    // The number being typed, the unsent chat line and which of the call's screens is open survive a font, language,
    // display-size or dark-mode change, as the call itself does (INV-324, baseline 552). Only typed text and two
    // choices are saved: never the caller, keys, identity or chat history (INV-368). The App Abuse Hotline (IMP-25.09)
    // is a local call, never the network. Their rules are in one holder (INV-869).
    val typed = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val chatLine = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val tab = tabState
    val hotlineOpen = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val screen = remember { CallScreenState(typed, chatLine, tab, hotlineOpen) }
    val hotline by screen::onHotline
    var call by remember { mutableStateOf(AndroidBbs.call?.let { CallerPresentation(it, it.view) }) }
    var book by remember { mutableStateOf(emptyList<PhoneBook.Entry>()) }
    // A Forget that was not saved: what can be said (still remembered, or not confirmed) and its number.
    var forgetNote by remember { mutableStateOf<ForgetNote?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    // The paced call (baseline 87; INV-302): dial tone and keypad, ringing while it waits, the dial-up connection, then
    // Connected. Only what is shown and heard is paced; the real call underneath is never held.
    val sounds = remember { CallSounds(context.applicationContext) }
    val modemController = com.goldenageretro.bbs.android.ui.modem.LocalModemController.current
    val modemCfg = com.goldenageretro.bbs.android.ui.modem.ModemSettingsStore.rememberConfig()
    // The pacing, its phase and how often the screen left the front, with their rules (INV-869).
    val pacedCall = remember { PacedCallState() }
    val phase by pacedCall::phase
    var activeModemSessionId by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    fun skip() = pacedCall.skip()
    LaunchedEffect(modemCfg.enabled, modemCfg.volume, modemController?.speakerMuted) {
        if (modemCfg.enabled) {
            sounds.setVolume(modemCfg.volume)
            sounds.setMuted(modemController?.speakerMuted == true)
        } else {
            sounds.setVolume(1.0f)
            sounds.setMuted(false)
        }
    }
    DisposableEffect(modemController, sounds) {
        val posProvider: (ConnectPacing.Phase) -> Long = { phase -> sounds.playbackPositionMs(phase) }
        val muteHandler: (Boolean) -> Unit = { muted -> sounds.setMuted(muted) }
        modemController?.activeAudioPositionProvider = posProvider
        modemController?.onToggleMuteCallback = muteHandler
        onDispose {
            if (modemController?.activeAudioPositionProvider === posProvider) {
                modemController.activeAudioPositionProvider = null
            }
            if (modemController?.onToggleMuteCallback === muteHandler) {
                modemController.onToggleMuteCallback = null
            }
            modemController?.activePacingPhase = null
            modemController?.onSkipPacing = null
            if (AndroidBbs.call == null) {
                modemController?.activeCallStatus = null
                modemController?.onHangUpCall = null
            }
        }
    }
    // Never over a game (INV-213): leaving the front skips the pacing and stops the sound; leaving the page releases
    // it.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val bindAnyButton = LocalBbsUiHost.current.bindAnyButton
    DisposableEffect(lifecycle) {
        sounds.setForeground(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> sounds.setForeground(true)
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE, androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    pacedCall.leftTheFront(); sounds.setForeground(false)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        // Any controller button skips, wherever focus is (INV-213): the activity hands this screen the first press.
        val unbind = bindAnyButton { if (phase != ConnectPacing.Phase.DONE) { skip(); true } else false }
        onDispose { lifecycle.removeObserver(observer); unbind(); sounds.release() }
    }
    // The recordings decoded while the person types a number, not when Dial is pressed.
    LaunchedEffect(sounds) { withContext(Dispatchers.IO) { runCatching { sounds.prepare() } } }
    val started = rememberLifecycleStarted()
    LaunchedEffect(tick, started) {
        if (!started) return@LaunchedEffect
        book = withContext(Dispatchers.IO) { AndroidBbs.book(context).all() }
        var live = true
        while (live) {
            val owner = AndroidBbs.call
            call = owner?.let { CallerPresentation(it, it.view) }
            pacedCall.follow(call?.view?.status, AndroidBbs.elapsed())
            if (!hotline) {
                modemController?.activePacingPhase = if (call != null) phase else null
                modemController?.activeCallStatus = call?.view?.status
                modemController?.activeCallTarget = call?.view?.let { it.bbsName.ifBlank { it.number } }.orEmpty()
                modemController?.onSkipPacing = if (phase != ConnectPacing.Phase.DONE) ({ skip() }) else null
            }
            // A device that cannot play a sound still gets its call: the sound is skipped, never the screen. The
            // hotline plays its own sounds; this loop leaves them alone (INV-757: it stopped them every half second).
            val playHandshake = phase != ConnectPacing.Phase.HANDSHAKE || !modemCfg.enabled || modemCfg.handshakeSoundsEnabled
            val reducedMode = modemCfg.enabled && modemCfg.timingProfile == com.goldenageretro.bbs.ModemTimingProfile.REDUCED
            val soundsAllowed = !modemCfg.enabled || modemCfg.soundsEnabled
            if (!hotline) {
                if (playHandshake && soundsAllowed) {
                    if (withContext(Dispatchers.IO) { runCatching { sounds.play(phase, reducedMode) }.isFailure }) skip()
                } else {
                    withContext(Dispatchers.IO) { runCatching { sounds.stop() } }
                }
            }
            live = owner != null || phase != ConnectPacing.Phase.DONE
            if (live) {
                delay(if (phase == ConnectPacing.Phase.DONE) CALL_POLL_MS else PACING_TICK_MS)
                book = withContext(Dispatchers.IO) { AndroidBbs.book(context).all() }
            }
        }
    }
    fun hangUp() {
        val targetDialer = call?.owner
        val targetSessionId = activeModemSessionId.takeIf { it > 0L }
        scope.launch {
            modemController?.noteHangUp(expectedSessionId = targetSessionId)
            if (modemCfg.enabled && modemCfg.disconnectSoundsEnabled && modemCfg.soundsEnabled) {
                withContext(Dispatchers.IO) { runCatching { sounds.playOneShot(BbsSounds.carrierDrop()) } }
            }
            withContext(Dispatchers.IO) { AndroidBbs.hangUp(expectedCall = targetDialer) }
            tick++
        }
    }
    androidx.compose.runtime.SideEffect {
        if (!hotline) modemController?.onHangUpCall = if (call != null) ({ hangUp() }) else null
    }
    fun dial(number: String) {
        if (!screen.dial(AbuseHotline.answers(number))) return
        withLocalAccess { scope.launch {
        val epoch = pacedCall.dialStarted()
        activeModemSessionId = modemController?.beginSession() ?: 0L
        val paced = withContext(Dispatchers.IO) {
            val baseSounds = AndroidBbs.view(context).sounds
            if (!modemCfg.enabled) {
                // Disabling Smartmodem restores original baseline BBS call pacing and audio untouched.
                ConnectPacing(
                    if (baseSounds) sounds.dialMs else 0L,
                    if (baseSounds) sounds.handshakeMs else 0L,
                    baseSounds,
                    AndroidBbs.elapsed(),
                )
            } else {
                val on = baseSounds && modemCfg.soundsEnabled
                val profile = modemCfg.timingProfile
                val dialMs = if (on) com.goldenageretro.bbs.ModemChoreography.dialDurationMs(profile) else 0L
                val handMs = if (on) com.goldenageretro.bbs.ModemChoreography.handshakeDurationMs(profile) else 0L
                if (on && dialMs > 0L) {
                    runCatching { sounds.playOneShot(com.goldenageretro.bbs.BbsSounds.relayClick()) }
                }
                // Paced on the monotonic clock: a clock set back mid-dial never holds the connect screen (INV-322).
                ConnectPacing(dialMs, handMs, on && dialMs > 0L, AndroidBbs.elapsed())
            }
        }
        if (screen.dialed(withContext(Dispatchers.IO) { AndroidBbs.dial(context, number) })) {
            pacedCall.dialed(paced, epoch, lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        }
        tick++
    } }
    }
    if (hotline) { HotlineCall(theme, sounds) { screen.hotlineEnded() }; return }
    val presentation = call
    val current = presentation?.view
    // Read through the phase state so the screen follows every phase change (found by the paced-call test: stuck on
    // Dialing…).
    val shown = current?.let { c -> pacedCall.shown(c.status) }
    if (current != null && shown == BbsDialer.Status.CONNECTED) {
        ConnectedCallSection(theme, gap, presentation, current, screen, onHangUp = { hangUp() })
        return
    }
    Term(stringResource(R.string.bbs_connect), theme, size = MetricRole.HEAD, bold = true)
    if (current != null && shown != null) {
        ActiveCallProgressSection(theme, gap, current, shown, phase, onSkip = ::skip, onHangUp = { hangUp() })
        return
    }
    BackHandler(onBack = onBack)
    DialFormSection(
        theme = theme, gap = gap, screen = screen, book = book, forgetNote = forgetNote,
        onDial = ::dial, onBack = onBack,
        onForget = { number ->
            scope.launch {
                val forgetting = withContext(Dispatchers.IO) { AndroidBbs.book(context).forget(number) }
                forgetNote = when (forgetting) {
                    PhoneBook.Forgetting.FORGOTTEN -> null
                    PhoneBook.Forgetting.KEPT -> ForgetNote(R.string.bbs_forget_failed, number)
                    PhoneBook.Forgetting.UNCONFIRMED -> ForgetNote(R.string.bbs_forget_unconfirmed, number)
                }
                tick++
            }
        },
    )
}

@Composable
private fun ColumnScope.ActiveCallProgressSection(
    theme: Theme,
    gap: androidx.compose.ui.unit.Dp,
    current: BbsDialer.View,
    shown: BbsDialer.Status,
    phase: ConnectPacing.Phase,
    onSkip: () -> Unit,
    onHangUp: () -> Unit,
) {
    Column(
        Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press) onSkip()
                }
            }
        },
        verticalArrangement = Arrangement.spacedBy(gap / 2),
    ) {
        Boxed(theme, Modifier.fillMaxWidth()) {
            Term(
                if (current.bbsName.isNotEmpty()) current.bbsName else current.number, theme,
                size = MetricRole.TITLE, bold = true,
            )
            Term(current.number, theme)
            val ending = if (shown == current.status) current.ending else null
            Term(
                stringResource(
                    if (phase == ConnectPacing.Phase.DIALING) R.string.bbs_call_dialing
                    else ending?.let(::endingWords) ?: callStatus(shown),
                ),
                theme, bold = true,
            )
            if (current.status == BbsDialer.Status.NOT_THE_SAME_BBS) {
                Term(stringResource(R.string.bbs_call_changed_why), theme)
            }
            if (!current.network && current.status in setOf(
                    BbsDialer.Status.LOOKING, BbsDialer.Status.WAITING, BbsDialer.Status.CONNECTING,
                )
            ) Term(stringResource(R.string.bbs_call_network_lost), theme)
            if (current.notSaved > 0) Term(stringResource(R.string.bbs_not_saved_file), theme)
            if (current.notSent > 0) Term(stringResource(R.string.bbs_not_sent_file), theme)
            if (current.welcome.isNotEmpty()) Term(current.welcome, theme)
        }
        if (shown == BbsDialer.Status.WAITING) WaitingVoice(theme, current)
        Spacer(Modifier.weight(1f))
        val live = shown in setOf(
            BbsDialer.Status.LOOKING, BbsDialer.Status.WAITING, BbsDialer.Status.CONNECTING,
        )
        TermButton(
            stringResource(if (live) R.string.bbs_hang_up else R.string.bbs_call_done), theme,
            primary = true,
            onClick = onHangUp,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.ConnectedCallSection(
    theme: Theme,
    gap: androidx.compose.ui.unit.Dp,
    presentation: CallerPresentation,
    current: BbsDialer.View,
    screen: CallScreenState,
    onHangUp: () -> Unit,
) {
    val connectedLine = "${current.bbsName.ifEmpty { current.number }} · " +
        stringResource(R.string.bbs_call_connected)
    Term(connectedLine, theme, bold = true)
    if (!current.network) Term(stringResource(R.string.bbs_call_network_lost), theme, bold = true)
    if (screen.shown == CallTab.FILES) {
        CallerFiles(theme, presentation.owner, current, onBack = { screen.show(CallTab.CHAT) })
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(gap / 2),
        verticalArrangement = Arrangement.spacedBy(gap / 3),
    ) {
        TermButton(stringResource(R.string.bbs_chat), theme) { screen.show(CallTab.CHAT) }
        TermButton(stringResource(R.string.bbs_boards), theme) { screen.show(CallTab.BOARDS) }
        TermButton(stringResource(R.string.bbs_files_caller), theme) { screen.show(CallTab.FILES) }
    }
    if (screen.shown == CallTab.BOARDS) { CallerBoards(theme, current, onHangUp = onHangUp); return }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
        fun send() { screen.takeLine()?.let { AndroidBbs.call?.chat(it) } }
        Field(screen.chatLine, stringResource(R.string.bbs_field_chat), theme, Modifier.weight(1f), onAction = ::send) {
            screen.editLine(it)
        }
        TermButton(stringResource(R.string.bbs_send), theme) { send() }
        TermButton(stringResource(R.string.bbs_hang_up), theme, onClick = onHangUp)
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 3),
    ) {
        current.chat.asReversed().forEach { Term("${it.from}: ${it.text}", theme) }
        if (current.welcome.isNotEmpty()) Term(current.welcome, theme, bold = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.DialFormSection(
    theme: Theme,
    gap: androidx.compose.ui.unit.Dp,
    screen: CallScreenState,
    book: List<PhoneBook.Entry>,
    forgetNote: ForgetNote?,
    onDial: (String) -> Unit,
    onBack: () -> Unit,
    onForget: (String) -> Unit,
) {
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(gap / 3),
    ) {
        Term(stringResource(R.string.bbs_dial_label), theme, bold = true)
        fun tryDial() { screen.dialTyped()?.let(onDial) }
        Field(
            screen.number, stringResource(R.string.bbs_dial_label), theme, Modifier.fillMaxWidth(),
            onAction = ::tryDial,
        ) { screen.editNumber(it) }
        if (screen.incomplete) Term(stringResource(R.string.bbs_dial_incomplete), theme, bold = true)
        if (screen.noIdentity) Term(stringResource(R.string.bbs_no_number), theme)
        Row(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            TermButton(stringResource(R.string.bbs_dial), theme, primary = true) { tryDial() }
            TermButton(stringResource(R.string.bbs_back), theme, onClick = onBack)
        }
        Term(stringResource(R.string.bbs_dial_hint), theme)
        Term(stringResource(R.string.bbs_recent, book.size), theme, bold = true)
        forgetNote?.let { Term(stringResource(it.text, it.number), theme, bold = true) }
        book.forEach { entry ->
            Boxed(theme, Modifier.fillMaxWidth()) {
                Term("${entry.name.ifEmpty { entry.number }}  ${entry.number}", theme, bold = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
                    TermButton(stringResource(R.string.bbs_dial), theme) { onDial(entry.number) }
                    TermButton(stringResource(R.string.bbs_forget), theme) { onForget(entry.number) }
                }
            }
        }
    }
}

internal const val CALL_POLL_MS = 500L

/** What the dial page says after a Forget that was not saved: [text] about [number] (finding 13-02). */
internal data class ForgetNote(val text: Int, val number: String)

/** The BBS page's terminal frame, for tests that everything fits inside it (INV-309). */
/** Stable semantics identifier for the BBS page frame. */
const val FRAME_TAG = "bbs-frame"
internal const val PACING_TICK_MS = 100L

/**
 * The words for why a call ended (IMPLEMENTATION-BASELINE-548): each [com.goldenageretro.bbs.BbsDialer.Ending] has
 * its own, so a
 * new one cannot be added without them. The time-up words begin with BBS-CONNECTION-CONTRACT.md §6's own.
 */
fun endingWords(ending: BbsDialer.Ending): Int = when (ending) {
    BbsDialer.Ending.TIME_UP -> R.string.bbs_call_time_up
    BbsDialer.Ending.KICKED -> R.string.bbs_call_kicked
    BbsDialer.Ending.CLOSED -> R.string.bbs_call_closed
    BbsDialer.Ending.NETWORK -> R.string.bbs_call_ended_network
}

internal fun callStatus(status: BbsDialer.Status): Int = when (status) {
    BbsDialer.Status.LOOKING -> R.string.bbs_call_looking
    BbsDialer.Status.NOT_FOUND -> R.string.bbs_call_not_found
    BbsDialer.Status.WAITING -> R.string.bbs_call_waiting
    BbsDialer.Status.CONNECTING -> R.string.bbs_call_connecting
    BbsDialer.Status.CONNECTED -> R.string.bbs_call_connected
    BbsDialer.Status.FULL -> R.string.bbs_call_full
    BbsDialer.Status.DECLINED -> R.string.bbs_call_declined
    BbsDialer.Status.UNAVAILABLE -> R.string.bbs_call_unavailable
    BbsDialer.Status.NOT_THE_SAME_BBS -> R.string.bbs_call_changed
    BbsDialer.Status.ENDED -> R.string.bbs_call_ended
}
