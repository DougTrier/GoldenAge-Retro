/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The live, touchable Dual-Screen Lower Command Deck hosted on Display #4 when the lower screen is not
 * showing Game Details or the user's resting Cover Wall.
 * Leaves outer backdrop edges translucent so custom companion wallpapers shine through cleanly.
 */
@Composable
internal fun ThorDualDeckContent(theme: Theme, bus: ThorDeckBus) {
    // A new page snapshot can replace the dialog guard without changing which controls should be shown.
    // Only deduplicate the display decision. The slot still checks its live owner on every activation.
    val showLibrary by remember(bus) {
        derivedStateOf(structuralEqualityPolicy()) { bus.libraryActionsAvailable }
    }
    // The Hop turntable claims the entire lower touchscreen edge-to-edge (exact 586x506 ~ 1240x1080 match!).
    if (bus.activeModal == ThorDeckModal.HOP) {
        val hop = bus.hop
        if (hop != null) {
            com.goldenageretro.launcher.hop.HopLowerTurntableDeck(hop, bus)
            return
        }
    }
    // Generous horizontal breathing room preserves custom companion wallpaper visibility along edges (INV-640).
    val style = theme.element(ThemeElement.PANEL)
    val shape = elementShape(theme, style.round)
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        val deckBg = theme.ink(ColorRole.SURFACE).copy(alpha = (style.opacity ?: 0.44f).coerceAtMost(0.75f))
        val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.PANEL)
        val deckFrame = if (polished) {
            Modifier.goldDialogFrame(shape, deckBg, borderWidth = 1.8.dp)
        } else {
            val edge = style.border?.let { Color(it) } ?: theme.ink(ColorRole.FOCUS).copy(alpha = 0.30f)
            Modifier.background(deckBg, shape).border(1.dp, edge, shape)
        }
        Column(Modifier.fillMaxSize().clip(shape).then(deckFrame)
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val broadcast = bus.broadcast
            val typewriter = bus.typewriterController
            val modal = bus.activeModal
            when {
                modal == ThorDeckModal.TYPEWRITER && typewriter != null && typewriter.active && typewriter.hostedOnSecondary -> {
                    com.goldenageretro.launcher.typewriter.TypewriterKeyboardSurface(
                        controller = typewriter,
                        onSecondaryDisplay = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                modal == ThorDeckModal.BROADCAST && broadcast != null -> {
                    BroadcastLowerDeck(theme, broadcast, bus)
                }
                modal == ThorDeckModal.RANDOM && bus.random != null -> {
                    bus.random?.let { RandomLowerDeck(theme, it, bus) }
                }
                modal == ThorDeckModal.COLLECTIONS && bus.collections != null -> {
                    bus.collections?.let { CollectionsLowerDeck(theme, it, bus) }
                }
                modal == ThorDeckModal.DISCOVER && bus.discover != null -> {
                    bus.discover?.let { DiscoverLowerDeck(theme, it, bus) }
                }
                // Upper-only dialogs and dedicated decks still waiting for their owner hide page actions.
                modal != ThorDeckModal.NONE -> IdleBrandDeck(theme)
                bus.settingsActionsAvailable && bus.settings != null ->
                    bus.settings?.let { SettingsLowerDeck(theme, it, bus) }
                bus.activePage == Page.MANUAL && bus.manual != null ->
                    bus.manual?.let { ManualLowerDeck(theme, it, bus) }
                bus.activePage == Page.APPS && bus.apps != null -> bus.apps?.let { AppsLowerDeck(theme, it, bus) }
                bus.activePage == Page.BBS && bus.bbs != null -> bus.bbs?.let { ModemLowerDeck(theme, it, bus) }
                showLibrary -> LibraryLowerDeck(theme, bus)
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
internal fun DeckHeader(theme: Theme, badge: String, title: String, trailing: (@Composable () -> Unit)? = null) {
    val badgeShape = RoundedCornerShape((theme.metric(MetricRole.CORNER) * 0.65f).dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f), badgeShape)
            .border(1.dp, theme.ink(ColorRole.FOCUS).copy(alpha = 0.55f), badgeShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)) {
            Copy(badge, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, maxLines = 1, scale = 0.80f)
        }
        Box(Modifier.weight(1f).semantics { heading() }) {
            Copy(title, theme, MetricRole.BODY, ColorRole.TEXT, weight = 700, maxLines = 1, scale = 0.90f)
        }
        trailing?.invoke()
    }
}

@Composable
internal fun DeckChip(
    theme: Theme,
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    accent: Boolean = false,
    description: String? = null,
    owner: Pair<String, String>? = null,
    spriteKey: String? = null,
    spriteFillWidth: Boolean = false,
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val context = LocalContext.current
    val cue = if (spriteKey == "ui-play") HapticCue.LAUNCH_GAME else HapticCue.BUTTON_CLICK
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val fireClick = {
        HapticFeedbackEngine.emit(view, context, cue)
        onClick()
    }
    // A changed highlight cancels an in-flight gesture without rebuilding the visible chip.
    val activation = if (owner != null) {
        val deck = LocalCompanionEntry.current
        val press = rememberOwnedPress(owner, inFront = deck?.let { it::inFront }) { fireClick() }
        Modifier.ownedPress(press, Role.Button)
    } else Modifier.clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = fireClick)
    var focused by remember { mutableStateOf(false) }
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.BUTTON)
    val sprite = rememberPlatformButtonSprite(spriteKey, enabled = polished && useButtonArtwork(theme))
    if (sprite != null) {
        val pillShape = RoundedCornerShape(9.dp)
        val naturalAspect = (sprite.width.toFloat() / sprite.height.coerceAtLeast(1).toFloat()).coerceIn(1.6f, 6.8f)
        Box(
            modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
                .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
                .onFocusChanged { focused = it.isFocused }
                .then(activation)
                .semantics {
                    this.selected = selected
                    contentDescription = description ?: label
                },
            contentAlignment = Alignment.Center,
        ) {
            val spriteSize = if (spriteFillWidth) {
                Modifier.heightIn(max = 42.dp).aspectRatio(naturalAspect, matchHeightConstraintsFirst = true)
            } else {
                Modifier.widthIn(max = 128.dp).heightIn(max = 34.dp)
                    .aspectRatio(naturalAspect, matchHeightConstraintsFirst = true)
            }
            Box(
                spriteSize
                    .clip(pillShape)
                    .then(
                        if (focused || selected) {
                            Modifier.border(if (focused) 2.dp else 1.5.dp, theme.ink(ColorRole.FOCUS), pillShape)
                        } else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = sprite,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        return
    }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val surfaceModifier = if (polished) {
        Modifier.clip(shape).goldDeckButtonFrame(
            shape = shape,
            selectedOrFocused = focused || selected,
            accent = accent,
            focusColor = theme.ink(ColorRole.FOCUS),
            borderWidth = if (focused) 2.dp else 1.5.dp,
        )
    } else {
        val btnStyle = theme.element(ThemeElement.BUTTON)
        val customFill = btnStyle.fill?.let { Color(it) }
        val customEdge = btnStyle.border?.let { Color(it) }
        val bg = when {
            focused || selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.20f)
            else -> (customFill ?: theme.ink(ColorRole.INSET)).copy(alpha = btnStyle.opacity ?: 0.80f)
        }
        val edge = when {
            focused || selected -> theme.ink(ColorRole.FOCUS)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.75f)
            else -> customEdge ?: theme.ink(ColorRole.MUTED).copy(alpha = 0.30f)
        }
        Modifier.clip(shape).background(bg, shape).border(if (focused) 2.dp else 1.dp, edge, shape)
    }
    val ink = when {
        focused || selected -> ColorRole.FOCUS
        accent -> ColorRole.ACCENT
        else -> ColorRole.TEXT
    }
    Box(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
        .onFocusChanged { focused = it.isFocused }
        .then(surfaceModifier)
        .then(activation)
        .semantics {
            this.selected = selected
            if (description != null) contentDescription = description
        }
        .padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        if (description != null) {
            Box(Modifier.clearAndSetSemantics {}) {
                Copy(label, theme, MetricRole.CAPTION, ink, weight = if (focused || selected || accent || polished) 700 else 600,
                    maxLines = 1)
            }
        } else {
            Copy(label, theme, MetricRole.CAPTION, ink, weight = if (focused || selected || accent || polished) 700 else 600,
                maxLines = 1)
        }
    }
}

@Composable
internal fun DeckTile(
    theme: Theme,
    icon: String,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    accent: Boolean = false,
    spriteKey: String? = null,
    spritePreserveAspect: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val view = LocalView.current
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val fireClick = {
        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
        onClick()
    }
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.BUTTON)
    val sprite = rememberPlatformButtonSprite(spriteKey, enabled = polished && useButtonArtwork(theme))
    if (sprite != null) {
        val pillShape = RoundedCornerShape(10.dp)
        val a11y = listOfNotNull(title, subtitle?.takeIf { it.isNotBlank() }).joinToString(" — ")
        val naturalAspect = (sprite.width.toFloat() / sprite.height.coerceAtLeast(1).toFloat()).coerceIn(1.6f, 6.8f)
        Box(
            modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
                .height(50.dp)
                .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
                .onFocusChanged { focused = it.isFocused }
                .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = fireClick)
                .semantics {
                    this.selected = selected
                    contentDescription = a11y
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.heightIn(max = 50.dp)
                    .aspectRatio(naturalAspect, matchHeightConstraintsFirst = true)
                    .clip(pillShape)
                    .then(
                        if (focused || selected) {
                            Modifier.border(if (focused) 2.2.dp else 1.8.dp, theme.ink(ColorRole.FOCUS), pillShape)
                        } else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = sprite,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        return
    }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val tileSurface = if (polished) {
        Modifier.clip(shape).goldDeckButtonFrame(
            shape = shape,
            selectedOrFocused = focused || selected,
            accent = accent,
            focusColor = theme.ink(ColorRole.FOCUS),
            borderWidth = if (focused) 2.dp else 1.6.dp,
        )
    } else {
        val btnStyle = theme.element(ThemeElement.BUTTON)
        val customFill = btnStyle.fill?.let { Color(it) }
        val customEdge = btnStyle.border?.let { Color(it) }
        val bg = when {
            focused || selected -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.18f)
            else -> (customFill ?: theme.ink(ColorRole.INSET)).copy(alpha = btnStyle.opacity ?: 0.82f)
        }
        val edge = when {
            focused || selected -> theme.ink(ColorRole.FOCUS)
            accent -> theme.ink(ColorRole.ACCENT).copy(alpha = 0.8f)
            else -> customEdge ?: theme.ink(ColorRole.MUTED).copy(alpha = 0.28f)
        }
        Modifier.clip(shape).background(bg, shape).border(if (focused) 2.dp else 1.dp, edge, shape)
    }
    Row(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
        .onFocusChanged { focused = it.isFocused }
        .then(tileSurface)
        .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = fireClick)
        .semantics { this.selected = selected }
        .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val iconRole = if (focused || selected) ColorRole.FOCUS else ColorRole.ACCENT
        if (polished) {
            val badgeShape = RoundedCornerShape(7.dp)
            Box(
                Modifier.background(theme.ink(iconRole).copy(alpha = 0.16f), badgeShape)
                    .border(1.dp, theme.ink(iconRole).copy(alpha = 0.45f), badgeShape)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Copy(icon, theme, MetricRole.CAPTION, iconRole, weight = 700, maxLines = 1)
            }
        } else {
            Box(Modifier.clearAndSetSemantics {}) {
                Copy(icon, theme, MetricRole.BODY, iconRole, weight = 700, maxLines = 1)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Copy(title, theme, MetricRole.CAPTION, if (focused || selected) ColorRole.FOCUS else ColorRole.TEXT,
                weight = 700, maxLines = 1)
            if (!subtitle.isNullOrBlank()) {
                Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.82f)
            }
        }
    }
}

/** Values drawn by the command area. Its tap handlers always use the bus's current owner and callbacks. */
internal data class LibraryDeckControls(
    val viewName: String,
    val selectedView: DeckLibraryView,
    val libraryCount: Long?,
    val searchWords: String,
    @StringRes val searchStatus: Int?,
    val shownCount: Int,
    val totalCount: Long?,
    val favoritesCount: Long?,
    val androidCount: Long?,
    val nativePortsCount: Long?,
    val pcSteamCount: Long?,
    val lettersMode: Boolean,
    val platforms: List<ThorDeckPlatform>,
    val hasRandom: Boolean,
    val hasCollections: Boolean,
    val hasDiscover: Boolean,
    val hasAndroidGames: Boolean,
    val hasShortcuts: Boolean,
)

/** Keep the lower commands idle when the upper grid publishes only a new highlight. */
@Composable
internal fun rememberLibraryDeckControls(bus: ThorDeckBus): LibraryDeckControls? = remember(bus) {
    derivedStateOf<LibraryDeckControls?>(structuralEqualityPolicy()) {
        bus.library?.let { page ->
            LibraryDeckControls(
                page.viewName, page.selectedView, page.libraryCount, page.searchWords, page.searchStatus,
                if (page.searchWords.isNotBlank() && page.totalCount == null) page.shownCount else 0,
                page.totalCount, page.favoritesCount, page.androidCount, page.nativePortsCount, page.pcSteamCount,
                page.lettersMode, page.platforms,
                hasRandom = page.onOpenRandom != null, hasCollections = page.onOpenCollections != null,
                hasDiscover = page.onOpenDiscover != null, hasAndroidGames = page.onOpenAndroidGames != null,
                hasShortcuts = page.onOpenShortcuts != null,
            )
        }
    }
}.value

@Composable
private fun ColumnScope.LibraryLowerDeck(theme: Theme, bus: ThorDeckBus) {
    val state = rememberLibraryDeckControls(bus) ?: return IdleBrandDeck(theme)
    val numbers = rememberLibraryDeckNumbers()
    val searching = state.searchWords.isNotBlank()
    if (searching) {
        val count = state.totalCount ?: state.shownCount.toLong()
        val matches = state.searchStatus?.let { stringResource(it) } ?: pluralStringResource(
            R.plurals.deck_matches, count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), numbers.format(count),
        )
        DeckHeader(theme, stringResource(R.string.deck_search_badge), "\"${state.searchWords}\"") {
            Copy(matches, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                weight = 700, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckChip(theme, stringResource(R.string.deck_clear_search), accent = true,
                modifier = Modifier.weight(1f), spriteKey = "ui-clear", spriteFillWidth = true) {
                bus.librarySlot.act { it.onClearSearch() }
            }
            if (!state.selectedView.inline) DeckChip(theme,
                stringResource(if (state.lettersMode) R.string.deck_search_field else R.string.deck_jump_az),
                selected = state.lettersMode, modifier = Modifier.weight(1f),
                spriteKey = if (state.lettersMode) null else "jump-az", spriteFillWidth = true) {
                bus.librarySlot.act { it.onToggleLetters() }
            }
            DeckChip(theme, stringResource(R.string.browser_all_platforms), modifier = Modifier.weight(1f),
                spriteKey = "all", spriteFillWidth = true) {
                bus.librarySlot.act { it.onSelectAll() }
            }
        }
        if (state.platforms.isNotEmpty()) {
            Copy(stringResource(R.string.deck_filter_platform), theme, MetricRole.CAPTION, ColorRole.MUTED,
                weight = 600, maxLines = 1)
            PlatformChipStrip(theme, state.platforms, bus)
        }
        Spacer(Modifier.weight(1f))
        LibraryDeckHighlight(theme, bus)
        return
    }
    val totalLabel = state.totalCount?.let { libraryGameCountLabel(it, numbers) } ?: ""
    DeckHeader(theme, stringResource(R.string.deck_command_badge), state.viewName) {
        if (totalLabel.isNotEmpty()) {
            Copy(totalLabel, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
    }
    val polished = rememberPolishedButtons()
    val favLabel = state.favoritesCount?.let { stringResource(R.string.deck_saved_count, numbers.format(it)) }
        ?: stringResource(R.string.deck_pinned)
    val allLabel = state.libraryCount?.let { libraryGameCountLabel(it, numbers) }
        ?: stringResource(R.string.deck_full_library)
    Column(
        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (polished) {
            LibraryLowerDeckPolishedBody(theme, state, bus)
        } else {
            LibraryLowerDeckClassicBody(theme, state, numbers, allLabel, favLabel, bus)
        }
    }
    LibraryDeckHighlight(theme, bus)
}

@Composable
private fun LibraryLowerDeckPolishedBody(theme: Theme, state: LibraryDeckControls, bus: ThorDeckBus) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformRow(
            theme = theme,
            name = stringResource(R.string.browser_all_platforms),
            games = state.libraryCount,
            selected = state.selectedView == DeckLibraryView.ALL,
            modifier = Modifier.weight(1f),
            accentKey = "all",
        ) { bus.librarySlot.act { it.onSelectAll() } }
        PlatformRow(
            theme = theme,
            name = stringResource(R.string.browser_favorites_row),
            games = state.favoritesCount,
            selected = state.selectedView == DeckLibraryView.FAVORITES,
            modifier = Modifier.weight(1f),
            accentKey = "favorites",
        ) { bus.librarySlot.act { it.onSelectFavorites() } }
        if (!state.selectedView.inline) {
            PlatformRow(
                theme = theme,
                name = stringResource(if (state.lettersMode) R.string.deck_search_short else R.string.deck_jump_az_short),
                games = null,
                selected = state.lettersMode,
                modifier = Modifier.weight(1f),
                accentKey = "jump-az",
            ) { bus.librarySlot.act { it.onToggleLetters() } }
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.hasRandom) {
            PlatformRow(
                theme = theme,
                name = stringResource(R.string.reel_title),
                games = null,
                selected = false,
                modifier = Modifier.weight(1f),
                accentKey = "random",
            ) { bus.librarySlot.act { it.onOpenRandom?.invoke() } }
        }
        if (state.hasCollections) {
            PlatformRow(
                theme = theme,
                name = stringResource(R.string.collections_title),
                games = null,
                selected = false,
                modifier = Modifier.weight(1f),
                accentKey = "collections",
            ) { bus.librarySlot.act { it.onOpenCollections?.invoke() } }
        }
        if (state.hasDiscover) {
            PlatformRow(
                theme = theme,
                name = stringResource(R.string.discover_title),
                games = null,
                selected = false,
                modifier = Modifier.weight(1f),
                accentKey = "discover",
            ) { bus.librarySlot.act { it.onOpenDiscover?.invoke() } }
        }
    }
    if (state.platforms.isNotEmpty()) {
        Copy(stringResource(R.string.deck_quick_system_jump), theme, MetricRole.CAPTION, ColorRole.MUTED,
            weight = 600, maxLines = 1, scale = 0.88f)
        PlatformChipStrip(theme, state.platforms, bus)
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.hasAndroidGames) {
            PlatformRow(
                theme = theme,
                name = stringResource(R.string.android_games_title),
                games = state.androidCount ?: 0L,
                selected = state.selectedView == DeckLibraryView.ANDROID,
                modifier = Modifier.weight(1f),
                accentKey = "android",
            ) { bus.librarySlot.act { it.onOpenAndroidGames?.invoke() } }
        }
        PlatformRow(
            theme = theme,
            name = stringResource(R.string.native_ports_title),
            games = state.nativePortsCount,
            selected = state.selectedView == DeckLibraryView.NATIVE_PORTS,
            modifier = Modifier.weight(1f),
            accentKey = "native-ports",
        ) { bus.librarySlot.act { it.onOpenNativePorts() } }
        if (state.hasShortcuts) {
            PlatformRow(
                theme = theme,
                name = stringResource(R.string.shortcuts_title),
                games = state.pcSteamCount,
                selected = state.selectedView == DeckLibraryView.PC_STEAM,
                modifier = Modifier.weight(1f),
                accentKey = "pc-steam",
            ) { bus.librarySlot.act { it.onOpenShortcuts?.invoke() } }
        }
    }
}

@Composable
private fun LibraryLowerDeckClassicBody(
    theme: Theme,
    state: LibraryDeckControls,
    numbers: NumberFormat,
    allLabel: String,
    favLabel: String,
    bus: ThorDeckBus,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DeckTile(theme, "▦", stringResource(R.string.browser_all_platforms),
            Modifier.weight(1f), subtitle = allLabel,
            selected = state.selectedView == DeckLibraryView.ALL) { bus.librarySlot.act { it.onSelectAll() } }
        DeckTile(theme, "★", stringResource(R.string.browser_favorites_row),
            Modifier.weight(1f), subtitle = favLabel, selected = state.selectedView == DeckLibraryView.FAVORITES,
        ) { bus.librarySlot.act { it.onSelectFavorites() } }
        if (!state.selectedView.inline) DeckTile(theme, stringResource(R.string.deck_az_badge),
            stringResource(if (state.lettersMode) R.string.deck_search_short else R.string.deck_jump_az_short),
            Modifier.weight(1f), subtitle = stringResource(R.string.deck_quick_seek),
            selected = state.lettersMode) { bus.librarySlot.act { it.onToggleLetters() } }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.hasRandom) {
            DeckTile(theme, "◎", stringResource(R.string.reel_title),
                Modifier.weight(1f), subtitle = stringResource(R.string.deck_slot_sub)) {
                bus.librarySlot.act { it.onOpenRandom?.invoke() }
            }
        }
        if (state.hasCollections) {
            DeckTile(theme, "▤", stringResource(R.string.collections_title),
                Modifier.weight(1f), subtitle = stringResource(R.string.deck_collections_sub)) {
                bus.librarySlot.act { it.onOpenCollections?.invoke() }
            }
        }
        if (state.hasDiscover) {
            DeckTile(theme, "✦", stringResource(R.string.discover_title),
                Modifier.weight(1f), subtitle = stringResource(R.string.deck_discover_sub)) {
                bus.librarySlot.act { it.onOpenDiscover?.invoke() }
            }
        }
    }
    if (state.platforms.isNotEmpty()) {
        Copy(stringResource(R.string.deck_quick_system_jump), theme, MetricRole.CAPTION, ColorRole.MUTED,
            weight = 600, maxLines = 1, scale = 0.88f)
        PlatformChipStrip(theme, state.platforms, bus, numbers = numbers)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.hasAndroidGames) {
            DeckChip(theme, stringResource(R.string.android_games_title), modifier = Modifier.weight(1f),
                selected = state.selectedView == DeckLibraryView.ANDROID) {
                bus.librarySlot.act { it.onOpenAndroidGames?.invoke() }
            }
        }
        DeckChip(theme, stringResource(R.string.native_ports_title), modifier = Modifier.weight(1f),
            selected = state.selectedView == DeckLibraryView.NATIVE_PORTS) {
            bus.librarySlot.act { it.onOpenNativePorts() }
        }
        if (state.hasShortcuts) {
            DeckChip(theme, stringResource(R.string.shortcuts_title), modifier = Modifier.weight(1f),
                selected = state.selectedView == DeckLibraryView.PC_STEAM) {
                bus.librarySlot.act { it.onOpenShortcuts?.invoke() }
            }
        }
    }
}

@Composable
private fun LibraryDeckHighlight(theme: Theme, bus: ThorDeckBus) {
    bus.library?.highlight?.let { HighlightBar(theme, it, bus) }
}

@Composable
private fun rememberLibraryDeckNumbers(): NumberFormat {
    val locales = LocalConfiguration.current.locales
    val locale = if (locales.isEmpty) LocalLocale.current.platformLocale else locales[0]
    return remember(locale) { NumberFormat.getIntegerInstance(locale) }
}

@Composable
internal fun libraryGameCountLabel(
    count: Long, numbers: NumberFormat = rememberLibraryDeckNumbers(),
) = pluralStringResource(
    R.plurals.browser_platform_games, count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), numbers.format(count),
)

@Composable
private fun PlatformChipStrip(
    theme: Theme,
    platforms: List<ThorDeckPlatform>,
    bus: ThorDeckBus,
    numbers: NumberFormat = rememberLibraryDeckNumbers(),
) {
    val polished = rememberPolishedButtons()
    androidx.compose.foundation.lazy.LazyRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(count = platforms.size, key = { idx -> "${idx}_${platforms[idx].id}" }) { index ->
            val p = platforms[index]
            val id = p.id
            if (polished) {
                PlatformRow(
                    theme = theme,
                    name = p.name,
                    games = p.count,
                    selected = p.selected,
                    modifier = Modifier.width(156.dp),
                    accentKey = id,
                ) { bus.selectDisplayedPlatform(index, id) }
            } else {
                val label = remember(p.name, p.count, numbers) {
                    p.count?.let { "${p.name} (${numbers.format(it)})" } ?: p.name
                }
                DeckChip(theme, label, selected = p.selected) { bus.selectDisplayedPlatform(index, id) }
            }
        }
    }
}

@Composable
private fun HighlightBar(theme: Theme, highlight: ThorDeckHighlight, bus: ThorDeckBus) {
    val deck = LocalCompanionEntry.current
    val panelStyle = theme.element(ThemeElement.PANEL)
    val shape = elementShape(theme, panelStyle.round)
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(ThemeElement.PANEL)
    val barFrame = if (polished) {
        Modifier.goldDialogFrame(shape, theme.ink(ColorRole.INSET).copy(alpha = 0.88f), borderWidth = 1.6.dp)
    } else {
        val edge = panelStyle.border?.let { Color(it) } ?: theme.ink(ColorRole.ACCENT).copy(alpha = 0.65f)
        Modifier.background(theme.ink(ColorRole.INSET).copy(alpha = 0.88f), shape)
            .border(1.dp, edge, shape)
    }
    // Keep the changing title and actions in their own display list, separate from the static command shelf.
    Row(Modifier.fillMaxWidth().graphicsLayer()
        .then(barFrame)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Copy(highlight.title, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700, maxLines = 1)
            val meta = listOfNotNull(highlight.system, highlight.subtitle).joinToString(" · ")
            Copy(meta, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = 0.85f)
        }
        // Cancel a held press on a renamed game or a different game sharing its display title.
        if (!highlight.selecting) {
            val owner = highlight.gameKey to highlight.title
            DeckChip(theme, stringResource(R.string.deck_details), owner = owner, spriteKey = "ui-details") {
                bus.actOnHighlight(highlight) {
                    deck?.returnActivity()?.prepareDetailsTap(deck)
                    it.onOpen()
                }
            }
            DeckChip(theme, stringResource(R.string.deck_play_short), accent = true, owner = owner, spriteKey = "ui-play") {
                bus.actOnHighlight(highlight) { it.onPlay() }
            }
        }
    }
}

@Composable
private fun ColumnScope.RandomLowerDeck(theme: Theme, state: ThorRandomDeckState, bus: ThorDeckBus) {
    val numbers = rememberLibraryDeckNumbers()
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
                            accent = true, spriteKey = "ui-play", spriteFillWidth = true) {
                            bus.randomSlot.act { it.onPlayWinner?.invoke() }
                        }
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
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeckTile(theme, "◎",
            stringResource(if (state.spinning) R.string.deck_random_spinning else R.string.deck_random_spin),
            Modifier.weight(1.35f), subtitle = stringResource(R.string.deck_random_spin_sub),
            accent = !state.spinning, spriteKey = if (state.spinning) null else "ui-spin-reels",
            spritePreserveAspect = true) {
            if (!state.spinning) bus.randomSlot.act { it.onSpin() }
        }
        DeckTile(theme, "✕", stringResource(R.string.deck_exit), Modifier.weight(1f),
            subtitle = stringResource(R.string.deck_random_exit_sub), spriteKey = "ui-exit",
            spritePreserveAspect = true) {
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
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "★", classics, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_classics_sub),
                spriteKey = "deck-col-classics") {
                bus.collectionsSlot.act { it.onCreateTemplate(classics) }
            }
            DeckTile(theme, "✦", pickups, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_pickups_sub),
                spriteKey = "deck-col-pickups") {
                bus.collectionsSlot.act { it.onCreateTemplate(pickups) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeckTile(theme, "◈", coop, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_coop_sub),
                spriteKey = "deck-col-coop") {
                bus.collectionsSlot.act { it.onCreateTemplate(coop) }
            }
            DeckTile(theme, "▶", playing, Modifier.weight(1f),
                subtitle = stringResource(R.string.collection_tpl_playing_sub),
                spriteKey = "deck-col-playing") {
                bus.collectionsSlot.act { it.onCreateTemplate(playing) }
            }
        }
    }
    DeckChip(theme, stringResource(R.string.deck_collections_close), modifier = Modifier.fillMaxWidth(),
        spriteKey = "ui-close") {
        bus.collectionsSlot.act { it.onClose() }
    }
}

@Composable
private fun ColumnScope.DiscoverLowerDeck(theme: Theme, state: ThorDiscoverDeckState, bus: ThorDeckBus) {
    val tmPanel = state.timeMachinePanel
    if (tmPanel != null) {
        tmPanel(Modifier.fillMaxSize())
        return
    }
    DeckHeader(theme, stringResource(R.string.deck_discover_badge),
        state.selectedPlatformName ?: stringResource(R.string.deck_discover_default)) {
        DeckChip(theme, stringResource(R.string.deck_close), spriteKey = "ui-close") {
            bus.discoverSlot.act { it.onClose() }
        }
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
        DeckChip(theme, stringResource(R.string.deck_discover_all), accent = true, modifier = Modifier.fillMaxWidth(),
            spriteKey = "all") {
            bus.discoverSlot.act { it.onAllPlatforms() }
        }
    }
}
