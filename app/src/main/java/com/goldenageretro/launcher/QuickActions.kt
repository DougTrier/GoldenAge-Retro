/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Where a quick action goes; the shell carries it out. */
internal enum class QuickAction { RandomGame, TheHop, Library, VoiceSearch, Apps, Manual, Settings, Recording }

/**
 * Controller quick actions (WF-10, approved C50-R016): the mapped Menu/Start control opens this short list from any page,
 * so search, the main pages and Random game are one press away without traversing the screen. Back closes only the
 * menu; focus starts on its first action. Capture's Start and Stop join it with IMP-24.03.
 */
@Composable
internal fun QuickActionsPanel(theme: Theme, onAction: (QuickAction) -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onClose) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val input = LocalInputModeManager.current
        val window = LocalWindowInfo.current
        // Opened by a controller: after a touch (touch mode) the first action could not take focus, so the first A did
        // nothing (baseline 1101, the emulator capture run). The controller's mode first, then focus once the rows exist,
        // as StorageFolderSheet does.
        LaunchedEffect(window.isWindowFocused) {
            if (window.isWindowFocused) {
                input.requestInputMode(InputMode.Keyboard)
                repeat(10) {
                    withFrameNanos { }
                    if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                }
            }
        }
        Column(Modifier.widthIn(max = 420.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(stringResource(R.string.quick_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            Action(stringResource(R.string.reel_title), theme, Modifier.fillMaxWidth().focusRequester(first), primary = true) {
                onAction(QuickAction.RandomGame)
            }
            Action(stringResource(R.string.hop_title), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.TheHop) }
            Action(stringResource(R.string.quick_voice), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.VoiceSearch) }
            Action(stringResource(R.string.library), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.Library) }
            Action(stringResource(R.string.apps), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.Apps) }
            Action(stringResource(R.string.manual), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.Manual) }
            Action(stringResource(R.string.settings), theme, Modifier.fillMaxWidth()) { onAction(QuickAction.Settings) }
            // Recording (IMP-24.03): Stop while a recording runs, otherwise the Recordings page, where Android asks first.
            val recording = com.goldenageretro.launcher.capture.Capture.busy
            Action(stringResource(if (recording) R.string.capture_stop else R.string.capture_record), theme, Modifier.fillMaxWidth()) {
                onAction(QuickAction.Recording)
            }
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
    }
}
