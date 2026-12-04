/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One explicit native-library import for this platform, not one setup operation per ROM. */
@Composable
internal fun PandaLibraryRow(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val installed by produceState(false, revision) {
        value = withContext(Dispatchers.IO) { PandaLibrary.installation(context) != null }
    }
    if (!installed) return
    fun work(operation: () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                message = withContext(Dispatchers.IO) { operation() }
                revision++
            } finally { busy = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work {
            PandaLibrary.import(context, uri)?.let {
                context.resources.getQuantityString(R.plurals.panda_library_saved, it, it)
            }
                ?: context.getString(R.string.panda_library_failed)
        }
    }
    Copy(stringResource(R.string.panda_library_title), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
    Copy(stringResource(R.string.panda_library_help), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (busy) Copy(stringResource(R.string.panda_library_busy), theme, MetricRole.CAPTION) else {
        Action(stringResource(R.string.panda_library_import), theme, compact = true) { importer.launch(arrayOf("*/*")) }
        Action(stringResource(R.string.panda_library_forget), theme, compact = true) {
            work {
                context.getString(if (PandaLibrary.forget(context)) R.string.panda_library_forgotten
                    else R.string.panda_library_forget_failed)
            }
        }
    }
    message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}
