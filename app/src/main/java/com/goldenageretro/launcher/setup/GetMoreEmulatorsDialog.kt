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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Calm Midnight-Glass modal opened directly over Step 1 of [DeviceSetupPanel] (INV-916, INV-918).
 *
 * Offers two zero-friction install paths while keeping the user on the exact same dialog so they
 * return right where they left off to select additional emulators:
 *  1. Direct verified HTTPS APK download + signature verification + `USER_ACTION_REQUIRED` install prompt.
 *  2. Audited `ObtainiumBridge` handoff (`obtainium://add?url=...`) to pre-fill Obtainium's Add screen,
 *     plus direct Obtainium launch / official Obtainium website when Obtainium is not yet installed.
 */
@Composable
internal fun GetMoreEmulatorsDialog(
    theme: Theme,
    installedPackages: Set<String>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val bridge = remember(context) { ObtainiumBridge(context) }
    val obtainiumInstalled = remember(installedPackages) { isObtainiumPresent(context) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }

    val sortedEntries = remember(installedPackages) {
        EmulatorUpdateCatalog.ENTRIES.sortedWith(
            compareBy<EmulatorReleaseEntry> { it.packageName in installedPackages }
                .thenBy { it.label.lowercase() },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 720.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Panel(theme) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Copy("Get more emulators", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
                    Spacer(Modifier.weight(1f))
                    if (obtainiumInstalled) {
                        Action("Open Obtainium", theme, compact = true) {
                            status = openObtainiumApp(context)
                        }
                    } else {
                        Action("Get Obtainium", theme, compact = true) {
                            bridge.openWebsite()
                            status = "Opened official Obtainium website. Return here when done."
                        }
                    }
                    Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
                }
                Copy(
                    if (status.isNotEmpty()) status
                    else "Tap Install to download & confirm directly, or + Obtainium to track updates. Press Back after installing to stay right here.",
                    theme, MetricRole.CAPTION, if (status.isNotEmpty()) ColorRole.FOCUS else ColorRole.MUTED, scale = 0.84f,
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sortedEntries.forEach { entry ->
                        val installed = entry.packageName in installedPackages
                        GetMoreEmulatorRow(
                            theme = theme,
                            entry = entry,
                            installed = installed,
                            busy = busyId != null,
                            busyHere = busyId == entry.id,
                            obtainiumInstalled = obtainiumInstalled,
                            onDirectInstall = {
                                busyId = entry.id
                                status = "Fetching latest ${entry.label}..."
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

@Composable
private fun GetMoreEmulatorRow(
    theme: Theme,
    entry: EmulatorReleaseEntry,
    installed: Boolean,
    busy: Boolean,
    busyHere: Boolean,
    obtainiumInstalled: Boolean,
    onDirectInstall: () -> Unit,
    onSendObtainium: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val edge = theme.ink(if (installed) ColorRole.FOCUS else ColorRole.MUTED)
        .copy(alpha = if (installed) 0.40f else 0.25f)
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
        if (installed) {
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
                if (obtainiumInstalled && entry.obtainiumSourceUrl != null) {
                    Action("+ Obtainium", theme, compact = true, action = onSendObtainium)
                }
            } else if (busyHere) {
                ManualGlassBadge(theme, "WORKING...", accent = true)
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
    ObtainiumResult.OpenedForReview -> "Opened $label in Obtainium — tap Add/Install, then press Back to return here."
    ObtainiumResult.Missing -> "Obtainium is not installed on this device."
    ObtainiumResult.Untrusted -> "Installed Obtainium package failed official signature verification."
    ObtainiumResult.Unsupported -> "Obtainium could not handle this source link."
    ObtainiumResult.InvalidSource -> "Source address rejected by safety check."
    ObtainiumResult.Unavailable, ObtainiumResult.Refused -> "Android refused opening Obtainium."
}
