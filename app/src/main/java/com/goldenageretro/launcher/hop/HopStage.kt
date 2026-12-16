/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.graphics.Camera
import android.graphics.Matrix
import androidx.core.graphics.withSave
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Everything a listener can press. The first five are the deck's own buttons; the rest sit beside it. */
internal enum class HopControl { SPEED_33, SPEED_45, CUE, START, STOP, KNOB, LIFT, CRATE, VINYL, REVERSE, SINGLE, PITCH }

/** The words on the stage, already resolved, so drawing never touches resources. */
internal class HopWords(
    val brand: String,
    val crate: String,
    val vinyl: String,
    val reverse: String,
    val single: String,
    val noRecord: String,
    val failed: String,
    val refused: String,
    val hints: List<String>,
    val speed33: String,
    val speed45: String,
    val pitch: String = "PITCH",
    val strobeSync: String = "SYNC",
)

/**
 * Where everything is, for one canvas size.
 *
 * The stage is designed on a fixed sheet, 900 by 506 deck units: the deck on the left at its own size and a
 * column of instruments on the right. One scale fits that sheet to the screen, so the same numbers place the
 * artwork, find a finger, and tell the tonearm where the record is.
 */
internal class HopLayout(val manifest: HopManifest, canvas: Size, val deckOnly: Boolean = false) {
    private val sheetWidth: Float = if (deckOnly) manifest.deckWidth else STAGE_WIDTH
    private val sheetHeight: Float = if (deckOnly) manifest.deckHeight else STAGE_HEIGHT
    val scale: Float = minOf(canvas.width / sheetWidth, canvas.height / sheetHeight)
    private val origin = Offset((canvas.width - sheetWidth * scale) / 2, (canvas.height - sheetHeight * scale) / 2)

    fun px(point: DeckPoint): Offset = Offset(origin.x + point.x * scale, origin.y + point.y * scale)
    fun px(x: Float, y: Float): Offset = Offset(origin.x + x * scale, origin.y + y * scale)
    fun deck(offset: Offset): DeckPoint = DeckPoint((offset.x - origin.x) / scale, (offset.y - origin.y) / scale)
    fun rect(rect: DeckRect): Rect = Rect(px(rect.left, rect.top), Size(rect.width * scale, rect.height * scale))

    fun bounds(control: HopControl): DeckRect = when (control) {
        HopControl.SPEED_33 -> button("speed33")
        HopControl.SPEED_45 -> button("speed45")
        HopControl.CUE -> button("cue")
        HopControl.START -> button("start")
        HopControl.STOP -> button("stop")
        HopControl.KNOB -> SPEED_PANEL
        HopControl.LIFT -> LIFT_PANEL
        HopControl.CRATE -> CRATE
        HopControl.VINYL -> lamp(0)
        HopControl.REVERSE -> lamp(1)
        HopControl.SINGLE -> lamp(2)
        HopControl.PITCH -> if (deckOnly) DECK_PITCH_SLIDER else PITCH_PANEL
    }

    private fun button(name: String): DeckRect {
        val disc = manifest.buttons[name] ?: return DeckRect(0f, 0f, 0f, 0f)
        val reach = disc.radius + BUTTON_SLACK
        return DeckRect(disc.centre.x - reach, disc.centre.y - reach, disc.centre.x + reach, disc.centre.y + reach)
    }

    fun lamp(index: Int): DeckRect {
        val left = COLUMN_LEFT + index * (LAMP_WIDTH + LAMP_GAP)
        return DeckRect(left, LAMP_TOP, left + LAMP_WIDTH, LAMP_TOP + LAMP_HEIGHT)
    }

    /** The control under [point], if any. The deck's small buttons win over the panels beside them. */
    fun controlAt(point: DeckPoint): HopControl? {
        val candidates = if (deckOnly) DECK_ONLY_CONTROLS else HopControl.entries
        return candidates.firstOrNull { bounds(it).contains(point) }
    }

    /**
     * The control a D-pad press moves to from [from]: the nearest one mostly in that direction, and when there is
     * none, the farthest one the other way, so every direction always goes somewhere and nothing is a dead end.
     */
    fun neighbour(from: HopControl, dx: Int, dy: Int): HopControl {
        val here = bounds(from).centre
        var best: HopControl? = null
        var bestCost = Float.MAX_VALUE
        var wrap = from
        var wrapReach = 0f
        for (other in HopControl.entries) {
            if (other == from) continue
            val there = bounds(other).centre
            val along = (there.x - here.x) * dx + (there.y - here.y) * dy
            val across = kotlin.math.abs((there.x - here.x) * dy) + kotlin.math.abs((there.y - here.y) * dx)
            if (along > 1f && across <= along * CONE) {
                val cost = along + across * 2
                if (cost < bestCost) {
                    bestCost = cost
                    best = other
                }
            } else if (-along > wrapReach && across <= -along * CONE) {
                wrapReach = -along
                wrap = other
            }
        }
        return best ?: wrap
    }

    companion object {
        const val STAGE_WIDTH = 900f
        const val STAGE_HEIGHT = 506f
        const val COLUMN_LEFT = 602f
        const val COLUMN_WIDTH = 290f
        const val BUTTON_SLACK = 5f
        const val LAMP_WIDTH = 88f
        const val LAMP_HEIGHT = 32f
        const val LAMP_GAP = 13f
        const val LAMP_TOP = 340f
        const val CONE = 1.6f
        val DECK_ONLY_CONTROLS = listOf(HopControl.SPEED_33, HopControl.SPEED_45, HopControl.CUE, HopControl.START, HopControl.STOP, HopControl.PITCH)
        /** Recessed horizontal brushed-metal Pitch ±8% strobe fader flush-mounted on the aluminum control plate (dual-screen mode). */
        val DECK_PITCH_SLIDER = DeckRect(446f, 273f, 548f, 301f)
        val METERS = DeckRect(COLUMN_LEFT, 8f, COLUMN_LEFT + COLUMN_WIDTH, 111.3f)
        val PLATE = DeckRect(COLUMN_LEFT, 120f, COLUMN_LEFT + COLUMN_WIDTH, 184f)
        val SPEED_PANEL = DeckRect(COLUMN_LEFT, 194f, COLUMN_LEFT + 117.8f, 308f)
        val LIFT_PANEL = DeckRect(COLUMN_LEFT + 126f, 194f, COLUMN_LEFT + 199.7f, 308f)
        val CRATE = DeckRect(COLUMN_LEFT + 206f, 196f, COLUMN_LEFT + 290f, 266f)
        val PITCH_PANEL = DeckRect(COLUMN_LEFT, 392f, COLUMN_LEFT + 92f, 498f)
        val HINTS = DeckRect(COLUMN_LEFT + 100f, 396f, COLUMN_LEFT + COLUMN_WIDTH, 498f)
    }
}

/** One frame's worth of things to draw. */
internal class HopScene(
    val art: HopArt,
    val layout: HopLayout,
    val table: HopTurntable,
    val state: VinylState,
    val nowNanos: Long,
    val words: HopWords,
    val text: TextMeasurer,
    val focus: HopControl?,
    val crateCount: Int,
    val crateIndex: Int,
)

private val Gold = Color(0xFFE3C16F)
private val GoldDim = Color(0xFFB09050)
private val Ink = Color(0xFF1B1713)
private val PlateDark = Color(0xFF14110E)
private val NeedleRed = Color(0xFFC8321E)
private val StrobeOrange = Color(0xFFFF6D1C)
private val StrobeCore = Color(0xFFFFF0C4)
private val SyncGreen = Color(0xFF42E87F)
private val OverheadFlipCamera = Camera()
private val OverheadFlipMatrix = Matrix()
private val OverheadHolePath = Path()

internal object HopOverheadDeckCache {
    private var cachedKey: String? = null
    private var cachedBmp: ImageBitmap? = null

    fun getOrBake(
        w: Int,
        h: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        scene: HopScene,
        deckOnly: Boolean,
    ): ImageBitmap? {
        if (w <= 2 || h <= 2) return null
        val key = "${w}x${h}_${deckOnly}_${System.identityHashCode(scene.art)}"
        if (cachedKey == key && cachedBmp != null) return cachedBmp
        val bmp = ImageBitmap(w, h, ImageBitmapConfig.Argb8888)
        CanvasDrawScope().draw(density, layoutDirection, Canvas(bmp), Size(w.toFloat(), h.toFloat())) {
            if (deckOnly) {
                drawRect(Color(0xFF0C0A08))
            } else {
                drawRect(Brush.radialGradient(listOf(Color(0xFF2A2019), Color(0xFF0C0A08)), radius = size.maxDimension * 0.75f))
            }
            val layout = scene.layout
            val manifest = layout.manifest
            val deckBox = layout.rect(DeckRect(0f, 0f, manifest.deckWidth, manifest.deckHeight))
            scene.art.sprite("deck.webp")?.let { sprite(it, deckBox) }
            drawPrecisionPlatter(scene)
        }
        cachedKey = key
        cachedBmp = bmp
        return bmp
    }

    fun clear() {
        cachedKey = null
        cachedBmp = null
    }
}

internal fun DrawScope.drawHop(scene: HopScene) {
    val cached = HopOverheadDeckCache.getOrBake(
        size.width.roundToInt(), size.height.roundToInt(), Density(density, fontScale), layoutDirection, scene, deckOnly = false,
    )
    if (cached != null) {
        drawImage(cached, topLeft = Offset.Zero)
        drawDeckLenses(scene)
    } else {
        drawRect(Brush.radialGradient(listOf(Color(0xFF2A2019), Color(0xFF0C0A08)), radius = size.maxDimension * 0.75f))
        drawDeck(scene)
    }
    drawPlatterStrobeAndSheen(scene)
    drawRecord(scene)
    drawTonearm(scene)
    drawMeters(scene)
    drawPlate(scene)
    drawPanels(scene)
    drawLamps(scene)
    drawFocus(scene)
}

/** Full-screen turntable-only canvas used on the lower touchscreen of dual-screen handhelds (Thor / RG DS). */
internal fun DrawScope.drawHopDeckOnly(scene: HopScene) {
    val cached = HopOverheadDeckCache.getOrBake(
        size.width.roundToInt(), size.height.roundToInt(), Density(density, fontScale), layoutDirection, scene, deckOnly = true,
    )
    if (cached != null) {
        drawImage(cached, topLeft = Offset.Zero)
        drawDeckLenses(scene)
    } else {
        drawRect(Color(0xFF0C0A08))
        drawDeck(scene)
    }
    drawPlatterStrobeAndSheen(scene)
    drawRecord(scene)
    drawTonearm(scene)
    drawDeckPitchSlider(scene)
    drawFocus(scene)
}

/**
 * Bounded 2-slot static plate cache for the vertical-stacked stereo analog VU meters (`HOP-PERF-003`).
 * Pre-renders BOTH symmetrical 4-screw brass bezels, mirrored seam strips, rounded clips, scale arcs, ticks,
 * and all 14 dB numerals ONCE per `(w, h)` so each live frame draws ONLY 1 cached blit + 2 moving needles
 * (zero per-frame `Path`, `clipPath` GPU stencil, or `TextMeasurer.measure` overhead).
 */
internal object HopVuPlateCache {
    private const val MAX_ENTRIES = 2

    internal class CachedPlate(
        val key: String,
        val bitmap: ImageBitmap,
        val scale: Float,
        val reach: Float,
        val windows: Array<Rect>,
        val pivots: Array<Offset>,
    )

    private val entries = ArrayList<CachedPlate>(MAX_ENTRIES)

    fun getOrBake(
        w: Int,
        h: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        art: HopArt,
        housing: ImageBitmap,
        text: TextMeasurer,
    ): CachedPlate? {
        if (w <= 2 || h <= 2) return null
        val key = "${w}x${h}_${System.identityHashCode(housing)}_${density.density.roundToInt()}"
        synchronized(entries) {
            for (i in entries.indices) {
                if (entries[i].key == key) return entries[i]
            }
        }
        val baked = bake(key, w, h, density, layoutDirection, art.manifest, housing, text)
        synchronized(entries) {
            if (entries.size >= MAX_ENTRIES) entries.removeAt(0)
            entries.add(baked)
        }
        return baked
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    private fun bake(
        key: String,
        w: Int,
        h: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        manifest: HopManifest,
        housing: ImageBitmap,
        text: TextMeasurer,
    ): CachedPlate {
        val bmp = ImageBitmap(w, h, ImageBitmapConfig.Argb8888)
        val halfSrcW = housing.width / 2
        val halfUnitsW = halfSrcW / manifest.pixelsPerUnit
        val fullUnitsH = housing.height / manifest.pixelsPerUnit
        val gapPx = 6f
        val slotH = ((h - gapPx) * 0.5f).coerceAtLeast(1f)
        val scale = minOf(w / halfUnitsW, slotH / fullUnitsH)
        val drawW = halfUnitsW * scale
        val drawH = fullUnitsH * scale
        val left = (w - drawW) * 0.5f
        val totalH = drawH * 2f + gapPx
        val startTop = (h - totalH) * 0.5f
        val windows = Array(2) { Rect.Zero }
        val pivots = Array(2) { Offset.Zero }
        val reach = manifest.vuNeedleLength * scale

        CanvasDrawScope().draw(density, layoutDirection, Canvas(bmp), Size(w.toFloat(), h.toFloat())) {
            for (index in 0..1) {
                val top = startTop + index * (drawH + gapPx)
                val srcX = index * halfSrcW
                val bezelRect = Rect(left, top, left + drawW, top + drawH)
                val bezelRadius = (drawH * 0.065f).coerceIn(6f, 18f)
                val bezelPath = Path().apply {
                    addRoundRect(androidx.compose.ui.geometry.RoundRect(bezelRect, CornerRadius(bezelRadius, bezelRadius)))
                }
                clipPath(bezelPath) {
                    drawImage(
                        housing,
                        srcOffset = IntOffset(srcX, 0),
                        srcSize = IntSize(halfSrcW, housing.height),
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt()),
                    )
                    val seamFrac = 0.115f
                    val seamSrcW = (halfSrcW * seamFrac).roundToInt().coerceAtLeast(4)
                    val seamDrawW = drawW * seamFrac
                    if (index == 0) {
                        withTransform({
                            translate(left + drawW, top)
                            scale(-1f, 1f, Offset.Zero)
                        }) {
                            drawImage(
                                housing,
                                srcOffset = IntOffset(0, 0),
                                srcSize = IntSize(seamSrcW, housing.height),
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(seamDrawW.roundToInt().coerceAtLeast(1), drawH.roundToInt()),
                            )
                        }
                    } else {
                        withTransform({
                            translate(left + seamDrawW, top)
                            scale(-1f, 1f, Offset.Zero)
                        }) {
                            drawImage(
                                housing,
                                srcOffset = IntOffset(housing.width - seamSrcW, 0),
                                srcSize = IntSize(seamSrcW, housing.height),
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(seamDrawW.roundToInt().coerceAtLeast(1), drawH.roundToInt()),
                            )
                        }
                    }
                }
                drawRoundRect(
                    Color(0xFF4A3824).copy(alpha = 0.72f),
                    topLeft = bezelRect.topLeft,
                    size = bezelRect.size,
                    cornerRadius = CornerRadius(bezelRadius, bezelRadius),
                    style = Stroke(width = 2.2f),
                )
                val face = manifest.vuFaces[index]
                val localOffsetUnits = if (index == 1) halfUnitsW else 0f
                val window = Rect(
                    Offset(left + (face.left - localOffsetUnits) * scale, top + face.top * scale),
                    Size(face.width * scale, face.height * scale),
                )
                val pivot = Offset(
                    left + (manifest.vuPivots[index].x - localOffsetUnits) * scale,
                    top + manifest.vuPivots[index].y * scale,
                )
                windows[index] = window
                pivots[index] = pivot
                clipRect(window.left, window.top, window.right, window.bottom) {
                    drawStandaloneMeterScale(manifest, text, pivot, reach, scale)
                }
            }
        }
        return CachedPlate(key, bmp, scale, reach, windows, pivots)
    }
}

/**
 * Big vertical-stacked live stereo analog VU meters (`L` stacked directly above `R`) so each backlit amber dial
 * renders ~2x larger and hypnotically legible on the bottom control console!
 */
internal fun DrawScope.drawHopVuMetersVerticalStack(art: HopArt, state: VinylState, text: TextMeasurer) {
    val manifest = art.manifest
    val housing = art.sprite("vu-housing.webp") ?: return
    val plate = HopVuPlateCache.getOrBake(
        w = size.width.roundToInt(),
        h = size.height.roundToInt(),
        density = Density(density, fontScale),
        layoutDirection = layoutDirection,
        art = art,
        housing = housing,
        text = text,
    ) ?: return
    drawImage(plate.bitmap, topLeft = Offset.Zero)
    val s = plate.scale
    for (index in 0..1) {
        val window = plate.windows[index]
        val pivot = plate.pivots[index]
        val level = if (index == 0) state.vuLeft else state.vuRight
        clipRect(window.left, window.top, window.right, window.bottom) {
            val needle = meterPoint(pivot, plate.reach, manifest.vuSweepDegrees, VuScale.deflection(level))
            drawLine(
                Ink.copy(alpha = 0.25f),
                pivot + Offset(1.5f, 1.5f) * s,
                needle + Offset(1.5f, 1.5f) * s,
                1.1f * s,
                StrokeCap.Round,
            )
            drawLine(NeedleRed, pivot, needle, 1.2f * s, StrokeCap.Round)
            drawCircle(Color(0xFF1A1512), 11f * s, pivot)
        }
    }
}

/** Standalone live stereo analog VU meters drawn to fill a dedicated meter box on the dual-screen upper console. */
internal fun DrawScope.drawHopVuMetersBox(art: HopArt, state: VinylState, text: TextMeasurer) {
    val manifest = art.manifest
    val housing = art.sprite("vu-housing.webp") ?: return
    val wUnits = housing.width / manifest.pixelsPerUnit
    val hUnits = housing.height / manifest.pixelsPerUnit
    val scale = minOf(size.width / wUnits, size.height / hUnits)
    val left = (size.width - wUnits * scale) / 2f
    val top = (size.height - hUnits * scale) / 2f
    val target = Rect(Offset(left, top), Size(wUnits * scale, hUnits * scale))
    sprite(housing, target)
    val levels = listOf(state.vuLeft, state.vuRight)
    for (index in 0..1) {
        val face = manifest.vuFaces[index]
        val window = Rect(
            Offset(left + face.left * scale, top + face.top * scale),
            Size(face.width * scale, face.height * scale),
        )
        val pivot = Offset(left + manifest.vuPivots[index].x * scale, top + manifest.vuPivots[index].y * scale)
        val reach = manifest.vuNeedleLength * scale
        clipRect(window.left, window.top, window.right, window.bottom) {
            drawStandaloneMeterScale(manifest, text, pivot, reach, scale)
            val needle = meterPoint(pivot, reach, manifest.vuSweepDegrees, VuScale.deflection(levels[index]))
            drawLine(Ink.copy(alpha = 0.25f), pivot + Offset(1.5f, 1.5f) * scale, needle + Offset(1.5f, 1.5f) * scale,
                1.1f * scale, StrokeCap.Round)
            drawLine(NeedleRed, pivot, needle, 1.1f * scale, StrokeCap.Round)
            drawCircle(Color(0xFF1A1512), 11f * scale, pivot)
        }
    }
}

private fun DrawScope.drawStandaloneMeterScale(
    manifest: HopManifest,
    text: TextMeasurer,
    pivot: Offset,
    reach: Float,
    scale: Float,
) {
    val sweep = manifest.vuSweepDegrees
    val arc = reach * 0.84f
    val box = Rect(pivot.x - arc, pivot.y - arc, pivot.x + arc, pivot.y + arc)
    val zero = VuScale.MARKS.first { it.first == 0 }.second
    drawArc(Ink, -90f - sweep, 2 * sweep * zero, false, box.topLeft, box.size, style = Stroke(0.9f * scale))
    drawArc(NeedleRed, -90f - sweep + 2 * sweep * zero, 2 * sweep * (1 - zero), false, box.topLeft, box.size,
        style = Stroke(3.2f * scale))
    for ((decibels, at) in VuScale.MARKS) {
        val colour = if (decibels > 0) NeedleRed else Ink
        drawLine(colour, meterPoint(pivot, arc, sweep, at), meterPoint(pivot, reach * 0.93f, sweep, at), 1.1f * scale)
        val words = if (decibels > 0) "+$decibels" else decibels.toString().removePrefix("-")
        val style = TextStyle(color = colour, fontSize = (7.4f * scale).toSp(), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        val w = (22f * scale).roundToInt().coerceAtLeast(1)
        val m = text.measure(words, style, maxLines = 1, constraints = Constraints(minWidth = w, maxWidth = w))
        val c = meterPoint(pivot, reach * 1.03f, sweep, at)
        drawText(m, topLeft = Offset(c.x - w / 2f, c.y - m.size.height / 2f))
    }
}

private fun DrawScope.sprite(image: ImageBitmap, target: Rect, alpha: Float = 1f, filter: ColorFilter? = null) {
    drawImage(
        image, IntOffset.Zero, IntSize(image.width, image.height),
        IntOffset(target.left.roundToInt(), target.top.roundToInt()),
        IntSize(target.width.roundToInt(), target.height.roundToInt()), alpha, colorFilter = filter,
    )
}

private fun DrawScope.label(
    scene: HopScene,
    words: String,
    centre: Offset,
    units: Float,
    colour: Color,
    widthUnits: Float,
    weight: FontWeight = FontWeight.SemiBold,
    lines: Int = 1,
    italic: Boolean = false,
    family: FontFamily = FontFamily.SansSerif,
) {
    if (words.isEmpty()) return
    val style = TextStyle(color = colour, fontSize = (units * scene.layout.scale).toSp(), fontWeight = weight,
        textAlign = TextAlign.Center, fontFamily = family, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)
    val width = (widthUnits * scene.layout.scale).roundToInt().coerceAtLeast(1)
    val measured = scene.text.measure(words, style, overflow = TextOverflow.Ellipsis, maxLines = lines,
        constraints = Constraints(minWidth = width, maxWidth = width))
    drawText(measured, topLeft = Offset(centre.x - width / 2f, centre.y - measured.size.height / 2f))
}

private fun DrawScope.drawDeck(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val deckBox = layout.rect(DeckRect(0f, 0f, manifest.deckWidth, manifest.deckHeight))
    val deckImg = scene.art.sprite("deck.webp")
    val table = scene.table
    if (deckImg != null) {
        // Keep the walnut cabinet, control plate, and gimbal stationary (never rotate deck.webp, whose painted
        // platter has ~13px non-circularity that caused visible eccentric wobble).
        sprite(deckImg, deckBox)
    }
    // Precision lathe-turned cast-aluminum platter + rubber mat centered to sub-pixel perfection (0.00px wobble).
    drawPrecisionPlatter(scene)
    drawDeckLenses(scene)
}

private fun DrawScope.drawDeckLenses(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val table = scene.table
    // The power lamp is painted lit. With the motor off a shade goes over it.
    if (!table.motor) drawRect(Color.Black.copy(alpha = 0.62f), layout.rect(manifest.powerLamp).topLeft, layout.rect(manifest.powerLamp).size)
    lens(scene, "speed33", "lens-cue.webp", table.platterRpm == Rpm.RPM_33)
    lens(scene, "speed45", "lens-cue.webp", table.platterRpm == Rpm.RPM_45)
    lens(scene, "cue", "lens-cue.webp", table.armLifted && table.armMode != ArmMode.TRAVEL)
    lens(scene, "start", "lens-start.webp", table.motor)
    lens(scene, "stop", "lens-stop.webp", !table.motor && table.record != null)
}

/**
 * Draws a mathematically concentric (zero-wobble) precision cast-aluminum platter bevel and matte black rubber
 * slipmat over the platter cutout so the entire platter turns rock-steady around the exact spindle axis.
 */
private fun DrawScope.drawPrecisionPlatter(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val scale = layout.scale
    val rawSpindle = layout.px(manifest.spindle)
    val spindle = Offset(rawSpindle.x.roundToInt().toFloat(), rawSpindle.y.roundToInt().toFloat())
    val platterR = manifest.platterRadius * scale
    val matR = platterR * 0.892f

    // Stationary soft drop shadow cast onto the walnut plinth (overhead studio light does not rotate).
    drawCircle(
        Color.Black.copy(alpha = 0.48f),
        radius = platterR * 1.008f,
        center = spindle + Offset(2.2f * scale, 3.2f * scale),
    )
    // Outer chamfered brushed-aluminum bezel lip.
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFFEEE8DC), Color(0xFF9E9688), Color(0xFF565047), Color(0xFFCFC6B7)),
            start = Offset(spindle.x - platterR, spindle.y - platterR),
            end = Offset(spindle.x + platterR, spindle.y + platterR),
        ),
        radius = platterR,
        center = spindle,
    )
    // Recessed anodized strobe-dot channel on the angled platter rim.
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFF1A1714), Color(0xFF2A2520), Color(0xFF14110E)),
            center = spindle,
            radius = platterR * 0.988f,
        ),
        radius = platterR * 0.986f,
        center = spindle,
    )
    // Inner machined silver lip separating the strobe bevel from the black rubber mat.
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFFE6DFD2), Color(0xFF8C8477), Color(0xFFBDB4A5)),
            start = Offset(spindle.x - matR, spindle.y - matR),
            end = Offset(spindle.x + matR, spindle.y + matR),
        ),
        radius = matR + 2.4f * scale,
        center = spindle,
    )
    // Matte anti-static black rubber platter mat with concentric ridges (visible empty or under 7-inch singles).
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFF22201E), Color(0xFF161513), Color(0xFF11100F)),
            center = spindle,
            radius = matR,
        ),
        radius = matR,
        center = spindle,
    )
    val ridgeColor = Color.White.copy(alpha = 0.045f)
    for (ring in listOf(0.84f, 0.72f, 0.58f, 0.42f)) {
        drawCircle(ridgeColor, radius = matR * ring, center = spindle, style = Stroke(1.2f * scale))
    }
    // Subtle stationary diagonal studio reflection across the rubber mat.
    drawCircle(
        Brush.sweepGradient(
            listOf(
                Color.Transparent,
                Color.White.copy(alpha = 0.04f),
                Color.Transparent,
                Color.Transparent,
                Color.White.copy(alpha = 0.03f),
                Color.Transparent,
            ),
            spindle,
        ),
        radius = matR,
        center = spindle,
    )
    // Bare stainless-steel center spindle pin (visible when no record is loaded).
    drawCircle(Color(0xFF0A0908), 4.6f * scale, spindle)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFF4EDE0), Color(0xFF8C8273)), spindle, 2.8f * scale), 2.5f * scale, spindle)
}

private fun DrawScope.lens(scene: HopScene, button: String, spriteName: String, lit: Boolean) {
    if (!lit) return
    val disc = scene.layout.manifest.buttons[button] ?: return
    val image = scene.art.sprite(spriteName) ?: return
    val centre = scene.layout.px(disc.centre)
    val radius = disc.radius * 0.92f * scene.layout.scale
    sprite(image, Rect(centre.x - radius, centre.y - radius, centre.x + radius, centre.y + radius))
}

/**
 * Vintage stroboscopic platter rim dots illuminated by the orange neon strobe beacon, plus a specular metallic rim
 * reflection. When the platter turns at exact locked nominal RPM (0.0% pitch), the dots appear optically frozen;
 * pitching fast/slow, spinning up, braking, or scratching drifts them smoothly around the beveled edge.
 */
private fun DrawScope.drawPlatterStrobeAndSheen(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val table = scene.table
    val scale = layout.scale
    val rawSpindle = layout.px(manifest.spindle)
    val spindle = Offset(rawSpindle.x.roundToInt().toFloat(), rawSpindle.y.roundToInt().toFloat())
    val platterR = manifest.platterRadius * scale

    // Classic lower-left strobe illuminator tower position (~138 deg, right above the left edge of the nameplate).
    val lampDeg = 138.0
    val lampRad = Math.toRadians(lampDeg)
    val lampPos = Offset(
        spindle.x + cos(lampRad).toFloat() * (platterR * 1.045f),
        spindle.y + sin(lampRad).toFloat() * (platterR * 1.045f),
    )

    // Stationary overhead brushed-aluminum specular rim sheen + warm neon spill on the bevel.
    val motorGlow = if (table.motor) 1f else 0.12f
    drawCircle(
        Brush.sweepGradient(
            listOf(
                Color.White.copy(alpha = 0.02f),
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.02f),
                StrobeOrange.copy(alpha = 0.24f * motorGlow),
                StrobeCore.copy(alpha = 0.30f * motorGlow),
                StrobeOrange.copy(alpha = 0.18f * motorGlow),
                Color.White.copy(alpha = 0.02f),
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.02f),
            ),
            spindle,
        ),
        radius = platterR * 0.946f,
        center = spindle,
        style = Stroke(width = 16.5f * scale),
    )

    // Physical platter turns drive the spinning dots around the rim; inside the directional orange-red strobe beam
    // (138 deg), real 60 Hz stroboscopic optics illuminate all 4 bevel rows independently:
    // outer +6% & upper-mid +3.3% drift CCW, bold center 0% row freezes DEAD STILL, and inner -3.3% drifts CW!
    val physicalTurns = table.platterDegrees(scene.state, scene.nowNanos) / 360.0
    val physMain = ((physicalTurns * StrobePhysics.MAIN_DOT_COUNT) % 1.0 + 1.0) % 1.0
    val physFine = ((physicalTurns * StrobePhysics.FINE_DOT_COUNT) % 1.0 + 1.0) % 1.0
    val sPlus6 = if (table.motor) table.strobePhasePlus6 else physFine
    val sPlus33 = if (table.motor) table.strobePhasePlus33 else physFine
    val sMain = if (table.motor) table.strobePhase else physMain
    val sMinus33 = if (table.motor) table.strobePhaseMinus33 else physFine

    // Draw all 4 classic Technics SL-1200 beveled platter strobe dot rows with opposing optical drift directions.
    drawStrobeBand(spindle, platterR * 0.976f, StrobePhysics.FINE_DOT_COUNT, physFine, sPlus6, 1.05f * scale, lampDeg, motorGlow * 0.92f, table.motor)
    drawStrobeBand(spindle, platterR * 0.958f, StrobePhysics.FINE_DOT_COUNT, physFine, sPlus33, 1.25f * scale, lampDeg, motorGlow * 0.96f, table.motor)
    drawStrobeBand(spindle, platterR * 0.935f, StrobePhysics.MAIN_DOT_COUNT, physMain, sMain, 2.05f * scale, lampDeg, motorGlow, table.motor)
    drawStrobeBand(spindle, platterR * 0.910f, StrobePhysics.FINE_DOT_COUNT, physFine, sMinus33, 1.15f * scale, lampDeg, motorGlow * 0.92f, table.motor)

    // Directional red-orange neon light cone cast inward from the raised strobe tower onto the angled platter side.
    if (table.motor) {
        val pulse = 0.94f + 0.06f * sin((scene.nowNanos / 1e9) * 36.0).toFloat()
        val bevelHit = Offset(
            spindle.x + cos(lampRad).toFloat() * (platterR * 0.948f),
            spindle.y + sin(lampRad).toFloat() * (platterR * 0.948f),
        )
        drawCircle(
            Brush.radialGradient(
                listOf(
                    StrobeCore.copy(alpha = 0.44f * pulse),
                    StrobeOrange.copy(alpha = 0.32f * pulse),
                    Color(0xFFD92B0E).copy(alpha = 0.12f * pulse),
                    Color.Transparent,
                ),
                center = bevelHit,
                radius = 56f * scale,
            ),
            radius = 56f * scale,
            center = bevelHit,
        )
    }

    // Raised 3D angled strobe illuminator turret housing mounted beside the platter edge at 138 deg.
    drawRaisedStrobeTower(lampPos, lampDeg.toFloat(), scale, table.motor)
}

/**
 * Draws the iconic raised angled brushed-chrome and gunmetal strobe illuminator tower beside the platter edge,
 * oriented directly toward the spindle so its recessed neon window shines across the 4 beveled dot rows.
 */
private fun DrawScope.drawRaisedStrobeTower(pos: Offset, lampDeg: Float, scale: Float, motorOn: Boolean) {
    // Grounded drop shadow cast by the raised tower onto the walnut plinth.
    drawCircle(Color.Black.copy(alpha = 0.55f), 11.5f * scale, pos + Offset(3.5f * scale, 4.5f * scale))
    // Rotate local turret coordinates so +X points radially inward toward the platter center.
    rotate(lampDeg + 180f, pos) {
        val body = Rect(pos.x - 10.5f * scale, pos.y - 9.2f * scale, pos.x + 7.5f * scale, pos.y + 9.2f * scale)
        // Outer anodized gunmetal pedestal base.
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color(0xFF45403B), Color(0xFF1A1715), Color(0xFF2D2824)),
                body.topLeft,
                body.bottomRight,
            ),
            body.topLeft,
            body.size,
            CornerRadius(5.5f * scale),
        )
        // Brushed-aluminum beveled top cap of the raised housing.
        val cap = Rect(pos.x - 8.5f * scale, pos.y - 7.0f * scale, pos.x + 3.8f * scale, pos.y + 7.0f * scale)
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color(0xFFE5DDD0), Color(0xFF8C8477), Color(0xFF544E46)),
                cap.topLeft,
                cap.bottomRight,
            ),
            cap.topLeft,
            cap.size,
            CornerRadius(3.5f * scale),
        )
        drawRoundRect(Color(0xFF161310), body.topLeft, body.size, CornerRadius(5.5f * scale), style = Stroke(1.1f * scale))
        // Recessed emitter aperture on the inner (+X) platter-facing face of the raised turret.
        val window = Rect(pos.x + 3.2f * scale, pos.y - 4.8f * scale, pos.x + 7.4f * scale, pos.y + 4.8f * scale)
        drawRoundRect(
            if (motorOn) Brush.horizontalGradient(listOf(StrobeCore, StrobeOrange, Color(0xFFFF3B14)), window.left, window.right)
            else Brush.horizontalGradient(listOf(Color(0xFF4A2516), Color(0xFF2B140C)), window.left, window.right),
            window.topLeft,
            window.size,
            CornerRadius(1.8f * scale),
        )
        // Subtle power-on top indicator lens glint.
        if (motorOn) {
            drawCircle(StrobeOrange.copy(alpha = 0.85f), 1.8f * scale, Offset(pos.x - 3.0f * scale, pos.y))
        }
    }
}

private fun DrawScope.drawStrobeBand(
    spindle: Offset,
    bandRadius: Float,
    count: Int,
    physicalPhase: Double,
    strobePhase: Double,
    dotRadius: Float,
    lampDeg: Double,
    motorGlow: Float,
    motorRunning: Boolean,
) {
    val stepDeg = 360.0 / count
    // 1. Ambient room-lit dots physically rotating with the cast-aluminum platter (dimmed smoothly inside the strobe beam).
    for (i in 0 until count) {
        val deg = (i + physicalPhase) * stepDeg
        var lampDelta = ((deg - lampDeg + 540.0) % 360.0) - 180.0
        lampDelta = kotlin.math.abs(lampDelta)
        val inBeam = if (motorRunning) ((1.0 - (lampDelta / 38.0)).coerceIn(0.0, 1.0)).toFloat() else 0f
        val ambientMask = 1f - inBeam * 0.92f
        if (ambientMask <= 0.04f) continue
        var studioDelta = ((deg + 42.0 + 540.0) % 360.0) - 180.0
        studioDelta = kotlin.math.abs(studioDelta)
        val silverFocus = ((1.0 - (studioDelta / 78.0)).coerceIn(0.0, 1.0)).toFloat()
        val alpha = ((0.30f + 0.44f * silverFocus * silverFocus) * ambientMask).coerceAtMost(0.85f)
        val rad = Math.toRadians(deg)
        val pos = Offset(spindle.x + cos(rad).toFloat() * bandRadius, spindle.y + sin(rad).toFloat() * bandRadius)
        drawCircle(Color(0xFFE5DDD0).copy(alpha = alpha), dotRadius, pos)
    }
    // 2. Optically strobed neon-lit dots inside the strobe beam window (frozen still at 0.0% pitch, drifting CW/CCW off-sync).
    if (!motorRunning) return
    for (i in 0 until count) {
        val deg = (i + strobePhase) * stepDeg
        var lampDelta = ((deg - lampDeg + 540.0) % 360.0) - 180.0
        lampDelta = kotlin.math.abs(lampDelta)
        if (lampDelta >= 44.0) continue
        val neonFocus = ((1.0 - (lampDelta / 44.0)).coerceIn(0.0, 1.0)).toFloat()
        val neonBoost = neonFocus * neonFocus * motorGlow
        if (neonBoost <= 0.02f) continue
        val rad = Math.toRadians(deg)
        val pos = Offset(spindle.x + cos(rad).toFloat() * bandRadius, spindle.y + sin(rad).toFloat() * bandRadius)
        val tint = Color(
            red = (0.90f + 0.10f * neonBoost).coerceAtMost(1f),
            green = (0.64f + 0.30f * neonBoost).coerceAtMost(1f),
            blue = (0.34f + 0.42f * neonBoost * neonBoost).coerceAtMost(1f),
            alpha = (0.20f + 0.78f * neonBoost).coerceAtMost(1f),
        )
        drawCircle(tint, dotRadius * (1f + 0.22f * neonBoost), pos)
    }
}

private fun DrawScope.drawRecord(scene: HopScene) {
    val table = scene.table
    val playing = table.record ?: return
    val layout = scene.layout
    val shape = table.shape
    val spindle = layout.manifest.spindle
    val arrival = table.arrival
    // The sleeve comes in from the left, the record slides out of it onto the spindle, and the sleeve goes away.
    val sleeveHold = DeckPoint(spindle.x - shape.radius * 1.15f, spindle.y)
    val sleeveIn = ease((arrival / 0.3f).coerceIn(0f, 1f))
    val sleeveOut = ease(((arrival - 0.75f) / 0.25f).coerceIn(0f, 1f))
    val slide = ease(((arrival - 0.3f) / 0.45f).coerceIn(0f, 1f))
    val away = -shape.radius * 2.6f
    val sleeveX = away + (sleeveHold.x - away) * sleeveIn + (away - sleeveHold.x) * sleeveOut
    val centre = DeckPoint(sleeveX + (spindle.x - sleeveX) * slide, spindle.y)
    val rawAt = layout.px(centre)
    val fp = table.flipProgress
    val halfPx = (shape.radius * layout.scale).roundToInt().toFloat()
    val radius = halfPx
    val angle = if (arrival >= 1f && fp >= 1f) table.platterDegrees(scene.state, scene.nowNanos) else 0f

    if (fp < 1f) {
        drawOverheadCoinFlip(scene, playing, shape, rawAt, halfPx, fp)
        return
    }

    val at = Offset(rawAt.x.roundToInt().toFloat(), rawAt.y.roundToInt().toFloat())
    val isSingle = table.format == HopFormat.SINGLE
    val band = table.grooveBand
    val useProportional = !isSingle && band.hasProportionalBands
    val usesBakedRings = !isSingle && (band.usesBakedRings || useProportional)
    val discSprite = when {
        isSingle -> shape.sprite
        useProportional -> "vinyl-gloss-blank.webp"
        else -> HopSprites.lpSpriteForTrackCount(playing.sideTrackCount)
    }
    val discImg = scene.art.sprite(discSprite) ?: scene.art.sprite(shape.sprite)
    val showSpindle = arrival >= 0.94f
    val holeR = (if (isSingle) shape.holeRadius else shape.holeRadius.coerceAtLeast(3.8f)) * layout.scale
    if (!showSpindle) {
        OverheadHolePath.reset()
        OverheadHolePath.addOval(Rect(at.x - holeR, at.y - holeR, at.x + holeR, at.y + holeR))
        clipPath(OverheadHolePath, clipOp = ClipOp.Difference) {
            drawOverheadDiscBody(scene, playing, shape, at, halfPx, angle, isSingle, useProportional, usesBakedRings, discImg)
            rotate(angle, at) { drawLabel(scene, playing, shape, at, playing.isSideB, showSpindle = false) }
        }
        drawCircle(Color(0xFF14110E).copy(alpha = 0.85f), holeR, at, style = Stroke(width = (1.4f * layout.scale).coerceAtLeast(1f)))
    } else {
        drawOverheadDiscBody(scene, playing, shape, at, halfPx, angle, isSingle, useProportional, usesBakedRings, discImg)
        rotate(angle, at) { drawLabel(scene, playing, shape, at, playing.isSideB, showSpindle = true) }
    }
    // Subtle micro-shimmer & warm lamp rim catchlight (restraint-tuned when real studio-gloss vinyl sprites are active).
    val sheen = Color.White
    if (!usesBakedRings) {
        val shimmer = 0.015f * sin((scene.nowNanos / 1e9) * 14.0).toFloat() * if (table.motor) 1f else 0f
        drawCircle(
            Brush.sweepGradient(
                listOf(
                    sheen.copy(alpha = 0f),
                    sheen.copy(alpha = 0.16f + shimmer),
                    sheen.copy(alpha = 0.04f),
                    sheen.copy(alpha = 0f),
                    sheen.copy(alpha = 0f),
                    sheen.copy(alpha = 0.12f - shimmer),
                    sheen.copy(alpha = 0.03f),
                    sheen.copy(alpha = 0f),
                    sheen.copy(alpha = 0f),
                ),
                at,
            ),
            radius * 0.985f,
            at,
        )
    }
    // Subtle outer lead-in rim specular highlight catching the overhead warm lamp.
    drawCircle(
        Brush.linearGradient(
            listOf(sheen.copy(alpha = 0.20f), Color.Transparent, StrobeOrange.copy(alpha = if (table.motor) 0.18f else 0.04f)),
            start = Offset(at.x - radius, at.y - radius),
            end = Offset(at.x + radius, at.y + radius),
        ),
        radius = radius * 0.985f,
        center = at,
        style = Stroke(width = 1.4f * layout.scale),
    )
    if (arrival < 1f) drawSleeve(scene, playing, DeckPoint(sleeveX, spindle.y), shape.radius * 1.04f, 1f - sleeveOut * 0.6f)
}

/**
 * Hardware-accelerated true 3D perspective 180-degree coin flip for the Overhead Walnut deck:
 * lifts cleanly off the spindle, rotates smoothly 0° -> 180° around the horizontal X-axis with real perspective
 * keystone, curved glossy vinyl rim edge at 90°, un-mirrored Side B label, studio specular sheen, and soft shadow.
 */
private fun DrawScope.drawOverheadCoinFlip(
    scene: HopScene,
    playing: HopNowPlaying,
    shape: RecordShape,
    center: Offset,
    halfPx: Float,
    fp: Float,
) {
    val sc = scene.layout.scale
    fun smoother(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return c * c * c * (c * (c * 6f - 15f) + 10f)
    }
    val liftNorm: Float
    val flipDeg: Float
    val airArc: Float
    when {
        fp < 0.18f -> {
            liftNorm = smoother(fp / 0.18f)
            flipDeg = 0f
            airArc = 0f
        }
        fp < 0.82f -> {
            val t = smoother((fp - 0.18f) / 0.64f)
            airArc = sin(t * Math.PI).toFloat()
            liftNorm = 1f + 0.25f * airArc
            flipDeg = t * 180f
        }
        else -> {
            liftNorm = 1f - smoother((fp - 0.82f) / 0.18f)
            flipDeg = 180f
            airArc = 0f
        }
    }
    val absCos = kotlin.math.abs(cos(Math.toRadians(flipDeg.toDouble()))).toFloat()
    val edgeReveal = ((0.16f - absCos) / 0.16f).coerceIn(0f, 1f)
    val showingNewSide = flipDeg >= 90f
    val displaySideB = if (showingNewSide) playing.isSideB else !playing.isSideB

    // Feathered soft shadow on the rubber platter mat beneath the floating vinyl.
    if (liftNorm > 0.01f) {
        val sr = halfPx * (1.02f + liftNorm * 0.04f)
        withTransform({
            translate(center.x + liftNorm * 6f * sc, center.y + liftNorm * 8f * sc)
            scale(scaleX = 1f, scaleY = 0.28f + 0.72f * absCos, pivot = Offset.Zero)
        }) {
            drawCircle(
                Brush.radialGradient(
                    0.00f to Color.Black.copy(alpha = 0.44f * liftNorm),
                    0.70f to Color.Black.copy(alpha = 0.22f * liftNorm),
                    1.00f to Color.Transparent,
                    center = Offset.Zero,
                    radius = sr,
                ),
                radius = sr,
                center = Offset.Zero,
            )
        }
    }

    val drawCx = center.x
    val drawCy = center.y - liftNorm * 26f * sc
    val zoom = 1f + 0.06f * liftNorm
    val sinFlip = kotlin.math.abs(sin(Math.toRadians(flipDeg.toDouble()))).toFloat()
    val vinylEdgeDepthPx = (14f * sc * sinFlip).coerceAtLeast(if (liftNorm > 0.05f) 2.5f * sc else 0f)
    val rimSign = if (showingNewSide) -1f else 1f
    val edgeSlices = if (vinylEdgeDepthPx > 0.8f) 10 else 0

    // Continuous 10-slice 180-gram extruded solid obsidian vinyl edge thickness throughout the entire 3D flip!
    for (s in edgeSlices downTo 1) {
        val frac = s / edgeSlices.toFloat()
        val yShift = frac * vinylEdgeDepthPx * rimSign
        val rimCol = when {
            s == edgeSlices -> Color(0xFF070709)
            s == edgeSlices - 1 || s == 5 -> Color(0xFF565E6C)
            s == 2 -> Color(0xFF7B8596)
            else -> Color(0xFF1A1C21)
        }
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                OverheadFlipCamera.save()
                OverheadFlipCamera.setLocation(0f, 0f, -26f)
                OverheadFlipCamera.rotateX(flipDeg)
                OverheadFlipCamera.getMatrix(OverheadFlipMatrix)
                OverheadFlipCamera.restore()
                OverheadFlipMatrix.postTranslate(drawCx, drawCy + yShift)
                concat(OverheadFlipMatrix)
                withTransform({ scale(scaleX = zoom, scaleY = zoom, pivot = Offset.Zero) }) {
                    drawCircle(rimCol, halfPx, Offset.Zero, style = Stroke(width = (3.8f * sc).coerceAtLeast(2.4f)))
                }
            }
        }
    }

    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            OverheadFlipCamera.save()
            OverheadFlipCamera.setLocation(0f, 0f, -26f)
            OverheadFlipCamera.rotateX(flipDeg)
            OverheadFlipCamera.getMatrix(OverheadFlipMatrix)
            OverheadFlipCamera.restore()
            OverheadFlipMatrix.postTranslate(drawCx, drawCy)

            if (edgeReveal > 0.02f) {
                val edgeW = halfPx * 2f * zoom * 0.995f
                val edgeH = (6f + 11f * edgeReveal) * sc
                drawOval(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF0A0A0C), Color(0xFF525A68), Color(0xFF101216), Color(0xFF7B8596), Color(0xFF09090B)),
                        startX = drawCx - edgeW * 0.5f,
                        endX = drawCx + edgeW * 0.5f,
                    ),
                    topLeft = Offset(drawCx - edgeW * 0.5f, drawCy - edgeH * 0.5f),
                    size = Size(edgeW, edgeH),
                )
            }

            if (absCos >= 0.055f) {
                concat(OverheadFlipMatrix)
                val backFlipY = if (showingNewSide) -1f else 1f
                val isSingle = scene.table.format == HopFormat.SINGLE
                val flipTrackCount = if (showingNewSide) playing.sideTrackCount else scene.table.flipFromSideTrackCount
                val flipSpriteName = if (isSingle) shape.sprite else HopSprites.lpSpriteForTrackCount(flipTrackCount)
                val flipBmp = scene.art.sprite(flipSpriteName) ?: scene.art.sprite(shape.sprite)
                val showPin = fp < 0.08f || fp > 0.92f
                val flipHoleR = (if (isSingle) shape.holeRadius else shape.holeRadius.coerceAtLeast(3.8f)) * sc
                withTransform({ scale(scaleX = zoom, scaleY = zoom * backFlipY, pivot = Offset.Zero) }) {
                    if (!showPin) {
                        OverheadHolePath.reset()
                        OverheadHolePath.addOval(Rect(-flipHoleR, -flipHoleR, flipHoleR, flipHoleR))
                        clipPath(OverheadHolePath, clipOp = ClipOp.Difference) {
                            flipBmp?.let { sprite(it, Rect(-halfPx, -halfPx, halfPx, halfPx)) }
                            if (isSingle || flipTrackCount < 3) {
                                for (divR in scene.table.grooveBand.dividers) {
                                    drawCircle(Color.White.copy(alpha = 0.09f), divR * sc, Offset.Zero, style = Stroke(1.6f * sc))
                                }
                            }
                            drawLabel(scene, playing, shape, Offset.Zero, displaySideB, showSpindle = false)
                        }
                        drawCircle(Color(0xFF14110E).copy(alpha = 0.85f), flipHoleR, Offset.Zero, style = Stroke(width = (1.4f * sc).coerceAtLeast(1f)))
                    } else {
                        flipBmp?.let { sprite(it, Rect(-halfPx, -halfPx, halfPx, halfPx)) }
                        if (isSingle || flipTrackCount < 3) {
                            for (divR in scene.table.grooveBand.dividers) {
                                drawCircle(Color.White.copy(alpha = 0.09f), divR * sc, Offset.Zero, style = Stroke(1.6f * sc))
                            }
                        }
                        drawLabel(scene, playing, shape, Offset.Zero, displaySideB, showSpindle = true)
                    }
                    with(HopVinylShader) {
                        drawVinylMaterialLighting(
                            discRadius = halfPx,
                            labelRadius = shape.labelRadius * sc,
                            pitchDeg = flipDeg,
                            backFlipY = backFlipY,
                            glossStrength = 0.38f + 0.16f * airArc,
                            scale = sc,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawLabel(
    scene: HopScene,
    playing: HopNowPlaying,
    shape: RecordShape,
    at: Offset,
    displaySideB: Boolean = playing.isSideB,
    showSpindle: Boolean = true,
) {
    val scale = scene.layout.scale
    val radius = (shape.labelRadius + 0.6f) * scale
    val info = playing.info
    val verifiedLabel = if (info?.isVerifiedVinylLabel == true) info.labelArt else null
    if (verifiedLabel != null) {
        // Verified exact-release vinyl Side A/B center label scan (clipped concentrically around spindle).
        val labelClip = Path().apply {
            addOval(Rect(at.x - radius, at.y - radius, at.x + radius, at.y + radius))
        }
        clipPath(labelClip) {
            sprite(verifiedLabel, Rect(at.x - radius, at.y - radius, at.x + radius, at.y + radius))
        }
        drawCircle(Color.Black.copy(alpha = 0.28f), radius, at, style = Stroke(0.9f * scale))
    } else {
        val paper = Color(0xFF000000 or scene.layout.manifest.labelColours[playing.labelColour])
        drawCircle(paper, radius, at)
        val ink = if (paper.red * 0.3f + paper.green * 0.59f + paper.blue * 0.11f > 0.55f) Ink else Color(0xFFF4EBD6)
        drawCircle(ink.copy(alpha = 0.45f), radius * 0.93f, at, style = Stroke(0.7f * scale))
        drawCircle(ink.copy(alpha = 0.24f), radius * 0.87f, at, style = Stroke(0.45f * scale))
        val wide = shape.labelRadius * 1.66f
        label(scene, scene.words.brand, Offset(at.x, at.y - shape.labelRadius * 0.54f * scale), shape.labelRadius * 0.122f, ink,
            wide, FontWeight.Bold, italic = true, family = FontFamily.Serif)
        label(scene, info?.title ?: playing.track.fileName.substringBeforeLast('.'),
            Offset(at.x, at.y + shape.labelRadius * 0.43f * scale), shape.labelRadius * 0.118f, ink, wide * 0.78f, lines = 2)
        label(scene, info?.artist.orEmpty(), Offset(at.x, at.y + shape.labelRadius * 0.72f * scale),
            shape.labelRadius * 0.095f, ink.copy(alpha = 0.85f), wide * 0.54f, FontWeight.Normal)
        val rpm = if (scene.table.format == HopFormat.SINGLE) scene.words.speed45 else scene.words.speed33
        label(scene, rpm, Offset(at.x - shape.labelRadius * 0.62f * scale, at.y), shape.labelRadius * 0.092f, ink,
            shape.labelRadius * 0.46f, FontWeight.Bold)
        label(scene, if (displaySideB) "SIDE B" else "SIDE A", Offset(at.x + shape.labelRadius * 0.58f * scale, at.y), shape.labelRadius * 0.078f,
            ink.copy(alpha = 0.85f), shape.labelRadius * 0.52f, FontWeight.Bold)
    }
    if (scene.table.format == HopFormat.SINGLE && showSpindle) {
        val hole = shape.holeRadius * scale
        drawCircle(Color(0xFF0B0A09), hole, at)
        scene.art.sprite("adapter-45.webp")?.let { sprite(it, Rect(at.x - hole, at.y - hole, at.x + hole, at.y + hole)) }
    }
    // The spindle shows through the centre hole only when the vinyl is seated on the platter;
    // when lifted/sliding, the real transparent ClipOp.Difference hole shows the deck underneath.
    if (showSpindle) {
        drawCircle(Color(0xFF0B0A09), shape.holeRadius.coerceAtMost(3.2f) * scale, at)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFF2E9D8), Color(0xFF8C8273)), at, 2.4f * scale), 2.2f * scale, at)
    }
}

private fun DrawScope.drawOverheadDiscBody(
    scene: HopScene,
    playing: HopNowPlaying,
    shape: RecordShape,
    at: Offset,
    halfPx: Float,
    angle: Float,
    isSingle: Boolean,
    useProportional: Boolean,
    usesBakedRings: Boolean,
    discImg: ImageBitmap?,
) {
    val layout = scene.layout
    val band = scene.table.grooveBand
    if (usesBakedRings) {
        discImg?.let { sprite(it, Rect(at.x - halfPx, at.y - halfPx, at.x + halfPx, at.y + halfPx)) }
        if (useProportional) {
            for (divR in band.dividers) {
                val rPx = divR * layout.scale
                drawCircle(Color(0xFF0A0908).copy(alpha = 0.80f), rPx, at, style = Stroke(width = 3.0f * layout.scale))
                drawCircle(Color.White.copy(alpha = 0.22f), rPx + 1.6f * layout.scale, at, style = Stroke(width = 0.7f * layout.scale))
                drawCircle(Color.White.copy(alpha = 0.14f), rPx - 1.6f * layout.scale, at, style = Stroke(width = 0.6f * layout.scale))
            }
        }
    } else {
        rotate(angle, at) {
            discImg?.let { sprite(it, Rect(at.x - halfPx, at.y - halfPx, at.x + halfPx, at.y + halfPx)) }
        }
        for (divR in band.dividers) {
            drawCircle(
                Color.White.copy(alpha = 0.085f),
                radius = divR * layout.scale,
                center = at,
                style = Stroke(width = 1.6f * layout.scale),
            )
        }
    }
    val tier = scene.table.performanceGovernor.activeProfile.reflectionTier
    if (tier != HopReflectionTier.LOW) {
        with(HopLowAngleStage) {
            drawRotatingVinylSurfaceCues(
                center = at,
                discRadius = halfPx,
                labelRadius = shape.labelRadius * layout.scale,
                angleDeg = angle,
                strokeScale = layout.scale * 0.48f,
                includeSpecks = tier == HopReflectionTier.FULL,
            )
        }
    }
    if (playing.track.title.isEmpty() && isSingle) Unit
}

private fun DrawScope.drawSleeve(scene: HopScene, playing: HopNowPlaying, centre: DeckPoint, half: Float, alpha: Float) {
    val layout = scene.layout
    val box = layout.rect(DeckRect(centre.x - half, centre.y - half, centre.x + half, centre.y + half))
    drawRect(Color.Black.copy(alpha = 0.35f * alpha), box.topLeft + Offset(5f, 7f) * layout.scale, box.size)
    val own = playing.info?.art
    if (own != null) {
        sprite(own, box, alpha)
        return
    }
    scene.art.sprite("sleeve-goldenage-${playing.sleeve + 1}.webp")?.let { sprite(it, box, alpha) }
    val band = Rect(box.left, box.bottom - box.height * 0.26f, box.right, box.bottom)
    drawRect(PlateDark.copy(alpha = 0.86f * alpha), band.topLeft, band.size)
    label(scene, playing.info?.title ?: playing.track.fileName.substringBeforeLast('.'),
        Offset(box.center.x, band.top + band.height * 0.38f), half * 0.11f, Gold.copy(alpha = alpha), half * 1.8f, FontWeight.Bold)
    label(scene, scene.words.brand, Offset(box.center.x, band.top + band.height * 0.76f), half * 0.075f,
        GoldDim.copy(alpha = alpha), half * 1.8f, italic = true, family = FontFamily.Serif)
}

private fun DrawScope.drawTonearm(scene: HopScene) {
    val image = scene.art.sprite("tonearm.webp") ?: return
    val layout = scene.layout
    val manifest = layout.manifest
    val table = scene.table
    val pivot = layout.px(manifest.arm.pivot)
    val unit = layout.scale / manifest.pixelsPerUnit
    val box = Rect(
        Offset(pivot.x - manifest.armSpritePivot.x * layout.scale, pivot.y - manifest.armSpritePivot.y * layout.scale),
        Size(image.width * unit, image.height * unit),
    )
    val turn = manifest.arm.rotationAt(table.armRadius)
    val lift = table.lift
    // A raised arm throws its shadow farther from itself; keep pivot shadow tight so the gimbal collar stays crisp.
    val drop = Offset(2.2f + 5.5f * lift, 3.0f + 8.5f * lift) * layout.scale
    rotate(turn, pivot) {
        sprite(image, box.translate(rotated(drop, -turn)), filter = ColorFilter.tint(Color.Black.copy(alpha = 0.22f), BlendMode.SrcIn))
        scale(1f + 0.020f * lift, pivot) { sprite(image, box) }
    }
    // Warm stylus target lamp highlight illuminating the groove right beside the needle tip when motor runs.
    if (table.motor && table.shape.covers(table.armRadius)) {
        val stylusPx = layout.px(manifest.arm.stylusAt(table.armRadius))
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFFFFF4D2).copy(alpha = 0.42f), Color(0xFFFFC15E).copy(alpha = 0.14f), Color.Transparent),
                center = stylusPx,
                radius = 16f * layout.scale,
            ),
            radius = 16f * layout.scale,
            center = stylusPx,
        )
    }
}

private fun rotated(offset: Offset, degrees: Float): Offset {
    val radians = degrees * Math.PI / 180
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return Offset(offset.x * c - offset.y * s, offset.x * s + offset.y * c)
}

private fun DrawScope.drawMeters(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val housing = scene.art.sprite("vu-housing.webp") ?: return
    val frame = HopLayout.METERS
    sprite(housing, layout.rect(frame))
    val fit = frame.width / (housing.width / manifest.pixelsPerUnit)
    val levels = listOf(scene.state.vuLeft, scene.state.vuRight)
    for (index in 0..1) {
        val face = manifest.vuFaces[index]
        val window = layout.rect(DeckRect(frame.left + face.left * fit, frame.top + face.top * fit,
            frame.left + face.right * fit, frame.top + face.bottom * fit))
        val pivot = layout.px(frame.left + manifest.vuPivots[index].x * fit, frame.top + manifest.vuPivots[index].y * fit)
        val reach = manifest.vuNeedleLength * fit * layout.scale
        clipRect(window.left, window.top, window.right, window.bottom) {
            drawMeterScale(scene, pivot, reach, fit)
            val needle = meterPoint(pivot, reach, manifest.vuSweepDegrees, VuScale.deflection(levels[index]))
            drawLine(Ink.copy(alpha = 0.25f), pivot + Offset(1.5f, 1.5f) * layout.scale, needle + Offset(1.5f, 1.5f) * layout.scale,
                1.1f * layout.scale, StrokeCap.Round)
            drawLine(NeedleRed, pivot, needle, 1.1f * layout.scale, StrokeCap.Round)
            drawCircle(Color(0xFF1A1512), 11f * fit * layout.scale, pivot)
        }
    }
}

private fun meterPoint(pivot: Offset, reach: Float, sweep: Float, travel: Float): Offset {
    val radians = (-sweep + 2 * sweep * travel) * Math.PI / 180
    return Offset(pivot.x + reach * sin(radians).toFloat(), pivot.y - reach * cos(radians).toFloat())
}

private fun DrawScope.drawMeterScale(scene: HopScene, pivot: Offset, reach: Float, fit: Float) {
    val sweep = scene.layout.manifest.vuSweepDegrees
    val scale = scene.layout.scale
    val arc = reach * 0.84f
    val box = Rect(pivot.x - arc, pivot.y - arc, pivot.x + arc, pivot.y + arc)
    val zero = VuScale.MARKS.first { it.first == 0 }.second
    drawArc(Ink, -90f - sweep, 2 * sweep * zero, false, box.topLeft, box.size, style = Stroke(0.9f * fit * scale))
    drawArc(NeedleRed, -90f - sweep + 2 * sweep * zero, 2 * sweep * (1 - zero), false, box.topLeft, box.size,
        style = Stroke(3.2f * fit * scale))
    for ((decibels, at) in VuScale.MARKS) {
        val colour = if (decibels > 0) NeedleRed else Ink
        drawLine(colour, meterPoint(pivot, arc, sweep, at), meterPoint(pivot, reach * 0.93f, sweep, at), 1.1f * fit * scale)
        val words = if (decibels > 0) "+$decibels" else decibels.toString().removePrefix("-")
        label(scene, words, meterPoint(pivot, reach * 1.03f, sweep, at), 7.4f * fit, colour, 22f * fit, FontWeight.Bold)
    }
    label(scene, "VU", Offset(pivot.x, pivot.y - reach * 0.42f), 9f * fit, Ink.copy(alpha = 0.8f), 30f * fit, FontWeight.Bold)
}

private fun clock(frames: Double, sampleRate: Int): String {
    if (sampleRate <= 0) return "0:00"
    val seconds = (frames / sampleRate).toInt().coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

private fun DrawScope.drawPlate(scene: HopScene) {
    val layout = scene.layout
    val table = scene.table
    val box = layout.rect(HopLayout.PLATE)
    val corner = CornerRadius(4f * layout.scale)
    drawRoundRect(PlateDark, box.topLeft, box.size, corner)
    drawRoundRect(GoldDim, box.topLeft, box.size, corner, style = Stroke(0.8f * layout.scale))
    val playing = table.record
    val wide = HopLayout.COLUMN_WIDTH - 16f
    val middle = box.center.x
    val (first, second) = when {
        table.outputRefused -> scene.words.refused to ""
        playing == null -> scene.words.noRecord to ""
        table.failed -> scene.words.failed to playing.track.fileName
        else -> (playing.info?.title ?: playing.track.fileName.substringBeforeLast('.')) to playing.info?.artist.orEmpty()
    }
    label(scene, first, Offset(middle, box.top + 15f * layout.scale), 12.5f, Gold, wide, FontWeight.Bold)
    label(scene, second, Offset(middle, box.top + 31f * layout.scale), 9.5f, GoldDim, wide, FontWeight.Normal)
    if (playing == null || table.failed || table.totalFrames <= 0) return
    val preview = table.previewFrame()
    // In the run-out groove the side is over: the counter stays at the end while the platter turns on.
    val played = if (table.armMode == ArmMode.RUNOUT) table.totalFrames.toDouble() else scene.state.position
    val now = clock(preview ?: played, table.sampleRate)
    val whole = clock(table.totalFrames.toDouble(), table.sampleRate)
    val counter = if (scene.crateCount > 0) "   ${scene.crateIndex + 1} / ${scene.crateCount}" else ""
    label(scene, "$now / $whole$counter", Offset(middle, box.top + 49f * layout.scale), 10.5f,
        if (preview != null) Color(0xFFFFE9A8) else Gold, wide, FontWeight.Medium, family = FontFamily.Monospace)
}

private fun DrawScope.drawPanels(scene: HopScene) {
    val layout = scene.layout
    val manifest = layout.manifest
    val table = scene.table
    scene.art.sprite("panel-speed.webp")?.let { image ->
        val panel = HopLayout.SPEED_PANEL
        sprite(image, layout.rect(panel))
        val fit = panel.width / (image.width / manifest.pixelsPerUnit)
        val knob = layout.px(panel.left + manifest.speedKnob.centre.x * fit, panel.top + manifest.speedKnob.centre.y * fit)
        val mark = manifest.speedMarks[if (table.platterRpm == Rpm.RPM_45) 1 else 0]
        val toward = layout.px(panel.left + mark.x * fit, panel.top + mark.y * fit) - knob
        val unit = toward / toward.getDistance()
        val reach = manifest.speedKnob.radius * fit * layout.scale
        drawLine(Ink, knob + unit * (reach * 0.35f), knob + unit * (reach * 0.92f), 2.4f * fit * layout.scale, StrokeCap.Round)
    }
    scene.art.sprite("panel-lift.webp")?.let { image ->
        val panel = HopLayout.LIFT_PANEL
        sprite(image, layout.rect(panel))
        val fit = panel.width / (image.width / manifest.pixelsPerUnit)
        val slot = manifest.liftSlot
        val travel = slot.height - 22f
        val y = slot.bottom - 11f - travel * table.lift
        val at = layout.px(panel.left + slot.centre.x * fit, panel.top + y * fit)
        val size = Size(15f * fit * layout.scale, 9f * fit * layout.scale)
        val knobTop = Offset(at.x - size.width / 2, at.y - size.height / 2)
        drawRoundRect(Color.Black.copy(alpha = 0.4f), knobTop + Offset(1.2f, 1.8f) * layout.scale, size, CornerRadius(size.height / 3))
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFF4F0E8), Color(0xFF8E877B)), knobTop.y, knobTop.y + size.height),
            knobTop, size, CornerRadius(size.height / 3))
    }
    drawPitchPanel(scene)
    scene.art.sprite("crate.webp")?.let { sprite(it, layout.rect(HopLayout.CRATE)) }
    val crate = HopLayout.CRATE
    label(scene, scene.words.crate, layout.px(crate.centre.x, crate.bottom + 9f), 8.5f, Gold, crate.width, FontWeight.Bold)
    val hints = HopLayout.HINTS
    scene.words.hints.forEachIndexed { row, line ->
        label(scene, line, layout.px(hints.centre.x, hints.top + 9f + row * 15.5f), 8.2f, GoldDim, hints.width, FontWeight.Medium)
    }
}

/** Interactive brushed-aluminum manual Pitch ±8% strobe-sync fader with Quartz-Lock center indicator. */
private fun DrawScope.drawPitchPanel(scene: HopScene) {
    val layout = scene.layout
    val table = scene.table
    val scale = layout.scale
    val rect = layout.rect(HopLayout.PITCH_PANEL)
    val corner = CornerRadius(4f * scale)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFFD6CBB8), Color(0xFFB5A792), Color(0xFFC9BEA9)), rect.top, rect.bottom),
        rect.topLeft,
        rect.size,
        corner,
    )
    drawRoundRect(Color(0xFF473E34), rect.topLeft, rect.size, corner, style = Stroke(1.1f * scale))
    label(scene, scene.words.pitch, Offset(rect.center.x, rect.top + 11f * scale), 8.2f, Ink, HopLayout.PITCH_PANEL.width - 8f, FontWeight.ExtraBold)

    // Quartz-Lock / Strobe Sync status LED + signed readout.
    val synced = table.strobeLocked && table.pitchPercent == 0f
    val ledPos = Offset(rect.left + 16f * scale, rect.top + 25f * scale)
    val ledColor = when {
        synced -> SyncGreen
        table.motor -> StrobeOrange
        else -> Color(0xFF4C433B)
    }
    if (table.motor) {
        drawCircle(ledColor.copy(alpha = 0.35f), 6.5f * scale, ledPos)
    }
    drawCircle(ledColor, 3.2f * scale, ledPos)
    drawCircle(Ink.copy(alpha = 0.5f), 3.2f * scale, ledPos, style = Stroke(0.7f * scale))

    val pct = table.pitchPercent
    val sign = if (pct > 0f) "+" else ""
    val readout = if (synced) scene.words.strobeSync else "$sign${"%.1f".format(pct)}%"
    label(scene, readout, Offset(rect.center.x + 8f * scale, rect.top + 25f * scale), 8.4f,
        if (synced) Color(0xFF145C2E) else Ink, HopLayout.PITCH_PANEL.width - 24f, FontWeight.Bold, family = FontFamily.Monospace)

    // Horizontal fader track & engraved -8 / 0 / +8 scale marks.
    val trackLeft = rect.left + 12f * scale
    val trackRight = rect.right - 12f * scale
    val trackY = rect.top + 66f * scale
    val trackH = 7f * scale
    drawRoundRect(Color(0xFF211C17), Offset(trackLeft, trackY - trackH / 2), Size(trackRight - trackLeft, trackH), CornerRadius(trackH / 2))
    val marks = listOf(-8f to "-8", 0f to "0", 8f to "+8")
    for ((v, text) in marks) {
        val frac = (v + StrobePhysics.PITCH_RANGE_PERCENT) / (2f * StrobePhysics.PITCH_RANGE_PERCENT)
        val x = trackLeft + (trackRight - trackLeft) * frac
        drawLine(Ink.copy(alpha = if (v == 0f) 0.9f else 0.55f), Offset(x, trackY - 12f * scale), Offset(x, trackY - 5f * scale),
            (if (v == 0f) 1.5f else 0.9f) * scale)
        label(scene, text, Offset(x, trackY - 19f * scale), 6.8f, Ink, 24f, FontWeight.Bold)
    }

    // Tactile brushed-chrome fader thumb sliding cleanly across -8% .. +8%.
    val frac = (pct + StrobePhysics.PITCH_RANGE_PERCENT) / (2f * StrobePhysics.PITCH_RANGE_PERCENT)
    val thumbX = trackLeft + (trackRight - trackLeft) * frac
    val thumbW = 13f * scale
    val thumbH = 22f * scale
    val thumbTopLeft = Offset(thumbX - thumbW / 2f, trackY - thumbH / 2f)
    drawRoundRect(Color.Black.copy(alpha = 0.35f), thumbTopLeft + Offset(1.5f, 2f) * scale, Size(thumbW, thumbH), CornerRadius(2.5f * scale))
    drawRoundRect(
        Brush.horizontalGradient(listOf(Color(0xFFF6F2EA), Color(0xFF9E9689), Color(0xFFE7E1D5)), thumbTopLeft.x, thumbTopLeft.x + thumbW),
        thumbTopLeft,
        Size(thumbW, thumbH),
        CornerRadius(2.5f * scale),
    )
    drawLine(Ink, Offset(thumbX, thumbTopLeft.y + 3f * scale), Offset(thumbX, thumbTopLeft.y + thumbH - 3f * scale), 1.3f * scale)
    label(scene, "±8% STROBE", Offset(rect.center.x, rect.bottom - 10f * scale), 6.8f, Ink.copy(alpha = 0.75f),
        HopLayout.PITCH_PANEL.width - 8f, FontWeight.SemiBold)
}

/**
 * Recessed horizontal brushed-aluminum Pitch ±8% fader flush-mounted on the aluminum control plate (dual-screen mode)
 * so the listener can slide pitch left/right with a thumb while watching the illuminated platter strobe dots lock still.
 */
private fun DrawScope.drawDeckPitchSlider(scene: HopScene) {
    val layout = scene.layout
    val table = scene.table
    val scale = layout.scale
    val rect = layout.rect(HopLayout.DECK_PITCH_SLIDER)
    val corner = CornerRadius(3f * scale)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFF9F9483), Color(0xFFC4B9A6), Color(0xFFD8CEBC)), rect.top, rect.bottom),
        rect.topLeft,
        rect.size,
        corner,
    )
    drawRoundRect(Color(0xFF473E34), rect.topLeft, rect.size, corner, style = Stroke(0.9f * scale))
    val synced = table.strobeLocked && table.pitchPercent == 0f
    val ledColor = when {
        synced -> SyncGreen
        table.motor -> StrobeOrange
        else -> Color(0xFF4C433B)
    }
    val ledPos = Offset(rect.left + 8f * scale, rect.top + 7f * scale)
    if (table.motor) drawCircle(ledColor.copy(alpha = 0.35f), 4.5f * scale, ledPos)
    drawCircle(ledColor, 2.2f * scale, ledPos)
    val pct = table.pitchPercent
    val caption = if (synced) "PITCH · SYNC" else "PITCH ${if (pct > 0f) "+" else ""}${"%.1f".format(pct)}%"
    label(scene, caption, Offset(rect.center.x + 4f * scale, rect.top + 7f * scale), 5.6f, Ink, 78f, FontWeight.ExtraBold)
    label(scene, "−", Offset(rect.left + 6.5f * scale, rect.top + 19.5f * scale), 7.2f, Ink, 12f, FontWeight.ExtraBold)
    label(scene, "+", Offset(rect.right - 6.5f * scale, rect.top + 19.5f * scale), 7.2f, Ink, 12f, FontWeight.ExtraBold)

    val trackLeft = rect.left + 14f * scale
    val trackRight = rect.right - 14f * scale
    val trackY = rect.top + 19.5f * scale
    val trackH = 4.6f * scale
    drawRoundRect(Color(0xFF211C17), Offset(trackLeft, trackY - trackH / 2f), Size(trackRight - trackLeft, trackH), CornerRadius(trackH / 2f))
    val midX = (trackLeft + trackRight) / 2f
    drawLine(Ink.copy(alpha = 0.85f), Offset(midX, trackY - 5.5f * scale), Offset(midX, trackY + 5.5f * scale), 1f * scale)

    val frac = (pct + StrobePhysics.PITCH_RANGE_PERCENT) / (2f * StrobePhysics.PITCH_RANGE_PERCENT)
    val thumbX = trackLeft + (trackRight - trackLeft) * frac
    val thumbW = 10f * scale
    val thumbH = 12.5f * scale
    val tl = Offset(thumbX - thumbW / 2f, trackY - thumbH / 2f)
    drawRoundRect(Color.Black.copy(alpha = 0.35f), tl + Offset(1f, 1.2f) * scale, Size(thumbW, thumbH), CornerRadius(1.8f * scale))
    drawRoundRect(
        Brush.horizontalGradient(listOf(Color(0xFFF6F2EA), Color(0xFF9C9488), Color(0xFFE7E1D5)), tl.x, tl.x + thumbW),
        tl,
        Size(thumbW, thumbH),
        CornerRadius(1.8f * scale),
    )
    drawLine(Ink, Offset(thumbX, tl.y + 2f * scale), Offset(thumbX, tl.y + thumbH - 2f * scale), 1.1f * scale)
}

private fun DrawScope.drawLamps(scene: HopScene) {
    val table = scene.table
    val lamps = listOf(
        Triple(scene.words.vinyl, table.authentic, "lamp-amber.webp"),
        Triple(scene.words.reverse, table.reverse, "lamp-red.webp"),
        Triple(scene.words.single, table.format == HopFormat.SINGLE, "lamp-amber.webp"),
    )
    lamps.forEachIndexed { index, (caption, lit, litSprite) ->
        val box = scene.layout.lamp(index)
        scene.art.sprite(if (lit) litSprite else "lamp-off.webp")?.let { sprite(it, scene.layout.rect(box)) }
        label(scene, caption, scene.layout.px(box.centre.x, box.top - 9f), 8.5f, if (lit) Gold else GoldDim, box.width + 10f,
            FontWeight.Bold)
    }
}

private fun DrawScope.drawFocus(scene: HopScene) {
    val control = scene.focus ?: return
    val box = scene.layout.rect(scene.layout.bounds(control))
    val grow = 2.5f * scene.layout.scale
    val round = if (control.ordinal <= HopControl.STOP.ordinal) box.width else 5f * scene.layout.scale
    drawRoundRect(Color(0xFFFFD86B), box.topLeft - Offset(grow, grow), Size(box.width + 2 * grow, box.height + 2 * grow),
        CornerRadius(round), style = Stroke(2.2f * scene.layout.scale))
}

private fun ease(t: Float): Float = t * t * (3 - 2 * t)
