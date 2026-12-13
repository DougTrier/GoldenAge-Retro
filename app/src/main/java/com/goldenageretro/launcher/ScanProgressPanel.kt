/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.ScanProgress
import com.goldenageretro.persistence.ScanStep
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.delay

/** Where the running step started, so its own measured rate gives the estimate. */
internal data class StepStart(val step: ScanStep, val atMillis: Long, val done: Long)

/**
 * Minutes left in the running step from that step's own measured rate, or null while there is too little to measure
 * (under 10 s in the step, or under 1 % done). Never an invented number (IMPLEMENTATION-BASELINE-31).
 */
internal fun minutesLeftInStep(start: StepStart, progress: ScanProgress, nowMillis: Long): Double? {
    val done = progress.done ?: return null
    val total = progress.total ?: return null
    if (progress.step != start.step || total <= 0) return null
    val elapsed = nowMillis - start.atMillis
    val advanced = done - start.done
    if (elapsed < 10_000 || advanced <= 0 || advanced * 100 < total) return null
    val perMilli = advanced.toDouble() / elapsed
    return (total - done).coerceAtLeast(0) / perMilli / 60_000.0
}

/** The partition walker stages in memory. An action without observations has no measured count or phase. */
internal fun ScanProgress.awaitingObservations() =
    step == ScanStep.Walking && filesChecked == 0L && foldersChecked == 0L && foldersQueued == 0L &&
        done == null && total == null && lastFolder == null

/**
 * Live scan progress on the Library screen while a scan runs (WF-03A amendment, approved by Doug). Reads saved state
 * once a second through [read]; every number shown comes from it.
 */
@Composable
internal fun ScanProgressPanel(theme: Theme, read: suspend () -> ScanProgress?, clock: () -> Long = SystemClock::elapsedRealtime) {
    val resources = LocalResources.current
    val startedAt by remember { mutableLongStateOf(clock()) }
    var now by remember { mutableLongStateOf(clock()) }
    var progress by remember { mutableStateOf<ScanProgress?>(null) }
    var stepStart by remember { mutableStateOf<StepStart?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val read1 = try {
                read()?.takeUnless { it.awaitingObservations() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            now = clock()
            if (read1 != null && (stepStart?.step != read1.step)) stepStart = StepStart(read1.step, now, read1.done ?: 0)
            progress = read1
            delay(1_000)
        }
    }
    val numbers = NumberFormat.getIntegerInstance()
    // The panel's heading names the scan (concept R001); this shows its measured progress.
    val elapsed = stringResource(R.string.scan_progress_elapsed, DateUtils.formatElapsedTime((now - startedAt) / 1000))
    val shown = progress
    if (shown == null) {
        // The screen already identifies the active scan. Do not imply a stage or quote an unobserved zero.
        if (now - startedAt >= 1_000) Copy(elapsed, theme, MetricRole.CAPTION, ColorRole.MUTED)
        return
    }
    val fraction = shown.done?.let { done -> shown.total?.takeIf { it > 0 }?.let { total -> (minOf(done, total).toFloat() / total) } }
    if (fraction != null) ProgressBar(theme, fraction)
    Copy(stringResource(R.string.scan_progress_checked,
        resources.getQuantityString(R.plurals.scan_progress_files, shown.filesChecked.toQuantity(), numbers.format(shown.filesChecked)),
        resources.getQuantityString(R.plurals.scan_progress_folders, shown.foldersChecked.toQuantity(), numbers.format(shown.foldersChecked))), theme)
    val stepName = stringResource(when (shown.step) {
        ScanStep.Walking -> R.string.scan_step_walking
        ScanStep.CheckingDiscSets -> R.string.scan_step_disc_sets
        ScanStep.ReadingHeaders -> R.string.scan_step_headers
        ScanStep.Preparing -> R.string.scan_step_preparing
        ScanStep.Publishing -> R.string.scan_step_publishing
        ScanStep.BuildingView -> R.string.scan_step_view
    })
    val done = shown.done
    val total = shown.total
    val step = if (done != null && total != null && shown.step == ScanStep.Publishing) stringResource(R.string.scan_step_percent, stepName, minOf(done, total))
        else if (done != null && total != null) stringResource(R.string.scan_step_of, stepName, numbers.format(minOf(done, total)), numbers.format(total))
        else stepName
    // Secondary lines use the caption size, the folders still to check share the step's line, and the current folder keeps
    // to one line, so Stop scan stays in view on the Odin's panel at the normal text size (INV-175).
    val queued = shown.foldersQueued.takeIf { shown.step == ScanStep.Walking && it > 0 }
        ?.let { resources.getQuantityString(R.plurals.scan_progress_queued, it.toQuantity(), numbers.format(it)) }
    Copy(if (queued != null) stringResource(R.string.scan_progress_pair, step, queued) else step, theme, MetricRole.CAPTION)
    if (shown.step == ScanStep.Walking) {
        shown.lastFolder?.let { Copy(stringResource(R.string.scan_progress_now, it), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1) }
    }
    // A first or fresh scan with this device's measured rates shows the whole scan's time left (baseline 36).
    val whole = shown.leftMillis
    val left = stepStart?.let { minutesLeftInStep(it, shown, now) }
    Copy(when {
        whole != null -> {
            val minutes = kotlin.math.ceil(whole / 60_000.0).toInt()
            if (minutes < 1) stringResource(R.string.scan_progress_pair, elapsed, stringResource(R.string.scan_progress_total_short))
            else stringResource(R.string.scan_progress_pair, elapsed, resources.getQuantityString(R.plurals.scan_progress_total, minutes, minutes))
        }
        left == null -> elapsed
        left < 1.0 -> stringResource(R.string.scan_progress_pair, elapsed, stringResource(R.string.scan_progress_left_short))
        else -> {
            val minutes = kotlin.math.ceil(left).toInt()
            stringResource(R.string.scan_progress_pair, elapsed, resources.getQuantityString(R.plurals.scan_progress_left, minutes, minutes))
        }
    }, theme, MetricRole.CAPTION, ColorRole.MUTED)
}

private fun Long.toQuantity(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

/** A measured fraction as a bar in the accent colour on the inset colour (concept R001); never an invented number. */
@Composable
private fun ProgressBar(theme: Theme, fraction: Float) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape((theme.metric(MetricRole.GAP) / 4).dp)
    Box(Modifier.fillMaxWidth().height((theme.metric(MetricRole.GAP) / 2).dp).background(theme.ink(ColorRole.INSET), shape)
        .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(theme.ink(ColorRole.ACCENT), shape))
    }
}
