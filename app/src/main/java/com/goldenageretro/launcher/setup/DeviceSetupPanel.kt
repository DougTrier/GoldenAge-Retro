/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.ControllerClassifier
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.GamepadHintBar
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.ManualGlassCard
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafInspectResult
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.OnboardingStatus
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WizardStep { EMULATORS, CONTROLS, ROMS, BIOS, SCAN }

private data class PendingConflictState(
    val spec: EmulatorMappingSpec,
    val treeUri: Uri,
    val inspect: SafInspectResult,
)

/**
 * Calm, single-step 5-stage device setup wizard matching Goldenage Retro's native Midnight-Glass
 * `Panel(theme)` and `ScreenSetupPanel` design language (INV-20, INV-912, INV-914, INV-915, INV-917).
 *
 * Stages:
 *  1. Detected Emulators & optional check-to-install catalog
 *  2. Built-in controller detection, 1-button A/B confirmation & Tier 1 direct-jump SAF mapping
 *  3. Smart 1- or 2-drive ROMs / Games folder detection + manual browse
 *  4. Smart BIOS folder detection + manual browse
 *  5. Full non-destructive library scan
 */
@Composable
internal fun DeviceSetupPanel(
    theme: Theme,
    onOpenFolders: () -> Unit,
    onOpenBios: () -> Unit,
    onOpenEmulators: () -> Unit,
    onFinishToLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { DeviceSetupStore(context) }

    var stepName by rememberSaveable { mutableStateOf(WizardStep.EMULATORS.name) }
    val step = WizardStep.entries.firstOrNull { it.name == stepName } ?: WizardStep.EMULATORS
    var selectedLayoutName by rememberSaveable { mutableStateOf(ControllerFaceLayout.NINTENDO.name) }
    val selectedLayout = ControllerFaceLayout.entries.firstOrNull { it.name == selectedLayoutName }
        ?: ControllerFaceLayout.NINTENDO
    var layoutConfirmed by rememberSaveable { mutableStateOf(false) }
    var statusMessage by rememberSaveable { mutableStateOf("") }
    var checkedToInstall by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showAllCatalog by rememberSaveable { mutableStateOf(false) }
    var controlTargetIndex by rememberSaveable { mutableIntStateOf(0) }
    var pendingConflict by remember { mutableStateOf<PendingConflictState?>(null) }
    var storageSnapshot by remember { mutableStateOf<StorageDiscoverySnapshot?>(null) }

    val controllerMatch = remember { AndroidControllerProbe.detectAndMatchPrimary(context) }
    val installedCatalog = remember {
        EmulatorUpdateCatalog.ENTRIES.filter { isPackageInstalled(context, it.packageName) }
    }
    val missingCatalog = remember {
        EmulatorUpdateCatalog.ENTRIES.filterNot { isPackageInstalled(context, it.packageName) }
    }
    val tier1Targets = remember {
        EmulatorMappingProfiles.TIER_1_SPECS.filter {
            isPackageInstalled(context, it.packageName) &&
                EmulatorMappingProfiles.hasExportedDocumentsProvider(context, it)
        }
    }

    LaunchedEffect(Unit) {
        storageSnapshot = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context) }
    }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val spec = tier1Targets.getOrNull(controlTargetIndex) ?: return@rememberLauncherForActivityResult
        val outcome = handleSafGrantResult(
            context, store, spec, res.resultCode, res.data, controllerMatch?.controller, selectedLayout,
        )
        statusMessage = outcome.message
        pendingConflict = outcome.conflict
        if (outcome.advance) controlTargetIndex++
    }
    val scaffoldLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        if (uri != null) {
            scope.launch {
                val out = withContext(Dispatchers.IO) { DeviceFolderScaffolder.createMissingInSafTree(context, uri) }
                statusMessage = "Created ${out.created.size} missing platform folder(s); ${out.alreadyPresent.size} already present."
            }
        }
    }

    Column(
        Modifier.fillMaxSize().onPreviewKeyEvent { keyEvent ->
            if (step == WizardStep.CONTROLS && keyEvent.type == KeyEventType.KeyDown) {
                val detected = ControllerClassifier.layoutFromBottomButtonKeyCode(keyEvent.nativeKeyEvent.keyCode)
                if (detected != null) {
                    selectedLayoutName = detected.name
                    layoutConfirmed = true
                    statusMessage = "Confirmed ${if (detected == ControllerFaceLayout.XBOX) "Xbox" else "Nintendo"} layout."
                    return@onPreviewKeyEvent true
                }
            }
            false
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            ManualGlassCard(theme, Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ManualGlassBadge(theme, "STEP ${step.ordinal + 1} OF 5", accent = true)
                Copy(stringResource(R.string.device_setup_title), theme, MetricRole.TITLE)
            }
            if (statusMessage.isNotEmpty()) {
                Copy(statusMessage, theme, MetricRole.CAPTION, ColorRole.FOCUS)
            }
            when (step) {
                WizardStep.EMULATORS -> EmulatorsStepContent(
                    theme = theme,
                    installed = installedCatalog,
                    missing = missingCatalog,
                    checkedIds = checkedToInstall,
                    showAll = showAllCatalog,
                    onToggleId = { id ->
                        checkedToInstall = if (id in checkedToInstall) checkedToInstall - id else checkedToInstall + id
                    },
                    onToggleShowAll = { showAllCatalog = !showAllCatalog },
                    onInstallSelected = {
                        val first = missingCatalog.firstOrNull { it.id in checkedToInstall }
                        if (first != null) {
                            checkedToInstall = checkedToInstall - first.id
                            scope.launch {
                                statusMessage = "Preparing ${first.label}..."
                                statusMessage = withContext(Dispatchers.IO) { installOrOpenEmulator(context, store, first) }
                            }
                        }
                    },
                    onContinue = { stepName = WizardStep.CONTROLS.name },
                    onOpenHub = onOpenEmulators,
                )
                WizardStep.CONTROLS -> ControlsStepContent(
                    theme = theme,
                    controllerLabel = controllerMatch?.controller?.name ?: "Standard Controller",
                    needsProbe = controllerMatch?.needsBottomButtonProbe ?: true,
                    layout = selectedLayout,
                    layoutConfirmed = layoutConfirmed,
                    targets = tier1Targets,
                    targetIndex = controlTargetIndex,
                    conflict = pendingConflict,
                    onToggleLayout = {
                        val next = if (selectedLayout == ControllerFaceLayout.NINTENDO) {
                            ControllerFaceLayout.XBOX
                        } else {
                            ControllerFaceLayout.NINTENDO
                        }
                        selectedLayoutName = next.name
                        layoutConfirmed = true
                    },
                    onConnectCurrent = { spec -> safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(spec)) },
                    onSkipCurrent = {
                        skipCurrentTarget(store, tier1Targets.getOrNull(controlTargetIndex))
                        controlTargetIndex++
                    },
                    onResolveSecondaryOnly = { state ->
                        statusMessage = resolveConflictChoice(context, store, state, controllerMatch?.controller, selectedLayout, false)
                        pendingConflict = null; controlTargetIndex++
                    },
                    onResolveMakeDefault = { state ->
                        statusMessage = resolveConflictChoice(context, store, state, controllerMatch?.controller, selectedLayout, true)
                        pendingConflict = null; controlTargetIndex++
                    },
                    onCancelConflict = {
                        pendingConflict = null; statusMessage = "Kept your existing controls untouched."; controlTargetIndex++
                    },
                    onNext = { stepName = WizardStep.ROMS.name },
                )
                WizardStep.ROMS -> RomsStepContent(
                    theme, storageSnapshot, onOpenFolders,
                    onScaffoldMissing = { scaffoldLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) },
                    onNext = { stepName = WizardStep.BIOS.name },
                )
                WizardStep.BIOS -> BiosStepContent(theme, storageSnapshot, onOpenBios) { stepName = WizardStep.SCAN.name }
                WizardStep.SCAN -> ScanStepContent(
                    theme, Build.MODEL,
                    onFinish = { store.setOnboardingStatus(OnboardingStatus.COMPLETED); onFinishToLibrary() },
                    onSkip = { store.setOnboardingStatus(OnboardingStatus.DISMISSED); onFinishToLibrary() },
                )
            }
            }
            }
        }
        GamepadHintBar(theme, stringResource(R.string.hint_manual_bar))
    }
}

@Composable
private fun EmulatorsStepContent(
    theme: Theme,
    installed: List<EmulatorReleaseEntry>,
    missing: List<EmulatorReleaseEntry>,
    checkedIds: List<String>,
    showAll: Boolean,
    onToggleId: (String) -> Unit,
    onToggleShowAll: () -> Unit,
    onInstallSelected: () -> Unit,
    onContinue: () -> Unit,
    onOpenHub: () -> Unit,
) {
    val installedSummary = if (installed.isEmpty()) {
        "No supported emulators detected yet. Pick any systems you want to play below."
    } else {
        "Already installed (${installed.size}): ${installed.joinToString(", ") { it.label }}"
    }
    Copy(installedSummary, theme, MetricRole.BODY, ColorRole.TEXT)
    val visible = if (showAll) missing else missing.filter { it.starterPack }.ifEmpty { missing.take(4) }
    if (visible.isNotEmpty()) {
        Copy("Check any additional emulators you would like to install:", theme, MetricRole.CAPTION, ColorRole.MUTED)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (entry in visible) {
                val checked = entry.id in checkedIds
                val mark = if (checked) "✓" else "○"
                Action("$mark ${entry.label} (${entry.systemsSummary})", theme, compact = true, primary = checked) {
                    onToggleId(entry.id)
                }
            }
        }
        if (missing.size > visible.size) {
            Action(if (showAll) "Show fewer" else "Show all (${missing.size})", theme, compact = true) {
                onToggleShowAll()
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (checkedIds.isNotEmpty()) {
            Action("Install selected (${checkedIds.size})", theme, primary = true, compact = true, action = onInstallSelected)
        } else {
            Action("Continue to Controls", theme, primary = true, compact = true, action = onContinue)
        }
        Action("Open Emulators Hub", theme, compact = true, action = onOpenHub)
        Action("Skip", theme, compact = true, action = onContinue)
    }
}

@Composable
private fun ControlsStepContent(
    theme: Theme,
    controllerLabel: String,
    needsProbe: Boolean,
    layout: ControllerFaceLayout,
    layoutConfirmed: Boolean,
    targets: List<EmulatorMappingSpec>,
    targetIndex: Int,
    conflict: PendingConflictState?,
    onToggleLayout: () -> Unit,
    onConnectCurrent: (EmulatorMappingSpec) -> Unit,
    onSkipCurrent: () -> Unit,
    onResolveSecondaryOnly: (PendingConflictState) -> Unit,
    onResolveMakeDefault: (PendingConflictState) -> Unit,
    onCancelConflict: () -> Unit,
    onNext: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Copy("Controller: $controllerLabel", theme, MetricRole.BODY)
        PlatformLayoutToggleButton(theme = theme, layout = layout, onToggle = onToggleLayout)
    }
    if (needsProbe && !layoutConfirmed) {
        Copy(
            "Press your controller's bottom face button once to confirm A/B, or tap the layout badge above.",
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
    }
    if (conflict != null) {
        Copy("Keep your existing ${conflict.spec.label} controls?", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
        Copy(
            "${conflict.inspect.classificationReason}. Choose how to proceed safely:",
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Add Goldenage as backup profile", theme, primary = true, compact = true) { onResolveSecondaryOnly(conflict) }
            Action("Use Goldenage (back up mine first)", theme, compact = true) { onResolveMakeDefault(conflict) }
            Action("Leave untouched", theme, compact = true, action = onCancelConflict)
        }
        return
    }
    val current = targets.getOrNull(targetIndex)
    if (current != null) {
        Copy(
            "Emulator ${targetIndex + 1} of ${targets.size}: ${current.label} — ${current.systemsSummary}",
            theme, MetricRole.HEAD, ColorRole.TEXT, weight = 700,
        )
        Copy(
            "On the next screen, tap Use this folder, then Allow. Close ${current.label} first if it is running.",
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Action("Connect ${current.label}", theme, primary = true, compact = true) { onConnectCurrent(current) }
            Action("Skip ${current.label}", theme, compact = true, action = onSkipCurrent)
            Action("Skip Controls", theme, compact = true, action = onNext)
        }
    } else {
        Copy(
            if (targets.isEmpty()) "No direct-connect emulators installed yet. Goldenage will offer mapping on first launch."
            else "All detected emulators checked.",
            theme, MetricRole.BODY, ColorRole.MUTED,
        )
        Action("Continue to Games Folder", theme, primary = true, compact = true, action = onNext)
    }
}

@Composable
private fun PlatformLayoutToggleButton(
    theme: Theme,
    layout: ControllerFaceLayout,
    onToggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val isXbox = layout == ControllerFaceLayout.XBOX
    val fill = if (isXbox) Color(0xFF107C10) else Color(0xFFC8102E)
    val accent = if (isXbox) Color(0xFF4ADE80) else Color(0xFFFF6B81)
    val borderColor = if (focused) theme.ink(ColorRole.FOCUS) else accent
    val borderWidth = if (focused) 2.5.dp else 1.5.dp
    val label = if (isXbox) "Xbox Layout (A↓ B→) ⇄" else "Nintendo Layout (B↓ A→) ⇄"
    Row(
        Modifier
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onToggle)
            .background(fill.copy(alpha = if (focused) 0.95f else 0.80f), shape)
            .border(borderWidth, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).background(accent, CircleShape))
        Copy(label, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
    }
}

@Composable
private fun RomsStepContent(
    theme: Theme,
    snapshot: StorageDiscoverySnapshot?,
    onOpenFolders: () -> Unit,
    onScaffoldMissing: () -> Unit,
    onNext: () -> Unit,
) {
    val drivesText = snapshot?.drives?.joinToString(" + ") { it.label } ?: "Checking storage..."
    Copy("Detected drives: $drivesText", theme, MetricRole.BODY)
    val roms = snapshot?.romCandidates.orEmpty()
    if (roms.isNotEmpty()) {
        Copy(
            "Found games folders: ${roms.joinToString(", ") { it.displayPath }}",
            theme, MetricRole.CAPTION, ColorRole.FOCUS,
        )
    } else {
        Copy("Choose one or more folders where your games are stored (Internal Storage or SD Card).", theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
    val art = snapshot?.launcherArtCandidates.orEmpty()
    if (art.isNotEmpty()) {
        Copy(
            "Shared game art detected (read-only): ${art.joinToString(", ") { it.displayPath }}",
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
    }
    Copy(
        "Existing folders are never renamed or moved. Games and saves stay strictly read-only.",
        theme, MetricRole.CAPTION, ColorRole.MUTED,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Choose Games Folder(s)", theme, primary = true, compact = true, action = onOpenFolders)
        Action("Create missing platform folders", theme, compact = true, action = onScaffoldMissing)
        Action("Continue to BIOS", theme, compact = true, action = onNext)
    }
}

@Composable
private fun BiosStepContent(
    theme: Theme,
    snapshot: StorageDiscoverySnapshot?,
    onOpenBios: () -> Unit,
    onNext: () -> Unit,
) {
    val bios = snapshot?.biosCandidates.orEmpty()
    if (bios.isNotEmpty()) {
        Copy(
            "Detected BIOS folder(s): ${bios.joinToString(", ") { it.displayPath }}",
            theme, MetricRole.BODY, ColorRole.FOCUS,
        )
    } else {
        Copy("Add a BIOS folder if your consoles require firmware files, or skip and add it later.", theme, MetricRole.BODY, ColorRole.MUTED)
    }
    val keys = snapshot?.keysCandidates.orEmpty()
    if (keys.isNotEmpty()) {
        Copy(
            "Detected Keys / Firmware folder(s): ${keys.joinToString(", ") { it.displayPath }}",
            theme, MetricRole.CAPTION, ColorRole.FOCUS,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Configure BIOS Folder", theme, primary = true, compact = true, action = onOpenBios)
        Action("Continue to Library Scan", theme, compact = true, action = onNext)
    }
}

@Composable
private fun ScanStepContent(
    theme: Theme,
    deviceModel: String,
    onFinish: () -> Unit,
    onSkip: () -> Unit,
) {
    Copy("Your $deviceModel is ready.", theme, MetricRole.TITLE)
    Copy(
        "Tap Finish & Open Library to scan your selected game folders. You can reopen Set up my device anytime in Settings.",
        theme, MetricRole.BODY, ColorRole.MUTED,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Finish & Open Library", theme, primary = true, compact = true, action = onFinish)
        Action("Not now", theme, compact = true, action = onSkip)
    }
}

private data class SafHandleOutcome(
    val message: String,
    val advance: Boolean,
    val conflict: PendingConflictState? = null,
)

private fun handleSafGrantResult(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    resultCode: Int,
    data: Intent?,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
): SafHandleOutcome {
    if (resultCode != Activity.RESULT_OK) {
        return SafHandleOutcome("${spec.label} skipped. Tip: tap Use this folder, then Allow next time.", advance = true)
    }
    val uri = data?.data ?: return SafHandleOutcome("No folder returned for ${spec.label}.", advance = false)
    val flags = (data.flags) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    try {
        context.contentResolver.takePersistableUriPermission(uri, flags)
    } catch (_: SecurityException) {
    }
    if (!EmulatorSafVault.isAuthorityAllowed(uri.authority, spec.providerAuthority)) {
        return SafHandleOutcome(
            "That folder was not ${spec.label}. Tap Continue and press Use this folder.",
            advance = false,
        )
    }
    store.saveSafTreeUri(spec.packageName, uri.toString())
    return try {
        val inspect = EmulatorSafVault.inspectReadOnly(context, uri, spec)
        if (inspect.origin == MappingOrigin.USER_CUSTOMIZED) {
            SafHandleOutcome(
                "Existing custom controls found in ${spec.label}.",
                advance = false,
                conflict = PendingConflictState(spec, uri, inspect),
            )
        } else {
            applyAndRecordDefault(context, store, spec, uri, pad, layout)
            SafHandleOutcome("${spec.label} controls ready.", advance = true)
        }
    } catch (e: Exception) {
        SafHandleOutcome("Could not inspect ${spec.label}: ${e.message ?: "storage error"}", advance = false)
    }
}

private fun skipCurrentTarget(store: DeviceSetupStore, spec: EmulatorMappingSpec?) {
    if (spec != null) {
        val rec = store.recordFor(spec.packageName)
        store.saveRecord(rec.copy(mappingStatus = EmulatorMappingStatus.NEVER_PROMPTED))
    }
}

private fun resolveConflictChoice(
    context: Context,
    store: DeviceSetupStore,
    state: PendingConflictState,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
    makeDefault: Boolean,
): String = if (makeDefault) {
    applyAndRecordDefault(context, store, state.spec, state.treeUri, pad, layout)
    "Backed up your controls and set Goldenage as default for ${state.spec.label}."
} else {
    val prof = EmulatorMappingProfiles.generateProfile(state.spec, pad, layout, isSecondary = true)
    val receipt = EmulatorSafVault.applySecondaryProfile(context, state.treeUri, state.spec, prof)
    saveMappedReceipt(context, store, state.spec, pad?.name, receipt.backupRelPath)
    "Added Goldenage backup profile to ${state.spec.label} (your controls untouched)."
}

private fun applyAndRecordDefault(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    treeUri: Uri,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
) {
    val sec = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = true)
    val act = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = false)
    val receipt = EmulatorSafVault.applyAndMakeDefaultWithBackup(context, treeUri, spec, sec, act)
    saveMappedReceipt(context, store, spec, pad?.name, receipt.backupRelPath)
}

private fun saveMappedReceipt(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    controllerName: String?,
    backupRelPath: String?,
) {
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
            mappedControllerKey = controllerName ?: "generic",
            lastBackupRelPath = backupRelPath ?: existing.lastBackupRelPath,
        )
    )
}

private fun installOrOpenEmulator(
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
            return "Allow 'Install unknown apps' for Goldenage Retro, then select ${entry.label} again."
        }
        val latest = EmulatorUpdateCatalog.fetchLatestGithubRelease(entry, previousEtag = null)
        if (latest != null) {
            store.saveCachedRelease(latest)
            return EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, latest.downloadUrl)
        }
    }
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(entry.officialPageUrl))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(view)
        "Opened official download page for ${entry.label}."
    } catch (_: Exception) {
        "Unable to open official download page for ${entry.label}."
    }
}

private fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
    context.packageManager.getPackageInfo(packageName, 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}
