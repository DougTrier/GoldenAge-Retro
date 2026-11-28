/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** The same current editor callbacks occupy either finite wide columns or the readable linear fallback. */
@Composable
internal fun PanelsLayout870(theme: Theme, showChoices: Boolean, choices: @Composable (Boolean) -> Unit,
    information: @Composable () -> Unit, actions: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS).dp &&
            LocalDensity.current.fontScale <= NORMAL_FONT_SCALE
        if (wide) PanelsWide870(theme, showChoices, choices, information, actions)
        else Column(Modifier.verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Copy(stringResource(R.string.panels_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                Copy(stringResource(R.string.panels_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
                if (showChoices) choices(false)
                information()
                actions()
            }
        }
    }
}

@Composable
private fun PanelsWide870(theme: Theme, showChoices: Boolean, choices: @Composable (Boolean) -> Unit,
    information: @Composable () -> Unit, actions: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()
        .background(theme.ink(ColorRole.SURFACE),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .padding((theme.metric(MetricRole.PADDING) * INSET_SCALE).dp),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalAlignment = Alignment.CenterVertically) {
            Copy(stringResource(R.string.panels_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            Box(Modifier.weight(1f)) {
                Copy(stringResource(R.string.panels_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            if (showChoices) Box(Modifier.weight(CHOICE_SHARE).verticalScroll(rememberScrollState())) {
                choices(true)
            }
            Column(Modifier.weight(if (showChoices) STATUS_SHARE else 1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) { information() }
                // A finite action area preserves focus navigation for unusually tall content.
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) { actions() }
            }
        }
    }
}

/** Four independent values use equal themed row surfaces; choosing one never changes a different value. */
@Composable
internal fun PanelChoices870(theme: Theme, view: PanelChoiceView, labels: List<String>, twoColumns: Boolean,
    toggle: (Any, LibraryPanel) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
        if (view.unreadable && view.knownDesired) {
            Copy(stringResource(R.string.panels819_unfinished), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        LibraryPanel.entries.chunked(if (twoColumns) 2 else 1).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
                row.forEach { panel ->
                    Box(Modifier.weight(1f)) {
                        PanelChoice870(theme, view, panel, labels[panel.ordinal], toggle)
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelChoice870(theme: Theme, view: PanelChoiceView, panel: LibraryPanel, label: String,
    toggle: (Any, LibraryPanel) -> Unit) {
    val state = stringResource(if (panel in view.desired) R.string.panels_on else R.string.panels_off)
    OwnedRow(theme, view.id,
        onPress = if (view.unreadable || view.conflict) null else { token -> toggle(token, panel) }) {
        Copy("$label: $state", theme)
    }
}

private const val WIDE_ACTIONS = 12
private const val NORMAL_FONT_SCALE = 1.1f
private const val INSET_SCALE = 2f / 3f
private const val CHOICE_SHARE = 0.6f
private const val STATUS_SHARE = 0.4f
