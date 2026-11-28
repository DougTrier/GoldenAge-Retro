/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun ImageFullHistory1022(theme: Theme, status: ImageStatus1013, control: ImageControl1014) {
    val archives = status.snapshot.archives ?: return
    val window = archives.window
    if (!archives.truncated && window == null) return
    if (window != null) {
        Copy(stringResource(R.string.image1022_batch), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (window.failed) Copy(stringResource(R.string.image1022_failed), theme, MetricRole.CAPTION)
    }
    val start = if (window == null) R.string.image1022_browse else R.string.image1022_start
    AppearanceButtons872(theme) {
        for ((operation, label) in listOf(
            ImageOperation1013.BrowseHistory to start,
            ImageOperation1013.EarlierHistory to R.string.image1022_earlier,
            ImageOperation1013.LaterHistory to R.string.image1022_later)) {
            if (status.snapshot.permits(operation)) ImageAction1014(theme, status, label) {
                control.operate(status, operation)
            }
        }
    }
}
