/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class NativePortsTab { MY_PORTS, DISCOVER_SITES, ADD_APPS }

/**
 * Native Ports & Recomps shelf opened from the Library sidebar (INV-613, INV-620).
 *
 * - Auto-detects known native Android ports, decompilations, and static recompilations.
 * - Lets users pin any installed Android port in 1 tap (so brand-new ports work immediately).
 * - Opens vetted discovery sites on the bottom companion screen on dual-screen handhelds (Thor)
 *   while launching playable ports on the top main game screen.
 */
@Composable
internal fun NativePortsPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val store = remember(context) { NativePortsStore(context) }
    var tab by remember { mutableStateOf(NativePortsTab.MY_PORTS) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var installedPorts by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var pinCandidates by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var status by remember { mutableStateOf("") }
    val hasBottomScreen = remember(refreshTick) { NativePortsCatalog.hasCompanionScreen(context) }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(refreshTick) {
        installedPorts = withContext(Dispatchers.IO) { NativePortsCatalog.listInstalledPorts(context, store) }
    }
    LaunchedEffect(tab, refreshTick) {
        if (tab == NativePortsTab.ADD_APPS) {
            pinCandidates = withContext(Dispatchers.IO) { NativePortsCatalog.listPinCandidates(context, store) }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 860.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
                NativePortsHeader(
                    theme = theme,
                    portCount = installedPorts?.size ?: 0,
                    tab = tab,
                    onTab = {
                        tab = it
                        status = ""
                    },
                    onClose = onClose,
                )
                val caption = status.ifEmpty {
                    when (tab) {
                        NativePortsTab.MY_PORTS ->
                            "Installed native Android ports. Some ports require your own game files inside the port app before first play."
                        NativePortsTab.DISCOVER_SITES ->
                            if (hasBottomScreen) {
                                "Opens on your bottom screen so GoldenAge stays ready on top. Install an APK, then return here or tap + Add App."
                            } else {
                                "Opens in your browser. Download & install a port APK, then return here — or tap + Add App to pin it."
                            }
                        NativePortsTab.ADD_APPS ->
                            "Pin any installed native port or recompilation so it launches right from Native Ports."
                    }
                }
                Copy(
                    caption, theme, MetricRole.CAPTION,
                    if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED, scale = 0.84f,
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 330.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (tab) {
                        NativePortsTab.MY_PORTS -> MyNativePortsBody(
                            theme = theme,
                            ports = installedPorts,
                            hasBottomScreen = hasBottomScreen,
                            onPlay = { port ->
                                if (NativePortsCatalog.launchNativePort(context, port)) {
                                    onClose()
                                } else {
                                    status = "Could not launch ${port.label}."
                                }
                            },
                            onRemove = { port ->
                                store.unpinOrHide(port.packageName, port.autoDetected)
                                status = "Removed ${port.label} from Native Ports (app remains installed)."
                                refreshTick++
                            },
                            onOpenSite = { site ->
                                val ok = NativePortsCatalog.openDiscoverySite(context, site)
                                status = if (ok) {
                                    if (hasBottomScreen) "Opened ${site.name} on your bottom screen."
                                    else "Opened ${site.name} in your browser."
                                } else {
                                    "Could not open ${site.name}."
                                }
                            },
                        )
                        NativePortsTab.DISCOVER_SITES -> {
                            NativePortsCatalog.DISCOVERY_SITES.forEach { site ->
                                NativePortSiteRow(theme, site, hasBottomScreen) {
                                    val ok = NativePortsCatalog.openDiscoverySite(context, site)
                                    status = if (ok) {
                                        if (hasBottomScreen) "Opened ${site.name} on your bottom screen."
                                        else "Opened ${site.name} in your browser."
                                    } else {
                                        "Could not open ${site.name}."
                                    }
                                }
                            }
                        }
                        NativePortsTab.ADD_APPS -> PinAppsBody(
                            theme = theme,
                            candidates = pinCandidates,
                            onTogglePin = { app ->
                                val currentlyIncluded = app.pinnedByUser || (app.autoDetected && app.packageName !in store.hiddenPackages())
                                if (currentlyIncluded) {
                                    store.unpinOrHide(app.packageName, app.autoDetected)
                                    status = "Removed ${app.label} from Native Ports."
                                } else {
                                    store.pin(app.packageName)
                                    status = "Pinned ${app.label} to Native Ports!"
                                }
                                refreshTick++
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NativePortsHeader(
    theme: Theme,
    portCount: Int,
    tab: NativePortsTab,
    onTab: (NativePortsTab) -> Unit,
    onClose: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy(stringResource(R.string.native_ports_title), theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
            ManualGlassBadge(theme, "$portCount INSTALLED", accent = portCount > 0)
            Spacer(Modifier.weight(1f))
            Action(stringResource(R.string.view_close), theme, compact = true, action = onClose)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Action(
                "My Ports ($portCount)", theme,
                primary = tab == NativePortsTab.MY_PORTS, compact = true,
                action = { onTab(NativePortsTab.MY_PORTS) },
            )
            Action(
                "Get Native Ports", theme,
                primary = tab == NativePortsTab.DISCOVER_SITES, compact = true,
                action = { onTab(NativePortsTab.DISCOVER_SITES) },
            )
            Action(
                "+ Add Installed App", theme,
                primary = tab == NativePortsTab.ADD_APPS, compact = true,
                action = { onTab(NativePortsTab.ADD_APPS) },
            )
        }
    }
}

@Composable
private fun MyNativePortsBody(
    theme: Theme,
    ports: List<InstalledNativePort>?,
    hasBottomScreen: Boolean,
    onPlay: (InstalledNativePort) -> Unit,
    onRemove: (InstalledNativePort) -> Unit,
    onOpenSite: (NativePortDiscoverySite) -> Unit,
) {
    when {
        ports == null -> Copy("Scanning installed native ports...", theme, MetricRole.CAPTION, ColorRole.MUTED)
        ports.isEmpty() -> {
            Copy(
                "No native Android ports detected yet. Browse a site below to download one, or tap + Add Installed App if you already installed one.",
                theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.88f,
            )
            NativePortsCatalog.DISCOVERY_SITES.forEach { site ->
                NativePortSiteRow(theme, site, hasBottomScreen) { onOpenSite(site) }
            }
        }
        else -> ports.forEach { port ->
            InstalledNativePortRow(theme, port, onPlay = { onPlay(port) }, onRemove = { onRemove(port) })
        }
    }
}

@Composable
private fun PinAppsBody(
    theme: Theme,
    candidates: List<InstalledNativePort>?,
    onTogglePin: (InstalledNativePort) -> Unit,
) {
    when {
        candidates == null -> Copy("Reading installed apps...", theme, MetricRole.CAPTION, ColorRole.MUTED)
        candidates.isEmpty() -> Copy("No user-installed apps available to pin.", theme, MetricRole.CAPTION, ColorRole.MUTED)
        else -> candidates.forEach { app ->
            val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
            val included = app.pinnedByUser || app.autoDetected
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
                    .border(
                        1.dp,
                        theme.ink(if (included) ColorRole.FOCUS else ColorRole.MUTED).copy(alpha = if (included) 0.45f else 0.25f),
                        shape,
                    )
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NativePortIcon(app.packageName)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Copy(app.label, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.94f, maxLines = 1)
                    Copy(app.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.76f, maxLines = 1)
                }
                Action(
                    if (included) "✓ Added" else "+ Add",
                    theme, primary = !included, compact = true,
                    action = { onTogglePin(app) },
                )
            }
        }
    }
}

@Composable
private fun InstalledNativePortRow(
    theme: Theme,
    port: InstalledNativePort,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.86f), shape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.42f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NativePortIcon(port.packageName)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Copy(port.label, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.96f, maxLines = 1)
            Copy(
                if (port.pinnedByUser) "Pinned native port" else "Detected native port",
                theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f, maxLines = 1,
            )
        }
        Action("Play", theme, primary = true, compact = true, action = onPlay)
        Action("Remove", theme, compact = true, action = onRemove)
    }
}

@Composable
private fun NativePortSiteRow(
    theme: Theme,
    site: NativePortDiscoverySite,
    hasBottomScreen: Boolean,
    onOpen: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.28f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Copy(site.name, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.94f, maxLines = 1)
                ManualGlassBadge(theme, site.badge, accent = site.standalonePlayReady)
            }
            Copy(site.summary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f, maxLines = 2)
        }
        Action(
            if (hasBottomScreen) "Open Bottom" else "Open Site",
            theme, primary = true, compact = true, action = onOpen,
        )
    }
}

@Composable
private fun NativePortIcon(packageName: String) {
    val context = LocalContext.current.applicationContext
    val sizePx = with(LocalDensity.current) { 36.dp.roundToPx() }
    val bmp by produceState<Bitmap?>(null, packageName, sizePx) {
        value = withContext(Dispatchers.IO) { NativePortsCatalog.loadAppIconBitmap(context, packageName, sizePx) }
    }
    bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(36.dp)) }
}
