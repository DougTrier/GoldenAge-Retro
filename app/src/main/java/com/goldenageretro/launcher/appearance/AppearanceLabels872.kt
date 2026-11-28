/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.TypeRole

/** Display names are resources; durable keys remain the original enum keys. */
internal fun colourLabel872(role: ColorRole): Int = COLOURS.getValue(role)
internal fun metricLabel872(role: MetricRole): Int = METRICS.getValue(role)
internal fun fontLabel872(role: TypeRole): Int = FONTS.getValue(role)

private val COLOURS = mapOf(
    ColorRole.BACKGROUND to R.string.look872_colours_background,
    ColorRole.SURFACE to R.string.look872_colours_surface,
    ColorRole.TEXT to R.string.look872_colours_text,
    ColorRole.MUTED to R.string.look872_colours_muted,
    ColorRole.ACCENT to R.string.look872_colours_accent,
    ColorRole.FOCUS to R.string.look872_colours_focus,
    ColorRole.INSET to R.string.look872_colours_inset,
    ColorRole.TERMINAL to R.string.look872_colours_terminal,
    ColorRole.TERMINAL_TEXT to R.string.look872_colours_terminal_text,
    ColorRole.TERMINAL_GREEN to R.string.look872_colours_terminal_green,
    ColorRole.RECORD to R.string.look872_colours_record,
    ColorRole.CABINET to R.string.look872_colours_cabinet,
    ColorRole.TRIM to R.string.look872_colours_trim,
    ColorRole.CHROME to R.string.look872_colours_chrome,
    ColorRole.CHROME_SHADE to R.string.look872_colours_chrome_shade,
    ColorRole.REEL to R.string.look872_colours_reel,
    ColorRole.REEL_TEXT to R.string.look872_colours_reel_text,
    ColorRole.PAYLINE to R.string.look872_colours_payline,
    ColorRole.BULB to R.string.look872_colours_bulb,
    ColorRole.LEVER to R.string.look872_colours_lever,
    ColorRole.NIGHT to R.string.look872_colours_night,
    ColorRole.NEON to R.string.look872_colours_neon,
)

private val METRICS = mapOf(
    MetricRole.BODY to R.string.look872_metrics_body,
    MetricRole.TITLE to R.string.look872_metrics_title,
    MetricRole.BRAND to R.string.look872_metrics_brand,
    MetricRole.GAP to R.string.look872_metrics_gap,
    MetricRole.PADDING to R.string.look872_metrics_padding,
    MetricRole.CORNER to R.string.look872_metrics_corner,
    MetricRole.ACTION to R.string.look872_metrics_action,
    MetricRole.OUTLINE to R.string.look872_metrics_outline,
    MetricRole.HEAD to R.string.look872_metrics_head,
    MetricRole.CAPTION to R.string.look872_metrics_caption,
    MetricRole.COMPACT to R.string.look872_metrics_compact,
    MetricRole.BACKDROP_SHADE to R.string.look872_metrics_backdrop_shade,
    MetricRole.GLASS to R.string.look872_metrics_glass,
    MetricRole.SCANLINES to R.string.look1075_scanlines,
)

private val FONTS = mapOf(
    TypeRole.BODY to R.string.look872_fonts_body,
    TypeRole.TITLE to R.string.look872_fonts_title,
    TypeRole.BRAND to R.string.look872_fonts_brand,
    TypeRole.TERMINAL to R.string.look872_fonts_terminal,
)
