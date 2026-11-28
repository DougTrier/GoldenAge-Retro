/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.storage.StorageColumns873
import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val EDITOR_REFRESH_MS = 1_000L

/** The native preview stays visible while the normal action retains its selection focus. */
@Composable
internal fun ThemeColorScreen(theme: Theme, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val navigation by rememberUpdatedState(LocalThemeContextHost.current)
    val state by ComputerThemeEditor.now.collectAsState()
    var networkRefused by remember { mutableStateOf(false) }
    val withNetwork = com.goldenageretro.launcher.rememberLocalNetworkStart { networkRefused = true }
    BackHandler { ComputerThemeEditor.stop(); back() }
    LaunchedEffect(state is Receiving.Open) {
        while (state is Receiving.Open && navigation == null) {
            delay(EDITOR_REFRESH_MS)
            withContext(Dispatchers.IO) { ComputerThemeEditor.refresh(context) }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) ComputerThemeEditor.stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (navigation?.keepOnDispose() != true) ComputerThemeEditor.stop()
        }
    }
    val details = navigation?.detailsPreview?.selection
    if (details != null && navigation?.snapshot()?.context == ThemeContext.DETAILS) {
        ThemeDetailsScreen(theme, checkNotNull(navigation), details)
        return
    }
    StorageColumns873(theme, information = { ThemeColorInformation(theme, state) }, controls = {
        ThemeColorControls(theme, state, start = {
            networkRefused = false
            withNetwork {
                val generation = ComputerThemeEditor.generation()
                scope.launch { withContext(Dispatchers.IO) { ComputerThemeEditor.start(context, generation) } }
            }
        }, back = back)
        if (networkRefused) Copy(stringResource(R.string.transfer1065_network_refused), theme, MetricRole.CAPTION)
    })
}

@Composable
private fun ThemeColorControls(theme: Theme, state: Receiving, start: () -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var repairing by remember { mutableStateOf(false) }
    var repairStatus by remember { mutableStateOf<Int?>(null) }
    if (Appearance.workspaceProblem() || repairing) {
        Copy(stringResource(R.string.theme_workspace_repair_info), theme, MetricRole.CAPTION)
        if (repairing) Copy(stringResource(R.string.theme_workspace_repair_busy), theme)
        else Action(stringResource(R.string.theme_workspace_repair), theme, primary = true) {
            repairing = true
            ComputerThemeEditor.stop()
            scope.launch {
                val kept = withContext(Dispatchers.IO) { Appearance.recoverWorkspace() }
                repairStatus = if (kept) R.string.theme_workspace_repair_ok
                else R.string.theme_workspace_repair_failed
                repairing = false
            }
        }
    } else if (state is Receiving.Open) {
        Action(stringResource(R.string.theme_color_stop), theme, primary = true) { ComputerThemeEditor.stop() }
    } else {
        Action(stringResource(R.string.theme_color_start), theme, primary = true, action = start)
    }
    repairStatus?.let { Copy(stringResource(it), theme, MetricRole.CAPTION) }
    Action(stringResource(R.string.theme_color_back), theme) { ComputerThemeEditor.stop(); back() }
    val shown = state
    if (shown is Receiving.Open) {
        Copy(stringResource(R.string.transfer_warning_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        Copy(stringResource(R.string.transfer_fingerprint, shown.fingerprint), theme,
            MetricRole.CAPTION, ColorRole.MUTED)
    }
}

@Composable
private fun ThemeColorInformation(theme: Theme, state: Receiving) {
    Copy(stringResource(R.string.theme_color_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
    val previewName = stringResource(R.string.theme_color_preview)
    val element = LocalThemeContextHost.current?.previewElement ?: ThemeElement.PRIMARY_BUTTON
    val label = stringResource(R.string.theme_element_preview, stringResource(elementName1052(element)))
    Copy(label, theme, MetricRole.CAPTION, ColorRole.MUTED)
    key(element) {
        ThemeViewSurface(theme, ScreenScope.MAIN, "controls", label,
            Modifier.semantics { contentDescription = previewName }) { shown ->
            ElementPreview(shown, shown.element(element))
        }
    }
    when (state) {
        is Receiving.Open -> {
            Copy(state.address, theme, MetricRole.CAPTION, ColorRole.ACCENT)
            if (state.locked) Copy(stringResource(R.string.transfer_locked), theme, MetricRole.CAPTION)
            else Copy(stringResource(R.string.transfer_code, state.code), theme, MetricRole.HEAD)
        }
        Receiving.NoNetwork -> Copy(stringResource(R.string.transfer_no_network), theme, MetricRole.CAPTION)
        Receiving.Failed, Receiving.TimedOut ->
            Copy(stringResource(R.string.transfer_failed), theme, MetricRole.CAPTION)
        Receiving.Off -> Unit
    }
    Copy(stringResource(R.string.theme_color_explain), theme, MetricRole.CAPTION)
}
