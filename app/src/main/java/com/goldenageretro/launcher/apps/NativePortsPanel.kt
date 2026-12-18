/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InlineShelfError
import com.goldenageretro.launcher.InlineShelfResult
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.NARROW_CARD
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.libraryListCardColumns
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/** Standalone discovery modal entrypoint kept for shell-level routing. */
@Composable
internal fun NativePortsPanel(theme: Theme, onClose: () -> Unit) {
    GetNativePortsDialog(theme = theme, onDismiss = onClose)
}

/**
 * Inline right-side card shelf rendered inside [com.goldenageretro.launcher.LibraryBrowser] when the
 * user selects Native Ports in the left sidebar — matching the exact card layout, glass surface,
 * and controller rhythm of Android and console platforms.
 */
@Composable
internal fun NativePortsInlinePane(
    theme: Theme,
    narrow: Boolean,
    gap: Dp,
    results: InlineShelfResult<InstalledNativePort>,
    railCollapsed: Boolean = false,
    onReload: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { NativePortsStore(context) }
    val filteredPorts = results.items
    var status by remember { mutableStateOf("") }
    var showGetPorts by rememberSaveable { mutableStateOf(false) }
    var showAddApps by rememberSaveable { mutableStateOf(false) }
    var managingPkg by rememberSaveable { mutableStateOf<String?>(null) }
    val managingPort = remember(managingPkg, filteredPorts) {
        managingPkg?.let { pkg -> filteredPorts?.firstOrNull { it.packageName == pkg } }
    }

    LaunchedEffect(results) {
        if (filteredPorts != null && managingPort == null) managingPkg = null
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        NativePortsShelfBar(
            theme = theme,
            count = results.total,
            status = status,
            onGetPorts = { status = ""; showGetPorts = true },
            onAddApps = { status = ""; showAddApps = true },
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val cardHeight = if (narrow) NARROW_CARD else maxHeight
            val cols = libraryListCardColumns(narrow, maxWidth.value, railCollapsed)
            when {
                results.failed -> InlineShelfError(theme, onReload)
                filteredPorts == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Copy(
                            stringResource(R.string.native_ports_scanning),
                            theme, MetricRole.CAPTION, ColorRole.MUTED,
                        )
                    }
                }
                results.total == 0 -> {
                    NativePortsEmptyCard(
                        theme = theme,
                        compact = maxHeight < 185.dp,
                        onGetPorts = { showGetPorts = true },
                        onAddApps = { showAddApps = true },
                    )
                }
                filteredPorts.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Copy(
                            stringResource(R.string.inline_shelf_no_results, results.query),
                            theme, MetricRole.CAPTION, ColorRole.MUTED,
                        )
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        itemsIndexed(filteredPorts, key = { _, p -> p.packageName }) { index, port ->
                            val subtitle = buildString {
                                append(if (port.autoDetected) "Native Port" else "Pinned Port")
                                port.versionName?.let { append(" · v").append(it.removePrefix("v")) }
                            }
                            InlineAppShelfCard(
                                theme = theme,
                                title = port.label,
                                subtitle = subtitle,
                                badge = if (port.autoDetected) "NATIVE PORT" else "PINNED",
                                badgeAccent = false,
                                iconPackage = port.packageName,
                                ordinal = index.toLong() + 1L,
                                modifier = Modifier.height(cardHeight),
                                onPlay = {
                                    if (!NativePortsCatalog.launchNativePort(context, port)) {
                                        status = "Could not launch ${port.label}."
                                    }
                                },
                                onManage = { managingPkg = port.packageName },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showGetPorts) {
        GetNativePortsDialog(theme = theme, onDismiss = { showGetPorts = false; onReload() })
    }
    if (showAddApps) {
        AddNativePortAppsDialog(
            theme = theme,
            store = store,
            onChanged = { msg -> status = msg; onReload() },
            onDismiss = { showAddApps = false; onReload() },
        )
    }
    managingPort?.let { port ->
        ManageNativePortDialog(
            theme = theme,
            port = port,
            onPlay = {
                managingPkg = null
                if (!NativePortsCatalog.launchNativePort(context, port)) {
                    status = "Could not launch ${port.label}."
                }
            },
            onAppInfo = {
                managingPkg = null
                val ok = NativePortsCatalog.openAppInfo(context, port.packageName)
                status = if (ok) "Opened App Info for ${port.label}." else "Could not open App Info."
            },
            onRemove = {
                managingPkg = null
                status = context.getString(R.string.action_removing)
                scope.launch {
                    val removed = LibraryAppChoice.REMOVE.save(context, port.packageName)
                    status = context.getString(
                        if (removed) R.string.apps_removed_from_library else R.string.apps_library_not_saved,
                    )
                    onReload()
                }
            },
            onUninstall = {
                managingPkg = null
                val ok = NativePortsCatalog.uninstallNativePort(context, port.packageName)
                status = if (ok) "Confirm uninstall for ${port.label} in Android."
                else "Android did not offer an uninstall prompt for ${port.label}."
            },
            onDismiss = { managingPkg = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativePortsShelfBar(
    theme: Theme,
    count: Int?,
    status: String,
    onGetPorts: () -> Unit,
    onAddApps: () -> Unit,
) {
    FlowRow(
        Modifier
            .fillMaxWidth()
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(
                    stringResource(R.string.native_ports_title),
                    theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1,
                )
                if (count != null) {
                    ManualGlassBadge(theme, "$count INSTALLED", accent = count > 0)
                }
            }
            if (status.isNotEmpty()) {
                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.80f, maxLines = 1)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(stringResource(R.string.action_get_native_ports), theme, primary = true, compact = true, action = onGetPorts)
            Action(stringResource(R.string.action_add_app), theme, compact = true, action = onAddApps)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativePortsEmptyCard(
    theme: Theme,
    compact: Boolean,
    onGetPorts: () -> Unit,
    onAddApps: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(if (compact) 8.dp else 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Copy(
                stringResource(R.string.native_ports_empty_title),
                theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, centred = true,
            )
            Copy(
                stringResource(R.string.native_ports_empty_body),
                theme, MetricRole.CAPTION, ColorRole.MUTED, centred = true, maxLines = 2,
            )
            if (!compact) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Action(stringResource(R.string.action_get_native_ports), theme, primary = true, compact = true, action = onGetPorts)
                Action(stringResource(R.string.action_add_app), theme, compact = true, action = onAddApps)
            }
        }
    }
}
