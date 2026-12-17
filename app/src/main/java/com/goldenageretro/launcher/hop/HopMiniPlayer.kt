/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.goldenageretro.launcher.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.edit
import com.goldenageretro.launcher.LocalReducedMotion
import com.goldenageretro.launcher.Page
import com.goldenageretro.launcher.ShellRouterState
import com.goldenageretro.launcher.rememberKeyboardShown
import com.goldenageretro.launcher.typewriter.LocalTypewriterController
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val Neon = Color(0xFF6DE4FF)
private val Glass = Brush.verticalGradient(listOf(Color(0xEA243C54), Color(0xEA071528)))

@Composable
internal fun Modifier.hopSearchAnchor(typing: Boolean): Modifier {
    val owner = LocalHopPlayer.current ?: return this
    DisposableEffect(owner) { onDispose { owner.searchBox = null } }
    LaunchedEffect(typing) { if (typing) owner.expanded = false }
    return onGloballyPositioned { owner.searchBox = it.boundsInWindow() }
}

internal data class PlayerBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = (right - left).coerceAtLeast(0)
    val height get() = (bottom - top).coerceAtLeast(0)
    fun place(x: Float, y: Float, w: Int, h: Int): IntOffset {
        fun at(f: Float, range: Int) = ((if (f.isFinite()) f.coerceIn(0f, 1f) else 0f) * range.coerceAtLeast(0)).roundToInt()
        return IntOffset(left + at(x, width - w), top + at(y, height - h))
    }
}

/** The activity and each dialog have distinct hosts. On devices that rotate in place the
 * configuration can arrive before the new layout, leaving a cached window size one turn behind.
 * Read both axes together from the measured host, including resizes with no orientation change.
 */
internal class PlayerViewport {
    var size by mutableStateOf(IntSize.Zero)
        private set

    fun resize(width: Int, height: Int) {
        size = IntSize(width.coerceAtLeast(0), height.coerceAtLeast(0))
    }

    fun bounds(left: Int, top: Int, right: Int, bottom: Int): PlayerBounds {
        val measured = size
        return PlayerBounds(left, top, measured.width - right, measured.height - bottom)
    }
}

@Composable
private fun rememberPlayerViewport(view: View): PlayerViewport {
    val viewport = remember(view) { PlayerViewport() }
    DisposableEffect(view, viewport) {
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            viewport.resize(right - left, bottom - top)
        }
        view.addOnLayoutChangeListener(listener)
        viewport.resize(view.width, view.height)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    return viewport
}

/** A full-screen dialog has a separate Android window. Anchor the popup to that window while it owns the screen. */
@Composable
internal fun HopDialogPlayer() {
    val player = LocalHopPlayer.current ?: return
    if (player.kept && !player.router.hopOpen) HopMiniPlayer(player, player.router)
}

/** Only the small interactive surface owns input. No system overlay permission or full-screen gesture layer. */
@Composable
internal fun HopMiniPlayer(player: HopPlayer, router: ShellRouterState) {
    val table = player.table ?: return
    val record = table.record ?: return
    val media = player.media ?: return
    val density = LocalDensity.current
    val host = LocalView.current
    val viewport = rememberPlayerViewport(host)
    val size = viewport.size
    if (size.width == 0 || size.height == 0) return
    val layout = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    val keyboard = LocalTypewriterController.current?.active == true || rememberKeyboardShown()
    val library = router.page == Page.LIBRARY && router.overlayFlags().none { it }
    val bbs = router.page == Page.BBS && router.overlayFlags().none { it }
    val margin = with(density) { 6.dp.roundToPx() }
    val button = with(density) { 48.dp.roundToPx() }
    val safe = viewport.bounds(
        margin + insets.getLeft(density, layout), margin + insets.getTop(density),
        margin + insets.getRight(density, layout),
        margin + insets.getBottom(density) + if (bbs) button * 2 else 0,
    )
    if (keyboard || safe.width < button || safe.height < button) {
        LaunchedEffect(Unit) { player.expanded = false }
        return
    }
    val context = LocalContext.current.applicationContext
    val display = host.display?.displayId ?: 0
    val pref = remember { context.getSharedPreferences("goldenage-hop", Context.MODE_PRIVATE) }
    val surface = when {
        router.discoverOpen -> "discover"
        router.randomOpen -> "random"
        bbs -> "bbs"
        else -> "shell"
    }
    val id = "mini-$display-${size.width > size.height}-$surface"
    var x by remember(id) { mutableFloatStateOf(pref.getFloat("$id-x", 1f)) }
    var y by remember(id) { mutableFloatStateOf(pref.getFloat("$id-y", if (router.randomOpen) 0.93f else 0.42f)) }
    val expanded = player.expanded
    var interaction by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(interaction, expanded, busy) {
        if (expanded && !busy) {
            delay(7500)
            player.expanded = false
        }
    }
    val anchor = player.searchBox?.takeIf { library && it.width >= button * 6 }
    val w = when {
        !expanded -> button
        anchor != null -> anchor.width.roundToInt().coerceAtMost(safe.width)
        else -> safe.width.coerceAtMost(button * 12)
    }
    val wide = w >= button * 8
    val h = if (!expanded) button else (if (wide) 2 else 3) * button
    val base = safe.place(x, y, w, h)
    val at = if (expanded && anchor != null) IntOffset(
        anchor.left.roundToInt().coerceIn(safe.left, (safe.right - w).coerceAtLeast(safe.left)),
        anchor.top.roundToInt().coerceIn(safe.top, (safe.bottom - h).coerceAtLeast(safe.top)),
    ) else base
    val offset = if (layout == androidx.compose.ui.unit.LayoutDirection.Rtl) IntOffset(at.x + w - size.width, at.y) else at
    Popup(
        alignment = Alignment.TopStart, offset = offset,
        onDismissRequest = { player.expanded = false },
        properties = PopupProperties(focusable = expanded, dismissOnBackPress = true, dismissOnClickOutside = expanded),
    ) {
        if (expanded) {
            ExpandedPlayer(
                player, table, media, record, with(density) { w.toDp() }, wide,
                onActive = { busy = it; interaction++ },
                open = { player.expanded = false; router.openHop() },
            )
        } else {
            val miniLabel = stringResource(R.string.hop_player_mini, record.track.title)
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(Glass).border(1.dp, Neon, CircleShape)
                    .pointerInput(safe, id, button) {
                        detectDragGestures(onDragEnd = {
                            pref.edit { putFloat("$id-x", x); putFloat("$id-y", y) }
                        }) { change, delta ->
                            change.consume()
                            x = (x + delta.x / (safe.width - button).coerceAtLeast(1)).coerceIn(0f, 1f)
                            y = (y + delta.y / (safe.height - button).coerceAtLeast(1)).coerceIn(0f, 1f)
                        }
                    }
                    .clickable { player.expanded = true }
                    .semantics { contentDescription = miniLabel },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(36.dp)) {
                    drawCircle(Color(0xFF08111D))
                    for (n in 1..3) drawCircle(Neon.copy(alpha = 0.38f), this.size.minDimension * (0.24f + n * 0.075f), style = Stroke(1.dp.toPx()))
                    drawCircle(if (player.audible) Neon else Color.LightGray, this.size.minDimension * 0.20f)
                    drawCircle(Color.Black, 2.dp.toPx())
                }
            }
        }
    }
}

@Composable
private fun ExpandedPlayer(
    owner: HopPlayer,
    deck: HopTurntable,
    media: HopMediaSession,
    record: HopNowPlaying,
    width: androidx.compose.ui.unit.Dp,
    wide: Boolean,
    onActive: (Boolean) -> Unit,
    open: () -> Unit,
) {
    var progress by remember(record.track.uri) { mutableFloatStateOf(0f) }
    LaunchedEffect(record.track.uri) {
        while (true) {
            if (owner.table !== deck || !owner.kept) break
            progress = (deck.playbackFrame(deck.engine.state()) / deck.totalFrames.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
            delay(300)
        }
    }
    val shape = RoundedCornerShape(18.dp)
    val reduced = LocalReducedMotion.current
    val title = record.info?.title ?: record.track.title
    val artist = record.info?.artist ?: record.track.artist
    val toggle = owner.audible
    val initial = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val focusedWindow = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(initial, focusedWindow) {
        if (focusedWindow) {
            input.requestInputMode(InputMode.Keyboard)
            repeat(10) {
                androidx.compose.runtime.withFrameNanos { }
                if (initial.requestFocus()) return@LaunchedEffect
            }
        }
    }
    val buttons: @Composable RowScope.() -> Unit = {
        PlayerKey("◀◀", stringResource(R.string.hop_player_prev)) { onActive(false); media.onPrevious() }
        PlayerKey(if (toggle) "Ⅱ" else "▶", if (toggle) stringResource(R.string.hop_player_pause) else stringResource(R.string.hop_player_play), Modifier.focusRequester(initial)) {
            onActive(false)
            if (toggle) media.onPause() else media.onPlay()
        }
        PlayerKey("▶▶", stringResource(R.string.hop_player_next)) { onActive(false); media.onNext() }
        PlayerKey("■", stringResource(R.string.hop_player_stop)) { onActive(false); media.onStop() }
    }
    Column(Modifier.width(width).onPreviewKeyEvent {
        onActive(false)
        false
    }.clip(shape).background(Glass).border(1.dp, Neon.copy(alpha = 0.72f), shape)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            val cover = record.info?.coverFor(deck.settings.deckMode)
            if (cover != null && width >= 240.dp) Image(cover, stringResource(R.string.hop_player_open), Modifier.size(48.dp).clickable(onClick = open).padding(6.dp).clip(RoundedCornerShape(7.dp)))
            BasicText(
                listOf(title, artist).filter { it.isNotBlank() }.joinToString("   •   "),
                Modifier.weight(1f).clickable(onClick = open).padding(horizontal = 8.dp)
                    .then(if (reduced) Modifier.horizontalScroll(rememberScrollState()) else Modifier.basicMarquee(iterations = Int.MAX_VALUE)),
                maxLines = 1, style = TextStyle(color = Neon, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            )
            if (wide) buttons()
            PlayerKey("−", stringResource(R.string.hop_player_hide)) { owner.expanded = false }
            PlayerKey("×", stringResource(R.string.hop_player_close)) { owner.stop() }
        }
        if (!wide) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceEvenly) {
                buttons()
            }
        }
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayerSlider(stringResource(R.string.hop_player_seek), progress, Modifier.weight(2f), onActive, deck::seekFromPlayer)
            PlayerSlider(stringResource(R.string.hop_player_volume), deck.playerVolume, Modifier.weight(1f), onActive, deck::adjustPlayerVolume)
        }
    }
}

@Composable
private fun PlayerKey(glyph: String, label: String, modifier: Modifier = Modifier, press: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.size(48.dp).onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, Neon, CircleShape) else Modifier)
        .clickable(role = Role.Button, onClick = press).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        BasicText(glyph, style = TextStyle(color = Neon, fontSize = 17.sp, fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun PlayerSlider(label: String, value: Float, modifier: Modifier, active: (Boolean) -> Unit, set: (Float) -> Unit) {
    val currentSet by rememberUpdatedState(set)
    var moving by remember { mutableStateOf<Float?>(null) }
    val fraction = moving ?: value
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BasicText(label, style = TextStyle(color = Color.White, fontSize = 11.sp))
        Canvas(
            Modifier.weight(1f).height(48.dp).padding(horizontal = 8.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                    setProgress { currentSet(it.coerceIn(0f, 1f)); true }
                }
                .pointerInput(Unit) {
                    detectTapGestures { active(false); currentSet((it.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)) }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { active(true) },
                        onDragCancel = { moving = null; active(false) },
                        onDragEnd = { moving?.let(currentSet); moving = null; active(false) },
                    ) { event, _ ->
                        event.consume()
                        moving = (event.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
                },
        ) {
            val p = Offset(size.width * fraction, center.y)
            drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, center.y), Offset(size.width, center.y), 3.dp.toPx())
            drawLine(Neon, Offset(0f, center.y), p, 3.dp.toPx())
            drawCircle(Neon, 5.dp.toPx(), p)
        }
    }
}
