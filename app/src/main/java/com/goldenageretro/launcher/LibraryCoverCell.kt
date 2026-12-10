/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.LibraryView
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/**
 * One game in the Library's grid or carousel (IMP-32.05): the cover fills the cell and the name sits under it on one
 * line. The cell's size is fixed by its view, never by its picture, and the picture is decoded at the cell's own width
 * through the shared card cache, so a long grid never loads every cover at once (INV-691). It is pressed, held and ticked
 * exactly as a list card is: A or a tap opens the game, a hold or Select its options; while picking, a press ticks it.
 * In the carousel the focused cover is drawn larger, at once when Android's animations are off.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CoverCell(theme: Theme, game: LibraryGamePreview, art: GameArt, coverStyle: CoverStyle, ordinal: Long,
    view: LibraryView, modifier: Modifier, primary: Boolean, ticked: Boolean? = null, selectionOccurrence: Any? = null,
    active: Boolean = false, onOptions: () -> Unit, onOpen: () -> Unit, proofRender: ProofCardRender? = null) {
    var focused by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(0) }
    val id = game.gameId.toString()
    val card by produceState<GameCardArt?>(null, id, width, art.version(id), coverStyle) {
        value = if (width > 0) art.cardOrEmpty(id, width, coverStyle) else null
    }
    val label = GameTitles.release(game.title ?: "", card?.media?.title)
    val selectionName = releaseSelectionName(label, ordinal)
    val system = libraryGameSourceLabel(LocalResources.current, game)
    if (proofRender != null) SideEffect { proofRender.picture = ProofCardPicture(label.title, system, card?.picture) }
    val style = theme.element(ThemeElement.GAME_CARD)
    val shape = if (theme.elementValue(ThemeElement.GAME_CARD, ElementProperty.ROUND) != null) elementShape(theme, style.round)
        else RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val restEdge = theme.ink(ColorRole.SURFACE).copy(alpha = 0.35f)
    val still = LocalReducedMotion.current
    val targetScale = when {
        view == LibraryView.CAROUSEL && !focused -> CAROUSEL_REST
        view != LibraryView.CAROUSEL && focused && !still -> MotionTokens.COVER_GRID_FOCUS_SCALE
        else -> 1f
    }
    val scaleState = animateFloatAsState(
        targetScale,
        if (still) snap() else tween(if (view == LibraryView.CAROUSEL) CAROUSEL_MS else MotionTokens.FOCUS_MS),
        label = "cover-cell-scale",
    )
    val edgeState = rememberAnimatedColor(
        when {
            focused || active -> theme.ink(ColorRole.FOCUS)
            ticked == true -> theme.ink(ColorRole.ACCENT)
            else -> restEdge
        },
    )
    val sways = focused && com.goldenageretro.launcher.appearance.MotionSound.moving(
        com.goldenageretro.launcher.appearance.MotionSound.rememberOn(
            com.goldenageretro.launcher.appearance.MotionSound.Choice.COVER_SPIN), still)
    val swayState = if (sways) rememberInfiniteTransition(label = "cover-sway").animateFloat(-12f, 12f,
        infiniteRepeatable(tween(com.goldenageretro.launcher.appearance.MotionSound.SWAY_MS), RepeatMode.Reverse),
        label = "cover-sway-angle") else null
    val selectionPress = rememberOwnedPress(selectionOccurrence ?: game) { onOpen() }
    val open = stringResource(R.string.browser_open_game, selectionName)
    val borderWidth = if (focused || active) {
        (theme.metric(MetricRole.OUTLINE) + 1).dp
    } else theme.metric(MetricRole.OUTLINE).dp
    Column(modifier.graphicsLayer {
            val sc = scaleState.value
            scaleX = sc; scaleY = sc; rotationY = swayState?.value ?: 0f; cameraDistance = 12f * density
        }
        .background(theme.glass(), shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val stroke = Stroke(width = borderWidth.toPx())
            onDrawWithContent {
                drawContent()
                drawOutline(outline, color = edgeState.value, style = stroke)
            }
        }
        .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
        .onFocusChanged { focused = it.isFocused }
        .then(if (selectionOccurrence != null) Modifier.ownedPress(selectionPress, Role.Button)
            else Modifier.combinedClickable(role = Role.Button, onLongClick = onOptions, onClick = onOpen))
        .onPreviewKeyEvent {
            if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_BUTTON_SELECT) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyUp) onOptions()
            true
        }
        .semantics { contentDescription = open }
        .padding(theme.tight() / 2f), verticalArrangement = Arrangement.spacedBy(theme.tight() / 2f)) {
        Box(Modifier.weight(1f).fillMaxWidth().background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
            val picture = card?.picture
            if (picture != null) Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            // The cartridge or case overlay over the picture (IMP-32.09, INV-696).
            if (picture != null) CoverOverlay(theme, game, art, width)
            // No picture: the name in the picture's place, on as many lines as fit, then the system.
            else if (card != null) Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Copy(label.title, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 4, centred = true)
                Copy(system, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1, centred = true)
            }
            if (active) Box(Modifier.align(Alignment.TopStart).padding(4.dp)
                .background(theme.ink(ColorRole.FOCUS), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)) {
                Copy(stringResource(R.string.cover_open_badge), theme, MetricRole.CAPTION, ColorRole.BACKGROUND,
                    weight = 700, maxLines = 1, scale = 0.72f)
            }
            if (game.favorite == true) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.8f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp)) {
                Copy("★", theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
            }
            val tickLabel = stringResource(if (ticked == true) R.string.a11y510_ticked else R.string.a11y510_not_ticked)
            if (ticked != null) Box(Modifier.align(Alignment.TopStart).padding(4.dp).size(TICK_SIZE)
                .background(theme.ink(ColorRole.BACKGROUND).copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                .border(2.dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(6.dp))
                .semantics { contentDescription = tickLabel }, contentAlignment = Alignment.Center) {
                if (ticked) Copy("✓", theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
            }
        }
        // With no picture the name is already in its place, so the line under it names the system, as a list card does.
        val named = card != null && card?.picture == null
        ReleaseTitle(theme, if (named) system else label.title, ordinal, MetricRole.CAPTION, weight = if (focused) 700 else 600,
            maxLines = 1, centred = true)
    }
}

/**
 * A cover cell's size in [view] (INV-691): in the grid the column's width and a cover's proportion, in the carousel the
 * row's height and the same proportion. Never the picture's own size, so every cell of a view is alike.
 */
internal fun Modifier.coverCellSize(view: LibraryView): Modifier = then(if (view == LibraryView.CAROUSEL)
    Modifier.fillMaxHeight().aspectRatio(COVER_CELL_ASPECT, matchHeightConstraintsFirst = true)
    else Modifier.fillMaxWidth().aspectRatio(COVER_CELL_ASPECT))

/**
 * The carousel row's height in a space [width] wide and [height] tall (INV-691): a little under [CAROUSEL_ACROSS] covers
 * across, so the covers beside the focused one show, and never taller than the space. Found on the API 30 emulator's
 * portrait screen: a row as tall as the space made one cover wider than the screen.
 */
internal fun carouselHeight(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    minOf(height, width / CAROUSEL_ACROSS / COVER_CELL_ASPECT)

/** Whether Android's animations are off (Settings, Remove animations), read once for the cell. */
internal fun reduceMotion(context: android.content.Context): Boolean = try {
    android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: SecurityException) { false }

/** How a cover cell's width relates to its height: a box cover's proportion with the name line under it. */
internal const val COVER_CELL_ASPECT = 0.68f

/** The narrowest a grid cell is drawn, so a cover stays readable on the smallest screen (Odin, phone portrait). */
internal val GRID_CELL_MIN = 112.dp

/** How many covers the carousel shows across, the focused one and part of those beside it. */
internal const val CAROUSEL_ACROSS = 2.6f

/** How much smaller the carousel draws the covers that do not have focus. */
internal const val CAROUSEL_REST = 0.88f
private const val CAROUSEL_MS = 160
private val TICK_SIZE = 24.dp
