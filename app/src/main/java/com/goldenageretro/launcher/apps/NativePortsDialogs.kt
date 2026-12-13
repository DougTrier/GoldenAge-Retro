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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InlineShelfError
import com.goldenageretro.launcher.InlineShelfResult
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.setup.DetectedFolderCandidate
import com.goldenageretro.launcher.setup.DeviceStorageProbe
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
 * Watches Android package add/remove broadcasts plus subsequent [Lifecycle.Event.ON_RESUME] events
 * (skipping the initial resume on mount) so single-screen and dual-screen handhelds refresh installed
 * ports immediately after an install or uninstall without stale closures or mount double-fires.
 */
@Composable
internal fun ObservePackageChanges(onChanged: (packageChanged: Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestOnChanged by rememberUpdatedState(onChanged)
    DisposableEffect(lifecycle) {
        var skippedInitial = false
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                if (skippedInitial) latestOnChanged(false) else skippedInitial = true
            }
        }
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
                latestOnChanged(true)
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
@OptIn(ExperimentalLayoutApi::class)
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
    val ownedEntryIds = remember {
        NativePortsCatalog.DISCOVERY_SITES.map { "companion_${it.id}" }.toSet()
    }

    ObservePackageChanges { refreshTick++ }

    LaunchedEffect(refreshTick) {
        romFolders = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context).romCandidates }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(installEvent, lifecycle, activity, context) {
        val ev = installEvent ?: return@LaunchedEffect
        if (ev.entryId !in ownedEntryIds) return@LaunchedEffect
        when (ev) {
            is EmulatorInstallEvent.Confirming -> {
                if (ev.retryRequired) {
                    status = context.getString(R.string.emulator_catalog_prompt_failed, ev.label)
                    busySiteId = null
                } else EmulatorPackageInstaller.showPrompt(lifecycle, ev) { prompt ->
                    if (activity != null) activity.startActivity(prompt)
                    else context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            is EmulatorInstallEvent.Installed -> {
                status = context.getString(R.string.emulator_catalog_installed_app, ev.label)
                busySiteId = null
                EmulatorPackageInstaller.clearEvent(ev)
                refreshTick++
            }
            is EmulatorInstallEvent.Failed -> {
                status = context.getString(ev.reason, ev.label)
                busySiteId = null
                EmulatorPackageInstaller.clearEvent(ev)
            }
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
        status = context.getString(R.string.emu_install_checking, site.name)
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                NativePortsCatalog.downloadAndInstallCompanionApp(context, site)
            }
            if (busySiteId == site.id) {
                status = message
                busySiteId = null
            }
        }
    }

    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 880.dp, heightFraction = 0.92f) { initialFocus ->
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Copy(
                stringResource(R.string.action_get_native_ports),
                theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, scale = 0.88f,
            )
            ManualGlassBadge(
                theme,
                if (hasBottomScreen) "OPENS ON BOTTOM SCREEN" else "VETTED SOURCES",
                accent = hasBottomScreen,
            )
            Spacer(Modifier.weight(1f))
            Action(
                stringResource(R.string.view_close), theme,
                Modifier.focusRequester(initialFocus), compact = true, action = onDismiss,
            )
        }
        val liveProgress = downloadProgress?.takeIf { it.entryId in ownedEntryIds }
        if (liveProgress != null) {
            ApkDownloadProgressBanner(theme, liveProgress)
        } else if (status.isNotEmpty()) {
            Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.82f, maxLines = 2)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NativePortsCatalog.DISCOVERY_SITES.forEachIndexed { index, site ->
                NativePortSiteRow(
                    theme = theme,
                    site = site,
                    isFirst = index == 0,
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
    var candidates by remember { mutableStateOf(InlineShelfResult<InstalledNativePort>()) }
    var status by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }

    ObservePackageChanges { refreshTick++ }
    LaunchedEffect(refreshTick) {
        candidates = withContext(Dispatchers.IO) {
            InlineShelfResult.read { NativePortsCatalog.listPinCandidates(context, store) }
        }
        editing = false
    }

    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 860.dp, heightFraction = 0.88f) { initialFocus ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy(
                stringResource(R.string.action_add_installed_app),
                theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700,
            )
            Spacer(Modifier.weight(1f))
            Action(
                stringResource(R.string.view_close), theme,
                Modifier.focusRequester(initialFocus), compact = true, action = onDismiss,
            )
        }
        Copy(
            status.ifEmpty { stringResource(R.string.native_ports_pin_hint) },
            theme, MetricRole.CAPTION, if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED,
            scale = 0.84f, maxLines = 2,
        )
        val items = candidates.items
        when {
            candidates.failed -> InlineShelfError(theme) { refreshTick++ }
            items == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Copy(stringResource(R.string.native_ports_reading_apps), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            items.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Copy(stringResource(R.string.native_ports_no_user_apps), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            else -> {
                val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(items, key = { _, app -> app.packageName }) { index, app ->
                        val included = app.pinnedByUser || app.autoDetected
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
                                Copy(
                                    app.label, theme, MetricRole.CAPTION, ColorRole.TEXT,
                                    weight = 700, scale = 0.94f, maxLines = 1,
                                )
                                Copy(
                                    app.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED,
                                    scale = 0.76f, maxLines = 1,
                                )
                            }
                            Action(
                                stringResource(if (included) R.string.action_remove else R.string.native_ports_pin),
                                theme, primary = index == 0 && !included, compact = true,
                                action = edit@{
                                    if (editing) return@edit
                                    editing = true
                                    status = context.getString(R.string.native_ports_saving)
                                    scope.launch {
                                        val choice = if (included) LibraryAppChoice.REMOVE else LibraryAppChoice.PIN
                                        status = when {
                                            !choice.save(context, app.packageName) ->
                                                context.getString(R.string.apps_library_not_saved)
                                            included -> context.getString(R.string.apps_removed_from_library)
                                            else -> context.getString(R.string.native_ports_added, app.label)
                                        }
                                        onChanged(status)
                                        refreshTick++
                                    }
                                },
                            )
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
    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 540.dp) { initialFocus ->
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
                val kindLabel = stringResource(
                    if (port.autoDetected) R.string.native_ports_kind_auto else R.string.native_ports_kind_pinned,
                )
                val meta = buildString {
                    append(kindLabel)
                    port.versionName?.let { append(" · v").append(it.removePrefix("v")) }
                }
                Copy(meta, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.84f, maxLines = 1)
                Copy(port.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.74f, maxLines = 1)
            }
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(
                    "▶ ${stringResource(R.string.action_play_label)}", theme,
                    Modifier.weight(1f).focusRequester(initialFocus), primary = true, compact = true, action = onPlay,
                )
                Action(
                    stringResource(R.string.action_app_info), theme,
                    Modifier.weight(1f), compact = true, action = onAppInfo,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(
                    stringResource(R.string.action_remove_from_library), theme,
                    Modifier.weight(1f), compact = true, action = onRemove,
                )
                Action(
                    stringResource(R.string.action_uninstall_app), theme,
                    Modifier.weight(1f), compact = true, action = onUninstall,
                )
            }
        }
        Copy(
            stringResource(R.string.native_ports_manage_hint),
            theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f, maxLines = 2,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CopyRomPathFooter(
    theme: Theme,
    romFolders: List<DetectedFolderCandidate>,
    onCopy: (DetectedFolderCandidate) -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    FlowRow(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.70f), shape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.22f), shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Copy(stringResource(R.string.native_ports_copy_rom_path), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f)
        romFolders.forEach { folder ->
            val drive = stringResource(
                if (folder.isPrimaryDrive) R.string.native_ports_drive_internal else R.string.native_ports_drive_sd,
            )
            Action("$drive/${folder.relativePath}", theme, compact = true, action = { onCopy(folder) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativePortSiteRow(
    theme: Theme,
    site: NativePortDiscoverySite,
    isFirst: Boolean,
    hasBottomScreen: Boolean,
    companionInstalled: Boolean,
    busy: Boolean,
    busyHere: Boolean,
    onOpenSite: () -> Unit,
    onOpenCompanion: () -> Unit,
    onInstallCompanion: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    FlowRow(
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
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Copy(site.name, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, scale = 0.86f, maxLines = 1)
                ManualGlassBadge(theme, site.badge, accent = site.standalonePlayReady)
                if (companionInstalled) {
                    ManualGlassBadge(theme, stringResource(R.string.native_ports_badge_installed), accent = false)
                }
            }
            Copy(site.summary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f, maxLines = 2)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (site.companionPackage != null) {
                if (companionInstalled) {
                    Action(stringResource(R.string.native_ports_action_open_app), theme, primary = isFirst, compact = true, action = onOpenCompanion)
                    Action(stringResource(R.string.native_ports_action_website), theme, compact = true, action = onOpenSite)
                } else if (!busy) {
                    Action(stringResource(R.string.native_ports_action_install_app), theme, primary = isFirst, compact = true, action = onInstallCompanion)
                    Action(stringResource(R.string.native_ports_action_website), theme, compact = true, action = onOpenSite)
                } else if (busyHere) {
                    ManualGlassBadge(theme, stringResource(R.string.native_ports_badge_working), accent = true)
                }
            } else {
                Action(
                    stringResource(if (hasBottomScreen) R.string.native_ports_action_open else R.string.native_ports_action_open_site),
                    theme, primary = isFirst, compact = true, action = onOpenSite,
                )
            }
        }
    }
}
