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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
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

private enum class ScopeGroup955(val label: Int, vararg val prefixes: String) {
    Elements(R.string.theming1052_elements, "el.", "all."), Words(R.string.theming1052_words, "label."),
    Colours(R.string.look955_colours, "color."), Sizes(R.string.look955_sizes, "metric."),
    Fonts(R.string.look955_fonts, "font."), Brand(R.string.look955_brand, "brand."),
    Artwork(R.string.look955_artwork, "image."), Backgrounds(R.string.look955_backgrounds, "backdrop."),
    Views(R.string.look1075_views, "view."), Overlays(R.string.overlays1077_group, "overlay."),
    Icons(R.string.look_icon_packs, "icon.")
}

private class ScopeOpening955(val allowed: Set<String>, val initial: Set<String>) {
    val press = DialogPress { this }
}

@Composable
internal fun componentLabel955(key: String): String = themingPartName1052(LocalContext.current, key) ?: stringResource(when (key) {
    IconDependency984.KEY -> R.string.look_icon_packs
    "backdrop.BOTH" -> R.string.look_scope_both
    "backdrop.MAIN" -> R.string.look_scope_main
    "backdrop.COMPANION" -> R.string.look_scope_companion
    else -> propertyLabel900(key)
})

/** A single compact page action; the bounded checked draft lives only in its owned modal. */
@Composable
internal fun LookScopePicker955(theme: Theme, owner: Any, allowed: Set<String>, selected: LookScope955?,
    allowWhole: Boolean = true, onPick: (LookScope955?) -> Unit) {
    val frame = remember(owner, allowed, selected?.ids) { Any() }
    val current by rememberUpdatedState(frame)
    val change by rememberUpdatedState(onPick)
    var opening by remember(frame) { mutableStateOf<ScopeOpening955?>(null) }
    val host = LocalView.current
    DisposableEffect(frame) { onDispose { opening?.press?.ended() } }
    val label = if (selected == null) stringResource(R.string.look955_whole)
        else pluralStringResource(R.plurals.look955_selected_count, selected.ids.size, selected.ids.size)
    OwnedAction(label, theme, frame, compact = true) {
        if (it === current && host.hasWindowFocus()) opening = ScopeOpening955(allowed.toSet(), selected?.ids ?: allowed)
    }
    opening?.let { shown ->
        fun live(token: Any) = opening === shown && token === shown && current === frame
        fun close() { shown.press.ended(); opening = null }
        ScopeDialog955(theme, shown, onCancel = { if (live(it)) close() }, onDone = { token, ids ->
            if (live(token) && ids.isNotEmpty() && shown.allowed.containsAll(ids)) {
                close()
                change(if (allowWhole && ids == LookParts955.supported) null else LookScope955(ids))
            }
        })
    }
}

@Composable
private fun ScopeDialog955(theme: Theme, opening: ScopeOpening955, onCancel: (Any) -> Unit,
    onDone: (Any, Set<String>) -> Unit) {
    val density = LocalDensity.current
    val close = remember(opening) { FocusRequester() }
    var checked by remember(opening) { mutableStateOf(opening.initial.toSet()) }
    var elements by remember(opening) { mutableStateOf(false) }
    val draftFrame = remember(opening, checked, elements) { Any() }
    val currentDraft by rememberUpdatedState(draftFrame)
    CompanionDialog(onDismissRequest = { opening.press.token(opening)?.let(onCancel) }, dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            val host = LocalView.current
            // Nested category/element menus clear held input without retiring this draft.
            LibraryDialogInput(opening.press)
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * SCOPE_WIDTH).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Copy(stringResource(R.string.look955_choose), theme, MetricRole.HEAD, ColorRole.ACCENT)
                    LookDropdown872(theme,
                        stringResource(if (elements) R.string.look955_elements else R.string.look955_categories),
                        listOf(LookOption872("groups", stringResource(R.string.look955_categories)),
                            LookOption872("elements", stringResource(R.string.look955_elements))),
                        if (elements) "elements" else "groups", opening) { elements = it == "elements" }
                    val rows = if (elements) opening.allowed.sorted().map { setOf(it) to componentLabel955(it) }
                        else ScopeGroup955.entries.mapNotNull { group ->
                            opening.allowed.filter { key -> group.prefixes.any(key::startsWith) }.toSet().takeIf { it.isNotEmpty() }
                                ?.let { it to stringResource(group.label) }
                        }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        for ((ids, title) in rows) {
                            val count = ids.count { it in checked }
                            OwnedRow(theme, draftFrame, primary = count == ids.size, onPress = {
                                if (it === currentDraft && host.hasWindowFocus())
                                    checked = if (count == ids.size) checked - ids else checked + ids
                            }) { Copy(stringResource(R.string.look955_checked, title, count, ids.size), theme) }
                        }
                    }
                    AppearanceButtons872(theme) {
                        OwnedAction(stringResource(R.string.look955_all), theme, draftFrame, compact = true) {
                            if (it === currentDraft && host.hasWindowFocus()) checked = opening.allowed
                        }
                        OwnedAction(stringResource(R.string.look955_none), theme, draftFrame, compact = true) {
                            if (it === currentDraft && host.hasWindowFocus()) checked = emptySet()
                        }
                        OwnedAction(stringResource(R.string.look872_cancel), theme, opening,
                            modifier = Modifier.focusRequester(close)) { onCancel(it) }
                        if (checked.isNotEmpty()) OwnedAction(stringResource(R.string.look955_done), theme, draftFrame,
                            primary = true) {
                            if (it === currentDraft && host.hasWindowFocus()) onDone(opening, checked.toSet())
                        }
                    }
                }
            }
            LaunchedEffect(close) { focusIfPossible(close) }
        }
    }
}

private const val SCOPE_WIDTH = 14
