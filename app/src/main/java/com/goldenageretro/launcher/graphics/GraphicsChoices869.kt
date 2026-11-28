/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import com.goldenageretro.launcher.themedSurface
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.DialogPress
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.OwnedRow
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** An option is an exact identity, not its label or its position in another list. */
internal data class GraphicsOption869(val id: String, val label: String, val detail: String? = null)

/** A fresh, single-use opening belongs only to the displayed snapshot and its own input window. */
internal class GraphicsOpening869(val frame: GraphicsFrame869, val title: String,
    val options: List<GraphicsOption869>, val selected: String?, val choose: (String) -> Unit) {
    val press = DialogPress { this }
    var live = true
        private set

    fun retire() { live = false; press.ended() }
}

/** Reuse the existing dialog's release-only input; Close is pinned and receives initial focus. */
@Composable
internal fun GraphicsChoices869(theme: Theme, opening: GraphicsOpening869,
    onPick: (Any, String) -> Unit, onClose: (Any) -> Unit, onInputLost: () -> Unit) {
    val close = remember { FocusRequester() }
    val contentDensity = LocalDensity.current
    DisposableEffect(opening) { onDispose { opening.retire() } }
    CompanionDialog(onDismissRequest = { opening.press.token(opening)?.let(onClose) },
        dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides contentDensity) {
        LibraryDialogInput(opening.press, onInputLost)
        val host = LocalView.current
        BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * MENU_WIDTH_ACTIONS).dp)
            .fillMaxWidth()
            .padding(theme.metric(MetricRole.GAP).dp)) {
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                .themedSurface(theme)
                .padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Copy(opening.title, theme, MetricRole.HEAD, ColorRole.ACCENT)
                    opening.options.forEach { option ->
                        OwnedRow(theme, opening, primary = option.id == opening.selected,
                            onPress = { token -> if (host.hasWindowFocus()) onPick(token, option.id) }) {
                            Column {
                                Copy(option.label, theme)
                                option.detail?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED) }
                            }
                        }
                    }
                }
                OwnedAction(stringResource(R.string.view_close), theme, opening,
                    modifier = Modifier.focusRequester(close)) { token ->
                    if (host.hasWindowFocus()) onClose(token)
                }
            }
        }
        LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

private const val MENU_WIDTH_ACTIONS = 15
