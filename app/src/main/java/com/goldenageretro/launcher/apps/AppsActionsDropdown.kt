/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.OwnedRow
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** One of the Apps page's actions: its name and what it does (baseline 1148). */
internal class AppsMenuItem(val label: String, val description: String? = null, val onPick: () -> Unit)

/**
 * The Apps page's actions in one dropdown (baseline 1148; Doug, 2026-11-05: "a bunch hidden off the screen to the right
 * that I have to scroll to"): its button opens the list just under it, the first action focused; a choice closes it and
 * acts, and Back or a touch outside closes it unchanged. Rows act only for this opening, so a press that began before it
 * opened never chooses (260 C4).
 */
@Composable
internal fun AppsActionsDropdown(theme: Theme, items: List<AppsMenuItem>, modifier: Modifier = Modifier) {
    var opening by remember { mutableStateOf<Any?>(null) }
    val first = remember { FocusRequester() }
    val below = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize) = IntOffset(
                (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                anchorBounds.bottom)
        }
    }
    Box(modifier.testTag(APPS_MENU)) {
        Action(stringResource(R.string.look872_dropdown, stringResource(R.string.apps1148_menu)), theme, compact = true,
            description = stringResource(R.string.apps1148_menu_name)) { opening = Any() }
        val shown = opening
        if (shown != null) Popup(popupPositionProvider = below, onDismissRequest = { opening = null },
            properties = PopupProperties(focusable = true)) {
            val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
            Column(Modifier.widthIn(min = 220.dp, max = 420.dp).testTag(APPS_MENU_LIST)
                .background(theme.ink(ColorRole.SURFACE), shape)
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), shape)
                .verticalScroll(rememberScrollState()).padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items.forEachIndexed { index, item ->
                    Box(if (index == 0) Modifier.focusRequester(first) else Modifier) {
                        OwnedRow(theme, shown, onPress = { token ->
                            if (token === opening) { opening = null; item.onPick() }
                        }) { Copy(item.label, theme, MetricRole.CAPTION) }
                    }
                }
            }
            LaunchedEffect(shown) { runCatching { first.requestFocus() } }
        }
    }
}

internal const val APPS_MENU = "apps1148-menu"
internal const val APPS_MENU_LIST = "apps1148-menu-list"
