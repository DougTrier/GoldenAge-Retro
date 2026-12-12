/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.goldenageretro.launcher.setup.DetectedFolderCandidate
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import com.goldenageretro.launcher.update.EmulatorDownloadProgress
import com.goldenageretro.launcher.update.EmulatorInstallEvent
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class NativePortsTab { MY_PORTS, DISCOVER_SITES, ADD_APPS }

/**
 * Native Ports & Recomps shelf opened from the Library sidebar (INV-613, INV-620).
 *
 * - Auto-detects known native Android ports, decompilations, and static recompilations.
 * - Detects companion directory apps (such as Recompa) to open directly or install verified APKs.
 * - Provides 1-tap ROMs folder path copy for pasting into any port's first-launch file picker.
 * - Opens discovery sites/apps on the bottom screen on dual-screen handhelds (Thor) while
 *   launching playable ports on the top main game screen.
 */
@Composable
internal fun NativePortsPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val store = remember(context) { NativePortsStore(context) }
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    var tab by remember { mutableStateOf(NativePortsTab.MY_PORTS) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var busySiteId by remember { mutableStateOf<String?>(null) }
    var installedPorts by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var pinCandidates by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var romFolders by remember { mutableStateOf<List<DetectedFolderCandidate>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    val hasBottomScreen = remember(refreshTick) { NativePortsCatalog.hasCompanionScreen(context) }
    val installedCompanions = remember(refreshTick) {
        NativePortsCatalog.DISCOVERY_SITES.filter { NativePortsCatalog.isCompanionAppInstalled(context, it) }
            .map { it.id }.toSet()
    }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) refreshTick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(refreshTick) {
        installedPorts = withContext(Dispatchers.IO) { NativePortsCatalog.listInstalledPorts(context, store) }
        romFolders = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context).romCandidates }
    }
    LaunchedEffect(tab, refreshTick) {
        if (tab == NativePortsTab.ADD_APPS) {
            pinCandidates = withContext(Dispatchers.IO) { NativePortsCatalog.listPinCandidates(context, store) }
        }
    }
    LaunchedEffect(installEvent) {
        when (val ev = installEvent) {
            is EmulatorInstallEvent.Confirming -> {
                val prompt = ev.prompt ?: return@LaunchedEffect
                EmulatorPackageInstaller.promptShown(prompt)
                try {
                    if (activity != null) activity.startActivity(prompt)
                    else context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    status = "Unable to open Android's install prompt for ${ev.label}."
                }
            }
            is EmulatorInstallEvent.Installed -> {
                status = "Installed ${ev.label}!"
                busySiteId = null
                EmulatorPackageInstaller.clearEvent()
                refreshTick++
            }
            is EmulatorInstallEvent.Failed -> {
                status = ev.reason
                busySiteId = null
                EmulatorPackageInstaller.clearEvent()
            }
            null -> Unit
        }
    }

    fun handleOpenSite(site: NativePortDiscoverySite) {
        val ok = NativePortsCatalog.openDiscoverySite(context, site)
        status = if (ok) {
            if (hasBottomScreen) "Opened ${site.name} website on your bottom screen."
            else "Opened ${site.name} in your browser."
        } else {
            "Could not open ${site.name}."
        }
    }

    fun handleOpenCompanion(site: NativePortDiscoverySite) {
        val ok = NativePortsCatalog.openCompanionApp(context, site)
        status = if (ok) {
            if (hasBottomScreen) "Opened ${site.name} app on your bottom screen."
            else "Opened ${site.name} app."
        } else {
            "Could not open ${site.name} app."
        }
    }

    fun handleInstallCompanion(site: NativePortDiscoverySite) {
        busySiteId = site.id
        status = "Checking latest ${site.name} app release..."
        scope.launch {
            status = withContext(Dispatchers.IO) { NativePortsCatalog.downloadAndInstallCompanionApp(context, site) }
            busySiteId = null
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 860.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
                NativePortsHeader(theme, installedPorts?.size ?: 0, tab, { tab = it; status = "" }, onClose)
                val liveProgress = downloadProgress
                if (liveProgress != null) {
                    CompanionProgressBar(theme, liveProgress)
                } else {
                    Copy(
                        status.ifEmpty { defaultCaption(tab, hasBottomScreen) },
                        theme, MetricRole.CAPTION,
                        if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED, scale = 0.84f,
                    )
                }
                if (romFolders.isNotEmpty() && tab == NativePortsTab.DISCOVER_SITES) {
                    val uniqueDrives = buildList {
                        romFolders.firstOrNull { it.isPrimaryDrive }?.let(::add)
                        romFolders.firstOrNull { !it.isPrimaryDrive }?.let(::add)
                    }
                    CopyRomPathStrip(theme, uniqueDrives) { folder ->
                        val fullPath = if (folder.isPrimaryDrive) {
                            "/storage/emulated/0/${folder.relativePath}"
                        } else {
                            "/storage/${folder.volumeId}/${folder.relativePath}"
                        }
                        val ok = NativePortsCatalog.copyPathToClipboard(context, "Games folder", fullPath)
                        status = if (ok) {
                            "Copied $fullPath — paste it when a native port asks for your ROM."
                        } else {
                            "Could not copy folder path."
                        }
                    }
                }
                key(tab) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                    when (tab) {
                        NativePortsTab.MY_PORTS -> MyNativePortsBody(
                            theme = theme,
                            ports = installedPorts,
                            hasBottomScreen = hasBottomScreen,
                            installedCompanions = installedCompanions,
                            busySiteId = busySiteId,
                            onPlay = { port ->
                                if (NativePortsCatalog.launchNativePort(context, port)) onClose()
                                else status = "Could not launch ${port.label}."
                            },
                            onInfo = { port ->
                                val ok = NativePortsCatalog.openAppInfo(context, port.packageName)
                                status = if (ok) "Opened App Info for ${port.label}." else "Could not open App Info."
                            },
                            onRemove = { port ->
                                store.unpinOrHide(port.packageName, port.autoDetected)
                                scope.launch(Dispatchers.IO) {
                                    NativePortsCatalog.syncPortToUnifiedLibrary(context, port.packageName, include = false)
                                }
                                status = "Removed ${port.label} from Native Ports (app remains installed)."
                                refreshTick++
                            },
                            onOpenSite = ::handleOpenSite,
                            onOpenCompanion = ::handleOpenCompanion,
                            onInstallCompanion = ::handleInstallCompanion,
                        )
                        NativePortsTab.DISCOVER_SITES -> {
                            NativePortsCatalog.DISCOVERY_SITES.forEach { site ->
                                NativePortSiteRow(
                                    theme = theme,
                                    site = site,
                                    hasBottomScreen = hasBottomScreen,
                                    companionInstalled = site.id in installedCompanions,
                                    busy = busySiteId != null,
                                    busyHere = busySiteId == site.id,
                                    onOpenSite = { handleOpenSite(site) },
                                    onOpenCompanion = { handleOpenCompanion(site) },
                                    onInstallCompanion = { handleInstallCompanion(site) },
                                )
                            }
                        }
                        NativePortsTab.ADD_APPS -> PinAppsBody(theme, pinCandidates) { app ->
                            val included = app.pinnedByUser || (app.autoDetected && app.packageName !in store.hiddenPackages())
                            if (included) {
                                store.unpinOrHide(app.packageName, app.autoDetected)
                                scope.launch(Dispatchers.IO) {
                                    NativePortsCatalog.syncPortToUnifiedLibrary(context, app.packageName, include = false)
                                }
                                status = "Removed ${app.label} from Native Ports."
                            } else {
                                store.pin(app.packageName)
                                scope.launch(Dispatchers.IO) {
                                    NativePortsCatalog.syncPortToUnifiedLibrary(context, app.packageName, include = true)
                                }
                                status = "Added ${app.label} to Native Ports & Library cards!"
                            }
                            refreshTick++
                        }
                    }
                    }
                }
            }
        }
    }
}

private fun defaultCaption(tab: NativePortsTab, hasBottomScreen: Boolean): String = when (tab) {
    NativePortsTab.MY_PORTS ->
        "Installed native Android ports. Some ports require your own game files inside the port app before first play."
    NativePortsTab.DISCOVER_SITES ->
        if (hasBottomScreen) {
            "Opens on your bottom screen so GoldenAge stays ready on top. Copy your ROMs path below if a port asks for it."
        } else {
            "Download & install a port APK, then return here — or tap + Add Installed App to pin it."
        }
    NativePortsTab.ADD_APPS ->
        "Pin any installed native port or recompilation so it launches right from Native Ports."
}

@Composable
private fun CopyRomPathStrip(
    theme: Theme,
    romFolders: List<DetectedFolderCandidate>,
    onCopy: (DetectedFolderCandidate) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Copy("Copy ROMs path:", theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f)
        romFolders.forEach { folder ->
            val drive = if (folder.isPrimaryDrive) "Internal" else "SD"
            Action("$drive/${folder.relativePath}", theme, compact = true, action = { onCopy(folder) })
        }
    }
}

@Composable
private fun CompanionProgressBar(theme: Theme, progress: EmulatorDownloadProgress) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val trackShape = RoundedCornerShape(999.dp)
    val fraction = progress.fraction
    Column(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.90f), shape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Copy(progress.summaryText(), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, scale = 0.86f)
            Spacer(Modifier.weight(1f))
            val badge = fraction?.let { "${(it * 100f).toInt()}%" } ?: "WORKING"
            ManualGlassBadge(theme, badge, accent = true)
        }
        Box(
            Modifier.fillMaxWidth().height(7.dp).clip(trackShape)
                .background(theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)),
        ) {
            Box(
                Modifier.fillMaxWidth(fraction?.coerceIn(0.05f, 1f) ?: 0.35f).fillMaxHeight()
                    .clip(trackShape).background(theme.ink(ColorRole.ACCENT)),
            )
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
    installedCompanions: Set<String>,
    busySiteId: String?,
    onPlay: (InstalledNativePort) -> Unit,
    onInfo: (InstalledNativePort) -> Unit,
    onRemove: (InstalledNativePort) -> Unit,
    onOpenSite: (NativePortDiscoverySite) -> Unit,
    onOpenCompanion: (NativePortDiscoverySite) -> Unit,
    onInstallCompanion: (NativePortDiscoverySite) -> Unit,
) {
    when {
        ports == null -> Copy("Scanning installed native ports...", theme, MetricRole.CAPTION, ColorRole.MUTED)
        ports.isEmpty() -> {
            Copy(
                "No native Android ports detected yet. Open a source below, or tap + Add Installed App if you already installed one.",
                theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.86f,
            )
            NativePortsCatalog.DISCOVERY_SITES.forEach { site ->
                NativePortSiteRow(
                    theme = theme,
                    site = site,
                    hasBottomScreen = hasBottomScreen,
                    companionInstalled = site.id in installedCompanions,
                    busy = busySiteId != null,
                    busyHere = busySiteId == site.id,
                    onOpenSite = { onOpenSite(site) },
                    onOpenCompanion = { onOpenCompanion(site) },
                    onInstallCompanion = { onInstallCompanion(site) },
                )
            }
        }
        else -> {
            ports.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { port ->
                        InstalledNativePortCard(
                            theme = theme,
                            port = port,
                            modifier = Modifier.weight(1f),
                            onPlay = { onPlay(port) },
                            onInfo = { onInfo(port) },
                            onRemove = { onRemove(port) },
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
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
private fun InstalledNativePortCard(
    theme: Theme,
    port: InstalledNativePort,
    modifier: Modifier = Modifier,
    onPlay: () -> Unit,
    onInfo: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Column(
        modifier
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), shape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.42f), shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(60.dp)
                    .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.85f), shape)
                    .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), shape),
                contentAlignment = Alignment.Center,
            ) {
                NativePortIcon(port.packageName, sizeDp = 48)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Copy(port.label, theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700, maxLines = 1)
                val meta = buildString {
                    append(if (port.autoDetected) "Native Port" else "Pinned Port")
                    port.versionName?.let { append(" · v").append(it.removePrefix("v")) }
                }
                Copy(meta, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.82f, maxLines = 1)
                Copy(port.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.72f, maxLines = 1)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("▶ Play", theme, primary = true, compact = true, action = onPlay)
            Action("Info", theme, compact = true, action = onInfo)
            Spacer(Modifier.weight(1f))
            Action("Remove", theme, compact = true, action = onRemove)
        }
    }
}

@Composable
private fun NativePortSiteRow(
    theme: Theme,
    site: NativePortDiscoverySite,
    hasBottomScreen: Boolean,
    companionInstalled: Boolean,
    busy: Boolean,
    busyHere: Boolean,
    onOpenSite: () -> Unit,
    onOpenCompanion: () -> Unit,
    onInstallCompanion: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
            .border(1.dp, theme.ink(if (companionInstalled) ColorRole.FOCUS else ColorRole.MUTED).copy(alpha = 0.34f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(site.name, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.94f, maxLines = 1)
                ManualGlassBadge(theme, site.badge, accent = site.standalonePlayReady)
                if (companionInstalled) ManualGlassBadge(theme, "APP INSTALLED", accent = false)
            }
            Copy(site.summary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f, maxLines = 2)
        }
        if (site.companionPackage != null) {
            if (companionInstalled) {
                Action("Open App", theme, primary = true, compact = true, action = onOpenCompanion)
                Action("Site", theme, compact = true, action = onOpenSite)
            } else if (!busy) {
                Action("Install App", theme, primary = true, compact = true, action = onInstallCompanion)
                Action(if (hasBottomScreen) "Bottom Site" else "Site", theme, compact = true, action = onOpenSite)
            } else if (busyHere) {
                ManualGlassBadge(theme, "WORKING...", accent = true)
            }
        } else {
            Action(
                if (hasBottomScreen) "Open Bottom" else "Open Site",
                theme, primary = true, compact = true, action = onOpenSite,
            )
        }
    }
}

@Composable
private fun NativePortIcon(packageName: String, sizeDp: Int = 36) {
    val context = LocalContext.current.applicationContext
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val bmp by produceState<Bitmap?>(null, packageName, sizePx) {
        value = withContext(Dispatchers.IO) { NativePortsCatalog.loadAppIconBitmap(context, packageName, sizePx) }
    }
    bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(sizeDp.dp)) }
}
