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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The Library while a start sheds the library (level 2 or 3 of the ladder, IMPLEMENTATION-BASELINE-56): says plainly why,
 * that nothing was removed and when it comes back. Apps, Manual and Settings stay one press away in the header.
 */
@Composable
internal fun PausedLibrary(theme: Theme) {
    Column(Modifier.fillMaxWidth().background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Copy(stringResource(R.string.paused_title), theme, color = ColorRole.ACCENT, weight = 600)
        Copy(stringResource(R.string.paused_body), theme)
        Copy(stringResource(R.string.paused_next), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}
