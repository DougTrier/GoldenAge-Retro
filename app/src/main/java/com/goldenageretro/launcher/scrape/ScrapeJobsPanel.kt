/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Inert history is opened only by the person; no progress event opens a dialog or starts a request. */
@Composable
internal fun ScrapeJobsEntry(theme: Theme) {
    var open by remember { mutableStateOf(false) }
    Action(stringResource(R.string.scrape_jobs_title), theme) { open = true }
    if (open) ScrapeJobsDialog(theme) { open = false }
}

@Composable
private fun ScrapeJobsDialog(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<ScrapeRunRecord>?>(null) }
    var selected by remember { mutableStateOf<UUID?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val screen by BatchScrape.progress.collectAsState()
    val free by FreeArtBatch.progress.collectAsState()
    val progressSignal = listOf(screen?.jobId, screen?.done, screen?.state, free?.jobId, free?.checked, free?.running)
    LaunchedEffect(revision, progressSignal) {
        val read = readJobs(context)
        rows = read
        if (read == null) failed = true
        if (read?.none { it.plan.identity.jobId == selected } == true)
            selected = read.firstOrNull()?.plan?.identity?.jobId
    }
    fun control(action: suspend () -> Boolean) {
        if (busy) return
        busy = true; failed = false; confirming = false
        scope.launch {
            try { failed = !attemptControl(action) }
            finally { busy = false; revision++ }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        MenuCard(theme, onClose, dismissLabel = R.string.batch_close) {
            Copy(stringResource(R.string.scrape_jobs_title), theme, weight = 700, color = ColorRole.ACCENT)
            ScrapeTargetHistoryEntry(context, theme)
            JobReadStatus(theme, failed, busy) { failed = false; revision++ }
            JobSelection(theme, rows, selected, choosing,
                onChoose = { choosing = !choosing },
                onSelect = { selected = it; choosing = false; confirming = false })
            rows?.firstOrNull { it.plan.identity.jobId == selected }?.let { record ->
                JobSummary(theme, record)
                val canRequest = record.plan.options.provider == ScrapeRunProvider.FREE_ART ||
                    rememberScreenScraperArtworkReady()
                if (!busy) JobControls(context, theme, record, confirming, canRequest,
                    onConfirm = { confirming = true }, control = ::control)
                if (canRequest && !busy && !ScrapeJobControl.active(record.plan.identity.jobId) &&
                    ScrapeRetryControl.remaining(record) > 0L) {
                    ScrapeRetryControls(context, theme, record, ::control) { selected = it }
                }
            }
        }
    }
}

@Composable
private fun JobReadStatus(theme: Theme, failed: Boolean, busy: Boolean, onRefresh: () -> Unit) {
    if (failed) Copy(stringResource(R.string.scrape_jobs_unavailable), theme, color = ColorRole.ACCENT)
    if (busy) Copy(stringResource(R.string.scrape_jobs_working), theme)
    else Action(stringResource(R.string.scrape_jobs_refresh), theme, action = onRefresh)
}

@Composable
private fun JobSelection(theme: Theme, rows: List<ScrapeRunRecord>?, selected: UUID?, choosing: Boolean,
    onChoose: () -> Unit, onSelect: (UUID) -> Unit) {
    when {
        rows == null -> Copy(stringResource(R.string.scrape_jobs_reading), theme)
        rows.isEmpty() -> Copy(stringResource(R.string.scrape_jobs_empty), theme)
        else -> {
            Action(stringResource(R.string.scrape_jobs_choose), theme, action = onChoose)
            if (choosing) rows.forEach { row ->
                val chosen = row.plan.identity.jobId == selected
                Action(jobName(row), theme, primary = chosen) { onSelect(row.plan.identity.jobId) }
            }
        }
    }
}

@Composable
private fun JobControls(context: Context, theme: Theme, record: ScrapeRunRecord, confirming: Boolean,
    canRequest: Boolean, onConfirm: () -> Unit, control: (suspend () -> Boolean) -> Unit) {
    val id = record.plan.identity.jobId
    val live = ScrapeJobControl.active(id)
    val label = jobName(record)
    if (live) Action(stringResource(R.string.scrape_jobs_pause), theme) {
        control { ScrapeJobControl.pause(id); true }
    }
    if (canRequest && !live && record.state == ScrapeRunState.PAUSED && record.pending.isEmpty()) {
        Action(stringResource(R.string.scrape_jobs_resume), theme) {
            control { ScrapeJobControl.resume(context, record, label) }
        }
    }
    if (record.state in setOf(ScrapeRunState.PAUSED, ScrapeRunState.INTERRUPTED)) {
        Action(stringResource(R.string.scrape_jobs_cancel), theme) {
            control { ScrapeJobControl.cancel(context, record) is ScrapeRunRead.Recorded }
        }
    }
    if (!live && record.state in setOf(ScrapeRunState.COMPLETE, ScrapeRunState.CANCELLED)) {
        ForgetControls(context, theme, record, confirming, onConfirm, control)
    }
}

@Composable
private fun ForgetControls(context: Context, theme: Theme, record: ScrapeRunRecord, confirming: Boolean,
    onConfirm: () -> Unit, control: (suspend () -> Boolean) -> Unit) {
    if (!confirming) Action(stringResource(R.string.scrape_jobs_forget), theme, action = onConfirm)
    else {
        Copy(stringResource(R.string.scrape_jobs_forget_note), theme, MetricRole.CAPTION)
        Action(stringResource(R.string.scrape_jobs_forget_confirm), theme) {
            control { ScrapeJobControl.forget(context, record) is ScrapeRunRead.Forgotten }
        }
    }
}

@Composable
private fun jobName(record: ScrapeRunRecord): String = stringResource(
    if (record.plan.options.provider == ScrapeRunProvider.FREE_ART) R.string.scrape_jobs_free
    else R.string.scrape_jobs_screen,
    record.plan.identity.jobId.toString().take(JOB_LABEL_PREFIX))

@Composable
private fun JobSummary(theme: Theme, record: ScrapeRunRecord) {
    val live = ScrapeJobControl.active(record.plan.identity.jobId)
    Column {
        Copy(jobName(record), theme, weight = 600)
        Copy(stringResource(when (record.state) {
            ScrapeRunState.PAUSED -> if (live)
                R.string.scrape_jobs_running else R.string.scrape_jobs_paused
            ScrapeRunState.INTERRUPTED -> if (live) R.string.scrape_jobs_running else R.string.scrape_job_unconfirmed
            ScrapeRunState.COMPLETE -> R.string.scrape_jobs_complete
            ScrapeRunState.CANCELLED -> R.string.scrape_jobs_cancelled
        }), theme, color = ColorRole.ACCENT)
        val c = record.counts
        Copy(stringResource(R.string.scrape_jobs_counts, c.processed, record.plan.total, c.saved,
            c.notFound, c.failed, c.skipped, c.requests), theme, MetricRole.CAPTION)
        if (record.pending.isNotEmpty() && !live && record.state != ScrapeRunState.INTERRUPTED)
            Copy(stringResource(R.string.scrape_job_unconfirmed), theme,
            MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

private const val JOB_LABEL_PREFIX = 8

private suspend fun readJobs(context: Context): List<ScrapeRunRecord>? = try {
    withContext(Dispatchers.IO) { LibraryScrapeRuns.open(context).history() }
} catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { null }

private suspend fun attemptControl(action: suspend () -> Boolean): Boolean = try { action() }
catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { false }
