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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.persistence.NeedsReviewService.System
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

internal data class ReviewMenu879(val owner: Any, val label: String, val title: String, val detail: String?,
    val likely: List<System>, val all: List<System>, val confirm: String,
    /** Under each system, the installed emulators that play it, by platform ID (INV-798). */
    val emulators: Map<String, String> = emptyMap())

/** One immutable options occurrence. A selection is local until its explicit confirmation. */
internal class ReviewOpening879(val frame: Any, val menu: ReviewMenu879, val options: List<System>,
    val full: Boolean, val choose: (System) -> Unit, initial: System? = null) {
    val press = DialogPress { this }
    val selected = initial
    private var live = true
    fun accepts(token: Any, current: Any) = live && token === this && frame === current
    fun retire() { live = false; press.ended() }
}

/** The current menu occurrence retires before dispatch, so a second release has no authority. */
internal class ReviewPicker879(private val frame: Any) {
    var opening by mutableStateOf<ReviewOpening879?>(null)
        private set
    fun open(menu: ReviewMenu879, choose: (System) -> Unit) {
        close()
        val frozen = menu.copy(likely = menu.likely.toList(), all = menu.all.toList())
        opening = ReviewOpening879(frame, frozen, frozen.likely, frozen.likely == frozen.all, choose)
    }
    fun close() { opening?.retire(); opening = null }
    fun close(shown: ReviewOpening879) { if (opening === shown) close() }
    private fun accepts(shown: ReviewOpening879, token: Any, current: Any) =
        opening === shown && shown.accepts(token, current)
    fun select(shown: ReviewOpening879, token: Any, current: Any, system: System) {
        if (!accepts(shown, token, current) || system !in shown.options) return
        close()
        opening = ReviewOpening879(frame, shown.menu, shown.options, shown.full, shown.choose, system)
    }
    fun full(shown: ReviewOpening879, token: Any, current: Any) {
        if (!accepts(shown, token, current) || shown.full) return
        val selected = shown.selected?.takeIf { it in shown.menu.all }
        close()
        opening = ReviewOpening879(frame, shown.menu, shown.menu.all, true, shown.choose, selected)
    }
    fun confirm(shown: ReviewOpening879, token: Any, current: Any) {
        if (!accepts(shown, token, current)) return
        val selected = shown.selected?.takeIf { it in shown.options } ?: return
        close()
        shown.choose(selected)
    }
    fun cancel(shown: ReviewOpening879, token: Any, current: Any) {
        if (accepts(shown, token, current)) close()
    }
}

/** No source action on opening, Other, row selection, cancellation or input loss. */
@Composable
internal fun ReviewSystemPicker879(theme: Theme, menu: ReviewMenu879, compact: Boolean = false, choose: (System) -> Unit) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val frame = remember(theme, density, window, menu, choose) { Any() }
    val current by rememberUpdatedState(frame)
    val picker = remember(frame) { ReviewPicker879(frame) }
    DisposableEffect(picker) { onDispose { picker.close() } }
    val host = LocalView.current
    OwnedAction(menu.label, theme, frame, compact = compact) {
        if (it === current && host.hasWindowFocus()) picker.open(menu, choose)
    }
    picker.opening?.let { shown ->
        ReviewSystemChoices879(theme, shown,
            onSelect = { token, system -> picker.select(shown, token, current, system) },
            onOther = { picker.full(shown, it, current) },
            onConfirm = { picker.confirm(shown, it, current) },
            onCancel = { picker.cancel(shown, it, current) },
            onInputLost = { picker.close(shown) })
    }
}

/** Only the option reader scrolls. Cancel and explicit confirmation remain outside it. */
@Composable
private fun ReviewSystemChoices879(theme: Theme, opening: ReviewOpening879,
    onSelect: (Any, System) -> Unit, onOther: (Any) -> Unit, onConfirm: (Any) -> Unit,
    onCancel: (Any) -> Unit, onInputLost: () -> Unit) {
    val close = remember { FocusRequester() }
    val density = LocalDensity.current
    DisposableEffect(opening) { onDispose { opening.retire() } }
    CompanionDialog(onDismissRequest = { opening.press.token(opening)?.let(onCancel) },
        dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(opening.press, onInputLost)
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * MENU_ACTIONS).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    ReviewOptions879(theme, opening, onSelect, onOther)
                    ReviewFooter879(theme, opening, close, onConfirm, onCancel)
                }
            }
            LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

@Composable
private fun ColumnScope.ReviewOptions879(theme: Theme, opening: ReviewOpening879,
    onSelect: (Any, System) -> Unit, onOther: (Any) -> Unit) {
    val host = LocalView.current
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Copy(opening.menu.title, theme, MetricRole.HEAD, ColorRole.ACCENT)
        opening.menu.detail?.let { Copy(it, theme, color = ColorRole.MUTED) }
        opening.options.forEach { system -> ReviewOption879(theme, opening, system, onSelect) }
        if (!opening.full) OwnedAction(stringResource(R.string.review_other), theme, opening) {
            if (host.hasWindowFocus()) onOther(it)
        }
    }
}

@Composable
private fun ReviewOption879(theme: Theme, opening: ReviewOpening879, system: System,
    onSelect: (Any, System) -> Unit) {
    val host = LocalView.current
    OwnedRow(theme, opening, primary = system == opening.selected,
        onPress = { if (host.hasWindowFocus()) onSelect(it, system) }) {
        Column {
            Copy(system.displayName, theme)
            opening.menu.emulators[system.platformId]?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED) }
        }
    }
}

@Composable
private fun ReviewFooter879(theme: Theme, opening: ReviewOpening879, close: FocusRequester,
    onConfirm: (Any) -> Unit, onCancel: (Any) -> Unit) {
    val host = LocalView.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
        opening.selected?.let {
            OwnedAction(opening.menu.confirm, theme, opening,
                modifier = Modifier.weight(1f), primary = true) {
                if (host.hasWindowFocus()) onConfirm(it)
            }
        }
        OwnedAction(stringResource(R.string.look872_cancel), theme, opening,
            modifier = Modifier.weight(1f).focusRequester(close)) { if (host.hasWindowFocus()) onCancel(it) }
    }
}

private const val MENU_ACTIONS = 14
