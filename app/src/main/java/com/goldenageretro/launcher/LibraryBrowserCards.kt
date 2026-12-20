/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionScopeProof
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.UnifiedLibraryGroups
import com.goldenageretro.persistence.UnifiedLibraryGroupsRefusal
import com.goldenageretro.persistence.UnifiedLibraryGroupsView
import com.goldenageretro.persistence.UnifiedLibraryScope
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import kotlinx.coroutines.ensureActive

/** An inert picture of the last visible cards. It is never placed in a live game grid. */
@Composable
internal fun ProofRefreshPicture(theme: Theme, cards: List<ProofCardPlacement>) {
    Box(Modifier.fillMaxSize()) {
        Layout(
            modifier = Modifier.fillMaxSize().clipToBounds().clearAndSetSemantics {},
            content = {
                for (card in cards) {
                    val picture = card.picture
                    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
                    Column(Modifier.fillMaxSize().background(theme.glass(), shape).padding(theme.tight()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val cover = picture.cover
                            if (cover != null) Image(cover, contentDescription = null, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize())
                            else Copy(picture.title, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 3,
                                centred = true)
                        }
                        if (picture.cover != null) Copy(picture.title, theme, MetricRole.CAPTION, maxLines = 1)
                        Copy(picture.system, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
                    }
                }
            },
        ) { items, constraints ->
            val placed = items.mapIndexed { index, item ->
                val size = cards[index].size
                item.measure(Constraints.fixed(size.width, size.height))
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placed.forEachIndexed { index, item ->
                    val offset = cards[index].offset
                    item.place(offset.x, offset.y)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)
            .background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(theme.tight())) {
            Copy(stringResource(R.string.browser_verifying_results), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
    }
}

/** Keep measurement out of the card's composition. Only an actual artwork result updates the title and footer. */
@Composable
internal fun rememberMeasuredCardArt(
    id: String,
    width: IntState,
    revision: Long,
    style: CoverStyle,
    read: suspend (String, Int, CoverStyle) -> GameCardArt,
): State<GameCardArt?> {
    val result = remember(id, read) { mutableStateOf<GameCardArt?>(null) }
    MeasuredCardArtEffect(id, width, revision, style, read, result)
    return result
}

/** Width is read in this restartable scope, so first layout can start the decode without rebuilding every control. */
@Composable
private fun MeasuredCardArtEffect(
    id: String,
    width: IntState,
    revision: Long,
    style: CoverStyle,
    read: suspend (String, Int, CoverStyle) -> GameCardArt,
    result: MutableState<GameCardArt?>,
) {
    val measured = width.intValue
    LaunchedEffect(result, measured, revision, style) {
        val incoming = if (measured > 0) read(id, measured, style) else null
        ensureActive()
        // A transient layout can return to the same width before composition runs. Dropping a result
        // on an intermediate width could leave the unchanged effect with no picture and no retry.
        // A committed change replaces this effect and cancellation prevents the old reader publishing.
        result.value = incoming
    }
}

@Composable
internal fun MeasuredCoverOverlay(theme: Theme, game: LibraryGamePreview, art: GameArt, width: IntState) {
    CoverOverlay(theme, game, art, width.intValue)
}

/** Focus changes only affect the outline and fill. Keep artwork, title and footer outside this restart scope. */
@Composable
internal fun ShelfCardFrame(
    theme: Theme,
    modifier: Modifier,
    primary: Boolean,
    active: Boolean,
    ticked: Boolean?,
    selectionOccurrence: Any?,
    open: String,
    onOptions: () -> Unit,
    onOpen: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    // The game-card element where the person set it (baseline 1052); otherwise the card's own glass look, unchanged.
    val style = theme.element(ThemeElement.GAME_CARD)
    fun set(p: ElementProperty) = theme.elementValue(ThemeElement.GAME_CARD, p) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round)
        else RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val cardFill = if (set(ElementProperty.FILL)) {
        style.fill?.let { Color(theme.surfaceFill(it)) } ?: theme.glass()
    } else theme.glass()
    val polished = rememberPolishedButtons()
    val customBorder = set(ElementProperty.BORDER)
    val restEdge = if (customBorder) {
        Color(style.border ?: theme.color(ColorRole.SURFACE))
    } else theme.ink(ColorRole.SURFACE).copy(alpha = 0.35f)
    val selectionPress = selectionOccurrence?.let { rememberOwnedPress(it) { onOpen() } }
    val borderWidth = if (focused || active) {
        (theme.metric(MetricRole.OUTLINE) + 1).dp
    } else if (polished && !customBorder) {
        maxOf(2.2.dp, theme.metric(MetricRole.OUTLINE).dp)
    } else theme.metric(MetricRole.OUTLINE).dp
    val edgeState = rememberAnimatedColor(
        when {
            focused || active -> theme.ink(ColorRole.FOCUS)
            ticked == true -> theme.ink(ColorRole.ACCENT)
            else -> restEdge
        },
    )
    val surfaceState = rememberAnimatedColor(
        if (focused || active) cardFill.copy(alpha = (cardFill.alpha + 0.08f).coerceAtMost(1f)) else cardFill,
    )
    val frameModifier = if (customBorder || !polished) {
        Modifier.tileFrame(shape, borderWidth, edgeState, surfaceState)
    } else {
        Modifier.goldCardFrame(
            shape = shape,
            width = borderWidth,
            focusedOrActive = focused || active,
            ticked = ticked == true,
            focusColor = theme.ink(ColorRole.FOCUS),
            accentColor = theme.ink(ColorRole.ACCENT),
            fill = surfaceState,
        )
    }
    Column(modifier.fillMaxWidth()
        .then(frameModifier)
        .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
        .onFocusChanged { focused = it.isFocused }
        // Long press, or Select on a controller, opens the game's options (Doug, 2026-09-27: Hide).
        .then(if (selectionPress != null) Modifier.ownedPress(selectionPress, Role.Button)
            else Modifier.combinedClickable(role = Role.Button, onLongClick = onOptions, onClick = onOpen))
        .onPreviewKeyEvent {
            if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyUp) onOptions()
            true
        }
        .semantics { contentDescription = open }
        // Reuse the inner drawing while the outer colors animate. Keep the layer unclipped.
        .graphicsLayer()
        .padding(theme.tight() / 1.5f),
        verticalArrangement = Arrangement.spacedBy(theme.tight() / 1.5f),
        content = content,
    )
}

@Composable
internal fun ShelfCard(theme: Theme, game: LibraryGamePreview, art: GameArt, coverStyle: CoverStyle, ordinal: Long,
    modifier: Modifier, primary: Boolean,
    footerHeights: HeaderUnits, ticked: Boolean? = null, selectionOccurrence: Any? = null, active: Boolean = false,
    onOptions: () -> Unit, onOpen: () -> Unit, onPlay: () -> Unit, onFavorite: () -> Unit,
    proofRender: ProofCardRender? = null) {
    val width = remember { mutableIntStateOf(0) }
    val id = remember(game.gameId) { game.gameId.toString() }
    val card = rememberMeasuredCardArt(id, width, art.version(id), coverStyle, art::cardOrEmpty)
    val system = libraryGameSourceLabel(LocalResources.current, game)
    // The frame and its action labels depend on a title edit, never just the arrival of a bitmap.
    val preferred by remember(card) { derivedStateOf(structuralEqualityPolicy()) { card.value?.media?.title } }
    val label = remember(game.title, preferred) { GameTitles.release(game.title.orEmpty(), preferred) }
    val title = label.title
    // Presentation only: this view number never replaces the UUID or rendered press owner.
    val selectionName = releaseSelectionName(label, ordinal)
    ShelfCardFrame(
        theme, modifier, primary, active, ticked, selectionOccurrence,
        stringResource(R.string.browser_open_game, selectionName), onOptions, onOpen,
    ) {
        val polishedArtMat = rememberPolishedButtons() &&
            !theme.hasElementOverride(com.goldenageretro.theme.ThemeElement.GAME_CARD)
        Box(Modifier.weight(1f).fillMaxWidth().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.35f),
            RoundedCornerShape(9.dp))
            .then(if (polishedArtMat) Modifier.border(0.8.dp, Color(0x4DE6B44C), RoundedCornerShape(9.dp)) else Modifier)
            .onSizeChanged { width.intValue = it.width }, contentAlignment = Alignment.Center) {
            ShelfCardArtwork(theme, game, art, width, card, title, system, proofRender)
            if (active) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)
                .background(theme.ink(ColorRole.FOCUS), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp)) {
                Copy(stringResource(R.string.card_viewing_badge), theme, MetricRole.CAPTION, ColorRole.BACKGROUND,
                    weight = 700, maxLines = 1, scale = 0.72f)
            }
            // While picking, a tick box in the corner (approved design 2026-09-28); after the picture or name, so a
            // ticked card keeps
            // its name (found on the Odin recording 2026-09-28).
            val tickLabel = stringResource(if (ticked == true) R.string.a11y510_ticked else R.string.a11y510_not_ticked)
            if (ticked != null) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(TICK)
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                .border(2.dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(8.dp))
                .semantics { contentDescription = tickLabel }, contentAlignment = Alignment.Center) {
                if (ticked) Box(Modifier.clearAndSetSemantics {}) {
                    Copy("✓", theme, color = ColorRole.ACCENT, weight = 700, maxLines = 1)
                }
            }
        }
        val openTimeMachine = com.goldenageretro.launcher.catalog.timemachine.LocalOpenTimeMachineForGame.current
        LibraryNaturalHeight(footerHeights, game.gameId) {
            ShelfCardFooter(
                theme, card, game.unavailable, label, system, ordinal,
                leadingAction = if (selectionOccurrence == null && openTimeMachine != null) {
                    {
                        PocketWatchCardButton(
                            theme = theme,
                            gameTitle = selectionName,
                            onClick = { openTimeMachine(game, card.value?.media?.year) },
                        )
                    }
                } else null,
            ) {
                if (selectionOccurrence == null) {
                    // A renamed label is only shown; screen readers keep the original name (INV-636).
                    CardButton(theme, if (game.favorite == true) "★" else "☆", ThemeElement.FAVORITE_BUTTON,
                        theme.label(ThemeLabel.FAVORITE) ?: stringResource(R.string.browser_favorite),
                        Modifier, stringResource(R.string.browser_favorite).takeIf {
                            theme.label(ThemeLabel.FAVORITE) != null
                        },
                        onFavorite)
                    CardButton(theme, "▶", ThemeElement.PLAY_BUTTON,
                        theme.label(ThemeLabel.PLAY) ?: stringResource(R.string.card_play), Modifier,
                        stringResource(R.string.card_play_game, selectionName), onPlay)
                } else OwnedAction(stringResource(R.string.selection266_details), theme,
                    selectionOccurrence, compact = true) { onOptions() }
            }
        }
    }
}

/** Publish exactly the picture drawn by this composition, including when only the bitmap changed. */
@Composable
private fun ShelfCardArtwork(
    theme: Theme,
    game: LibraryGamePreview,
    art: GameArt,
    width: IntState,
    card: State<GameCardArt?>,
    title: String,
    system: String,
    proofRender: ProofCardRender?,
) {
    val loaded = card.value
    val picture = loaded?.picture
    if (proofRender != null) SideEffect { proofRender.picture = ProofCardPicture(title, system, picture) }
    if (picture != null) {
        Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        // The cartridge or case overlay belongs only on the picture (IMP-32.09, INV-696).
        MeasuredCoverOverlay(theme, game, art, width)
    } else if (loaded != null) {
        Column(Modifier.padding(horizontal = theme.tight()), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Copy(title, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 4, scale = NO_ART_TITLE,
                centred = true)
            Copy(stringResource(R.string.browser_no_picture), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        }
    }
}

/** Resolved footer title & subtitle for [ShelfCardFooter] (INV-ONB-06: numbered row always keeps game title). */
internal data class ShelfCardFooterText(val title: String, val subtitle: String)

internal fun shelfCardFooterText(title: String, system: String, qualifiers: String?): ShelfCardFooterText =
    ShelfCardFooterText(
        title = title,
        subtitle = listOfNotNull(system.takeIf { it.isNotBlank() }, qualifiers?.takeIf { it.isNotBlank() })
            .joinToString(" · "),
    )

private data class ShelfFooterDetails(val details: String)

/** INV-ONB-06: Always show the game title on the numbered footer row so art and no-art cards stay uniform. */
@Composable
private fun ShelfCardFooter(
    theme: Theme,
    card: State<GameCardArt?>,
    unavailable: Boolean,
    label: ReleaseLabel,
    system: String,
    ordinal: Long,
    leadingAction: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val text by remember(card, unavailable) {
        derivedStateOf(structuralEqualityPolicy()) {
            val loaded = card.value
            val media = if (unavailable) null else loaded?.media
            ShelfFooterDetails(listOfNotNull(media?.year, media?.publisher).joinToString(" · "))
        }
    }
    val heading = shelfCardFooterText(label.title, system, label.qualifiers)
    LibraryCardFooter(
        theme, heading.title, ordinal,
        subtitle = heading.subtitle,
        details = if (unavailable) stringResource(R.string.browser_unavailable_game) else text.details,
        leadingAction = leadingAction,
        actions = actions,
    )
}

private val LocalCompactCardFooter = compositionLocalOf { false }

/** Keep the full source or title above the actions when the measured text and buttons cannot share a row. */
@Composable
internal fun LibraryCardFooter(
    theme: Theme,
    title: String,
    ordinal: Long,
    subtitle: String,
    details: String = "",
    leadingAction: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val gap = theme.tight() / 1.5f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactRow = maxWidth < 255.dp
        if (maxWidth < 230.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(STACK_GAP)) {
                Column(Modifier.fillMaxWidth()) {
                    ReleaseTitle(theme, title, ordinal, weight = 700, maxLines = 1, scale = CARD_TITLE)
                    if (subtitle.isNotBlank()) {
                        Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
                    }
                    if (details.isNotBlank()) {
                        Copy(details, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1, scale = CARD_LINE)
                    }
                }
                CompositionLocalProvider(LocalCompactCardFooter provides compactRow) {
                    CardFooterActionRow(if (compactRow) 4.dp else gap, leadingAction, actions)
                }
            }
        } else {
            FitOrStack(
                Modifier.fillMaxWidth(), gap, firstWants = null, secondSetsHeight = true,
                first = {
                    Column {
                        ReleaseTitle(theme, title, ordinal, weight = 700, maxLines = 1, scale = CARD_TITLE)
                        if (subtitle.isNotBlank()) {
                            Copy(subtitle, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, scale = CARD_LINE)
                        }
                        if (details.isNotBlank()) {
                            Copy(details, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1, scale = CARD_LINE)
                        }
                    }
                },
                second = {
                    CompositionLocalProvider(LocalCompactCardFooter provides compactRow) {
                        CardFooterActionRow(if (compactRow) 4.dp else gap, leadingAction, actions)
                    }
                },
            )
        }
    }
}

@Composable
private fun CardFooterActionRow(
    gap: androidx.compose.ui.unit.Dp,
    leadingAction: (@Composable () -> Unit)?,
    actions: @Composable () -> Unit,
) {
    if (leadingAction == null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            WrapRow(gap, STACK_GAP, content = actions)
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingAction()
            Box(Modifier.weight(1f, fill = false).padding(start = gap), contentAlignment = Alignment.CenterEnd) {
                WrapRow(gap, STACK_GAP, content = actions)
            }
        }
    }
}

@Composable
private fun PocketWatchCardButton(
    theme: Theme,
    gameTitle: String,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val view = LocalView.current
    val context = LocalContext.current
    val polished = rememberPolishedButtons()
    val watchSprite = com.goldenageretro.launcher.catalog.timemachine.rememberTimeMachineSprite(
        com.goldenageretro.launcher.catalog.timemachine.TimeMachineAssetKeys.POCKET_WATCH,
    )
    val desc = stringResource(R.string.tm_a11y_pocket_watch, gameTitle)
    val compactFooter = LocalCompactCardFooter.current
    val watchSize = if (compactFooter) 32.dp else 40.dp
    val focusShape = RoundedCornerShape(22.dp)
    Box(
        Modifier
            .defaultMinSize(minWidth = if (compactFooter) COMPACT_POCKET_WATCH_DP.dp else 44.dp, minHeight = 48.dp)
            .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, HapticCue.TIME_DIAL_DETENT)
                onClick()
            }
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(watchSize)
                .then(
                    if (focused) {
                        Modifier
                            .background(Color(0x33D4AF37), focusShape)
                            .border(2.dp, theme.ink(ColorRole.FOCUS), focusShape)
                    } else {
                        Modifier
                    },
                )
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (watchSprite != null) {
                Image(
                    bitmap = watchSprite,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Copy("⏱", theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun CardButton(theme: Theme, mark: String, element: ThemeElement, label: String,
    modifier: Modifier, description: String? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val view = LocalView.current
    val context = LocalContext.current
    val polished = rememberPolishedButtons()
    val cue = when {
        element == ThemeElement.PLAY_BUTTON -> HapticCue.LAUNCH_GAME
        element == ThemeElement.FAVORITE_BUTTON && mark != "★" -> HapticCue.FAVORITE_ADD
        else -> HapticCue.BUTTON_CLICK
    }
    // Its element's values where the person set them (baseline 1052); otherwise the card's own faint look, unchanged.
    val style = theme.element(element)
    fun set(property: ElementProperty) = theme.elementValue(element, property) != null
    val shape = if (set(ElementProperty.ROUND)) elementShape(theme, style.round) else RoundedCornerShape(theme.tight())
    val fill = style.fill?.let { Color(it) }
        ?: theme.ink(ColorRole.TEXT).copy(alpha = 0.07f)
    val edge = when {
        focused -> theme.ink(ColorRole.FOCUS)
        set(ElementProperty.BORDER) -> Color(style.border ?: theme.color(ColorRole.MUTED))
        else -> theme.ink(ColorRole.MUTED).copy(alpha = 0.3f)
    }
    val compactFooter = LocalCompactCardFooter.current
    val buttonWidth = style.width?.let { Modifier.width(it.dp) }
        ?: Modifier.widthIn(min = if (compactFooter) COMPACT_CLASSIC_BTN_WIDTH_DP.dp else ACTIONS)
    val visualHeight = style.height?.dp ?: CARD_BUTTON
    val touchHeight = maxOf(48.dp, visualHeight)
    val markInk = if (style.fill != null) {
        style.content ?: theme.color(ColorRole.ACCENT)
    } else theme.color(ColorRole.ACCENT)
    val labelInk = if (focused) {
        com.goldenageretro.theme.ThemeColor.readable(theme.color(ColorRole.FOCUS), style.fill ?: theme.color(ColorRole.SURFACE), 4.5)
    } else style.content ?: theme.color(ColorRole.TEXT)
    val spriteKey = when (element) {
        ThemeElement.PLAY_BUTTON -> "ui-play"
        ThemeElement.FAVORITE_BUTTON -> if (mark == "★") "ui-favorited" else "ui-favorite"
        else -> null
    }
    val customLabelOverride = when (element) {
        ThemeElement.PLAY_BUTTON -> theme.label(com.goldenageretro.theme.ThemeLabel.PLAY) != null
        ThemeElement.FAVORITE_BUTTON -> theme.label(com.goldenageretro.theme.ThemeLabel.FAVORITE) != null
        else -> false
    }
    val sprite = rememberPlatformButtonSprite(
        spriteKey,
        enabled = useButtonArtwork(theme) && !theme.hasElementOverride(element) && !customLabelOverride,
    )
    Box(
        modifier.defaultMinSize(minHeight = touchHeight)
            .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, cue)
                onClick()
            }
            .semantics {
                if (description != null) contentDescription = description
                else if (sprite != null) contentDescription = label
            },
        contentAlignment = Alignment.Center,
    ) {
        if (sprite != null) {
            val spriteShape = RoundedCornerShape(8.dp)
            Box(
                Modifier.width(if (compactFooter) COMPACT_CARD_SPRITE_WIDTH_DP.dp else 96.dp)
                    .height(if (compactFooter) 24.dp else 30.dp)
                    .then(
                        if (focused) Modifier.border(2.dp, theme.ink(ColorRole.FOCUS), spriteShape)
                        else Modifier,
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
        } else {
            Column(
                Modifier.then(buttonWidth).heightIn(min = visualHeight)
                    .background(fill, shape)
                    .border(theme.metric(MetricRole.OUTLINE).dp / 2, edge, shape)
                    .then(if (description != null) Modifier.clearAndSetSemantics {} else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Copy(mark, theme, MetricRole.CAPTION, ink = markInk, maxLines = 1)
                Copy(label, theme, MetricRole.CAPTION, maxLines = 1, scale = 0.85f, ink = labelInk)
            }
        }
    }
}

/** A card's title: 16 sp at the default theme's 18 sp body, so a long name fits the Odin's card. */
internal const val CARD_TITLE = 16f / 18f

// The legacy sentinel keys, for [shelfCount]'s existing callers only; the page's own views never use them (254 R1).
internal const val ALL = "all"
internal const val FAVORITES = "favorites"
internal const val HIDDEN = "hidden"
internal const val NO_SYSTEM = "none"

/** Sidebar list keys, prefixed so no stored platform key can equal another row's (254 R1). */
internal const val ROW_PLATFORM = "row:platform:"
internal const val ROW_UNCLASSIFIED = "row:unclassified"
internal const val ROW_PROVIDER = "row:provider:"
internal const val ROW_ARRANGED_HIDDEN = "row:arranged-hidden:"
internal const val ROW_PLACES = "row:places"
internal const val ROW_VIEWS = "row:views"

internal val SIDEBAR = 176.dp

/** The narrow layout (IMPLEMENTATION-BASELINE-55, phone design): its card height, letter keys,
    pull-down row and sheet. */
internal val NARROW_CARD = 300.dp

/** How often, in games, hiding a platform updates its progress line. */
internal const val HIDE_REPORT = 25

/** The tick box a card shows while picking. */
internal val TICK = 30.dp
internal val NARROW_ROW = 40.dp
internal const val PICKER_HEIGHT = 0.8f
internal const val SHEET_GLASS = 0.97f

/** The card's Favorite and Play buttons, side by side under the picture. */
internal val CARD_BUTTON = 38.dp

/** The card's system and year lines: 13 sp at the default theme's 15 sp caption. */
internal const val CARD_LINE = 13f / 15f

/** A card without a picture shows its name at 20 sp (at the default theme's 26 sp heading) in the picture's place. */
internal const val NO_ART_TITLE = 20f / 26f

/** The approved render's search row and JUMP strip heights, and their text at the theme's sizes. */
internal val SEARCH_HEIGHT = 38.dp
internal val JUMP_HEIGHT = 26.dp
internal const val SEARCH_TEXT = 16f / 18f
internal const val JUMP_TEXT = 12f / 15f

/** Where the search, platform and footer chrome stacks for larger text: its inset and the space between its lines. */
internal val STACK_GAP = 4.dp
/** The widest the typed words may be beside the letters (decision 20). */
internal val WORDS_IN_LETTERS = 120.dp

/** The browse catalog's letter groups: # (numbers and symbols) first, as titles sort, then A to Z. */
internal val JUMP = listOf("#") + ('A'..'Z').map { it.toString() }

/** Typing settles this long before the library is searched, so each key press does not start a read. */
internal const val SEARCH_SETTLE_MS = 250L
internal const val GENRE_COVERAGE_SETTLE_MS = 750L

/** The game search's own line among local results; never a game's id. */
internal const val GAMES_STATUS = "games:status"

/**
 * One fresh focus-return request to the card [gameKey] after a Play with sheet opened from its options (260 C3), under
 * the [authority] the sheet was opened with, and the page's input turn [since] the request was made.
 */
internal class CardReturn(val gameKey: String, val authority: PlayWithAuthority, val since: Long)

/**
 * One opening of a game's options dialog (260 C4): the exact rendered [game] and the [authority] its card was rendered
 * under. Compared by identity, so a dismissed or replaced opening's queued action never acts on a later one.
 */
internal class OptionsOpening(val game: LibraryGamePreview, val authority: PlayWithAuthority)

/** The game options dialog's share of the screen's width, and on a narrow screen (260 C3). */
internal const val OPTIONS_WIDTH = 0.6f
internal const val OPTIONS_NARROW_WIDTH = 0.92f

/** An explicit "go to" title check shares the game search's exact pool and exclusions (baseline 248 C1). */
internal data class TitleSource(val poolKey: LibrarySearchKey, val exclusions: Set<String>?)

/**
 * A library reader composed only while [active] (baseline 248 C2): until the page has shown a scope with games, no
 * read starts and nothing is known (always Loading, which never counts as a value). Once active it is
 * [rememberLibraryRead] itself, unchanged; it never becomes inactive again for the same page.
 */
@Composable
internal fun <T : Any> rememberGameRead(active: Boolean, key: Any, read: suspend () -> T): State<LibraryRead<T>> =
    if (active) rememberLibraryRead(key, read) else remember { mutableStateOf<LibraryRead<T>>(LibraryRead.Loading(key,
        null)) }

/** The sidebar's rows: 14 sp at the default theme's 15 sp caption, as the approved render sets them. */
internal const val SIDEBAR_TEXT = 14f / 15f
internal val ACTIONS = 64.dp

/** Selected reader authority only; counts/rows/search must agree and refusal never means an empty collection. */
internal class LibraryCollectionInputFence(private val selected: LibraryCollectionSelector) {
    var proof by mutableStateOf<LibraryCollectionScopeProof?>(null)
        private set
    var blocked by mutableStateOf(false)
        private set

    fun admits(value: LibraryCollectionScopeProof?): Boolean = !blocked && value != null &&
        value.collectionId == selected.collectionId && value == proof

    /** A real qualified Page or Ready can establish the first baseline, but cannot replace another one. */
    fun admit(value: LibraryCollectionScopeProof?): Boolean {
        if (blocked || value == null || value.collectionId != selected.collectionId) return false
        if (proof == null) proof = value
        return admits(value)
    }

    /** Only the current observer read replaces authority, before the caller retires existing inputs synchronously. */
    fun observe(value: LibraryCollectionScopeProof?): Boolean {
        if (value == null || value.collectionId != selected.collectionId) return invalidate()
        if (admits(value)) return false
        val changed = proof != null || blocked
        proof = value; blocked = false
        return changed
    }

    /** Repeated missing/inactive/unreadable results do not create a reset/reload loop. */
    fun invalidate(): Boolean {
        if (blocked) return false
        blocked = true
        return true
    }
}

/** Favorites counts use the same canonical membership as its cards; a refusal is never a zero. */
internal suspend fun favoriteMetadata1211(context: Context, shelf: LibraryShelf,
    collection: LibraryCollectionSelector?): Pair<Long, LibraryCollectionScopeProof?> {
    val read = UnifiedLibraryGroups.read(context,
        scope = UnifiedLibraryScope.FAVORITES_VISIBLE, collection = collection)
    if (read is UnifiedLibraryGroupsView.Ready)
        return read.summary.totals.games to read.summary.stamp.collection
    check(read is UnifiedLibraryGroupsView.Refused &&
        read.reason == UnifiedLibraryGroupsRefusal.NO_VIEW) { "Favorite metadata unavailable" }
    // Before the first unified publication, retain the original actual local count read, not an inferred empty.
    if (collection == null) return shelf.favorites() to null
    val legacy = LibrarySearchInput.platforms(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE,
        collection = collection) as? LibraryPlatformRead.Ready ?: error("Selected favorite metadata unavailable")
    return legacy.summary.visibleCount to legacy.collection
}

internal fun LibraryRead<Pair<Long, LibraryCollectionScopeProof?>>.mapFavoriteCount1211(
    fence: LibraryCollectionInputFence?): LibraryRead<Long> = when (this) {
    is LibraryRead.Loading -> LibraryRead.Loading(key, last?.first)
    is LibraryRead.Unavailable -> LibraryRead.Unavailable(key, last?.first)
    is LibraryRead.Ready -> if (if (fence == null) value.second == null else fence.admits(value.second))
        LibraryRead.Ready(key, value.first) else LibraryRead.Unavailable(key, last.first)
}

internal fun <T : Any> LibraryRead<LibraryPlatformRead.Ready>.mapCollectionRead(
    fence: LibraryCollectionInputFence?, map: (LibraryPlatformRead.Ready) -> T): LibraryRead<T> {
    val previous = last?.let(map)
    return when (this) {
        is LibraryRead.Loading -> LibraryRead.Loading(key, previous)
        is LibraryRead.Unavailable -> LibraryRead.Unavailable(key, previous)
        is LibraryRead.Ready -> if (fence?.admits(value.collection) == true) LibraryRead.Ready(key, map(value))
            else LibraryRead.Unavailable(key, previous)
    }
}

/** Optional internal instrumentation seam, with no storage/action replay or production caller. */
internal data class LibraryCollectionBrowserProbe(val choice: PlatformLibraryView, val count: Long?,
    val proof: LibraryCollectionScopeProof?, val choose: (PlatformLibraryView?) -> Unit,
    val explicitAll: () -> Unit, val changed: () -> Unit, val heldCurrent: () -> Boolean)

/** A refusal from one live game/source occurrence; changing the rendered authority retires its presentation (398). */
internal data class LibraryLaunchNotice(val gameId: String, val authority: PlayWithAuthority, val text: String,
    val help: EmulatorInstallHelp?, val copyAndPlay: Boolean = false)

/** Expiry belongs to one showing even when a new library entry reuses both the text and nonce. */
internal class TransientNotice(val nonce: Int, val text: String)

internal data class RescanWatch(val label: String, val allPlatforms: Boolean, val token: String,
    val startedMessage: String)

internal const val RESCAN_MESSAGE_MS = 3_000L
