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
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.GamepadHintBar
import com.goldenageretro.launcher.LastAtBottom
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.ManualGlassCard
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.ControllerAction
import com.goldenageretro.launcher.controls.ControllerDelivery
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.ControllerReview
import com.goldenageretro.launcher.controls.ReviewControls
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafInspectResult
import com.goldenageretro.launcher.controls.rememberControllerPickerHint
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.fadeWhenMoreBelow
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.launch.listInstalledEmulatorLabels
import com.goldenageretro.launcher.screenReaderNavigating
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.ControllerLayoutChoice
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.MAX_HANDLED_PROFILES
import com.goldenageretro.launcher.update.OnboardingStatus
import com.goldenageretro.launcher.update.SetupResumeCheckpoint
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class WizardStep(@StringRes val shortLabel: Int) {
    EMULATORS(R.string.apps_cat_emulators),
    CONTROLS(R.string.controls_open),
    ROMS(R.string.apps_cat_games),
    BIOS(R.string.device_setup_bios),
    SCAN(R.string.device_setup_finish),
}

/** One installation reviewed by the player, even if the OS recreates setup in the folder picker. */
internal data class SetupProfileTarget(val spec: EmulatorMappingSpec, val installedAt: Long) {
    init { require(installedAt > 0L) }

    // Only this comparison digest goes into the resume checkpoint, never the picker grant or pad.
    val identity = EmulatorSafVault.sha256Hex("setup-v1:${spec.packageName}:$installedAt".toByteArray())

    fun requireInstalled(store: DeviceSetupStore) = store.requireInstallation(spec.packageName, installedAt)
}

/** A canceled picker or a late review may finish after discovery removed or reordered its target. */
internal fun nextSetupProfile(targets: List<SetupProfileTarget>, handled: List<String>): Int {
    val next = targets.indexOfFirst { it.identity !in handled }
    return if (next >= 0) next else targets.size
}

/** A pending discovery has no rows yet. Only migrate an older index once a real list has arrived. */
internal fun restoredSetupProfiles(
    checkpoint: SetupResumeCheckpoint?,
    discovered: List<SetupProfileTarget>?,
): List<String>? {
    checkpoint?.handledProfiles?.let { return it.toList() }
    val count = checkpoint?.controlTargetIndex?.coerceAtLeast(0) ?: 0
    return discovered?.take(count)?.map { it.identity }
}

internal data class PendingConflictState(
    val target: SetupProfileTarget,
    val treeUri: Uri,
    val inspect: SafInspectResult,
    val grantFlags: Int,
    val destination: EmulatorMappingSpec,
    val controller: DetectedController?,
    val layout: ControllerFaceLayout,
    val pspReview: ControllerReview?,
) {
    val spec: EmulatorMappingSpec get() = target.spec

    fun requireController(current: ControllerLayoutChoice) {
        if (current.pad != controller || current.layout != layout) {
            throw ControllerPad.Unavailable(R.string.device_setup_controller_changed)
        }
    }
}

/** Null while the probe is running. A completed probe can legitimately find no controller. */
internal data class SetupController(val match: ControllerMatch?)

@Composable
private fun rememberSetupController(active: Boolean, refresh: Int, retry: Int): SetupController? {
    if (!active) return null
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    // A connected/disconnected flag cannot distinguish replacing one controller with another.
    DisposableEffect(context) {
        val input = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { revision++ }
            override fun onInputDeviceRemoved(deviceId: Int) { revision++ }
            override fun onInputDeviceChanged(deviceId: Int) { revision++ }
        }
        input?.registerInputDeviceListener(listener, null)
        onDispose { input?.unregisterInputDeviceListener(listener) }
    }
    var result by remember(context, refresh, retry, revision) { mutableStateOf<SetupController?>(null) }
    LaunchedEffect(context, refresh, retry, revision) {
        result = withContext(Dispatchers.IO) {
            val match = try {
                AndroidControllerProbe.detectAndMatchPrimary(context)
            } catch (_: SecurityException) {
                null
            }
            SetupController(match)
        }
    }
    return result
}

/**
 * Guided 5-stage device setup wizard in Goldenage Retro's Midnight-Glass design language
 * (INV-20, INV-912, INV-914, INV-915, INV-917).
 *
 * The step rail, content and actions share a scroll area when the pane cannot accommodate fixed controls.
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
    val resources by rememberUpdatedState(LocalResources.current)
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val initialCheckpoint = remember { store.pendingResumeCheckpoint() }

    var stepName by rememberSaveable { mutableStateOf(initialCheckpoint?.stepName ?: WizardStep.EMULATORS.name) }
    val step = WizardStep.entries.firstOrNull { it.name == stepName } ?: WizardStep.EMULATORS
    var savedLayout by remember { mutableStateOf(store.savedFaceLayout()) }
    var statusMessage by rememberSaveable { mutableStateOf("") }
    val resumeIndex = initialCheckpoint?.controlTargetIndex?.coerceAtLeast(0) ?: 0
    var handled by rememberSaveable { mutableStateOf(restoredSetupProfiles(initialCheckpoint, null)) }
    fun advance(target: SetupProfileTarget) {
        val seen = handled.orEmpty()
        if (target.identity !in seen) handled = (seen + target.identity).takeLast(MAX_HANDLED_PROFILES)
    }
    var mappingRevision by rememberSaveable { mutableIntStateOf(0) }
    var packageRefreshTick by rememberSaveable { mutableIntStateOf(0) }
    var showGetMoreModal by rememberSaveable { mutableStateOf(initialCheckpoint?.getMoreOpen == true) }
    var pendingConflict by remember { mutableStateOf<PendingConflictState?>(null) }
    var storageSnapshot by remember { mutableStateOf<StorageDiscoverySnapshot?>(null) }
    var installedEmulatorLabels by remember { mutableStateOf<List<String>?>(null) }
    var controllerRetry by remember { mutableIntStateOf(0) }
    // Start on the preceding step so keyboard users normally arrive with a focusable Connect action.
    val controller = rememberSetupController(step <= WizardStep.CONTROLS, packageRefreshTick, controllerRetry)
    val choice = ControllerLayoutChoice(savedLayout, controller?.match)
    val selectedLayout = choice.layout
    var installedCatalogPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scannedLibraryPlatforms by remember { mutableStateOf<Set<String>>(emptySet()) }
    var discovered by remember { mutableStateOf<List<SetupProfileTarget>?>(null) }
    val profileTargets = remember(discovered) { discovered.orEmpty().map { it.spec } }
    val controlTargetIndex = discovered?.let { nextSetupProfile(it, handled.orEmpty()) } ?: resumeIndex
    var profileDiscoveryReady by remember(packageRefreshTick) { mutableStateOf(false) }
    var outdatedTargets by remember(discovered, selectedLayout, mappingRevision) {
        mutableStateOf<List<EmulatorMappingSpec>>(emptyList())
    }

    val checkpoint = SetupResumeCheckpoint(stepName, showGetMoreModal, controlTargetIndex, handled)
    LaunchedEffect(checkpoint) { store.saveResumeCheckpoint(checkpoint) }

    RefreshOnResume { packageRefreshTick++ }
    LaunchedEffect(packageRefreshTick) {
        installedEmulatorLabels = withContext(Dispatchers.IO) { listInstalledEmulatorLabels(context) }
        storageSnapshot = withContext(Dispatchers.IO) { DeviceStorageProbe.discover(context) }
        installedCatalogPackages = withContext(Dispatchers.IO) {
            EmulatorUpdateCatalog.ENTRIES.filter { isPackageInstalled(context, it.packageName) }
                .map { it.packageName }.toSet()
        }
        scannedLibraryPlatforms = withContext(Dispatchers.IO) { loadScannedRomPlatforms(context) }
        val found = withContext(Dispatchers.IO) { discoverSetupProfiles(context) }
        // Seed a legacy numeric checkpoint once. Further refreshes follow the same installation.
        if (handled == null) handled = restoredSetupProfiles(initialCheckpoint, found)
        discovered = found
        profileDiscoveryReady = true
    }
    LaunchedEffect(discovered, selectedLayout, mappingRevision, controller != null) {
        if (controller == null) return@LaunchedEffect
        val installed = discovered.orEmpty()
        outdatedTargets = withContext(Dispatchers.IO) {
            findOutdatedMappedTargets(context, store, installed, selectedLayout)
        }
    }

    var mappingBusy by remember { mutableStateOf(false) }
    fun runMapping(work: () -> SafHandleOutcome) {
        if (mappingBusy) return
        mappingBusy = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runSafOperation(context, work)
            }
            mappingBusy = false
            statusMessage = outcome.message
            pendingConflict = outcome.conflict
            mappingRevision++
            outcome.completed?.let(::advance)
        }
    }
    val currentTarget = discovered?.getOrNull(controlTargetIndex).takeIf { step == WizardStep.CONTROLS }
    val reviewedUpdates = outdatedTargets
    val pickControls = rememberControllerFolderPicker(choice, currentTarget, packageRefreshTick,
        onMessage = { statusMessage = it }) { target, code, data, key ->
        if (stepName == WizardStep.CONTROLS.name && pendingConflict == null && target.identity !in handled.orEmpty()) {
            runMapping { handleSafGrantResult(context, store, target, code, data, key) }
        }
    }
    val createFolders = rememberCreateFoldersAction { statusMessage = it }

    fun keepControls() {
        if (mappingBusy) return
        val state = pendingConflict ?: return
        pendingConflict = null
        statusMessage = resources.getString(R.string.device_setup_controls_kept)
        advance(state.target)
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
            scannedPlatforms = scannedLibraryPlatforms,
        )
    }

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ManualGlassCard(theme, Modifier.weight(1f).fillMaxWidth()) {
            val message = if (mappingBusy) stringResource(R.string.device_setup_working) else statusMessage
            DeviceSetupFrame(
                theme, step, message,
                onJumpStep = { target ->
                    if (mappingBusy || pendingConflict != null) return@DeviceSetupFrame
                    statusMessage = ""
                    stepName = target.name
                },
                mappingBusy = mappingBusy, catalogOpen = showGetMoreModal,
                onKeepControls = if (pendingConflict != null) ::keepControls else null,
            ) { body ->
                DeviceSetupStepHost(
                    theme = theme, step = step, installedLabels = installedEmulatorLabels,
                    controller = controller,
                    selectedLayout = selectedLayout, layoutConfirmed = savedLayout != null,
                    profileTargets = profileTargets, currentTarget = currentTarget,
                    outdatedMappedCount = reviewedUpdates.size,
                    profileNote = if (step == WizardStep.CONTROLS && profileDiscoveryReady) {
                        controllerProfileNote(
                            resources, profileTargets, installedEmulatorLabels.orEmpty().size,
                        )
                    } else null,
                    targetIndex = controlTargetIndex, pendingConflict = pendingConflict,
                    storageSnapshot = storageSnapshot,
                    onToggleLayout = {
                        if (mappingBusy || pendingConflict != null || controller == null) return@DeviceSetupStepHost
                        val next = toggleFaceLayout(selectedLayout)
                        savedLayout = next
                        store.setPreferredFaceLayout(next)
                    },
                    onReapplyOutdated = {
                        if (pendingConflict == null && controller != null) runMapping {
                            val msg = reapplySavedEmulatorsToLayout(
                                context, store, reviewedUpdates, choice.pad, selectedLayout,
                            )
                            SafHandleOutcome(msg)
                        }
                    },
                    onConnectCurrent = { spec ->
                        if (pendingConflict != null || controller == null) return@DeviceSetupStepHost
                        val warning = ControllerPad.profileWarning(spec, choice.pad)
                        if (!mappingBusy && warning != null) {
                            statusMessage = resources.getString(warning)
                            controllerRetry++
                        } else if (!mappingBusy) pickControls(spec)
                    },
                    onSkipCurrent = { if (!mappingBusy && pendingConflict == null) currentTarget?.let(::advance) },
                    onResolveConflict = { state, makeDefault ->
                        if (pendingConflict === state) runMapping {
                            val msg = resolveConflictChoice(context, store, state, makeDefault)
                            SafHandleOutcome(msg, completed = state.target)
                        }
                    },
                    onCancelConflict = ::keepControls,
                    onScaffoldMissing = createFolders,
                    onOpenFolders = onOpenFolders, onOpenBios = onOpenBios, onOpenEmulators = onOpenEmulators,
                    onOpenGetMore = { showGetMoreModal = true },
                    onGoToStep = { next ->
                        if (!mappingBusy) {
                            statusMessage = ""
                            stepName = next.name
                        }
                    },
                    onFinish = { completed ->
                        store.clearResumeCheckpoint()
                        val status = if (completed) OnboardingStatus.COMPLETED else OnboardingStatus.DISMISSED
                        store.setOnboardingStatus(status)
                        onFinishToLibrary()
                    },
                    modifier = body,
                )
            }
        }
        if (!mappingBusy) GamepadHintBar(theme, stringResource(R.string.device_setup_hint))
    }
}

@Composable
private fun RefreshOnResume(onResume: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnResume by rememberUpdatedState(onResume)
    DisposableEffect(lifecycle) {
        var skippedInitial = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (skippedInitial) currentOnResume() else skippedInitial = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
internal fun DeviceSetupFrame(
    theme: Theme,
    step: WizardStep,
    statusMessage: String,
    onJumpStep: (WizardStep) -> Unit,
    mappingBusy: Boolean = false,
    catalogOpen: Boolean = false,
    onKeepControls: (() -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    // Back and the explicit Keep button make the same non-writing choice. A write must finish first.
    BackHandler(enabled = step.ordinal > 0 && !catalogOpen) {
        if (mappingBusy) return@BackHandler
        if (onKeepControls != null) onKeepControls() else onJumpStep(WizardStep.entries[step.ordinal - 1])
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        // Reserve room for the five steps, a readable card and two action rows. A narrow split screen,
        // enlarged text or a multi-line status uses one reader so no row can squeeze the card to zero.
        val action = theme.metric(MetricRole.ACTION).dp
        val pinned = maxWidth >= action * 14 && maxHeight >= action * 7 &&
            LocalDensity.current.fontScale <= 1.1f && statusMessage.isEmpty()
        val scroll = rememberScrollState()
        val context = LocalContext.current
        val primary = LocalPrimary.current
        val input = LocalInputModeManager.current
        LaunchedEffect(step, statusMessage, mappingBusy) {
            if (mappingBusy || input.inputMode != InputMode.Keyboard) scroll.scrollTo(0)
            else if (primary != null && !screenReaderNavigating(context)) focusIfPossible(primary)
        }
        val reader = Modifier.fadeWhenMoreBelow(scroll).verticalScroll(scroll)
        Column(
            Modifier.fillMaxSize().then(if (pinned) Modifier else reader),
            verticalArrangement = LastAtBottom(10.dp),
        ) {
            if (mappingBusy) {
                // In a short pane the step rail alone can fill the viewport. Keep progress in view.
                ControllerSetupStatus(theme, statusMessage)
            } else {
                WizardHeaderRail(theme, step, statusMessage, if (onKeepControls == null) onJumpStep else null)
                content(if (pinned) Modifier.weight(1f).fillMaxWidth().then(reader) else Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WizardHeaderRail(
    theme: Theme,
    activeStep: WizardStep,
    statusMessage: String,
    onJumpStep: ((WizardStep) -> Unit)?,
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
                val label = stringResource(s.shortLabel)
                val height = if (isDone) MetricRole.ACTION else MetricRole.COMPACT
                val text = if (isDone) stringResource(R.string.device_setup_completed_step, label)
                    else stringResource(R.string.device_setup_step, s.ordinal + 1, label)
                Row(
                    Modifier
                        .clip(pillShape)
                        .defaultMinSize(minHeight = theme.metric(height).dp)
                        .semantics(mergeDescendants = true) { selected = isCurrent }
                        .then(
                            if (isDone && onJumpStep != null) {
                                Modifier.onFocusChanged { pillFocused = it.isFocused }.clickable(
                                    role = Role.Button,
                                    onClickLabel = stringResource(R.string.device_setup_return_step, label),
                                ) { onJumpStep(s) }
                            } else Modifier,
                        )
                        .background(bg, pillShape)
                        .border(if (pillFocused) 2.dp else 1.dp, edge, pillShape)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Copy(text, theme, MetricRole.CAPTION, role, weight = 700, scale = 0.86f)
                }
            }
        }
    }
    if (statusMessage.isNotEmpty()) ControllerSetupStatus(theme, statusMessage)
}

@Composable
internal fun ControllerSetupStatus(theme: Theme, statusMessage: String) {
    Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Copy(statusMessage, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600, scale = 0.86f)
    }
}

@Composable
private fun DeviceSetupStepHost(
    theme: Theme,
    step: WizardStep,
    installedLabels: List<String>?,
    controller: SetupController?,
    selectedLayout: ControllerFaceLayout,
    layoutConfirmed: Boolean,
    profileTargets: List<EmulatorMappingSpec>,
    currentTarget: SetupProfileTarget?,
    outdatedMappedCount: Int,
    profileNote: String?,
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
            onSkip = { onFinish(false) },
            onGetMore = onOpenGetMore,
            onOpenHub = onOpenEmulators,
            modifier = modifier,
        )
        WizardStep.CONTROLS -> key(pendingConflict?.target ?: currentTarget) {
            ControlsStepView(
                theme, controller, selectedLayout, layoutConfirmed,
                profileTargets, outdatedMappedCount, profileNote, targetIndex, pendingConflict,
                onToggleLayout, onReapplyOutdated, onConnectCurrent, onSkipCurrent, onResolveConflict, onCancelConflict,
                onBack = { onGoToStep(WizardStep.EMULATORS) },
                onNext = { onGoToStep(WizardStep.ROMS) },
                modifier = modifier,
            )
        }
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
            onOpenFolders = onOpenFolders,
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
private fun WizardRow(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun WizardBadge(theme: Theme, label: String, accent: Boolean = true) {
    ManualGlassBadge(theme, label, accent = accent, maxLines = Int.MAX_VALUE)
}

@Composable
internal fun EmulatorsStepView(
    theme: Theme,
    installedLabels: List<String>?,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onGetMore: () -> Unit,
    onOpenHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = installedLabels?.size ?: 0
    val getMore = stringResource(R.string.action_get_more_emulators)
    val hub = stringResource(R.string.emulators_hub_title)
    Column(modifier) {
        WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
            WizardRow {
                val badge = if (installedLabels == null) stringResource(R.string.device_setup_scanning)
                    else stringResource(R.string.device_setup_installed, count)
                WizardBadge(theme, badge, accent = count > 0)
                val heading = when {
                    installedLabels == null -> R.string.device_setup_checking
                    count == 0 -> R.string.device_setup_no_emulators
                    else -> R.string.device_setup_detected
                }
                Copy(stringResource(heading), theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
            }
            if (installedLabels != null && count > 0) {
                val shown = installedLabels.take(6)
                val preview = shown.joinToString("  •  ")
                val extra = count - shown.size
                val line = if (extra > 0) stringResource(R.string.device_setup_more, preview, extra) else preview
                Copy(line, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
            }
            Copy(
                stringResource(R.string.device_setup_emulator_help, getMore, hub),
                theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
            )
        }
    }
    WizardRow {
        Action(stringResource(R.string.device_setup_to_controls), theme,
            primary = true, compact = true, action = onContinue)
        Action(getMore, theme, compact = true, action = onGetMore)
        Action(hub, theme, compact = true, action = onOpenHub)
        Action(stringResource(R.string.device_setup_skip), theme, compact = true, action = onSkip)
    }
}

/** Describe profile availability separately from the outcome of an individual Connect or Skip. */
internal fun controllerProfileNote(
    resources: Resources,
    targets: List<EmulatorMappingSpec>,
    installedCount: Int,
): String {
    val (direct, folders) = targets.partition { it.providerAuthority != null }
    return buildList {
        if (direct.isNotEmpty()) {
            add(resources.getString(R.string.device_setup_profiles_here, direct.joinToString { it.label }))
        }
        if (folders.isNotEmpty()) {
            add(resources.getString(R.string.device_setup_profiles_folder, folders.joinToString { it.label }))
        }
        if (installedCount > direct.size + folders.size) add(resources.getString(R.string.device_setup_profiles_other))
    }.joinToString(" ")
}

@StringRes
internal fun controllerPickerHelp(target: EmulatorMappingSpec): Int = when {
    target.id == "retroarch" -> R.string.device_setup_connect_retroarch
    target.id == "retroarch32" -> R.string.device_setup_connect_retroarch32
    EmulatorMappingProfiles.isPpsspp(target.id) -> R.string.device_setup_connect_ppsspp
    target.id == "flycast" -> R.string.device_setup_connect_flycast
    else -> R.string.device_setup_connect_help
}

@Composable
internal fun ControlsStepView(
    theme: Theme,
    controller: SetupController?,
    layout: ControllerFaceLayout,
    layoutConfirmed: Boolean,
    targets: List<EmulatorMappingSpec>,
    outdatedMappedCount: Int,
    profileNote: String?,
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
    val pad = if (conflict == null) controller?.match?.controller else conflict.controller
    val playerOne = EmulatorMappingProfiles.isPpsspp((conflict?.spec ?: current)?.id.orEmpty())
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WizardInsetCard(theme) {
            if (controller == null && conflict == null) {
                ControllerSetupStatus(theme, stringResource(R.string.device_setup_controller_checking))
            } else WizardRow {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val title = when {
                        conflict != null -> R.string.device_setup_review_controller
                        pad != null -> R.string.device_setup_active_controller
                        else -> null
                    }
                    if (title != null) Copy(stringResource(title),
                        theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 700, scale = 0.86f)
                    val label = pad?.name ?: stringResource(when {
                        playerOne && conflict != null -> R.string.device_setup_player_one
                        playerOne -> R.string.device_setup_controller_player_one
                        else -> R.string.device_setup_no_controller
                    })
                    Copy(label, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
                }
                if (conflict != null) {
                    Copy(stringResource(layoutLabel(conflict.layout)),
                        theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700)
                } else key(pad) {
                    PlatformLayoutToggleButton(theme = theme, layout = layout, onToggle = onToggleLayout)
                }
            }
            if (conflict == null && controller != null && outdatedMappedCount > 0) {
                val targetName = stringResource(layoutLabel(layout))
                WizardRow {
                    Copy(
                        pluralStringResource(
                            R.plurals.device_setup_outdated, outdatedMappedCount, outdatedMappedCount,
                        ),
                        theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.86f,
                    )
                    key(pad, layout) {
                        Action(
                            stringResource(R.string.device_setup_update_layout, targetName),
                            theme, compact = true, action = onReapplyOutdated,
                        )
                    }
                }
            } else if (conflict == null && !layoutConfirmed &&
                (controller?.match?.needsBottomButtonProbe == true || controller != null && playerOne && pad == null)
            ) {
                Copy(
                    stringResource(R.string.device_setup_layout_help),
                    theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
                )
            }
            if (conflict == null && !profileNote.isNullOrEmpty()) {
                Copy(profileNote, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.86f)
            }
        }
        if (conflict != null) {
            ControllerConflictCard(theme, conflict.spec, conflict.inspect, conflict.pspReview)
        } else if (current != null) {
            ControllerProfileCard(theme, current, targetIndex + 1, targets.size)
        } else {
            WizardInsetCard(theme) {
                val label = when {
                    profileNote == null -> R.string.device_setup_checking
                    targets.isEmpty() -> R.string.device_setup_no_targets
                    else -> R.string.device_setup_targets_done
                }
                Copy(stringResource(label), theme, MetricRole.BODY, ColorRole.TEXT)
            }
        }
    }
    WizardRow {
        when {
            conflict != null -> {
                Action(stringResource(R.string.device_setup_add_profile), theme, primary = true, compact = true) {
                    onResolveConflict(conflict, false)
                }
                val apply = if (conflict.inspect.primaryExists) R.string.device_setup_replace_profile
                    else R.string.controls_apply
                Action(stringResource(apply), theme, compact = true) {
                    onResolveConflict(conflict, true)
                }
                Action(stringResource(R.string.device_setup_keep_profile), theme,
                    compact = true, action = onCancelConflict)
            }
            current != null -> {
                if (controller != null) key(current, pad, layout) {
                    Action(stringResource(R.string.device_setup_connect, current.label), theme,
                        primary = true, compact = true) { onConnectCurrent(current) }
                }
                Action(stringResource(R.string.device_setup_skip_target, current.label), theme,
                    compact = true, action = onSkipCurrent)
                Action(stringResource(R.string.device_setup_skip_controls), theme, compact = true, action = onNext)
                Action(stringResource(R.string.device_setup_back), theme, compact = true, action = onBack)
            }
            else -> {
                Action(stringResource(R.string.device_setup_to_games), theme,
                    primary = true, compact = true, action = onNext)
                Action(stringResource(R.string.device_setup_back), theme, compact = true, action = onBack)
            }
        }
    }
}

@StringRes
internal fun layoutLabel(layout: ControllerFaceLayout): Int =
    if (layout == ControllerFaceLayout.XBOX) R.string.device_setup_xbox else R.string.device_setup_nintendo

@Composable
internal fun PlatformLayoutToggleButton(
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
    val label = stringResource(layoutLabel(layout))
    Row(
        Modifier
            .clip(shape)
            .defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.device_setup_switch_layout),
                onClick = onToggle,
            )
            .background(fill.copy(alpha = if (focused) 1f else 0.92f), shape)
            .border(borderWidth, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).background(accent, CircleShape))
        Copy(label, theme, MetricRole.CAPTION, ink = 0xFFFFFFFFL, weight = 700, scale = 0.86f)
    }
}

@Composable
private fun StorageFolderRow(
    theme: Theme,
    candidate: DetectedFolderCandidate,
    detailTag: String? = null,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val badgeText = stringResource(if (candidate.isPrimaryDrive) R.string.device_setup_internal
        else R.string.device_setup_external)
    val role = if (candidate.isPrimaryDrive) ColorRole.FOCUS else ColorRole.ACCENT
    val driveNote = detailTag ?: if (candidate.isPrimaryDrive) stringResource(R.string.device_setup_internal_storage)
        else stringResource(R.string.device_setup_external_storage, candidate.driveLabel)
    // Discovery is informational. Only the actions above these paths can open a folder picker.
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier
                .background(theme.ink(role).copy(alpha = 0.16f), shape)
                .border(1.dp, theme.ink(role).copy(alpha = 0.55f), shape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Copy(badgeText, theme, MetricRole.CAPTION, role, weight = 700, scale = 0.86f)
        }
        Copy("/${candidate.relativePath}", theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.92f)
        Copy(driveNote, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
    }
}

@Composable
internal fun ControllerConflictCard(
    theme: Theme, spec: EmulatorMappingSpec, inspect: SafInspectResult, pspReview: ControllerReview?,
) {
    WizardInsetCard(theme, accentBorder = true) {
        WizardRow {
            if (inspect.origin == MappingOrigin.USER_CUSTOMIZED) {
                WizardBadge(theme, stringResource(R.string.device_setup_custom))
            }
            Copy(spec.label, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
        }
        // Inspection diagnostics are for developers. Keep the warning and the user's choice translatable.
        val warning = when {
            pspReview != null -> R.string.controls_confirm_ppsspp
            !inspect.canMergeText -> R.string.device_setup_unsupported_details
            else -> R.string.device_setup_custom_details
        }
        Copy(stringResource(warning), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
        pspReview?.pspFileLabel()?.let {
            Copy(it, theme, MetricRole.CAPTION, ColorRole.TEXT, scale = 0.86f)
        }
    }
}

@Composable
internal fun ControllerProfileCard(theme: Theme, spec: EmulatorMappingSpec, position: Int, total: Int) {
    WizardInsetCard(theme, accentBorder = true) {
        WizardRow {
            WizardBadge(theme, stringResource(R.string.device_setup_emulator_progress, position, total))
            Copy(spec.label, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700)
            Copy(stringResource(spec.systemsSummary), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
        }
        Copy(
            stringResource(controllerPickerHelp(spec), spec.label),
            theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f,
        )
    }
}

@Composable
internal fun RomsStepView(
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
    WizardRow {
        Action(stringResource(R.string.device_setup_choose_folders), theme,
            primary = true, compact = true, action = onOpenFolders)
        Action(stringResource(R.string.device_setup_create_folders), theme, compact = true, action = onScaffoldMissing)
        Action(stringResource(R.string.device_setup_to_bios), theme, compact = true, action = onNext)
        Action(stringResource(R.string.device_setup_back), theme, compact = true, action = onBack)
    }
    Column(modifier) {
        WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
            val resources = LocalResources.current
            val drivesText = snapshot?.drives?.joinToString("  +  ") {
                if (it.isPrimary) resources.getString(R.string.device_setup_internal_storage)
                else resources.getString(R.string.device_setup_external_storage, it.label)
            } ?: stringResource(R.string.device_setup_check_storage)
            WizardRow {
                WizardBadge(theme, stringResource(R.string.device_setup_storage))
                Copy(drivesText, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.90f)
                Copy(stringResource(R.string.device_setup_read_only), theme,
                    MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
            }
            if (roms.isNotEmpty()) {
                roms.forEach { candidate -> StorageFolderRow(theme, candidate) }
            } else if (snapshot != null) {
                Copy(stringResource(R.string.device_setup_no_folders), theme,
                    MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
            }
            art.forEach { candidate ->
                StorageFolderRow(theme, candidate, stringResource(R.string.device_setup_shared_art))
            }
        }
    }
}

@Composable
internal fun BiosStepView(
    theme: Theme,
    snapshot: StorageDiscoverySnapshot?,
    onOpenBios: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bios = snapshot?.biosCandidates.orEmpty()
    val keys = snapshot?.keysCandidates.orEmpty()
    WizardRow {
        Action(stringResource(R.string.device_setup_configure_bios), theme,
            primary = true, compact = true, action = onOpenBios)
        Action(stringResource(R.string.device_setup_to_finish), theme, compact = true, action = onNext)
        Action(stringResource(R.string.device_setup_back), theme, compact = true, action = onBack)
    }
    Column(modifier) {
        WizardInsetCard(theme, Modifier.padding(vertical = 2.dp), accentBorder = true) {
            WizardRow {
                WizardBadge(theme, stringResource(R.string.device_setup_firmware))
                Copy(stringResource(R.string.device_setup_bios_title), theme,
                    MetricRole.CAPTION, ColorRole.TEXT, weight = 700, scale = 0.90f)
            }
            if (bios.isNotEmpty()) {
                bios.forEach { candidate ->
                    StorageFolderRow(theme, candidate, stringResource(R.string.device_setup_bios_folder))
                }
            } else {
                val label = if (snapshot == null) R.string.device_setup_check_storage
                    else R.string.device_setup_bios_help
                Copy(stringResource(label), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
            }
            keys.forEach { candidate ->
                StorageFolderRow(theme, candidate, stringResource(R.string.device_setup_keys))
            }
        }
    }
}

@Composable
private fun ScanStepView(
    theme: Theme,
    deviceModel: String,
    onBack: () -> Unit,
    onOpenFolders: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val folders = stringResource(R.string.folders_tile)
    Column(modifier) {
        WizardInsetCard(theme, accentBorder = true) {
            Copy(stringResource(R.string.device_setup_last_step, deviceModel), theme,
                MetricRole.BODY, ColorRole.TEXT, weight = 700)
            Copy(
                stringResource(R.string.device_setup_scan_help, folders, stringResource(R.string.scan_games)),
                theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.88f,
            )
        }
    }
    WizardRow {
        Action(stringResource(R.string.device_setup_open_library), theme,
            primary = true, compact = true, action = onFinish)
        Action(folders, theme, compact = true, action = onOpenFolders)
        Action(stringResource(R.string.device_setup_back), theme, compact = true, action = onBack)
    }
}

@Composable
private fun rememberControllerFolderPicker(
    choice: ControllerLayoutChoice,
    target: SetupProfileTarget?,
    packageRefreshTick: Int,
    onMessage: (String) -> Unit,
    onResult: (SetupProfileTarget, Int, Intent?, String?) -> Unit,
): (EmulatorMappingSpec) -> Unit {
    // Android can recreate the host in the picker, before discovery has re-populated the emulator list.
    val unavailable = stringResource(R.string.device_setup_picker_unavailable)
    val hint = rememberControllerPickerHint(target?.spec, packageRefreshTick)
    var pickerPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerInstalledAt by rememberSaveable { mutableStateOf(0L) }
    var reviewKey by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spec = pickerPackage?.let(EmulatorMappingProfiles::specForPackage)
        val installedAt = pickerInstalledAt
        val key = reviewKey
        pickerPackage = null
        pickerInstalledAt = 0L
        reviewKey = null
        if (spec != null && installedAt > 0L) {
            onResult(SetupProfileTarget(spec, installedAt), result.resultCode, result.data, key)
        } else onMessage(unavailable)
    }
    return { spec ->
        if (pickerPackage == null && target != null && target.spec == spec) {
            pickerPackage = spec.packageName
            pickerInstalledAt = target.installedAt
            reviewKey = choice.reviewKey()
            val request = EmulatorMappingProfiles.buildDirectJumpSafIntent(spec, hint)
            if (!tryOpenSetupPicker { launcher.launch(request) }) {
                pickerPackage = null
                pickerInstalledAt = 0L
                reviewKey = null
                onMessage(unavailable)
            }
        }
    }
}

@Composable
private fun rememberCreateFoldersAction(onMessage: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val unavailable = stringResource(R.string.device_setup_picker_unavailable)
    val currentOnMessage by rememberUpdatedState(onMessage)
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (uri != null) scope.launch {
            val message = withContext(Dispatchers.IO) { scaffoldFolders(context, uri) }
            currentOnMessage(message)
        }
    }
    return {
        if (!tryOpenSetupPicker { launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) }) {
            currentOnMessage(unavailable)
        }
    }
}

/** A device can lack a system picker, or a managed profile can deny it after discovery. */
internal fun tryOpenSetupPicker(open: () -> Unit): Boolean = try {
    open()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

private fun scaffoldFolders(context: Context, uri: Uri): String = try {
    val out = DeviceFolderScaffolder.createMissingInSafTree(context, uri)
    context.getString(R.string.device_setup_folder_result, out.created.size, out.alreadyPresent.size, out.failed.size)
} catch (_: Exception) {
    context.getString(R.string.device_setup_folder_failed)
}

private data class SafHandleOutcome(
    val message: String,
    val completed: SetupProfileTarget? = null,
    val conflict: PendingConflictState? = null,
)

private fun runSafOperation(context: Context, work: () -> SafHandleOutcome): SafHandleOutcome =
    try {
        work()
    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        throw cancelled
    } catch (_: DeviceSetupStore.InstallationChanged) {
        SafHandleOutcome(context.getString(R.string.launch264_installation_changed))
    } catch (old: ControllerDelivery.LegacyProfileConflict) {
        SafHandleOutcome(context.getString(R.string.controls_legacy_conflict, old.relativePath))
    } catch (missing: ControllerPad.Unavailable) {
        SafHandleOutcome(context.getString(missing.guidance))
    } catch (request: ReviewControls) {
        SafHandleOutcome(request.guidance(context))
    } catch (_: Exception) {
        SafHandleOutcome(context.getString(R.string.device_setup_write_failed))
    }

private fun handleSafGrantResult(
    context: Context,
    store: DeviceSetupStore,
    target: SetupProfileTarget,
    resultCode: Int,
    data: Intent?,
    reviewKey: String?,
): SafHandleOutcome {
    val spec = target.spec
    if (resultCode != Activity.RESULT_OK) {
        return SafHandleOutcome(context.getString(R.string.device_setup_target_skipped, spec.label), completed = target)
    }
    val uri = data?.data ?: return SafHandleOutcome(
        context.getString(R.string.device_setup_no_folder, spec.label),
    )
    if (!EmulatorSafVault.isAuthorityAllowed(uri.authority, spec.providerAuthority)) {
        return SafHandleOutcome(
            context.getString(R.string.device_setup_wrong_folder, spec.label),
        )
    }
    target.requireInstalled(store)
    val choice = store.controllerLayout(AndroidControllerProbe.detectAndMatchPrimary(context))
    choice.requireReviewed(reviewKey)
    val pad = choice.pad
    val layout = choice.layout
    return try {
        // The picker's temporary grant is sufficient for inspection. Persist only after the user accepts.
        val destination = ControllerDelivery.destinationForWrite(spec, uri, pad)
        EmulatorSafVault.requireProfileFolder(context, uri, destination)
        val inspect = EmulatorSafVault.inspectReadOnly(context, uri, destination)
        val pspReview = if (EmulatorMappingProfiles.isPpsspp(spec.id)) {
            ControllerDelivery.reviewPspWrite(context, store, spec, uri, pad, layout, inspect.existingSha256,
                expectedInstalledAt = target.installedAt)
        } else null
        val custom = inspect.origin == MappingOrigin.USER_CUSTOMIZED
        if (custom || pspReview != null) {
            SafHandleOutcome(
                if (custom) context.getString(R.string.device_setup_existing_controls, spec.label) else "",
                conflict = PendingConflictState(target, uri, inspect, data.flags, destination, pad, layout, pspReview),
            )
        } else {
            applyAndRecordDefault(context, store, target, uri, pad, layout, inspect.existingSha256, data.flags)
            val receipt = activeProfileReceipt(spec, backedUp = inspect.primaryExists)
            SafHandleOutcome(context.getString(receipt, spec.label), completed = target)
        }
    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        throw cancelled
    } catch (_: EmulatorSafVault.MissingProfileFolder) {
        SafHandleOutcome(context.getString(controllerPickerHelp(spec), spec.label))
    }
}

@StringRes
internal fun activeProfileReceipt(spec: EmulatorMappingSpec, backedUp: Boolean): Int = when {
    EmulatorMappingProfiles.isPpsspp(spec.id) ->
        if (backedUp) R.string.controls_ppsspp_backup else R.string.controls_ppsspp_file
    backedUp -> R.string.device_setup_controls_replaced
    else -> R.string.device_setup_controls_ready
}

private fun toggleFaceLayout(current: ControllerFaceLayout): ControllerFaceLayout =
    if (current == ControllerFaceLayout.NINTENDO) ControllerFaceLayout.XBOX else ControllerFaceLayout.NINTENDO

private fun resolveConflictChoice(
    context: Context,
    store: DeviceSetupStore,
    state: PendingConflictState,
    makeDefault: Boolean,
): String {
    state.target.requireInstalled(store)
    state.requireController(store.controllerLayout(AndroidControllerProbe.detectAndMatchPrimary(context)))
    val pad = state.controller
    val layout = state.layout
    if (ControllerDelivery.destinationForWrite(state.spec, state.treeUri, pad) != state.destination) {
        throw ControllerPad.Unavailable(R.string.device_setup_controller_changed)
    }
    if (makeDefault) {
        applyAndRecordDefault(context, store, state.target, state.treeUri, pad, layout,
            state.inspect.existingSha256, state.grantFlags, state.pspReview)
        val receipt = activeProfileReceipt(state.spec, backedUp = state.inspect.primaryExists)
        return context.getString(receipt, state.spec.label)
    }
    ControllerDelivery.apply(context, store, state.spec, state.treeUri, pad, layout, true,
        state.inspect.existingSha256, pickedFlags = state.grantFlags, expectedInstalledAt = state.target.installedAt)
    return context.getString(R.string.device_setup_controls_added, state.spec.label)
}

internal fun ReviewControls.guidance(context: Context): String =
    if (review.action == ControllerAction.SECONDARY) {
        context.getString(R.string.controls_extra_review_needed, context.getString(R.string.controls_update_extra))
    } else {
        context.getString(R.string.controls_review_needed)
    }

private fun applyAndRecordDefault(
    context: Context,
    store: DeviceSetupStore,
    target: SetupProfileTarget,
    treeUri: Uri,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
    inspectedSha256: String,
    pickedFlags: Int,
    approval: ControllerReview? = null,
) {
    ControllerDelivery.apply(context, store, target.spec, treeUri, pad, layout, false, inspectedSha256, approval,
        pickedFlags = pickedFlags, expectedInstalledAt = target.installedAt)
}

internal fun installedProfileTargets(context: Context): List<EmulatorMappingSpec> =
    discoverSetupProfiles(context).map { it.spec }

private fun discoverSetupProfiles(context: Context): List<SetupProfileTarget> =
    EmulatorMappingProfiles.ALL_SPECS.mapNotNull { spec ->
        val info = try {
            context.packageManager.getPackageInfo(spec.packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return@mapNotNull null
        }
        if (info.applicationInfo?.enabled != true || info.firstInstallTime <= 0L) return@mapNotNull null
        if (spec.providerAuthority != null && !EmulatorMappingProfiles.hasExportedDocumentsProvider(context, spec)) {
            return@mapNotNull null
        }
        if (!EmulatorMappingProfiles.canRequestControllerTree(spec, info.versionName)) return@mapNotNull null
        SetupProfileTarget(spec, info.firstInstallTime)
    }

private fun findOutdatedMappedTargets(
    context: Context,
    store: DeviceSetupStore,
    targets: List<SetupProfileTarget>,
    desiredLayout: ControllerFaceLayout,
): List<EmulatorMappingSpec> {
    val persisted = context.persistedControlsTrees()
    return targets.mapNotNull { target ->
        val spec = target.spec
        val rec = store.recordFor(spec.packageName)
        if (!DeviceSetupDecisions.controlsBelongTo(rec, target.installedAt)) return@mapNotNull null
        val uri = store.savedSafTreeUri(spec.packageName)?.let(Uri::parse)
        val hasGrant = uri != null && uri in persisted
        spec.takeIf { DeviceSetupDecisions.needsLayoutUpdate(rec, desiredLayout, hasGrant) }
    }
}

internal fun reapplySavedEmulatorsToLayout(
    context: Context,
    store: DeviceSetupStore,
    targets: List<EmulatorMappingSpec>,
    pad: DetectedController?,
    layout: ControllerFaceLayout,
): String = reapplyControllerProfiles(context.resources, targets, layout) { spec ->
    val uri = store.savedSafTreeUri(spec.packageName)?.let(Uri::parse) ?: return@reapplyControllerProfiles false
    val rec = store.recordFor(spec.packageName)
    ControllerDelivery.apply(context, store, spec, uri, pad, layout, rec.mappedSecondaryOnly, bulk = true,
        expectedInstalledAt = rec.mappedFirstInstallTime)
    true
}

/** A missing or ambiguous pad for one profile does not prevent an independent player-one update. */
internal fun reapplyControllerProfiles(
    resources: Resources,
    targets: List<EmulatorMappingSpec>,
    layout: ControllerFaceLayout,
    update: (EmulatorMappingSpec) -> Boolean,
): String {
    var updated = 0
    var missingPad = 0
    val advice = mutableSetOf<Int>()
    var review = false
    for (spec in targets) {
        try {
            if (update(spec)) updated++
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (_: ReviewControls) {
            review = true
        } catch (_: ControllerDelivery.LegacyProfileConflict) {
            review = true
        } catch (missing: ControllerPad.Unavailable) {
            missingPad++
            advice += missing.guidance
        } catch (_: Exception) {
        }
    }
    val label = resources.getString(layoutLabel(layout))
    val padHelp = advice.sorted().joinToString(" ") { resources.getString(it) }
    val summary = when {
        review -> resources.getString(R.string.controls_bulk_review, updated, targets.size)
        missingPad > 0 && missingPad == targets.size -> return padHelp
        updated == 0 -> resources.getString(R.string.device_setup_update_failed)
        updated + missingPad < targets.size ->
            resources.getString(R.string.device_setup_update_partial, updated, targets.size, label)
        else -> resources.getQuantityString(R.plurals.device_setup_updated, updated, updated, label)
    }
    return if (missingPad > 0) "$summary $padHelp" else summary
}

internal fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
    context.packageManager.getPackageInfo(packageName, 0).applicationInfo?.enabled == true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

private suspend fun loadScannedRomPlatforms(context: Context): Set<String> = try {
    FirstRunAutoSetup.scannedRomPlatforms(
        LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null),
    )
} catch (_: RuntimeException) {
    emptySet()
}
