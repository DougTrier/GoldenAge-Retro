/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.TypeRole

/**
 * A panel, styled as the theme's panel element (baseline 1052): its fill, opacity, roundness and text colour, each the
 * person's own, their "Match all" value or the theme's, with a subtle theme-aligned Midnight Glass rim.
 */
@Composable
internal fun Panel(theme: Theme, content: @Composable ColumnScope.() -> Unit) {
    val style = theme.element(ThemeElement.PANEL)
    val shape = elementShape(theme, style.round)
    val fill = Color(theme.surfaceFill(style.fill ?: theme.color(ColorRole.SURFACE))).copy(alpha = style.opacity ?: 0.92f)
    val rim = theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)
    CompositionLocalProvider(LocalElementText provides style.content.takeIf { it != theme.color(ColorRole.TEXT) }) {
        Column(
            Modifier.fillMaxWidth().background(fill, shape).border(1.dp, rim, shape)
                .padding(theme.metric(MetricRole.PADDING).dp),
            verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp), content = content,
        )
    }
}

/** Which element a panel-like surface is drawn as: a dialog inside [CompanionDialog], else a panel (baseline 1052). */
internal val LocalSurfaceElement = staticCompositionLocalOf { ThemeElement.PANEL }

/**
 * A panel-like surface in its element's fill, opacity and roundness (baseline 1052). The theme's own text colours are
 * drawn on it, so its fill is kept readable under them, changed as little as that needs.
 */
@Composable
internal fun Modifier.themedSurface(theme: Theme): Modifier {
    val style = theme.element(LocalSurfaceElement.current)
    val fill = theme.surfaceFill(style.fill ?: theme.color(ColorRole.SURFACE))
    return background(Color(fill).copy(alpha = style.opacity ?: 1f), elementShape(theme, style.round))
}

/** The text colour an element gives its plain text (TEXT), or null for the theme's (baseline 1052). */
internal val LocalElementText = staticCompositionLocalOf<Long?> { null }

/**
 * A rounded shape (baseline 1052). Roundness 50 makes a button-sized element a pill; on a larger surface the corner
 * stops
 * at half a button's height, so a panel or dialog stays a rounded rectangle and never clips its content into an oval.
 * The theme's corner size is the same scale's value, so an unset element draws as before.
 */
internal fun elementShape(theme: Theme, round: Float?): Shape {
    round ?: return RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val fraction = round.coerceIn(0f, 50f) / 50f
    val cap = theme.metric(MetricRole.ACTION) / 2f
    return RoundedCornerShape(ElementCorner(fraction, cap))
}

/** A corner [fraction] of the way to the smaller of half the shorter side and [capDp]. */
internal class ElementCorner(private val fraction: Float, private val capDp: Float) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float =
        fraction * minOf(shapeSize.minDimension / 2f, with(density) { capDp.dp.toPx() })
}

/**
 * A button. [primary] fills it with the accent colour (the one main action of a panel). [compact] draws it at the
 * theme's
 * compact height, as in concept R001, while its touch and focus target stays at least the action height (INV-51;
 * IMPLEMENTATION-BASELINE-50). [description] names an icon-only button for screen readers. [modifier] attaches
 * caller-owned focus to this action's actual touch/focus target (baseline257), preserving the default styling.
 */
// Scroll clips must not cut into an enlarged focus ring. Press feedback remains independent.
internal val LocalBoundedActionFocus = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalDenseToolbar = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun actionLabelInset(theme: Theme, compact: Boolean) = when {
    !compact -> (theme.metric(MetricRole.GAP) * 1.25f).dp
    LocalDenseToolbar.current -> 6.dp
    else -> (theme.metric(MetricRole.GAP) * 0.875f).dp
}

@Composable
internal fun Action(label: String, theme: Theme, modifier: Modifier = Modifier, primary: Boolean = false,
    compact: Boolean = false, description: String? = null, element: ThemeElement? = null,
    action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val view = LocalView.current
    val context = LocalContext.current
    val polished = rememberPolishedButtons() && !LocalBoundedActionFocus.current
    // Styled as its element (baseline 1052): a named one such as the Play button, else a primary or plain button.
    val style = theme.element(element ?: if (primary) ThemeElement.PRIMARY_BUTTON else ThemeElement.BUTTON)
    val shape = elementShape(theme, style.round)
    val focus = theme.ink(ColorRole.FOCUS)
    val edgeState = rememberAnimatedColor(if (focused) focus else Color(style.border ?: theme.color(ColorRole.ACCENT)))
    val fillState = style.fill?.let { rememberAnimatedColor(if (focused) focus else Color(it)) }
    val drawn = style.height?.dp
    val touch = maxOf(theme.metric(MetricRole.ACTION).dp, drawn ?: 0.dp)
    val outlineWidth = theme.metric(MetricRole.OUTLINE).dp
    Box(
        modifier.defaultMinSize(minWidth = touch, minHeight = touch)
            .tactileButtonMotion(pressed = pressed, focused = focused, polished = polished)
            .then(if (primary) Modifier.primaryFocus(LocalPrimary.current) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            // The drawn focus ring is the focus indication; the default one would shade the whole, larger touch area.
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button) {
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                action()
            }
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .defaultMinSize(
                    minWidth = style.width?.dp ?: if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
                    minHeight = drawn ?: if (compact) theme.metric(MetricRole.COMPACT).dp else touch,
                )
                .tileFrame(shape, outlineWidth, edgeState, fillState)
                .padding(horizontal = actionLabelInset(theme, compact)),
            contentAlignment = Alignment.Center,
        ) {
            // A filled button's text is its element's text colour, clamped to WCAG 4.5:1 against its surface (DEF-09).
            val hasFill = fillState != null
            val text = when {
                hasFill && focused -> ThemeColor.readable(theme.color(ColorRole.BACKGROUND), theme.color(ColorRole.FOCUS), 4.5)
                hasFill -> style.content ?: theme.color(ColorRole.BACKGROUND)
                focused -> ThemeColor.readable(theme.color(ColorRole.FOCUS), theme.color(ColorRole.SURFACE), 4.5)
                else -> style.content ?: theme.color(ColorRole.TEXT)
            }
            if (description != null) {
                Box(Modifier.clearAndSetSemantics {}) {
                    Copy(label, theme, size = if (compact) MetricRole.CAPTION else MetricRole.BODY, ink = text,
                        weight = if (hasFill) 600 else null, scale = if (compact) COMPACT_TEXT else 1f)
                }
            } else {
                Copy(label, theme, size = if (compact) MetricRole.CAPTION else MetricRole.BODY, ink = text,
                    weight = if (hasFill) 600 else null, scale = if (compact) COMPACT_TEXT else 1f)
            }
        }
    }
}

/** The plain button, for callers that pass their action positionally. */
@Composable
internal fun Action(label: String, theme: Theme, action: () -> Unit) =
    Action(label, theme, primary = false, action = action)

/** A compact button's label, between the caption and body sizes as in concept R001 (16 sp at the default theme). */
internal const val COMPACT_TEXT = 16f / 15f

/**
 * Themed text. Body and caption sizes use the body typeface, larger sizes the title typeface; [weight] overrides the
 * weight (semibold titles and names in concept R001).
 */
@Composable
internal fun Copy(text: String, theme: Theme, size: MetricRole = MetricRole.BODY, color: ColorRole = ColorRole.TEXT,
    brand: Boolean = false, weight: Int? = null, scale: Float = 1f, maxLines: Int = Int.MAX_VALUE,
    centred: Boolean = false, ink: Long? = null) {
    // Plain text inside a themed element takes that element's text colour (baseline 1052).
    val shownInk = ink ?: LocalElementText.current.takeIf { color == ColorRole.TEXT } ?: theme.color(color)
    val type = theme.typography(
        if (brand) TypeRole.BRAND
        else if (size == MetricRole.BODY || size == MetricRole.CAPTION) TypeRole.BODY else TypeRole.TITLE,
    )
    val shown = weight?.let { type.copy(weight = it) } ?: type
    BasicText(text, style = TextStyle(
        color = Color(shownInk), fontSize = (theme.metric(size) * scale).sp,
        fontFamily = fontFamily(shown),
        fontWeight = FontWeight(shown.weight),
        textAlign = if (centred) TextAlign.Center else TextAlign.Unspecified,
    ), maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
}

internal fun Theme.ink(role: ColorRole) = Color(color(role))
