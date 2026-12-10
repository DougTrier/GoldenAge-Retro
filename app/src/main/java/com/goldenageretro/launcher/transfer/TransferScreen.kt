/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, File Transfer (IMP-16.01 to IMP-16.06): Start receiving opens a session on this network only, showing the
 * address, the code and the certificate fingerprint; progress, Discard unfinished, remembered computers with Forget,
 * free space, the cable route, and Bluetooth headphones through Android's own settings.
 */
@Composable
internal fun TransferScreen(theme: Theme) {
    val context = LocalContext.current
    val app = context.applicationContext
    val state by Transfer.now.collectAsState()
    var counts by remember { mutableStateOf(TransferItemCounts()) }
    var free by remember { mutableStateOf(0L) }
    var remembered by remember { mutableStateOf<List<String>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var forgetFailed by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<Int?>(null) }
    // Android 17: accepting a connection needs local network access, asked at Start (INV-667, baseline 1065).
    val withNetwork = com.goldenageretro.launcher.rememberLocalNetworkStart { status = R.string.transfer1065_network_refused }
    LaunchedEffect(state, refresh) {
        while (true) {
            val store = withContext(Dispatchers.IO) { Transfer.store(app) }
            val items = store.all()
            counts = TransferItemCounts(
                published = items.count { it.state == ItemState.Published },
                active = items.count { it.state != ItemState.Published && it.state != ItemState.Failed },
                failed = items.count { it.state == ItemState.Failed },
            )
            free = withContext(Dispatchers.IO) { store.free() }
            remembered = withContext(Dispatchers.IO) { RememberedComputers(app).labels() }
            if (state !is Receiving.Open) break
            delay(PROGRESS_MS)
        }
    }
    var area by remember { mutableStateOf(TransferArea876.Receiving) }
    val discardState by Transfer.discardWork.state.collectAsState()
    TransferLayout876(theme, area, { area = it }, information = {
        status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        TransferInformation876(theme, state)
    }) {
        if (state is Receiving.Open) {
            Action(stringResource(R.string.transfer_stop), theme, Modifier.fillMaxWidth(), primary = true) { Transfer.stop(app) }
        } else Action(stringResource(R.string.transfer_start), theme, Modifier.fillMaxWidth(), primary = true) {
            status = null
            withNetwork { Transfer.start(app) }
        }
        when (area) {
            TransferArea876.Receiving -> {
                Action(stringResource(R.string.transfer_bluetooth_open), theme, compact = true) {
                    status = try {
                        com.goldenageretro.launcher.CompanionLaunches.start(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); null
                    } catch (_: android.content.ActivityNotFoundException) { R.string.transfer_bluetooth_missing }
                }
                Copy(stringResource(R.string.transfer_destination, Formatter.formatShortFileSize(app, free)), theme, MetricRole.CAPTION)
                Copy(
                    stringResource(R.string.transfer_counts, counts.published, counts.active, counts.failed),
                    theme, MetricRole.CAPTION,
                )
                if (counts.active + counts.failed > 0) {
                    Copy(stringResource(R.string.transfer_resume_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
            TransferArea876.Unfinished -> {
                TransferDiscardControls(theme, Transfer.discardWork, counts.active + counts.failed > 0,
                    remove = { Transfer.store(app).discardUnfinished() }, onFinished = { refresh++ })
                if (counts.active + counts.failed == 0 && discardState is TransferDiscardState.Idle) {
                    Copy(stringResource(R.string.transfer876_no_unfinished), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
            TransferArea876.Computers -> {
                TransferRemembered876(theme, remembered) { label ->
                    // Written off the main thread, where the remembered-computers file is never touched (INV-856).
                    scope.launch {
                        val forgotten = withContext(Dispatchers.IO) {
                            val server = Transfer.server
                            if (server != null) server.forget(label) else RememberedComputers(app).forget(label)
                        }
                        // A forget that could not be saved is said, never shown as done (Codex release audit 06).
                        forgetFailed = if (forgotten) null else label
                        refresh++
                    }
                }
                forgetFailed?.let {
                    Copy(stringResource(R.string.transfer876_forget_failed, it), theme, MetricRole.CAPTION,
                        ColorRole.ACCENT)
                }
            }
        }
    }
}

/** Standard themed action/status; completion refreshes inspection, never starts receiving or repeats work. */
@Composable
internal fun TransferDiscardControls(theme: Theme, work: TransferDiscardWork, available: Boolean,
    remove: () -> Int, onFinished: () -> Unit) {
    val state by work.state.collectAsState()
    LaunchedEffect(state) {
        if (state is TransferDiscardState.Done || state is TransferDiscardState.Failed) onFinished()
    }
    if (available && state !is TransferDiscardState.Working) {
        Action(stringResource(R.string.transfer_discard), theme, Modifier.fillMaxWidth()) { work.start(remove) }
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        when (val current = state) {
            TransferDiscardState.Idle -> Unit
            is TransferDiscardState.Working -> Copy(stringResource(R.string.transfer_discard_pending), theme)
            is TransferDiscardState.Done -> Copy(
                pluralStringResource(R.plurals.transfer_discard_done, current.removed, current.removed), theme)
            is TransferDiscardState.Failed -> Copy(stringResource(R.string.transfer_discard_failed), theme,
                color = ColorRole.ACCENT)
        }
    }
}

private data class TransferItemCounts(val published: Int = 0, val active: Int = 0, val failed: Int = 0)

private const val PROGRESS_MS = 1_000L
