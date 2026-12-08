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

internal class DiscLabel(val cx: Float, val cy: Float, val inner: Float, val outer: Float)

/**
 * A game's prize media (Doug's art, baseline 678): its picture, its width over its height, and where its label sits:
 * a cartridge's label rectangle or a disc's label ring, as shares of the picture.
 */
internal class PrizeMedia(@DrawableRes val image: Int, val aspect: Float, val label: Rect? = null,
    val disc: DiscLabel? = null) {
    /** Where a cartridge prints the game's name when it has no cover: its label (INV-769). */
    fun titleArea(): Rect? = label

    /**
     * Where a disc with no cover gets its name: written across its face the way a blank CD-R was marked by hand (Doug,
     * 2026-11-03: "lets try it in the form of how we use to mark CDs with a marker"; INV-775). The face is a light ring
     * from the hub to the rim in the theme's reel paper, so the dark ink reads on a silver, blue or black disc alike
     * (Doug: "the contrast difference between the CD color and the text color"). The name runs in straight rows, up to
     * two above the hub and two below, as wide as the disc allows at each row. Rim-arc lettering (INV-773) read too
     * small and too faint on the Thor ("still not readable to me").
     */
    fun discFace(): DiscFace? = disc?.let { d ->
        DiscFace(edge = minOf(d.cx, 1f - d.cx, d.cy, 1f - d.cy) * 0.97f, hub = d.inner * 1.08f)
    }
}

/**
 * A disc's printable face and its marker rows, as shares of the picture's width (INV-775): [edge] is the radius of its
 * rim, [hub] the radius it leaves clear round the centre.
 */
internal class DiscFace(val edge: Float, val hub: Float) {
    /**
     * The rows a name may be written in at [lineHeight], top to bottom, each as its offset from the disc's centre (the
     * row's middle) and its width: up to two above the hub and two below, each kept inside the rim where it is
     * narrowest
     * with a margin, and none narrower than a fifth of the disc.
     */
    fun rows(lineHeight: Float): List<MarkerRow> {
        fun side(sign: Float) = (0 until 2).mapNotNull { k ->
            val far = hub + (k + 1) * lineHeight
            if (far >= edge * 0.97f) return@mapNotNull null
            val width = 2f * kotlin.math.sqrt(edge * edge - far * far) * 0.9f
            if (width < edge * 0.4f) null else MarkerRow(sign * (hub + (k + 0.5f) * lineHeight), width)
        }
        return side(-1f).reversed() + side(1f)
    }

    /**
     * The row sets a name is tried in, as it was written by hand: one row just above the hub, then two above, then a
     * row below as well, then all four (each set top to bottom, only rows that exist at [lineHeight]).
     */
    fun choices(lineHeight: Float): List<List<MarkerRow>> {
        val all = rows(lineHeight)
        val above = all.filter { it.offset < 0f }
        val below = all.filter { it.offset > 0f }
        return listOf(above.takeLast(1), above, above + below.take(1),
            above + below).filter { it.isNotEmpty() }.distinct()
    }

    companion object {
        /**
         * The name broken into [rows] at word boundaries, filling the rows above the hub first: the lines, or null when
         * a word is wider than its row or words are left over (the caller writes smaller). Never breaks inside a word.
         */
        fun fit(title: String, rows: List<MarkerRow>, widthOf: (String) -> Float): List<String>? {
            val words = title.split(' ').filter { it.isNotEmpty() }
            val lines = mutableListOf<String>()
            var next = 0
            for (row in rows) {
                if (next == words.size) break
                var line = words[next]
                if (widthOf(line) > row.width) return null
                next++
                while (next < words.size && widthOf(line + " " + words[next]) <= row.width) line += " " + words[next++]
                lines += line
            }
            return if (next == words.size) lines else null
        }
    }
}

/** One marker row on a disc's face (INV-775): its middle's offset from the disc's centre and its width. */
internal class MarkerRow(val offset: Float, val width: Float)

/**
 * The jackpot is the game itself (Doug: "the jackpot prizes are the game cartridges"): the landed game drops into the
 * tray
 * as its system's own media, a cartridge or a disc, with the game's cover on its label (INV-580). A system without its
 * own media drops the plain black cartridge.
 */
internal object PrizeShelf {
    private val MEDIA = mapOf(
        "nes" to PrizeMedia(R.drawable.prize_cart_nes, 0.971f, label = Rect(0.419f, 0.021f, 0.839f, 0.704f)),
        "famicom" to PrizeMedia(R.drawable.prize_cart_famicom, 1.530f, label = Rect(0.102f, 0.163f, 0.898f, 0.747f)),
        "snes" to PrizeMedia(R.drawable.prize_cart_snes, 1.463f, label = Rect(0.212f, 0.042f, 0.791f, 0.474f)),
        "sfc" to PrizeMedia(R.drawable.prize_cart_sfc, 1.424f, label = Rect(0.103f, 0.087f, 0.897f, 0.462f)),
        "n64" to PrizeMedia(R.drawable.prize_cart_n64, 1.508f, label = Rect(0.270f, 0.113f, 0.730f, 0.898f)),
        "genesis" to PrizeMedia(R.drawable.prize_cart_genesis, 1.497f, label = Rect(0.168f, 0.060f, 0.828f, 0.850f)),
        "master_system" to PrizeMedia(R.drawable.prize_cart_master_system, 1.114f,
            label = Rect(0.080f, 0.500f, 0.920f, 0.900f)),
        "game_gear" to PrizeMedia(R.drawable.prize_cart_game_gear, 0.995f,
            label = Rect(0.130f, 0.244f, 0.875f, 0.722f)),
        "black_card" to PrizeMedia(R.drawable.prize_cart_black_card, 0.961f,
            label = Rect(0.201f, 0.225f, 0.780f, 0.915f)),
        "vita" to PrizeMedia(R.drawable.prize_cart_vita, 0.977f, label = Rect(0.183f, 0.482f, 0.781f, 0.821f)),
        "hucard" to PrizeMedia(R.drawable.prize_cart_hucard, 0.658f, label = Rect(0.052f, 0.419f, 0.987f, 0.983f)),
        "grey_box" to PrizeMedia(R.drawable.prize_cart_grey_box, 1.111f, label = Rect(0.127f, 0.291f, 0.878f, 0.779f)),
        "gameboy" to PrizeMedia(R.drawable.prize_cart_gameboy, 0.928f, label = Rect(0.150f, 0.304f, 0.850f, 0.840f)),
        "gameboy_color" to PrizeMedia(R.drawable.prize_cart_gameboy_color, 0.913f,
            label = Rect(0.167f, 0.354f, 0.828f, 0.900f)),
        "gba" to PrizeMedia(R.drawable.prize_cart_gba, 1.778f, label = Rect(0.165f, 0.268f, 0.835f, 0.843f)),
        "ds" to PrizeMedia(R.drawable.prize_cart_ds, 0.943f, label = Rect(0.137f, 0.098f, 0.874f, 0.814f)),
        "n3ds" to PrizeMedia(R.drawable.prize_cart_n3ds, 1.070f, label = Rect(0.116f, 0.102f, 0.819f, 0.871f)),
        "switch" to PrizeMedia(R.drawable.prize_cart_switch, 0.718f, label = Rect(0.095f, 0.195f, 0.905f, 0.814f)),
        "silver" to PrizeMedia(R.drawable.prize_disc_silver, 1.003f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "blue" to PrizeMedia(R.drawable.prize_disc_blue, 1.009f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "black" to PrizeMedia(R.drawable.prize_disc_black, 1.000f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "mini_purple" to PrizeMedia(R.drawable.prize_disc_mini_purple, 1.000f,
            disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "umd" to PrizeMedia(R.drawable.prize_disc_umd, 0.992f, disc = DiscLabel(0.486f, 0.488f, 0.000f, 0.206f)),
        "mini_silver" to PrizeMedia(R.drawable.prize_disc_mini_silver, 0.995f,
            disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f))
    )

    private val SYSTEMS = mapOf(
        "nes" to "nes", "famicom-disk" to "famicom", "super-nintendo" to "snes", "satellaview" to "sfc",
        "sufami-turbo" to "sfc", "nintendo-64" to "n64", "nintendo-64dd" to "n64", "gamecube" to "mini_purple",
        "wii" to "silver", "wii-u" to "silver", "switch" to "switch", "gameboy" to "gameboy",
        "gameboy-color" to "gameboy_color", "gameboy-advance" to "gba", "nintendo-ds" to "ds",
        "nintendo-3ds" to "n3ds", "sg-1000" to "master_system", "master-system" to "master_system",
        "game-gear" to "game_gear", "mega-drive" to "genesis", "sega-32x" to "genesis", "sega-pico" to "genesis",
        "sega-cd" to "silver", "saturn" to "silver", "dreamcast" to "silver", "playstation" to "black",
        "playstation-2" to "blue", "playstation-3" to "silver", "psp" to "umd", "ps-vita" to "vita",
        "xbox" to "silver", "xbox-360" to "silver", "pc-engine" to "hucard", "supergrafx" to "hucard",
        "pc-engine-cd" to "silver", "pc-fx" to "silver", "neo-geo-cd" to "silver", "3do" to "silver",
        "cd-i" to "silver", "amiga-cd32" to "silver", "cdtv" to "silver", "fm-towns" to "silver",
        "wonderswan" to "grey_box", "wonderswan-color" to "grey_box", "neo-geo-pocket" to "grey_box",
        "neo-geo-pocket-color" to "grey_box", "atari-jaguar-cd" to "silver", "laseractive" to "silver",
        "pokemon-mini" to "black_card"
    )
    fun of(platformId: String): PrizeMedia =
        MEDIA.getValue(SYSTEMS[SearchLibrary.canonicalSystem(platformId)] ?: "black_card")
}

/**
 * The prize in the tray: the landed game's cartridge or disc, dropped in with a bounce (a disc spinning as it lands),
 * the game's cover on its label, or on a cartridge without a cover its title printed on the label.
 */
/** Centered blank cartridge or hand-labeled CD-R with the game title printed on it when no cover art exists. */
@Composable
internal fun RandomBlankMediaPreview(theme: Theme, art: GameArt, platformId: String, title: String) {
    Prize(theme, art, ReelGame(id = "", title = title, platformId = platformId, identityLinkRevision = 0L),
        motion = false, showCover = false, centered = true)
}

@Composable
internal fun Prize(theme: Theme, art: GameArt, game: ReelGame, motion: Boolean,
    showCover: Boolean = true, centered: Boolean = false) = BoxWithConstraints(Modifier.fillMaxSize(),
    contentAlignment = if (centered) Alignment.Center else Alignment.BottomCenter) {
    val box = if (centered) Size(constraints.maxWidth * 0.90f, constraints.maxHeight * 0.90f)
        else Size(constraints.maxWidth * 0.86f, constraints.maxHeight * 0.94f)
    val media = remember(game.platformId) { PrizeShelf.of(game.platformId) }
    val fall = remember { Animatable(if (motion) -1f else 0f) }
    LaunchedEffect(Unit) { fall.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 320f)) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(game.id, showCover) {
        picture = if (showCover) art.cardOrEmpty(game.id, COVER_PX).picture else null
    }
    val measurer = rememberTextMeasurer()
    val ink = theme.ink(ColorRole.REEL_TEXT)
    val paper = theme.ink(ColorRole.REEL)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val title = ReelLabels.title(game.title)
    val disc = media.disc
    // As large as the tray allows, in the media's own shape; a disc half again larger, rising out of the tray, so the
    // name
    // round its edge can be read at arm's length (Doug, 2026-11-03: "about 50% bigger ... the CD size in the shoot
    // needs to
    // be bigger in general"; INV-774).
    val width = if (centered) minOf(box.width, box.height * media.aspect)
        else minOf(box.width, box.height * media.aspect) * (if (disc != null) DISC_GROWTH else 1f)
    val density = LocalDensity.current
    val wrapModifier = if (centered) Modifier.wrapContentSize(Alignment.Center)
        else Modifier.wrapContentSize(Alignment.BottomCenter, unbounded = true).padding(bottom = 4.dp)
    Box(wrapModifier
        .requiredSize(with(density) { width.toDp() }, with(density) { (width / media.aspect).toDp() })
        .graphicsLayer {
            translationY = fall.value * size.height * 1.3f
            rotationZ = if (centered) 0f else if (disc != null) fall.value * 200f else -4f
        }
        .clearAndSetSemantics { }) {
        Image(painterResource(media.image), contentDescription = null, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val cover = picture
            val label = media.label
            // No cover: the title printed in [area], as large as fits, on a cartridge's label or a disc's ring
            // (INV-769).
            fun printTitle(area: Rect) {
                var style = TextStyle(color = ink, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                    fontSize = (area.height / 3.2f).toSp(), textAlign = TextAlign.Center)
                var printed = measurer.measure(title, style, TextOverflow.Ellipsis, maxLines = 3,
                    constraints = Constraints(maxWidth = (area.width * 0.9f).toInt()))
                // Smaller until it fits with every word whole, never broken mid-word.
                fun widest() = title.split(' ').maxOf { measurer.measure(it, style, maxLines = 1,
                    softWrap = false).size.width }
                while ((printed.size.height > area.height * 0.9f || widest() > area.width * 0.9f) &&
                    style.fontSize.value > 6f) {
                    style = style.copy(fontSize = style.fontSize * 0.85f)
                    printed = measurer.measure(title, style, TextOverflow.Ellipsis, maxLines = 3,
                        constraints = Constraints(maxWidth = (area.width * 0.9f).toInt()))
                }
                drawText(printed, topLeft = Offset(area.center.x - printed.size.width / 2f,
                    area.center.y - printed.size.height / 2f))
            }
            val face = media.discFace()
            if (label != null) {
                val area = Rect(label.left * size.width, label.top * size.height, label.right * size.width,
                    label.bottom * size.height)
                if (cover != null) {
                    clipRect(area.left, area.top, area.right, area.bottom) { drawCover(cover, area) }
                } else printTitle(area)
            } else if (disc != null && cover == null && face != null) {
                // Marked by hand like a blank CD-R (INV-775): a light face from the hub to the rim, the name in dark
                // ink in
                // straight rows above and below the hub, as large as fits, shortened only when even small ink won't
                // hold it.
                val centre = Offset(disc.cx * size.width, disc.cy * size.height)
                val edge = face.edge * size.width
                val hub = face.hub * size.width
                drawCircle(paper, radius = (edge + hub) / 2f, center = centre, style = Stroke(width = edge - hub))
                var style = TextStyle(color = ink, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                    fontSize = (edge * 0.3f).toSp(), textAlign = TextAlign.Center)
                fun measure(text: String) = measurer.measure(text, style, maxLines = 1, softWrap = false)
                fun choices() = face.choices(measure("Ag").size.height / size.width)
                fun fit() = choices().firstNotNullOfOrNull { set ->
                    DiscFace.fit(title, set) { measure(it).size.width / size.width }?.let { it to set }
                }
                var fitted = fit()
                while (fitted == null && style.fontSize.toPx() > edge * 0.12f) {
                    style = style.copy(fontSize = style.fontSize * 0.9f)
                    fitted = fit()
                }
                val rows = fitted?.second ?: choices().last()
                val written = fitted?.first ?: run {
                    // Even small ink won't hold it: the rows filled word by word, the last ending in an ellipsis.
                    val words = title.split(' ').toMutableList()
                    rows.map { row ->
                        var line = ""
                        while (words.isNotEmpty() &&
                            measure((line + " " + words.first()).trim()).size.width <= row.width * size.width) {
                            line = (line + " " + words.removeAt(0)).trim()
                        }
                        line
                    }.toMutableList().also { all ->
                        if (words.isNotEmpty()) {
                            var last = all.last()
                            while (last.isNotEmpty() &&
                                measure("$last…").size.width > rows.last().width * size.width) last = last.dropLast(1)
                            all[all.lastIndex] = last.trimEnd() + "…"
                        }
                    }.filter { it.isNotEmpty() }
                }
                written.zip(rows).forEach { (line, row) ->
                    val printed = measure(line)
                    val y = centre.y + row.offset * size.width
                    drawText(printed, topLeft = Offset(centre.x - printed.size.width / 2f,
                        y - printed.size.height / 2f))
                }
            } else if (disc != null && cover != null) {
                // The cover printed on the disc's label ring, the hub and the shining rim left bare.
                val centre = Offset(disc.cx * size.width, disc.cy * size.height)
                val outer = disc.outer * size.width
                val inner = disc.inner * size.width
                val ring = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addOval(Rect(centre, outer))
                    if (inner > 0f) addOval(Rect(centre, inner))
                }
                clipPath(ring) {
                    drawCover(cover, Rect(centre, outer))
                    drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), centre,
                        outer))
                }
            }
        }
    }
}

/** [cover] filling [area], cropped to its shape from the middle, as a printed label shows art. */
internal fun DrawScope.drawCover(cover: ImageBitmap, area: Rect) {
    val scale = maxOf(area.width / cover.width, area.height / cover.height)
    val w = (area.width / scale).roundToInt().coerceIn(1, cover.width)
    val h = (area.height / scale).roundToInt().coerceIn(1, cover.height)
    drawImage(cover, srcOffset = IntOffset((cover.width - w) / 2, (cover.height - h) / 2), srcSize = IntSize(w, h),
        dstOffset = IntOffset(area.left.roundToInt(), area.top.roundToInt()),
        dstSize = IntSize(area.width.roundToInt(), area.height.roundToInt()), filterQuality = FilterQuality.Medium)
}

/** The plate under the handle, as a cabinet labels its handle. */
@Composable
internal fun HandlePlate(theme: Theme) {
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(Modifier.padding(top = 8.dp).width(60.dp).background(chrome(theme), RoundedCornerShape(6.dp)).padding(2.dp)
        .background(theme.ink(ColorRole.REEL), RoundedCornerShape(5.dp)).padding(vertical = 6.dp, horizontal = 2.dp)
        .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        BasicText(stringResource(R.string.reel_handle_plate).uppercase(),
            style = TextStyle(color = theme.ink(ColorRole.CABINET),
            fontSize = theme.metric(MetricRole.CAPTION).sp * 0.8f, fontFamily = fontFamily(type),
                fontWeight = FontWeight(type.weight),
            textAlign = TextAlign.Center))
    }
}

@StringRes
internal fun reelName(reel: Reel): Int = when (reel) {
    Reel.Generation -> R.string.reel_generation
    Reel.Platform -> R.string.reel_platform
    Reel.Genre -> R.string.reel_genre
    Reel.Title -> R.string.reel_game
}
