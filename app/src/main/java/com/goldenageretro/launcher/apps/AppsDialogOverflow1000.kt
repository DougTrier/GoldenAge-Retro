/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Keep Close pinned; overflowing actions share the body's scroll without losing their live write state. */
@Composable
internal fun ColumnScope.AppsDialogOverflow1000(theme: Theme,
    content: @Composable ColumnScope.() -> Unit, actions: @Composable FlowRowScope.() -> Unit) {
    val currentBody by rememberUpdatedState(content)
    val currentActions by rememberUpdatedState(actions)
    val body = remember { movableContentOf<ColumnScope> { currentBody(it) } }
    val buttons = remember { movableContentOf<FlowRowScope> { currentActions(it) } }
    val bodyScroll = rememberScrollState()
    val actionScroll = rememberScrollState()
    val combinedScroll = rememberScrollState()
    var actionHeight by remember { mutableIntStateOf(0) }
    val gap = theme.metric(MetricRole.GAP).dp / 2
    val naturalHeight = with(LocalDensity.current) { actionHeight.toDp() }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val overflow = naturalHeight + theme.metric(MetricRole.ACTION).dp + gap > maxHeight
        Column(Modifier.fillMaxSize().then(if (overflow) Modifier.verticalScroll(combinedScroll) else Modifier),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            Column(if (overflow) Modifier.fillMaxWidth() else
                Modifier.weight(1f).fillMaxWidth().verticalScroll(bodyScroll),
                verticalArrangement = Arrangement.spacedBy(gap)) { body(this) }
            // A scroll viewport measures the row's natural height even before overflow is detected.
            Column(if (overflow) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().verticalScroll(actionScroll)) {
                FlowRow(Modifier.fillMaxWidth().onSizeChanged { actionHeight = it.height },
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap)) { buttons(this) }
            }
        }
    }
}
