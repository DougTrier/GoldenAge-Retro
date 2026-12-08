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
import android.content.res.Resources
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsFailure
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsStatus
import com.goldenageretro.persistence.ReelSystemsView
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The polished chrome every edge of the cabinet is made of: bright and dark bands, as chrome reflects a room. */
internal fun chrome(theme: Theme, horizontal: Boolean = false): Brush {
    val light = theme.ink(ColorRole.CHROME)
    val dark = theme.ink(ColorRole.CHROME_SHADE)
    val bands = listOf(0f to light, 0.38f to dark, 0.52f to light, 0.7f to lerp(light, dark, 0.45f), 1f to dark)
    return if (horizontal) Brush.horizontalGradient(*bands.toTypedArray())
    else Brush.verticalGradient(*bands.toTypedArray())
}

/** The cabinet: a chrome bezel around the painted body, lit from above. */
@Composable
internal fun Cabinet(theme: Theme, modifier: Modifier, content: @Composable () -> Unit) {
    val outer = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp, bottomStart = 14.dp, bottomEnd = 14.dp)
    val inner = RoundedCornerShape(topStart = 31.dp, topEnd = 31.dp, bottomStart = 10.dp, bottomEnd = 10.dp)
    val body = theme.ink(ColorRole.CABINET)
    Column(modifier.background(chrome(theme), outer).padding(6.dp)
        .background(Brush.verticalGradient(listOf(lerp(body, Color.White, 0.1f), body, lerp(body, Color.Black,
            0.4f))), inner)
        .border(1.dp, lerp(body, Color.Black, 0.5f), inner)
        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** A short message on the cabinet, in gold on the paint. */
@Composable
internal fun Notice(theme: Theme, text: String) =
    Copy(text, theme, MetricRole.CAPTION, ColorRole.TRIM, centred = true)

/** The reel window: four drums behind glass in a chrome frame, the payline arrows between them. */
@Composable
internal fun ReelBank(theme: Theme, drums: Map<Reel, Drum>, narrow: Boolean, modifier: Modifier) {
    val frame = RoundedCornerShape(10.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Reel.entries.forEach { reel ->
                Box(Modifier.weight(weight(reel)), contentAlignment = Alignment.Center) {
                    Copy(stringResource(reelName(reel)).uppercase(), theme, MetricRole.CAPTION, ColorRole.TRIM,
                        weight = 700, maxLines = 1, centred = true, scale = 0.85f)
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(chrome(theme), frame).padding(5.dp)
            .background(Color.Black, RoundedCornerShape(6.dp)).padding(4.dp)
            .drawWithContent {
                drawContent()
                // The glass: a soft diagonal glare across the whole window.
                drawRect(Brush.linearGradient(0f to Color.Transparent, 0.42f to Color.White.copy(alpha = 0.10f),
                    0.5f to Color.White.copy(alpha = 0.16f), 0.58f to Color.Transparent,
                    start = Offset.Zero, end = Offset(size.width, size.height)))
            }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Reel.entries.forEach { reel ->
                ReelDrum(theme, drums.getValue(reel), stringResource(reelName(reel)), narrow,
                    Modifier.weight(weight(reel)),
                    game = reel == Reel.Title)
            }
        }
    }
}

internal fun weight(reel: Reel) = if (reel == Reel.Title) 1.6f else 1f

/**
 * One reel drum: its rows drawn round a turning cylinder in the reel's paper and ink, shaded at the top and bottom,
 * streaked while it spins fast. A screen reader hears the reel's name and the value on the payline.
 */
@Composable
internal fun ReelDrum(theme: Theme, drum: Drum, name: String, narrow: Boolean, modifier: Modifier,
    painted: Boolean = false, game: Boolean = false) {
    val measurer = rememberTextMeasurer()
    val paper = theme.ink(ColorRole.REEL)
    val ink = theme.ink(ColorRole.REEL_TEXT)
    val type = theme.typography(TypeRole.BODY).copy(weight = 700)
    val body = TextStyle(color = ink, fontSize = theme.metric(MetricRole.BODY).sp, fontFamily = fontFamily(type),
        fontWeight = FontWeight(type.weight), textAlign = TextAlign.Center)
    val caption = body.copy(fontSize = theme.metric(MetricRole.CAPTION).sp)
    val trim = theme.ink(ColorRole.TRIM)
    val badge = theme.ink(ColorRole.LEVER)
    val lit = theme.ink(ColorRole.REEL)
    val payline = theme.ink(ColorRole.PAYLINE)
    val night = theme.ink(ColorRole.NIGHT)
    val neon = theme.ink(ColorRole.NEON)
    // 1980s chrome for a landed title: sky over a hard horizon, then sunset gold into pink, like the belly's logo.
    val chromeTop = theme.ink(ColorRole.FOCUS)
    val chromeLow = theme.ink(ColorRole.BULB)
    val glow = theme.ink(ColorRole.BULB)
    val onBadge = theme.ink(ColorRole.REEL)
    val landedSymbolPaint = remember { Paint() }
    var last by remember { mutableStateOf(drum.position.value) }
    /**
     * One row with art: a symbol (larger and glowing on the payline once landed, its name beneath), or a badge with the
     * short name on it. It turns with the drum like any row.
     */
    fun DrawScope.rowArt(look: RowArt, centreY: Float, squash: Float, landed: Boolean, fade: Float) {
        scale(1f, squash, Offset(size.width / 2, centreY)) {
            val badge = look.badge
            val symbol = look.symbol
            if (badge != null) {
                val w = size.width * if (landed) 0.96f else 0.88f
                val h = w * badge.height / badge.width
                val at = Offset((size.width - w) / 2, centreY - h / 2)
                if (landed) drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.55f), Color.Transparent),
                    Offset(size.width / 2, centreY), w * 0.62f), w * 0.62f, Offset(size.width / 2, centreY),
                        alpha = fade)
                drawImage(badge, dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()), alpha = fade,
                        filterQuality = FilterQuality.Medium)
                if (landed) {
                    val room = (size.width * 0.74f).toInt()
                    val natural = measurer.measure(look.caption, caption, maxLines = 1, softWrap = false)
                    val style = if (natural.size.width <= room) caption else caption.copy(
                        fontSize = caption.fontSize * maxOf(0.6f, room.toFloat() / natural.size.width))
                    val label = measurer.measure(look.caption, style, TextOverflow.Ellipsis, maxLines = 1,
                        constraints = Constraints(maxWidth = room))
                    drawText(label, color = onBadge, alpha = fade,
                        topLeft = Offset((size.width - label.size.width) / 2, centreY - label.size.height / 2f))
                }
            } else if (symbol != null) {
                val artSide = minOf(size.width * 0.6f, size.height * 0.33f)
                val middle = Offset(size.width / 2, centreY)
                val label = if (landed && look.caption.isNotEmpty())
                    measurer.measure(look.caption, caption, maxLines = 1, softWrap = false) else null
                val pad = Offset(5.dp.toPx(), 1.dp.toPx())
                val plate = if (label == null) Size.Zero else Size(label.size.width + pad.x * 2,
                    label.size.height + pad.y * 2)
                // Fit the symbol and padded caption together between the halfway points to the adjacent rows.
                val rowHeight = size.height * DrumGeometry.offset(0.5f)
                val labelScale = if (label == null) 0f else
                    minOf(1f, rowHeight * 0.45f / plate.height, size.width * 0.92f / plate.width)
                val gap = if (label == null) 0f else minOf(1.dp.toPx(), rowHeight * 0.05f)
                val captionHeight = plate.height * labelScale
                val belowSymbol = gap + captionHeight
                val side = if (label == null) artSide else minOf(artSide, rowHeight - belowSymbol)
                val symbolY = centreY - belowSymbol / 2
                if (landed) drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.6f), Color.Transparent), middle,
                    artSide * 0.8f), artSide * 0.8f, middle, alpha = fade)
                fun DrawScope.drawSymbol() {
                    val at = IntOffset((middle.x - side / 2).roundToInt(), (symbolY - side / 2).roundToInt())
                    drawImage(symbol, dstOffset = at, dstSize = IntSize(side.roundToInt(), side.roundToInt()),
                        alpha = fade, filterQuality = FilterQuality.Medium)
                    if (label != null) {
                        val plateCenter = Offset(middle.x, symbolY + side / 2 + gap + captionHeight / 2)
                        scale(labelScale, labelScale, plateCenter) {
                            val plateTopLeft = plateCenter - Offset(plate.width / 2, plate.height / 2)
                            drawRoundRect(paper.copy(alpha = 0.94f), plateTopLeft, plate, CornerRadius(5.dp.toPx()))
                            drawText(label, color = ink, alpha = fade, topLeft = plateTopLeft + pad)
                        }
                    }
                }
                if (landed) {
                    // Adjacent sprites keep their own draw operations when the stopped caption changes.
                    val band = Rect(0f, centreY - rowHeight / 2, size.width, centreY + rowHeight / 2)
                    clipRect(band.left, band.top, band.right, band.bottom) {
                        drawContext.canvas.withSaveLayer(band, landedSymbolPaint) { drawSymbol() }
                    }
                } else {
                    drawSymbol()
                }
            }
        }
    }
    val shown = if (drum.rolling) "" else drum.shown
    // Each row's text, measured once per size: the payline row whole, at the body size when every word fits, else the
    // caption size on up to three lines; the rows above and below one caption line, so they never crowd the payline.
    val layouts = remember(theme) { HashMap<String, TextLayoutResult>() }
    fun measured(text: String, payline: Boolean, width: Int): TextLayoutResult {
        if (layouts.size > LAYOUT_CACHE) layouts.clear()
        return layouts.getOrPut("$payline|$width|$text") {
            val bounds = Constraints(maxWidth = width)
            if (!payline) return@getOrPut measurer.measure(text, caption, TextOverflow.Ellipsis, softWrap = false,
                maxLines = 1, constraints = bounds)
            val big = measurer.measure(text, body, constraints = bounds, maxLines = BODY_LINES + 1)
            val wordsFit = text.split(' ').all { measurer.measure(it, body).size.width <= width }
            if (wordsFit && big.lineCount <= BODY_LINES) big
            else measurer.measure(text, caption, TextOverflow.Ellipsis, maxLines = LONG_LINES, constraints = bounds)
        }
    }
    Canvas(modifier.then(if (painted) Modifier else Modifier.height(if (narrow) 104.dp else 116.dp)).clipToBounds()
        .semantics { contentDescription = if (shown.isEmpty()) name else "$name: $shown" }) {
        if (!painted) drawRect(paper)
        val position = drum.position.value
        val speed = kotlin.math.abs(position - last)
        last = position
        val width = (size.width - 8.dp.toPx()).toInt().coerceAtLeast(1)
        val first = kotlin.math.floor(position).toInt() - 2
        for (index in first..first + 4) {
            val raw = drum.strip.rows.getOrNull(index) ?: continue
            val text = if ((drum.rolling || index != drum.strip.landing) && drum.centerOnly?.invoke(raw) == true)
                ReelFiller.standIn(index) else raw
            val p = position - index
            if (text.isEmpty() || !DrumGeometry.visible(p)) continue
            val centreY = size.height / 2 + DrumGeometry.offset(p) * size.height / 2
            val squash = DrumGeometry.scale(p)
            if (drum.look != null && text != REST_SYMBOL) {
                drum.look?.invoke(text)?.let { look ->
                    rowArt(look, centreY, squash, landed = !drum.rolling && index == drum.strip.landing,
                        fade = if (painted) squash * squash else 1f)
                    continue
                }
            }
            // Missing decoration art must not become a metadata label; the real center retains its fallback.
            if ((drum.rolling || index != drum.strip.landing) && text != REST_SYMBOL) continue
            val layout = measured(text, payline = !drum.rolling && kotlin.math.abs(p) < 0.5f, width = width)
            val topLeft = Offset((size.width - layout.size.width) / 2, centreY - layout.size.height / 2f)
            val cover = drum.cover
            if (game && cover != null && index == drum.strip.landing) {
                // The landed game's own cover, framed in gold, turning in with the drum.
                val fit = minOf(size.width * 0.84f / cover.width, size.height * 0.64f / cover.height)
                val w = cover.width * fit
                val h = cover.height * fit
                scale(1f, squash, Offset(size.width / 2, centreY)) {
                    val at = Offset((size.width - w) / 2, centreY - h / 2)
                    drawRect(Color.Black.copy(alpha = 0.35f), at + Offset(0f, 3.dp.toPx()), Size(w, h))
                    drawImage(cover, dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
                        dstSize = IntSize(w.roundToInt(), h.roundToInt()))
                    drawRect(trim, at, Size(w, h), style = Stroke(2.dp.toPx()))
                }
                continue
            }
            if (game && !drum.rolling && index == drum.strip.landing && text != REST_SYMBOL) {
                // No cover: the title in chrome lettering on a night badge with a neon rim.
                val pad = Offset(6.dp.toPx(), 4.dp.toPx())
                val box = Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2)
                drawRoundRect(night, topLeft - pad, box, CornerRadius(8.dp.toPx()))
                drawRoundRect(neon, topLeft - pad, box, CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx()))
                val line = layout.size.height.toFloat() / layout.lineCount
                val shine = Brush.verticalGradient(0f to Color.White, 0.44f to chromeTop, 0.5f to lerp(chromeTop,
                    night, 0.5f),
                    0.56f to chromeLow, 1f to neon, startY = 0f, endY = line, tileMode = TileMode.Repeated)
                drawText(layout, brush = shine, topLeft = topLeft)
                continue
            }
            if (!drum.rolling && index == drum.strip.landing && text != REST_SYMBOL) {
                // The landed value lights up on the payline as a badge, as a winning line does.
                val pad = Offset(6.dp.toPx(), 3.dp.toPx())
                drawRoundRect(lerp(badge, Color.Black, 0.4f), topLeft - pad + Offset(0f, 2.dp.toPx()),
                    Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2), CornerRadius(10.dp.toPx()))
                drawRoundRect(Brush.verticalGradient(listOf(lerp(badge, Color.White, 0.25f), badge), topLeft.y - pad.y,
                    topLeft.y + layout.size.height + pad.y), topLeft - pad,
                    Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2), CornerRadius(10.dp.toPx()))
                drawText(layout, color = lit, topLeft = topLeft)
                continue
            }
            // Fast rows streak: faint copies trail the row in the direction it turns.
            val streaks = if (speed > 0.12f) 2 else 0
            for (streak in streaks downTo 0) {
                val trail = streak * speed * size.height * 0.12f
                // On a painted drum a row dims as it turns away, the way the paint's own shading darkens.
                val turn = if (painted) squash * squash else 1f
                scale(1f, squash, Offset(size.width / 2, centreY)) {
                    drawText(layout, topLeft = topLeft - Offset(0f, trail),
                        alpha = (if (streak == 0) 1f else 0.22f) * turn)
                }
            }
        }
        // The drum's curve: dark where it turns away at the top and bottom, a soft highlight across its middle. A
        // painted drum already has its curve, so the rows only fade into it.
        if (painted) return@Canvas
        drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.62f), 0.24f to Color.Transparent,
            0.76f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.62f)))
        drawRect(Brush.verticalGradient(0.3f to Color.Transparent, 0.44f to Color.White.copy(alpha = 0.16f),
            0.56f to Color.Transparent))
        drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.07f to Color.Transparent,
            0.93f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.25f)))
        // The payline's arrows, pointing in from both sides of the drum.
        val y = size.height / 2
        val point = 7.dp.toPx()
        drawPath(Path().apply { moveTo(0f, y - point); lineTo(point, y); lineTo(0f, y + point); close() }, payline)
        drawPath(Path().apply { moveTo(size.width, y - point); lineTo(size.width - point, y)
        lineTo(size.width, y + point); close() },
            payline)
    }
}

/** What a reel shows on its payline before the first pull. */
internal const val REST_SYMBOL = "★"

/**
 * A cabinet push-button: a domed [fill] with [text] on it that presses down when touched, lit like a lamp when [lit],
 * ringed in the focus colour for a controller. Its touch and focus target stays at least the action height (INV-51).
 */
@Composable
internal fun CabinetButton(label: String, theme: Theme, fill: ColorRole, text: ColorRole, modifier: Modifier = Modifier,
    big: Boolean = false, compact: Boolean = false, lit: Boolean = false, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val presses = remember { MutableInteractionSource() }
    val pressed by presses.collectIsPressedAsState()
    val colour = theme.ink(fill)
    val shape = RoundedCornerShape(if (compact) 10.dp else 14.dp)
    val touch = theme.metric(MetricRole.ACTION).dp
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(modifier.defaultMinSize(minWidth = touch, minHeight = touch)
        .onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = presses, indication = null, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Box(Modifier.offset { IntOffset(0, if (pressed) 2.dp.roundToPx() else 0) }
            .then(if (lit) Modifier.drawBehind {
                drawRoundRect(colour.copy(alpha = 0.45f), Offset(-6.dp.toPx(), -6.dp.toPx()),
                    Size(size.width + 12.dp.toPx(), size.height + 12.dp.toPx()), CornerRadius(18.dp.toPx()))
            } else Modifier)
            .background(lerp(colour, Color.Black, 0.45f), shape)
            .padding(bottom = if (pressed) 1.dp else 3.dp)
            .background(Brush.verticalGradient(listOf(lerp(colour, Color.White, 0.35f), colour, lerp(colour,
                Color.Black, 0.18f))),
                shape)
            .border(if (focused) theme.metric(MetricRole.OUTLINE).dp * 1.5f else 1.dp,
                if (focused) theme.ink(ColorRole.FOCUS) else lerp(colour, Color.Black, 0.35f), shape)
            .padding(horizontal = if (big) 26.dp else if (compact) 14.dp else 18.dp,
                vertical = if (big) 10.dp else if (compact) 5.dp else 8.dp),
            contentAlignment = Alignment.Center) {
            BasicText(label.uppercase(), style = TextStyle(color = theme.ink(text),
                fontSize =
                    theme.metric(if (compact) MetricRole.CAPTION else MetricRole.BODY).sp * if (big) 1.1f else 1f,
                fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight), letterSpacing = 1.sp),
                    maxLines = 1)
        }
    }
}

/**
 * The cabinet's handle: a chrome arm with a red knob beside the machine. Tapped, or dragged down past
 * [HANDLE_PULLS_AT] of its travel, it pulls; it snaps back up with a spring, as a real one does. A screen reader
 * hears it
 * as the Spin button.
 */
@Composable
internal fun Handle(theme: Theme, pull: Animatable<Float, AnimationVector1D>, enabled: Boolean, narrow: Boolean,
    onPull: () -> Unit) {
    val scope = rememberCoroutineScope()
    val spin = stringResource(R.string.reel_spin)
    val knob = theme.ink(ColorRole.LEVER)
    var focused by remember { mutableStateOf(false) }
    val focus = theme.ink(ColorRole.FOCUS)
    val width = if (narrow) 40.dp else 54.dp
    Box(Modifier.padding(top = 56.dp).width(width).height(if (narrow) 180.dp else 210.dp)
        .onFocusChanged { focused = it.isFocused }
        .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button,
            onClickLabel = spin, onClick = onPull)
        .semantics { contentDescription = spin }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectVerticalDragGestures(
                onDragEnd = { if (pull.value >= HANDLE_PULLS_AT) onPull() else scope.launch { pull.animateTo(0f,
                    spring()) } },
                onDragCancel = { scope.launch { pull.animateTo(0f, spring()) } },
            ) { change, dragged ->
                change.consume()
                scope.launch { pull.snapTo((pull.value + dragged / (size.height * HANDLE_TRAVEL)).coerceIn(0f, 1f)) }
            }
        }
        .drawBehind {
            val radius = size.width * 0.36f
            val mount = Offset(size.width / 2, size.height * 0.78f)
            val top = radius + 2.dp.toPx()
            val knobAt = Offset(size.width / 2, top + pull.value * size.height * HANDLE_TRAVEL)
            // The mount on the cabinet's side, then the chrome arm from it to the knob.
            drawRoundRect(chrome(theme, horizontal = true), Offset(size.width * 0.18f, mount.y - 14.dp.toPx()),
                Size(size.width * 0.64f, 30.dp.toPx()), CornerRadius(6.dp.toPx()))
            val arm = 7.dp.toPx()
            drawRect(chrome(theme, horizontal = true), Offset(size.width / 2 - arm / 2, knobAt.y),
                Size(arm, (mount.y - knobAt.y).coerceAtLeast(0f)))
            drawCircle(Brush.radialGradient(listOf(lerp(knob, Color.White, 0.55f), knob, lerp(knob, Color.Black,
                0.45f)),
                knobAt + Offset(-radius * 0.35f, -radius * 0.35f), radius * 1.4f), radius, knobAt)
            drawCircle(Color.White.copy(alpha = 0.75f), radius * 0.22f, knobAt + Offset(-radius * 0.38f,
                -radius * 0.4f))
            if (focused) drawCircle(focus, radius + 3.dp.toPx(), knobAt,
                style = Stroke(theme.metric(MetricRole.OUTLINE).dp.toPx()))
        })
}

/**
 * The marquee (Doug's target, October 15, 2026): the GoldenAge Retro title over a synthwave sunset with palms and a
 * glowing grid, the machine's motto beneath, in a neon-edged glass.
 */
@Composable
internal fun Marquee(theme: Theme, narrow: Boolean) {
    val neon = theme.ink(ColorRole.NEON)
    val name = stringResource(R.string.reel_title)
    val motto = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(Modifier.fillMaxWidth().height(if (narrow) 62.dp else 72.dp)
        .background(chrome(theme), RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 6.dp,
            bottomEnd = 6.dp))
        .padding(3.dp)
        .clip(RoundedCornerShape(topStart = 19.dp, topEnd = 19.dp, bottomStart = 4.dp, bottomEnd = 4.dp))
        .drawBehind {
            synthwave(theme, horizon = size.height * 0.7f, sunX = size.width * 0.17f, palms = listOf(0.04f to 1f,
                0.31f to -1f))
            drawRect(neon, style = Stroke(2.dp.toPx()))
        }
        .semantics { heading(); contentDescription = name },
        // The title stands to the right of the sunset, as on the target's marquee.
        contentAlignment = if (narrow) Alignment.Center else Alignment.CenterEnd) {
        Column(Modifier.padding(end = if (narrow) 0.dp else 18.dp).clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally) {
            BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = if (narrow) 0.7f else 1f)
            BasicText(stringResource(R.string.reel_motto).uppercase(),
                style = TextStyle(color = theme.ink(ColorRole.FOCUS),
                fontSize = theme.metric(MetricRole.CAPTION).sp * if (narrow) 0.8f else 0.9f,
                    fontFamily = fontFamily(motto),
                fontWeight = FontWeight(motto.weight), letterSpacing = 2.sp,
                shadow = Shadow(theme.ink(ColorRole.FOCUS), Offset.Zero, 10f)), maxLines = 1)
        }
    }
}

/**
 * A synthwave picture: the sky from night through the neon's glow to the sun's colour at [horizon], a sun setting at
 * [sunX] cut by sky-coloured bands, a city skyline against it, a glowing grid running to the horizon, and neon palms at
 * the given shares of the width, each leaning one way or the other.
 */
internal fun DrawScope.synthwave(theme: Theme, horizon: Float, sunX: Float, palms: List<Pair<Float, Float>>) {
    val night = theme.ink(ColorRole.NIGHT)
    val neon = theme.ink(ColorRole.NEON)
    val sun = theme.ink(ColorRole.BULB)
    val red = theme.ink(ColorRole.PAYLINE)
    val glow = lerp(night, neon, 0.5f)
    val low = lerp(neon, sun, 0.3f)
    fun sky(at: Float): Color = if (at < 0.55f) lerp(night, glow, at / 0.55f) else lerp(glow, low, (at - 0.55f) / 0.45f)
    drawRect(night)
    drawRect(Brush.verticalGradient(0f to night, 0.55f to glow, 1f to low, endY = horizon), size = Size(size.width,
        horizon))
    val radius = horizon * 0.62f
    drawCircle(Brush.verticalGradient(listOf(sun, lerp(sun, red, 0.7f)), horizon - radius, horizon), radius,
        Offset(sunX, horizon))
    repeat(5) { band ->
        val y = horizon - radius * (0.1f + band * 0.12f)
        val thick = radius * (0.075f - band * 0.012f)
        drawRect(sky(y / horizon), Offset(sunX - radius, y - thick / 2), Size(radius * 2, thick))
    }
    val city = lerp(night, Color.Black, 0.35f)
    val block = size.width / SKYLINE.size
    SKYLINE.forEachIndexed { index, rise ->
        val tall = rise * horizon * 0.6f
        drawRect(city, Offset(index * block, horizon - tall), Size(block * 0.86f, tall))
    }
    drawRect(night, Offset(0f, horizon), Size(size.width, size.height - horizon))
    val line = neon.copy(alpha = 0.55f)
    val width = 1.dp.toPx()
    for (row in 1..4) {
        val y = horizon + (size.height - horizon) * (row / 4f) * (row / 4f)
        drawLine(line, Offset(0f, y), Offset(size.width, y), width)
    }
    for (column in -12..12) {
        drawLine(line, Offset(size.width / 2 + column * size.width * 0.03f, horizon),
            Offset(size.width / 2 + column * size.width * 0.12f, size.height), width)
    }
    drawLine(neon, Offset(0f, horizon), Offset(size.width, horizon), 1.5.dp.toPx())
    palms.forEach { (at, lean) -> palm(Offset(size.width * at, horizon + 2.dp.toPx()), horizon * 0.9f,
        theme.ink(ColorRole.FOCUS), lean) }
}

/** The skyline's buildings, left to right, as a share of the picture's sky. */
internal val SKYLINE = floatArrayOf(0.12f, 0.2f, 0.15f, 0.3f, 0.18f, 0.24f, 0.14f, 0.34f, 0.2f, 0.16f, 0.28f, 0.13f,
    0.22f, 0.32f, 0.17f, 0.25f, 0.12f, 0.3f, 0.19f, 0.14f, 0.26f, 0.15f, 0.21f, 0.33f)

/** A neon palm [tall] high from [base], leaning by [lean]: a curved trunk and drooping fronds, glowing. */
internal fun DrawScope.palm(base: Offset, tall: Float, colour: Color, lean: Float) {
    val top = base + Offset(lean * tall * 0.18f, -tall)
    val path = Path().apply {
        moveTo(base.x, base.y)
        quadraticTo(base.x - lean * tall * 0.04f, base.y - tall * 0.55f, top.x, top.y)
        listOf(-1f, -0.6f, -0.25f, 0.25f, 0.6f, 1f).forEach { reach ->
            moveTo(top.x, top.y)
            quadraticTo(top.x + reach * tall * 0.22f, top.y - tall * 0.16f,
                top.x + reach * tall * 0.42f, top.y + tall * (0.06f + 0.16f * kotlin.math.abs(reach)))
        }
    }
    drawPath(path, colour.copy(alpha = 0.3f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, colour, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
}

/** A five-pointed star of radius [r] at [centre]. */
internal fun DrawScope.star(centre: Offset, r: Float, colour: Color) {
    val path = Path()
    repeat(10) { point ->
        val angle = -Math.PI / 2 + Math.PI * point / 5
        val reach = if (point % 2 == 0) r else r * 0.45f
        val at = centre + Offset((reach * kotlin.math.cos(angle)).toFloat(), (reach * kotlin.math.sin(angle)).toFloat())
        if (point == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
    }
    path.close()
    drawPath(path, colour)
}

/**
 * The side panel's motto, Spin, Discover, Play, Repeat, in neon down a dark glass. At rest every word is lit; while the
 * reels turn the light steps from word to word, one step every [MarqueeLights.STEP_MS], never three flashes a second
 * (INV-573). With Reduce motion it never moves.
 */
@Composable
internal fun SidePanel(theme: Theme, chasing: Boolean, modifier: Modifier) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(chasing) {
        if (!chasing) return@LaunchedEffect
        while (true) { delay(MarqueeLights.STEP_MS); step++ }
    }
    val neon = theme.ink(ColorRole.NEON)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val words = listOf(R.string.reel_side_spin, R.string.reel_side_discover, R.string.reel_side_play,
        R.string.reel_side_repeat)
    Column(modifier.background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
        .background(theme.ink(ColorRole.NIGHT), RoundedCornerShape(6.dp)).padding(vertical = 8.dp, horizontal = 4.dp)
        .clearAndSetSemantics { }, verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally) {
        words.forEachIndexed { index, word ->
            val lit = MarqueeLights.lit(index, step, chasing)
            BasicText(stringResource(word).uppercase(),
                style = TextStyle(color = neon.copy(alpha = if (lit) 1f else 0.3f),
                fontSize = theme.metric(MetricRole.CAPTION).sp, fontFamily = fontFamily(type),
                    fontWeight = FontWeight(type.weight),
                shadow = if (lit) Shadow(neon, Offset.Zero, 14f) else null), maxLines = 1)
            if (index < words.lastIndex) Box(Modifier.size(4.dp).background(neon.copy(alpha = 0.6f), CircleShape))
        }
    }
}

/**
 * The belly glass under the reels (Doug's target, October 15, 2026): "Nostalgia Jackpot" in 1980s chrome lettering
 * between neon stripes and stars; beside it the tray, where the landed game's cartridge drops as the prize.
 */
@Composable
internal fun BellyGlass(theme: Theme, art: GameArt, prize: ReelGame?, motion: Boolean, narrow: Boolean) {
    val neon = theme.ink(ColorRole.NEON)
    val cyan = theme.ink(ColorRole.FOCUS)
    val gold = theme.ink(ColorRole.BULB)
    val red = theme.ink(ColorRole.LEVER)
    val night = theme.ink(ColorRole.NIGHT)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    // 1980s chrome: sky above a hard horizon, then sunset gold into red.
    val letters = Brush.verticalGradient(0f to Color.White, 0.42f to cyan, 0.5f to night, 0.53f to gold, 1f to red)
    val sign = TextStyle(brush = letters, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
        fontStyle = FontStyle.Italic, fontSize = (theme.metric(MetricRole.HEAD) * if (narrow) 0.85f else 1.05f).sp,
        letterSpacing = 2.sp, lineHeight = (theme.metric(MetricRole.HEAD) * 1.02f).sp,
        shadow = Shadow(neon, Offset(0f, 3f), 8f), textAlign = TextAlign.Center)
    Row(Modifier.fillMaxWidth().height(if (narrow) 58.dp else 62.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
            .background(night, RoundedCornerShape(6.dp)).clipToBounds().drawBehind {
                // Neon stripes running out from the sign to both edges, and a star at each end of the lettering.
                listOf(neon, cyan, neon).forEachIndexed { line, colour ->
                    val y = size.height * (0.36f + line * 0.14f)
                    val stroke = 2.dp.toPx()
                    drawLine(colour.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width * 0.24f, y), stroke * 3)
                    drawLine(colour, Offset(0f, y), Offset(size.width * 0.24f, y), stroke)
                    drawLine(colour.copy(alpha = 0.3f), Offset(size.width * 0.76f, y), Offset(size.width, y),
                        stroke * 3)
                    drawLine(colour, Offset(size.width * 0.76f, y), Offset(size.width, y), stroke)
                }
                val r = size.height * 0.2f
                listOf(0.2f, 0.8f).forEach { at ->
                    star(Offset(size.width * at, size.height / 2), r * 1.15f, gold)
                    star(Offset(size.width * at, size.height / 2), r * 0.7f, red)
                }
            }, contentAlignment = Alignment.Center) {
            // Each line carries its own chrome, sky above the horizon and sunset below, as 1980s lettering does.
            Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(stringResource(R.string.reel_belly_first).uppercase(), style = sign, maxLines = 1)
                BasicText(stringResource(R.string.reel_belly_second).uppercase(), style = sign, maxLines = 1)
            }
        }
        PrizeTray(theme, art, prize, motion, Modifier.width(if (narrow) 104.dp else 132.dp).fillMaxHeight())
    }
}

/**
 * The prize tray: a chrome-lipped well where the landed game's own cartridge or disc drops and settles, its cover on
 * the
 * label. It empties when the next spin starts.
 */
@Composable
internal fun PrizeTray(theme: Theme, art: GameArt, prize: ReelGame?, motion: Boolean, modifier: Modifier) {
    val well = lerp(theme.ink(ColorRole.CABINET), Color.Black, 0.75f)
    Box(modifier.background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
        .background(Brush.verticalGradient(listOf(Color.Black, well)), RoundedCornerShape(6.dp)).clipToBounds(),
        contentAlignment = Alignment.BottomCenter) {
        if (prize != null) key(prize.id) { Prize(theme, art, prize, motion) }
    }
}

/** Where a disc's printed label sits: its centre and inner and outer radii, as shares of the image's width. */
