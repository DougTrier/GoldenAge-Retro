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
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ApkDownloadProgressBanner
import com.goldenageretro.launcher.apps.InlineDialogFrame
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.ControllerAction
import com.goldenageretro.launcher.controls.ControllerDelivery
import com.goldenageretro.launcher.controls.ControllerDestinations
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.ControllerReview
import com.goldenageretro.launcher.controls.ReviewControls
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.rememberControllerPickerHint
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.setup.activeProfileReceipt
import com.goldenageretro.launcher.setup.controllerPickerHelp
import com.goldenageretro.launcher.setup.hasPersistedControlsAccess
import com.goldenageretro.launcher.setup.tryOpenSetupPicker
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.ControlsOperation
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.ControllerLayoutChoice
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
import com.goldenageretro.launcher.update.confirmedRelease
import com.goldenageretro.launcher.update.isNewerThan
import com.goldenageretro.launcher.update.tryOpenUpdateLink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep a temporary picker result only for this visible review. Dismissing it retains no new grant. */
private data class ControlsConfirmation(val snapshot: ControllerReview, val picked: Intent?, val pickerKey: String?)

/** Restore the original target with the picker. A new package scan must never retarget its result. */
internal data class ManageControlsPicker(
    val packageName: String,
    val installedAt: Long,
    val action: ControllerAction,
    val layoutKey: String?,
) {
    companion object {
        val Saver = listSaver<ManageControlsPicker?, Any>(
            save = { request ->
                if (request == null) emptyList()
                else listOf(request.packageName, request.installedAt, request.action.name, request.layoutKey.orEmpty())
            },
            restore = { saved ->
                val pkg = saved.getOrNull(0) as? String
                val time = saved.getOrNull(1) as? Long
                val action = ControllerAction.entries.singleOrNull { it.name == saved.getOrNull(2) }
                val key = saved.getOrNull(3) as? String
                if (pkg.isNullOrBlank() || time == null || time <= 0L || action == null || key == null) null
                else ManageControlsPicker(pkg, time, action, key.ifEmpty { null })
            },
        )
    }
}

private data class ManageInstallation(
    val installedAt: Long, val version: String, val cert: String?, val controlsAvailable: Boolean,
)

@Composable
private fun rememberManageInstallation(
    context: Context, store: DeviceSetupStore, pkg: String, spec: EmulatorMappingSpec?, refresh: Int,
): ManageInstallation? {
    var installation by remember(pkg, refresh) { mutableStateOf<ManageInstallation?>(null) }
    LaunchedEffect(pkg, refresh) {
        installation = withContext(Dispatchers.IO) {
            val info = readInstalledInfo(context, pkg)
            val version = info?.versionName.orEmpty()
            val time = info?.takeIf { it.packageName == pkg && it.applicationInfo?.enabled == true }?.firstInstallTime
            ManageInstallation(time ?: 0L, version, EmulatorPackageInstaller.installedCertSha256(context, pkg),
                spec == null || controlsAvailableForEdition(context, store, spec, version, time))
        }
    }
    return installation
}

/**
 * Calm per-emulator management dialog in the Emulators Hub (INV-913, INV-915, INV-916, INV-918):
 * - Reapply active controls, update just the extra profile, or review a restore from backup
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
    val resources = LocalResources.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    val spec = remember(item.packageName) { EmulatorMappingProfiles.includingRestore(item.packageName) }
    val catalogEntry = remember(item.packageName) { EmulatorUpdateCatalog.entryForPackage(item.packageName) }
    var versionTick by remember(item.packageName) { mutableIntStateOf(0) }
    ObservePackageChanges { versionTick++ }
    val pickerHint = rememberControllerPickerHint(spec, versionTick)
    val installation = rememberManageInstallation(context, store, item.packageName, spec, versionTick)
    val installedVersion = installation?.version
    val controlsAvailable = installation?.controlsAvailable ?: (spec?.providerAuthority == null)
    var record by remember(item.packageName) { mutableStateOf(store.recordFor(item.packageName)) }
    var cached by remember(item.packageName) { mutableStateOf(store.cachedRelease(item.packageName)) }
    var busy by remember(item.packageName) { mutableStateOf(false) }
    var status by remember(item.packageName) { mutableStateOf("") }
    var review by remember(item.packageName) { mutableStateOf<ControlsConfirmation?>(null) }
    val scroll = rememberScrollState()
    LaunchedEffect(status, review) { if (status.isNotEmpty() || review != null) scroll.scrollTo(0) }
    LaunchedEffect(spec) {
        if (spec != null && record.controlsPending) {
            record = withContext(Dispatchers.IO) {
                try {
                    ControllerDelivery.recover(context, store, spec)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    store.recordFor(spec.packageName)
                }
            }
        }
    }

    ObserveEmulatorInstallEvent(
        installEvent = installEvent,
        expectedEntryId = catalogEntry?.id,
        activity = activity,
        context = context,
        onInstalled = { label ->
            status = resources.getString(R.string.manage_emulator_updated, label)
            busy = false
            versionTick++
        },
        onFailed = { reason ->
            status = reason
            busy = false
        },
        onError = { status = it; busy = false },
    )

    var pending by rememberSaveable(item.packageName, stateSaver = ManageControlsPicker.Saver) {
        mutableStateOf<ManageControlsPicker?>(null)
    }
    fun runControls(action: ControllerAction, installedAt: Long, picked: Intent?, key: String?,
        approval: ControllerReview? = null, askForFolder: (String?) -> Unit = {}) {
        val activeSpec = spec ?: return
        if (busy || pending != null) return
        busy = true
        review = null
        status = resources.getString(R.string.device_setup_working)
        scope.launch {
            try {
                var nextReview: String? = null
                val feedback = withContext(Dispatchers.IO) {
                    manageControls(context, store, activeSpec, action, picked, installedAt, approval, key) {
                        nextReview = it
                    }
                }
                if (feedback == null) askForFolder(nextReview) else status = feedback
            } catch (change: ReviewControls) {
                review = ControlsConfirmation(change.review, picked, key)
                status = ""
            } finally {
                record = store.recordFor(item.packageName)
                busy = false
            }
        }
    }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val request = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (request.packageName != item.packageName) {
            status = resources.getString(R.string.launch264_installation_changed)
        } else if (res.resultCode == Activity.RESULT_OK && res.data?.data != null) {
            runControls(request.action, request.installedAt, res.data, request.layoutKey)
        } else {
            status = resources.getString(R.string.emulators_hub_folder_cancelled)
        }
    }

    fun requestControls(action: ControllerAction, approval: ControlsConfirmation? = null) {
        val activeSpec = spec ?: return
        if (review !== approval) return
        val time = approval?.snapshot?.installedAt ?: installation?.installedAt ?: return
        runControls(action, time, approval?.picked, approval?.pickerKey, approval?.snapshot) { key ->
            pending = ManageControlsPicker(activeSpec.packageName, time, action, key)
            val opened = tryOpenSetupPicker {
                safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(activeSpec, pickerHint))
            }
            if (!opened) {
                pending = null
                status = resources.getString(R.string.device_setup_picker_unavailable)
            }
        }
    }

    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 600.dp, heightFraction = 0.88f) { initialFocus ->
        ManageHeading(theme, initialFocus, onDismiss)
        val activeProgress = downloadProgress?.takeIf { it.entryId == catalogEntry?.id }
        if (activeProgress != null) {
            ApkDownloadProgressBanner(theme, activeProgress)
        }
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ManageFeedback(theme, item, status)
            val confirmation = review
            val prompt = confirmation?.snapshot
            if (prompt != null) {
                ControllerReviewActions(theme, prompt.action, onCancel = {
                    review = null
                    status = resources.getString(R.string.device_setup_controls_kept)
                }, onConfirm = { requestControls(prompt.action, confirmation) }, destination = prompt.destination,
                    fileLabel = prompt.pspFileLabel())
                return@Column
            }
            ControlsSectionCard(
                theme = theme,
                spec = spec.takeIf { controlsAvailable },
                oldDolphin = spec?.id == "dolphin" && installedVersion != null && !controlsAvailable,
                record = record,
                installedAt = installation?.installedAt,
                busy = busy || installation == null || pending != null,
                onAction = { requestControls(it) },
            )
            UpdatesSectionCard(
                theme = theme,
                entry = catalogEntry,
                installedVersion = installedVersion,
                installedCert = installation?.cert,
                record = record,
                cached = cached,
                busy = busy,
                onCheck = {
                    val version = installedVersion?.takeIf { it.isNotBlank() } ?: return@UpdatesSectionCard
                    val activeEntry = catalogEntry ?: return@UpdatesSectionCard
                    busy = true
                    status = resources.getString(R.string.manage_emulator_check)
                    scope.launch {
                        val (nextCached, msg) = withContext(Dispatchers.IO) {
                            checkEmulatorUpdate(context, store, activeEntry, cached, version)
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
                        installedCert = installation?.cert,
                        onBusy = { busy = it },
                        onStatus = { status = it },
                    )
                },
                onTogglePolicy = {
                    if (busy || pending != null) return@UpdatesSectionCard
                    busy = true
                    scope.launch {
                        val saved = saveUpdatePreference(store, item.packageName, record.updatePolicy)
                        if (saved != null) record = saved
                        status = if (saved != null) "" else resources.getString(R.string.manage_emulator_policy_failed)
                        busy = false
                    }
                },
            )
        }
    }
}

/** Existing saved grants can still be used for recovery, even if a new folder picker would omit this build. */
internal fun controlsAvailableForEdition(context: Context, store: DeviceSetupStore, spec: EmulatorMappingSpec,
    version: String, installedAt: Long? = null): Boolean {
    if (spec.providerAuthority == null) return true
    if (!EmulatorMappingProfiles.hasExportedDocumentsProvider(context, spec)) return false
    if (EmulatorMappingProfiles.canRequestControllerTree(spec, version)) return true
    val uri = store.savedSafTreeUri(spec.packageName)?.toUri() ?: return false
    val time = installedAt ?: store.firstInstallTime(spec.packageName)
    val record = store.recordFor(spec.packageName)
    val canRestore = record.lastBackupRelPath != null || record.lastEditedBackupRelPath != null
    if (!DeviceSetupDecisions.controlsBelongTo(record, time, restore = canRestore)) return false
    return uri.scheme == "content" && uri.authority == spec.providerAuthority && DocumentsContract.isTreeUri(uri) &&
        ControllerDestinations.acceptsRoot(spec, DocumentsContract.getTreeDocumentId(uri)) &&
        context.hasPersistedControlsAccess(uri)
}

/** Keep the last confirmed preference visible if Android did not acknowledge the write. */
internal suspend fun saveUpdatePreference(store: DeviceSetupStore, packageName: String,
    shown: PreLaunchUpdatePolicy): EmulatorAutomationRecord? = withContext(Dispatchers.IO) {
    val next = if (shown == PreLaunchUpdatePolicy.ASK) {
        PreLaunchUpdatePolicy.DONT_ASK_AGAIN
    } else PreLaunchUpdatePolicy.ASK
    try {
        store.updateRecord(packageName) {
            it.copy(updatePolicy = next, dismissedUpdateVersion = null)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

@Composable
private fun ManageHeading(theme: Theme, initialFocus: FocusRequester, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Copy(stringResource(R.string.controls_manage_heading), theme, MetricRole.HEAD, ColorRole.ACCENT,
                weight = 700, scale = 0.90f)
        }
        Action(stringResource(R.string.view_close), theme, Modifier.focusRequester(initialFocus),
            compact = true, action = onDismiss)
    }
}

@Composable
private fun ManageFeedback(theme: Theme, item: InstalledEmulatorSummary, status: String) {
    Copy(
        stringResource(R.string.emulators_hub_manage_title, item.label),
        theme, MetricRole.BODY, ColorRole.TEXT, weight = 700,
    )
    Copy(item.packageName, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.76f)
    if (status.isNotEmpty()) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.84f)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControlsSectionCard(
    theme: Theme,
    spec: EmulatorMappingSpec?,
    record: EmulatorAutomationRecord,
    installedAt: Long?,
    busy: Boolean,
    oldDolphin: Boolean = false,
    onAction: (ControllerAction) -> Unit,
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
            val hint = if (oldDolphin) R.string.controls_dolphin_older else R.string.controls_own_settings
            Copy(stringResource(hint), theme, MetricRole.CAPTION, ColorRole.MUTED)
            return
        }
        val supported = EmulatorMappingProfiles.specForPackage(spec.packageName) != null
        if (supported) {
            Copy(stringResource(controllerPickerHelp(spec), spec.label), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        if (spec.id == "dolphin") {
            Copy(stringResource(R.string.controls_dolphin_scope), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        val confirmed = installedAt != null && DeviceSetupDecisions.controlsBelongTo(record, installedAt)
        val stateLine = if (!supported) {
            stringResource(R.string.controls_own_settings)
        } else if (record.controlsPending) {
            stringResource(R.string.controls_pending)
        } else if (installedAt == null) {
            stringResource(R.string.manage_emulator_looking_up)
        } else if (installedAt <= 0L) {
            stringResource(R.string.launch264_installation_changed)
        } else if (!confirmed && (record.controlsNeedFolderChoice || record.mappedSecondaryOnly ||
                record.mappingStatus == EmulatorMappingStatus.MAPPED)) {
            stringResource(R.string.controls_reselect_folder)
        } else when (record.mappingStatus) {
            EmulatorMappingStatus.MAPPED -> if (record.mappedSecondaryOnly) {
                stringResource(R.string.emulators_hub_secondary_only)
            } else stringResource(R.string.controls_mapped, record.mappedControllerKey.ifBlank {
                stringResource(R.string.device_setup_controller)
            })
            EmulatorMappingStatus.DONT_ASK_AGAIN -> stringResource(R.string.controls_manual)
            EmulatorMappingStatus.NEVER_PROMPTED -> stringResource(R.string.controls_unconfigured)
        }
        Copy(stateLine, theme, MetricRole.CAPTION, ColorRole.MUTED)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!busy && installedAt != null && installedAt > 0L) {
                val mapped = confirmed && record.mappingStatus == EmulatorMappingStatus.MAPPED
                if (supported && !record.mappedSecondaryOnly) {
                    val apply = if (mapped) R.string.emulators_hub_controls_reapply else R.string.controls_apply
                    Action(stringResource(apply), theme, compact = true) {
                        onAction(ControllerAction.APPLY)
                    }
                } else if (supported && mapped && !record.controlsPending && record.secondarySha256 != null) {
                    Action(stringResource(R.string.controls_activate_extra), theme, compact = true) {
                        onAction(ControllerAction.ACTIVATE)
                    }
                }
                if (supported) {
                    val extra = if (mapped) R.string.controls_update_extra else R.string.controls_save_extra
                    Action(stringResource(extra), theme, compact = true) {
                        onAction(ControllerAction.SECONDARY)
                    }
                }
                if (!record.lastBackupRelPath.isNullOrBlank()) {
                    Action(stringResource(R.string.controls_restore_original), theme, compact = true) {
                        onAction(ControllerAction.ORIGINAL)
                    }
                }
                if (!record.lastEditedBackupRelPath.isNullOrBlank()) {
                    Action(stringResource(R.string.controls_restore_edits), theme, compact = true) {
                        onAction(ControllerAction.LATEST)
                    }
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
    installedVersion: String?,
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
        val version = when {
            installedVersion == null -> stringResource(R.string.manage_emulator_looking_up)
            installedVersion.isBlank() -> stringResource(R.string.manage_emulator_no_version)
            else -> installedVersion
        }
        val installed = stringResource(R.string.manage_emulator_installed, version)
        if (entry == null || installedVersion == null) {
            Copy(installed, theme, MetricRole.CAPTION, ColorRole.MUTED)
            return
        }
        val playManaged = entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY ||
            (installedCert != null && installedCert.lowercase() in entry.playStoreCertSha256Allowlist)
        val updateAvailable = installedVersion.isNotBlank() && cached?.isNewerThan(installedVersion) == true
        val versionLine = if (cached != null) {
            stringResource(R.string.manage_emulator_versions, version, cached.latestVersionName)
        } else installed
        Copy(versionLine, theme, MetricRole.CAPTION, if (updateAvailable) ColorRole.FOCUS else ColorRole.MUTED)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!busy) {
                if (entry.releaseApiUrl != null && installedVersion.isNotBlank()) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControllerReviewActions(
    theme: Theme, action: ControllerAction, onCancel: () -> Unit, onConfirm: () -> Unit,
    destination: EmulatorMappingSpec? = null,
    fileLabel: String? = null,
) {
    val psp = destination != null && EmulatorMappingProfiles.isPpsspp(destination.id)
    val message = when (action) {
        ControllerAction.APPLY, ControllerAction.ACTIVATE -> when {
            psp -> R.string.controls_confirm_ppsspp
            action == ControllerAction.APPLY -> R.string.controls_confirm_replace
            else -> R.string.controls_confirm_activate
        }
        ControllerAction.SECONDARY -> R.string.controls_confirm_secondary
        ControllerAction.ORIGINAL -> R.string.controls_confirm_original
        ControllerAction.LATEST -> R.string.controls_confirm_edits
    }
    val confirm = when (action) {
        ControllerAction.ORIGINAL -> R.string.controls_restore_original
        ControllerAction.LATEST -> R.string.controls_restore_edits
        ControllerAction.SECONDARY -> R.string.controls_update_extra
        ControllerAction.APPLY, ControllerAction.ACTIVATE -> R.string.controls_back_up_apply
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Copy(stringResource(message), theme, MetricRole.BODY, ColorRole.TEXT)
        if (psp && fileLabel != null) Copy(fileLabel, theme, MetricRole.CAPTION, ColorRole.TEXT)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Action(stringResource(R.string.device_setup_keep_profile), theme, compact = true, action = onCancel)
            Action(stringResource(confirm), theme, compact = true, action = onConfirm)
        }
    }
}

/** A request to change only the extra profile stays scoped to it, even before the first saved mapping. */
internal fun requestedControlsOperation(
    record: EmulatorAutomationRecord,
    request: ControllerAction,
    savedTree: String?,
    selectedTree: String?,
    hasSavedAccess: Boolean,
    expectedInstalledAt: Long,
): ControlsOperation {
    val restore = request == ControllerAction.ORIGINAL || request == ControllerAction.LATEST
    val canReuse = hasSavedAccess && DeviceSetupDecisions.controlsBelongTo(record, expectedInstalledAt, restore)
    val operation = DeviceSetupDecisions.controlsOperation(record, restore, savedTree, selectedTree, canReuse)
    return when {
        request == ControllerAction.SECONDARY && operation == ControlsOperation.APPLY -> ControlsOperation.SECONDARY
        request == ControllerAction.ACTIVATE && selectedTree != null && selectedTree != savedTree ->
            ControlsOperation.WRONG_FOLDER
        request == ControllerAction.ACTIVATE && operation == ControlsOperation.SECONDARY -> ControlsOperation.APPLY
        else -> operation
    }
}

/** A null result requests a fresh tree grant for this same action. Runs on the I/O dispatcher. */
internal fun manageControls(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    request: ControllerAction,
    picked: Intent?,
    expectedInstalledAt: Long,
    approval: ControllerReview? = null,
    pickerReview: String? = null,
    onPickLayout: (String) -> Unit = {},
): String? {
    val changed = context.getString(R.string.launch264_installation_changed)
    if (approval != null && (approval.installedAt != expectedInstalledAt ||
            approval.destination.packageName != spec.packageName || approval.action != request)) return changed
    try {
        store.requireInstallation(spec.packageName, expectedInstalledAt)
    } catch (_: DeviceSetupStore.InstallationChanged) {
        return changed
    } catch (_: SecurityException) {
        return changed
    }
    val saved = store.savedSafTreeUri(spec.packageName)?.toUri()
    val record = store.recordFor(spec.packageName)
    val restore = request == ControllerAction.ORIGINAL || request == ControllerAction.LATEST
    if (picked != null && picked.data == null) return context.getString(R.string.emulators_hub_folder_cancelled)
    val confirmed = DeviceSetupDecisions.controlsBelongTo(record, expectedInstalledAt, restore)
    if (approval != null && picked == null && !confirmed) return changed
    val selected = picked?.data ?: approval?.tree?.takeIf { context.hasPersistedControlsAccess(it) }
    if (request == ControllerAction.ACTIVATE && (saved == null || !record.mappedSecondaryOnly ||
            !confirmed || record.controlsPending || record.mappingStatus != EmulatorMappingStatus.MAPPED)) {
        return context.getString(R.string.controls_extra_changed)
    }
    val action = requestedControlsOperation(
        record, request, saved?.toString(), selected?.toString(),
        hasSavedAccess = saved != null && context.hasPersistedControlsAccess(saved),
        expectedInstalledAt = expectedInstalledAt,
    )
    if (action == ControlsOperation.NO_BACKUP) return context.getString(R.string.emulators_hub_no_backup)
    if (action == ControlsOperation.WRONG_FOLDER) return context.getString(
        if (request == ControllerAction.ACTIVATE) R.string.controls_extra_folder
        else R.string.emulators_hub_backup_folder,
    )
    return try {
        val choice = if (restore) null else {
            store.controllerLayout(AndroidControllerProbe.detectAndMatchPrimary(context))
        }
        if (action == ControlsOperation.PICK_FOLDER) {
            if (choice != null) ControllerPad.requireCompatible(spec, choice.pad)
            if (choice != null) onPickLayout(choice.reviewKey())
            return null
        }
        val tree = selected ?: saved ?: return null
        if (picked != null) choice?.requireReviewed(pickerReview)
        if (action == ControlsOperation.RESTORE) {
            val restored = ControllerDelivery.restore(
                context, store, spec, tree, request == ControllerAction.LATEST, approval, picked?.flags,
                expectedInstalledAt = expectedInstalledAt,
            )
            if (restored) {
                val feedback = context.getString(
                    if (request == ControllerAction.LATEST) R.string.controls_edits_restored
                    else R.string.emulators_hub_controls_restored,
                )
                restoreGuidance(context, spec, tree, feedback)
            } else {
                context.getString(R.string.emulators_hub_no_backup)
            }
        } else {
            val secondaryOnly = action == ControlsOperation.SECONDARY
            if (secondaryOnly != (request == ControllerAction.SECONDARY)) {
                return context.getString(R.string.controls_check_again)
            }
            reapplyControls(context, store, spec, tree, request, approval, checkNotNull(choice), picked?.flags,
                expectedInstalledAt)
        }
    } catch (_: DeviceSetupStore.InstallationChanged) {
        changed
    } catch (_: ControllerDelivery.ChangedExtra) {
        context.getString(R.string.controls_extra_changed)
    } catch (old: ControllerDelivery.LegacyProfileConflict) {
        context.getString(R.string.controls_legacy_conflict, old.relativePath)
    } catch (missing: ControllerPad.Unavailable) {
        context.getString(missing.guidance)
    } catch (_: EmulatorSafVault.MissingProfileFolder) {
        context.getString(controllerPickerHelp(spec), spec.label)
    } catch (change: ReviewControls) {
        throw change
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        context.getString(when {
            approval != null -> R.string.controls_check_again
            restore -> R.string.emulators_hub_restore_failed
            else -> R.string.device_setup_write_failed
        })
    }
}

/** Restoring an original must remain possible even if an older live copy is still present. */
private fun restoreGuidance(context: Context, spec: EmulatorMappingSpec, tree: Uri, feedback: String): String {
    if (!ControllerDestinations.retroArch(spec)) return feedback
    val legacy = try {
        EmulatorSafVault.inspectSecondary(context, tree, spec).primaryExists
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }
    if (!legacy) return feedback
    return context.getString(R.string.controls_legacy_restore, feedback, spec.secondaryRelPath.joinToString("/"))
}

private fun reapplyControls(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    treeUri: Uri,
    request: ControllerAction,
    approval: ControllerReview?,
    choice: ControllerLayoutChoice,
    pickedFlags: Int?,
    expectedInstalledAt: Long,
): String {
    val secondaryOnly = request == ControllerAction.SECONDARY
    val receipt = ControllerDelivery.apply(
        context, store, spec, treeUri, choice.pad, choice.layout, secondaryOnly, approval = approval,
        activateExtra = request == ControllerAction.ACTIVATE, pickedFlags = pickedFlags,
        expectedInstalledAt = expectedInstalledAt,
    )
    val message = if (secondaryOnly) R.string.device_setup_controls_added else {
        activeProfileReceipt(spec, backedUp = receipt.backupRelPath != null)
    }
    return context.getString(message, spec.label)
}

private fun readInstalledInfo(context: Context, packageName: String): PackageInfo? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        // PackageInfoFlags requires Android 13.
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(packageName, 0)
    }
} catch (_: Exception) {
    null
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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(installEvent, expectedEntryId, lifecycle, activity, context) {
        val ev = installEvent ?: return@LaunchedEffect
        val expectedId = expectedEntryId ?: return@LaunchedEffect
        if (ev.entryId != expectedId) return@LaunchedEffect
        when (ev) {
            is EmulatorInstallEvent.Confirming -> {
                if (ev.retryRequired) {
                    onError(context.getString(R.string.manage_emulator_install_failed))
                } else EmulatorPackageInstaller.showPrompt(lifecycle, ev) { prompt ->
                    if (activity != null) activity.startActivity(prompt)
                    else context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            is EmulatorInstallEvent.Installed -> {
                onInstalled(ev.label)
                EmulatorPackageInstaller.clearEvent(ev)
            }
            is EmulatorInstallEvent.Failed -> {
                onFailed(context.getString(ev.reason, ev.label))
                EmulatorPackageInstaller.clearEvent(ev)
            }
        }
    }
}

private fun checkEmulatorUpdate(
    context: Context,
    store: DeviceSetupStore,
    entry: EmulatorReleaseEntry,
    cached: CachedEmulatorRelease?,
    installedVersion: String,
): Pair<CachedEmulatorRelease?, String> {
    val fetch = EmulatorUpdateCatalog.fetchLatestGithubReleaseStatus(entry, cached?.etag)
    val latest = fetch.confirmedRelease(cached)
    if (fetch is GithubReleaseFetchResult.Found) store.saveCachedRelease(fetch.release)
    val message = when {
        fetch == GithubReleaseFetchResult.RateLimited -> context.getString(R.string.update495_reason_rate_limited)
        latest == null -> context.getString(R.string.emulator_catalog_request_failed, entry.label)
        latest.isNewerThan(installedVersion) ->
            context.getString(R.string.update495_available, latest.latestVersionName, installedVersion)
        else -> context.getString(R.string.update495_up_to_date, installedVersion)
    }
    return latest to message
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
    if (playManaged || cached == null || cached.downloadUrl.isBlank()) {
        val url = if (playManaged) "https://play.google.com/store/apps/details?id=${entry.packageName}"
        else entry.officialPageUrl
        val opened = url.startsWith("https://") && tryOpenUpdateLink {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, url.toUri())
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        val message = if (opened) R.string.emulator_catalog_page_opened else R.string.emulator_catalog_page_failed
        onStatus(context.getString(message, entry.label))
    } else if (!context.packageManager.canRequestPackageInstalls()) {
        val opened = tryOpenUpdateLink {
            val settings = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri(),
            )
            context.startActivity(settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val message = if (opened) R.string.emulator_catalog_permission else R.string.emulator_catalog_permission_failed
        onStatus(context.getString(message))
    } else {
        onBusy(true)
        onStatus(context.getString(R.string.manage_emulator_download))
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, cached.downloadUrl)
            }
            onStatus(msg)
            onBusy(false)
        }
    }
}
