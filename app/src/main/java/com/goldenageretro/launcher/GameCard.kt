/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.PressGestureScope
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameCardArt
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * The focused result's card (IMPLEMENTATION-BASELINE-53 slice B, approved by Doug): the picture the user's own scraper
 * made, shown whole and unaltered; the title; year, publisher and system; two lines of description; and the controls. A
 * game with no picture shows its system instead, never an invented one. [listening] shows while a hold from the card is open.
 */
@Composable
internal fun GameCard(theme: Theme, game: SearchGame, art: GameArt, listening: Boolean, hold: suspend PressGestureScope.() -> Unit,
    modifier: Modifier = Modifier, onPlay: () -> Unit = {}, onMore: () -> Unit = {}, onToggleTalk: (() -> Unit)? = null) {
    val system = SearchLibrary.systemName(game.platformId)
    // Read once the picture's width is known, so it is decoded at the size it is shown.
    var width by remember { mutableIntStateOf(0) }
    // Publication and display both belong to this occurrence (baseline251 root), including A→B→A. produceState
    // retains its old value until its next effect; an identity check prevents that old art accompanying a new title.
    val artOwner = remember(game.gameId, width, art, art.version(game.gameId)) { Any() }
    val loaded by produceState<Pair<Any, GameCardArt>?>(null, artOwner) {
        val read = if (width > 0) art.cardOrEmpty(game.gameId, width) else null
        coroutineContext.ensureActive()
        value = read?.let { artOwner to it }
    }
    val card = loaded?.takeIf { it.first === artOwner }?.second
    val name = stringResource(R.string.voice_hold)
    val play = stringResource(R.string.card_play_game, game.title)
    val polished = rememberPolishedButtons() && !theme.hasElementOverride(com.goldenageretro.theme.ThemeElement.GAME_CARD)
    val cardShape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val goldBorder = remember {
        Brush.linearGradient(
            listOf(Color(0xFFFFF4BD), Color(0xFFE6B44C), Color(0xFF9A6312), Color(0xFFF6D274), Color(0xFFFFEA9F)),
        )
    }
    Column(
        modifier.background(theme.glass(), cardShape)
            .then(if (polished) Modifier.border(2.dp, goldBorder, cardShape) else Modifier)
            // Touching the card plays its game: choose in the list, then touch the card (Doug, 2026-09-27).
            .pointerInput(game.gameId, onPlay) { detectTapGestures(onTap = { onPlay() }) }
            // Screen readers play it the same way a touch does.
            .semantics { role = Role.Button; contentDescription = play; onClick(play) { onPlay(); true } }
            .padding(theme.metric(MetricRole.GAP).dp),
        verticalArrangement = Arrangement.spacedBy(theme.tight()),
    ) {
        Box(Modifier.fillMaxWidth().weight(1f).background(theme.ink(ColorRole.INSET), RoundedCornerShape(theme.tight()))
            .onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
            val picture = card?.picture
            if (picture != null) {
                Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else if (card != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(theme.tight() / 2)) {
                    Copy(system, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1)
                    Copy(stringResource(R.string.card_no_picture), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
            // Says the picture plays the game (Doug on the Odin, 2026-09-27): a badge in the corner, never over the art.
            PlayBadge(theme, Modifier.align(Alignment.BottomEnd).padding(theme.tight()))
        }
        // The title is given the card's own finite width, so its text and paragraph share one allocation (118 C5).
        Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
            Copy(game.title, theme, MetricRole.HEAD, weight = 700, maxLines = 2)
        }
        val details = card?.media
        Copy(listOfNotNull(details?.year, details?.publisher, system).joinToString(" · "), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1)
        details?.description?.let { Copy(it, theme, MetricRole.CAPTION, maxLines = 2) }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp),
            verticalArrangement = Arrangement.spacedBy(theme.tight() / 2),
        ) {
            val playLabel = stringResource(R.string.card_play)
            val playWithLabel = stringResource(R.string.card_play_with)
            Hint(theme, "A", playLabel, Modifier.clickable(role = Role.Button, onClickLabel = playLabel, onClick = onPlay))
            Hint(theme, "X", playWithLabel, Modifier.clickable(role = Role.Button, onClickLabel = playWithLabel, onClick = onMore))
            // Holding Y anywhere on this screen searches; this hint can be touched and held too.
            Hint(theme, "Y", stringResource(if (listening) R.string.voice_listening else R.string.card_hold_to_search),
                Modifier.pointerInput(game.gameId, hold) { detectTapGestures(onPress = { hold() }) }
                    .semantics {
                        role = Role.Button
                        contentDescription = name
                        if (onToggleTalk != null) onClick(label = name) { onToggleTalk(); true }
                    },
                color = if (listening) ColorRole.FOCUS else ColorRole.MUTED)
        }
    }
}

/** "▶ Play" in the theme's accent: the play triangle drawn, so no font or emoji decides how it looks. */
@Composable
private fun PlayBadge(theme: Theme, modifier: Modifier = Modifier) {
    val ink = theme.ink(ColorRole.BACKGROUND)
    Row(modifier.background(theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .padding(horizontal = theme.tight(), vertical = theme.tight() / 2),
        horizontalArrangement = Arrangement.spacedBy(theme.tight() / 2), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size((theme.metric(MetricRole.CAPTION) * 0.9f).dp)) {
            drawPath(Path().apply { moveTo(size.width * 0.15f, 0f); lineTo(size.width, size.height / 2); lineTo(size.width * 0.15f, size.height); close() }, ink)
        }
        Copy(stringResource(R.string.card_play), theme, MetricRole.CAPTION, ColorRole.BACKGROUND, weight = 700)
    }
}

@Composable
private fun Hint(theme: Theme, key: String, label: String, modifier: Modifier = Modifier, color: ColorRole = ColorRole.MUTED) {
    // At least an action's height, so each hint is a comfortable touch target (INV-51).
    Row(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp), horizontalArrangement = Arrangement.spacedBy(theme.tight() / 2), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size((theme.metric(MetricRole.CAPTION) * 1.5f).dp).border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(color), CircleShape),
            contentAlignment = Alignment.Center) { Copy(key, theme, MetricRole.CAPTION, color, weight = 700, scale = 0.8f) }
        Copy(label, theme, MetricRole.CAPTION, color, maxLines = 1)
    }
}
