/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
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
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/**
 * Interactive Emulators & Cores Settings Hub backed by [EmulatorsHubViewModel]:
 * - `Installed` view: auto-detected standalone emulators & RetroArch builds with verified core counts,
 *   direct launch (`A`) and Android App Info (`X` or touch `Info` button, zero dead focus stops).
 * - `By System` view: per-system readiness and durable default emulator/RetroArch core picker (`A`).
 * - `L1`/`R1` switches tabs; compact single-row header fits 2+ full card rows on 1080p handhelds.
 */
@Composable
internal fun EmulatorsHubPage(
    theme: Theme,
    onOpenBios: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalActivity.current as? ViewModelStoreOwner
    val vm = remember(owner) {
        owner?.let { ViewModelProvider(it)[EmulatorsHubViewModel::class.java] } ?: EmulatorsHubViewModel()
    }
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val bridge = remember(context) { ObtainiumBridge(context) }
    val uiState by vm.state.collectAsState()
    var sourcesModal by remember { mutableStateOf<ObtainiumModal?>(null) }
    var pickingSystem by remember { mutableStateOf<SystemDefaultSummary?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val entryFocus = remember { FocusRequester() }

    LaunchedEffect(context) { vm.ensureLoaded(context) }
    LaunchedEffect(Unit) { runCatching { entryFocus.requestFocus() } }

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
                vm.setSystemDefault(context, pickedSystem.platformId, option?.routeId) { ok ->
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
            if (event.type == KeyEventType.KeyDown &&
                (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_L1 ||
                    event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_R1)
            ) {
                vm.toggleTab()
                true
            } else false
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Compact single-row header so 2+ full card rows fit cleanly on 1080p handheld screens.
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
                stringResource(R.string.emulators_hub_tab_installed),
                theme,
                Modifier.focusRequester(entryFocus),
                primary = uiState.tab == EmulatorsHubTab.INSTALLED,
                compact = true,
            ) { vm.selectTab(EmulatorsHubTab.INSTALLED) }
            Action(
                stringResource(R.string.emulators_hub_tab_systems),
                theme,
                primary = uiState.tab == EmulatorsHubTab.BY_SYSTEM,
                compact = true,
            ) { vm.selectTab(EmulatorsHubTab.BY_SYSTEM) }
            Action(stringResource(R.string.emulators_hub_sources), theme, compact = true) {
                sourcesModal = ObtainiumModal()
            }
            Action(stringResource(R.string.emulators_hub_bios), theme, compact = true, action = onOpenBios)
            Action(stringResource(R.string.emulators_hub_refresh), theme, compact = true) {
                feedback = null
                vm.refresh(context)
            }
        }
        feedback?.let { msg ->
            Copy(msg, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 600, maxLines = 1)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            when {
                uiState.loading -> Panel(theme) {
                    Copy(stringResource(R.string.tile_counting), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
                uiState.tab == EmulatorsHubTab.INSTALLED -> {
                    if (uiState.installed.isEmpty()) {
                        Panel(theme) {
                            Copy(stringResource(R.string.emulators_hub_none_installed), theme,
                                MetricRole.CAPTION, ColorRole.MUTED)
                        }
                    } else {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val cols = if (maxWidth >= 520.dp) 2 else 1
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                uiState.installed.chunked(cols).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        row.forEach { item ->
                                            EmulatorCard(
                                                theme = theme,
                                                item = item,
                                                shape = cardShape,
                                                modifier = Modifier.weight(1f),
                                                onOpen = { openEmulatorApp(item) },
                                                onInfo = { openAppInfo(item.packageName) },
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
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cols = if (maxWidth >= 520.dp) 2 else 1
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            uiState.systems.chunked(cols).forEach { row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { sys ->
                                        SystemDefaultCard(
                                            theme = theme,
                                            system = sys,
                                            shape = cardShape,
                                            saving = uiState.savingPlatformId == sys.platformId,
                                            modifier = Modifier.weight(1f),
                                            onPick = {
                                                if (sys.availablePlayers.isNotEmpty()) pickingSystem = sys
                                                else sourcesModal = ObtainiumModal()
                                            },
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
        val hintRes = if (uiState.tab == EmulatorsHubTab.INSTALLED) {
            R.string.hint_emulators_bar
        } else {
            R.string.hint_emulators_systems_bar
        }
        GamepadHintBar(theme, stringResource(hintRes))
    }
}

@Composable
private fun EmulatorCard(
    theme: Theme,
    item: InstalledEmulatorSummary,
    shape: androidx.compose.ui.graphics.Shape,
    onOpen: () -> Unit,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val isRetroArch = item.coreStatus !is RetroArchCoreStatus.NotRetroArch
    val borderColor = when {
        focused -> theme.ink(ColorRole.FOCUS)
        isRetroArch -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.50f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.28f)
    }
    val systemsPreview = remember(item.systems) { item.systems.take(4).joinToString(", ") }
    val moreCount = (item.systems.size - 4).coerceAtLeast(0)
    val systemsLine = if (moreCount > 0) {
        "$systemsPreview ${pluralStringResource(R.plurals.emulators_hub_more_systems, moreCount, moreCount)}"
    } else systemsPreview

    // Single crisp gamepad focus stop per card: A opens the emulator, X opens App Info.
    // Touch users can also tap the card to open or the non-focusable Info pill directly.
    Column(
        modifier
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_X) {
                    onInfo()
                    true
                } else false
            }
            .clickable(onClick = onOpen)
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), shape)
            .border(if (focused) 2.dp else 1.dp, borderColor, shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f)) {
                Copy(item.label, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT,
                    weight = 700, maxLines = 1)
            }
            Row(
                Modifier.padding(start = 6.dp)
                    .focusProperties { canFocus = false }
                    .clip(shape)
                    .clickable(onClick = onInfo)
                    .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), shape)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Copy(stringResource(R.string.emulators_hub_app_info), theme, MetricRole.CAPTION,
                    ColorRole.MUTED, weight = 600, maxLines = 1, scale = 0.82f)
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
    val borderColor = when {
        focused -> theme.ink(ColorRole.FOCUS)
        system.activePlayerLabel != null -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.55f)
        ready -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.35f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.22f)
    }
    val defaultText = when {
        saving -> stringResource(R.string.tile_counting)
        !ready -> stringResource(R.string.emulators_hub_default_none)
        system.activePlayerLabel != null -> stringResource(
            R.string.emulators_hub_default_label,
            system.activePlayerLabel!!,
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
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), shape)
            .border(if (focused) 2.dp else 1.dp, borderColor, shape)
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
        Panel(theme) {
            Copy(stringResource(R.string.emulators_hub_pick_title, system.displayName), theme,
                MetricRole.HEAD, ColorRole.ACCENT, weight = 700)
            Column(
                Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Action(
                    stringResource(R.string.emulators_hub_default_auto),
                    theme,
                    primary = system.activeRouteId == null,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                ) { onChoose(null) }
                system.availablePlayers.forEach { option ->
                    Action(
                        option.label,
                        theme,
                        primary = system.activeRouteId == option.routeId,
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                    ) { onChoose(option) }
                }
            }
            Action(stringResource(R.string.view_close), theme, compact = true, action = onDismiss)
        }
    }
}
