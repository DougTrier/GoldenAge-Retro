/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** A rendering owns its exact navigation, Follow view and callbacks; returning to old values makes a fresh owner. */
internal class ManualBarFrame871(val state: ManualWorkspaceState, val follow: ManualFollowView,
    val toggle: (Any) -> Unit, val close: () -> Unit, val showTopicActions: Boolean = true)

/** The wide direct bar is preserved; compact screens retain the three navigation controls and an explicit menu. */
@Composable
internal fun ManualToolbar871(theme: Theme, state: ManualWorkspaceState, view: ManualFollowView,
    toggle: (Any) -> Unit, onClose: () -> Unit, showTopicActions: Boolean = true,
    compactExtras: @Composable () -> Unit = {}, direct: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val short = with(density) {
            val window = LocalWindowInfo.current.containerSize
            window.width.toDp() >= INLINE_BOOK_WIDTH && window.height.toDp() < 430.dp
        }
        if (!short && usesDirectManualToolbar(theme, maxWidth, density.fontScale)) {
            direct()
            return@BoxWithConstraints
        }
        val frame = remember(theme, density, maxWidth, maxHeight, state, state.active, state.openTopic,
            state.settingsRoute, state.fromGoTo, state.follow, state.followRequest, view, toggle, onClose,
            showTopicActions) {
            ManualBarFrame871(state, view, toggle, onClose, showTopicActions)
        }
        val current by rememberUpdatedState(frame)
        var opening by remember(frame) { mutableStateOf<ManualOpening871?>(null) }
        val host = LocalView.current
        fun owned(token: Any, action: () -> Unit) {
            if (token === current && host.hasWindowFocus()) action()
        }
        ManualCompactNavigation871(theme, frame, ::owned, compactExtras, short) { opening = ManualOpening871(frame) }
        opening?.let { shown ->
            ManualBarMenu871(theme, shown, current, { opening === shown }, { opening = null })
        }
    }
}

@Composable
private fun ManualCompactNavigation871(theme: Theme, frame: ManualBarFrame871,
    owned: (Any, () -> Unit) -> Unit, extras: @Composable () -> Unit, short: Boolean, more: () -> Unit) {
    val state = frame.state
    val view = frame.follow
    val navigation: @Composable () -> Unit = {
        OwnedAction(stringResource(R.string.workspace_switch_pane), theme, frame, compact = true) {
            owned(it) { state.switchPane() }
        }
        ManualSettingLinks.section(state.openTopic)?.takeIf { frame.showTopicActions }?.let { section ->
            OwnedAction(stringResource(R.string.workspace_go_to, stringResource(ManualSettingLinks.label(section))),
                theme, frame, modifier = Modifier.primaryFocus(LocalPrimary.current),
                primary = true, compact = true) {
                owned(it) { state.goTo(section) }
            }
        }
        if (frame.showTopicActions && state.fromGoTo && state.active == WorkspacePane.SETTINGS) {
            OwnedAction(stringResource(R.string.workspace_return), theme, frame, compact = true) {
                owned(it) { state.returnToInstructions() }
            }
        }
        extras()
    }
    val overflow: @Composable () -> Unit = {
        val label = if (view.loaded) stringResource(R.string.workspace871_more,
            stringResource(if (view.desired) R.string.panels_on else R.string.panels_off))
            else stringResource(R.string.workspace871_more_loading)
        OwnedAction(label, theme, frame, compact = true) {
            owned(it, more)
        }
    }
    if (short) {
        // Do not let a second line of navigation displace the heading below the reader.
        androidx.compose.runtime.CompositionLocalProvider(LocalDenseToolbar provides true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    navigation()
                }
                overflow()
            }
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            navigation()
            overflow()
        }
    }
}

internal fun usesDirectManualToolbar(theme: Theme, width: Dp, fontScale: Float): Boolean =
    width >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS).dp && fontScale <= NORMAL_TEXT

/**
 * A stable budget for choosing where the book buttons go, never a measurement constraint. The actual page
 * allocation includes this toolbar's own measured height via ManualPageFloor. On a 4:3 window a wrapped row
 * could push that allocation above 320 dp, remove itself, then immediately be needed again.
 *
 * Allow the shell's margins, gap and two rows for the wordmark and tabs. A visible IME can consume space even
 * on windows whose reported height and drawing insets stay unchanged.
 */
internal fun manualBookArea(theme: Theme, safeWindowHeight: Dp, keyboardShown: Boolean): Dp {
    if (keyboardShown) return 0.dp
    val padding = theme.metric(MetricRole.PADDING).dp
    val shell = padding / 2 + padding + theme.metric(MetricRole.GAP).dp + theme.metric(MetricRole.ACTION).dp * 2
    return (safeWindowHeight - shell).coerceAtLeast(0.dp)
}

/**
 * Instructions and Help & Resources share the workspace bar's row instead of a row of their own: always on the wide
 * direct bar, and on the compact bar when the Manual's area is short (a phone held sideways: Galaxy S25 landscape left
 * the reader and Help search almost no height, 2026-11-25). Narrow portrait layouts keep their own row.
 */
internal fun inlinesManualBookActions(theme: Theme, width: Dp, height: Dp, fontScale: Float): Boolean =
    width >= INLINE_BOOK_WIDTH && (usesDirectManualToolbar(theme, width, fontScale) || height < SHORT_MANUAL_AREA)

private val INLINE_BOOK_WIDTH = 600.dp
private val SHORT_MANUAL_AREA = 320.dp
private const val WIDE_ACTIONS = 14
private const val NORMAL_TEXT = 1.1f
