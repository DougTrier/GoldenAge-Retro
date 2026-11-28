/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

/**
 * One colour stop of a [Gradient]: [offset] is the fraction along it from 0 to 1, and [color] is opaque ARGB. The class
 * itself checks nothing; theme data writes a stop `#RRGGBB@offset`, and the parser accepts 2 to 8 stops per gradient
 * with offsets from 0 to 1 that never decrease, the first at 0 and the last at 1.
 */
data class GradientStop(val offset: Float, val color: Long)

/** A linear gradient across the drawn text's bounding box: start and end are fractions of its width and height. */
data class Gradient(val startX: Float, val startY: Float, val endX: Float, val endY: Float, val stops: List<GradientStop>)

/**
 * The brand title treatment (DEFAULT-THEME-SPEC §4.1, IMPLEMENTATION-BASELINE-28). Lengths are measured at [designSize]
 * and scale with the brand text size; [swash] is SVG path data relative to the title's baseline origin.
 */
data class BrandTreatment(
    val gradient: Gradient,
    val shadow: Long,
    val shadowOffsetX: Float,
    val shadowOffsetY: Float,
    val shadowStroke: Float,
    val stroke: Float,
    val wordSpacing: Float,
    val designSize: Float,
    val swash: String,
    val swashStroke: Float,
    val neonInitials: Boolean,
    /** Size of the solid letters relative to the initials (Doug, September 25: "Smaller solid letters"). */
    val solidScale: Float,
) {
    /**
     * Character positions drawn fill-only when [neonInitials]: the first letter of each word, and any capital inside a word
     * (Doug, 2026-09-28: the A of "GoldenAge" in the same stripes as the G).
     */
    fun initials(text: String): List<Int> = if (!neonInitials) emptyList() else
        text.indices.filter { text[it].isLetter() && (it == 0 || text[it - 1].isWhitespace() || text[it].isUpperCase()) }

    /** Per-key values, so a theme import overrides each `brand.*` key alone. */
    internal fun values(): Map<String, Any> = mapOf(
        "brand.gradient" to gradient, "brand.shadow" to shadow, "brand.shadowOffset" to listOf(shadowOffsetX, shadowOffsetY),
        "brand.shadowStroke" to shadowStroke, "brand.stroke" to stroke, "brand.wordSpacing" to wordSpacing,
        "brand.designSize" to designSize, "brand.swash" to swash, "brand.swashStroke" to swashStroke, "brand.initials" to neonInitials,
        "brand.solidScale" to solidScale,
    )

    internal companion object {
        val KEYS = listOf("gradient", "shadow", "shadowOffset", "shadowStroke", "stroke", "wordSpacing", "designSize", "swash", "swashStroke", "initials", "solidScale")
            .map { "brand.$it" }

        private val SWASH = Regex("[MmLlHhVvQqTtCcSsZz0-9 ,.\\-]{1,120}")
        private val NUMBER = Regex("-?\\d{1,4}(\\.\\d{1,4})?")

        /** A single key's value if valid, else null. Parsing never throws on theme data. */
        fun validate(key: String, value: String): Any? = when (key) {
            "brand.gradient" -> gradient(value)
            "brand.shadow" -> color(value)
            "brand.shadowOffset" -> value.split(',').takeIf { it.size == 2 }?.map { length(it.trim(), -8f..8f) ?: return null }
            "brand.shadowStroke", "brand.stroke", "brand.swashStroke" -> length(value, 0f..8f)
            "brand.wordSpacing" -> length(value, 0f..64f)
            "brand.designSize" -> length(value, 8f..128f)?.takeIf { it > 0f }
            "brand.swash" -> value.takeIf { it.isEmpty() || (SWASH.matches(it) && it.first() in "Mm") }
            "brand.solidScale" -> length(value, .5f..1f)
            "brand.initials" -> when (value) { "neon" -> true; "solid" -> false; else -> null }
            else -> null
        }

        // Every value comes from values() or validate(), which give each key's type; brand.shadowOffset is a
        // List<Float>.
        @Suppress("UNCHECKED_CAST")
        fun build(values: Map<String, Any>): BrandTreatment {
            val offset = values.getValue("brand.shadowOffset") as List<Float>
            return BrandTreatment(
                gradient = values.getValue("brand.gradient") as Gradient,
                shadow = values.getValue("brand.shadow") as Long,
                shadowOffsetX = offset[0], shadowOffsetY = offset[1],
                shadowStroke = values.getValue("brand.shadowStroke") as Float,
                stroke = values.getValue("brand.stroke") as Float,
                wordSpacing = values.getValue("brand.wordSpacing") as Float,
                designSize = values.getValue("brand.designSize") as Float,
                swash = values.getValue("brand.swash") as String,
                swashStroke = values.getValue("brand.swashStroke") as Float,
                neonInitials = values.getValue("brand.initials") as Boolean,
                solidScale = values.getValue("brand.solidScale") as Float,
            )
        }

        private fun length(value: String, range: ClosedFloatingPointRange<Float>): Float? =
            value.takeIf { NUMBER.matches(it) }?.toFloatOrNull()?.takeIf { it.isFinite() && it in range }

        private fun color(value: String): Long? = if (value.matches(Regex("#[0-9a-fA-F]{6}"))) 0xff000000L or value.substring(1).toLong(16) else null

        /** `x0,y0,x1,y1;#RRGGBB@offset,...` with 2 to 8 stops, offsets ascending from 0 to 1. */
        private fun gradient(value: String): Gradient? {
            val halves = value.split(';')
            if (halves.size != 2) return null
            val points = halves[0].split(',').map { length(it.trim(), 0f..1f) ?: return null }
            if (points.size != 4 || (points[0] == points[2] && points[1] == points[3])) return null
            val stops = halves[1].split(',').map { stop ->
                val parts = stop.trim().split('@')
                if (parts.size != 2) return null
                GradientStop(length(parts[1], 0f..1f) ?: return null, color(parts[0]) ?: return null)
            }
            if (stops.size !in 2..8 || stops.first().offset != 0f || stops.last().offset != 1f) return null
            if (stops.zipWithNext().any { (a, b) -> b.offset < a.offset }) return null
            return Gradient(points[0], points[1], points[2], points[3], stops)
        }
    }
}
