/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Upper-display full-bleed cinema overlay when a dual-screen user expands game artwork/screenshot from the
 * lower Game Dossier (S03: promotes media to the larger 6.0" upper display while keeping controls on the lower deck).
 */
@Composable
internal fun ThorUpperCinemaOverlay(theme: Theme, bus: ThorDeckBus) {
    val cinema = bus.cinemaMedia ?: return
    val picture by produceState<ImageBitmap?>(null, cinema.uri) {
        value = withContext(Dispatchers.IO) { cinema.art.picture(cinema.uri, 1920) }
    }
    val cardShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    Box(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.94f))
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .clickable(interactionSource = null, indication = null) { bus.cinemaSlot.act { it.onClose() } }) {
        val loaded = picture
        if (loaded != null) {
            Image(loaded, contentDescription = cinema.title, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 40.dp))
        } else {
            Box(Modifier.align(Alignment.Center)) {
                Copy(stringResource(R.string.play_with_loading), theme, color = ColorRole.MUTED)
            }
        }
        Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.85f), cardShape)
                .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.6f), cardShape)
                .padding(horizontal = 14.dp, vertical = 6.dp)) {
                Copy(cinema.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
                Copy(cinema.kindLabel, theme, MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1, scale = 0.85f)
            }
            Action(stringResource(R.string.view_close), theme, compact = true, primary = true) {
                bus.cinemaSlot.act { it.onClose() }
            }
        }
        if (cinema.tabs.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.88f), cardShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), cardShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Action("◀", theme, compact = true) { bus.cinemaSlot.act { it.onStep(-1) } }
                cinema.tabs.forEach { (kind, label) ->
                    DeckChip(theme, label, selected = kind == cinema.kind) {
                        bus.cinemaSlot.act { it.onSelectKind(kind) }
                    }
                }
                Action("▶", theme, compact = true) { bus.cinemaSlot.act { it.onStep(1) } }
            }
        }
    }
}

/**
 * The live, touchable Dual-Screen Lower Command Deck hosted on Display #4 when the lower screen is not
 * showing Game Details or the user's resting Cover Wall.
 * Leaves outer backdrop edges translucent so custom companion wallpapers shine through cleanly.
 */
@Composable
internal fun ThorDualDeckContent(theme: Theme, bus: ThorDeckBus) {
    // Generous horizontal breathing room preserves custom companion wallpaper visibility along edges (INV-640).
    val style = theme.element(ThemeElement.PANEL)
    val shape = elementShape(theme, style.round)
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val deckBg = theme.ink(ColorRole.SURFACE).copy(alpha = (style.opacity ?: 0.44f).coerceAtMost(0.75f))
        val deckBorder = theme.ink(ColorRole.FOCUS).copy(alpha = 0.30f)
        Column(Modifier.fillMaxSize().clip(shape).background(deckBg, shape).border(1.dp, deckBorder, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val broadcast = bus.broadcast
            val cinema = bus.cinemaMedia
            when {
                cinema != null -> CinemaLowerDeck(theme, cinema, bus)
                bus.activeModal == ThorDeckModal.BROADCAST && broadcast != null -> {
                    BroadcastLowerDeck(theme, broadcast, bus)
                }
                bus.activeModal == ThorDeckModal.RANDOM && bus.random != null -> {
                    bus.random?.let { RandomLowerDeck(theme, it, bus) }
                }
                bus.activeModal == ThorDeckModal.COLLECTIONS && bus.collections != null -> {
                    bus.collections?.let { CollectionsLowerDeck(theme, it, bus) }
                }
                bus.activeModal == ThorDeckModal.DISCOVER && bus.discover != null -> {
                    bus.discover?.let { DiscoverLowerDeck(theme, it, bus) }
                }
                bus.activePage == Page.SETTINGS && bus.settings != null ->
                    bus.settings?.let { SettingsLowerDeck(theme, it, bus) }
                bus.activePage == Page.MANUAL && bus.manual != null ->
                    bus.manual?.let { ManualLowerDeck(theme, it, bus) }
                bus.activePage == Page.APPS && bus.apps != null -> bus.apps?.let { AppsLowerDeck(theme, it, bus) }
                bus.activePage == Page.BBS && bus.bbs != null -> bus.bbs?.let { ModemLowerDeck(theme, it, bus) }
                bus.activePage == Page.LIBRARY && bus.library != null ->
                    bus.library?.let { LibraryLowerDeck(theme, it, bus) }
                else -> IdleBrandDeck(theme)
            }
        }
    }
}

@Composable
private fun IdleBrandDeck(theme: Theme) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = 0.65f)
    }
}

@Composable
private fun DeckHeader(theme: Theme, badge: String, title: String, trailing: (@Composable () -> Unit)? = null) {
    val badgeShape = RoundedCornerShape((theme.metric(MetricRole.CORNER) * 0.65f).dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f), badgeShape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f), badgeShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)) {
            Copy(badge, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, maxLines = 1, scale = 0.82f)
        }
        Box(Modifier.weight(1f)) {
            Copy(title, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
        }
        trailing?.invoke()
    }
}

@Composable
private fun DeckChip(theme: Theme, label: String, modifier: Modifier = Modifier,
    selected: Boolean = false, accent: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val bg = when {
        focused || selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.20f)
        else -> theme.ink(ColorRole.INSET).copy(alpha = 0.80f)
    }
    val edge = when {
        focused || selected -> theme.ink(ColorRole.FOCUS)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.75f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.30f)
    }
    val ink = when {
        focused || selected -> ColorRole.FOCUS
        accent -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    Box(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(shape).background(bg, shape).border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Copy(label, theme, MetricRole.CAPTION, ink, weight = if (focused || selected || accent) 700 else 600,
            maxLines = 1)
    }
}

@Composable
private fun DeckTile(theme: Theme, icon: String, title: String, modifier: Modifier = Modifier,
    subtitle: String? = null, selected: Boolean = false, accent: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val bg = when {
        focused || selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.18f)
        else -> theme.ink(ColorRole.INSET).copy(alpha = 0.82f)
    }
    val edge = when {
        focused || selected -> theme.ink(ColorRole.FOCUS)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.8f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.28f)
    }
    Row(modifier.onFocusChanged { focused = it.isFocused }
        .clip(shape).background(bg, shape).border(if (focused) 2.dp else 1.dp, edge, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Copy(icon, theme, MetricRole.BODY, if (focused || selected) ColorRole.FOCUS else ColorRole.ACCENT,
            weight = 700, maxLines = 1)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Copy(title, theme, MetricRole.CAPTION, if (focused || selected) ColorRole.FOCUS else ColorRole.TEXT,
                weight = 700, maxLines = 1)
            if (!subtitle.isNullOrBlank()) {
                Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.82f)
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryLowerDeck(theme: Theme, state: ThorLibraryDeckState, bus: ThorDeckBus) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val searching = state.searchWords.isNotBlank()
    if (searching) {
        val countText = state.totalCount?.let { numbers.format(it) } ?: numbers.format(state.shownCount)
        DeckHeader(theme, stringResource(R.string.deck_search_badge), "\"${state.searchWords}\"") {
            Copy(stringResource(R.string.deck_matches, countText), theme, MetricRole.CAPTION, ColorRole.ACCENT,
                weight = 700, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckChip(theme, stringResource(R.string.deck_clear_search), accent = true,
                modifier = Modifier.weight(1f)) { bus.librarySlot.act { it.onClearSearch() } }
            DeckChip(theme,
                stringResource(if (state.lettersMode) R.string.deck_search_field else R.string.deck_jump_az),
                selected = state.lettersMode, modifier = Modifier.weight(1f)) {
                bus.librarySlot.act { it.onToggleLetters() }
            }
            DeckChip(theme, stringResource(R.string.browser_all_platforms), modifier = Modifier.weight(1f)) {
                bus.librarySlot.act { it.onSelectAll() }
            }
        }
        Copy(stringResource(R.string.deck_filter_platform), theme, MetricRole.CAPTION, ColorRole.MUTED,
            weight = 600, maxLines = 1)
        PlatformChipStrip(theme, state.platforms, numbers) { id ->
            bus.librarySlot.act { it.onSelectPlatform(id) }
        }
        Spacer(Modifier.weight(1f))
        state.highlight?.let { HighlightBar(theme, it, bus) }
        return
    }
    val totalLabel = state.totalCount?.let { stringResource(R.string.deck_games_count, numbers.format(it)) } ?: ""
    DeckHeader(theme, stringResource(R.string.deck_command_badge), state.viewName) {
        if (totalLabel.isNotEmpty()) {
            Copy(totalLabel, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
    }
    val favLabel = state.favoritesCount?.let { stringResource(R.string.deck_saved_count, numbers.format(it)) }
        ?: stringResource(R.string.deck_pinned)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "▦", stringResource(R.string.browser_all_platforms),
                Modifier.weight(1f), subtitle = totalLabel.ifEmpty { stringResource(R.string.deck_full_library) },
                selected = state.platforms.none { it.selected }) { bus.librarySlot.act { it.onSelectAll() } }
            DeckTile(theme, "★", stringResource(R.string.browser_favorites_row),
                Modifier.weight(1f), subtitle = favLabel) { bus.librarySlot.act { it.onSelectFavorites() } }
            DeckTile(theme, stringResource(R.string.deck_az_badge),
                stringResource(if (state.lettersMode) R.string.deck_search_short else R.string.deck_jump_az_short),
                Modifier.weight(1f), subtitle = stringResource(R.string.deck_quick_seek),
                selected = state.lettersMode) { bus.librarySlot.act { it.onToggleLetters() } }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.onOpenRandom != null) {
                DeckTile(theme, "◎", stringResource(R.string.reel_title),
                    Modifier.weight(1f), subtitle = stringResource(R.string.deck_slot_sub)) {
                    bus.librarySlot.act { it.onOpenRandom?.invoke() }
                }
            }
            if (state.onOpenCollections != null) {
                DeckTile(theme, "▤", stringResource(R.string.collections_title),
                    Modifier.weight(1f), subtitle = stringResource(R.string.deck_collections_sub)) {
                    bus.librarySlot.act { it.onOpenCollections?.invoke() }
                }
            }
            if (state.onOpenDiscover != null) {
                DeckTile(theme, "✦", stringResource(R.string.discover_title),
                    Modifier.weight(1f), subtitle = stringResource(R.string.deck_discover_sub)) {
                    bus.librarySlot.act { it.onOpenDiscover?.invoke() }
                }
            }
        }
    }
    if (state.platforms.isNotEmpty()) {
        Copy(stringResource(R.string.deck_quick_system_jump), theme, MetricRole.CAPTION, ColorRole.MUTED,
            weight = 600, maxLines = 1, scale = 0.88f)
        PlatformChipStrip(theme, state.platforms, numbers) { id ->
            bus.librarySlot.act { it.onSelectPlatform(id) }
        }
    }
    Spacer(Modifier.weight(1f))
    val hl = state.highlight
    if (hl != null) {
        HighlightBar(theme, hl, bus)
    } else if (state.onOpenAndroidGames != null || state.onOpenShortcuts != null) {
        val androidLabel = stringResource(R.string.android_games_title)
        val shortcutsLabel = stringResource(R.string.shortcuts_title)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.onOpenAndroidGames != null) {
                DeckChip(theme, "▶ $androidLabel", modifier = Modifier.weight(1f)) {
                    bus.librarySlot.act { it.onOpenAndroidGames?.invoke() }
                }
            }
            if (state.onOpenShortcuts != null) {
                DeckChip(theme, "⊞ $shortcutsLabel", modifier = Modifier.weight(1f)) {
                    bus.librarySlot.act { it.onOpenShortcuts?.invoke() }
                }
            }
        }
    }
}

@Composable
private fun PlatformChipStrip(theme: Theme, platforms: List<ThorDeckPlatform>, numbers: NumberFormat,
    onSelect: (String?) -> Unit) {
    val scroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        platforms.take(24).forEach { p ->
            val label = p.count?.let { "${p.name} (${numbers.format(it)})" } ?: p.name
            DeckChip(theme, label, selected = p.selected) { onSelect(p.id) }
        }
    }
}

@Composable
private fun HighlightBar(theme: Theme, highlight: ThorDeckHighlight, bus: ThorDeckBus) {
    val shape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    Row(Modifier.fillMaxWidth()
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), shape)
        .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.65f), shape)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Copy(highlight.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
            val meta = listOfNotNull(highlight.system, highlight.subtitle).joinToString(" · ")
            Copy(meta, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.85f)
        }
        DeckChip(theme, stringResource(R.string.deck_details)) {
            bus.librarySlot.act { it.highlight?.onOpen?.invoke() }
        }
        DeckChip(theme, stringResource(R.string.deck_play_short), accent = true) {
            bus.librarySlot.act { it.highlight?.onPlay?.invoke() }
        }
    }
}

@Composable
private fun ColumnScope.CinemaLowerDeck(theme: Theme, cinema: ThorCinemaMedia, bus: ThorDeckBus) {
    DeckHeader(theme, stringResource(R.string.deck_cinema_badge), cinema.title) {
        DeckChip(theme, stringResource(R.string.deck_close), accent = true) {
            bus.cinemaSlot.act { it.onClose() }
        }
    }
    Copy(stringResource(R.string.deck_cinema_viewing, cinema.kindLabel), theme, MetricRole.CAPTION, ColorRole.MUTED,
        maxLines = 1)
    val cinemaScroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(cinemaScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cinema.tabs.forEach { (kind, label) ->
            DeckChip(theme, label, selected = kind == cinema.kind) {
                bus.cinemaSlot.act { it.onSelectKind(kind) }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckTile(theme, "◀", stringResource(R.string.deck_cinema_prev), Modifier.weight(1f),
            subtitle = stringResource(R.string.deck_cinema_prev_sub)) {
            bus.cinemaSlot.act { it.onStep(-1) }
        }
        DeckTile(theme, "▶", stringResource(R.string.deck_cinema_next), Modifier.weight(1f),
            subtitle = stringResource(R.string.deck_cinema_next_sub)) {
            bus.cinemaSlot.act { it.onStep(1) }
        }
    }
}

@Composable
private fun ColumnScope.RandomLowerDeck(theme: Theme, state: ThorRandomDeckState, bus: ThorDeckBus) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val cardShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    val artShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    DeckHeader(theme, stringResource(R.string.deck_random_badge), stringResource(R.string.reel_title)) {
        Copy(stringResource(R.string.deck_random_eligible, numbers.format(state.poolSize)), theme,
            MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
    }
    val winnerId = state.winnerGameId
    val winnerPicture by produceState<ImageBitmap?>(null, winnerId, state.art) {
        value = if (winnerId == null) null else withContext(Dispatchers.IO) {
            state.art.cardOrEmpty(winnerId, 720).picture
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        if (state.winnerTitle != null && winnerId != null) {
            Row(Modifier.fillMaxSize()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), cardShape)
                .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.85f), cardShape)
                .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1.05f).fillMaxSize()
                    .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.72f), artShape)
                    .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.45f), artShape)
                    .padding(6.dp),
                    contentAlignment = Alignment.Center) {
                    val pic = winnerPicture
                    if (pic != null) {
                        Image(pic, contentDescription = state.winnerTitle,
                            contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    } else if (state.winnerPlatformId != null) {
                        RandomBlankMediaPreview(theme, state.art, state.winnerPlatformId, state.winnerTitle)
                    } else {
                        Copy(state.winnerTitle, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                            weight = 700, maxLines = 3, centred = true)
                    }
                }
                Column(Modifier.weight(1f).fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Copy(stringResource(R.string.deck_random_pick), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                            weight = 700, maxLines = 1, scale = 0.80f)
                        Copy(state.winnerTitle, theme, MetricRole.HEAD, ColorRole.TEXT,
                            weight = 700, maxLines = 3)
                        state.winnerSystem?.let {
                            Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600, maxLines = 1)
                        }
                        state.winnerMeta?.takeIf { it.isNotBlank() }?.let {
                            Copy(it, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.88f)
                        }
                    }
                    if (state.onPlayWinner != null) {
                        DeckChip(theme, stringResource(R.string.deck_play_now), Modifier.fillMaxWidth(),
                            accent = true) { bus.randomSlot.act { it.onPlayWinner?.invoke() } }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.72f), cardShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.28f), cardShape)
                .padding(16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Copy(state.activeSystemsText, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                    weight = 700, maxLines = 1, centred = true)
                Copy(stringResource(R.string.deck_random_idle_hint), theme,
                    MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2, centred = true)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckTile(theme, "◎",
            stringResource(if (state.spinning) R.string.deck_random_spinning else R.string.deck_random_spin),
            Modifier.weight(1.4f), subtitle = stringResource(R.string.deck_random_spin_sub),
            accent = !state.spinning) {
            if (!state.spinning) bus.randomSlot.act { it.onSpin() }
        }
        DeckTile(theme, "✕", stringResource(R.string.deck_exit), Modifier.weight(0.8f),
            subtitle = stringResource(R.string.deck_random_exit_sub)) {
            bus.randomSlot.act { it.onExit() }
        }
    }
}

@Composable
private fun ColumnScope.CollectionsLowerDeck(theme: Theme, state: ThorCollectionsDeckState, bus: ThorDeckBus) {
    val classics = stringResource(R.string.collection_tpl_classics)
    val pickups = stringResource(R.string.collection_tpl_pickups)
    val coop = stringResource(R.string.collection_tpl_coop)
    val playing = stringResource(R.string.collection_tpl_playing)
    DeckHeader(theme, stringResource(R.string.deck_collections_badge),
        state.openCollectionName ?: stringResource(R.string.deck_collections_default)) {
        Copy(pluralStringResource(R.plurals.deck_collections_active, state.activeCount, state.activeCount), theme,
            MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
    }
    Copy(stringResource(R.string.deck_collections_templates), theme, MetricRole.CAPTION, ColorRole.MUTED,
        weight = 600, maxLines = 1)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "★", classics, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_classics_sub)) {
                bus.collectionsSlot.act { it.onCreateTemplate(classics) }
            }
            DeckTile(theme, "✦", pickups, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_pickups_sub)) {
                bus.collectionsSlot.act { it.onCreateTemplate(pickups) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "◈", coop, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_coop_sub)) {
                bus.collectionsSlot.act { it.onCreateTemplate(coop) }
            }
            DeckTile(theme, "▶", playing, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_playing_sub)) {
                bus.collectionsSlot.act { it.onCreateTemplate(playing) }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckChip(theme, stringResource(R.string.deck_collections_close), modifier = Modifier.fillMaxWidth()) {
        bus.collectionsSlot.act { it.onClose() }
    }
}

@Composable
private fun ColumnScope.DiscoverLowerDeck(theme: Theme, state: ThorDiscoverDeckState, bus: ThorDeckBus) {
    DeckHeader(theme, stringResource(R.string.deck_discover_badge),
        state.selectedPlatformName ?: stringResource(R.string.deck_discover_default)) {
        DeckChip(theme, stringResource(R.string.deck_close)) { bus.discoverSlot.act { it.onClose() } }
    }
    Copy(stringResource(R.string.deck_discover_era), theme, MetricRole.CAPTION, ColorRole.MUTED,
        weight = 600, maxLines = 1)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.eras.forEach { era ->
            DeckChip(theme, era, selected = era == state.activeEra) {
                bus.discoverSlot.act { it.onSelectEra(era) }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    if (state.selectedPlatformName != null) {
        DeckChip(theme, stringResource(R.string.deck_discover_all), accent = true, modifier = Modifier.fillMaxWidth()) {
            bus.discoverSlot.act { it.onAllPlatforms() }
        }
    }
}

@Composable
private fun ColumnScope.AppsLowerDeck(theme: Theme, state: ThorAppsDeckState, bus: ThorDeckBus) {
    val cardShape = elementShape(theme, theme.element(ThemeElement.PANEL).round)
    DeckHeader(theme, stringResource(R.string.deck_apps_badge),
        pluralStringResource(R.plurals.deck_apps_installed, state.totalCount, state.totalCount)) {
        DeckChip(theme, stringResource(R.string.deck_refresh)) { bus.appsSlot.act { it.onRefresh() } }
    }
    val catScroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(catScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.categories.forEach { cat ->
            DeckChip(theme, cat, selected = cat == state.activeCategory) {
                bus.appsSlot.act { it.onSelectCategory(cat) }
            }
        }
    }
    if (state.focusedAppName != null) {
        Row(Modifier.fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), cardShape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.7f), cardShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Copy(stringResource(R.string.deck_apps_selected), theme, MetricRole.CAPTION, ColorRole.FOCUS,
                    weight = 700, maxLines = 1, scale = 0.80f)
                Copy(state.focusedAppName, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
            }
            if (state.onOpenFocused != null) {
                DeckChip(theme, stringResource(R.string.deck_open_short), accent = true) {
                    bus.appsSlot.act { it.onOpenFocused?.invoke() }
                }
            }
            if (state.onInfoFocused != null) {
                DeckChip(theme, stringResource(R.string.deck_app_info)) {
                    bus.appsSlot.act { it.onInfoFocused?.invoke() }
                }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckTile(theme, "↓", stringResource(R.string.deck_apps_sources), Modifier.fillMaxWidth(),
        subtitle = stringResource(R.string.deck_apps_sources_sub)) {
        bus.appsSlot.act { it.onOpenSources() }
    }
}

@Composable
private fun ModemLowerDeck(theme: Theme, state: ThorBbsDeckState, bus: ThorDeckBus) {
    val statusColor = if (state.online) ColorRole.TERMINAL_GREEN else ColorRole.MUTED
    val statusShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    DeckHeader(theme, stringResource(R.string.deck_modem_badge), state.boardName) {
        Copy(stringResource(if (state.online) R.string.deck_modem_online else R.string.deck_modem_standby),
            theme, MetricRole.CAPTION, statusColor, weight = 700, maxLines = 1)
    }
    val noNumber = stringResource(R.string.deck_modem_no_number)
    val friendsText = pluralStringResource(R.plurals.deck_modem_friends, state.limit, state.friendsOn, state.limit)
    val missedText = if (state.missed > 0) {
        pluralStringResource(R.plurals.deck_modem_missed, state.missed, state.missed)
    } else null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val meta = listOfNotNull(state.number ?: noNumber, friendsText, missedText).joinToString(" · ")
        Box(Modifier.weight(1f).background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), statusShape)
            .border(1.dp, theme.ink(statusColor).copy(alpha = 0.5f), statusShape)
            .padding(horizontal = 12.dp, vertical = 8.dp)) {
            Copy(meta, theme, MetricRole.CAPTION, statusColor, weight = 600, maxLines = 1)
        }
        DeckChip(theme,
            stringResource(if (state.online) R.string.deck_modem_turn_off else R.string.deck_modem_turn_on),
            accent = !state.online, selected = state.online) {
            bus.bbsSlot.act { it.onTogglePower() }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "⌂", stringResource(R.string.deck_modem_home), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_home_sub),
                selected = state.activeSection == "HOME") { bus.bbsSlot.act { it.onOpenSection("HOME") } }
            DeckTile(theme, "⌘", stringResource(R.string.deck_modem_chat), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_chat_sub),
                selected = state.activeSection == "CHAT") { bus.bbsSlot.act { it.onOpenSection("CHAT") } }
            DeckTile(theme, "▤", stringResource(R.string.deck_modem_files), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_files_sub),
                selected = state.activeSection == "FILES") { bus.bbsSlot.act { it.onOpenSection("FILES") } }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "☎", stringResource(R.string.deck_modem_connect), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_connect_sub),
                selected = state.activeSection == "CONNECT") { bus.bbsSlot.act { it.onOpenSection("CONNECT") } }
            DeckTile(theme, "≡", stringResource(R.string.deck_modem_boards), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_boards_sub),
                selected = state.activeSection == "BOARDS") { bus.bbsSlot.act { it.onOpenSection("BOARDS") } }
            DeckTile(theme, "⚙", stringResource(R.string.deck_modem_manage), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_modem_manage_sub),
                selected = state.activeSection == "MANAGE") { bus.bbsSlot.act { it.onOpenSection("MANAGE") } }
        }
    }
}

@Composable
private fun ColumnScope.ManualLowerDeck(theme: Theme, state: ThorManualDeckState, bus: ThorDeckBus) {
    val subtitle = stringResource(
        if (state.showingResources) R.string.deck_manual_resources_sub else R.string.deck_manual_chapters_sub,
    )
    DeckHeader(theme, stringResource(R.string.deck_manual_badge), subtitle) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val followLabel = stringResource(
                when {
                    !state.followLoaded -> R.string.deck_manual_follow_loading
                    state.followSettings -> R.string.deck_manual_follow_on
                    else -> R.string.deck_manual_follow_off
                },
            )
            DeckChip(theme, followLabel, selected = state.followLoaded && state.followSettings) {
                if (state.followLoaded) bus.manualSlot.act { it.onToggleFollow() }
            }
            DeckChip(theme, stringResource(R.string.deck_close)) { bus.manualSlot.act { it.onClose() } }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DeckChip(theme, stringResource(R.string.deck_manual_guide_tab), selected = !state.showingResources,
            modifier = Modifier.weight(1f)) { bus.manualSlot.act { it.onSelectBook(false) } }
        DeckChip(theme, stringResource(R.string.deck_manual_resources_tab), selected = state.showingResources,
            modifier = Modifier.weight(1f)) { bus.manualSlot.act { it.onSelectBook(true) } }
        val splitRes = if (state.settingsPaneOpen) R.string.manual_hide_settings else R.string.manual_split_settings
        DeckChip(theme, stringResource(splitRes), selected = state.settingsPaneOpen,
            modifier = Modifier.weight(1f)) {
            bus.manualSlot.act { it.onToggleSettingsPane() }
        }
    }
    val linkedLabel = state.linkedSettingLabel
    if (!state.showingResources && linkedLabel != null && state.onGoToLinkedSetting != null) {
        DeckChip(theme, stringResource(R.string.manual_open_setting_deck, linkedLabel), accent = true,
            modifier = Modifier.fillMaxWidth()) { bus.manualSlot.act { it.onGoToLinkedSetting?.invoke() } }
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (state.showingResources) {
            val allSelected = state.activeResourceCategory == null
            DeckTile(theme, "◈", stringResource(R.string.deck_manual_all_resources),
                subtitle = stringResource(R.string.deck_manual_all_resources_sub),
                selected = allSelected, modifier = Modifier.fillMaxWidth()) {
                bus.manualSlot.act { it.onSelectResourceCategory(null) }
            }
            state.resourceCategories.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(theme, "◈", entry.label,
                            selected = state.activeResourceCategory == entry.id,
                            modifier = Modifier.weight(1f)) {
                            bus.manualSlot.act { it.onSelectResourceCategory(entry.id) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            state.chapters.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(theme, "§", entry.label, selected = state.activeTopicId == entry.id,
                            modifier = Modifier.weight(1f)) {
                            bus.manualSlot.act { it.onJumpChapter(entry.id) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private data class DeckGroupEntry(val key: String, val icon: String, val label: String)

@Composable
private fun ColumnScope.SettingsLowerDeck(theme: Theme, state: ThorSettingsDeckState, bus: ThorDeckBus) {
    val telemetry = rememberDeviceTelemetry()
    val footerShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    DeckHeader(theme, stringResource(R.string.deck_settings_badge),
        stringResource(R.string.deck_settings_categories)) {
        if (state.activeSection.isNotEmpty()) {
            DeckChip(theme, stringResource(R.string.deck_settings_all_tiles), accent = true) {
                bus.settingsSlot.act { it.onBackToSettings() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.onOpenEmulators != null) {
                    DeckChip(theme, stringResource(R.string.deck_settings_emulators)) {
                        bus.settingsSlot.act { it.onOpenEmulators?.invoke() }
                    }
                }
                if (state.onOpenUpdates != null) {
                    DeckChip(theme, stringResource(R.string.deck_settings_updates)) {
                        bus.settingsSlot.act { it.onOpenUpdates?.invoke() }
                    }
                }
            }
        }
    }
    val groups = SettingsCategory882.entries.map { cat ->
        DeckGroupEntry(cat.name, settingsCategoryIcon(cat), stringResource(cat.label))
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        groups.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { group ->
                    val isSelected = state.selectedCategory == group.key && state.activeSection.isEmpty()
                    DeckTile(theme, group.icon, group.label, selected = isSelected, modifier = Modifier.weight(1f)) {
                        bus.settingsSlot.act { it.onSelectCategory(group.key) }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    Row(Modifier.fillMaxWidth()
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), footerShape)
        .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), footerShape)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Copy(telemetry, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.82f)
        Copy(stringResource(R.string.deck_version_tag, BuildConfig.VERSION_NAME), theme, MetricRole.CAPTION,
            ColorRole.ACCENT, weight = 700, maxLines = 1, scale = 0.82f)
    }
}

private fun settingsCategoryIcon(category: SettingsCategory882): String = when (category) {
    SettingsCategory882.LIBRARY -> "▦"
    SettingsCategory882.DEVICE -> "⊞"
    SettingsCategory882.LOOK -> "◈"
    SettingsCategory882.ONLINE -> "☁"
    SettingsCategory882.TOOLS -> "⚙"
    SettingsCategory882.SHARE -> "↗"
    SettingsCategory882.MAINTENANCE -> "▤"
}

@Composable
private fun ColumnScope.BroadcastLowerDeck(theme: Theme, state: ThorBroadcastDeckState, bus: ThorDeckBus) {
    DeckHeader(theme, stringResource(R.string.deck_broadcast_badge),
        stringResource(if (state.recording) R.string.deck_broadcast_recording else R.string.deck_broadcast_idle)) {
        DeckChip(theme, stringResource(R.string.deck_close)) { bus.broadcastSlot.act { it.onClose() } }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.recording) {
            DeckTile(theme, "■", stringResource(R.string.deck_broadcast_stop), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_broadcast_stop_sub), accent = true) {
                bus.broadcastSlot.act { it.onStop() }
            }
        } else {
            DeckTile(theme, "●", stringResource(R.string.capture_record), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_broadcast_record_sub), accent = true) {
                bus.broadcastSlot.act { it.onRecord() }
            }
            DeckTile(theme, "◉", stringResource(R.string.capture_go_live_short), Modifier.weight(1f),
                subtitle = stringResource(R.string.deck_broadcast_live_sub)) {
                bus.broadcastSlot.act { it.onGoLive() }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckTile(theme, "⚙", stringResource(R.string.deck_broadcast_settings), Modifier.fillMaxWidth(),
        subtitle = stringResource(R.string.deck_broadcast_settings_sub)) {
        bus.broadcastSlot.act { it.onOpenRecordings() }
    }
}

@Composable
private fun rememberDeviceTelemetry(): String {
    val resources = LocalResources.current
    val fallback = stringResource(R.string.deck_telemetry_fallback)
    val deviceWord = stringResource(R.string.deck_telemetry_device)
    val androidLabel = stringResource(R.string.deck_telemetry_android, Build.VERSION.RELEASE)
    var text by remember(fallback) { mutableStateOf(Build.MODEL ?: fallback) }
    LaunchedEffect(resources, deviceWord, androidLabel) {
        val freeGb = withContext(Dispatchers.IO) {
            runCatching {
                val stat = StatFs(Environment.getDataDirectory().path)
                stat.availableBytes / (1024L * 1024L * 1024L)
            }.getOrNull()
        }
        val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: deviceWord
        text = if (freeGb != null) {
            resources.getString(R.string.deck_telemetry_free, model, androidLabel, freeGb)
        } else {
            resources.getString(R.string.deck_telemetry_basic, model, androidLabel)
        }
    }
    return text
}
