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
import androidx.compose.foundation.layout.fillMaxSize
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
import java.util.Locale

/** Use the ordinary wide viewport before falling back to the reachable linear page at larger text/shorter sizes. */
@Composable
internal fun PlayHistoryViewport(theme: Theme, view: PlayHistoryView, locale: Locale, actions: PlayHistoryActions) {
    val floor = (theme.metric(MetricRole.ACTION) * BODY_ACTION_ROWS + theme.metric(MetricRole.CAPTION) *
        LocalDensity.current.fontScale * BODY_CAPTION_LINES + theme.metric(MetricRole.GAP) * PAGE_GAP_BANDS).dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTION_COLUMNS).dp && maxHeight >= floor) {
            HistoryWidePanel(theme, view, locale, actions)
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            PlayHistoryPanel(theme, view, locale, actions)
        }
    }
}

/** The ordinary landscape page uses both columns; its global confirmation is outside the ranked-data scroller. */
@Composable
private fun HistoryWidePanel(theme: Theme, view: PlayHistoryView, locale: Locale, actions: PlayHistoryActions) {
    val gap = theme.tight() / 2
    // Place the heading beside populated rankings so it does not consume their viewport height (1209).
    val headingInControls = !view.unavailable && view.recording != null && view.played?.games?.isNotEmpty() == true
    Column(Modifier.fillMaxSize()
        .themedSurface(theme)
        .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (!headingInControls) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Copy(stringResource(R.string.history497_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                }
                Box(Modifier.weight(HEADER_DESCRIPTION_WEIGHT)) {
                    Copy(stringResource(R.string.history497_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
            ManualContextHelpSlot()
        }
        if (view.unavailable) {
            Copy(stringResource(R.string.history497_unavailable), theme, color = ColorRole.ACCENT)
            OwnedAction(stringResource(R.string.history497_retry), theme, view, primary = true) {
                if (it === view) actions.retry()
            }
        } else if (view.recording == null) {
            Copy(stringResource(R.string.history497_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
        } else {
            Row(Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (headingInControls) {
                        Copy(stringResource(R.string.history497_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                        Copy(stringResource(R.string.history497_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        ManualContextHelpSlot()
                    }
                    HistoryRecordingControls(theme, view, actions)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                    HistoryPeriodControls(theme, view, locale, actions)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        HistoryRankedGames(theme, view, actions)
                    }
                }
            }
            HistoryWideClear(theme, view, actions)
        }
    }
}

/** A result belongs beside its clear action, leaving both settings columns their full height. */
@Composable
private fun HistoryWideClear(theme: Theme, view: PlayHistoryView, actions: PlayHistoryActions) {
    if (view.confirmAll) HistoryAllClear(theme, view, actions, beside = true)
    else Row(horizontalArrangement = Arrangement.spacedBy(theme.tight() / 2),
        verticalAlignment = Alignment.CenterVertically) {
        HistoryAllClear(theme, view, actions)
        Box(Modifier.weight(1f)) { HistoryClearNotice(theme, view) }
    }
}

/** A clear result never changes meaning when the layout changes. */
@Composable
internal fun HistoryClearNotice(theme: Theme, view: PlayHistoryView) {
    view.notice?.let { notice ->
        Copy(stringResource(if (notice == PlayHistoryNotice.Cleared) R.string.history497_cleared
            else R.string.history497_clear_failed), theme, MetricRole.CAPTION,
            if (notice == PlayHistoryNotice.Cleared) ColorRole.MUTED else ColorRole.ACCENT)
    }
}

private const val BODY_ACTION_ROWS = 2
private const val BODY_CAPTION_LINES = 8
private const val WIDE_ACTION_COLUMNS = 15
private const val PAGE_GAP_BANDS = 3
private const val HEADER_DESCRIPTION_WEIGHT = 2f
