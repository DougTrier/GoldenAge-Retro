/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ApkDownloadProgressBanner
import com.goldenageretro.launcher.apps.InlineDialogFrame
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorInstallEvent
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.GithubReleaseFetchResult
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Calm per-emulator management dialog in the Emulators Hub (INV-913, INV-915, INV-916, INV-918):
 * - Reapply controller mappings or 1-click Restore from raw-byte backup
 * - Check official upstream updates (with ETag caching), verify APK signing certs, and install via
 *   `USER_ACTION_REQUIRED` or hand off to Google Play for Play-signed builds
 * - Toggle pre-launch update prompt (`Ask` vs `Off`) while keeping manual updates always accessible
 */
@Composable
internal fun EmulatorManageDialog(
    theme: Theme,
    item: InstalledEmulatorSummary,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    val spec = remember(item.packageName) { EmulatorMappingProfiles.specForPackage(item.packageName) }
    val catalogEntry = remember(item.packageName) { EmulatorUpdateCatalog.entryForPackage(item.packageName) }
    var versionTick by remember(item.packageName) { mutableIntStateOf(0) }
    var installedVersion by remember(item.packageName) { mutableStateOf("checking...") }
    var installedCert by remember(item.packageName) { mutableStateOf<String?>(null) }
    var record by remember(item.packageName) { mutableStateOf(store.recordFor(item.packageName)) }
    var cached by remember(item.packageName) { mutableStateOf(store.cachedRelease(item.packageName)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(item.packageName, versionTick) {
        val (ver, cert) = withContext(Dispatchers.IO) {
            readInstalledVersion(context, item.packageName) to
                EmulatorPackageInstaller.installedCertSha256(context, item.packageName)
        }
        installedVersion = ver
        installedCert = cert
    }

    DisposableEffect(catalogEntry?.id) {
        onDispose { catalogEntry?.id?.let { EmulatorPackageInstaller.clearEvent(it) } }
    }

    ObserveEmulatorInstallEvent(
        installEvent = installEvent,
        expectedEntryId = catalogEntry?.id,
        activity = activity,
        context = context,
        onInstalled = { label ->
            status = "Updated $label!"
            busy = false
            versionTick++
        },
        onFailed = { reason ->
            status = reason
            busy = false
        },
        onError = { status = it },
    )

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val activeSpec = spec ?: return@rememberLauncherForActivityResult
        handleManageSafGrant(
            context = context, store = store, scope = scope, spec = activeSpec,
            resultCode = res.resultCode, data = res.data,
            onBusy = { busy = it }, onStatus = { status = it },
            onRecordUpdated = { record = store.recordFor(item.packageName) },
        )
    }

    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 600.dp, heightFraction = 0.88f) { initialFocus ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Copy(
                    stringResource(R.string.emulators_hub_manage_title, item.label),
                    theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, scale = 0.90f, maxLines = 1,
                )
                Copy(item.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.76f, maxLines = 1)
            }
            Action(
                stringResource(R.string.view_close), theme,
                Modifier.focusRequester(initialFocus), compact = true, action = onDismiss,
            )
        }
        val activeProgress = downloadProgress?.takeIf { it.entryId == catalogEntry?.id }
        if (activeProgress != null) {
            ApkDownloadProgressBanner(theme, activeProgress)
        } else if (status.isNotEmpty()) {
            Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.84f, maxLines = 2)
        }
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ControlsSectionCard(
                theme = theme,
                spec = spec,
                record = record,
                busy = busy,
                onReapply = {
                    val activeSpec = spec ?: return@ControlsSectionCard
                    val savedTree = store.savedSafTreeUri(activeSpec.packageName)?.let(Uri::parse)
                    if (savedTree != null && hasPersistedTree(context, savedTree)) {
                        busy = true
                        status = "Applying ${activeSpec.label} controls..."
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                reapplyControlsWithBackup(context, store, activeSpec, savedTree)
                            }
                            record = store.recordFor(item.packageName)
                            status = updated
                            busy = false
                        }
                    } else {
                        safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(activeSpec))
                    }
                },
                onRestore = {
                    val activeSpec = spec ?: return@ControlsSectionCard
                    val savedTree = store.savedSafTreeUri(activeSpec.packageName)?.let(Uri::parse)
                    val backupPath = record.lastBackupRelPath
                    if (savedTree != null && !backupPath.isNullOrBlank()) {
                        busy = true
                        scope.launch {
                            status = withContext(Dispatchers.IO) {
                                try {
                                    val ok = EmulatorSafVault.rollbackFromBackup(context, savedTree, activeSpec, backupPath)
                                    if (ok) "Restored your original controls from backup." else "Backup file not found."
                                } catch (e: Exception) {
                                    "Restore failed: ${e.message ?: "storage error"}"
                                }
                            }
                            busy = false
                        }
                    } else {
                        status = "Grant folder access first to restore backup."
                    }
                },
            )
            UpdatesSectionCard(
                theme = theme,
                entry = catalogEntry,
                installedVersion = installedVersion,
                installedCert = installedCert,
                record = record,
                cached = cached,
                busy = busy,
                onCheck = {
                    val activeEntry = catalogEntry ?: return@UpdatesSectionCard
                    busy = true
                    status = "Checking official release..."
                    scope.launch {
                        val (nextCached, msg) = withContext(Dispatchers.IO) {
                            checkEmulatorUpdate(store, activeEntry, cached, installedVersion)
                        }
                        if (nextCached != null) cached = nextCached
                        status = msg
                        busy = false
                    }
                },
                onUpdate = {
                    val activeEntry = catalogEntry ?: return@UpdatesSectionCard
                    startEmulatorUpdate(
                        context = context,
                        scope = scope,
                        entry = activeEntry,
                        cached = cached,
                        installedCert = installedCert,
                        onBusy = { busy = it },
                        onStatus = { status = it },
                    )
                },
                onTogglePolicy = {
                    val nextPolicy = if (record.updatePolicy == PreLaunchUpdatePolicy.ASK) {
                        PreLaunchUpdatePolicy.DONT_ASK_AGAIN
                    } else {
                        PreLaunchUpdatePolicy.ASK
                    }
                    val updated = record.copy(updatePolicy = nextPolicy, dismissedUpdateVersion = null)
                    store.saveRecord(updated)
                    record = updated
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlsSectionCard(
    theme: Theme,
    spec: EmulatorMappingSpec?,
    record: EmulatorAutomationRecord,
    busy: Boolean,
    onReapply: () -> Unit,
    onRestore: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Column(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.80f), shape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Copy(stringResource(R.string.emulators_hub_controls_heading), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
        if (spec == null) {
            Copy("Managed inside this emulator's own settings.", theme, MetricRole.CAPTION, ColorRole.MUTED)
            return
        }
        val stateLine = when (record.mappingStatus) {
            EmulatorMappingStatus.MAPPED -> "Mapped for ${record.mappedControllerKey.ifBlank { "controller" }}"
            EmulatorMappingStatus.DONT_ASK_AGAIN -> "Skipped (reapply anytime below)"
            EmulatorMappingStatus.NEVER_PROMPTED -> "Not yet configured"
        }
        Copy(stateLine, theme, MetricRole.CAPTION, ColorRole.MUTED)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!busy) {
                Action(stringResource(R.string.emulators_hub_controls_reapply), theme, compact = true, action = onReapply)
                if (!record.lastBackupRelPath.isNullOrBlank()) {
                    Action(stringResource(R.string.emulators_hub_controls_restore), theme, compact = true, action = onRestore)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdatesSectionCard(
    theme: Theme,
    entry: EmulatorReleaseEntry?,
    installedVersion: String,
    installedCert: String?,
    record: EmulatorAutomationRecord,
    cached: CachedEmulatorRelease?,
    busy: Boolean,
    onCheck: () -> Unit,
    onUpdate: () -> Unit,
    onTogglePolicy: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Column(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.80f), shape)
            .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Copy(stringResource(R.string.emulators_hub_updates_heading), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
        if (entry == null) {
            Copy("Installed: $installedVersion", theme, MetricRole.CAPTION, ColorRole.MUTED)
            return
        }
        val playManaged = entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY ||
            (installedCert != null && installedCert.lowercase() in entry.playStoreCertSha256Allowlist)
        val updateAvailable = cached != null &&
            EmulatorUpdateCatalog.compareVersionStrings(cached.latestVersionName, installedVersion) > 0
        val versionLine = if (cached != null) {
            "Installed: $installedVersion  •  Latest: ${cached.latestVersionName}"
        } else {
            "Installed: $installedVersion"
        }
        Copy(versionLine, theme, MetricRole.CAPTION, if (updateAvailable) ColorRole.FOCUS else ColorRole.MUTED)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!busy) {
                if (entry.releaseApiUrl != null) {
                    Action(stringResource(R.string.emulators_hub_check_updates), theme, compact = true, action = onCheck)
                }
                if (updateAvailable || playManaged) {
                    val labelRes = if (playManaged) R.string.emulators_hub_open_play else R.string.emulators_hub_update_now
                    Action(stringResource(labelRes), theme, primary = updateAvailable, compact = true, action = onUpdate)
                }
                val policyRes = if (record.updatePolicy == PreLaunchUpdatePolicy.ASK) {
                    R.string.emulators_hub_ask_before_launch
                } else {
                    R.string.emulators_hub_dont_ask_before_launch
                }
                Action(stringResource(policyRes), theme, compact = true, action = onTogglePolicy)
            }
        }
    }
}

private fun reapplyControlsWithBackup(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    treeUri: Uri,
): String = try {
    val pad = AndroidControllerProbe.detectAndMatchPrimary(context)?.controller
    val layout = store.preferredFaceLayout()
    val sec = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = true)
    val act = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = false)
    val receipt = EmulatorSafVault.applyAndMakeDefaultWithBackup(context, treeUri, spec, sec, act)
    val installTime = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(spec.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(spec.packageName, 0)
        }
        info.firstInstallTime
    } catch (_: Exception) {
        0L
    }
    val existing = store.recordFor(spec.packageName)
    store.saveRecord(
        existing.copy(
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedFirstInstallTime = installTime,
            mappedControllerKey = pad?.name ?: "generic",
            mappedLayout = layout.name,
            mappedSecondaryOnly = false,
            lastBackupRelPath = receipt.backupRelPath ?: existing.lastBackupRelPath,
        )
    )
    "Applied ${spec.label} controls (previous config backed up)."
} catch (e: Exception) {
    "Could not apply controls: ${e.message ?: "storage error"}"
}

private fun readInstalledVersion(context: Context, packageName: String): String = try {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(packageName, 0)
    }
    info.versionName ?: "installed"
} catch (_: Exception) {
    "unknown"
}

private fun hasPersistedTree(context: Context, uri: Uri): Boolean =
    context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }

private fun openExternalUri(context: Context, uriText: String, action: String = Intent.ACTION_VIEW) {
    val intent = Intent(action, Uri.parse(uriText)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}

private fun handleManageSafGrant(
    context: Context,
    store: DeviceSetupStore,
    scope: kotlinx.coroutines.CoroutineScope,
    spec: EmulatorMappingSpec,
    resultCode: Int,
    data: Intent?,
    onBusy: (Boolean) -> Unit,
    onStatus: (String) -> Unit,
    onRecordUpdated: () -> Unit,
) {
    if (resultCode != Activity.RESULT_OK) {
        onStatus("Folder access cancelled.")
        return
    }
    val uri = data?.data ?: return
    if (!EmulatorSafVault.isAuthorityAllowed(uri.authority, spec.providerAuthority)) {
        onStatus("That folder was not ${spec.label}. Tap Reapply controls and choose its folder.")
        return
    }
    val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    onBusy(true)
    scope.launch {
        val updated = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            } catch (_: SecurityException) {
            }
            store.saveSafTreeUri(spec.packageName, uri.toString())
            reapplyControlsWithBackup(context, store, spec, uri)
        }
        onRecordUpdated()
        onStatus(updated)
        onBusy(false)
    }
}

@Composable
private fun ObserveEmulatorInstallEvent(
    installEvent: EmulatorInstallEvent?,
    expectedEntryId: String?,
    activity: Activity?,
    context: Context,
    onInstalled: (String) -> Unit,
    onFailed: (String) -> Unit,
    onError: (String) -> Unit,
) {
    LaunchedEffect(installEvent, expectedEntryId) {
        val ev = installEvent ?: return@LaunchedEffect
        val expectedId = expectedEntryId ?: return@LaunchedEffect
        if (ev.entryId != expectedId) return@LaunchedEffect
        when (ev) {
            is EmulatorInstallEvent.Confirming -> {
                val prompt = ev.prompt ?: return@LaunchedEffect
                EmulatorPackageInstaller.promptShown(prompt)
                try {
                    if (activity != null) activity.startActivity(prompt)
                    else context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    onError("Unable to open Android's install prompt.")
                }
            }
            is EmulatorInstallEvent.Installed -> {
                onInstalled(ev.label)
                EmulatorPackageInstaller.clearEvent(ev.entryId)
            }
            is EmulatorInstallEvent.Failed -> {
                onFailed(ev.reason)
                EmulatorPackageInstaller.clearEvent(ev.entryId)
            }
        }
    }
}

private fun checkEmulatorUpdate(
    store: DeviceSetupStore,
    entry: EmulatorReleaseEntry,
    cached: CachedEmulatorRelease?,
    installedVersion: String,
): Pair<CachedEmulatorRelease?, String> = when (
    val fetch = EmulatorUpdateCatalog.fetchLatestGithubReleaseStatus(entry, cached?.etag)
) {
    is GithubReleaseFetchResult.Found -> {
        store.saveCachedRelease(fetch.release)
        fetch.release to "Latest official release: ${fetch.release.latestVersionName}"
    }
    GithubReleaseFetchResult.NotModified -> {
        null to "Up to date (${cached?.latestVersionName ?: installedVersion})."
    }
    GithubReleaseFetchResult.RateLimited -> null to "GitHub rate limit reached. Try again later."
    is GithubReleaseFetchResult.Unavailable -> null to "Could not reach official release feed (${fetch.reason})."
}

private fun startEmulatorUpdate(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    entry: EmulatorReleaseEntry,
    cached: CachedEmulatorRelease?,
    installedCert: String?,
    onBusy: (Boolean) -> Unit,
    onStatus: (String) -> Unit,
) {
    val playManaged = entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY ||
        (installedCert != null && installedCert.lowercase() in entry.playStoreCertSha256Allowlist)
    if (playManaged) {
        openExternalUri(context, "https://play.google.com/store/apps/details?id=${entry.packageName}")
        onStatus("Opened Google Play to preserve your saves.")
    } else if (cached == null || cached.downloadUrl.isBlank()) {
        openExternalUri(context, entry.officialPageUrl)
        onStatus("Opened official release page.")
    } else if (!context.packageManager.canRequestPackageInstalls()) {
        openExternalUri(context, "package:${context.packageName}", Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        onStatus("Allow 'Install unknown apps' for Goldenage Retro, then tap Update now again.")
    } else {
        onBusy(true)
        onStatus("Downloading & verifying signature...")
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, cached.downloadUrl)
            }
            onStatus(msg)
            onBusy(false)
        }
    }
}
