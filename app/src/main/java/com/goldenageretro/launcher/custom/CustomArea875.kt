/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.custom

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.storage.StorageColumns873
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal enum class CustomArea875(@StringRes val label: Int) {
    Source(R.string.connected875_source), Definition(R.string.connected875_definition),
    Key(R.string.connected875_key),
}

/** Pure presentation: the page owns all drafts, validation results and accepted operations. */
@Composable
internal fun CustomProviderLayout875(theme: Theme, area: CustomArea875, onArea: (CustomArea875) -> Unit,
    information: @Composable () -> Unit, controls: @Composable () -> Unit) {
    StorageColumns873(theme, information = {
        Copy(stringResource(R.string.custom_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
        LookDropdown872(theme, stringResource(area.label),
            CustomArea875.entries.map { LookOption872(it.name, stringResource(it.label)) }, area.name, area) {
            onArea(CustomArea875.valueOf(it))
        }
        information()
        Copy(stringResource(R.string.custom_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }, controls = controls)
}
