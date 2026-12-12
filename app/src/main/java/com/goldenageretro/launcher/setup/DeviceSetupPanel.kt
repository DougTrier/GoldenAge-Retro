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
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.GamepadHintBar
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.ManualGlassCard
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafInspectResult
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.launch.listInstalledEmulatorLabels
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.OnboardingStatus
import com.goldenageretro.launcher.update.SetupResumeCheckpoint
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WizardStep(val shortLabel: String) {
    EMULATORS("Emulators"),
    CONTROLS("Controls"),
    ROMS("Games"),
    BIOS("BIOS"),
    SCAN("Finish"),
}

private data class PendingConflictState(
    val spec: EmulatorMappingSpec,
    val treeUri: Uri,
    val inspect: SafInspectResult,
)

/**
 * Guided 5-stage device setup wizard in Goldenage Retro's Midnight-Glass design language
 * (INV-20, INV-912, INV-914, INV-915, INV-917).
 *
 * Uses a fixed 3-zone frame (header + 5-step rail, scrollable inset card, pinned footer action bar)
 * so primary controls stay cleanly sized and never clip on any handheld display.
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
    val initialCheckpoint = remember { store.pendingResumeCheckpoint() }

    var stepName by rememberSaveable { mutableStateOf(initialCheckpoint?.stepName ?: WizardStep.EMULATORS.name) }
    val step = WizardStep.entries.firstOrNull { it.name == stepName } ?: WizardStep.EMULATORS
    var selectedLayoutName by rememberSaveable { mutableStateOf(store.preferredFaceLayout().name) }
    val selectedLayout = ControllerFaceLayout.entries.firstOrNull { it.name == selectedLayoutName }
        ?: ControllerFaceLayout.NINTENDO
    var layoutConfirmed by rememberSaveable { mutableStateOf(false) }
    var statusMessage by rememberSaveable { mutableStateOf("") }
    var controlTargetIndex by rememberSaveable { mutableIntStateOf(initialCheckpoint?.controlTargetIndex ?: 0) }
    var mappingRevision by rememberSaveable { mutableIntStateOf(0) }
    var packageRefreshTick by rememberSaveable { mutableIntStateOf(0) }
    var showGetMoreModal by rememberSaveable { mutableStateOf(initialCheckpoint?.getMoreOpen == true) }
    var pendingConflict by remember { mutableStateOf<PendingConflictState?>(null) }
    var storageSnapshot by remember { mutableStateOf<StorageDiscoverySnapshot?>(null) }
    var installedEmulatorLabels by remember { mutableStateOf<List<String>?>(null) }
    var controllerMatch by remember { mutableStateOf<ControllerMatch?>(null) }
    var installedCatalogPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var tier1Targets by remember { mutableStateOf<List<EmulatorMappingSpec>>(emptyList()) }
    var outdatedTargets by remember { mutableStateOf<List<EmulatorMappingSpec>>(emptyList()) }

    LaunchedEffect(stepName, showGetMoreModal, controlTargetIndex) {
        store.saveResumeCheckpoint(SetupResumeCheckpoint(stepName, showGetMoreModal, controlTargetIndex))
    }

    RefreshOnResume { packageRefreshTick++ }
    LaunchedEffect(Unit) {
        controllerMatch = withContext(Dispatchers.IO) { AndroidControllerProbe.detectAndMatchPrimary(context) }
    }
    LaunchedEffect(packageRefreshTick) {
        installedEmulatorLabels = withContext(Dispatchers.IO) { listInstalledEmulatorLabels(context) }
        storageSnapshot = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context) }
        installedCatalogPackages = withContext(Dispatchers.IO) {
            EmulatorUpdateCatalog.ENTRIES.filter { isPackageInstalled(context, it.packageName) }
                .map { it.packageName }.toSet()
        }
        tier1Targets = withContext(Dispatchers.IO) {
            EmulatorMappingProfiles.TIER_1_SPECS.filter {
                isPackageInstalled(context, it.packageName) &&
                    EmulatorMappingProfiles.hasExportedDocumentsProvider(context, it)
            }
        }
    }
    LaunchedEffect(tier1Targets, selectedLayout, mappingRevision) {
        outdatedTargets = withContext(Dispatchers.IO) {
            findOutdatedMappedTargets(context, store, tier1Targets, selectedLayout)
        }
    }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val spec = tier1Targets.getOrNull(controlTargetIndex) ?: return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                handleSafGrantResult(
                    context, store, spec, res.resultCode, res.data, controllerMatch?.controller, selectedLayout,
                )
            }
            statusMessage = outcome.message
            pendingConflict = outcome.conflict
            mappingRevision++
            if (outcome.advance) controlTargetIndex++
        }
    }
    val scaffoldLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        if (uri != null) {
            scope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching { DeviceFolderScaffolder.createMissingInSafTree(context, uri) }.fold(
                        onSuccess = { out ->
                            "Created ${out.created.size} missing folder(s); ${out.alreadyPresent.size} already present."
                        },
                        onFailure = { err ->
                            "Could not create folders: ${err.message ?: "storage error"}"
                        },
                    )
                }
                statusMessage = msg
            }
        }
    }

    BackHandler(enabled = step.ordinal > 0 && pendingConflict == null && !showGetMoreModal) {
        statusMessage = ""
        stepName = WizardStep.entries[step.ordinal - 1].name
    }

    if (showGetMoreModal) {
        GetMoreEmulatorsDialog(
            theme = theme,
            installedPackages = installedCatalogPackages,
            onInstalledChanged = { packageRefreshTick++ },
            onDismiss = {
                showGetMoreModal = false
                packageRefreshTick++
            },
        )
    }

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ManualGlassCard(theme, Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WizardHeaderRail(theme, step, statusMessage) { target ->
                    if (target.ordinal <= step.ordinal) {
                        statusMessage = ""
                        stepName = target.name
                    }
                }
                DeviceSetupStepHost(
                    theme = theme, step = step, installedLabels = installedEmulatorLabels,
                    controllerLabel = controllerMatch?.controller?.name ?: "Standard Controller",
                    needsProbe = controllerMatch?.needsBottomButtonProbe ?: true,
                    selectedLayout = selectedLayout, layoutConfirmed = layoutConfirmed,
                    tier1Targets = tier1Targets, outdatedMappedCount = outdatedTargets.size,
                    targetIndex = controlTargetIndex, pendingConflict = pendingConflict,
                    storageSnapshot = storageSnapshot,
                    onToggleLayout = {
                        val next = toggleFaceLayout(selectedLayout)
                        selectedLayoutName = next.name; store.setPreferredFaceLayout(next); layoutConfirmed = true
                    },
                    onReapplyOutdated = {
                        scope.launch {
                            statusMessage = withContext(Dispatchers.IO) {
                                reapplySavedEmulatorsToLayout(
                                    context, store, outdatedTargets, controllerMatch?.controller, selectedLayout,
                                )
                            }
                            mappingRevision++
                        }
                    },
                    onConnectCurrent = { spec -> safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(spec)) },
                    onSkipCurrent = {
                        skipCurrentTarget(store, tier1Targets.getOrNull(controlTargetIndex)); controlTargetIndex++
                    },
                    onResolveConflict = { state, makeDefault ->
                        scope.launch {
                            statusMessage = withContext(Dispatchers.IO) {
                                resolveConflictChoice(
                                    context, store, state, controllerMatch?.controller, selectedLayout, makeDefault,
                                )
                            }
                            pendingConflict = null
                            mappingRevision++
                            controlTargetIndex++
                        }
                    },
                    onCancelConflict = {
                        pendingConflict = null; statusMessage = "Kept your existing controls untouched."; controlTargetIndex++
                    },
                    onScaffoldMissing = { scaffoldLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) },
                    onOpenFolders = onOpenFolders, onOpenBios = onOpenBios, onOpenEmulators = onOpenEmulators,
                    onOpenGetMore = { showGetMoreModal = true },
                    onGoToStep = { next -> statusMessage = ""; stepName = next.name },
                    onFinish = { completed ->
                        store.clearResumeCheckpoint()
                        store.setOnboardingStatus(if (completed) OnboardingStatus.COMPLETED else OnboardingStatus.DISMISSED)
                        onFinishToLibrary()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        GamepadHintBar(theme, stringResource(R.string.hint_manual_bar))
    }
}

@Composable
private fun RefreshOnResume(onResume: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var skippedInitial = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (skippedInitial) onResume() else skippedInitial = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun WizardHeaderRail(
    theme: Theme,
    activeStep: WizardStep,
    statusMessage: String,
    onJumpStep: (WizardStep) -> Unit,
) {
    val pillShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Copy(stringResource(R.string.device_setup_title), theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
        Spacer(Modifier.weight(1f))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            WizardStep.entries.forEach { s ->
                val isCurrent = s == activeStep
                val isDone = s.ordinal < activeStep.ordinal
                var pillFocused by remember { mutableStateOf(false) }
                val bg = when {
                    isCurrent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.22f)
                    isDone -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.14f)
                    else -> theme.ink(ColorRole.INSET).copy(alpha = 0.55f)
                }
                val edge = when {
                    pillFocused -> theme.ink(ColorRole.FOCUS)
                    isCurrent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.85f)
                    isDone -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.45f)
                    else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.22f)
                }
                val role = when {
                    isCurrent -> ColorRole.ACCENT
                    isDone -> ColorRole.FOCUS
                    else -> ColorRole.MUTED
                }
                val prefix = if (isDone) "✓" else "${s.ordinal + 1}"
                Row(
                    Modifier
                        .clip(pillShape)
                        .defaultMinSize(minHeight = 32.dp)
                        .then(
                            if (isDone) {
                                Modifier.onFocusChanged { pillFocused = it.isFocused }.clickable { onJumpStep(s) }
                            } else Modifier,
                        )
                        .background(bg, pillShape)
                        .border(if (pillFocused) 2.dp else 1.dp, edge, pillShape)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Copy("$prefix ${s.shortLabel}", theme, MetricRole.CAPTION, role, weight = 700, scale = 0.78f, maxLines = 1)
                }
            }
        }
    }
    if (statusMessage.isNotEmpty()) {
        Copy(statusMessage, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600, maxLines = 2, scale = 0.86f)
    }
}

@Composable
private fun DeviceSetupStepHost(
    theme: Theme,
    step: WizardStep,
    installedLabels: List<String>?,
    controllerLabel: String,
    needsProbe: Boolean,
    selectedLayout: ControllerFaceLayout,
    layoutConfirmed: Boolean,
    tier1Targets: List<EmulatorMappingSpec>,
    outdatedMappedCount: Int,
    targetIndex: Int,
    pendingConflict: PendingConflictState?,
    storageSnapshot: StorageDiscoverySnapshot?,
    onToggleLayout: () -> Unit,
    onReapplyOutdated: () -> Unit,
    onConnectCurrent: (EmulatorMappingSpec) -> Unit,
    onSkipCurrent: () -> Unit,
    onResolveConflict: (PendingConflictState, Boolean) -> Unit,
    onCancelConflict: () -> Unit,
    onScaffoldMissing: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenBios: () -> Unit,
    onOpenEmulators: () -> Unit,
    onOpenGetMore: () -> Unit,
    onGoToStep: (WizardStep) -> Unit,
    onFinish: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (step) {
        WizardStep.EMULATORS -> EmulatorsStepView(
            theme = theme,
            installedLabels = installedLabels,
            onContinue = { onGoToStep(WizardStep.CONTROLS) },
            onGetMore = onOpenGetMore,
            onOpenHub = onOpenEmulators,
            modifier = modifier,
        )
        WizardStep.CONTROLS -> ControlsStepView(
            theme, controllerLabel, needsProbe, selectedLayout, layoutConfirmed,
            tier1Targets, outdatedMappedCount, targetIndex, pendingConflict,
            onToggleLayout, onReapplyOutdated, onConnectCurrent, onSkipCurrent, onResolveConflict, onCancelConflict,
            onBack = { onGoToStep(WizardStep.EMULATORS) },
            onNext = { onGoToStep(WizardStep.ROMS) },
            modifier = modifier,
        )
        WizardStep.ROMS -> RomsStepView(
            theme, storageSnapshot, onOpenFolders, onScaffoldMissing,
            onBack = { onGoToStep(WizardStep.CONTROLS) },
            onNext = { onGoToStep(WizardStep.BIOS) },
            modifier = modifier,
        )
        WizardStep.BIOS -> BiosStepView(
            theme, storageSnapshot, onOpenBios,
            onBack = { onGoToStep(WizardStep.ROMS) },
            onNext = { onGoToStep(WizardStep.SCAN) },
            modifier = modifier,
        )
        WizardStep.SCAN -> ScanStepView(
            theme, Build.MODEL,
            onBack = { onGoToStep(WizardStep.BIOS) },
            onFinish = { onFinish(true) },
            modifier = modifier,
        )
    }
}

@Composable
private fun WizardInsetCard(
    theme: Theme,
    modifier: Modifier = Modifier,
    accentBorder: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val edge = theme.ink(if (accentBorder) ColorRole.ACCENT else ColorRole.MUTED)
        .copy(alpha = if (accentBorder) 0.45f else 0.25f)
    Column(
        modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.82f), shape)
            .border(1.dp, edge, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
    }
}

@Composable
private fun EmulatorsStepView(
    theme: Theme,
    installedLabels: List<String>?,
    onContinue: () -> Unit,
    onGetMore: () -> Unit,
    onOpenHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = installedLabels?.size ?: 0
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val badge = if (installedLabels == null) "SCANNING..." else "$count INSTALLED"
                    ManualGlassBadge(theme, badge, accent = count > 0)
                    Copy(
                        when {
                            installedLabels == null -> "Checking installed emulators..."
                            count == 0 -> "No supported emulators detected yet"
                            else -> "Detected across this device"
                        },
                        theme, MetricRole.BODY, ColorRole.TEXT, weight = 700,
                    )
                }
                if (installedLabels != null && count > 0) {
                    val preview = installedLabels.take(8).joinToString("  •  ")
                    val extra = (count - 8).coerceAtLeast(0)
                    val line = if (extra > 0) "$preview  •  +$extra more" else preview
                    Copy(line, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
                }
                Copy(
                    "Tap Get more emulators to install directly or via Obtainium, or open Emulators Hub to manage defaults & updates.",
                    theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.82f,
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("Continue to Controls", theme, primary = true, compact = true, action = onContinue)
            Action("Get more emulators", theme, compact = true, action = onGetMore)
            Action(
                if (count > 0) "Emulators Hub ($count)" else "Emulators Hub",
                theme, compact = true, action = onOpenHub,
            )
            Action("Skip", theme, compact = true, action = onContinue)
        }
    }
}

@Composable
private fun ControlsStepView(
    theme: Theme,
    controllerLabel: String,
    needsProbe: Boolean,
    layout: ControllerFaceLayout,
    layoutConfirmed: Boolean,
    targets: List<EmulatorMappingSpec>,
    outdatedMappedCount: Int,
    targetIndex: Int,
    conflict: PendingConflictState?,
    onToggleLayout: () -> Unit,
    onReapplyOutdated: () -> Unit,
    onConnectCurrent: (EmulatorMappingSpec) -> Unit,
    onSkipCurrent: () -> Unit,
    onResolveConflict: (PendingConflictState, Boolean) -> Unit,
    onCancelConflict: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = targets.getOrNull(targetIndex)
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WizardInsetCard(theme) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Copy("ACTIVE CONTROLLER", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 700, scale = 0.74f)
                        Copy(controllerLabel, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Copy("Press to switch →", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, scale = 0.80f)
                        PlatformLayoutToggleButton(theme = theme, layout = layout, onToggle = onToggleLayout)
                    }
                }
                if (outdatedMappedCount > 0) {
                    val targetName = if (layout == ControllerFaceLayout.XBOX) "Xbox (A on bottom)" else "Nintendo (B on bottom)"
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Copy(
                            "$outdatedMappedCount already-mapped emulator(s) used the other layout.",
                            theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.82f,
                        )
                        Action(
                            "Update to $targetName",
                            theme, primary = true, compact = true, action = onReapplyOutdated,
                        )
                    }
                } else if (needsProbe && !layoutConfirmed) {
                    Copy(
                        "Choose the colored layout button that matches your handheld's bottom face button.",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.82f,
                    )
                }
            }
            if (conflict != null) {
                WizardInsetCard(theme, accentBorder = true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ManualGlassBadge(theme, "CUSTOM CONTROLS FOUND", accent = true)
                        Copy(conflict.spec.label, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
                    }
                    Copy(
                        "${conflict.inspect.classificationReason}. Your controls are never overwritten without asking.",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
                    )
                }
            } else if (current != null) {
                WizardInsetCard(theme, accentBorder = true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ManualGlassBadge(theme, "EMULATOR ${targetIndex + 1} OF ${targets.size}", accent = true)
                        Copy(current.label, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
                        Copy("· ${current.systemsSummary}", theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.84f)
                    }
                    Copy(
                        "On the next screen, tap Use this folder, then Allow. Close ${current.label} first if it is running.",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
                    )
                }
            } else {
                WizardInsetCard(theme) {
                    Copy(
                        if (targets.isEmpty()) "No direct-connect emulators installed yet. Controls will be offered on first launch."
                        else "All detected emulators checked — ready for your game folders.",
                        theme, MetricRole.BODY, ColorRole.TEXT,
                    )
                }
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                conflict != null -> {
                    Action("Add backup profile", theme, primary = true, compact = true) { onResolveConflict(conflict, false) }
                    Action("Use Goldenage (back up mine)", theme, compact = true) { onResolveConflict(conflict, true) }
                    Action("Leave untouched", theme, compact = true, action = onCancelConflict)
                }
                current != null -> {
                    Action("Connect ${current.label}", theme, primary = true, compact = true) { onConnectCurrent(current) }
                    Action("Skip ${current.label}", theme, compact = true, action = onSkipCurrent)
                    Action("Skip Controls", theme, compact = true, action = onNext)
                    Action("Back", theme, compact = true, action = onBack)
                }
                else -> {
                    Action("Continue to Games", theme, primary = true, compact = true, action = onNext)
                    Action("Back", theme, compact = true, action = onBack)
                }
            }
        }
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
    val fill = if (isXbox) Color(0xFF0E6B0E) else Color(0xFFB00E26)
    val accent = if (isXbox) Color(0xFF86EFAC) else Color(0xFFFDA4AF)
    val borderColor = if (focused) theme.ink(ColorRole.FOCUS) else accent
    val borderWidth = if (focused) 2.5.dp else 1.5.dp
    val label = if (isXbox) "Xbox · A is on bottom" else "Nintendo · B is on bottom"
    Row(
        Modifier
            .clip(shape)
            .defaultMinSize(minHeight = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onToggle)
            .background(fill.copy(alpha = if (focused) 1f else 0.92f), shape)
            .border(borderWidth, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).background(accent, CircleShape))
        Copy(label, theme, MetricRole.CAPTION, ink = 0xFFFFFFFFL, weight = 700, maxLines = 1, scale = 0.86f)
    }
}

@Composable
private fun StorageFolderRow(
    theme: Theme,
    candidate: DetectedFolderCandidate,
    detailTag: String? = null,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val badgeText = if (candidate.isPrimaryDrive) "INTERNAL" else "EXTERNAL SD"
    val role = if (candidate.isPrimaryDrive) ColorRole.FOCUS else ColorRole.ACCENT
    val driveNote = detailTag ?: if (candidate.isPrimaryDrive) "Internal Storage" else "External Storage (${candidate.driveLabel})"
    Row(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.42f), shape)
            .border(1.dp, theme.ink(role).copy(alpha = 0.30f), shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .background(theme.ink(role).copy(alpha = 0.16f), shape)
                .border(1.dp, theme.ink(role).copy(alpha = 0.55f), shape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Copy(badgeText, theme, MetricRole.CAPTION, role, weight = 700, scale = 0.74f, maxLines = 1)
        }
        Copy(
            "/${candidate.relativePath}",
            theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.92f, maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Copy(driveNote, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.80f, maxLines = 1)
    }
}

@Composable
private fun RomsStepView(
    theme: Theme,
    snapshot: StorageDiscoverySnapshot?,
    onOpenFolders: () -> Unit,
    onScaffoldMissing: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val roms = snapshot?.romCandidates.orEmpty()
    val art = snapshot?.launcherArtCandidates.orEmpty()
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
                val drivesText = snapshot?.drives?.joinToString("  +  ") {
                    if (it.isPrimary) "Internal Storage" else "External (${it.label})"
                } ?: "Checking storage..."
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ManualGlassBadge(theme, "DETECTED STORAGE", accent = true)
                    Copy(drivesText, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.90f)
                    Spacer(Modifier.weight(1f))
                    Copy(
                        "Read-only · never renamed",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.78f,
                    )
                }
                if (roms.isNotEmpty()) {
                    roms.forEach { candidate ->
                        StorageFolderRow(theme = theme, candidate = candidate)
                    }
                } else {
                    Copy(
                        "No standard games folders detected yet. Choose one or more folders on Internal or External Storage.",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
                    )
                }
                if (art.isNotEmpty()) {
                    art.forEach { candidate ->
                        StorageFolderRow(theme = theme, candidate = candidate, detailTag = "Shared game art (read-only)")
                    }
                }
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("Choose Games Folder(s)", theme, primary = true, compact = true, action = onOpenFolders)
            Action("Create missing folders", theme, compact = true, action = onScaffoldMissing)
            Action("Continue to BIOS", theme, compact = true, action = onNext)
            Action("Back", theme, compact = true, action = onBack)
        }
    }
}

@Composable
private fun BiosStepView(
    theme: Theme,
    snapshot: StorageDiscoverySnapshot?,
    onOpenBios: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bios = snapshot?.biosCandidates.orEmpty()
    val keys = snapshot?.keysCandidates.orEmpty()
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ManualGlassBadge(theme, "FIRMWARE & KEYS", accent = true)
                    Copy("Console BIOS & system keys", theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.90f)
                }
                if (bios.isNotEmpty()) {
                    bios.forEach { candidate ->
                        StorageFolderRow(theme = theme, candidate = candidate, detailTag = "BIOS folder")
                    }
                } else {
                    Copy(
                        "Add a BIOS folder if your consoles require firmware files, or skip and configure it later.",
                        theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
                    )
                }
                if (keys.isNotEmpty()) {
                    keys.forEach { candidate ->
                        StorageFolderRow(theme = theme, candidate = candidate, detailTag = "Keys / Firmware")
                    }
                }
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("Configure BIOS Folder", theme, primary = true, compact = true, action = onOpenBios)
            Action("Continue to Finish", theme, compact = true, action = onNext)
            Action("Back", theme, compact = true, action = onBack)
        }
    }
}

@Composable
private fun ScanStepView(
    theme: Theme,
    deviceModel: String,
    onBack: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        WizardInsetCard(theme, accentBorder = true) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ManualGlassBadge(theme, "READY", accent = true)
                Copy("Your $deviceModel is ready.", theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
            }
            Copy(
                "Tap Finish & Open Library to start playing. You can reopen Set up my device anytime in Settings.",
                theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.88f,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("Finish & Open Library", theme, primary = true, compact = true, action = onFinish)
            Action("Back", theme, compact = true, action = onBack)
        }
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
    if (!EmulatorSafVault.isAuthorityAllowed(uri.authority, spec.providerAuthority)) {
        return SafHandleOutcome(
            "That folder was not ${spec.label}. Tap Connect and press Use this folder.",
            advance = false,
        )
    }
    val flags = (data.flags) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    try {
        context.contentResolver.takePersistableUriPermission(uri, flags)
    } catch (_: SecurityException) {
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

private fun toggleFaceLayout(current: ControllerFaceLayout): ControllerFaceLayout =
    if (current == ControllerFaceLayout.NINTENDO) ControllerFaceLayout.XBOX else ControllerFaceLayout.NINTENDO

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
    saveMappedReceipt(context, store, state.spec, pad?.name, layout, secondaryOnly = true, receipt.backupRelPath)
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
    saveMappedReceipt(context, store, spec, pad?.name, layout, secondaryOnly = false, receipt.backupRelPath)
}

private fun saveMappedReceipt(
    context: Context,
    store: DeviceSetupStore,
    spec: EmulatorMappingSpec,
    controllerName: String?,
    layout: ControllerFaceLayout,
    secondaryOnly: Boolean,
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
            mappedLayout = layout.name,
            mappedSecondaryOnly = secondaryOnly,
            lastBackupRelPath = backupRelPath ?: existing.lastBackupRelPath,
        )
    )
}

private fun findOutdatedMappedTargets(
    context: Context,
    store: DeviceSetupStore,
    targets: List<EmulatorMappingSpec>,
    desiredLayout: ControllerFaceLayout,
): List<EmulatorMappingSpec> {
    val persisted = context.contentResolver.persistedUriPermissions
    return targets.filter { spec ->
        val rec = store.recordFor(spec.packageName)
        val uri = store.savedSafTreeUri(spec.packageName)?.let(Uri::parse)
        val hasGrant = uri != null && persisted.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        DeviceSetupDecisions.needsLayoutUpdate(rec, desiredLayout, hasGrant)
    }
}

private fun reapplySavedEmulatorsToLayout(
    context: Context,
    store: DeviceSetupStore,
    targets: List<EmulatorMappingSpec>,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
): String {
    var updated = 0
    for (spec in targets) {
        val uri = store.savedSafTreeUri(spec.packageName)?.let(Uri::parse) ?: continue
        val rec = store.recordFor(spec.packageName)
        try {
            if (rec.mappedSecondaryOnly) {
                val prof = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = true)
                val receipt = EmulatorSafVault.applySecondaryProfile(context, uri, spec, prof)
                saveMappedReceipt(context, store, spec, pad?.name, layout, secondaryOnly = true, receipt.backupRelPath)
            } else {
                applyAndRecordDefault(context, store, spec, uri, pad, layout)
            }
            updated++
        } catch (_: Exception) {
        }
    }
    val label = if (layout == ControllerFaceLayout.XBOX) "Xbox (A on bottom)" else "Nintendo (B on bottom)"
    return if (updated > 0) "Updated $updated mapped emulator(s) to $label without re-picking folders."
    else "No saved emulator folders could be updated."
}

private fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
    context.packageManager.getPackageInfo(packageName, 0)
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}
