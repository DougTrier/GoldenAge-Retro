/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun OwnedIconChoice1001(theme: Theme, component: ComponentName) {
    val context = LocalContext.current.applicationContext
    val holder = remember(context, component) { IconOwnHolders1001.holder1001(context, component) }
    val view by holder.state.collectAsState()
    val changes by IconPacks.changes.collectAsState()
    LaunchedEffect(holder, changes) { holder.load1001(context) }
    if (!view.available) return
    key(holder) { OwnIconActions1001(theme, context, holder, view) }
}

@Composable
private fun OwnIconActions1001(theme: Theme, context: Context, holder: IconOwnHolder1001, view: IconOwnView1001) {
    val lease = remember(holder) { IconOwnLease1001() }
    DisposableEffect(lease) { onDispose { lease.close1001() } }
    val desired = stringResource(if (view.desired) R.string.app_icon_own else R.string.app_icon_pack)
    val primary = primaryIconLabel1001(view, desired)
    Column {
        IconOwnReview1001(theme, view)
        OwnIconPrimary1001(theme, view, primary) { primaryClick1001(context, holder, lease, view) }
        OwnIconUnretained1001(theme, view)
        if (view.loaded && (view.hasIntent || view.unreadable)) {
            Action(stringResource(R.string.app_icon_keep_current1001), theme, compact = true) {
                holder.discard1001(context, lease, view.id)
            }
        }
    }
}

private fun primaryClick1001(context: Context, holder: IconOwnHolder1001,
    lease: IconOwnLease1001, view: IconOwnView1001) {
    if (needsOwnRead1001(view)) {
        if (lease.active && holder.state.value.id === view.id) holder.load1001(context)
    } else holder.choose1001(context, lease, view.id)
}

@Composable
private fun OwnIconPrimary1001(theme: Theme, view: IconOwnView1001, label: String, action: () -> Unit) {
    Column(Modifier.bringIntoViewRequester(iconChoiceReveal1000(view.pending, view.failed))) {
        Action(label, theme, compact = true, action = action)
        if (view.pending) Copy(stringResource(R.string.app_icon_pending), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (view.failed) Copy(stringResource(ownFailure1001(view)), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

@Composable
private fun OwnIconUnretained1001(theme: Theme, view: IconOwnView1001) {
    val unretained = view.hasIntent && !view.retained && !view.recovered
    if (unretained && !view.unreadable && !view.pending) {
        Copy(stringResource(R.string.app_icon_unretained1001), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

private fun needsOwnRead1001(view: IconOwnView1001): Boolean {
    val refusedRead = view.busy && !view.hasIntent
    return !view.loaded || view.unreadable || refusedRead
}

@Composable
private fun primaryIconLabel1001(view: IconOwnView1001, desired: String): String = when {
    needsOwnRead1001(view) -> stringResource(R.string.app_icon_read_retry1001)
    view.recovered || view.conflict ->
        stringResource(R.string.app_icon_confirm_recovered1001, iconValue1001(view.desired))
    view.failed -> stringResource(R.string.app_icon_retry, desired)
    else -> desired
}

@Composable
private fun IconOwnReview1001(theme: Theme, view: IconOwnView1001) {
    if (view.recovered || view.conflict) {
        Copy(stringResource(R.string.app_icon_current1001, iconValue1001(view.saved)), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
        Copy(stringResource(R.string.app_icon_recovered1001), theme, MetricRole.CAPTION, ColorRole.MUTED)
    } else if (view.loaded && view.saved == null && !view.hasIntent) {
        Copy(stringResource(R.string.app_icon_read_unavailable1001), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

@Composable
private fun iconValue1001(value: Boolean?): String = stringResource(when (value) {
    true -> R.string.app_icon_value_own1001
    false -> R.string.app_icon_value_pack1001
    null -> R.string.app_icon_value_unknown1001
})

private fun ownFailure1001(view: IconOwnView1001): Int = when {
    view.busy -> R.string.app_icon_busy1001
    view.unreadable -> R.string.app_icon_request_unreadable1001
    view.retirementFailed -> R.string.app_icon_retirement_failed1001
    else -> R.string.app_icon_not_saved
}
