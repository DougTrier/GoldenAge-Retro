/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun ManualFollowToggle(theme: Theme, view: ManualFollowView, selection: ManualFollowSelection,
    save: (Boolean) -> Boolean, applied: (Boolean) -> Unit) {
    if (!view.loaded) {
        Copy(stringResource(R.string.manual798_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
        return
    }
    val choice = stringResource(if (view.desired) R.string.panels_on else R.string.panels_off)
    val label = "${stringResource(R.string.workspace_follow)}: $choice"
    if (view.unreadable) Copy(label, theme)
    else Action(label, theme, compact = true) { selection.toggle(view.id, save)?.let(applied) }
}

@Composable
internal fun ManualFollowStatus(theme: Theme, view: ManualFollowView, selection: ManualFollowSelection,
    save: (Boolean) -> Boolean, applied: (Boolean) -> Unit) {
    if (view.pending) Copy(stringResource(R.string.manual798_pending), theme, MetricRole.CAPTION, ColorRole.MUTED)
    when {
        view.unreadable -> Copy(stringResource(R.string.manual798_unreadable), theme,
            MetricRole.CAPTION, ColorRole.ACCENT)
        view.clearFailed -> Copy(stringResource(R.string.manual798_clear_failed), theme,
            MetricRole.CAPTION, ColorRole.ACCENT)
        view.failed -> Copy(stringResource(R.string.manual798_not_kept), theme,
            MetricRole.CAPTION, ColorRole.ACCENT)
    }
    if (view.recovered) Copy(stringResource(R.string.manual798_recovered), theme,
        MetricRole.CAPTION, ColorRole.ACCENT)
    if (view.unretainedFailure) {
        Copy(stringResource(R.string.manual798_unretained), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
    ManualFollowSavedStatus(theme, view)
    if (view.failed || view.recovered) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Action(stringResource(R.string.manual798_retry), theme, compact = true) {
                selection.retry(view.id, save)?.let(applied)
            }
            if (view.saved != null) Action(stringResource(R.string.manual798_use_saved), theme, compact = true) {
                selection.useSaved(view.id)
            }
        }
    }
}

@Composable
private fun ManualFollowSavedStatus(theme: Theme, view: ManualFollowView) {
    if (view.failed || view.pending || view.recovered) {
        view.saved?.let { value ->
            val saved = stringResource(if (value) R.string.panels_on else R.string.panels_off)
            val role = if (view.recovered) R.string.manual798_using_saved else R.string.manual798_saved
            Copy(stringResource(role, saved), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}
