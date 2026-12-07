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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/** Named deck tile entry for Guide chapters and Help & Resources categories. */
internal data class ManualDeckEntry(val id: String, val label: String)

/** Monotonic request sent from the Lower Manual Deck to jump Help & Resources to a category (null = all categories). */
internal data class HelpResourceCategoryRequest(val nonce: Int, val categoryId: String?)

/** Curated Guide chapters surfaced on the Thor Lower Manual Deck, ordered by everyday player workflow. */
internal val MANUAL_CURATED_CHAPTERS: List<ManualDeckEntry> = listOf(
    ManualDeckEntry("manual.home", "Getting Started"),
    ManualDeckEntry("manual.library_browse", "Browsing Library"),
    ManualDeckEntry("manual.library_search", "Search & A–Z Jump"),
    ManualDeckEntry("manual.game_launch", "Launching Games"),
    ManualDeckEntry("manual.emulator_capabilities", "Emulators & Play With"),
    ManualDeckEntry("manual.game_media", "Artwork & Scraping"),
    ManualDeckEntry("manual.folder_access", "Game Folders & SD"),
    ManualDeckEntry("manual.cover_style", "Cover Styles & Views"),
    ManualDeckEntry("manual.library_choices", "Favorites & Hidden"),
    ManualDeckEntry("manual.voice_input", "Voice Search"),
    ManualDeckEntry("manual.random_game", "Slot Machine"),
    ManualDeckEntry("manual.collections", "Collections & Lists"),
    ManualDeckEntry("manual.recordings", "Record & Broadcast"),
    ManualDeckEntry("manual.achievements", "RetroAchievements"),
    ManualDeckEntry("manual.steam", "Steam & PC Games"),
    ManualDeckEntry("manual.arrange", "Arrange Screens"),
)

/**
 * Translucent Midnight Arcade glass card shared by the Manual Reader and Companion Settings panes (Build 33 Hybrid
 * A+C). Wrapping the viewport in a clipped glass shell keeps rounded top and bottom cyan borders permanently aligned
 * while inner text scrolls cleanly.
 */
@Composable
internal fun ManualGlassCard(theme: Theme, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
    val alpha = (style.opacity ?: 0.78f).coerceAtMost(0.84f)
    val shape = RoundedCornerShape(16.dp)
    val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.42f)
    CompositionLocalProvider(LocalElementText provides style.content.takeIf { it != theme.color(ColorRole.TEXT) }) {
        Column(modifier.clip(shape).background(baseFill.copy(alpha = alpha), shape).border(1.dp, rim, shape),
            content = content)
    }
}

/** Slim translucent glass command strip used above single-screen Manual panes or inside the Reader header. */
@Composable
internal fun ManualGlassStrip(theme: Theme, modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val baseFill = Color(style.fill ?: theme.color(ColorRole.SURFACE))
    val alpha = (style.opacity ?: 0.78f).coerceAtMost(0.82f)
    val shape = RoundedCornerShape(14.dp)
    val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.38f)
    Row(modifier.fillMaxWidth().clip(shape).background(baseFill.copy(alpha = alpha), shape)
        .border(1.dp, rim, shape).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** Compact glowing status pill badge matching the Lower Manual Deck header aesthetic. */
@Composable
internal fun ManualGlassBadge(theme: Theme, label: String, accent: Boolean = false) {
    val role = if (accent) ColorRole.ACCENT else ColorRole.FOCUS
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.background(theme.ink(role).copy(alpha = 0.16f), shape)
        .border(1.dp, theme.ink(role).copy(alpha = 0.58f), shape)
        .padding(horizontal = 9.dp, vertical = 3.dp)) {
        Copy(label, theme, MetricRole.CAPTION, role, weight = 700, maxLines = 1, scale = 0.82f)
    }
}

/** Sleek Midnight Glass interactive chip matching the Lower Deck pills with clear gamepad focus outline. */
@Composable
internal fun ManualGlassChip(theme: Theme, label: String, modifier: Modifier = Modifier,
    selected: Boolean = false, accent: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.20f)
        else -> theme.ink(ColorRole.INSET).copy(alpha = 0.80f)
    }
    val edge = when {
        focused -> theme.ink(ColorRole.FOCUS)
        selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.85f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.75f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.34f)
    }
    val ink = when {
        selected -> ColorRole.FOCUS
        accent -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(shape).background(bg, shape)
        .border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        Copy(label, theme, MetricRole.CAPTION, ink, weight = if (selected || accent || focused) 700 else 600,
            maxLines = 1)
    }
}

/**
 * Dark-glass action tile for the Manual workspace's Settings companion pane. Keeps Role.Button, full ACTION minimum
 * touch/focus height, and exact string labels so accessibility, controller navigation, and ManualWideSettingsTest
 * behave identically while matching the Midnight Glass aesthetic.
 */
@Composable
internal fun ManualGlassSettingsTile(theme: Theme, icon: String, label: String,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val bg = if (focused) theme.ink(ColorRole.FOCUS).copy(alpha = 0.20f)
        else theme.ink(ColorRole.INSET).copy(alpha = 0.82f)
    val edge = if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED).copy(alpha = 0.30f)
    Row(modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(shape).background(bg, shape)
        .border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Copy(icon, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.ACCENT,
            weight = 700, maxLines = 1)
        Copy(label, theme, MetricRole.BODY, if (focused) ColorRole.FOCUS else ColorRole.TEXT,
            weight = 600, maxLines = 2)
    }
}
