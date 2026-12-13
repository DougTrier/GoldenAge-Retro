/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/** Named deck tile entry for Guide chapters and Help & Resources categories. */
internal data class ManualDeckEntry(val id: String, val label: String)

/** Monotonic request sent from the Lower Manual Deck to jump Help & Resources to a category (null = all categories). */
internal data class HelpResourceCategoryRequest(val nonce: Int, val categoryId: String?)

/** Curated Guide chapters surfaced on the Lower Manual Deck & single-screen chapter jump, localized via resources. */
@Composable
internal fun rememberManualCuratedChapters(): List<ManualDeckEntry> = listOf(
    ManualDeckEntry("manual.home", stringResource(R.string.manual_ch_home)),
    ManualDeckEntry("manual.library_browse", stringResource(R.string.manual_ch_library_browse)),
    ManualDeckEntry("manual.library_search", stringResource(R.string.manual_ch_library_search)),
    ManualDeckEntry("manual.game_launch", stringResource(R.string.manual_ch_game_launch)),
    ManualDeckEntry("manual.emulator_capabilities", stringResource(R.string.manual_ch_emulator_capabilities)),
    ManualDeckEntry("manual.game_media", stringResource(R.string.manual_ch_game_media)),
    ManualDeckEntry("manual.folder_access", stringResource(R.string.manual_ch_folder_access)),
    ManualDeckEntry("manual.cover_style", stringResource(R.string.manual_ch_cover_style)),
    ManualDeckEntry("manual.library_choices", stringResource(R.string.manual_ch_library_choices)),
    ManualDeckEntry("manual.voice_input", stringResource(R.string.manual_ch_voice_input)),
    ManualDeckEntry("manual.random_game", stringResource(R.string.manual_ch_random_game)),
    ManualDeckEntry("manual.collections", stringResource(R.string.manual_ch_collections)),
    ManualDeckEntry("manual.recordings", stringResource(R.string.manual_ch_recordings)),
    ManualDeckEntry("manual.achievements", stringResource(R.string.manual_ch_achievements)),
    ManualDeckEntry("manual.steam", stringResource(R.string.manual_ch_steam)),
    ManualDeckEntry("manual.arrange", stringResource(R.string.manual_ch_arrange)),
)

/**
 * Translucent Midnight Arcade glass card shared by the Manual Reader, Companion Settings, and cohesive modal surfaces.
 * Respects user Appearance Studio panel overrides (fill, opacity, roundness, and text colour) while maintaining a
 * luminous focus-tinted rim so every surface speaks one visual language.
 */
@Composable
internal fun ManualGlassCard(theme: Theme, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
    val alpha = style.opacity ?: 0.80f
    val shape = elementShape(theme, style.round)
    val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.36f)
    CompositionLocalProvider(LocalElementText provides style.content.takeIf { it != theme.color(ColorRole.TEXT) }) {
        Column(modifier.clip(shape).background(baseFill.copy(alpha = alpha), shape).border(1.dp, rim, shape),
            content = content)
    }
}

/** Slim translucent glass command strip respecting panel fill, opacity, and corner tokens. */
@Composable
internal fun ManualGlassStrip(theme: Theme, modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
    val alpha = style.opacity ?: 0.80f
    val shape = elementShape(theme, style.round)
    val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.34f)
    Row(modifier.fillMaxWidth().clip(shape).background(baseFill.copy(alpha = alpha), shape)
        .border(1.dp, rim, shape).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** Compact glowing status pill badge matching the Midnight Glass aesthetic. */
@Composable
internal fun ManualGlassBadge(theme: Theme, label: String, accent: Boolean = false, maxLines: Int = 1) {
    val role = if (accent) ColorRole.ACCENT else ColorRole.FOCUS
    val shape = RoundedCornerShape((theme.metric(MetricRole.CORNER) * 0.65f).dp)
    Box(Modifier.background(theme.ink(role).copy(alpha = 0.16f), shape)
        .border(1.dp, theme.ink(role).copy(alpha = 0.58f), shape)
        .padding(horizontal = 9.dp, vertical = 3.dp)) {
        Copy(label, theme, MetricRole.CAPTION, role, weight = 700, maxLines = maxLines, scale = 0.82f)
    }
}

/** Sleek Midnight Glass interactive chip honoring button roundness with crisp gamepad focus outline. */
@Composable
internal fun ManualGlassChip(theme: Theme, label: String, modifier: Modifier = Modifier,
    selected: Boolean = false, accent: Boolean = false, maxLines: Int = 1, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg by rememberAnimatedColor(
        when {
            selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.20f)
            else -> theme.ink(ColorRole.INSET).copy(alpha = 0.80f)
        },
    )
    val edge by rememberAnimatedColor(
        when {
            focused -> theme.ink(ColorRole.FOCUS)
            selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.85f)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.75f)
            else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.34f)
        },
    )
    val ink = when {
        selected -> ColorRole.FOCUS
        accent -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    Box(modifier.defaultMinSize(minHeight = maxOf(48.dp, theme.metric(MetricRole.ACTION).dp))
        .onFocusChanged { focused = it.isFocused }
        .semantics { this.selected = selected }
        .clip(shape).background(bg, shape)
        .border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        Copy(label, theme, MetricRole.CAPTION, ink, weight = if (selected || accent || focused) 700 else 600,
            maxLines = maxLines)
    }
}

/**
 * Dark-glass action tile for the Manual workspace's Settings companion pane. Keeps Role.Button, full ACTION minimum
 * touch/focus height, and exact string labels so accessibility, controller navigation, and ManualWideSettingsTest
 * behave identically while honoring user Appearance Studio roundness.
 */
@Composable
internal fun ManualGlassSettingsTile(theme: Theme, icon: String, label: String,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val bg by rememberAnimatedColor(
        if (focused) theme.ink(ColorRole.FOCUS).copy(alpha = 0.20f)
        else theme.ink(ColorRole.INSET).copy(alpha = 0.82f),
    )
    val edge by rememberAnimatedColor(
        if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED).copy(alpha = 0.30f),
    )
    Row(modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(shape).background(bg, shape)
        .border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.clearAndSetSemantics {}) {
            Copy(icon, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
                weight = 700, maxLines = 1)
        }
        Copy(label, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT, weight = 600)
    }
}

/** Compact, single-line persistent controller hint footer honoring panel fill, opacity, and corner tokens. */
@Composable
internal fun GamepadHintBar(theme: Theme, text: String, modifier: Modifier = Modifier) {
    if ((LocalActivity.current as? MainActivity)?.hasGamepadButtons == false) return
    val style = theme.element(ThemeElement.PANEL)
    val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
    val alpha = (style.opacity ?: 0.78f).coerceAtMost(0.92f)
    val shape = elementShape(theme, style.round)
    Row(modifier.fillMaxWidth()
        .background(baseFill.copy(alpha = alpha), shape)
        .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.26f), shape)
        .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Copy(text, theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 2,
            centred = true, scale = 0.82f)
    }
}

/** Single-screen Midnight Glass chapter picker matching the Lower Manual Deck's chapter grid. */
@Composable
internal fun ManualChaptersDialog(
    theme: Theme,
    chapters: List<ManualDeckEntry>,
    activeTopicId: String?,
    onSelect: (String) -> Unit,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose) {
        ManualChaptersContent(theme, chapters, activeTopicId, onSelect, onClose)
    }
}

@Composable
internal fun ManualChaptersContent(
    theme: Theme,
    chapters: List<ManualDeckEntry>,
    activeTopicId: String?,
    onSelect: (String) -> Unit,
    onClose: () -> Unit,
) {
    ManualGlassCard(theme, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // With large text the heading and Close each need a full row.
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.semantics(mergeDescendants = true) { heading() }) {
                    Copy(stringResource(R.string.deck_manual_chapters_sub), theme, MetricRole.HEAD,
                        ColorRole.ACCENT, weight = 700)
                }
                Action(stringResource(R.string.view_close), theme, compact = true, action = onClose)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                chapters.forEach { entry ->
                    val current = activeTopicId == entry.id
                    ManualGlassChip(
                        theme, entry.label,
                        Modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
                            .semantics { selected = current },
                        selected = current, maxLines = Int.MAX_VALUE,
                    ) { onSelect(entry.id) }
                }
            }
        }
    }
}
