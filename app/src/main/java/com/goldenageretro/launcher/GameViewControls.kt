/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.storage.keptCopiesOffered
import android.view.KeyEvent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import android.view.View
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.ArtFetches
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.art.ManualPage
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.fetch
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.pausedLine
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.SearchLibrary
import androidx.compose.ui.graphics.Color
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * One armed X press on the game view (260 C3): its device, source and down time, the entry owner and exact entry
 * callback it went down on, and the press epoch.
 */
internal class PlayWithArm(val device: Int, val source: Int, val downTime: Long, val owner: Any?, val entry: () -> Unit,
    val epoch: Int)

/**
 * The game view's one stable input owner (260 C3), remembered once and never keyed, so every retirement reaches the arm
 * actually current: the armed X press, the press epoch a stop advances, the current scrape operation, the view's dialog
 * window, and its explicit-input turn. Main thread only; memory only.
 */
internal class GameViewInput {
    var arm: PlayWithArm? = null
    var epoch = 0
        private set
    var scrape: Any? = null
    var view: View? = null
    val turn = InputTurn()
    private var owner: Any? = null

    /** A stop or disposal: no press that went down before it can act after it. */
    fun stop() { epoch++; arm = null }

    /** A new entry owner retires the arm made under the old one. */
    fun owner(now: Any?) { if (owner !== now) { owner = now; arm = null } }
}

/** The chooser's order: pictures first, then the video and the manual, which are larger. */
internal val SCRAPE_ORDER = listOf(MediaKind.BOX, MediaKind.BOX3D, MediaKind.PHYSICAL, MediaKind.SCREENSHOT,
    MediaKind.FANART, MediaKind.LOGO,
    MediaKind.VIDEO, MediaKind.MANUAL)

/** A kind's name where no game file is in view (the chooser and progress for many games). */
@Composable
internal fun kindName(kind: MediaKind): String = tabLabel(kind, null)

@Composable
internal fun tabLabel(kind: MediaKind, file: String?): String = stringResource(when (kind) {
    MediaKind.PICTURE -> R.string.view_tab_picture
    MediaKind.BOX -> R.string.view_tab_box
    MediaKind.BOX3D -> R.string.view_tab_box3d_283
    MediaKind.PHYSICAL -> when {
        file == null -> R.string.scrape_physical_any
        GameFormat.isDisc(file) -> R.string.view_tab_disc
        else -> R.string.view_tab_cartridge
    }
    MediaKind.SCREENSHOT -> R.string.view_tab_screenshot
    MediaKind.FANART -> R.string.view_tab_fanart
    MediaKind.LOGO -> R.string.view_tab_logo
    MediaKind.VIDEO -> R.string.view_tab_video
    MediaKind.MANUAL -> R.string.view_tab_manual
})

/** Whether a game file is a disc image, so its physical media tab says Disc rather than Cartridge. */
internal object GameFormat {
    private val DISC = setOf("iso", "cso", "chd", "cue", "gdi", "cdi", "pbp", "rvz", "gcz", "wbfs", "ciso", "m3u",
        "ecm", "mds", "wia", "nrg")

    fun isDisc(file: String?): Boolean = file?.substringAfterLast('.', "")?.lowercase() in DISC
}

/**
 * A tab or small page control. Its press is owned by [occurrence] (260 C4: the game view's or the manual reader's), so
 * a
 * press that began on a replaced view never acts on the new one; [onClick] receives that occurrence to check.
 */
@Composable
internal fun ViewTab(theme: Theme, label: String, on: Boolean, occurrence: Any, solid: Boolean = false,
    onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val shape = RoundedCornerShape(8.dp)
    // [solid]: drawn over a picture, it takes the theme's surface so its name reads over any art (INV-814).
    Box(Modifier.background(if (solid) theme.ink(ColorRole.SURFACE).copy(alpha = SOLID_CHIP)
        else theme.ink(ColorRole.TEXT).copy(alpha = 0.06f), shape)
        .then(if (solid) Modifier.testTag(SOLID_CHIP_TAG) else Modifier)
        .border(if (on || focused) theme.metric(MetricRole.OUTLINE).dp else 1.dp,
            if (on || focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED).copy(alpha = 0.25f), shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Tab)
        .padding(horizontal = 12.dp, vertical = 5.dp)) {
        Copy(label, theme, MetricRole.CAPTION,
            if (on || focused) ColorRole.FOCUS else if (solid) ColorRole.TEXT else ColorRole.MUTED,
            weight = if (on) 600 else null, maxLines = 1)
    }
}

/**
 * The view's primary Play action keeps its approved default and resolves explicit element edits; it takes focus on
 * open. Its press is
 * owned by the view's [occurrence] (260 C4).
 */
@Composable
internal fun PlayButton(theme: Theme, modifier: Modifier, occurrence: Any, onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val style = theme.element(ThemeElement.PRIMARY_BUTTON)
    val original = stringResource(R.string.view_play)
    val words = theme.label(ThemeLabel.PLAY)
    val shape = if (style.round != null) elementShape(theme, style.round) else RoundedCornerShape(11.dp)
    val fill = style.fill?.let { Color(it) } ?: Color.Transparent
    val edge = if (focused) theme.ink(ColorRole.FOCUS) else style.border?.let { Color(it) } ?: Color.Transparent
    Box(modifier.height(style.height?.dp ?: theme.metric(MetricRole.ACTION).dp).background(fill, shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, edge, shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Button)
        .then(if (words != null) Modifier.semantics { contentDescription = original } else Modifier),
        contentAlignment = Alignment.Center) {
        Copy(if (words == null) original else stringResource(R.string.theme_details_play_label, words),
            theme, ink = style.content ?: theme.color(ColorRole.BACKGROUND),
            weight = 700, maxLines = 1)
    }
}

/**
 * [content], scrolled into view each time [key] appears or changes (INV-567): a notice an action has just caused, such
 * as a refusal, is shown where it is read, not below the controls' scrolling edge (October 15, 2026: with the actions
 * held below, "no browser" appeared under the official page's button, out of view).
 */
@Composable
internal fun InView(key: Any, content: @Composable () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(key) { requester.bringIntoView() }
    Box(Modifier.bringIntoViewRequester(requester)) { content() }
}

/** Favorite or Close, a mark over its name; its press is owned by the view's [occurrence] (260 C4). */
@Composable
internal fun ViewButton(theme: Theme, mark: String, label: String, occurrence: Any,
    description: String = label, onClick: (Any) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val press = rememberOwnedPress(occurrence, onClick)
    val shape = RoundedCornerShape(11.dp)
    Column(Modifier.width(detailsActionWidth1198()).heightIn(min = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(ColorRole.TEXT).copy(alpha = 0.07f), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp / 2,
            theme.ink(if (focused) ColorRole.FOCUS else ColorRole.MUTED).copy(alpha = if (focused) 1f else 0.3f), shape)
        .onFocusChanged { focused = it.isFocused }
        .ownedPress(press, Role.Button)
        .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Copy(mark, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
        Copy(label, theme, MetricRole.CAPTION, if (focused) ColorRole.FOCUS else ColorRole.TEXT, maxLines = 1,
            scale = 0.85f)
    }
}


/** The tabs in the approved order; only the kinds the user has appear. */
internal val TAB_ORDER = listOf(MediaKind.PICTURE, MediaKind.BOX, MediaKind.BOX3D, MediaKind.PHYSICAL,
    MediaKind.SCREENSHOT, MediaKind.FANART,
    MediaKind.LOGO, MediaKind.VIDEO, MediaKind.MANUAL)

/** The card picture width for details lookup; the view's own pictures are decoded at their box's width. */
internal const val CARD_WIDTH = 480

/** The view's panel over the dimmed list: nearly opaque, as the approved render shows it. */
internal const val VIEW_GLASS = 0.96f
/** The view's title: 22 sp at the default theme's 26 sp heading. */
internal const val VIEW_TITLE = 22f / 26f
internal const val HINT = 11f / 15f
internal const val GAME_VIEW_DESCRIPTION_LINES = 8
/** The space between Play, Favorite and Close. */


internal val ACTION_GRID_GAP = 8.dp
/** Picture share of width against details' 1 (baseline 1133; was 1.05 beside two button rows). */
internal const val ART_SHARE = 1.4f
/** The fade at the foot of the view's controls while more of them are below (INV-817). */
internal val MORE_BELOW_FADE = 28.dp
internal const val MORE_BELOW_TAG = "view1133-more-below"
/** The Full screen chip over a picture: the theme's surface, nearly opaque (INV-814). */
internal const val SOLID_CHIP = 0.92f
internal const val SOLID_CHIP_TAG = "view1133-solid-chip"
internal const val GAME_HEADING = "view1133-heading"
internal const val GAME_DROPDOWNS = "view1133-dropdowns"
/** How long a More choice waits for the view to own input again after the list closes. */
internal const val MORE_WAIT_MS = 2_000L

/** One of the view's More choices: its name and owned press (260 C4). */
internal class GridAction(val label: String, val icon: String = "•", val onPress: (Any) -> Unit)

/**
 * The game view's Pictures dropdown (baseline 1133): the current kind's name and a mark; pressed, its list opens just
 * under it, over the buttons and never over the picture, and a choice changes the picture at once (INV-205). The list
 * takes the controller until it closes, with the current kind focused first; Back or a touch outside closes it
 * unchanged.
 * Its rows are owned by the list's own opening (260 C4), so a press that began before it opened never chooses.
 */
@Composable
internal fun PicturesDropdown(theme: Theme, labels: List<String>, selected: Int, occurrence: Any, modifier: Modifier,
    admitted: (Any) -> Boolean, onOpen: (Boolean) -> Unit, onPick: (Int) -> Unit) {
    var opening by remember { mutableStateOf<Any?>(null) }
    var width by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }
    val current = remember { FocusRequester() }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val windowHeight = androidx.compose.ui.platform.LocalView.current.rootView.height
    fun close() { opening = null; onOpen(false) }
    // Always under its button, never moved up over it: the list takes the room left below and scrolls in it.
    val below = remember {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                    popupContentSize: androidx.compose.ui.unit.IntSize) =
                androidx.compose.ui.unit.IntOffset(anchorBounds.left, anchorBounds.bottom)
        }
    }
    Box(modifier.onSizeChanged { width = it.width }
        .onGloballyPositioned { bottom = it.boundsInWindow().bottom.toInt() }.testTag(PICTURES_DROPDOWN)) {
        OwnedAction(stringResource(R.string.look872_dropdown, labels.getOrElse(selected) { labels.first() }), theme,
            occurrence,
            Modifier.fillMaxWidth(), compact = true, fill = true,
            description = stringResource(R.string.view1133_pictures)) {
            if (admitted(it)) { opening = Any(); onOpen(true) }
        }
        // L1 and R1 step through the kinds: said on the control they step, so it takes no line of its own (baseline
        // 1133).
        Box(Modifier.align(Alignment.CenterEnd).padding(end = PICTURES_HINT_INSET)) {
            Copy(stringResource(R.string.view_tabs_keys), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1,
                scale = HINT)
        }
        val shown = opening
        if (shown != null) androidx.compose.ui.window.Popup(popupPositionProvider = below, onDismissRequest = ::close,
            properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
            val room = with(density) { (windowHeight - bottom).coerceAtLeast(0).toDp() } - PICTURES_LIST_MARGIN
            val scroll = rememberScrollState()
            Box(Modifier.width(with(density) { width.toDp() }).testTag(PICTURES_LIST)
                .background(theme.ink(ColorRole.SURFACE), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT),
                    RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))) {
                Column(Modifier.heightIn(max = minOf(PICTURES_LIST_MAX,
                    room.coerceAtLeast(PICTURES_LIST_MIN))).verticalScroll(scroll).padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    labels.forEachIndexed { index, label ->
                        Box(Modifier.then(if (index == selected) Modifier.focusRequester(current) else Modifier)) {
                            OwnedRow(theme, shown, primary = index == selected, onPress = { token ->
                                if (token === opening) { close(); onPick(index) }
                            }) { Copy(label, theme, MetricRole.CAPTION) }
                        }
                    }
                }
                if (scroll.canScrollForward) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                }
            }
            LaunchedEffect(shown) { runCatching { current.requestFocus() } }
        }
    }
}

/** The tallest the Pictures list grows before it scrolls, with its fade. */
internal val PICTURES_LIST_MAX = 300.dp
/** The least the list keeps, and the space it leaves at the window's foot. */
internal val PICTURES_LIST_MIN = 96.dp
internal val PICTURES_LIST_MARGIN = 8.dp
/** The L1 / R1 hint's distance from the Pictures button's right edge, inside its outline. */
internal val PICTURES_HINT_INSET = 14.dp
internal const val PICTURES_DROPDOWN = "view1133-pictures"
internal const val PICTURES_LIST = "view1133-pictures-list"

/**
 * One game's settings window (baseline 1133; Doug, 2026-11-04: "a setting button for that game that open a new
 * window"):
 * every action that was a button on the view, two columns where each keeps SETTINGS_CELL_MIN, then the game's system,
 * the screen it starts on and a kept copy (INV-794, IMP-05.05, baseline 613; not in 1.33.0.0), and Close, focused
 * first as the shared dropdown's Cancel is. Its rows are owned by this window's opening (260 C4) and act only while
 * its window is in front; an action closes the window and runs once the view owns input again. A fade says more is
 * below (INV-817).
 */
@Composable
internal fun GameSettingsWindow(theme: Theme, heading: String, game: LibraryGamePreview, gameId: String, title: String,
    actions: List<GridAction>, onChoose: (GridAction) -> Unit, onClose: () -> Unit) {
    val opening = remember { Any() }
    val press = remember { DialogPress { opening } }
    val close = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { press.ended() } }
    CompanionDialog(onDismissRequest = { press.token(opening)?.let { onClose() } }, dismissOnClickOutside = false) {
        LibraryDialogInput(press, onClose)
        val host = androidx.compose.ui.platform.LocalView.current
        fun mine(token: Any) = token === opening && host.hasWindowFocus()
        BoxWithConstraints(Modifier.fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp).testTag(GAME_SETTINGS)) {
            val columns = if (maxWidth >= SETTINGS_CELL_MIN * 2) 2 else 1
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxWidth().heightIn(max =
                maxHeight).themedSurface(theme).padding(theme.metric(MetricRole.GAP).dp),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Box(Modifier.weight(1f, fill = false)) {
                    Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Copy(heading, theme, MetricRole.HEAD, ColorRole.ACCENT, maxLines = 2)
                        actions.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                                row.forEach { action ->
                                    Box(Modifier.weight(1f).fillMaxHeight()) {
                                        OwnedRow(theme, opening, onPress = { if (mine(it)) onChoose(action) },
                                            modifier = Modifier.fillMaxHeight()) {
                                            Copy(action.icon, theme, MetricRole.BODY, ColorRole.ACCENT,
                                                weight = 700, maxLines = 1)
                                            Copy(action.label, theme)
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        // The game's system, changed here if it is wrong (INV-794).
                        GameSystemChoice(theme, game)
                        // Which screen this game starts on, on two screens (IMP-05.02, IMP-05.05).
                        GameScreenChoice(theme, gameId, opening) { mine(it) }
                        // Keep a copy on this device, for a game in a network folder (baseline 613); not in 1.33.0.0
                        // (keptCopiesOffered, Doug: "Turn it off").
                        if (keptCopiesOffered) GameCopyChoice(theme, gameId, title, opening, admitted = { mine(it) })
                    }
                    if (scroll.canScrollForward) {
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(MORE_BELOW_FADE)
                            .testTag(MORE_BELOW_TAG)
                            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(theme.ink(ColorRole.SURFACE).copy(alpha = 0f), theme.ink(ColorRole.SURFACE)))))
                    }
                }
                OwnedAction(stringResource(R.string.view_close), theme, opening, Modifier.focusRequester(close)) {
                    if (mine(it)) onClose()
                }
            }
        }
        LaunchedEffect(Unit) { com.goldenageretro.launcher.apps.focusIfPossible(close) }
    }
}

/** A settings row keeps this width; narrower than two of them, the window is one column. */
internal val SETTINGS_CELL_MIN = 200.dp
internal const val GAME_SETTINGS = "view1133-settings"
