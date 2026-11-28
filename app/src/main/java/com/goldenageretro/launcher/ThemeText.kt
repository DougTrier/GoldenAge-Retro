/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import androidx.annotation.FontRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.goldenageretro.theme.BrandTreatment
import com.goldenageretro.theme.Gradient
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import com.goldenageretro.theme.Typeface
import com.goldenageretro.theme.Typography

/**
 * The bundled font file for a theme typography, or null for a platform family (IMPLEMENTATION-BASELINE-28). Selawik has
 * Regular, Semibold and Bold: 400 and 500 use Regular, 600 Semibold, 700 and above Bold (DEFAULT-THEME-SPEC §4).
 */
@FontRes internal fun fontResource(type: Typography): Int? = when (type.family) {
    Typeface.SELAWIK -> when {
        type.weight >= 700 -> R.font.selawik_bold
        type.weight >= 600 -> R.font.selawik_semibold
        else -> R.font.selawik_regular
    }
    Typeface.MONOTON -> R.font.monoton_regular
    Typeface.VT323 -> R.font.vt323_regular
    Typeface.SANS, Typeface.SERIF, Typeface.MONO -> null
}

/** Compose family for a theme typography. A bundled file is declared at the requested weight so nothing is synthesised. */
internal fun fontFamily(type: Typography): FontFamily = fontResource(type)?.let { FontFamily(Font(it, FontWeight(type.weight))) }
    ?: when (type.family) { Typeface.SERIF -> FontFamily.Serif; Typeface.MONO -> FontFamily.Monospace; else -> FontFamily.SansSerif }

/** The same choice for Android views (the second-screen Presentation). */
internal fun viewTypeface(resources: Resources, type: Typography): android.graphics.Typeface {
    val base = fontResource(type)?.let { resources.getFont(it) }
    return base ?: android.graphics.Typeface.create(
        when (type.family) { Typeface.SERIF -> android.graphics.Typeface.SERIF; Typeface.MONO -> android.graphics.Typeface.MONOSPACE
            else -> android.graphics.Typeface.SANS_SERIF }, type.weight, false)
}

/**
 * A theme gradient in bounding-box units, as SVG `objectBoundingBox` draws it, across [box] or across whatever the brush
 * paints (the text layout) when null. The box stretches the gradient, so its bands stay perpendicular in box units: for
 * a wide title the `0,0 → 0.25,1` bands run almost horizontally. The equivalent pixel-space gradient keeps the start
 * point and uses the direction v = (dx / w, dy / h) / |d|², ending at start + v / |v|².
 */
private fun Gradient.brush(box: Rect? = null): Brush = object : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val area = box ?: Rect(Offset.Zero, size)
        val dx = endX - startX; val dy = endY - startY; val length = dx * dx + dy * dy
        val vx = dx / area.width.coerceAtLeast(1f) / length; val vy = dy / area.height.coerceAtLeast(1f) / length
        val span = vx * vx + vy * vy
        val from = Offset(area.left + startX * area.width, area.top + startY * area.height)
        return LinearGradientShader(from = from, to = from + Offset(vx / span, vy / span),
            colors = stops.map { Color(it.color) }, colorStops = stops.map { it.offset })
    }
}

/**
 * The title text for one layer: word spacing on spaces, solid letters at [BrandTreatment.solidScale] of the brand size on
 * the shared baseline, and, in a stroke layer, the neon initials drawn as a plain fill instead. The fill layer above
 * covers that fill exactly, so only the solid letters gain the stroke that closes Monoton's stripes. (Compose skips a
 * gradient on a text span, so stroke and gradient belong to the whole text, not to spans.)
 */
internal fun brandText(text: String, brand: BrandTreatment, size: Float, stroked: Boolean): AnnotatedString = buildAnnotatedString {
    val initials = brand.initials(text).toSet()
    val spacing = (brand.wordSpacing * size / brand.designSize).sp
    text.forEachIndexed { index, char ->
        val style = when {
            char == ' ' -> SpanStyle(letterSpacing = spacing)
            index in initials -> if (stroked) SpanStyle(drawStyle = Fill) else null
            else -> SpanStyle(fontSize = (size * brand.solidScale).sp)
        }
        if (style == null) append(char) else withStyle(style) { append(char) }
    }
}

/**
 * The brand title with the theme's treatment (DEFAULT-THEME-SPEC §4.1): a shadow layer, a stroke on the solid letters
 * that fills Monoton's stripes, the gradient fill, and the swash. Word initials stay fill-only so their neon stripes show.
 * Every value comes from [Theme.brand]; lengths scale from its design size to the theme's brand size.
 */
@Composable
internal fun BrandTitle(text: String, theme: Theme, scale: Float = 1f) {
    val brand = theme.brand
    val type = theme.typography(TypeRole.BRAND)
    // [scale] shrinks the whole treatment together on a narrow screen (the approved phone design), never its proportions.
    val size = theme.metric(MetricRole.BRAND) * scale
    val unit = with(LocalDensity.current) { (size / brand.designSize).sp.toPx() }
    val gold = brand.gradient.brush()
    val base = TextStyle(fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight), fontSize = size.sp)

    val shadow = Color(brand.shadow)
    val shadowOffset = Modifier.offset(x = (brand.shadowOffsetX * unit).toDp(), y = (brand.shadowOffsetY * unit).toDp())
    var baseline by remember { mutableStateOf<Float?>(null) }
    // The swash is drawn for full-size letters; it follows the title's real width when the solid letters are smaller.
    val fullWidth = rememberTextMeasurer().measure(brandText(text, brand.copy(solidScale = 1f), size, stroked = false), base).size.width
    var width by remember { mutableStateOf(fullWidth) }
    val swash = remember(brand.swash) { brand.swash.takeIf { it.isNotEmpty() }?.let { PathParser().parsePathString(it).toPath() } }

    Box {
        BasicText(brandText(text, brand, size, stroked = false), shadowOffset.clearAndSetSemantics { }, style = base.copy(color = shadow))
        BasicText(brandText(text, brand, size, stroked = true), shadowOffset.clearAndSetSemantics { }, style = base.copy(color = shadow, drawStyle = Stroke(brand.shadowStroke * unit)))
        BasicText(brandText(text, brand, size, stroked = true), Modifier.clearAndSetSemantics { },
            style = base.copy(brush = gold, drawStyle = Stroke(brand.stroke * unit, join = StrokeJoin.Round)))
        BasicText(brandText(text, brand, size, stroked = false), Modifier.drawBehind {
            val line = baseline ?: return@drawBehind
            val path = swash ?: return@drawBehind
            val scaled = Path().apply { addPath(path); transform(Matrix().apply { scale(unit * width / fullWidth.coerceAtLeast(1), unit) }) }
            translate(top = line) {
                drawPath(scaled, brand.gradient.brush(scaled.getBounds()), style = Stroke(brand.swashStroke * unit))
            }
        }, style = base.copy(brush = gold), onTextLayout = { baseline = it.firstBaseline; width = it.size.width })
    }
}

@Composable
private fun Float.toDp() = with(LocalDensity.current) { this@toDp.toDp() }
