/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.ProfileVariant
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** The actual matched-profile picker, with its I/O lane supplied for deterministic consumer tests. */
@Composable
internal fun DeviceVariantChoices(theme: Theme, profileId: String, variants: List<ProfileVariant>,
    store: DeviceVariantChoice, io: CoroutineDispatcher = Dispatchers.IO) {
    val selection = remember(store, profileId, io) { store.selection(profileId, io) }
    val state by selection.state.collectAsState()
    LaunchedEffect(selection) { selection.load() }
    if (variants.isNotEmpty()) {
        val current = variants.firstOrNull { it.id == state.value }
        Copy(current?.let { stringResource(R.string.device502_variant_is, it.label) }
            ?: stringResource(R.string.device502_variant_ask), theme, MetricRole.CAPTION, ColorRole.TEXT)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            variants.forEach { variant ->
                Action(variant.label, theme) {
                    selection.choose(variant.id)
                }
            }
        }
        if (state.pending) Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
            Copy(stringResource(R.string.device787_saving), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        if (state.failed) Copy(stringResource(R.string.device502_not_saved), theme,
            MetricRole.CAPTION, ColorRole.ACCENT)
    }
}
