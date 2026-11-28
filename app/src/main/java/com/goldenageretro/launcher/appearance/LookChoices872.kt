/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.themedSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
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

internal data class LookOption872(val id: String, val label: String)

/** A unique opening owns only one immutable options rendering; retirement can never be reversed. */
internal class LookOpening872(val frame: Any, val options: List<LookOption872>, val selected: String?,
    val choose: (String) -> Unit) {
    val press = DialogPress { this }
    private var live = true
    fun accepts(token: Any, current: Any) = live && token === this && frame === current
    fun retire() { live = false; press.ended() }
}

/** An exact-identity selector, never an editable menu anchor or an implicit edit on opening/cancellation. */
@Composable
internal fun LookDropdown872(theme: Theme, label: String, options: List<LookOption872>, selected: String?,
    owner: Any, modifier: Modifier = Modifier, title: String = label, fill: Boolean = false, wide: Boolean = false,
    buttonText: String? = null, onPick: (String) -> Unit) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val frame = remember(theme, density, window, owner, label, options, selected, onPick) { Any() }
    val current by rememberUpdatedState(frame)
    var opening by remember(frame) { mutableStateOf<LookOpening872?>(null) }
    val host = LocalView.current
    // [buttonText]: a button that opens its window by name, without the dropdown mark (the game view's Game settings).
    OwnedAction(buttonText ?: stringResource(R.string.look872_dropdown, label), theme, frame, modifier, compact = true, fill = fill) {
        if (it === current && host.hasWindowFocus()) opening = LookOpening872(frame, options.toList(), selected, onPick)
    }
    opening?.let { shown ->
        fun dismiss() { opening = null; shown.retire() }
        fun eligible(token: Any) = shown.accepts(token, current) && opening === shown
        LookChoices872(theme, title, shown, wide,
            onChoose = { token, id ->
                if (eligible(token) && shown.options.any { it.id == id }) { dismiss(); shown.choose(id) }
            },
            onCancel = { if (eligible(it)) dismiss() },
            onInputLost = { if (opening === shown) dismiss() })
    }
}

/** Bounded options with pinned initially focused Cancel, using the shared released-input policy. */
@Composable
private fun LookChoices872(theme: Theme, title: String, opening: LookOpening872, wide: Boolean,
    onChoose: (Any, String) -> Unit, onCancel: (Any) -> Unit, onInputLost: () -> Unit) {
    val close = remember { FocusRequester() }
    val density = LocalDensity.current
    DisposableEffect(opening) { onDispose { opening.retire() } }
    CompanionDialog(onDismissRequest = { opening.press.token(opening)?.let(onCancel) },
        dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(opening.press, onInputLost)
            val host = LocalView.current
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * MENU_ACTIONS).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    // [wide]: two or three columns where each keeps CHOICE_MIN, so a short screen shows the whole list (the game
                    // view's More on the Thor's bottom screen, baseline 1133); a fade says more is below (INV-817).
                    // Up to three where each keeps CHOICE_MIN: the Settings groups fit whole on the Thor (baseline 1137).
                    val columns = choiceColumns(this@BoxWithConstraints.maxWidth, wide)
                    val listScroll = rememberScrollState()
                    Box(Modifier.weight(1f, fill = false)) {
                    Column(Modifier.verticalScroll(listScroll),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Copy(title, theme, MetricRole.HEAD, ColorRole.ACCENT)
                        opening.options.chunked(columns).forEach { row ->
                            // One height in a row: a choice whose name wraps does not stand taller than its neighbours.
                            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                                row.forEach { option ->
                                    Box(Modifier.weight(1f).fillMaxHeight()) {
                                        OwnedRow(theme, opening, primary = option.id == opening.selected,
                                            onPress = { if (host.hasWindowFocus()) onChoose(it, option.id) },
                                            modifier = Modifier.fillMaxHeight()) {
                                            Copy(option.label, theme)
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    if (listScroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .height(CHOICES_FADE).testTag(CHOICES_MORE_BELOW)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                    }
                    OwnedAction(stringResource(R.string.look872_cancel), theme, opening,
                        modifier = Modifier.focusRequester(close)) { if (host.hasWindowFocus()) onCancel(it) }
                }
            }
            LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

private const val MENU_ACTIONS = 14
/** A choice keeps this width; narrower than two of them, the list is one column. */
private val CHOICE_MIN = 200.dp

/**
 * How many columns a list of choices takes (baseline 1137): one unless [wide]; then as many as keep [CHOICE_MIN] each,
 * at most three, so the Settings groups fit whole on the Thor's top screen and the game's settings window keeps two on
 * its bottom screen.
 */
internal fun choiceColumns(width: androidx.compose.ui.unit.Dp, wide: Boolean): Int =
    if (wide) (width / CHOICE_MIN).toInt().coerceIn(1, 3) else 1
/** The fade at the foot of a list with more below (INV-817). */
private val CHOICES_FADE = 28.dp
internal const val CHOICES_MORE_BELOW = "look872-more-below"
