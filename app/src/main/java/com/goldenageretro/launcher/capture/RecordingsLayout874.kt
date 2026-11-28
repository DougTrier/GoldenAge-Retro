/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.rememberKeyboardShown
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal enum class RecordingArea874(@StringRes val label: Int) {
    Recording(R.string.recordings874_recording), Shortcut(R.string.recordings874_shortcut),
    Control(R.string.recordings874_control), Setup(R.string.recordings874_setup),
    Destinations(R.string.recordings874_destinations), Clips(R.string.capture_clips),
    Recovery(R.string.recordings874_recovery),
}

/** Owners remain composed at the page occurrence; these are rendering slots, not state factories. */
internal data class RecordingContent874(val notice: Int?, val content: @Composable () -> Unit)
internal data class StreamingContent874(
    val notice: Int?, val information: @Composable (destinations: Boolean) -> Unit,
    val setup: @Composable () -> Unit, val destinations: @Composable () -> Unit,
)

/** A short real-keyboard viewport yields only this page's heading, never its field or action targets. */
@Composable
internal fun RecordingShell874(theme: Theme, area: RecordingArea874, onArea: (RecordingArea874) -> Unit,
    information: @Composable () -> Unit, controls: @Composable () -> Unit) {
    val keyboard = rememberKeyboardShown()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tightInput = keyboard && maxHeight < (theme.metric(MetricRole.ACTION) * INPUT_ACTIONS).dp
        Column(Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (tightInput) 0.dp else theme.tight())) {
            if (!tightInput) FlowRow(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Copy(stringResource(R.string.capture_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                LookDropdown872(theme, stringResource(area.label),
                    RecordingArea874.entries.map { LookOption872(it.name, stringResource(it.label)) }, area.name, area) {
                    onArea(RecordingArea874.valueOf(it))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { RecordingColumns874(theme, tightInput, information, controls) }
        }
    }
}

/** Wide screens use both columns; enlarged text and narrow screens retain bounded readable readers. */
@Composable
internal fun RecordingColumns874(theme: Theme, tightInput: Boolean,
    information: @Composable () -> Unit,
    controls: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS).dp &&
            LocalDensity.current.fontScale <= NORMAL_TEXT
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            Column(Modifier.weight(INFO_SHARE).verticalScroll(rememberScrollState())) {
                RecordingCard874(theme, tightInput, content = information)
            }
            Column(Modifier.weight(1f - INFO_SHARE).verticalScroll(rememberScrollState())) {
                RecordingCard874(theme, tightInput, compact = true, content = controls)
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            RecordingCard874(theme, tightInput, content = information)
            RecordingCard874(theme, tightInput, compact = true, content = controls)
        }
    }
}

@Composable
private fun RecordingCard874(theme: Theme, tightInput: Boolean, compact: Boolean = false,
    content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(theme.ink(ColorRole.SURFACE),
        RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .padding(horizontal = if (tightInput) 0.dp else (theme.metric(MetricRole.PADDING) * PANEL_PADDING_SHARE).dp,
            vertical = if (tightInput) 0.dp else (theme.metric(MetricRole.PADDING) *
                if (compact) CONTROL_PADDING_SHARE else PANEL_PADDING_SHARE).dp),
        verticalArrangement = Arrangement.spacedBy(theme.tight() * if (compact) CONTROL_GAP_SHARE else 1f)) { content() }
}

private const val INPUT_ACTIONS = 3
private const val WIDE_ACTIONS = 12
private const val NORMAL_TEXT = 1.1f
private const val INFO_SHARE = 0.43f
private const val PANEL_PADDING_SHARE = 0.5f

private const val CONTROL_PADDING_SHARE = 1f / 6f
private const val CONTROL_GAP_SHARE = 0.5f
