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
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.launcher.BindSettingsDeckDialog
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.rememberAnimatedColor
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.GamepadHintBar
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.ManualGlassBadge
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ObtainiumBridge
import com.goldenageretro.launcher.apps.ObtainiumModal
import com.goldenageretro.launcher.apps.ObtainiumSourcesDialog
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.apps.sendToObtainium
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.primaryFocus
import com.goldenageretro.launcher.tileFrame
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.launch

@Composable
private fun rememberHubViewModel(): EmulatorsHubViewModel {
    val context = LocalContext.current
    val owner = LocalActivity.current as? ViewModelStoreOwner
    val vm = remember(owner, context) {
        val factory = EmulatorsHubViewModel.factory(context)
        owner?.let { ViewModelProvider(it, factory)[EmulatorsHubViewModel::class.java] }
            ?: factory.create(EmulatorsHubViewModel::class.java)
    }
    DisposableEffect(owner, vm) {
        onDispose { if (owner == null) vm.closeFallback() }
    }
    return vm
}

/**
 * Interactive Emulators & Cores Settings Hub backed by [EmulatorsHubViewModel]:
 * - `Installed` view: auto-detected standalone emulators & RetroArch builds with verified core counts,
 *   direct launch (`A`), Android App Info (`X` or touch `Info`), and inline RetroArch core-folder access grant.
 * - `By System` view: per-system readiness and durable default emulator/RetroArch core picker (`A`).
 * - `L1`/`R1` switches tabs; compact single-row header fits 3 full card rows on 1080p handhelds.
 */
@Composable
internal fun EmulatorsHubPage(
    theme: Theme,
    onOpenBios: () -> Unit,
) {
    val context = LocalContext.current
    val vm = rememberHubViewModel()
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val bridge = remember(context) { ObtainiumBridge(context) }
    val coreAccess = remember(context) { RetroArchCoreAccess(context) }
    val uiState by vm.state.collectAsState()
    var sourcesModal by remember { mutableStateOf<ObtainiumModal?>(null) }
    var pickingSystem by remember { mutableStateOf<SystemDefaultSummary?>(null) }
    var managingEmulatorPkg by rememberSaveable { mutableStateOf<String?>(null) }
    // Reject lower-screen navigation even before the dialog window attaches, including restored Manage requests.
    BindSettingsDeckDialog { sourcesModal != null || pickingSystem != null || managingEmulatorPkg != null }
    val managingEmulator = remember(managingEmulatorPkg, uiState.installed) {
        managingEmulatorPkg?.let { pkg -> uiState.installed.firstOrNull { it.packageName == pkg } }
    }
    // Wait for restored inventory before dismissing. Both bumper handlers read the saved package.
    if (!uiState.loading && managingEmulatorPkg != null && managingEmulator == null) {
        SideEffect { managingEmulatorPkg = null }
    }
    var feedback by remember { mutableStateOf<String?>(null) }
    val entryFocus = remember { FocusRequester() }

    val corePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val req = vm.pendingCoreRequest
        vm.pendingCoreRequest = null
        val data = res.data
        if (req == null || res.resultCode != Activity.RESULT_OK || data == null) {
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val outcome = coreAccess.retain(req, data)
            if (outcome == RetroArchCoreAccessResult.Granted) {
                feedback = resources.getString(R.string.emulators_hub_cores_granted)
                vm.refresh()
            } else {
                feedback = resources.getString(R.string.emulators_hub_cores_not_granted)
            }
        }
    }

    fun requestRetroArchCoreAccess(packageName: String) {
        scope.launch {
            val req = coreAccess.prepare(packageName)
            if (req == null) {
                feedback = resources.getString(R.string.emulators_hub_cores_not_granted)
                return@launch
            }
            vm.pendingCoreRequest = req
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, req.initialUri)
            if (runCatching { corePicker.launch(intent) }.isFailure) {
                vm.pendingCoreRequest = null
                feedback = resources.getString(R.string.emulators_hub_cores_not_granted)
            }
        }
    }

    LaunchedEffect(vm) { vm.ensureLoaded() }
    DisposableEffect(lifecycle, vm) {
        var skippedInitialResume = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (skippedInitialResume) vm.refresh() else skippedInitialResume = true
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { runCatching { entryFocus.requestFocus() } }
    val hostActivity = LocalActivity.current as? MainActivity
    DisposableEffect(hostActivity, vm) {
        val handler: (Int) -> Boolean = { keyCode ->
            if (sourcesModal == null && pickingSystem == null && managingEmulatorPkg == null &&
                (keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_R1)
            ) {
                vm.toggleTab()
                true
            } else false
        }
        hostActivity?.unhandledBumper = handler
        onDispose {
            if (hostActivity?.unhandledBumper === handler) hostActivity.unhandledBumper = null
        }
    }

    val activeModal = sourcesModal
    if (activeModal != null) {
        ObtainiumSourcesDialog(
            theme = theme,
            modal = activeModal,
            onSend = {
                if (sourcesModal === activeModal && liveStarted(lifecycle)) {
                    sendToObtainium(activeModal, bridge, scope) { liveStarted(lifecycle) }
                }
            },
            onWebsite = {
                if (sourcesModal === activeModal && activeModal.pending == null && liveStarted(lifecycle)) {
                    activeModal.website(bridge.openWebsite())
                }
            },
            onClose = {
                activeModal.retire()
                sourcesModal = null
            },
        )
    }

    val pickedSystem = pickingSystem
    if (pickedSystem != null) {
        SystemDefaultPickerDialog(
            theme = theme,
            system = pickedSystem,
            onChoose = { option ->
                pickingSystem = null
                val chosenName = option?.label ?: resources.getString(R.string.emulators_hub_default_auto)
                vm.setSystemDefault(pickedSystem.platformId, option?.routeId) { ok ->
                    feedback = if (ok) {
                        resources.getString(R.string.emulators_hub_saved_default, pickedSystem.displayName, chosenName)
                    } else {
                        resources.getString(R.string.emulators_hub_save_failed, pickedSystem.displayName)
                    }
                }
            },
            onDismiss = { pickingSystem = null },
        )
    }

    managingEmulator?.let { active -> EmulatorManageDialog(theme, active) { managingEmulatorPkg = null } }

    fun openEmulatorApp(item: InstalledEmulatorSummary) {
        val intent = context.packageManager.getLaunchIntentForPackage(item.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent != null && runCatching { context.startActivity(intent) }.isSuccess) {
            feedback = null
        } else {
            feedback = resources.getString(R.string.emulators_hub_cannot_open, item.label)
        }
    }

    fun openAppInfo(packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    val cardShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Column(
        Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (sourcesModal == null && pickingSystem == null && managingEmulatorPkg == null &&
                event.type == KeyEventType.KeyDown &&
                event.nativeKeyEvent.repeatCount == 0 &&
                (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_L1 ||
                    event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_R1)
            ) {
                vm.toggleTab()
                true
            } else false
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        EmulatorsHubHeaderBar(
            theme = theme, uiState = uiState, entryFocus = entryFocus,
            onSelectTab = vm::selectTab,
            onOpenSources = { sourcesModal = ObtainiumModal() },
            onOpenBios = onOpenBios,
            onRefresh = { feedback = null; vm.refresh() },
        )
        feedback?.let { msg ->
            Copy(msg, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600, maxLines = 2)
        }
        EmulatorsHubTabContent(
            theme = theme, uiState = uiState, cardShape = cardShape,
            onOpenEmulator = ::openEmulatorApp, onOpenAppInfo = ::openAppInfo,
            onManageEmulator = { managingEmulatorPkg = it.packageName },
            onGrantCores = ::requestRetroArchCoreAccess,
            onPickSystem = { sys ->
                if (sys.availablePlayers.isNotEmpty()) pickingSystem = sys else sourcesModal = ObtainiumModal()
            },
            modifier = Modifier.weight(1f),
        )
        val hintRes = when {
            uiState.tab == EmulatorsHubTab.BY_SYSTEM -> R.string.hint_emulators_systems_bar
            uiState.unverifiedRetroArchPackages.isNotEmpty() -> R.string.hint_emulators_grant_bar
            else -> R.string.hint_emulators_bar
        }
        GamepadHintBar(theme, stringResource(hintRes))
    }
}

@Composable
private fun EmulatorsHubHeaderBar(
    theme: Theme,
    uiState: EmulatorsHubUiState,
    entryFocus: FocusRequester,
    onSelectTab: (EmulatorsHubTab) -> Unit,
    onOpenSources: () -> Unit,
    onOpenBios: () -> Unit,
    onRefresh: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Copy(stringResource(R.string.emulators_hub_title), theme, MetricRole.BODY, ColorRole.ACCENT, weight = 700)
        if (!uiState.loading) {
            val n = uiState.installed.size
            ManualGlassBadge(theme, pluralStringResource(R.plurals.emulators_tile_state, n, n))
        }
        Action(
            stringResource(R.string.emulators_hub_tab_installed), theme,
            Modifier.primaryFocus(LocalPrimary.current).focusRequester(entryFocus),
            primary = uiState.tab == EmulatorsHubTab.INSTALLED, compact = true,
        ) { onSelectTab(EmulatorsHubTab.INSTALLED) }
        Action(
            stringResource(R.string.emulators_hub_tab_systems), theme,
            primary = uiState.tab == EmulatorsHubTab.BY_SYSTEM, compact = true,
        ) { onSelectTab(EmulatorsHubTab.BY_SYSTEM) }
        Action(stringResource(R.string.emulators_hub_sources), theme, compact = true, action = onOpenSources)
        Action(stringResource(R.string.emulators_hub_bios), theme, compact = true, action = onOpenBios)
        Action(stringResource(R.string.emulators_hub_refresh), theme, compact = true, action = onRefresh)
    }
}

@Composable
private fun EmulatorsHubTabContent(
    theme: Theme,
    uiState: EmulatorsHubUiState,
    cardShape: androidx.compose.ui.graphics.Shape,
    onOpenEmulator: (InstalledEmulatorSummary) -> Unit,
    onOpenAppInfo: (String) -> Unit,
    onManageEmulator: (InstalledEmulatorSummary) -> Unit,
    onGrantCores: (String) -> Unit,
    onPickSystem: (SystemDefaultSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            uiState.loading -> Panel(theme) {
                Copy(stringResource(R.string.tile_counting), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            uiState.tab == EmulatorsHubTab.INSTALLED -> {
                if (uiState.installed.isEmpty()) {
                    Panel(theme) {
                        Copy(
                            stringResource(R.string.emulators_hub_none_installed), theme,
                            MetricRole.CAPTION, ColorRole.MUTED,
                        )
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cols = if (maxWidth >= 520.dp) 2 else 1
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            uiState.installed.chunked(cols).forEach { row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { item ->
                                        EmulatorCard(
                                            theme = theme, item = item, shape = cardShape,
                                            modifier = Modifier.weight(1f),
                                            onOpen = { onOpenEmulator(item) },
                                            onInfo = { onOpenAppInfo(item.packageName) },
                                            onManage = { onManageEmulator(item) },
                                            onGrantCores = if (item.coreStatus is RetroArchCoreStatus.Unverified) {
                                                { onGrantCores(item.packageName) }
                                            } else null,
                                        )
                                    }
                                    if (cols == 2 && row.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val unverified = uiState.unverifiedRetroArchPackages
                if (unverified.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth()
                            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), cardShape)
                            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.45f), cardShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Copy(
                            stringResource(R.string.emulators_hub_unverified_banner), theme,
                            MetricRole.CAPTION, ColorRole.TEXT, scale = 0.80f,
                        )
                        unverified.forEach { ra ->
                            Action(
                                "${stringResource(R.string.emulators_hub_grant_cores)}: ${ra.label}",
                                theme, compact = true,
                            ) { onGrantCores(ra.packageName) }
                        }
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val cols = if (maxWidth >= 520.dp) 2 else 1
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        uiState.systems.chunked(cols).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { sys ->
                                    SystemDefaultCard(
                                        theme = theme, system = sys, shape = cardShape,
                                        saving = uiState.savingPlatformId == sys.platformId,
                                        modifier = Modifier.weight(1f), onPick = { onPickSystem(sys) },
                                    )
                                }
                                if (cols == 2 && row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmulatorCard(
    theme: Theme,
    item: InstalledEmulatorSummary,
    shape: androidx.compose.ui.graphics.Shape,
    onOpen: () -> Unit,
    onInfo: () -> Unit,
    onManage: () -> Unit,
    onGrantCores: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var selectHeld by remember { mutableStateOf(false) }
    val isRetroArch = item.coreStatus !is RetroArchCoreStatus.NotRetroArch
    val borderState = rememberAnimatedColor(
        when {
            focused -> theme.ink(ColorRole.FOCUS)
            isRetroArch -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.50f)
            else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.28f)
        },
    )
    val surfaceState = rememberAnimatedColor(
        theme.ink(ColorRole.INSET).copy(alpha = if (focused) 0.96f else 0.88f),
    )
    val borderWidth = if (focused) 2.dp else 1.dp
    val systemsPreview = remember(item.systems) { item.systems.take(4).joinToString(", ") }
    val moreCount = (item.systems.size - 4).coerceAtLeast(0)
    val systemsLine = if (moreCount > 0) {
        "$systemsPreview ${pluralStringResource(R.plurals.emulators_hub_more_systems, moreCount, moreCount)}"
    } else systemsPreview

    Column(
        modifier
            .clip(shape)
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) selectHeld = false
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT) {
                    if (event.type == KeyEventType.KeyDown) {
                        if (native.repeatCount == 0) selectHeld = true
                        return@onPreviewKeyEvent true
                    }
                    if (event.type == KeyEventType.KeyUp) {
                        val fire = selectHeld && !native.isCanceled
                        selectHeld = false
                        if (fire) onManage()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                if (event.type != KeyEventType.KeyDown || native.repeatCount > 0) return@onPreviewKeyEvent false
                when (native.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_X -> { onInfo(); true }
                    KeyEvent.KEYCODE_BUTTON_Y -> if (onGrantCores != null) { onGrantCores(); true } else false
                    else -> false
                }
            }
            .combinedClickable(
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onOpen,
                onLongClick = onManage,
            )
            .tileFrame(shape, borderWidth, borderState, surfaceState)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f)) {
                Copy(item.label, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                    weight = 700, maxLines = 1)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onGrantCores != null) {
                    Box(
                        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(shape)
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onGrantCores),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            Modifier.border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.60f), shape)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Copy(stringResource(R.string.emulators_hub_grant_cores_short), theme, MetricRole.CAPTION,
                                ColorRole.FOCUS, weight = 600, maxLines = 1, scale = 0.80f)
                        }
                    }
                }
                Box(
                    Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(shape)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onManage),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier.border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.50f), shape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Copy(stringResource(R.string.emulators_hub_manage), theme, MetricRole.CAPTION,
                            ColorRole.ACCENT, weight = 600, maxLines = 1, scale = 0.80f)
                    }
                }
                Box(
                    Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(shape)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onInfo),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier.border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), shape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Copy(stringResource(R.string.emulators_hub_app_info), theme, MetricRole.CAPTION,
                            ColorRole.MUTED, weight = 600, maxLines = 1, scale = 0.80f)
                    }
                }
            }
        }
        Copy(systemsLine, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.85f)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Copy(
                pluralStringResource(R.plurals.emulators_hub_systems_count, item.systems.size, item.systems.size),
                theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600, maxLines = 1, scale = 0.86f,
            )
            val statusText = when (val cs = item.coreStatus) {
                is RetroArchCoreStatus.Verified -> pluralStringResource(
                    R.plurals.emulators_hub_cores_verified, cs.count, cs.count,
                )
                RetroArchCoreStatus.Unverified -> stringResource(R.string.emulators_hub_cores_unverified)
                RetroArchCoreStatus.NotRetroArch -> stringResource(R.string.emulators_hub_standalone)
            }
            val statusRole = when (item.coreStatus) {
                is RetroArchCoreStatus.Verified -> ColorRole.FOCUS
                else -> ColorRole.MUTED
            }
            Copy("· $statusText", theme, MetricRole.CAPTION, statusRole, weight = 600, maxLines = 1, scale = 0.85f)
        }
    }
}

@Composable
private fun SystemDefaultCard(
    theme: Theme,
    system: SystemDefaultSummary,
    shape: androidx.compose.ui.graphics.Shape,
    saving: Boolean,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val ready = system.availablePlayers.isNotEmpty()
    val borderState = rememberAnimatedColor(
        when {
            focused -> theme.ink(ColorRole.FOCUS)
            system.activePlayerLabel != null -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.55f)
            ready -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.35f)
            else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.22f)
        },
    )
    val surfaceState = rememberAnimatedColor(
        theme.ink(ColorRole.INSET).copy(alpha = if (focused) 0.96f else 0.88f),
    )
    val borderWidth = if (focused) 2.dp else 1.dp
    val activeLabel = system.activePlayerLabel
    val defaultText = when {
        saving -> stringResource(R.string.tile_counting)
        !ready -> stringResource(R.string.emulators_hub_default_none)
        activeLabel != null -> stringResource(
            R.string.emulators_hub_default_label,
            activeLabel,
        )
        else -> stringResource(
            R.string.emulators_hub_default_label,
            stringResource(R.string.emulators_hub_default_auto),
        )
    }
    Column(
        modifier
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onPick)
            .tileFrame(shape, borderWidth, borderState, surfaceState)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Copy(system.displayName, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                    weight = 700, maxLines = 1)
            }
            val badgeText = if (ready) {
                pluralStringResource(
                    R.plurals.emulators_hub_players_available,
                    system.availablePlayers.size,
                    system.availablePlayers.size,
                )
            } else stringResource(R.string.emulators_hub_sources)
            Copy(badgeText, theme, MetricRole.CAPTION, if (ready) ColorRole.FOCUS else ColorRole.MUTED,
                weight = 600, maxLines = 1, scale = 0.82f)
        }
        Copy(
            defaultText,
            theme,
            MetricRole.CAPTION,
            if (system.activePlayerLabel != null) ColorRole.ACCENT else ColorRole.MUTED,
            weight = 600,
            maxLines = 1,
            scale = 0.86f,
        )
    }
}

@Composable
private fun SystemDefaultPickerDialog(
    theme: Theme,
    system: SystemDefaultSummary,
    onChoose: (SystemPlayerOption?) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val initialFocus = remember { FocusRequester() }
        val window = LocalWindowInfo.current
        LaunchedEffect(system.platformId, window.isWindowFocused) {
            if (window.isWindowFocused) runCatching { initialFocus.requestFocus() }
        }
        Panel(theme) {
            Copy(stringResource(R.string.emulators_hub_pick_title, system.displayName), theme,
                MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
            Column(
                Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val hasMatchingOption = system.activeRouteId != null &&
                    system.availablePlayers.any { it.routeId == system.activeRouteId }
                val autoFocused = !hasMatchingOption
                Action(
                    stringResource(R.string.emulators_hub_default_auto),
                    theme,
                    if (autoFocused) Modifier.fillMaxWidth().focusRequester(initialFocus) else Modifier.fillMaxWidth(),
                    primary = system.activeRouteId == null,
                    compact = true,
                ) { onChoose(null) }
                system.availablePlayers.forEach { option ->
                    val isSelected = system.activeRouteId == option.routeId
                    val itemMod = if (isSelected) Modifier.fillMaxWidth().focusRequester(initialFocus)
                    else Modifier.fillMaxWidth()
                    Action(
                        option.label,
                        theme,
                        itemMod,
                        primary = isSelected,
                        compact = true,
                    ) { onChoose(option) }
                }
            }
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
        }
    }
}
