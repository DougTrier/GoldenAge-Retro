/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.apps.ObtainiumBridge
import com.goldenageretro.launcher.apps.ObtainiumPreparation
import com.goldenageretro.launcher.apps.ObtainiumResult
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorDownloadProgress
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorInstallEvent
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.ObtainiumPackExporter
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class GetMoreFilter { NOT_INSTALLED, DIRECT_ONLY, ALL, OBTAINIUM }

/**
 * Calm Midnight-Glass modal opened directly over Step 1 of [DeviceSetupPanel] (INV-916, INV-918).
 *
 * Normal tabs (`Not Installed`, `Direct Install`, `All`) show one clear action per emulator so new
 * users are never confused by secondary tools. Power users can switch to the dedicated `Obtainium`
 * tab for bulk pack export or single-app Obtainium tracking.
 */
@Composable
internal fun GetMoreEmulatorsDialog(
    theme: Theme,
    installedPackages: Set<String>,
    onInstalledChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val bridge = remember(context) { ObtainiumBridge(context) }
    val obtainiumInstalled = remember(installedPackages) { isObtainiumPresent(context) }
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    var busyId by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(GetMoreFilter.NOT_INSTALLED) }
    var status by remember { mutableStateOf("") }

    val notInstalled = remember(installedPackages) {
        EmulatorUpdateCatalog.ENTRIES.filterNot { it.packageName in installedPackages }
            .sortedWith(compareByDescending<EmulatorReleaseEntry> { it.releaseApiUrl != null }.thenBy { it.label.lowercase() })
    }
    val directNotInstalled = remember(notInstalled) { notInstalled.filter { it.releaseApiUrl != null } }
    val allEntries = remember(installedPackages) {
        EmulatorUpdateCatalog.ENTRIES.sortedWith(
            compareBy<EmulatorReleaseEntry> { it.packageName in installedPackages }
                .thenByDescending { it.releaseApiUrl != null }
                .thenBy { it.label.lowercase() }
        )
    }
    val obtainiumEntries = remember(installedPackages) {
        EmulatorUpdateCatalog.ENTRIES.filter { it.obtainiumSourceUrl != null }
            .sortedWith(compareBy<EmulatorReleaseEntry> { it.packageName in installedPackages }.thenBy { it.label.lowercase() })
    }
    val visibleEntries = when (filter) {
        GetMoreFilter.NOT_INSTALLED -> notInstalled
        GetMoreFilter.DIRECT_ONLY -> directNotInstalled
        GetMoreFilter.ALL -> allEntries
        GetMoreFilter.OBTAINIUM -> obtainiumEntries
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
                busyId = null
                EmulatorPackageInstaller.clearEvent()
                onInstalledChanged()
            }
            is EmulatorInstallEvent.Failed -> {
                status = ev.reason
                busyId = null
                EmulatorPackageInstaller.clearEvent()
            }
            null -> Unit
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 860.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
                GetMoreHeader(
                    theme = theme,
                    availableCount = notInstalled.size,
                    directCount = directNotInstalled.size,
                    totalCount = allEntries.size,
                    obtainiumCount = obtainiumEntries.size,
                    filter = filter,
                    obtainiumInstalled = obtainiumInstalled,
                    onFilter = {
                        filter = it
                        status = ""
                    },
                    onExportObtainiumPack = {
                        if (!obtainiumInstalled) {
                            bridge.openWebsite()
                            status = "Opened official Obtainium website. Install Obtainium, then return here."
                        } else {
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { ObtainiumPackExporter.exportToDownloads(context) }
                                if (res.saved) {
                                    openObtainiumApp(context)
                                    status = "Saved ${res.appCount} emulators to Downloads/${res.fileName} — in Obtainium tap Settings -> Import/Export -> Obtainium Import."
                                } else {
                                    status = "Could not export Obtainium pack: ${res.error ?: "unknown error"}"
                                }
                            }
                        }
                    },
                    onDismiss = onDismiss,
                )
                val liveProgress = downloadProgress
                if (liveProgress != null) {
                    DownloadProgressBanner(theme, liveProgress)
                } else {
                    val defaultCopy = if (filter == GetMoreFilter.OBTAINIUM) {
                        if (obtainiumInstalled) {
                            "Tap Export Obtainium Pack to import all ${obtainiumEntries.size} at once (Settings -> Import/Export -> Obtainium Import), or tap + Obtainium and press '+' next to the URL."
                        } else {
                            "Obtainium tracks GitHub updates automatically. Tap Get Obtainium above to install it, or switch to Not Installed for direct 1-tap installs."
                        }
                    } else {
                        "Tap Install for a direct verified download, or Google Play / Official Site for store releases. You stay right here when done."
                    }
                    Copy(
                        status.ifEmpty { defaultCopy },
                        theme, MetricRole.CAPTION, if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED, scale = 0.84f,
                    )
                }
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 315.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (visibleEntries.isEmpty()) {
                        Copy(
                            "No emulators match this filter — switch to All (${allEntries.size}) to browse every supported emulator.",
                            theme, MetricRole.BODY, ColorRole.MUTED,
                        )
                    } else {
                        visibleEntries.forEach { entry ->
                            GetMoreEmulatorRow(
                                theme = theme,
                                entry = entry,
                                installed = entry.packageName in installedPackages,
                                obtainiumMode = filter == GetMoreFilter.OBTAINIUM,
                                obtainiumInstalled = obtainiumInstalled,
                                busy = busyId != null,
                                busyHere = busyId == entry.id,
                                progressHere = downloadProgress?.takeIf { it.entryId == entry.id },
                                onDirectInstall = {
                                    busyId = entry.id
                                    status = "Checking latest ${entry.label}..."
                                    scope.launch {
                                        status = withContext(Dispatchers.IO) {
                                            runDirectInstallOrPage(context, store, entry)
                                        }
                                        busyId = null
                                    }
                                },
                                onSendObtainium = {
                                    val src = entry.obtainiumSourceUrl ?: return@GetMoreEmulatorRow
                                    busyId = entry.id
                                    status = "Opening ${entry.label} in Obtainium..."
                                    scope.launch {
                                        val prepared = withContext(Dispatchers.IO) { bridge.prepare(src) }
                                        val result = when (prepared) {
                                            is ObtainiumPreparation.Prepared -> bridge.dispatch(prepared)
                                            is ObtainiumPreparation.Refusal -> prepared.result
                                        }
                                        status = obtainiumFeedback(entry.label, result)
                                        busyId = null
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

@Composable
private fun GetMoreHeader(
    theme: Theme,
    availableCount: Int,
    directCount: Int,
    totalCount: Int,
    obtainiumCount: Int,
    filter: GetMoreFilter,
    obtainiumInstalled: Boolean,
    onFilter: (GetMoreFilter) -> Unit,
    onExportObtainiumPack: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Copy("Get more emulators", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
            ManualGlassBadge(theme, "$availableCount NOT INSTALLED", accent = availableCount > 0)
            Spacer(Modifier.weight(1f))
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Action(
                "Not Installed ($availableCount)", theme,
                primary = filter == GetMoreFilter.NOT_INSTALLED, compact = true,
                action = { onFilter(GetMoreFilter.NOT_INSTALLED) },
            )
            Action(
                "Direct Install ($directCount)", theme,
                primary = filter == GetMoreFilter.DIRECT_ONLY, compact = true,
                action = { onFilter(GetMoreFilter.DIRECT_ONLY) },
            )
            Action(
                "All ($totalCount)", theme,
                primary = filter == GetMoreFilter.ALL, compact = true,
                action = { onFilter(GetMoreFilter.ALL) },
            )
            Action(
                "Obtainium ($obtainiumCount)", theme,
                primary = filter == GetMoreFilter.OBTAINIUM, compact = true,
                action = { onFilter(GetMoreFilter.OBTAINIUM) },
            )
            if (filter == GetMoreFilter.OBTAINIUM) {
                Spacer(Modifier.weight(1f))
                Action(
                    if (obtainiumInstalled) "Export Pack" else "Get Obtainium",
                    theme, compact = true, action = onExportObtainiumPack,
                )
            }
        }
    }
}

@Composable
private fun DownloadProgressBanner(theme: Theme, progress: EmulatorDownloadProgress) {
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
            Copy(progress.summaryText(), theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, scale = 0.88f)
            Spacer(Modifier.weight(1f))
            val badge = when {
                progress.phase == "Verifying" -> "VERIFYING"
                fraction != null -> "${(fraction * 100f).toInt()}%"
                else -> "DOWNLOADING"
            }
            ManualGlassBadge(theme, badge, accent = true)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(trackShape)
                .background(theme.ink(ColorRole.MUTED).copy(alpha = 0.25f)),
        ) {
            val fillWidth = when {
                progress.phase == "Verifying" -> 1f
                fraction != null -> fraction.coerceIn(0.04f, 1f)
                else -> 0.35f
            }
            Box(
                Modifier
                    .fillMaxWidth(fillWidth)
                    .fillMaxHeight()
                    .clip(trackShape)
                    .background(theme.ink(if (progress.phase == "Verifying") ColorRole.FOCUS else ColorRole.ACCENT)),
            )
        }
    }
}

@Composable
private fun GetMoreEmulatorRow(
    theme: Theme,
    entry: EmulatorReleaseEntry,
    installed: Boolean,
    obtainiumMode: Boolean,
    obtainiumInstalled: Boolean,
    busy: Boolean,
    busyHere: Boolean,
    progressHere: EmulatorDownloadProgress?,
    onDirectInstall: () -> Unit,
    onSendObtainium: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val edge = theme.ink(if (installed || busyHere) ColorRole.FOCUS else ColorRole.MUTED)
        .copy(alpha = if (installed || busyHere) 0.45f else 0.25f)
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
            .border(1.dp, edge, shape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Copy(entry.label, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.94f, maxLines = 1)
            Copy(entry.systemsSummary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f, maxLines = 1)
        }
        if (obtainiumMode) {
            if (installed) ManualGlassBadge(theme, "✓ INSTALLED", accent = false)
            if (obtainiumInstalled && entry.obtainiumSourceUrl != null && !busy) {
                Action("+ Obtainium", theme, primary = !installed, compact = true, action = onSendObtainium)
            } else if (busyHere) {
                ManualGlassBadge(theme, "OPENING...", accent = true)
            }
        } else if (installed) {
            ManualGlassBadge(theme, "✓ INSTALLED", accent = false)
        } else {
            val primaryLabel = when {
                busyHere -> "Working..."
                entry.releaseApiUrl != null -> "Install"
                entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY -> "Google Play"
                else -> "Official Site"
            }
            if (!busy) {
                Action(primaryLabel, theme, primary = entry.releaseApiUrl != null, compact = true, action = onDirectInstall)
            } else if (busyHere) {
                val badge = progressHere?.fraction?.let { "${(it * 100f).toInt()}%" } ?: "WORKING..."
                ManualGlassBadge(theme, badge, accent = true)
            }
        }
    }
}

private fun runDirectInstallOrPage(
    context: Context,
    store: DeviceSetupStore,
    entry: EmulatorReleaseEntry,
): String {
    if (entry.releaseApiUrl != null) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(permIntent)
            } catch (_: Exception) {
            }
            return "Allow 'Install unknown apps' for Goldenage Retro, then press Back and tap Install again."
        }
        val latest = EmulatorUpdateCatalog.fetchLatestGithubRelease(entry, previousEtag = null)
        if (latest != null) {
            store.saveCachedRelease(latest)
            return EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, latest.downloadUrl)
        }
    }
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(entry.officialPageUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(view)
        "Opened official download page for ${entry.label}. Press Back when done."
    } catch (_: Exception) {
        "Unable to open download page for ${entry.label}."
    }
}

private fun openObtainiumApp(context: Context): String {
    val intent = context.packageManager.getLaunchIntentForPackage("dev.imranr.obtainium")
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return if (intent != null && runCatching { context.startActivity(intent) }.isSuccess) {
        "Opened Obtainium — press Back when finished to return here."
    } else {
        "Could not open Obtainium."
    }
}

private fun isObtainiumPresent(context: Context): Boolean = try {
    context.packageManager.getPackageInfo("dev.imranr.obtainium", 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

private fun obtainiumFeedback(label: String, result: ObtainiumResult): String = when (result) {
    ObtainiumResult.OpenedForReview -> "Opened $label in Obtainium — tap the '+' button next to its URL, then tap Install."
    ObtainiumResult.Missing -> "Obtainium is not installed on this device."
    ObtainiumResult.Untrusted -> "Installed Obtainium package failed official signature verification."
    ObtainiumResult.Unsupported -> "Obtainium could not handle this source link."
    ObtainiumResult.InvalidSource -> "Source address rejected by safety check."
    ObtainiumResult.Unavailable, ObtainiumResult.Refused -> "Android refused opening Obtainium."
}
