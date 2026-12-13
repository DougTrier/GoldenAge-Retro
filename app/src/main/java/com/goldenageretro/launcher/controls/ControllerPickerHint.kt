/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.launcher.launch.RetroArchCoreAccess
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Prepare only a location hint while the controls are visible. The tap itself still opens the picker
 * synchronously, even if the lookup is slow or unavailable. No lookup can launch a picker on completion.
 */
@Composable
internal fun rememberControllerPickerHint(
    spec: EmulatorMappingSpec?,
    refresh: Any? = null,
): RetroArchCoreAccessRequest? {
    val context = LocalContext.current.applicationContext
    var hint by remember(context, spec, refresh) { mutableStateOf<RetroArchCoreAccessRequest?>(null) }
    LaunchedEffect(context, spec, refresh) {
        if (spec != null) hint = prepareControllerPickerHint(context, spec)
    }
    return hint
}

internal suspend fun prepareControllerPickerHint(
    context: Context,
    spec: EmulatorMappingSpec,
): RetroArchCoreAccessRequest? {
    if (!ControllerDestinations.retroArch(spec)) return null
    // prepare() checks current-user package, signer and provider metadata on Dispatchers.IO.
    return withTimeoutOrNull(1_500L) { RetroArchCoreAccess(context).prepare(spec.packageName) }
}
