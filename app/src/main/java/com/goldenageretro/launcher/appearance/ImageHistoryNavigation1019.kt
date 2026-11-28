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
internal fun ImageHistoryNavigation1019(theme: Theme, status: ImageStatus1013, control: ImageControl1014) {
    val details = status.snapshot.archiveDetails ?: return
    if (details.pages <= 1) return
    Copy(stringResource(R.string.image1019_page, details.page + 1, details.pages), theme,
        MetricRole.CAPTION, ColorRole.MUTED)
    Copy(stringResource(R.string.image1019_refresh), theme, MetricRole.CAPTION, ColorRole.MUTED)
    AppearanceButtons872(theme) {
        for ((operation, label) in listOf(ImageOperation1013.PreviousHistory to R.string.image1019_previous,
            ImageOperation1013.NextHistory to R.string.image1019_next)) {
            if (status.snapshot.permits(operation)) ImageAction1014(theme, status, label) {
                control.operate(status, operation)
            }
        }
    }
}
