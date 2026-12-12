/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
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

/**
 * Watches Android package add/remove broadcasts plus [Lifecycle.Event.ON_RESUME] so both single-screen
 * and dual-screen handhelds refresh installed native ports immediately after an install or uninstall.
 */
@Composable
internal fun ObservePackageChanges(onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) onChanged() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    DisposableEffect(context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                onChanged()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }
}

/** Loads a crisp bitmap for an installed package's launcher icon off-main. */
@Composable
internal fun NativePortIcon(packageName: String, sizeDp: Int = 36) {
    val context = LocalContext.current.applicationContext
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val bmp by produceState<Bitmap?>(null, packageName, sizePx) {
        value = withContext(Dispatchers.IO) { NativePortsCatalog.loadAppIconBitmap(context, packageName, sizePx) }
    }
    bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(sizeDp.dp)) }
}

/**
 * Clean, spacious discovery dialog for vetted Native Ports sources.
 * Opens discovery sites/apps on the bottom screen on dual-screen handhelds while keeping GoldenAge on top.
 */
@Composable
internal fun GetNativePortsDialog(theme: Theme, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    var refreshTick by remember { mutableIntStateOf(0) }
    var busySiteId by remember { mutableStateOf<String?>(null) }
    var romFolders by remember { mutableStateOf<List<DetectedFolderCandidate>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    val hasBottomScreen = remember(refreshTick) { NativePortsCatalog.hasCompanionScreen(context) }
    val installedCompanions = remember(refreshTick) {
        NativePortsCatalog.DISCOVERY_SITES.filter { NativePortsCatalog.isCompanionAppInstalled(context, it) }
            .map { it.id }.toSet()
    }

    ObservePackageChanges { refreshTick++ }

    LaunchedEffect(refreshTick) {
        romFolders = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context).romCandidates }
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

    fun openSite(site: NativePortDiscoverySite) {
        val ok = NativePortsCatalog.openDiscoverySite(context, site)
        status = if (ok) {
            if (hasBottomScreen) "Opened ${site.name} on your bottom screen." else "Opened ${site.name} in browser."
        } else "Could not open ${site.name}."
    }

    fun openCompanion(site: NativePortDiscoverySite) {
        val ok = NativePortsCatalog.openCompanionApp(context, site)
        status = if (ok) {
            if (hasBottomScreen) "Opened ${site.name} app on your bottom screen." else "Opened ${site.name} app."
        } else "Could not open ${site.name} app."
    }

    fun installCompanion(site: NativePortDiscoverySite) {
        busySiteId = site.id
        status = "Checking latest ${site.name} app release..."
        scope.launch {
            status = withContext(Dispatchers.IO) { NativePortsCatalog.downloadAndInstallCompanionApp(context, site) }
            busySiteId = null
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val panelShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
        Column(
            Modifier
                .widthIn(max = 880.dp)
                .fillMaxHeight(0.94f)
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.96f), panelShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), panelShape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Copy("Get Native Ports", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, scale = 0.88f)
                ManualGlassBadge(
                    theme,
                    if (hasBottomScreen) "OPENS ON BOTTOM SCREEN" else "VETTED SOURCES",
                    accent = hasBottomScreen,
                )
                Spacer(Modifier.weight(1f))
                Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
            }
            val liveProgress = downloadProgress
            if (liveProgress != null) {
                CompanionProgressBar(theme, liveProgress)
            } else if (status.isNotEmpty()) {
                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.82f, maxLines = 1)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NativePortsCatalog.DISCOVERY_SITES.forEach { site ->
                    NativePortSiteRow(
                        theme = theme,
                        site = site,
                        hasBottomScreen = hasBottomScreen,
                        companionInstalled = site.id in installedCompanions,
                        busy = busySiteId != null,
                        busyHere = busySiteId == site.id,
                        onOpenSite = { openSite(site) },
                        onOpenCompanion = { openCompanion(site) },
                        onInstallCompanion = { installCompanion(site) },
                    )
                }
            }
            val uniqueDrives = buildList {
                romFolders.firstOrNull { it.isPrimaryDrive }?.let(::add)
                romFolders.firstOrNull { !it.isPrimaryDrive }?.let(::add)
            }
            if (uniqueDrives.isNotEmpty()) {
                CopyRomPathFooter(theme, uniqueDrives) { folder ->
                    val fullPath = if (folder.isPrimaryDrive) {
                        "/storage/emulated/0/${folder.relativePath}"
                    } else {
                        "/storage/${folder.volumeId}/${folder.relativePath}"
                    }
                    status = if (NativePortsCatalog.copyPathToClipboard(context, "Games folder", fullPath)) {
                        "Copied $fullPath — paste when a port asks for your ROM."
                    } else "Could not copy folder path."
                }
            }
        }
    }
}

/** Focused dialog for pinning or unpinning any installed Android app into Native Ports. */
@Composable
internal fun AddNativePortAppsDialog(
    theme: Theme,
    store: NativePortsStore,
    onChanged: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }
    var candidates by remember { mutableStateOf<List<InstalledNativePort>?>(null) }
    var status by remember { mutableStateOf("") }

    ObservePackageChanges { refreshTick++ }
    LaunchedEffect(refreshTick) {
        candidates = withContext(Dispatchers.IO) { NativePortsCatalog.listPinCandidates(context, store) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 860.dp).fillMaxHeight(0.86f).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Panel(theme) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Copy("Add Installed App", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
                    Spacer(Modifier.weight(1f))
                    Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
                }
                Copy(
                    status.ifEmpty { "Pin any installed native port or recompilation to launch it from Native Ports." },
                    theme, MetricRole.CAPTION, if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED,
                    scale = 0.84f, maxLines = 1,
                )
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val items = candidates
                    when {
                        items == null -> Copy("Reading installed apps...", theme, MetricRole.CAPTION, ColorRole.MUTED)
                        items.isEmpty() -> Copy("No user-installed apps available.", theme, MetricRole.CAPTION, ColorRole.MUTED)
                        else -> items.forEach { app ->
                            val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
                            val included = app.pinnedByUser || (app.autoDetected && app.packageName !in store.hiddenPackages())
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
                                    .border(
                                        1.dp,
                                        theme.ink(if (included) ColorRole.FOCUS else ColorRole.MUTED)
                                            .copy(alpha = if (included) 0.45f else 0.25f),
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
                                    action = {
                                        if (included) {
                                            store.unpinOrHide(app.packageName, app.autoDetected)
                                            scope.launch(Dispatchers.IO) {
                                                NativePortsCatalog.syncPortToUnifiedLibrary(context, app.packageName, include = false)
                                            }
                                            status = "Removed ${app.label} from Native Ports."
                                            onChanged(status)
                                        } else {
                                            store.pin(app.packageName)
                                            scope.launch(Dispatchers.IO) {
                                                NativePortsCatalog.syncPortToUnifiedLibrary(context, app.packageName, include = true)
                                            }
                                            status = "Added ${app.label} to Native Ports!"
                                            onChanged(status)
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
    }
}

/** Clean management dialog opened from any Native Port card to Play, inspect App Info, Remove, or Uninstall. */
@Composable
internal fun ManageNativePortDialog(
    theme: Theme,
    port: InstalledNativePort,
    onPlay: () -> Unit,
    onAppInfo: () -> Unit,
    onRemove: () -> Unit,
    onUninstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 520.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.90f), shape)
                            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.30f), shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        NativePortIcon(port.packageName, sizeDp = 44)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Copy(port.label, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1, scale = 0.84f)
                        val meta = buildString {
                            append(if (port.autoDetected) "Native Port" else "Pinned Port")
                            port.versionName?.let { append(" · v").append(it.removePrefix("v")) }
                        }
                        Copy(meta, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.84f, maxLines = 1)
                        Copy(port.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.74f, maxLines = 1)
                    }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("▶ Play", theme, Modifier.weight(1f), primary = true, compact = true, action = onPlay)
                        Action("App Info", theme, Modifier.weight(1f), compact = true, action = onAppInfo)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("Remove from Library", theme, Modifier.weight(1f), compact = true, action = onRemove)
                        Action("Uninstall App", theme, Modifier.weight(1f), compact = true, action = onUninstall)
                    }
                }
                Copy(
                    "Remove hides this port from GoldenAge while keeping it installed. Uninstall opens Android's prompt to delete the app.",
                    theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f, maxLines = 2,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun CopyRomPathFooter(
    theme: Theme,
    romFolders: List<DetectedFolderCandidate>,
    onCopy: (DetectedFolderCandidate) -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.70f), shape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.22f), shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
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
            .heightIn(min = 48.dp)
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
            .border(
                1.dp,
                theme.ink(if (companionInstalled) ColorRole.FOCUS else ColorRole.MUTED).copy(alpha = 0.34f),
                shape,
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(site.name, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, scale = 0.86f, maxLines = 1)
                ManualGlassBadge(theme, site.badge, accent = site.standalonePlayReady)
                if (companionInstalled) ManualGlassBadge(theme, "APP INSTALLED", accent = false)
            }
            Copy(site.summary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f, maxLines = 1)
        }
        if (site.companionPackage != null) {
            if (companionInstalled) {
                Action("Open App", theme, primary = true, compact = true, action = onOpenCompanion)
                Action("Website", theme, compact = true, action = onOpenSite)
            } else if (!busy) {
                Action("Install App", theme, primary = true, compact = true, action = onInstallCompanion)
                Action("Website", theme, compact = true, action = onOpenSite)
            } else if (busyHere) {
                ManualGlassBadge(theme, "WORKING...", accent = true)
            }
        } else {
            Action(
                if (hasBottomScreen) "Open" else "Open Site",
                theme, primary = true, compact = true, action = onOpenSite,
            )
        }
    }
}
