/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.goldenageretro.launcher.launch.LaunchReport
import com.goldenageretro.launcher.launch.LaunchReports
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * This game's launch reports (IMP-32.20, INV-782): for each launch in the last seven days, whether Goldenage handed it
 * to its emulator or stopped it first and why, with the emulator, version, route and what was sent. Keep holds one past
 * seven days; Let go returns it to the seven-day keeping. Nothing here is sent anywhere.
 */
@Composable
internal fun LaunchReportDialog(theme: Theme, gameId: String, store: LaunchReports? = null, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val reports = remember { store ?: LaunchReports(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableStateOf(0) }
    var shown by remember { mutableStateOf<List<LaunchReport>?>(null) }
    var keepFailed by remember { mutableStateOf(false) }
    LaunchedEffect(revision) { shown = withContext(Dispatchers.IO) { reports.forGame(gameId) } }
    Dialog(onDismissRequest = onClose) {
        Panel(theme) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.report1118_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(R.string.report1118_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                val list = shown
                when {
                    list == null -> Copy(stringResource(R.string.report1118_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    list.isEmpty() -> Copy(stringResource(R.string.report1118_none), theme, MetricRole.BODY)
                    else -> for (report in list) {
                        LaunchReportEntry(theme, report) { keep ->
                            scope.launch {
                                keepFailed = !withContext(Dispatchers.IO) { reports.keep(report.id, keep) }
                                revision++
                            }
                        }
                    }
                }
                if (keepFailed) Copy(stringResource(R.string.report1118_keep_failed), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                Action(stringResource(R.string.report1118_close), theme, compact = true) { onClose() }
            }
        }
    }
}

@Composable
private fun LaunchReportEntry(theme: Theme, report: LaunchReport, onKeep: (Boolean) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val at = DateUtils.formatDateTime(context, report.atMillis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    Copy(at, theme, MetricRole.BODY, ColorRole.ACCENT)
    val emulator = report.emulator ?: stringResource(R.string.report1118_no_emulator)
    if (report.handedOver) {
        Copy(stringResource(R.string.report1118_handed_over, emulator), theme, MetricRole.CAPTION)
        Copy(stringResource(R.string.report1118_checked), theme, MetricRole.CAPTION, ColorRole.MUTED)
        val back = report.returnedMillis
        Copy(if (back == null) stringResource(R.string.report1118_not_back)
            else stringResource(R.string.report1118_back, DateUtils.formatElapsedTime(((back - report.atMillis) / 1000).coerceAtLeast(0))),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
    } else {
        val why = report.refusal()?.let { launchMessage(resources, it, SearchLibrary.systemName(report.system)) }
            ?: stringResource(R.string.launch_unavailable)
        Copy(stringResource(R.string.report1118_stopped, why), theme, MetricRole.CAPTION)
    }
    listOfNotNull(report.packageName, report.version, report.route).takeIf { it.isNotEmpty() }?.let {
        Copy(stringResource(R.string.report1118_emulator, it.joinToString(" · ")), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    report.sent?.let { Copy(stringResource(R.string.report1118_sent, it), theme, MetricRole.CAPTION, ColorRole.MUTED) }
    Action(stringResource(if (report.kept) R.string.report1118_let_go else R.string.report1118_keep), theme, compact = true) {
        onKeep(!report.kept)
    }
}
