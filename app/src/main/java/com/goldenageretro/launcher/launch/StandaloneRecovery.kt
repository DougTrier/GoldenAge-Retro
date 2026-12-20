/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.OwnedRow
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.setup.FirstRunAutoSetup
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Recovery stays inside Play with, on the same physical screen. Adding a file handler never chooses it as a default
 * or launches anything. A fresh read is required afterwards; its normal format, installation and consent checks apply.
 */
@Composable
internal fun StandaloneRecovery(theme: Theme, system: String, rendered: Any, refresh: (Any) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var picking by remember(system, rendered) { mutableStateOf(false) }
    var saving by remember(system, rendered) { mutableStateOf(false) }
    var said by remember(system, rendered) { mutableStateOf<Int?>(null) }
    var readFailed by remember(system, rendered) { mutableStateOf(false) }
    ObservePackageChanges { refresh(rendered) }
    val editions by produceState<InstalledEditionNotes.Read>(InstalledEditionNotes.Read.Loading, system, rendered) {
        value = withContext(Dispatchers.IO) { InstalledEditionNotes.read(context, system) }
    }
    when (val shown = editions) {
        is InstalledEditionNotes.Read.Ready -> shown.editions.forEach { edition ->
            val name = listOf(edition.label, edition.version).filter { it.isNotBlank() }.joinToString(" · ")
            Copy(stringResource(R.string.emulator_setup_installed_unavailable, name),
                theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        InstalledEditionNotes.Read.Unavailable -> Copy(stringResource(R.string.emulator_setup_version_unreadable),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
        InstalledEditionNotes.Read.Loading -> Unit
    }
    Copy(stringResource(R.string.emulator_setup_optional), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (!picking) {
        OwnedAction(stringResource(R.string.emulator_setup_get_emulators), theme, rendered, primary = true,
            compact = true) {
            FirstRunAutoSetup.openEmulatorCatalogForPlatforms(setOf(system))
        }
        OwnedAction(stringResource(R.string.emulator_setup_add), theme, rendered, compact = true) {
            readFailed = false
            picking = true
        }
        OwnedAction(stringResource(R.string.emulator_setup_refresh), theme, rendered, compact = true) { refresh(it) }
        EmulatorInstallHelp.forPlatform(system)?.let { help ->
            OwnedAction(stringResource(help.label), theme, rendered, compact = true) {
                if (!help.open(context)) said = R.string.play_with_unavailable
            }
        }
    } else {
        Copy(stringResource(R.string.emulator_setup_file_apps), theme, MetricRole.CAPTION)
        val apps by produceState<List<Triple<String, String, String>>?>(null, system) {
            val result = withContext(Dispatchers.IO) {
                // A generic content intent must never replace a known special protocol or bypass a format refusal.
                val known = EmulatorRoutes.ALL.map { it.packageName }.toSet()
                try {
                    Result.success(CustomRoutes.fileApps(context).filterNot { it.first in known })
                } catch (unreadable: RuntimeException) {
                    Result.failure(unreadable)
                }
            }
            readFailed = result.isFailure
            value = result.getOrNull()
        }
        val shown = apps
        when {
            readFailed -> Copy(stringResource(R.string.play_with_unavailable), theme, MetricRole.CAPTION)
            shown == null -> Copy(stringResource(R.string.play_with_loading), theme, MetricRole.CAPTION)
            shown.isEmpty() -> Copy(stringResource(R.string.emulator_setup_no_file_apps), theme, MetricRole.CAPTION)
            else -> shown.forEach { (pkg, activity, label) ->
                OwnedRow(theme, rendered, onPress = if (saving) null else ({
                    saving = true
                    scope.launch {
                        val kept = withContext(Dispatchers.IO) {
                            val entry = CustomRoutes.Entry(system, pkg, activity)
                            val route = entry.route
                            route != null && EmulatorAvailability(context).entryPoint(route) &&
                                CustomRoutes.add(context, entry)
                        }
                        saving = false
                        picking = false
                        said = if (kept) R.string.emulator_setup_added else R.string.custom1090_not_added
                    }
                })) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { Copy(label, theme, maxLines = 3) }
                }
            }
        }
        if (!saving) OwnedAction(stringResource(R.string.emulator_setup_back), theme, rendered,
            compact = true) { picking = false }
    }
    said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}
