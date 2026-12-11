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
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Calm per-emulator management dialog in the Emulators Hub (INV-913, INV-915, INV-916, INV-918):
 * - Reapply controller mappings or 1-click Restore from SHA-256 backup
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
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val spec = remember(item.packageName) { EmulatorMappingProfiles.specForPackage(item.packageName) }
    val catalogEntry = remember(item.packageName) { EmulatorUpdateCatalog.entryForPackage(item.packageName) }
    val installedVersion = remember(item.packageName) { readInstalledVersion(context, item.packageName) }
    val installedCert = remember(item.packageName) {
        EmulatorPackageInstaller.installedCertSha256(context, item.packageName)
    }
    var record by remember(item.packageName) { mutableStateOf(store.recordFor(item.packageName)) }
    var cached by remember(item.packageName) { mutableStateOf(store.cachedRelease(item.packageName)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val activeSpec = spec ?: return@rememberLauncherForActivityResult
        if (res.resultCode != Activity.RESULT_OK) {
            status = "Folder access cancelled."
            return@rememberLauncherForActivityResult
        }
        val uri = res.data?.data ?: return@rememberLauncherForActivityResult
        val flags = (res.data?.flags ?: 0) and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
        }
        store.saveSafTreeUri(activeSpec.packageName, uri.toString())
        val updated = reapplyControlsWithBackup(context, store, activeSpec, uri)
        record = store.recordFor(item.packageName)
        status = updated
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Box(Modifier.widthIn(max = 560.dp).padding(horizontal = 24.dp)) {
            Panel(theme) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                Copy(
                    stringResource(R.string.emulators_hub_manage_title, item.label),
                    theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700,
                )
                if (status.isNotEmpty()) {
                    Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS)
                }
                ControlsSection(
                theme = theme,
                spec = spec,
                record = record,
                busy = busy,
                onReapply = {
                    val activeSpec = spec ?: return@ControlsSection
                    val savedTree = store.savedSafTreeUri(activeSpec.packageName)?.let(Uri::parse)
                    if (savedTree != null && hasPersistedTree(context, savedTree)) {
                        status = reapplyControlsWithBackup(context, store, activeSpec, savedTree)
                        record = store.recordFor(item.packageName)
                    } else {
                        safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(activeSpec))
                    }
                },
                onRestore = {
                    val activeSpec = spec ?: return@ControlsSection
                    val savedTree = store.savedSafTreeUri(activeSpec.packageName)?.let(Uri::parse)
                    val backupPath = record.lastBackupRelPath
                    status = if (savedTree != null && !backupPath.isNullOrBlank()) {
                        try {
                            val ok = EmulatorSafVault.rollbackFromBackup(context, savedTree, activeSpec, backupPath)
                            if (ok) "Restored your original controls from backup." else "Backup file not found."
                        } catch (e: Exception) {
                            "Restore failed: ${e.message ?: "storage error"}"
                        }
                    } else {
                        "Grant folder access first to restore backup."
                    }
                },
            )
            UpdatesSection(
                theme = theme,
                entry = catalogEntry,
                installedVersion = installedVersion,
                installedCert = installedCert,
                record = record,
                cached = cached,
                busy = busy,
                onCheck = {
                    val activeEntry = catalogEntry ?: return@UpdatesSection
                    busy = true
                    status = "Checking official release..."
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            EmulatorUpdateCatalog.fetchLatestGithubRelease(activeEntry, cached?.etag)
                        }
                        if (result != null) {
                            store.saveCachedRelease(result)
                            cached = result
                            status = "Latest official release: ${result.latestVersionName}"
                        } else {
                            status = if (cached != null) "Up to date (cached: ${cached?.latestVersionName})."
                            else "Could not reach official release feed."
                        }
                        busy = false
                    }
                },
                onUpdate = {
                    val activeEntry = catalogEntry ?: return@UpdatesSection
                    val rel = cached
                    val playManaged = activeEntry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY ||
                        (installedCert != null &&
                            installedCert.lowercase() in activeEntry.playStoreCertSha256Allowlist)
                    if (playManaged) {
                        openExternalUri(context, "https://play.google.com/store/apps/details?id=${activeEntry.packageName}")
                        status = "Opened Google Play to preserve your saves."
                    } else if (rel == null || rel.downloadUrl.isBlank()) {
                        openExternalUri(context, activeEntry.officialPageUrl)
                        status = "Opened official release page."
                    } else if (!context.packageManager.canRequestPackageInstalls()) {
                        openExternalUri(context, "package:${context.packageName}", Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        status = "Allow 'Install unknown apps' for Goldenage Retro, then tap Update now again."
                    } else {
                        busy = true
                        status = "Downloading & verifying signature..."
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) {
                                downloadAndInstallVerified(context, activeEntry, rel.downloadUrl)
                            }
                            status = msg
                            busy = false
                        }
                    }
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
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
            }
        }
    }
}

@Composable
private fun ControlsSection(
    theme: Theme,
    spec: EmulatorMappingSpec?,
    record: EmulatorAutomationRecord,
    busy: Boolean,
    onReapply: () -> Unit,
    onRestore: () -> Unit,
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
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!busy) {
            Action(stringResource(R.string.emulators_hub_controls_reapply), theme, compact = true, action = onReapply)
            if (!record.lastBackupRelPath.isNullOrBlank()) {
                Action(stringResource(R.string.emulators_hub_controls_restore), theme, compact = true, action = onRestore)
            }
        }
    }
}

@Composable
private fun UpdatesSection(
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
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

private fun reapplyControlsWithBackup(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    treeUri: Uri,
): String = try {
    val pad = AndroidControllerProbe.detectAndMatchPrimary(context)?.controller
    val sec = EmulatorMappingProfiles.generateProfile(spec, pad, ControllerFaceLayout.NINTENDO, isSecondary = true)
    val act = EmulatorMappingProfiles.generateProfile(spec, pad, ControllerFaceLayout.NINTENDO, isSecondary = false)
    val receipt = EmulatorSafVault.applyAndMakeDefaultWithBackup(context, treeUri, spec, sec, act)
    val installTime = try {
        context.packageManager.getPackageInfo(spec.packageName, 0).firstInstallTime
    } catch (_: Exception) {
        0L
    }
    val existing = store.recordFor(spec.packageName)
    store.saveRecord(
        existing.copy(
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedFirstInstallTime = installTime,
            mappedControllerKey = pad?.name ?: "generic",
            lastBackupRelPath = receipt.backupRelPath ?: existing.lastBackupRelPath,
        )
    )
    "Applied ${spec.label} controls (previous config backed up)."
} catch (e: Exception) {
    "Could not apply controls: ${e.message ?: "storage error"}"
}

private fun downloadAndInstallVerified(
    context: Context,
    entry: EmulatorReleaseEntry,
    downloadUrl: String,
): String {
    if (!downloadUrl.startsWith("https://")) return "Refused non-HTTPS download URL."
    val tempFile = File(context.cacheDir, "emu_update_${entry.id}.apk")
    val conn = (URL(downloadUrl).openConnection() as? HttpURLConnection) ?: return "Unable to open download connection."
    return try {
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "GoldenageRetro-UpdateDownload")
        if (conn.responseCode != HttpURLConnection.HTTP_OK) return "Download failed (HTTP ${conn.responseCode})."
        val digest = MessageDigest.getInstance("SHA-256")
        conn.inputStream.use { input ->
            FileOutputStream(tempFile).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        when (val result = EmulatorPackageInstaller.startVerifiedInstall(context, entry, tempFile, sha)) {
            is EmulatorPackageInstaller.Result.Committed -> "Verified! Confirm Android's install prompt."
            is EmulatorPackageInstaller.Result.Blocked -> result.reason
        }
    } catch (e: Exception) {
        "Update failed: ${e.message ?: "network error"}"
    } finally {
        conn.disconnect()
        tempFile.delete()
    }
}

private fun readInstalledVersion(context: Context, packageName: String): String = try {
    context.packageManager.getPackageInfo(packageName, 0).versionName ?: "installed"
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
