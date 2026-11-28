/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Colour arithmetic for the theming sliders and the readability rules (baseline 1052): opaque ARGB as theme data keeps
 * it, hue/saturation/brightness for the sliders, contrast as WCAG 2 defines it, and the smallest change that makes a
 * colour readable on another.
 */
object ThemeColor {
    /** `#RRGGBB` for an opaque ARGB colour. */
    fun hex(color: Long): String = "#%06X".format(color and 0xFFFFFF)

    /** An opaque colour from `#RRGGBB`, or null. */
    fun parse(value: String): Long? =
        if (value.matches(Regex("#[0-9a-fA-F]{6}"))) 0xff000000L or value.substring(1).toLong(16) else null

    /** Hue 0..360, saturation 0..1 and brightness 0..1 to an opaque colour. */
    fun fromHsv(hue: Float, saturation: Float, value: Float): Long {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1 - abs((h / 60f) % 2 - 1))
        val m = v - c
        val (r, g, b) = when ((h / 60f).toInt()) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        fun byte(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255).toLong()
        return 0xff000000L or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
    }

    /** Hue 0..360, saturation 0..1 and brightness 0..1 of an opaque colour. */
    fun toHsv(color: Long): FloatArray {
        val r = ((color shr 16) and 255) / 255f
        val g = ((color shr 8) and 255) / 255f
        val b = (color and 255) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val hue = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return floatArrayOf(hue, if (max == 0f) 0f else d / max, max)
    }

    fun luminance(color: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 255) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }

    fun contrast(a: Long, b: Long): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
    }

    private fun mix(a: Long, b: Long, t: Double): Long {
        fun ch(shift: Int): Long {
            val x = (a shr shift) and 255
            val y = (b shr shift) and 255
            return Math.round(x + (y - x) * t).coerceIn(0, 255)
        }
        return 0xff000000L or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** As [readable], reaching [ratio] on every one of [backgrounds]; white or black, whichever does best, when none can. */
    fun readableOnAll(color: Long, backgrounds: List<Long>, ratio: Double): Long {
        fun ok(c: Long) = backgrounds.all { contrast(c, it) >= ratio }
        if (ok(color)) return color
        for (step in 1..20) {
            val t = step / 20.0
            listOf(mix(color, 0xffffffffL, t), mix(color, 0xff000000L, t)).firstOrNull(::ok)?.let { return it }
        }
        return listOf(0xffffffffL, 0xff000000L).maxBy { c -> backgrounds.minOf { contrast(c, it) } }
    }

    /**
     * [color] itself when it reaches [ratio] on [background]; otherwise the closest colour toward white or black that does
     * (keeping its hue as far as it can), so a person's choice is changed as little as readability needs.
     */
    fun readable(color: Long, background: Long, ratio: Double): Long {
        if (contrast(color, background) >= ratio) return color
        for (step in 1..20) {
            val t = step / 20.0
            val candidates = listOf(mix(color, 0xffffffffL, t), mix(color, 0xff000000L, t))
                .filter { contrast(it, background) >= ratio }
            if (candidates.isNotEmpty()) return candidates.maxBy { contrast(it, background) }
        }
        return if (contrast(0xffffffffL, background) >= contrast(0xff000000L, background)) 0xffffffffL else 0xff000000L
    }
}
