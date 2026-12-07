/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.Theme

/** Finite Settings content: only plain panels borrow a scroll owner; complete pages keep their own. */
@Composable
internal fun ManualSettingsViewport(theme: Theme, section: String, onBack: () -> Unit,
    glassFrame: Boolean = false, content: @Composable () -> Unit) {
    val inner: @Composable () -> Unit = {
        Column(Modifier.fillMaxSize()) {
            if (section.isNotEmpty()) {
                val pad = if (glassFrame) Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp) else Modifier
                Box(pad) {
                    Action(stringResource(R.string.workspace_settings_back), theme, compact = true, action = onBack)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(section) {
                    if (section.isEmpty() || section == "arrange") {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().fadeWhenMoreBelow(scroll).verticalScroll(scroll)) { content() }
                    } else Box(Modifier.fillMaxSize()) { content() }
                }
            }
        }
    }
    if (glassFrame) ManualGlassCard(theme, Modifier.fillMaxSize()) { inner() }
    else inner()
}
