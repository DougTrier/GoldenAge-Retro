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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A platform menu's own apps and cores for [system] (IMP-32.10, baseline 1090): added, removed, shared and imported.
 * Every read and write of the list, the shared file and an imported file runs off the main thread (INV-856; the
 * pre-release sweep before Codex release re-audit 13), and each result is said as it really was. A saved list that
 * cannot all be read is said, changes are refused over it, and the person may keep only what can be read (13-04).
 */
@Composable
internal fun CustomRoutesRow(theme: Theme, system: String) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var said by remember { mutableStateOf<Int?>(null) }
    var choosingApp by remember { mutableStateOf(false) }
    var core by remember { mutableStateOf("") }
    var confirmingKeep by remember { mutableStateOf(false) }
    // This system's additions that can be read, and whether the saved list could all be read.
    val listed by produceState(emptyList<CustomRoutes.Entry>() to true, revision, system) {
        value = withContext(Dispatchers.IO) {
            CustomRoutes.entries(context).filter { it.system == system } to CustomRoutes.inventoryReadable(context)
        }
    }
    val (mine, readable) = listed
    /** On the IO thread: [otherwise], or that nothing was changed because the saved list cannot all be read. */
    fun refused(otherwise: Int) =
        if (CustomRoutes.inventoryReadable(context)) otherwise else R.string.custom1090_unreadable_refused
    /** Runs [work] off the main thread, then says its result and reads the list again. */
    fun change(work: () -> Int) {
        scope.launch {
            said = withContext(Dispatchers.IO) { work() }
            revision++
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) change {
            val imported = CustomRoutes.import(context, uri) != null
            if (imported) R.string.custom1090_imported else refused(R.string.custom1090_import_refused)
        }
    }
    if (system == "nintendo-3ds") PandaLibraryRow(theme)
    if (system == "j2me") ConvertedJavaGamesRow(theme)
    Copy(stringResource(R.string.custom1090_row), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
    Copy(stringResource(R.string.custom1090_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (!readable) {
        Copy(stringResource(R.string.custom1090_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        if (!confirmingKeep) {
            Action(stringResource(R.string.custom1090_keep_readable), theme, compact = true) { confirmingKeep = true }
        } else {
            // It removes what cannot be read for every platform, so it is asked once more.
            Copy(stringResource(R.string.custom1090_keep_confirm), theme, MetricRole.CAPTION)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(stringResource(R.string.custom1090_keep_yes), theme, compact = true) {
                    confirmingKeep = false
                    change {
                        if (CustomRoutes.keepReadable(context)) R.string.custom1090_kept_readable
                        else R.string.custom1090_keep_failed
                    }
                }
                Action(stringResource(R.string.custom1090_keep_no), theme, compact = true) { confirmingKeep = false }
            }
        }
    }
    for (entry in mine) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(entry.core?.let { stringResource(R.string.custom1090_core_named, it) } ?: entry.app.orEmpty(), theme, MetricRole.CAPTION)
        Action(stringResource(R.string.custom1090_remove), theme, compact = true) {
            change {
                val removed = CustomRoutes.remove(context, entry)
                if (removed) R.string.custom1090_removed else refused(R.string.custom1090_not_removed)
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Action(stringResource(R.string.custom1090_add_app), theme, compact = true) { choosingApp = true }
        if (mine.isNotEmpty()) Action(stringResource(R.string.custom1090_share), theme, compact = true) {
            change {
                val shared = CustomRoutes.export(context, system) != null
                if (shared) R.string.custom1090_shared else R.string.custom1090_not_shared
            }
        }
        Action(stringResource(R.string.custom1090_import), theme, compact = true) { importer.launch(arrayOf("application/json", "*/*")) }
    }
    SignInField(theme, stringResource(R.string.custom1090_core_field), core, secret = false) { core = it }
    Action(stringResource(R.string.custom1090_add_core), theme, compact = true) {
        val typed = core.trim()
        scope.launch {
            val (added, note) = withContext(Dispatchers.IO) {
                val kept = CustomRoutes.add(context, CustomRoutes.Entry(system, core = typed))
                kept to (if (kept) R.string.custom1090_core_added else refused(R.string.custom1090_core_refused))
            }
            // The field is cleared only while it still holds what was added.
            if (added && core.trim() == typed) core = ""
            said = note
            revision++
        }
    }
    said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    if (choosingApp) FileAppChooser(theme, onPick = { pkg, activity ->
        choosingApp = false
        change {
            if (CustomRoutes.add(context, CustomRoutes.Entry(system, pkg, activity))) R.string.custom1090_app_added
            else refused(R.string.custom1090_not_added)
        }
    }) { choosingApp = false }
}

/** The installed apps that say they open files; the person picks one. */
@Composable
private fun FileAppChooser(theme: Theme, onPick: (String, String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val apps by produceState<List<Triple<String, String, String>>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { CustomRoutes.fileApps(context) }.getOrDefault(emptyList()) }
    }
    Dialog(onDismissRequest = onClose) {
        BindSettingsDeckDialog()
        Panel(theme) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Copy(stringResource(R.string.custom1090_choose_app), theme, MetricRole.HEAD, ColorRole.ACCENT)
                val shown = apps
                when {
                    shown == null -> Copy(stringResource(R.string.custom1090_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    shown.isEmpty() -> Copy(stringResource(R.string.custom1090_no_apps), theme, MetricRole.CAPTION)
                    else -> shown.forEach { (pkg, activity, label) ->
                        Action(label, theme, Modifier.fillMaxWidth(), compact = true) { onPick(pkg, activity) }
                    }
                }
                Action(stringResource(R.string.custom1090_close), theme, compact = true) { onClose() }
            }
        }
    }
}
