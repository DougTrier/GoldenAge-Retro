/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** One single-use menu opening; retirement is permanent even if the displayed values return to their old values. */
internal class ManualOpening871(val frame: ManualBarFrame871) {
    val press = DialogPress { this }
    private var live = true
    fun accepts(token: Any, current: ManualBarFrame871) = live && token === this && frame === current
    fun retire() { live = false; press.ended() }
}

/** Finite information/actions and pinned Cancel; closing the menu never means closing the workspace. */
@Composable
internal fun ManualBarMenu871(theme: Theme, shown: ManualOpening871, current: ManualBarFrame871,
    isOpen: () -> Boolean, clear: () -> Unit) {
    val cancel = remember { FocusRequester() }
    val density = LocalDensity.current
    fun dismiss() { clear(); shown.retire() }
    fun eligible(token: Any) = shown.accepts(token, current) && isOpen()
    DisposableEffect(shown) { onDispose { shown.retire() } }
    CompanionDialog(onDismissRequest = { shown.press.token(shown)?.let { if (eligible(it)) dismiss() } },
        dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(shown.press) { if (isOpen()) dismiss() }
            val host = LocalView.current
            fun act(token: Any, action: () -> Unit) {
                if (eligible(token) && host.hasWindowFocus()) { dismiss(); action() }
            }
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * MENU_ACTIONS).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Copy(stringResource(R.string.workspace871_actions), theme, MetricRole.HEAD, ColorRole.ACCENT)
                        ManualMenuFollow871(theme, shown) { token -> act(token) {
                            shown.frame.toggle(shown.frame.follow.id)
                        } }
                        OwnedAction(stringResource(R.string.workspace_close), theme, shown,
                            description = stringResource(R.string.workspace871_close_description)) {
                            act(it, shown.frame.close)
                        }
                    }
                    OwnedAction(stringResource(R.string.workspace871_cancel), theme, shown,
                        modifier = Modifier.focusRequester(cancel)) { act(it) { } }
                }
            }
            LaunchedEffect(cancel) { focusIfPossible(cancel) }
        }
    }
}

@Composable
private fun ManualMenuFollow871(theme: Theme, shown: ManualOpening871, onToggle: (Any) -> Unit) {
    val view = shown.frame.follow
    if (!view.loaded) Copy(stringResource(R.string.manual798_reading), theme)
    else {
        val label = "${stringResource(R.string.workspace_follow)}: " +
            stringResource(if (view.desired) R.string.panels_on else R.string.panels_off)
        if (view.unreadable) Copy(label, theme)
        else OwnedAction(label, theme, shown, onPress = onToggle)
    }
}

private const val MENU_ACTIONS = 14
