/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.res.Resources
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.TypeRole
import com.goldenageretro.theme.Typeface

/** Typed theme projection only. No user CSS, paths, private pictures or imported font resources are served. */
internal object TransferWebTheme {
    private val bundled by lazy { ThemeResolver.bundled().resolve(emptyMap()).theme }
    private val assets = mapOf(
        "/assets/selawik-regular.ttf" to ("font/ttf" to R.font.selawik_regular),
        "/assets/selawik-semibold.ttf" to ("font/ttf" to R.font.selawik_semibold),
        "/assets/selawik-bold.ttf" to ("font/ttf" to R.font.selawik_bold),
        "/assets/monoton.ttf" to ("font/ttf" to R.font.monoton_regular),
        "/assets/vt323.ttf" to ("font/ttf" to R.font.vt323_regular),
        "/assets/arcade.webp" to ("image/webp" to R.drawable.backdrop_arcade),
    )

    fun stylesheet(): String = styles(Appearance.theme(bundled, Appearance.shown.value)) + TransferPage.CSS

    /** These exact packaged resources are public default artwork/fonts, not a general file endpoint. */
    fun asset(resources: Resources, path: String): Pair<String, ByteArray>? {
        val (type, id) = assets[path] ?: return null
        return resources.openRawResource(id).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var count = input.read(buffer)
            while (count > 0) {
                check(output.size() + count <= 1024 * 1024)
                output.write(buffer, 0, count); count = input.read(buffer)
            }
            check(count == -1)
            type to output.toByteArray()
        }
    }

    fun bundledAsset(path: String): Boolean = assets.containsKey(path)

    fun styles(theme: Theme): String = buildString {
        append(":root{")
        for (role in listOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.TEXT, ColorRole.MUTED,
            ColorRole.ACCENT, ColorRole.FOCUS, ColorRole.INSET)) {
            append("--").append(role.key).append(':').append(ThemeColor.hex(theme.color(role))).append(';')
        }
        for ((name, role) in mapOf("body-size" to MetricRole.BODY, "title-size" to MetricRole.TITLE,
            "head-size" to MetricRole.HEAD, "caption-size" to MetricRole.CAPTION, "brand-size" to MetricRole.BRAND,
            "corner" to MetricRole.CORNER, "action" to MetricRole.ACTION, "gap" to MetricRole.GAP)) {
            append("--").append(name).append(':').append(theme.metric(role)).append("px;")
        }
        for ((name, role) in mapOf("body" to TypeRole.BODY, "title" to TypeRole.TITLE, "brand" to TypeRole.BRAND)) {
            val typography = theme.typography(role)
            append("--").append(name).append("-family:").append(family(typography.family)).append(';')
            append("--").append(name).append("-weight:").append(typography.weight).append(';')
        }
        for ((name, element) in mapOf("button" to ThemeElement.BUTTON,
            "primary" to ThemeElement.PRIMARY_BUTTON, "panel" to ThemeElement.PANEL,
            "field" to ThemeElement.SEARCH_FIELD, "tab" to ThemeElement.TAB)) {
            val style = theme.element(element)
            append("--").append(name).append("-fill:").append(style.fill?.let(ThemeColor::hex) ?: "transparent")
                .append(';')
            append("--").append(name).append("-text:")
                .append(ThemeColor.hex(style.content ?: theme.color(ColorRole.TEXT))).append(';')
            append("--").append(name).append("-border:")
                .append(style.border?.let(ThemeColor::hex) ?: "transparent").append(';')
            append("--").append(name).append("-round:")
                .append(style.round ?: theme.metric(MetricRole.CORNER)).append("px;")
            append("--").append(name).append("-height:")
                .append(style.height ?: theme.metric(MetricRole.ACTION)).append("px;")
        }
        append("--glass:").append(theme.metric(MetricRole.GLASS) * 100).append("%;")
        val (shade, opacity) = theme.overlay()
        append("--shade:rgba(").append((shade shr 16) and 255).append(',')
            .append((shade shr 8) and 255).append(',').append(shade and 255).append(',').append(opacity).append(");")
        append("--backdrop:").append(if (theme.image(ImageRole.BACKDROP) == "arcade")
            "url('/assets/arcade.webp')" else "none").append(';')
        val gradient = theme.brand.gradient
        val angle = Math.toDegrees(kotlin.math.atan2((gradient.endX - gradient.startX).toDouble(),
            (gradient.startY - gradient.endY).toDouble()))
        append("--brand-gradient:linear-gradient(").append(angle).append("deg,")
        append(gradient.stops.joinToString(",") { ThemeColor.hex(it.color) + " " + it.offset * 100 + "%" })
        append(");}")
    }

    private fun family(value: Typeface): String = when (value) {
        Typeface.SELAWIK -> "Selawik,sans-serif"
        Typeface.MONOTON -> "Monoton,sans-serif"
        Typeface.VT323 -> "VT323,monospace"
        Typeface.SANS -> "sans-serif"
        Typeface.SERIF -> "serif"
        Typeface.MONO -> "monospace"
    }
}
