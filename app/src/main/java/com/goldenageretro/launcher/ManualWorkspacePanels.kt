/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal val MANUAL_SPLIT_WIDTH = 600.dp

/**
 * The Manual workspace's two panels (baseline 180C3; moved unchanged from MainActivity's `ManualWorkspace`, which
 * stays the floor provider's entry above this). From 600 dp wide the Manual and Settings stand side by side;
 * narrower, the Settings pane switch, measured whole as one of the Manual's floor targets, shows one at a time. The
 * caller supplies two panels, [manual] and [settings]; the same [settings] panel is shown in both layouts, so a
 * button in it works the same wide or compact (baseline 532, INV-437: the wide pane, written separately, had lost
 * its section handler).
 *
 * Moving the remembered choice changes its composition position. Restoring a bundle from an earlier build is an
 * unqualified compatibility risk; no cross-build outcome is established. Current-build recreation and rotation
 * must retain the choice, as exercised by the native workspace tests.
 */
@Composable
internal fun ManualWorkspacePanels(theme: Theme, manual: @Composable (() -> Unit) -> Unit,
    settings: @Composable () -> Unit,
    // The pane with the controller (IMP-13.02): wide, it takes focus; compact, it is the one shown. Null keeps the
    // panels' own switch, as before.
    active: WorkspacePane? = null, onActive: (WorkspacePane) -> Unit = {},
    dualScreen: Boolean = false, showSettingsPane: Boolean = true, hidePaneSwitch: Boolean = false) {
    // The pane that already holds the controller's place, kept across recreation and across the narrow and wide
    // layouts (October 14, INV-547): a rotation or recreation that keeps the same active pane asks for no focus. A
    // focus request there focused the search field at the Manual's top, and the page's own bring-into-view scrolled
    // the reader from their place to it.
    var focusedPane by rememberSaveable { mutableStateOf<WorkspacePane?>(null) }
    fun inputActive() {
        if (active != null) {
            focusedPane = WorkspacePane.MANUAL
            onActive(WorkspacePane.MANUAL)
        }
    }
    BoxWithConstraints {
        // Initial compact fallback for foundation testing; final responsive review remains open.
        if (maxWidth >= MANUAL_SPLIT_WIDTH) {
            val manualFocus = remember { FocusRequester() }
            val settingsFocus = remember { FocusRequester() }
            LaunchedEffect(active) {
                if (active == null || active == focusedPane) return@LaunchedEffect
                focusedPane = active
                when (active) {
                    WorkspacePane.MANUAL -> runCatching { manualFocus.requestFocus() }
                    WorkspacePane.SETTINGS -> runCatching { settingsFocus.requestFocus() }
                }
            }
            if (dualScreen && !showSettingsPane) {
                // Full-bleed Option A Editorial Reader on dual-screen when Settings split is collapsed.
                Box(Modifier.fillMaxSize().focusRequester(manualFocus).focusable()) { manual(::inputActive) }
            } else {
                Row(Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                    // Land on the visible viewport; focusing its first child would reveal Search and lose the place.
                    val manualWeight = if (dualScreen) 1.55f else 1.35f
                    val settingsWeight = if (dualScreen) 0.85f else 0.95f
                    Box(Modifier.weight(manualWeight).fillMaxHeight().focusRequester(manualFocus).focusable()) {
                        manual(::inputActive)
                    }
                    Box(Modifier.weight(settingsWeight).fillMaxHeight().focusRequester(settingsFocus).focusGroup()) {
                        settings()
                    }
                }
            }
        } else {
            var ownSettings by rememberSaveable { mutableStateOf(false) }
            val showSettings = active?.let { it == WorkspacePane.SETTINGS } ?: ownSettings
            // Compact, the active pane is the one shown: it already holds the controller's place.
            if (active != null) SideEffect { focusedPane = active }
            ManualViewport945(theme, "switch", showSettings, spaceAfterHeader = !hidePaneSwitch, header = {
                if (!hidePaneSwitch) Box(Modifier.onSizeChanged(rememberManualFloorListener("switch"))) {
                    Action(stringResource(if (showSettings) R.string.manual else R.string.settings_pane), theme) {
                        if (active == null) ownSettings = !ownSettings
                        else onActive(if (showSettings) WorkspacePane.MANUAL else WorkspacePane.SETTINGS)
                    }
                }
            }) {
                if (showSettings) settings()
                else manual(::inputActive)
            }
        }
    }
}
