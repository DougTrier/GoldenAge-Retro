/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.update.UpdateFeed
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import java.text.NumberFormat

/** Semantic status emphasis for a Settings tile, independent of locale text. */
private enum class TileStatusTone { ACTIVE, MUTED, ACCENT }

/**
 * One Settings tile: what it is, what it is for, and its current state when it has one. [artwork]: this is the game
 * art and details tile and Look up details asked for it, so a controller starts here (baseline 118). [key]: the
 * section it opens, which local navigation names to highlight it (baseline 248).
 */
private class Tile(val title: String, val line: String, val state: String?, val artwork: Boolean = false,
    val key: SettingsTileKey, val tone: TileStatusTone = TileStatusTone.ACCENT, val open: () -> Unit)

/**
 * Settings tiles grouped into bounded categories (baseline 882): each shows its current state and opens its
 * section as before. The column count follows available width at the current text scale; enlarged text can use one
 * column instead of wrapping a focused tile beyond the visible pane. Each row fills its share of the page, and the page
 * scrolls only when large text cannot fit (INV-44).
 */
@Composable
internal fun SettingsTiles(theme: Theme, openHomeSettings: () -> Boolean, review: NeedsReviewService?,
    // Wiring-test hook only: the real Needs review read by default.
    // Counts only: the same shared read Needs review opens with, without the Ignored list's folder walk (INV-793).
    load: (suspend () -> NeedsReviewService.Load)? = review?.let { service -> { service.load(groupIgnored = false) } },
    // From Look up details (baseline 118): the game art and details tile is a controller's starting point instead of
    // the first. It is only shown there to be opened deliberately; nothing is checked or fetched.
    artworkFirst: Boolean = false,
    // From local navigation (baseline 248): the tile whose section key is named is highlighted and is a controller's
    // starting point. Nothing opens; the user presses it. The shell names only the ScreenScraper tile (Artwork), whose
    // page checks the account as it opens; other settings open their own sections (baseline 248 C1).
    highlight: String? = null,
    // False on a navigation-only landing (baseline 248): the ScreenScraper tile then reads no account state at all and
    // shows none, so finding a setting never looks into protected credentials.
    accountLookup: Boolean = true,
    // Back returns to the screen it came from (Doug, 2026-10-28; INV-639): the tile last opened, kept by the shell while
    // its section is open, is a controller's starting point again, shown in its own group; [group] is the group last
    // chosen, kept by the shell across tabs.
    returnTile: String? = null,
    onOpened: (String) -> Unit = {},
    group: String? = null,
    groupNonce: Int = 0,
    onGroup: (String) -> Unit = {},
    onSection: (String) -> Unit) {
    val context = LocalContext.current
    var homeUnavailable by rememberSaveable { mutableStateOf(false) }
    // The counts are what Needs review and Ignored files list (INV-168). Reading them walks the whole library, seconds on a
    // large one, so until they arrive the tiles say so, and a failed read says that too (INV-174).
    var read by remember { mutableStateOf<NeedsReviewService.Load?>(null) }
    LaunchedEffect(load) { read = load?.invoke() }
    // Each kept account says whether it is signed in (INV-803), read one after another: the accounts share one protected
    // store, and reads started together had one of them fail on the Thor ("Sign-in could not be read").
    val accounts = if (accountLookup) accountTileStatuses(context.applicationContext) else null
    val scraperStatus = accounts?.scraper
    val raStatus = accounts?.retroAchievements
    val steamStatus = accounts?.steam
    val numbers = remember { NumberFormat.getIntegerInstance() }
    @Composable
    fun count(of: (NeedsReviewService.Snapshot) -> Int): String = when (val state = read) {
        null -> stringResource(R.string.tile_counting)
        is NeedsReviewService.Load.Ready -> of(state.snapshot).let { pluralStringResource(R.plurals.tile_files, it, numbers.format(it)) }
        NeedsReviewService.Load.NoLibrary -> stringResource(R.string.library_head_empty)
        NeedsReviewService.Load.Unavailable -> stringResource(R.string.tile_count_failed)
    }
    fun accountTone(statusRes: Int?): TileStatusTone = when (statusRes) {
        R.string.scraper_tile_on -> TileStatusTone.ACTIVE
        R.string.scraper_tile_off -> TileStatusTone.MUTED
        else -> TileStatusTone.ACCENT
    }
    fun countTone(of: (NeedsReviewService.Snapshot) -> Int): TileStatusTone = when (val state = read) {
        is NeedsReviewService.Load.Ready -> if (of(state.snapshot) == 0) TileStatusTone.MUTED else TileStatusTone.ACCENT
        NeedsReviewService.Load.NoLibrary -> TileStatusTone.MUTED
        else -> TileStatusTone.ACCENT
    }
    val screens = remember { UsableSurfaces.usable(AndroidCapabilityObserver(context).observe()).size }
    val microphone = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val voiceOn = VoiceSwitch.on(context)
    val built = buildList {
        // Game folders: the folder and scan page, moved here from the header when the browser became the Library (baseline 55).
        add(Tile(stringResource(R.string.folders_tile), stringResource(R.string.folders_tile_line), null,
            key = SettingsTileKey.FOLDERS) { onSection("folders") })
        add(Tile(stringResource(R.string.arrange_title), stringResource(R.string.tile_arrange_line),
            if (screens >= 2) stringResource(R.string.tile_two_screens) else stringResource(R.string.tile_one_screen),
            key = SettingsTileKey.ARRANGE,
            tone = if (screens >= 2) TileStatusTone.ACTIVE else TileStatusTone.ACCENT) { onSection("arrange") })
        val voiceState = if (!voiceOn) R.string.voice_switch_off
            else if (microphone) R.string.tile_microphone_allowed else R.string.voice_mic_off
        add(Tile(stringResource(R.string.voice_title), stringResource(R.string.tile_voice_line),
            stringResource(voiceState), key = SettingsTileKey.VOICE,
            tone = if (voiceOn && microphone) TileStatusTone.ACTIVE else TileStatusTone.MUTED) { onSection("voice") })
        if (load != null) {
            add(Tile(stringResource(R.string.review_title), stringResource(R.string.tile_review_line),
                count { it.unresolvedCount + it.disputedCount + it.mismatchCount }, key = SettingsTileKey.REVIEW,
                tone = countTone { it.unresolvedCount + it.disputedCount + it.mismatchCount }) { onSection("review") })
            add(Tile(stringResource(R.string.ignored_open), stringResource(R.string.tile_ignored_line),
                count { it.ignoredCount }, key = SettingsTileKey.IGNORED,
                tone = countTone { it.ignoredCount }) { onSection("ignored") })
        }
        add(Tile(stringResource(R.string.tile_home), stringResource(R.string.tile_home_line),
            stringResource(if (homeUnavailable) R.string.home_unavailable else R.string.tile_home_state),
            key = SettingsTileKey.HOME,
            tone = if (homeUnavailable) TileStatusTone.MUTED else TileStatusTone.ACCENT) {
            homeUnavailable = !openHomeSettings()
        })
        // ScreenScraper (IMP-09.06): optional; its state is only whether a login is kept, read without any request, and
        // not at all on a navigation-only landing.
        add(Tile(stringResource(R.string.scraper_title), stringResource(R.string.scraper_tile_line),
            scraperStatus?.let { stringResource(it) }, artwork = artworkFirst, key = SettingsTileKey.SCRAPER,
            tone = accountTone(scraperStatus)) { onSection("scraper") })
        add(Tile(stringResource(R.string.cover_style_tile_title_283), stringResource(R.string.cover_style_tile_line_283),
            null, key = SettingsTileKey.COVER_STYLE) { onSection("cover-style") })
        // Updates (IMP-17.04, baseline 495): only in a build made with a release source. The tile shows the installed
        // version; the tile opens the explicit updater. Header availability checks are separate (owner
        // direction, December 1).
        if (com.goldenageretro.launcher.update.UpdateFeed.available) {
            add(Tile(stringResource(R.string.update495_tile), stringResource(R.string.update495_tile_line),
                stringResource(R.string.update495_tile_state, BuildConfig.VERSION_NAME), key = SettingsTileKey.UPDATES) { onSection("updates") })
        }
        // Play history and My most played (baseline 497): local playtime only, read when its page opens.
        add(Tile(stringResource(R.string.history497_tile_title), stringResource(R.string.history497_tile_line),
            null, key = SettingsTileKey.HISTORY) { onSection("history") })
        // Graphics (IMP-04; decision 17e): the GPU, each emulator's own driver setting, results and package checks.
        add(Tile(stringResource(R.string.graphics550_tile), stringResource(R.string.graphics550_tile_line),
            null, key = SettingsTileKey.GRAPHICS) { onSection("graphics") })
        // Appearance (IMP-08.02 to IMP-08.05): the person's look over the bundled theme.
        add(Tile(stringResource(R.string.look_title), stringResource(R.string.look_tile_line),
            null, key = SettingsTileKey.APPEARANCE) { onSection("appearance") })
        // Panels (IMP-26.07): what the Library shows above its platforms; all off until turned on.
        add(Tile(stringResource(R.string.panels_title), stringResource(R.string.panels_tile_line),
            null, key = SettingsTileKey.PANELS) { onSection("panels") })
        // RetroAchievements (IMP-26.06) and PC and Steam (IMP-26.05): optional, with the person's own keys.
        add(Tile(stringResource(R.string.ra_title), stringResource(R.string.ra_tile_line),
            raStatus?.let { stringResource(it) }, key = SettingsTileKey.RETRO_ACHIEVEMENTS,
            tone = accountTone(raStatus)) { onSection("retroachievements") })
        add(Tile(stringResource(R.string.steam_title), stringResource(R.string.steam_tile_line),
            steamStatus?.let { stringResource(it) }, key = SettingsTileKey.STEAM,
            tone = accountTone(steamStatus)) { onSection("steam") })
        // Share Goldenage (IMP-32.17, baseline 1062): Goldenage itself, to another Android device, no internet needed.
        add(Tile(stringResource(R.string.share1062_title), stringResource(R.string.share1062_tile_line),
            null, key = SettingsTileKey.SHARE) { onSection("share") })
        // BIOS files (baseline 1051): which BIOS files the device has for the Library's systems, and RetroArch's folder.
        add(Tile(stringResource(R.string.bios1051_title), stringResource(R.string.bios1051_tile_line),
            null, key = SettingsTileKey.BIOS) { onSection("bios") })
        // Storage (IMP-14.01): what Goldenage's own data uses, and the safe ways to reclaim it.
        add(Tile(stringResource(R.string.storage_title), stringResource(R.string.storage_tile_line),
            null, key = SettingsTileKey.STORAGE) { onSection("storage") })
        // Custom art source (IMP-09.04): advanced; opening it sends nothing.
        add(Tile(stringResource(R.string.custom_title), stringResource(R.string.custom_tile_line),
            null, key = SettingsTileKey.CUSTOM_SOURCE) { onSection("custom-source") })
        // File Transfer (IMP-16): opening it opens nothing; receiving starts only on Start receiving.
        add(Tile(stringResource(R.string.transfer_title), stringResource(R.string.transfer_tile_line),
            null, key = SettingsTileKey.TRANSFER) { onSection("transfer") })
        // Recordings (IMP-24): opening it records nothing; Android asks before each recording.
        add(Tile(stringResource(R.string.capture_title), stringResource(R.string.capture_tile_line),
            null, key = SettingsTileKey.RECORDINGS) { onSection("recordings") })
        // Backup (IMP-11.01 to IMP-11.04): opening it reads nothing; each action is the person's press.
        add(Tile(stringResource(R.string.backup_title), stringResource(R.string.backup_tile_line),
            null, key = SettingsTileKey.BACKUP) { onSection("backup") })
        add(Tile(stringResource(R.string.advanced), stringResource(R.string.tile_advanced_line), null, key = SettingsTileKey.ADVANCED) { onSection("advanced") })
    }
    // Opening a tile is remembered first, so Back from its section comes back to it (INV-639).
    val tiles = built.map { tile ->
        Tile(tile.title, tile.line, tile.state, tile.artwork, tile.key, tile.tone) {
            onOpened(tile.key.key); tile.open()
        }
    }
    // A controller starts on the tile local navigation highlighted, the game art and details tile when Look up details
    // asked for it, the tile last opened when coming back from it, or the first tile.
    val returned = tiles.firstOrNull { highlight == null && !artworkFirst && returnTile != null && it.key.key == returnTile }
    val start = tiles.firstOrNull { highlight != null && it.key.key == highlight } ?: returned
        ?: tiles[tiles.indexOfFirst { it.artwork }.coerceAtLeast(0)]
    val gap = theme.metric(MetricRole.GAP).dp
    val categories = SettingsCategory882.entries.filter { category -> tiles.any { it.key.category882() == category } }
    val category = rememberSaveable(highlight, artworkFirst, returnTile) {
        mutableStateOf(if (highlight == null && !artworkFirst && returned == null && group != null) group else start.key.category882().name)
    }
    var appliedGroup by remember(highlight, artworkFirst, returnTile) { mutableStateOf(group) }
    var appliedNonce by remember(highlight, artworkFirst, returnTile) { mutableIntStateOf(groupNonce) }
    LaunchedEffect(group, groupNonce) {
        if (group != appliedGroup || groupNonce != appliedNonce) {
            appliedGroup = group
            appliedNonce = groupNonce
            if (group != null && category.value != group && categories.any { it.name == group }) {
                category.value = group
            }
        }
    }
    val selected = categories.firstOrNull { it.name == category.value } ?: start.key.category882()
    val visible = tiles.filter { it.key.category882() == selected }
    val first = visible.firstOrNull { it.key == start.key } ?: visible.first()
    val options = categories.map { LookOption872(it.name, stringResource(it.label)) }
    // A group with one page opens that page at once: its lone card filled the screen with a title and read as blank
    // (Doug, on the Thor, 2026-11-03: "the card is blank ... No one will know to tap a blank card"; INV-771).
    // The handler stays the same object across redraws: the group menu treats a new one as a new menu and closes, and
    // the tiles are rebuilt on every redraw (seen on the Thor, whose counting tiles redraw often). It reads them live.
    val liveTiles by rememberUpdatedState(tiles)
    val choose = remember(category) {
        { value: String ->
            category.value = value; onGroup(value)
            liveTiles.filter { it.key.category882().name == value }.singleOrNull()?.open?.invoke()
            Unit
        }
    }
    var selectorHeight by remember { mutableIntStateOf(0) }
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    val emulatorsFocus = remember { FocusRequester() }
    LaunchedEffect(returnTile) {
        if (returnTile == "emulators") runCatching { emulatorsFocus.requestFocus() }
    }
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN || aboutOpen) return@onPreviewKeyEvent false
        val idx = categories.indexOf(selected)
        if (idx < 0 || categories.size < 2) return@onPreviewKeyEvent false
        when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> {
                val prev = categories[(idx - 1 + categories.size) % categories.size]
                category.value = prev.name; onGroup(prev.name); true
            }
            KeyEvent.KEYCODE_BUTTON_R1 -> {
                val next = categories[(idx + 1) % categories.size]
                category.value = next.name; onGroup(next.name); true
            }
            else -> false
        }
    }) {
        val boxMaxHeight = maxHeight
        val textWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val shortNarrow = maxWidth < NARROW && maxHeight < 480.dp
        val columns = (if (shortNarrow) 1 else if (textWidth >= FOUR_ACROSS) 4 else if (textWidth >= 600.dp) 3
            else if (textWidth >= TWO_ACROSS) 2 else 1).coerceAtMost(visible.size)
        val heights = remember(columns, maxWidth, theme, LocalDensity.current.fontScale, selected) {
            mutableStateMapOf<SettingsTileKey, Int>()
        }
        val report = LocalPageFloor.current
        val ordinaryFloor = theme.metric(MetricRole.ACTION).dp
        DisposableEffect(report, ordinaryFloor) {
            onDispose { report(ordinaryFloor) }
        }
        val measured = with(LocalDensity.current) { (visible.maxOfOrNull { heights[it.key] ?: 0 } ?: 0).toDp() }
        val selector = with(LocalDensity.current) { selectorHeight.toDp() }
        // One indivisible card or category control needs the viewport; the other content can scroll away.
        SideEffect { report(maxOf(ordinaryFloor, measured, selector)) }
        val showHint = boxMaxHeight >= 250.dp && maxWidth >= NARROW && LocalDensity.current.fontScale <= 1.25f
        val hintReserve = if (showHint) 36.dp else 0.dp
        val rows = (visible.size + columns - 1) / columns
        val least = ((boxMaxHeight - selector - hintReserve - gap * rows) / rows).coerceAtLeast(0.dp)
        val tilesScroll: @Composable (Modifier) -> Unit = { scrollModifier ->
            Column(
                scrollModifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                // About, then Update, then the group list (baseline 1235); wraps rather than clipping (INV-44).
                FlowRow(
                    Modifier.fillMaxWidth().onSizeChanged { selectorHeight = it.height },
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Action(stringResource(R.string.about1235_button), theme, compact = true) { aboutOpen = true }
                    // Update opens the manual updater; enabled header notices can check availability separately.
                    if (UpdateFeed.available) {
                        Action(stringResource(R.string.about1235_update), theme, compact = true) {
                            onOpened(SettingsTileKey.UPDATES.key); onSection("updates")
                        }
                    }
                    // The list says what it is, not the group already chosen, and fits whole in two columns where it
                    // can (baseline 1137; Doug, 2026-11-04: no scrolling where there is room).
                    LookDropdown872(
                        theme, stringResource(selected.label), options, selected.name, category,
                        title = stringResource(R.string.settings), wide = true, onPick = choose,
                    )
                    Action(
                        stringResource(R.string.emulators_tile), theme,
                        Modifier.focusRequester(emulatorsFocus), compact = true,
                    ) {
                        onOpened("emulators"); onSection("emulators")
                    }
                }
                if (aboutOpen) AboutCard1235(theme, onClose = { aboutOpen = false })
                visible.chunked(columns).forEach { row ->
                    val rowMod = Modifier.fillMaxWidth()
                        .then(if (columns > 1) Modifier.height(IntrinsicSize.Min) else Modifier)
                        .heightIn(min = least)
                    Row(rowMod, horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach {
                            val tileMod = Modifier.weight(1f)
                                .then(if (columns > 1) Modifier.fillMaxHeight() else Modifier)
                                .onSizeChanged { size ->
                                    if (heights[it.key] != size.height) heights[it.key] = size.height
                                }
                            SettingsTile(
                                theme, it, tileMod,
                                first = it === first && returnTile != "emulators",
                                highlighted = highlight != null && it.key.key == highlight,
                            )
                        }
                        repeat(columns - row.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        // Pin GamepadHintBar cleanly at the bottom on landscape handheld screens while preserving
        // the unboxed single-page scroller on compact or large-text viewports (INV-44).
        if (showHint) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                tilesScroll(Modifier.weight(1f))
                GamepadHintBar(theme, stringResource(R.string.hint_settings_bar))
            }
        } else {
            tilesScroll(Modifier)
        }
    }
}

/** The Settings tiles' account lines: Signed in, Not signed in, or that the sign-in could not be read (INV-803). */
private data class AccountTileStatuses(val scraper: Int, val retroAchievements: Int, val steam: Int)

@Composable
private fun accountTileStatuses(context: android.content.Context): AccountTileStatuses {
    val counting = R.string.tile_counting
    var statuses by remember { mutableStateOf(AccountTileStatuses(counting, counting, counting)) }
    val arrived by com.goldenageretro.launcher.transfer.AccountArrivals.revision.collectAsState()
    LaunchedEffect(context, arrived) {
        val scraper = when (val state = com.goldenageretro.launcher.scrape.ScraperLogin(context).observe()) {
            is com.goldenageretro.security.CredentialResult.Success -> when {
                state.value.problem != null -> R.string.scraper_credentials_unavailable
                state.value.signedIn -> R.string.scraper_tile_on
                else -> R.string.scraper_tile_off
            }
            else -> R.string.scraper_credentials_unavailable
        }
        statuses = statuses.copy(scraper = scraper)
        suspend fun key(login: com.goldenageretro.launcher.keys.UserKeyLogin): Int = when (val state = login.observe()) {
            is com.goldenageretro.security.CredentialResult.Success -> when {
                state.value.problem != null -> R.string.keys1126_tile_unreadable
                state.value.signedIn -> R.string.scraper_tile_on
                else -> R.string.scraper_tile_off
            }
            else -> R.string.keys1126_tile_unreadable
        }
        statuses = statuses.copy(retroAchievements = key(com.goldenageretro.launcher.keys.UserKeyLogin.retroAchievements(context)))
        statuses = statuses.copy(steam = key(com.goldenageretro.launcher.keys.UserKeyLogin.steam(context)))
    }
    return statuses
}

@Composable
private fun SettingsTile(theme: Theme, tile: Tile, modifier: Modifier, first: Boolean, highlighted: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    val panelStyle = theme.element(ThemeElement.PANEL)
    val shape = elementShape(theme, panelStyle.round)
    val iconShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    // The tile local navigation found keeps the theme's accent outline until focus takes its place (baseline 248).
    val edge by rememberAnimatedColor(
        when {
            focused -> theme.ink(ColorRole.FOCUS)
            highlighted -> theme.ink(ColorRole.ACCENT)
            else -> theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
        },
    )
    val surface by rememberAnimatedColor(
        if (focused) theme.glass().copy(alpha = (theme.glass().alpha + 0.08f).coerceAtMost(1f)) else theme.glass(),
    )
    val iconScale by rememberFocusScale(focused, MotionTokens.COVER_GRID_FOCUS_SCALE)
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val tilePadding = if (largeText) theme.tight() else theme.metric(MetricRole.GAP).dp
    Column(
        modifier
            .background(surface, shape)
            .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
            // The first tile is the Settings page's starting point for a controller (concept R001).
            .then(if (first) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = tile.open)
            .padding(tilePadding),
        // The state sits at the tile's foot, level across the row; a tile without one simply flows from the top.
        verticalArrangement = if (tile.state != null) LastAtBottom(theme.tight()) else Arrangement.spacedBy(theme.tight()),
    ) {
        // Concept R001's tile type: title 20, line 15, state 16 at the default theme, scaled from theme roles.
        val titleScale = if (tile.title.length >= 16 && !tile.title.contains(' ')) 1f else TILE_TITLE
        if (!largeText) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val iconEdge by rememberAnimatedColor(
                    theme.ink(if (focused) ColorRole.FOCUS else ColorRole.ACCENT).copy(alpha = 0.55f),
                )
                Box(
                    Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }
                        .defaultMinSize(minWidth = 24.dp, minHeight = 22.dp)
                        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.85f), iconShape)
                        .border(1.dp, iconEdge, iconShape)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Copy(settingsTileIcon(tile.key), theme, MetricRole.CAPTION,
                        if (focused) ColorRole.FOCUS else ColorRole.ACCENT, weight = 700, maxLines = 1)
                }
                Box(Modifier.weight(1f)) {
                    Copy(tile.title, theme, weight = 700, scale = titleScale)
                }
            }
        } else {
            Copy(tile.title, theme, weight = 700, scale = titleScale)
        }
        Copy(tile.line, theme, MetricRole.CAPTION, ColorRole.MUTED)
        tile.state?.let { stateText ->
            val stateColor = when (tile.tone) {
                TileStatusTone.ACTIVE -> ColorRole.FOCUS
                TileStatusTone.MUTED -> ColorRole.MUTED
                TileStatusTone.ACCENT -> ColorRole.ACCENT
            }
            val stateWeight = if (tile.tone == TileStatusTone.ACTIVE) 700 else null
            Copy(stateText, theme, MetricRole.CAPTION, stateColor, weight = stateWeight, scale = TILE_STATE)
        }
    }
}

private fun settingsTileIcon(key: SettingsTileKey): String = when (key) {
    SettingsTileKey.FOLDERS -> "▦"
    SettingsTileKey.REVIEW -> "✓"
    SettingsTileKey.IGNORED -> "⊘"
    SettingsTileKey.BIOS -> "⊞"
    SettingsTileKey.ARRANGE -> "◫"
    SettingsTileKey.VOICE -> "◎"
    SettingsTileKey.HOME -> "⌂"
    SettingsTileKey.GRAPHICS -> "◈"
    SettingsTileKey.COVER_STYLE -> "▣"
    SettingsTileKey.PANELS -> "◨"
    SettingsTileKey.APPEARANCE -> "✦"
    SettingsTileKey.SCRAPER -> "↓"
    SettingsTileKey.RETRO_ACHIEVEMENTS -> "★"
    SettingsTileKey.CUSTOM_SOURCE -> "⊕"
    SettingsTileKey.STEAM -> "⊞"
    SettingsTileKey.TRANSFER -> "⇄"
    SettingsTileKey.RECORDINGS -> "●"
    SettingsTileKey.BACKUP -> "↻"
    SettingsTileKey.SHARE -> "↗"
    SettingsTileKey.STORAGE -> "▤"
    SettingsTileKey.ADVANCED -> "⚙"
    SettingsTileKey.UPDATES -> "↑"
    SettingsTileKey.HISTORY -> "◷"
}

/** A tile's title: 20 sp at the default theme's 18 sp body. */
private const val TILE_TITLE = 20f / 18f

/** A tile's state: 16 sp at the default theme's 15 sp caption. */
private const val TILE_STATE = 16f / 15f

/** The width from which eight tiles sit four across (the Odin is 832 dp wide in landscape at 369 dpi). */
private val FOUR_ACROSS = 760.dp

/**
 * Two tiles need at least 240dp of pane width at normal text scale; below it, keep each tile readable in one column.
 */
private val TWO_ACROSS = 240.dp
