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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.LocalActivity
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
 * Interactive Settings hub for Emulators & Cores, backed by [EmulatorsHubViewModel]:
 * displays installed emulators, their actual supported systems, verified RetroArch core counts,
 * one-tap direct emulator launch & Android App Info, plus Obtainium App Sources and BIOS Files.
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
    var launchFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) { vm.ensureLoaded(context) }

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

    fun openEmulatorApp(item: InstalledEmulatorSummary) {
        val intent = context.packageManager.getLaunchIntentForPackage(item.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent != null && runCatching { context.startActivity(intent) }.isSuccess) {
            launchFeedback = null
        } else {
            launchFeedback = resources.getString(R.string.emulators_hub_cannot_open, item.label)
        }
    }

    fun openAppInfo(packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    val cardShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val gap = theme.metric(MetricRole.GAP).dp
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Copy(stringResource(R.string.emulators_hub_title), theme, MetricRole.HEAD, ColorRole.ACCENT,
                        weight = 700)
                    if (!uiState.loading) {
                        val n = uiState.installed.size
                        ManualGlassBadge(theme, pluralStringResource(R.plurals.emulators_tile_state, n, n))
                    }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap / 2),
                    verticalArrangement = Arrangement.spacedBy(gap / 2)) {
                    Action(stringResource(R.string.emulators_hub_refresh), theme, primary = true, compact = true) {
                        launchFeedback = null
                        vm.refresh(context)
                    }
                    Action(stringResource(R.string.emulators_hub_sources), theme, compact = true) {
                        sourcesModal = ObtainiumModal()
                    }
                    Action(stringResource(R.string.emulators_hub_bios), theme, compact = true, action = onOpenBios)
                }
                Copy(stringResource(R.string.emulators_hub_intro), theme, MetricRole.CAPTION, ColorRole.MUTED,
                    scale = 0.88f)
                launchFeedback?.let { msg ->
                    Copy(msg, theme, MetricRole.CAPTION, ColorRole.ACCENT)
                }
                when {
                    uiState.loading -> Copy(stringResource(R.string.tile_counting), theme,
                        MetricRole.CAPTION, ColorRole.MUTED)
                    uiState.installed.isEmpty() -> Copy(stringResource(R.string.emulators_hub_none_installed), theme,
                        MetricRole.CAPTION, ColorRole.MUTED)
                    else -> {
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
            }
        }
        GamepadHintBar(theme, stringResource(R.string.hint_emulators_bar))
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

    Column(modifier
        .onFocusChanged { focused = it.hasFocus }
        .focusable()
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.86f), shape)
        .border(if (focused) 2.dp else 1.dp, borderColor, shape)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(item.label, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT,
            weight = 700, maxLines = 1)
        Copy(systemsLine, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.86f)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Copy(
                pluralStringResource(R.plurals.emulators_hub_systems_count, item.systems.size, item.systems.size),
                theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600, maxLines = 1,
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
            Copy("· $statusText", theme, MetricRole.CAPTION, statusRole, weight = 600, maxLines = 1, scale = 0.86f)
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Action(stringResource(R.string.emulators_hub_open_app), theme, compact = true, action = onOpen)
            Action(stringResource(R.string.emulators_hub_app_info), theme, compact = true, action = onInfo)
        }
    }
}
