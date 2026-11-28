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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Same secondary-action width for the actual controls and Play's responsive breakpoint. */
@Composable
internal fun detailsActionWidth1198(): Dp = SECONDARY_WIDTH * LocalDensity.current.fontScale.coerceAtLeast(1f)

/** Existing reserved actions, allowing enlarged captions to wrap the secondary controls onto another row. */
@Composable
internal fun GameDetailsActions1198(theme: Theme, play: @Composable (Modifier) -> Unit,
    others: @Composable () -> Unit) {
    val secondaryWidth = detailsActionWidth1198()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val beside = maxWidth - secondaryWidth * 2 - ACTION_GAP * 2
        if (beside >= theme.metric(MetricRole.ACTION).dp * 2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ACTION_GAP),
                verticalAlignment = Alignment.CenterVertically) {
                play(Modifier.weight(1f))
                others()
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ACTION_GAP)) {
                play(Modifier.fillMaxWidth())
                FlowRow(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ACTION_GAP, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(ACTION_GAP)) { others() }
            }
        }
    }
}

private val SECONDARY_WIDTH = 78.dp
private val ACTION_GAP = 8.dp
