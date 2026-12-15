/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Everything a listener can press. The first five are the deck's own buttons; the rest sit beside it. */
internal enum class HopControl { SPEED_33, SPEED_45, CUE, START, STOP, KNOB, LIFT, CRATE, VINYL, REVERSE, SINGLE }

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
)

/**
 * Where everything is, for one canvas size.
 *
 * The stage is designed on a fixed sheet, 900 by 506 deck units: the deck on the left at its own size and a
 * column of instruments on the right. One scale fits that sheet to the screen, so the same numbers place the
 * artwork, find a finger, and tell the tonearm where the record is.
 */
internal class HopLayout(val manifest: HopManifest, canvas: Size) {
    val scale: Float = minOf(canvas.width / STAGE_WIDTH, canvas.height / STAGE_HEIGHT)
    private val origin = Offset((canvas.width - STAGE_WIDTH * scale) / 2, (canvas.height - STAGE_HEIGHT * scale) / 2)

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
    fun controlAt(point: DeckPoint): HopControl? = HopControl.entries.firstOrNull { bounds(it).contains(point) }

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
        val METERS = DeckRect(COLUMN_LEFT, 8f, COLUMN_LEFT + COLUMN_WIDTH, 111.3f)
        val PLATE = DeckRect(COLUMN_LEFT, 120f, COLUMN_LEFT + COLUMN_WIDTH, 184f)
        val SPEED_PANEL = DeckRect(COLUMN_LEFT, 194f, COLUMN_LEFT + 117.8f, 308f)
        val LIFT_PANEL = DeckRect(COLUMN_LEFT + 126f, 194f, COLUMN_LEFT + 199.7f, 308f)
        val CRATE = DeckRect(COLUMN_LEFT + 206f, 196f, COLUMN_LEFT + 290f, 266f)
        val ANTI_SKATE = DeckRect(COLUMN_LEFT, 394f, COLUMN_LEFT + 79f, 498f)
        val HINTS = DeckRect(COLUMN_LEFT + 92f, 396f, COLUMN_LEFT + COLUMN_WIDTH, 498f)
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

internal fun DrawScope.drawHop(scene: HopScene) {
    drawRect(Brush.radialGradient(listOf(Color(0xFF2A2019), Color(0xFF0C0A08)), radius = size.maxDimension * 0.75f))
    drawDeck(scene)
    drawRecord(scene)
    drawTonearm(scene)
    drawMeters(scene)
    drawPlate(scene)
    drawPanels(scene)
    drawLamps(scene)
    drawFocus(scene)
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
    scene.art.sprite("deck.webp")?.let { sprite(it, layout.rect(DeckRect(0f, 0f, manifest.deckWidth, manifest.deckHeight))) }
    val table = scene.table
    // The power lamp is painted lit. With the motor off a shade goes over it.
    if (!table.motor) drawRect(Color.Black.copy(alpha = 0.62f), layout.rect(manifest.powerLamp).topLeft, layout.rect(manifest.powerLamp).size)
    lens(scene, "speed33", "lens-cue.webp", table.platterRpm == Rpm.RPM_33)
    lens(scene, "speed45", "lens-cue.webp", table.platterRpm == Rpm.RPM_45)
    lens(scene, "cue", "lens-cue.webp", table.armLifted && table.armMode != ArmMode.TRAVEL)
    lens(scene, "start", "lens-start.webp", table.motor)
    lens(scene, "stop", "lens-stop.webp", !table.motor && table.record != null)
}

private fun DrawScope.lens(scene: HopScene, button: String, spriteName: String, lit: Boolean) {
    if (!lit) return
    val disc = scene.layout.manifest.buttons[button] ?: return
    val image = scene.art.sprite(spriteName) ?: return
    val centre = scene.layout.px(disc.centre)
    val radius = disc.radius * 0.92f * scene.layout.scale
    sprite(image, Rect(centre.x - radius, centre.y - radius, centre.x + radius, centre.y + radius))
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
    val at = layout.px(centre)
    val angle = if (arrival >= 1f) table.platterDegrees(scene.state, scene.nowNanos) else 0f
    val radius = shape.radius * layout.scale
    rotate(angle, at) {
        scene.art.sprite(shape.sprite)?.let { sprite(it, Rect(at.x - radius, at.y - radius, at.x + radius, at.y + radius)) }
    }
    // Light on the vinyl stays where the lamp is while the record turns under it.
    val sheen = Color.White
    drawCircle(Brush.sweepGradient(listOf(sheen.copy(alpha = 0f), sheen.copy(alpha = 0.13f), sheen.copy(alpha = 0f),
        sheen.copy(alpha = 0f), sheen.copy(alpha = 0.09f), sheen.copy(alpha = 0f), sheen.copy(alpha = 0f)), at), radius * 0.985f, at)
    rotate(angle, at) { drawLabel(scene, playing, shape, at) }
    if (arrival < 1f) drawSleeve(scene, playing, DeckPoint(sleeveX, spindle.y), shape.radius * 1.04f, 1f - sleeveOut * 0.6f)
}

private fun DrawScope.drawLabel(scene: HopScene, playing: HopNowPlaying, shape: RecordShape, at: Offset) {
    val scale = scene.layout.scale
    val paper = Color(0xFF000000 or scene.layout.manifest.labelColours[playing.labelColour])
    val radius = (shape.labelRadius + 0.6f) * scale
    drawCircle(paper, radius, at)
    drawCircle(Ink.copy(alpha = 0.55f), radius * 0.93f, at, style = Stroke(0.5f * scale))
    val ink = if (paper.red * 0.3f + paper.green * 0.59f + paper.blue * 0.11f > 0.55f) Ink else Color(0xFFF4EBD6)
    val wide = shape.labelRadius * 1.5f
    label(scene, scene.words.brand, Offset(at.x, at.y - shape.labelRadius * 0.56f * scale), shape.labelRadius * 0.15f, ink,
        wide * 1.05f, FontWeight.Bold, italic = true, family = FontFamily.Serif)
    val info = playing.info
    label(scene, info?.title ?: playing.track.fileName.substringBeforeLast('.'),
        Offset(at.x, at.y + shape.labelRadius * 0.46f * scale), shape.labelRadius * 0.125f, ink, wide * 0.8f, lines = 2)
    label(scene, info?.artist.orEmpty(), Offset(at.x, at.y + shape.labelRadius * 0.74f * scale),
        shape.labelRadius * 0.1f, ink.copy(alpha = 0.85f), wide * 0.55f, FontWeight.Normal)
    val rpm = if (scene.table.format == HopFormat.SINGLE) scene.words.speed45 else scene.words.speed33
    label(scene, rpm, Offset(at.x - shape.labelRadius * 0.6f * scale, at.y), shape.labelRadius * 0.095f, ink,
        shape.labelRadius * 0.5f, FontWeight.Bold)
    if (scene.table.format == HopFormat.SINGLE) {
        val hole = shape.holeRadius * scale
        drawCircle(Color(0xFF0B0A09), hole, at)
        scene.art.sprite("adapter-45.webp")?.let { sprite(it, Rect(at.x - hole, at.y - hole, at.x + hole, at.y + hole)) }
    }
    // The spindle shows through the centre hole.
    drawCircle(Color(0xFF0B0A09), shape.holeRadius.coerceAtMost(3.2f) * scale, at)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFF2E9D8), Color(0xFF8C8273)), at, 2.4f * scale), 2.2f * scale, at)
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
    // A raised arm throws its shadow farther from itself; that is most of what tells the eye it is up.
    val drop = Offset(3f + 7f * lift, 4f + 10f * lift) * layout.scale
    rotate(turn, pivot) {
        sprite(image, box.translate(rotated(drop, -turn)), filter = ColorFilter.tint(Color.Black.copy(alpha = 0.30f), BlendMode.SrcIn))
        scale(1f + 0.022f * lift, pivot) { sprite(image, box) }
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
    scene.art.sprite("panel-anti-skate.webp")?.let { sprite(it, layout.rect(HopLayout.ANTI_SKATE)) }
    scene.art.sprite("crate.webp")?.let { sprite(it, layout.rect(HopLayout.CRATE)) }
    val crate = HopLayout.CRATE
    label(scene, scene.words.crate, layout.px(crate.centre.x, crate.bottom + 9f), 8.5f, Gold, crate.width, FontWeight.Bold)
    val hints = HopLayout.HINTS
    scene.words.hints.forEachIndexed { row, line ->
        label(scene, line, layout.px(hints.centre.x, hints.top + 9f + row * 15.5f), 8.6f, GoldDim, hints.width, FontWeight.Medium)
    }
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
