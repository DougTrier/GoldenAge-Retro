/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.themedSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Same renderer roles with a proportional editor inset; global Panel and minimum control sizes stay unchanged. */
@Composable
internal fun AppearancePanel872(theme: Theme, content: @Composable ColumnScope.() -> Unit) {
    val inset = if (LocalAppearanceInputTight872.current) 0.dp
        else (theme.metric(MetricRole.PADDING) * INSET_SHARE).dp
    Column(Modifier.fillMaxWidth()
        .themedSurface(theme)
        .padding(inset),
        verticalArrangement = Arrangement.spacedBy(theme.tight()), content = content)
}

private const val INSET_SHARE = 2f / 3f

/** Page-local viewport adaptation; never changes theme values or the minimum action target. */
internal val LocalAppearanceInputTight872 = staticCompositionLocalOf { false }
