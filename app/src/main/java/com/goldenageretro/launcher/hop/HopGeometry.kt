/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on the deck, in deck units (one unit is one pixel of the source artwork's turntable). */
internal class DeckPoint(val x: Float, val y: Float) {
    fun distanceTo(other: DeckPoint): Float = hypot(x - other.x, y - other.y)
}

/** A record's playing surface: where the stylus may sit, from the lead-in at the rim to the run-out by the label. */
internal class RecordShape(
    val sprite: String,
    val radius: Float,
    val labelRadius: Float,
    val leadIn: Float,
    val leadOut: Float,
    val holeRadius: Float,
) {
    /** The stylus radius at [progress] through the side, 0 at the first groove and 1 at the last. */
    fun radiusAt(progress: Double): Float = (leadIn - (leadIn - leadOut) * progress.coerceIn(0.0, 1.0)).toFloat()

    /** How far through the side a stylus at [radius] is. The inverse of [radiusAt], clamped to the record. */
    fun progressAt(radius: Float): Double = ((leadIn - radius) / (leadIn - leadOut)).toDouble().coerceIn(0.0, 1.0)

    /** True where lowering the stylus would put it on this record at all, rather than on the mat beside it. */
    fun covers(stylusRadius: Float): Boolean = stylusRadius <= radius

    // The ungrooved lead-in is between the raised lip and the first music groove.
    val dropRadius: Float get() = radius * 0.98f
}

/**
 * Physically scaled RIAA groove-band geometry for one track on a 12-inch LP (22 min / 3.375 in radial travel)
 * or a 7-inch 45 RPM single (4.5 min / 1.25 in radial travel).
 *
 * Scales each track's radial travel proportionally to the album side's track count and duration so the tonearm
 * creeps inward at authentic real-world turntable speed, with subtle glossy inter-track rills between album tracks.
 */
/** One song's physical radial band on an album side (outerRadius > innerRadius in deck units). */
internal data class SideTrackBand(
    val trackIndex: Int,
    val outerRadius: Float,
    val innerRadius: Float,
    val durationSeconds: Double,
) {
    fun progressAt(radius: Float): Double {
        val span = (outerRadius - innerRadius).coerceAtLeast(1f)
        return ((outerRadius - radius) / span).coerceIn(0f, 1f).toDouble()
    }
}

internal data class GrooveBand(
    val outerRadius: Float,
    val innerRadius: Float,
    val dividers: List<Float> = emptyList(),
    val usesBakedRings: Boolean = false,
    val hasProportionalBands: Boolean = false,
    val allTrackBands: List<SideTrackBand> = emptyList(),
) {
    fun cueRadius(shape: RecordShape, sideTrackIndex: Int): Float =
        if (sideTrackIndex == 0) shape.dropRadius else outerRadius

    /** Glide into the moving first groove over the first second of playback, without delaying audio. */
    fun enteringRadius(shape: RecordShape, progress: Double, seconds: Double): Float {
        val t = seconds.coerceIn(0.0, 1.0).toFloat()
        val groove = radiusAt(progress)
        return groove + (shape.dropRadius - groove) * (1f - t * t * (3f - 2f * t))
    }

    fun radiusAt(progress: Double): Float {
        val t = progress.coerceIn(0.0, 1.0).toFloat()
        return outerRadius - t * (outerRadius - innerRadius)
    }

    fun progressAt(radius: Float): Double {
        val span = (outerRadius - innerRadius).coerceAtLeast(1f)
        return ((outerRadius - radius) / span).coerceIn(0f, 1f).toDouble()
    }

    /**
     * Resolves which song band on this album side a manually dropped needle at [radius] landed inside,
     * returning `(sideTrackIndex, seekProgressIn0to1)` so lifting the arm and dropping it into any visual band
     * cues directly into that song at the exact physical groove position!
     */
    fun trackAtRadius(radius: Float): Pair<Int, Double>? {
        if (allTrackBands.isEmpty()) return null
        // Exact hit inside a track band (including its leading separator margin).
        for (i in allTrackBands.indices) {
            val band = allTrackBands[i]
            val upperEdge = if (i == 0) band.outerRadius + 6f else (allTrackBands[i - 1].innerRadius + band.outerRadius) * 0.5f
            val lowerEdge = if (i == allTrackBands.lastIndex) band.innerRadius - 4f else (band.innerRadius + allTrackBands[i + 1].outerRadius) * 0.5f
            if (radius <= upperEdge && radius >= lowerEdge) {
                return band.trackIndex to band.progressAt(radius)
            }
        }
        val nearest = allTrackBands.minByOrNull { kotlin.math.abs((it.outerRadius + it.innerRadius) * 0.5f - radius) } ?: return null
        return nearest.trackIndex to nearest.progressAt(radius)
    }

    companion object {
        private const val LP_FULL_SIDE_SECONDS = 22.0 * 60.0
        private const val SINGLE_FULL_SIDE_SECONDS = 4.5 * 60.0

        // Exact normalized separator-ring radii measured directly from vinyl-rings-2/3/4/5.webp (outer -> inner).
        private val BAKED_RINGS_2 = listOf(0.718f, 0.498f) // 3 tracks -> 2 rings
        private val BAKED_RINGS_3 = listOf(0.774f, 0.602f, 0.430f) // 4 tracks -> 3 rings
        private val BAKED_RINGS_4 = listOf(0.810f, 0.666f, 0.530f, 0.398f) // 5 tracks -> 4 rings
        private val BAKED_RINGS_5 = listOf(0.834f, 0.706f, 0.574f, 0.450f, 0.342f) // 6+ tracks -> 5 rings

        fun compute(
            shape: RecordShape,
            isSingle: Boolean,
            trackDurationSeconds: Double,
            sideTrackIndex: Int = 0,
            sideTrackCount: Int = 1,
            sideDurationsSeconds: List<Double> = emptyList(),
        ): GrooveBand {
            val totalSpan = (shape.leadIn - shape.leadOut).coerceAtLeast(1f)
            val count = sideTrackCount.coerceAtLeast(1)
            val idx = sideTrackIndex.coerceIn(0, count - 1)
            val refSideSeconds = if (isSingle) SINGLE_FULL_SIDE_SECONDS else LP_FULL_SIDE_SECONDS
            val durSec = trackDurationSeconds.takeIf { it > 10.0 } ?: (if (isSingle) 180.0 else 210.0)

            // Dynamic duration-proportional groove bands: a 7-minute track visibly spans 3.5x a 2-minute track!
            if (!isSingle && count >= 2 && sideDurationsSeconds.size == count && sideDurationsSeconds.all { it > 5.0 }) {
                val totalSideSec = sideDurationsSeconds.sum()
                // Fill 58%..94% of playable LP surface proportionally to side duration (leaving authentic dead-wax).
                val usedFraction = (totalSideSec / LP_FULL_SIDE_SECONDS).toFloat().coerceIn(0.58f, 0.94f)
                val usedSpan = totalSpan * usedFraction
                val rillGap = (2.8f).coerceAtMost(usedSpan / (count * 5f))
                val playableSpan = (usedSpan - rillGap * (count - 1)).coerceAtLeast(count * 3f)
                // Slight minimum weight floor (6%) ensures short interludes remain visually distinct & droppable.
                val rawWeights = sideDurationsSeconds.map { (it / totalSideSec).coerceAtLeast(0.06) }
                val weightSum = rawWeights.sum()
                val bands = ArrayList<SideTrackBand>(count)
                val divs = ArrayList<Float>(count - 1)
                var cursor = shape.leadIn - 1.5f
                for (i in 0 until count) {
                    val span = (playableSpan * (rawWeights[i] / weightSum)).toFloat().coerceAtLeast(2.5f)
                    val outer = cursor
                    val inner = (outer - span).coerceAtLeast(shape.leadOut)
                    bands.add(SideTrackBand(i, outer, inner, sideDurationsSeconds[i]))
                    if (i < count - 1) {
                        val divR = (inner - rillGap * 0.5f).coerceAtLeast(shape.leadOut + 0.5f)
                        divs.add(divR)
                        cursor = (inner - rillGap).coerceAtLeast(shape.leadOut + 1.5f)
                    }
                }
                val active = bands[idx]
                return GrooveBand(
                    outerRadius = active.outerRadius,
                    innerRadius = active.innerRadius,
                    dividers = divs,
                    usesBakedRings = false,
                    hasProportionalBands = true,
                    allTrackBands = bands,
                )
            }

            // The largest baked sprite has six bands. Give every track its own groove until timings arrive.
            if (!isSingle && count > BAKED_RINGS_5.size + 1) {
                val span = (shape.leadIn - 1.5f - shape.leadOut) / count
                val gap = (span * 0.12f).coerceAtMost(2.8f)
                val bands = List(count) { i ->
                    val outer = shape.leadIn - 1.5f - span * i
                    SideTrackBand(i, outer, outer - span + gap, durSec)
                }
                val dividers = List(count - 1) { bands[it].innerRadius - gap * 0.5f }
                return GrooveBand(bands[idx].outerRadius, bands[idx].innerRadius, dividers, allTrackBands = bands)
            }
            if (!isSingle && count >= 3) {
                val normRings = when (count) {
                    3 -> BAKED_RINGS_2
                    4 -> BAKED_RINGS_3
                    5 -> BAKED_RINGS_4
                    else -> BAKED_RINGS_5
                }
                val divs = normRings.map { it * shape.radius }
                val bands = ArrayList<SideTrackBand>(count)
                for (i in 0 until count) {
                    val o = if (i == 0) shape.leadIn - 1.5f else (divs[i - 1] - 2.8f).coerceAtLeast(shape.leadOut + 1.5f)
                    val inn = if (i < divs.size) {
                        (divs[i] + 2.0f).coerceAtLeast(shape.leadOut).coerceAtMost(o - 0.8f)
                    } else {
                        (shape.labelRadius + 3.5f).coerceAtLeast(shape.leadOut * 0.88f).coerceAtMost(o - 0.8f)
                    }
                    bands.add(SideTrackBand(i, o, inn, durSec))
                }
                val active = bands[idx]
                return GrooveBand(
                    outerRadius = active.outerRadius,
                    innerRadius = active.innerRadius,
                    dividers = divs,
                    usesBakedRings = true,
                    hasProportionalBands = false,
                    allTrackBands = bands,
                )
            }

            if (!isSingle && count == 2) {
                val usedSpan = totalSpan * 0.90f
                val bandSpan = usedSpan / 2f
                val divR = shape.leadIn - bandSpan
                val b0 = SideTrackBand(0, shape.leadIn - 1.5f, divR + 1.8f, durSec)
                val b1 = SideTrackBand(1, (divR - 2.8f).coerceAtLeast(shape.leadOut + 1f), shape.leadOut, durSec)
                val active = if (idx == 0) b0 else b1
                return GrooveBand(
                    outerRadius = active.outerRadius,
                    innerRadius = active.innerRadius,
                    dividers = listOf(divR),
                    usesBakedRings = false,
                    hasProportionalBands = false,
                    allTrackBands = listOf(b0, b1),
                )
            }

            val minFraction = if (isSingle) 0.55f else 0.24f
            val fraction = (durSec / refSideSeconds).toFloat().coerceIn(minFraction, 1.0f)
            val usedSpan = totalSpan * fraction
            val inn = (shape.leadIn - usedSpan).coerceAtLeast(shape.leadOut)
            return GrooveBand(
                outerRadius = shape.leadIn,
                innerRadius = inn,
                dividers = emptyList(),
                usesBakedRings = false,
                hasProportionalBands = false,
                allTrackBands = listOf(SideTrackBand(0, shape.leadIn, inn, durSec)),
            )
        }
    }
}

/**
 * The tonearm as a rigid bar swinging about its bearing.
 *
 * Everything the screen needs comes from one triangle: bearing, spindle, stylus. A stylus radius fixes the arm's
 * angle and an angle fixes the radius, so the arm's picture and the playing position can never disagree.
 * Angles are screen bearings in degrees, clockwise from the +x axis (y grows downward).
 */
internal class TonearmGeometry(
    val pivot: DeckPoint,
    val spindle: DeckPoint,
    spritePivot: DeckPoint,
    spriteStylus: DeckPoint,
    val restRadius: Float,
) {
    /** Bearing to stylus, in deck units. */
    val length: Float = spritePivot.distanceTo(spriteStylus)
    private val distance: Float = pivot.distanceTo(spindle)
    private val spindleBearing: Double = degrees(atan2((spindle.y - pivot.y).toDouble(), (spindle.x - pivot.x).toDouble()))
    private val spriteBearing: Double =
        degrees(atan2((spriteStylus.y - spritePivot.y).toDouble(), (spriteStylus.x - spritePivot.x).toDouble()))

    /** The nearest the stylus can come to the spindle, and the farthest it can swing away. */
    val innerLimit: Float = abs(length - distance) + 1f
    val outerLimit: Float = restRadius + REST_OVERSWING

    /** The bearing from the arm's pivot to its stylus when the stylus is [radius] from the spindle. */
    fun bearingAt(radius: Float): Double {
        val r = radius.coerceIn(innerLimit, length + distance - 1f).toDouble()
        val cosine = (length * length + distance * distance - r * r) / (2.0 * length * distance)
        // The arm sits on the near side of the line to the spindle: it swings in from the right toward the platter.
        return spindleBearing - degrees(acos(cosine.coerceIn(-1.0, 1.0)))
    }

    /** How far to turn the arm's sprite, about its pivot, to put the stylus at [radius]. */
    fun rotationAt(radius: Float): Float = (bearingAt(radius) - spriteBearing).toFloat()

    /** The stylus radius when the arm points along [bearing]. The inverse of [bearingAt]. */
    fun radiusAt(bearing: Double): Float {
        val between = radians((spindleBearing - bearing).coerceIn(0.0, 180.0))
        val squared = length * length + distance * distance - 2.0 * length * distance * cos(between)
        return sqrt(squared.coerceAtLeast(0.0)).toFloat()
    }

    /** Where the stylus is on the deck at [radius]. */
    fun stylusAt(radius: Float): DeckPoint {
        val bearing = radians(bearingAt(radius))
        return DeckPoint(pivot.x + length * cos(bearing).toFloat(), pivot.y + length * sin(bearing).toFloat())
    }

    /** The bearing from the pivot to an arbitrary deck point, for following a finger. */
    fun bearingTo(point: DeckPoint): Double =
        degrees(atan2((point.y - pivot.y).toDouble(), (point.x - pivot.x).toDouble()))

    private companion object {
        const val REST_OVERSWING = 6f
        fun degrees(radians: Double): Double = radians * 180.0 / Math.PI
        fun radians(degrees: Double): Double = degrees * Math.PI / 180.0
    }
}

/** How an analogue VU needle answers a level. */
internal object VuScale {
    /** Linear RMS that reads 0 VU: 12 dB below full scale, so ordinary music sits around the top of the black. */
    const val REFERENCE = 0.25

    /** The printed scale: decibels against where along the arc they sit, 0 at the left stop and 1 at the right. */
    val MARKS: List<Pair<Int, Float>> = listOf(
        -20 to 0.0f, -10 to 0.24f, -7 to 0.38f, -5 to 0.5f, -3 to 0.62f, 0 to 0.8f, 3 to 1.0f,
    )

    /** Needle travel for a linear level: 0 at rest on the left stop, 1 hard against the right. Silence is exactly 0. */
    fun deflection(level: Double): Float {
        if (level <= 0.0) return 0f
        val decibels = 20.0 * log10(level / REFERENCE)
        if (decibels <= MARKS.first().first) return 0f
        if (decibels >= MARKS.last().first) return 1f
        val upper = MARKS.indexOfFirst { it.first >= decibels }
        val (lowDb, lowAt) = MARKS[upper - 1]
        val (highDb, highAt) = MARKS[upper]
        return lowAt + (highAt - lowAt) * ((decibels - lowDb) / (highDb - lowDb)).toFloat()
    }
}

/**
 * Optical stroboscopic dot physics for a vintage direct-drive platter rim illuminated by a 60 Hz neon strobe lamp.
 *
 * When the platter turns at exact nominal RPM (`drift == 0`), the illuminated dots appear optically frozen under the
 * orange strobe lamp. Running fast drifts them clockwise; running slow, spinning up, or braking drifts them backward.
 */
internal object StrobePhysics {
    const val PITCH_RANGE_PERCENT = 8.0f
    const val PITCH_STEP_PERCENT = 0.5f
    const val LOCK_TOLERANCE = 0.004
    const val MAIN_DOT_COUNT = 72
    const val FINE_DOT_COUNT = 96

    /** Real Technics SL-1200 4-row platter bevel calibration targets (+6%, +3.3%, 0% locked, -3.3%). */
    const val TARGET_PLUS_6 = 0.060
    const val TARGET_PLUS_33 = 0.033
    const val TARGET_NOMINAL = 0.000
    const val TARGET_MINUS_33 = -0.033

    /** Signed speed mismatch relative to nominal platter speed: 0.0 when locked, positive fast, negative slow. */
    fun driftRatio(actualRate: Double, nominalRate: Double): Double {
        if (nominalRate <= 0.0) return 0.0
        val signedNominal = if (actualRate < 0.0) -nominalRate else nominalRate
        return (actualRate - signedNominal) / nominalRate
    }

    /** Signed optical drift for a specific strobe row calibrated to freeze still at [targetPitchRatio]. */
    fun bandDriftRatio(actualRate: Double, nominalRate: Double, targetPitchRatio: Double): Double {
        if (nominalRate <= 0.0) return 0.0
        return driftRatio(actualRate, nominalRate * (1.0 + targetPitchRatio))
    }

    /** True when the motor is running and platter speed is locked within strobe-sync tolerance of nominal speed. */
    fun isLocked(motorOn: Boolean, actualRate: Double, nominalRate: Double): Boolean =
        motorOn && nominalRate > 0.0 && abs(abs(actualRate) - nominalRate) / nominalRate <= LOCK_TOLERANCE

    /** Advances normalized strobe dot phase (in [0, 1) dot-pitches) over [elapsedSeconds]. */
    fun advancePhase(currentPhase: Double, drift: Double, elapsedSeconds: Double, dotScale: Double = 1.0): Double {
        val next = currentPhase + drift * STROBE_DRIFT_DOTS_PER_SEC * dotScale * elapsedSeconds
        val wrapped = next % 1.0
        return if (wrapped < 0.0) wrapped + 1.0 else wrapped
    }

    fun clampPitch(percent: Float): Float = percent.coerceIn(-PITCH_RANGE_PERCENT, PITCH_RANGE_PERCENT)

    private const val STROBE_DRIFT_DOTS_PER_SEC = 22.0
}
