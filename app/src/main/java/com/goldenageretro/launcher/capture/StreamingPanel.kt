/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Streaming in Recordings (IMP-24.02, IMP-24.06): destinations with guided YouTube, Twitch, Facebook and Kick setup and
 * Custom RTMPS; each key typed once into a hidden field and kept in the vault; plain RTMP is refused.
 * [onGoLive] asks Android's consent and starts one encode to every chosen destination, with the recording
 * too when the recording choice is on.
 */
@Composable
internal fun rememberStreamingContent874(theme: Theme, onGoLive: (CaptureOutput) -> Unit): StreamingContent874 {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember { StreamDestinations(context) }
    // Read off the main thread below; never during composition (INV-856).
    var list by remember { mutableStateOf<List<StreamDestination>>(emptyList()) }
    var unreadable by remember { mutableStateOf(false) }
    var keys by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var refresh by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf<StreamService?>(null) }
    var server by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var record by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    val streams by Capture.streams.collectAsState()
    val arrived by com.goldenageretro.launcher.transfer.AccountArrivals.revision.collectAsState()
    LaunchedEffect(refresh, arrived) {
        val stored = withContext(Dispatchers.IO) { store.stored() }
        unreadable = stored is StoredList.Unreadable
        list = stored.rows
        keys = withContext(Dispatchers.IO) { list.filter { store.hasKey(it) }.map { it.id }.toSet() }
    }
    var formRev by remember { mutableStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    // Every change goes through the destinations' one command owner, off the main thread, and is read back after
    // (INV-855, INV-856); a failure is said, never shown as done, and stale completions never wipe newer drafts.
    fun change(command: suspend () -> StreamEdit, done: () -> Unit = {}) {
        if (busy) return
        val ticket = formRev
        busy = true
        scope.launch {
            try {
                val edit = withContext(Dispatchers.IO) { command() }
                if (ticket == formRev) {
                    status = streamEditWords(edit)
                    if (edit == StreamEdit.SAVED) done()
                }
                refresh++
            } finally {
                busy = false
            }
        }
    }
    var inspected by remember { mutableStateOf<UUID?>(null) }
    val chosen = list.filter { it.selected && it.usable && it.id in keys }
    return StreamingContent874(status, information = { destinations ->
        Copy(stringResource(R.string.stream_title), theme, MetricRole.HEAD)
        adding?.let { Copy(stringResource(R.string.stream_adding, it.label), theme, MetricRole.CAPTION) }
            if (server.trim().startsWith("rtmp://", ignoreCase = true)) Copy(stringResource(R.string.stream_plain_refused), theme,
                MetricRole.CAPTION, ColorRole.ACCENT)
        if (chosen.isNotEmpty() && StreamDestinations.tooSlow(context, STREAM_BITS, chosen.size)) {
            Copy(stringResource(R.string.stream_too_slow, chosen.size), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        if (destinations) {
            val d = list.firstOrNull { it.id == inspected } ?: list.firstOrNull()
            if (d != null) androidx.compose.runtime.key(d.id, d) {
            val live = streams[d.id]
            val state = when {
                live != null -> stringResource(streamWords(live))
                d.id !in keys -> stringResource(R.string.stream_no_key)
                !d.usable -> stringResource(R.string.stream_unusable)
                else -> stringResource(R.string.stream_ready)
            }
            Copy("${d.service.label} · ${d.url?.host ?: d.server} · $state", theme, MetricRole.CAPTION)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(if (d.selected) R.string.stream_chosen else R.string.stream_choose), theme, compact = true,
                    primary = d.selected) { change({ store.choose(d.id, !d.selected) }) }
                Action(stringResource(R.string.stream_remove), theme, compact = true) { change({ store.remove(d) }) }
            }
            }
        }
        Copy(stringResource(R.string.stream_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }, setup = {
        val choosing = adding
        if (choosing == null) {
            LookDropdown872(theme, stringResource(R.string.recordings874_service),
                StreamService.entries.map { LookOption872(it.name, stringResource(R.string.stream_add, it.label)) }, null, adding ?: "services") {
                if (!busy) {
                    val service = StreamService.valueOf(it)
                    adding = service; server = service.server.orEmpty(); key = ""; formRev++
                }
            }
        } else {
            if (choosing.server == null) SignInField(theme, stringResource(R.string.stream_server), server, secret = false) {
                if (!busy) {
                    val prevHost = RtmpUrl.parse(server)?.host
                    val nextHost = RtmpUrl.parse(it)?.host
                    if (key.isNotEmpty() && (nextHost == null || (prevHost != null && prevHost != nextHost))) key = ""
                    server = it; formRev++
                }
            }
            SignInField(theme, stringResource(R.string.stream_key), key, secret = true) {
                if (!busy) { key = it; formRev++ }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(R.string.stream_save), theme, compact = true, primary = true) {
                    if (busy) return@Action
                    val url = RtmpUrl.parse(server)
                    if (url == null || key.isBlank()) { status = R.string.stream_bad_entry; return@Action }
                    val destination = StreamDestination(UUID.randomUUID(), choosing, server.trim(), selected = true)
                    val secret = key.trim()
                    // The form clears only once the destination and its key are both kept (INV-855).
                    change({ store.add(destination, secret) }) { key = ""; adding = null }
                }
                Action(stringResource(R.string.stream_cancel), theme, compact = true) {
                    if (!busy) { adding = null; key = ""; formRev++ }
                }
            }
        }
    }, destinations = {
        if (unreadable) Copy(stringResource(R.string.stream_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        else if (list.isEmpty()) Copy(stringResource(R.string.recordings874_no_destinations), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
        else {
            val selected = list.firstOrNull { it.id == inspected } ?: list.first()
            val label = stringResource(R.string.recordings874_destination, list.indexOf(selected) + 1, selected.service.label)
            LookDropdown872(theme, label,
                list.mapIndexed { index, item -> LookOption872(item.id.toString(),
                    stringResource(R.string.recordings874_destination, index + 1, item.service.label)) },
                selected.id.toString(), list) { inspected = UUID.fromString(it) }
        }
        val record0 = stringResource(if (record) R.string.panels_on else R.string.panels_off)
        Action("${stringResource(R.string.stream_also_record)}: $record0", theme) { record = !record }
        if (!Capture.busy) Action(stringResource(R.string.stream_go_live, chosen.size), theme, primary = true) {
            if (chosen.isEmpty()) { status = R.string.stream_none_chosen; return@Action }
            val alsoRecord = record
            scope.launch {
                // The keys are read into memory for this stream only; they never travel in an Intent or a file.
                val ready = withContext(Dispatchers.IO) {
                    chosen.mapNotNull { d -> d.url?.let { url -> store.withKey(d) { secret -> Triple(d.id, url, secret) } } }
                }
                if (ready.isEmpty()) { status = R.string.stream_no_key; return@launch }
                onGoLive(CaptureOutput(alsoRecord, ready))
            }
        }
    })
}

/** What a destination change ended with, in words; null when it was kept. */
private fun streamEditWords(edit: StreamEdit): Int? = when (edit) {
    StreamEdit.SAVED -> null
    StreamEdit.FULL -> R.string.stream_full
    StreamEdit.UNREADABLE -> R.string.stream_unreadable
    StreamEdit.KEY_NOT_SAVED -> R.string.stream_key_not_saved
    StreamEdit.KEY_NOT_FORGOTTEN -> R.string.stream_key_not_forgotten
    StreamEdit.NOT_SAVED -> R.string.stream_not_saved
    StreamEdit.KEY_LEFT -> R.string.stream_key_left
    StreamEdit.UNCONFIRMED -> R.string.stream_unconfirmed
    StreamEdit.PENDING_UNREADABLE -> R.string.stream_pending_unreadable
    StreamEdit.AMBIGUOUS -> R.string.stream_ambiguous
}

private fun streamWords(status: StreamStatus): Int = when (status) {
    StreamStatus.Connecting -> R.string.stream_connecting
    StreamStatus.Live -> R.string.stream_live
    StreamStatus.Failed -> R.string.stream_failed
    StreamStatus.Refused -> R.string.stream_refused
    StreamStatus.Ended -> R.string.stream_ended
}

/** The stream's video and audio rate together, used for the upload check (6 Mbit/s video and 128 kbit/s audio). */
internal const val STREAM_BITS = 6_128_000L
