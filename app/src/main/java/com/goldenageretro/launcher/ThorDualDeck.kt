/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Active top-level modal that owns the companion Lower Deck (prevents stale lower-screen content). */
internal enum class ThorDeckModal { NONE, RANDOM, COLLECTIONS, DISCOVER, BROADCAST }

/** One platform pill shown on the Library Lower Command Deck. */
internal data class ThorDeckPlatform(val id: String?, val name: String, val count: Long?, val selected: Boolean)

/** Currently focused or highlighted game summary on the Library Lower Command Deck. */
internal data class ThorDeckHighlight(
    val title: String,
    val system: String,
    val subtitle: String?,
    val favorite: Boolean,
    val onOpen: () -> Unit,
    val onPlay: () -> Unit,
)

/** Read-only snapshot + callbacks owned by LibraryBrowser for the Thor Lower Command Deck (Library400). */
internal data class ThorLibraryDeckState(
    val viewName: String,
    val searchWords: String,
    val shownCount: Int,
    val totalCount: Long?,
    val favoritesCount: Long?,
    val lettersMode: Boolean,
    val platforms: List<ThorDeckPlatform>,
    val highlight: ThorDeckHighlight?,
    val onSelectAll: () -> Unit,
    val onSelectFavorites: () -> Unit,
    val onSelectPlatform: (String?) -> Unit,
    val onClearSearch: () -> Unit,
    val onToggleLetters: () -> Unit,
    val onOpenRandom: (() -> Unit)?,
    val onOpenCollections: (() -> Unit)?,
    val onOpenDiscover: (() -> Unit)?,
    val onOpenAndroidGames: (() -> Unit)?,
    val onOpenShortcuts: (() -> Unit)?,
)

/** Full-screen media promoted from the Lower Game Dossier to the larger 6.0" Upper Display on dual screen. */
internal data class ThorCinemaMedia(
    val title: String,
    val kind: MediaKind,
    val kindLabel: String,
    val uri: Uri,
    val tabs: List<Pair<MediaKind, String>>,
    val art: GameArt,
    val onSelectKind: (MediaKind) -> Unit,
    val onStep: (Int) -> Unit,
    val onClose: () -> Unit,
)

/** Read-only snapshot + callbacks owned by RandomGamePanel for the Lower Nostalgia Jackpot Console. */
internal data class ThorRandomDeckState(
    val poolSize: Int,
    val activeSystemsText: String,
    val spinning: Boolean,
    val winnerGameId: String?,
    val winnerPlatformId: String?,
    val winnerTitle: String?,
    val winnerSystem: String?,
    val winnerMeta: String?,
    val art: GameArt,
    val onSpin: () -> Unit,
    val onPlayWinner: (() -> Unit)?,
    val onExit: () -> Unit,
)

/** Read-only snapshot + callbacks owned by CollectionsPanel for the Lower Collection Builder Deck. */
internal data class ThorCollectionsDeckState(
    val activeCount: Int,
    val openCollectionName: String?,
    val onCreateTemplate: (String) -> Unit,
    val onClose: () -> Unit,
)

/** Read-only snapshot + callbacks owned by DiscoverPanel for the Lower Era & Catalog Deck. */
internal data class ThorDiscoverDeckState(
    val selectedPlatformName: String?,
    val activeEra: String,
    val eras: List<String>,
    val onSelectEra: (String) -> Unit,
    val onAllPlatforms: () -> Unit,
    val onClose: () -> Unit,
)

/** Read-only snapshot + callbacks owned by AppsPage for the Lower App Category & Inspector Deck. */
internal data class ThorAppsDeckState(
    val totalCount: Int,
    val activeCategory: String,
    val categories: List<String>,
    val focusedAppName: String?,
    val onSelectCategory: (String) -> Unit,
    val onOpenFocused: (() -> Unit)?,
    val onInfoFocused: (() -> Unit)?,
    val onRefresh: () -> Unit,
    val onOpenSources: () -> Unit,
)

/** Read-only snapshot + callbacks for the Lower Midnight-CRT Modem Deck. */
internal data class ThorBbsDeckState(
    val online: Boolean,
    val boardName: String,
    val number: String?,
    val friendsOn: Int,
    val limit: Int,
    val missed: Int,
    val activeSection: String,
    val onTogglePower: () -> Unit,
    val onOpenSection: (String) -> Unit,
)

/** Read-only snapshot + callbacks owned by ManualWorkspace for the Lower Dual-Screen Manual Deck. */
internal data class ThorManualDeckState(
    val showingResources: Boolean,
    val followSettings: Boolean,
    val followLoaded: Boolean,
    val settingsPaneOpen: Boolean,
    val activeTopicId: String?,
    val activeResourceCategory: String?,
    val linkedSettingLabel: String?,
    val chapters: List<ManualDeckEntry>,
    val resourceCategories: List<ManualDeckEntry>,
    val onSelectBook: (Boolean) -> Unit,
    val onToggleFollow: () -> Unit,
    val onToggleSettingsPane: () -> Unit,
    val onGoToLinkedSetting: (() -> Unit)?,
    val onJumpChapter: (String) -> Unit,
    val onSelectResourceCategory: (String?) -> Unit,
    val onClose: () -> Unit,
)

/** Read-only snapshot + callbacks owned by FoundationShell/SettingsTiles for the Persistent Settings Navigator. */
internal data class ThorSettingsDeckState(
    val selectedCategory: String,
    val activeSection: String,
    val onSelectCategory: (String) -> Unit,
    val onBackToSettings: () -> Unit,
    val onOpenUpdates: (() -> Unit)?,
)

/** Read-only snapshot + callbacks owned by RecordDot for the Lower Broadcast Studio Deck. */
internal data class ThorBroadcastDeckState(
    val recording: Boolean,
    val onRecord: () -> Unit,
    val onGoLive: () -> Unit,
    val onStop: () -> Unit,
    val onOpenRecordings: () -> Unit,
    val onClose: () -> Unit,
)

/**
 * In-memory, main-thread dual-screen deck coordinator owned by FoundationShell.
 * Strictly read-only snapshots + caller-owned callbacks: no database reads, no persisted state, no launch authority.
 */
internal class ThorDeckBus {
    var activePage by mutableStateOf(Page.LIBRARY)
    var activeModal by mutableStateOf(ThorDeckModal.NONE)
    var cinemaMedia by mutableStateOf<ThorCinemaMedia?>(null)
    var library by mutableStateOf<ThorLibraryDeckState?>(null)
    var random by mutableStateOf<ThorRandomDeckState?>(null)
    var collections by mutableStateOf<ThorCollectionsDeckState?>(null)
    var discover by mutableStateOf<ThorDiscoverDeckState?>(null)
    var apps by mutableStateOf<ThorAppsDeckState?>(null)
    var bbs by mutableStateOf<ThorBbsDeckState?>(null)
    var manual by mutableStateOf<ThorManualDeckState?>(null)
    var settings by mutableStateOf<ThorSettingsDeckState?>(null)
    var broadcast by mutableStateOf<ThorBroadcastDeckState?>(null)
}

internal val LocalThorDeckBus = compositionLocalOf<ThorDeckBus?> { null }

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
    Box(Modifier.fillMaxSize().background(Color(0xF0050B16)).windowInsetsPadding(WindowInsets.safeDrawing)
        .clickable(interactionSource = null, indication = null) { cinema.onClose() }) {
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
            Column(Modifier.background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp)) {
                Copy(cinema.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
                Copy(cinema.kindLabel, theme, MetricRole.CAPTION, ColorRole.FOCUS, maxLines = 1, scale = 0.85f)
            }
            Action(stringResource(R.string.view_close), theme, compact = true, primary = true) { cinema.onClose() }
        }
        if (cinema.tabs.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                .background(theme.ink(ColorRole.SURFACE).copy(alpha = 0.88f), RoundedCornerShape(12.dp))
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Action("◀", theme, compact = true) { cinema.onStep(-1) }
                cinema.tabs.forEach { (kind, label) ->
                    DeckChip(theme, label, selected = kind == cinema.kind) { cinema.onSelectKind(kind) }
                }
                Action("▶", theme, compact = true) { cinema.onStep(1) }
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
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val deckBg = theme.ink(ColorRole.SURFACE).copy(alpha = 0.40f)
        val deckBorder = theme.ink(ColorRole.FOCUS).copy(alpha = 0.28f)
        val shape = RoundedCornerShape(16.dp)
        Column(Modifier.fillMaxSize().background(deckBg, shape).border(1.dp, deckBorder, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val broadcast = bus.broadcast
            val cinema = bus.cinemaMedia
            when {
                cinema != null -> CinemaLowerDeck(theme, cinema)
                bus.activeModal == ThorDeckModal.BROADCAST && broadcast != null -> {
                    BroadcastLowerDeck(theme, broadcast)
                }
                bus.activeModal == ThorDeckModal.RANDOM && bus.random != null -> {
                    RandomLowerDeck(theme, bus.random!!)
                }
                bus.activeModal == ThorDeckModal.COLLECTIONS && bus.collections != null -> {
                    CollectionsLowerDeck(theme, bus.collections!!)
                }
                bus.activeModal == ThorDeckModal.DISCOVER && bus.discover != null -> {
                    DiscoverLowerDeck(theme, bus.discover!!)
                }
                bus.activePage == Page.SETTINGS && bus.settings != null -> SettingsLowerDeck(theme, bus.settings!!)
                bus.activePage == Page.MANUAL && bus.manual != null -> ManualLowerDeck(theme, bus.manual!!)
                bus.activePage == Page.APPS && bus.apps != null -> AppsLowerDeck(theme, bus.apps!!)
                bus.activePage == Page.BBS && bus.bbs != null -> ModemLowerDeck(theme, bus.bbs!!)
                bus.activePage == Page.LIBRARY && bus.library != null -> LibraryLowerDeck(theme, bus.library!!)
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f), RoundedCornerShape(8.dp))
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
    val bg = when {
        selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.20f)
        else -> theme.ink(ColorRole.INSET).copy(alpha = 0.80f)
    }
    val edge = when {
        selected -> theme.ink(ColorRole.FOCUS)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.75f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.30f)
    }
    val ink = when {
        selected -> ColorRole.FOCUS
        accent -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    Box(modifier.background(bg, RoundedCornerShape(10.dp)).border(1.dp, edge, RoundedCornerShape(10.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Copy(label, theme, MetricRole.CAPTION, ink, weight = if (selected || accent) 700 else 600, maxLines = 1)
    }
}

@Composable
private fun DeckTile(theme: Theme, icon: String, title: String, modifier: Modifier = Modifier,
    subtitle: String? = null, selected: Boolean = false, accent: Boolean = false, onClick: () -> Unit) {
    val bg = when {
        selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.18f)
        else -> theme.ink(ColorRole.INSET).copy(alpha = 0.82f)
    }
    val edge = when {
        selected -> theme.ink(ColorRole.FOCUS)
        accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.8f)
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.28f)
    }
    Row(modifier.background(bg, RoundedCornerShape(12.dp)).border(1.dp, edge, RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Copy(icon, theme, MetricRole.BODY, if (selected) ColorRole.FOCUS else ColorRole.ACCENT,
            weight = 700, maxLines = 1)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Copy(title, theme, MetricRole.CAPTION, if (selected) ColorRole.FOCUS else ColorRole.TEXT,
                weight = 700, maxLines = 1)
            if (!subtitle.isNullOrBlank()) {
                Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.82f)
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryLowerDeck(theme: Theme, state: ThorLibraryDeckState) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val searching = state.searchWords.isNotBlank()
    if (searching) {
        val countText = state.totalCount?.let { numbers.format(it) } ?: numbers.format(state.shownCount)
        DeckHeader(theme, "SEARCH DECK", "\"${state.searchWords}\"") {
            Copy("$countText matches", theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckChip(theme, "✕ Clear Search", accent = true, modifier = Modifier.weight(1f)) { state.onClearSearch() }
            DeckChip(theme, if (state.lettersMode) "🔍 Search Field" else "A–Z Jump", selected = state.lettersMode,
                modifier = Modifier.weight(1f)) { state.onToggleLetters() }
            DeckChip(theme, "All Platforms", modifier = Modifier.weight(1f)) { state.onSelectAll() }
        }
        Copy("Filter by Platform", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
        PlatformChipStrip(theme, state.platforms, numbers, state.onSelectPlatform)
        Spacer(Modifier.weight(1f))
        state.highlight?.let { HighlightBar(theme, it) }
        return
    }
    val totalLabel = state.totalCount?.let { "${numbers.format(it)} games" } ?: ""
    DeckHeader(theme, "COMMAND DECK", state.viewName) {
        if (totalLabel.isNotEmpty()) {
            Copy(totalLabel, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
    }
    // 2x3 Quick View Tiles (S01 redesign)
    val favLabel = state.favoritesCount?.let { "${numbers.format(it)} saved" } ?: "Pinned"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "▦", stringResource(R.string.browser_all_platforms),
                Modifier.weight(1f), subtitle = totalLabel.ifEmpty { "Full library" },
                selected = state.platforms.none { it.selected }) { state.onSelectAll() }
            DeckTile(theme, "★", stringResource(R.string.browser_favorites_row),
                Modifier.weight(1f), subtitle = favLabel) { state.onSelectFavorites() }
            DeckTile(theme, "A–Z", if (state.lettersMode) "Search" else "Jump A–Z",
                Modifier.weight(1f), subtitle = "Quick seek",
                selected = state.lettersMode) { state.onToggleLetters() }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.onOpenRandom?.let { open ->
                DeckTile(theme, "◎", stringResource(R.string.reel_title),
                    Modifier.weight(1f), subtitle = "Slot pick") { open() }
            }
            state.onOpenCollections?.let { open ->
                DeckTile(theme, "▤", stringResource(R.string.collections_title),
                    Modifier.weight(1f), subtitle = "Custom lists") { open() }
            }
            state.onOpenDiscover?.let { open ->
                DeckTile(theme, "✦", stringResource(R.string.discover_title),
                    Modifier.weight(1f), subtitle = "Catalog") { open() }
            }
        }
    }
    if (state.platforms.isNotEmpty()) {
        Copy("Quick System Jump", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1, scale = 0.88f)
        PlatformChipStrip(theme, state.platforms, numbers, state.onSelectPlatform)
    }
    Spacer(Modifier.weight(1f))
    val hl = state.highlight
    if (hl != null) {
        HighlightBar(theme, hl)
    } else if (state.onOpenAndroidGames != null || state.onOpenShortcuts != null) {
        val androidLabel = stringResource(R.string.android_games_title)
        val shortcutsLabel = stringResource(R.string.shortcuts_title)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.onOpenAndroidGames?.let { open ->
                DeckChip(theme, "▶ $androidLabel", modifier = Modifier.weight(1f)) { open() }
            }
            state.onOpenShortcuts?.let { open ->
                DeckChip(theme, "⊞ $shortcutsLabel", modifier = Modifier.weight(1f)) { open() }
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
private fun HighlightBar(theme: Theme, highlight: ThorDeckHighlight) {
    Row(Modifier.fillMaxWidth()
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), RoundedCornerShape(12.dp))
        .border(1.dp, theme.ink(ColorRole.ACCENT).copy(alpha = 0.65f), RoundedCornerShape(12.dp))
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Copy(highlight.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
            val meta = listOfNotNull(highlight.system, highlight.subtitle).joinToString(" · ")
            Copy(meta, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.85f)
        }
        DeckChip(theme, "Details") { highlight.onOpen() }
        DeckChip(theme, "▶ Play", accent = true) { highlight.onPlay() }
    }
}

@Composable
private fun ColumnScope.CinemaLowerDeck(theme: Theme, cinema: ThorCinemaMedia) {
    DeckHeader(theme, "CINEMA DECK", cinema.title) {
        DeckChip(theme, "✕ Close", accent = true) { cinema.onClose() }
    }
    Copy("Viewing ${cinema.kindLabel} on Upper Display", theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
    val cinemaScroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(cinemaScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cinema.tabs.forEach { (kind, label) ->
            DeckChip(theme, label, selected = kind == cinema.kind) { cinema.onSelectKind(kind) }
        }
    }
    Spacer(Modifier.weight(1f))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckTile(theme, "◀", "Previous Media", Modifier.weight(1f), subtitle = "Step left") {
            cinema.onStep(-1)
        }
        DeckTile(theme, "▶", "Next Media", Modifier.weight(1f), subtitle = "Step right") {
            cinema.onStep(1)
        }
    }
}

@Composable
private fun ColumnScope.RandomLowerDeck(theme: Theme, state: ThorRandomDeckState) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    DeckHeader(theme, "JACKPOT CONSOLE", "Random Game") {
        val eligible = "${numbers.format(state.poolSize)} eligible"
        Copy(eligible, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
    }
    val winnerId = state.winnerGameId
    val winnerPicture by produceState<ImageBitmap?>(null, winnerId, state.art) {
        value = if (winnerId == null) null else withContext(Dispatchers.IO) {
            state.art.cardOrEmpty(winnerId, 720).picture
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        if (state.winnerTitle != null && winnerId != null) {
            val cardShape = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxSize()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), cardShape)
                .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.85f), cardShape)
                .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // Large framed artwork showcase on the lower 3.92" display when available.
                val artShape = RoundedCornerShape(10.dp)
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
                        Copy("JACKPOT PICK", theme, MetricRole.CAPTION, ColorRole.FOCUS,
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
                    state.onPlayWinner?.let { play ->
                        DeckChip(theme, "▶ Play Now", Modifier.fillMaxWidth(), accent = true) { play() }
                    }
                }
            }
        } else {
            val idleShape = RoundedCornerShape(14.dp)
            Column(Modifier.fillMaxSize()
                .background(theme.ink(ColorRole.INSET).copy(alpha = 0.72f), idleShape)
                .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.28f), idleShape)
                .padding(16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Copy(state.activeSystemsText, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                    weight = 700, maxLines = 1, centred = true)
                Copy("Spin the reels to showcase your pick and box art here.", theme,
                    MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2, centred = true)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckTile(theme, "◎", if (state.spinning) "Spinning…" else "SPIN REELS",
            Modifier.weight(1.4f), subtitle = "Roll a new pick", accent = !state.spinning) {
            if (!state.spinning) state.onSpin()
        }
        DeckTile(theme, "✕", "Exit", Modifier.weight(0.8f), subtitle = "Return to Library") {
            state.onExit()
        }
    }
}

@Composable
private fun ColumnScope.CollectionsLowerDeck(theme: Theme, state: ThorCollectionsDeckState) {
    DeckHeader(theme, "COLLECTION BUILDER", state.openCollectionName ?: "My Collections") {
        Copy("${state.activeCount} active", theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
    }
    Copy("One-Tap Starter Templates", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "★", "All-Time Classics", Modifier.weight(1f), subtitle = "Must-play retro gems") {
                state.onCreateTemplate("All-Time Classics")
            }
            DeckTile(theme, "⚡", "15-Min Pickups", Modifier.weight(1f), subtitle = "Quick arcade sessions") {
                state.onCreateTemplate("15-Min Pickups")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "◈", "Couch Co-Op", Modifier.weight(1f), subtitle = "Multiplayer favorites") {
                state.onCreateTemplate("Couch Co-Op")
            }
            DeckTile(theme, "▶", "Now Playing", Modifier.weight(1f), subtitle = "Active playthroughs") {
                state.onCreateTemplate("Now Playing")
            }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckChip(theme, "✕ Close Collections", modifier = Modifier.fillMaxWidth()) { state.onClose() }
}

@Composable
private fun ColumnScope.DiscoverLowerDeck(theme: Theme, state: ThorDiscoverDeckState) {
    DeckHeader(theme, "DISCOVER DECK", state.selectedPlatformName ?: "Catalog Platforms") {
        DeckChip(theme, "✕ Close") { state.onClose() }
    }
    Copy("Filter by Hardware Era", theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.eras.forEach { era ->
            DeckChip(theme, era, selected = era == state.activeEra) { state.onSelectEra(era) }
        }
    }
    Spacer(Modifier.weight(1f))
    if (state.selectedPlatformName != null) {
        DeckChip(theme, "◀ All Catalog Platforms", accent = true, modifier = Modifier.fillMaxWidth()) {
            state.onAllPlatforms()
        }
    }
}

@Composable
private fun ColumnScope.AppsLowerDeck(theme: Theme, state: ThorAppsDeckState) {
    DeckHeader(theme, "APPS DECK", "${state.totalCount} Installed Apps") {
        DeckChip(theme, "↻ Refresh") { state.onRefresh() }
    }
    val catScroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(catScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.categories.forEach { cat ->
            DeckChip(theme, cat, selected = cat == state.activeCategory) { state.onSelectCategory(cat) }
        }
    }
    if (state.focusedAppName != null) {
        Row(Modifier.fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), RoundedCornerShape(12.dp))
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.7f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Copy("SELECTED APP", theme, MetricRole.CAPTION, ColorRole.FOCUS,
                    weight = 700, maxLines = 1, scale = 0.80f)
                Copy(state.focusedAppName, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1)
            }
            state.onOpenFocused?.let { open -> DeckChip(theme, "▶ Open", accent = true) { open() } }
            state.onInfoFocused?.let { info -> DeckChip(theme, "App Info") { info() } }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckTile(theme, "↓", "App Sources (Obtainium)", Modifier.fillMaxWidth(),
        subtitle = "Install or update emulators & apps") { state.onOpenSources() }
}

@Composable
private fun ModemLowerDeck(theme: Theme, state: ThorBbsDeckState) {
    val statusColor = if (state.online) ColorRole.TERMINAL_GREEN else ColorRole.MUTED
    DeckHeader(theme, "MODEM DECK", state.boardName) {
        val statusText = if (state.online) "● ONLINE" else "○ STANDBY"
        Copy(statusText, theme, MetricRole.CAPTION, statusColor, weight = 700, maxLines = 1)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val meta = buildString {
            append(state.number ?: "No number")
            append(" · ${state.friendsOn}/${state.limit} friends")
            if (state.missed > 0) append(" · ${state.missed} missed")
        }
        Box(Modifier.weight(1f).background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), RoundedCornerShape(10.dp))
            .border(1.dp, theme.ink(statusColor).copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)) {
            Copy(meta, theme, MetricRole.CAPTION, statusColor, weight = 600, maxLines = 1)
        }
        DeckChip(theme, if (state.online) "Turn Off" else "Turn On", accent = !state.online,
            selected = state.online) { state.onTogglePower() }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "⌂", "BBS Home", Modifier.weight(1f), subtitle = "Status & log",
                selected = state.activeSection == "HOME") { state.onOpenSection("HOME") }
            DeckTile(theme, "⌘", "Live Chat", Modifier.weight(1f), subtitle = "Talk with callers",
                selected = state.activeSection == "CHAT") { state.onOpenSection("CHAT") }
            DeckTile(theme, "▤", "Shared Files", Modifier.weight(1f), subtitle = "Send & receive",
                selected = state.activeSection == "FILES") { state.onOpenSection("FILES") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "☎", "Connect", Modifier.weight(1f), subtitle = "Dial another BBS",
                selected = state.activeSection == "CONNECT") { state.onOpenSection("CONNECT") }
            DeckTile(theme, "≡", "Boards", Modifier.weight(1f), subtitle = "Message boards",
                selected = state.activeSection == "BOARDS") { state.onOpenSection("BOARDS") }
            DeckTile(theme, "⚙", "Manage BBS", Modifier.weight(1f), subtitle = "Name & audio",
                selected = state.activeSection == "MANAGE") { state.onOpenSection("MANAGE") }
        }
    }
}

@Composable
private fun ColumnScope.ManualLowerDeck(theme: Theme, state: ThorManualDeckState) {
    val subtitle = if (state.showingResources) "Resource Categories" else "Chapter Navigator"
    DeckHeader(theme, "MANUAL DECK", subtitle) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val followLabel = when {
                !state.followLoaded -> "Follow…"
                state.followSettings -> "● Follow: On"
                else -> "○ Follow: Off"
            }
            DeckChip(theme, followLabel, selected = state.followLoaded && state.followSettings) {
                if (state.followLoaded) state.onToggleFollow()
            }
            DeckChip(theme, "✕ Close") { state.onClose() }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DeckChip(theme, "📖 Guide", selected = !state.showingResources, modifier = Modifier.weight(1f)) {
            state.onSelectBook(false)
        }
        DeckChip(theme, "🌐 Resources", selected = state.showingResources, modifier = Modifier.weight(1f)) {
            state.onSelectBook(true)
        }
        DeckChip(theme, if (state.settingsPaneOpen) "⇄ Hide Settings" else "⇄ Split Settings",
            selected = state.settingsPaneOpen, modifier = Modifier.weight(1f)) { state.onToggleSettingsPane() }
    }
    val linkedLabel = state.linkedSettingLabel
    val goLinked = state.onGoToLinkedSetting
    if (!state.showingResources && linkedLabel != null && goLinked != null) {
        DeckChip(theme, "⚙ Open $linkedLabel Settings →", accent = true,
            modifier = Modifier.fillMaxWidth()) { goLinked() }
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (state.showingResources) {
            val allSelected = state.activeResourceCategory == null
            DeckTile(theme, "◈", "All Help & Resource Categories",
                subtitle = "Browse every guide, device & emulator category",
                selected = allSelected, modifier = Modifier.fillMaxWidth()) {
                state.onSelectResourceCategory(null)
            }
            state.resourceCategories.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(theme, "◈", entry.label,
                            selected = state.activeResourceCategory == entry.id,
                            modifier = Modifier.weight(1f)) { state.onSelectResourceCategory(entry.id) }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            state.chapters.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        DeckTile(theme, "§", entry.label, selected = state.activeTopicId == entry.id,
                            modifier = Modifier.weight(1f)) { state.onJumpChapter(entry.id) }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SettingsLowerDeck(theme: Theme, state: ThorSettingsDeckState) {
    val telemetry = rememberDeviceTelemetry()
    DeckHeader(theme, "SETTINGS NAVIGATOR", "Categories") {
        if (state.activeSection.isNotEmpty()) {
            DeckChip(theme, "◀ All Tiles", accent = true) { state.onBackToSettings() }
        } else {
            state.onOpenUpdates?.let { open -> DeckChip(theme, "↑ Updates") { open() } }
        }
    }
    val groups = listOf(
        Triple(SettingsCategory882.LIBRARY.name, "▦", stringResource(SettingsCategory882.LIBRARY.label)),
        Triple(SettingsCategory882.DEVICE.name, "🎮", stringResource(SettingsCategory882.DEVICE.label)),
        Triple(SettingsCategory882.LOOK.name, "◈", stringResource(SettingsCategory882.LOOK.label)),
        Triple(SettingsCategory882.ONLINE.name, "☁", stringResource(SettingsCategory882.ONLINE.label)),
        Triple(SettingsCategory882.TOOLS.name, "⚙", stringResource(SettingsCategory882.TOOLS.label)),
        Triple(SettingsCategory882.SHARE.name, "↗", stringResource(SettingsCategory882.SHARE.label)),
        Triple(SettingsCategory882.MAINTENANCE.name, "▤", stringResource(SettingsCategory882.MAINTENANCE.label)),
    )
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        groups.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (key, icon, label) ->
                    val isSelected = state.selectedCategory == key && state.activeSection.isEmpty()
                    DeckTile(theme, icon, label, selected = isSelected, modifier = Modifier.weight(1f)) {
                        state.onSelectCategory(key)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    Row(Modifier.fillMaxWidth()
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), RoundedCornerShape(10.dp))
        .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), RoundedCornerShape(10.dp))
        .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Copy(telemetry, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.82f)
        Copy("v${BuildConfig.VERSION_NAME}", theme, MetricRole.CAPTION, ColorRole.ACCENT,
            weight = 700, maxLines = 1, scale = 0.82f)
    }
}

@Composable
private fun ColumnScope.BroadcastLowerDeck(theme: Theme, state: ThorBroadcastDeckState) {
    DeckHeader(theme, "BROADCAST STUDIO", if (state.recording) "Recording Live" else "Capture & Stream") {
        DeckChip(theme, "✕ Close") { state.onClose() }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.recording) {
            DeckTile(theme, "■", "Stop Capture", Modifier.weight(1f), subtitle = "Finish & save video",
                accent = true) { state.onStop() }
        } else {
            DeckTile(theme, "●", stringResource(R.string.capture_record), Modifier.weight(1f),
                subtitle = "Save gameplay video", accent = true) { state.onRecord() }
            DeckTile(theme, "◉", stringResource(R.string.capture_go_live_short), Modifier.weight(1f),
                subtitle = "Stream to destination") { state.onGoLive() }
        }
    }
    Spacer(Modifier.weight(1f))
    DeckTile(theme, "⚙", "Recording & Stream Settings", Modifier.fillMaxWidth(),
        subtitle = "Quality, microphone & stream keys") { state.onOpenRecordings() }
}

@Composable
private fun rememberDeviceTelemetry(): String {
    val context = LocalContext.current
    var text by remember { mutableStateOf(Build.MODEL ?: "Handheld") }
    LaunchedEffect(context) {
        text = withContext(Dispatchers.IO) {
            val freeGb = runCatching {
                val stat = StatFs(Environment.getDataDirectory().path)
                stat.availableBytes / (1024L * 1024L * 1024L)
            }.getOrNull()
            val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Device"
            val android = "Android ${Build.VERSION.RELEASE}"
            if (freeGb != null) "$model · $android · ${freeGb} GB free" else "$model · $android"
        }
    }
    return text
}
