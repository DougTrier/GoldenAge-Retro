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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.goldenageretro.launcher.BindSettingsDeckDialog
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One folder per native edition; the platform menu stays compact while a scrollable sheet explains setup. */
@Composable
internal fun ConvertedJavaGamesRow(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val installed by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            ConvertedJavaGames.PACKAGES.filter { ConvertedJavaGames.installation(context, it) != null }
        }
    }
    var open by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun change(work: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { message = withContext(Dispatchers.IO) { work() } } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val pkg = pending
        pending = null
        if (tree != null && pkg != null) change {
            ConvertedJavaGames.link(context, pkg, tree)?.let {
                context.resources.getQuantityString(R.plurals.converted_java_linked, it, it)
            } ?: context.getString(R.string.converted_java_failed)
        }
    }
    if (installed.isEmpty()) return
    Action(stringResource(R.string.converted_java_title), theme, compact = true) { open = true }
    if (open) Dialog(onDismissRequest = { open = false }) {
        BindSettingsDeckDialog()
        Panel(theme) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.converted_java_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(R.string.converted_java_help), theme, MetricRole.CAPTION)
                if (busy || pending != null) Copy(stringResource(R.string.converted_java_working), theme,
                    MetricRole.CAPTION, ColorRole.MUTED) else {
                    for (pkg in installed) {
                        val name = if (pkg == "ru.playsoftware.j2meloader") "J2ME Loader" else "JL-Mod"
                        Action(stringResource(R.string.converted_java_choose, name), theme, compact = true) {
                            pending = pkg
                            picker.launch(null)
                        }
                        Action(stringResource(R.string.converted_java_forget, name), theme, compact = true) {
                            change {
                                context.getString(if (ConvertedJavaGames.forget(context, pkg))
                                    R.string.converted_java_forgotten else R.string.converted_java_forget_failed)
                            }
                        }
                    }
                }
                message?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
                Action(stringResource(R.string.custom1090_close), theme, compact = true) { open = false }
            }
        }
    }
}
