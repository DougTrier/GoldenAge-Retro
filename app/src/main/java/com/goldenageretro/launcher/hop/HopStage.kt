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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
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

internal fun DrawScope.drawHop(scene: HopScene) {
    drawRect(Brush.radialGradient(listOf(Color(0xFF2A2019), Color(0xFF0C0A08)), radius = size.maxDimension * 0.75f))
    drawDeck(scene)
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
    drawRect(Color(0xFF0C0A08))
    drawDeck(scene)
    drawPlatterStrobeAndSheen(scene)
    drawRecord(scene)
    drawTonearm(scene)
    drawDeckPitchSlider(scene)
    drawFocus(scene)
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
        sprite(deckImg, deckBox)
        // Physically spin the ENTIRE platter (cast-aluminum bevel rim + black rubber mat) around the spindle!
        val spindlePx = layout.px(manifest.spindle)
        val platterR = manifest.platterRadius * layout.scale
        val platterAngle = table.platterDegrees(scene.state, scene.nowNanos)
        val platterClip = Path().apply {
            addOval(Rect(spindlePx.x - platterR, spindlePx.y - platterR, spindlePx.x + platterR, spindlePx.y + platterR))
        }
        clipPath(platterClip) {
            rotate(platterAngle, spindlePx) {
                sprite(deckImg, deckBox)
            }
        }
    }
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
    val spindle = layout.px(manifest.spindle)
    val platterR = manifest.platterRadius * scale

    // Classic lower-left strobe illuminator tower position (~138 deg, right above the left edge of the nameplate).
    val lampDeg = 138.0
    val lampRad = Math.toRadians(lampDeg)
    val lampPos = Offset(
        spindle.x + cos(lampRad).toFloat() * (platterR * 1.035f),
        spindle.y + sin(lampRad).toFloat() * (platterR * 1.035f),
    )

    // Subtle brushed-aluminum specular rim sheen opposite the strobe tower + warm neon spill on the bevel.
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
        radius = platterR * 0.955f,
        center = spindle,
        style = Stroke(width = 16.5f * scale),
    )

    // Inside the orange neon strobe beam, softly feather-darken only the rim directly under the beam so the
    // stroboscopically illuminated optical dot bands read crisply (frozen at 0% sync, drifting when off-speed)
    // with zero hard arc boundary.
    if (table.motor) {
        val rimSpot = Offset(
            spindle.x + cos(lampRad).toFloat() * (platterR * 0.945f),
            spindle.y + sin(lampRad).toFloat() * (platterR * 0.945f),
        )
        drawCircle(
            Brush.radialGradient(
                listOf(
                    Color(0xFF18110A).copy(alpha = 0.56f),
                    Color(0xFF18110A).copy(alpha = 0.30f),
                    Color(0xFF18110A).copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = rimSpot,
                radius = 58f * scale,
            ),
            radius = platterR * 0.948f,
            center = spindle,
            style = Stroke(width = 17.5f * scale),
        )
    }

    // Choose optical stroboscopic phase while motor runs, or direct physical platter angle when coasting/stopped.
    val physicalTurns = table.platterDegrees(scene.state, scene.nowNanos) / 360.0
    val mainPhase = if (table.motor) table.strobePhase else (physicalTurns * StrobePhysics.MAIN_DOT_COUNT) % 1.0
    val finePhase = if (table.motor) table.strobeFinePhase else (physicalTurns * StrobePhysics.FINE_DOT_COUNT) % 1.0

    // Draw primary strobe dots (large pitch-lock row) + upper/lower fine reference rows on the platter bevel.
    drawStrobeBand(spindle, platterR * 0.950f, StrobePhysics.MAIN_DOT_COUNT, mainPhase, 2.15f * scale, lampDeg, motorGlow)
    drawStrobeBand(spindle, platterR * 0.916f, StrobePhysics.FINE_DOT_COUNT, finePhase, 1.20f * scale, lampDeg, motorGlow * 0.85f)
    drawStrobeBand(spindle, platterR * 0.980f, StrobePhysics.FINE_DOT_COUNT, finePhase, 1.15f * scale, lampDeg, motorGlow * 0.80f)

    // Warm orange-amber neon light cone cast from the strobe beacon onto the beveled platter edge.
    if (table.motor) {
        val pulse = 0.92f + 0.08f * sin((scene.nowNanos / 1e9) * 36.0).toFloat()
        drawCircle(
            Brush.radialGradient(
                listOf(
                    StrobeCore.copy(alpha = 0.55f * pulse),
                    StrobeOrange.copy(alpha = 0.36f * pulse),
                    StrobeOrange.copy(alpha = 0.08f * pulse),
                    Color.Transparent,
                ),
                center = lampPos,
                radius = 52f * scale,
            ),
            radius = 52f * scale,
            center = lampPos,
        )
    }

    // Physical compact chrome strobe beacon prism housing at the rim edge.
    drawCircle(Color(0xFF1D1A17), 7.4f * scale, lampPos)
    drawCircle(Color(0xFF8C857A), 6.2f * scale, lampPos, style = Stroke(1.3f * scale))
    val bulbColor = if (table.motor) StrobeCore else Color(0xFF5A331C)
    drawCircle(bulbColor, 3.1f * scale, lampPos)
    if (table.motor) {
        drawCircle(StrobeOrange.copy(alpha = 0.75f), 4.8f * scale, lampPos, style = Stroke(1.2f * scale))
    }
}

private fun DrawScope.drawStrobeBand(
    spindle: Offset,
    bandRadius: Float,
    count: Int,
    phase: Double,
    dotRadius: Float,
    lampDeg: Double,
    motorGlow: Float,
) {
    val stepDeg = 360.0 / count
    for (i in 0 until count) {
        val deg = (i + phase) * stepDeg
        val rad = Math.toRadians(deg)
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val pos = Offset(spindle.x + dx * bandRadius, spindle.y + dy * bandRadius)

        // Angular distance to the orange neon strobe beacon (138 deg) and studio reflection (-42 deg).
        var lampDelta = ((deg - lampDeg + 540.0) % 360.0) - 180.0
        lampDelta = kotlin.math.abs(lampDelta)
        val neonFocus = ((1.0 - (lampDelta / 58.0)).coerceIn(0.0, 1.0)).toFloat()
        val neonBoost = neonFocus * neonFocus * motorGlow

        var studioDelta = ((deg + 42.0 + 540.0) % 360.0) - 180.0
        studioDelta = kotlin.math.abs(studioDelta)
        val silverFocus = ((1.0 - (studioDelta / 72.0)).coerceIn(0.0, 1.0)).toFloat()

        val alpha = (0.16f + 0.30f * silverFocus * silverFocus + 0.68f * neonBoost).coerceAtMost(1f)
        val tint = if (neonBoost > 0.14f) {
            Color(
                red = (0.86f + 0.14f * neonBoost).coerceAtMost(1f),
                green = (0.64f + 0.30f * neonBoost).coerceAtMost(1f),
                blue = (0.36f + 0.38f * neonBoost * neonBoost).coerceAtMost(1f),
                alpha = alpha,
            )
        } else {
            Color(0xFFE7DFD0).copy(alpha = alpha)
        }
        drawCircle(tint, dotRadius * (1f + 0.25f * neonBoost), pos)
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
    val at = layout.px(centre)
    val angle = if (arrival >= 1f) table.platterDegrees(scene.state, scene.nowNanos) else 0f
    val radius = shape.radius * layout.scale
    rotate(angle, at) {
        scene.art.sprite(shape.sprite)?.let { sprite(it, Rect(at.x - radius, at.y - radius, at.x + radius, at.y + radius)) }
    }
    // Authentic anisotropic hourglass light sheen on micro-grooves + subtle studio rim glint.
    val sheen = Color.White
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
    rotate(angle, at) { drawLabel(scene, playing, shape, at) }
    if (arrival < 1f) drawSleeve(scene, playing, DeckPoint(sleeveX, spindle.y), shape.radius * 1.04f, 1f - sleeveOut * 0.6f)
}

private fun DrawScope.drawLabel(scene: HopScene, playing: HopNowPlaying, shape: RecordShape, at: Offset) {
    val scale = scene.layout.scale
    val paper = Color(0xFF000000 or scene.layout.manifest.labelColours[playing.labelColour])
    val radius = (shape.labelRadius + 0.6f) * scale
    drawCircle(paper, radius, at)
    val ink = if (paper.red * 0.3f + paper.green * 0.59f + paper.blue * 0.11f > 0.55f) Ink else Color(0xFFF4EBD6)
    drawCircle(ink.copy(alpha = 0.45f), radius * 0.93f, at, style = Stroke(0.7f * scale))
    drawCircle(ink.copy(alpha = 0.24f), radius * 0.87f, at, style = Stroke(0.45f * scale))
    val wide = shape.labelRadius * 1.66f
    label(scene, scene.words.brand, Offset(at.x, at.y - shape.labelRadius * 0.54f * scale), shape.labelRadius * 0.122f, ink,
        wide, FontWeight.Bold, italic = true, family = FontFamily.Serif)
    val info = playing.info
    label(scene, info?.title ?: playing.track.fileName.substringBeforeLast('.'),
        Offset(at.x, at.y + shape.labelRadius * 0.43f * scale), shape.labelRadius * 0.118f, ink, wide * 0.78f, lines = 2)
    label(scene, info?.artist.orEmpty(), Offset(at.x, at.y + shape.labelRadius * 0.72f * scale),
        shape.labelRadius * 0.095f, ink.copy(alpha = 0.85f), wide * 0.54f, FontWeight.Normal)
    val rpm = if (scene.table.format == HopFormat.SINGLE) scene.words.speed45 else scene.words.speed33
    label(scene, rpm, Offset(at.x - shape.labelRadius * 0.62f * scale, at.y), shape.labelRadius * 0.092f, ink,
        shape.labelRadius * 0.46f, FontWeight.Bold)
    label(scene, "STEREO", Offset(at.x + shape.labelRadius * 0.58f * scale, at.y), shape.labelRadius * 0.072f,
        ink.copy(alpha = 0.78f), shape.labelRadius * 0.52f, FontWeight.SemiBold)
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
