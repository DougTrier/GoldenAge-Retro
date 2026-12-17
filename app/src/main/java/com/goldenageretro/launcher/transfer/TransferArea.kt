/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.storage.StorageColumns873
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal enum class TransferArea876(@StringRes val label: Int) {
    Receiving(R.string.transfer876_receiving), Unfinished(R.string.transfer876_unfinished),
    Computers(R.string.transfer_remembered),
}

/** Selection changes presentation only; the screen retains all operation and session owners. */
@Composable
internal fun TransferLayout876(theme: Theme, area: TransferArea876, onArea: (TransferArea876) -> Unit,
    information: @Composable () -> Unit, controls: @Composable () -> Unit) {
    StorageColumns873(theme, information = {
        Copy(stringResource(R.string.transfer_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
        LookDropdown872(theme, stringResource(area.label),
            TransferArea876.entries.map { LookOption872(it.name, stringResource(it.label)) }, area.name, area) {
            onArea(TransferArea876.valueOf(it))
        }
        information()
    }, controls = controls)
}

/** Original connection details and help retain readable bounded scrolling beside the visible controls. */
@Composable
internal fun TransferInformation876(theme: Theme, state: Receiving) {
    when (state) {
        is Receiving.Open -> {
            Copy(stringResource(R.string.transfer_open_line), theme, MetricRole.CAPTION)
            Copy(state.address, theme, MetricRole.HEAD, ColorRole.ACCENT, maxLines = 1)
            if (state.locked) Copy(stringResource(R.string.transfer_locked), theme, color = ColorRole.ACCENT)
            else Copy(stringResource(R.string.transfer_code, state.code), theme, MetricRole.HEAD)
            Copy(stringResource(R.string.transfer_warning_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            Copy(stringResource(R.string.transfer_fingerprint, state.fingerprint), theme,
                MetricRole.CAPTION, ColorRole.MUTED)
        }
        Receiving.NoNetwork -> Copy(stringResource(R.string.transfer_no_network), theme, color = ColorRole.ACCENT)
        Receiving.Failed -> Copy(stringResource(R.string.transfer_failed), theme, color = ColorRole.ACCENT)
        Receiving.TimedOut -> Copy(stringResource(R.string.transfer_time_limit), theme, color = ColorRole.ACCENT)
        Receiving.Off -> Unit
    }
    Copy(stringResource(R.string.transfer_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
    Copy(stringResource(R.string.transfer_cable_title), theme, MetricRole.HEAD)
    Copy(stringResource(R.string.transfer_cable_line), theme, MetricRole.CAPTION)
    Copy(stringResource(R.string.transfer_nas_title), theme, MetricRole.HEAD)
    Copy(stringResource(R.string.transfer_nas_line), theme, MetricRole.CAPTION)
    Copy(stringResource(R.string.transfer_bluetooth_title), theme, MetricRole.HEAD)
    Copy(stringResource(R.string.transfer_bluetooth_line), theme, MetricRole.CAPTION)
}

/** The selected label is never an instruction to forget a computer; only the explicit action dispatches. */
@Composable
internal fun TransferRemembered876(theme: Theme, labels: List<String>, onForget: (String) -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    val shown = selected?.takeIf { it in labels } ?: labels.firstOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        if (shown == null) Copy(stringResource(R.string.transfer876_no_computers), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
        else {
            LookDropdown872(theme, shown, labels.map { LookOption872(it, it) }, shown, labels) { selected = it }
            Action(stringResource(R.string.transfer_forget), theme, compact = true) { onForget(shown) }
        }
    }
}
