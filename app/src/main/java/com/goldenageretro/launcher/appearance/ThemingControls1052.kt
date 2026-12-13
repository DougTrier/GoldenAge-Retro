/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** How long a slider waits after the last change before keeping it, so one drag is one Undo step (baseline 1052). */
internal const val THEMING_SETTLE_MS = 500L

/**
 * One value chosen by sliding (baseline 1052): drag or tap along it, or move it with the controller's left and right
 * (one [step] a press; held keys repeat). It reads its value aloud to screen readers and accepts their set-value action.
 * [onChange] hears every move for the live preview; [onKeep] hears the value once it has settled.
 */
@Composable
internal fun ThemeSlider(theme: Theme, label: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float,
    shown: (Float) -> String, track: Brush? = null, onChange: (Float) -> Unit = {}, onKeep: (Float) -> Unit) {
    val generation = remember { Appearance.editorGeneration.value }
    var moving by remember(label) { mutableStateOf<Float?>(null) }
    var focused by remember { mutableStateOf(false) }
    val now = moving ?: value
    val keep by rememberUpdatedState(onKeep)
    val change by rememberUpdatedState(onChange)
    fun set(next: Float) {
        val snapped = (((next - range.start) / step).roundToInt() * step + range.start).coerceIn(range.start, range.endInclusive)
        moving = snapped
        change(snapped)
    }
    LaunchedEffect(moving) {
        val pending = moving ?: return@LaunchedEffect
        delay(THEMING_SETTLE_MS)
        Appearance.keepEditorEdit(generation) { keep(pending) }
        moving = null
    }
    val span = range.endInclusive - range.start
    val fraction = if (span <= 0f) 0f else (now - range.start) / span
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sliderHeight = maxOf(48.dp, theme.metric(MetricRole.COMPACT).dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy("$label: ${shown(now)}", theme, MetricRole.CAPTION, if (focused) ColorRole.FOCUS else ColorRole.TEXT)
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = sliderHeight).height(sliderHeight)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
                val delta = if (isRtl) -step else step
                when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { set(now - delta); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { set(now + delta); true }
                    else -> false
                }
            }
            .focusable()
            .semantics {
                contentDescription = label
                stateDescription = shown(now)
                progressBarRangeInfo = ProgressBarRangeInfo(now, range)
                setProgress { target -> set(target); true }
            }, contentAlignment = Alignment.CenterStart) {
            val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val trackWidth = maxWidth
            val knob = theme.metric(MetricRole.COMPACT).dp * 0.6f
            fun fractionFor(rawX: Float): Float {
                val raw = (rawX / width).coerceIn(0f, 1f)
                return if (isRtl) 1f - raw else raw
            }
            Box(Modifier.fillMaxWidth().fillMaxHeight()
                .pointerInput(range, step, isRtl) {
                    detectTapGestures { offset -> set(range.start + span * fractionFor(offset.x)) }
                }
                .pointerInput(range, step, isRtl) {
                    detectHorizontalDragGestures { change, _ -> set(range.start + span * fractionFor(change.position.x)) }
                }, contentAlignment = Alignment.CenterStart) {
                val defaultStops = listOf(theme.ink(ColorRole.MUTED), theme.ink(ColorRole.ACCENT))
                val resolvedTrack = track ?: Brush.horizontalGradient(if (isRtl) defaultStops.reversed() else defaultStops)
                Box(Modifier.fillMaxWidth().height(10.dp)
                    .background(resolvedTrack, RoundedCornerShape(5.dp))
                    .border(1.dp, theme.ink(ColorRole.MUTED).copy(alpha = 0.5f), RoundedCornerShape(5.dp)))
                Box(Modifier.offset(x = (trackWidth - knob) * fraction).size(knob)
                    .background(theme.ink(ColorRole.TEXT), CircleShape)
                    .border(if (focused) theme.metric(MetricRole.OUTLINE).dp else 2.dp,
                        theme.ink(if (focused) ColorRole.FOCUS else ColorRole.BACKGROUND), CircleShape))
            }
        }
    }
}

/** Swatches offered beside the sliders: the theme's own colours first, then a spread of common ones. */
private val SWATCHES = listOf(0xff000000L, 0xffffffffL, 0xff1e1e2eL, 0xff2e3440L, 0xffbf616aL, 0xffd08770L, 0xffebcb8bL,
    0xffa3be8cL, 0xff88c0d0L, 0xff5e81acL, 0xffb48eadL, 0xffffd700L)

/**
 * A colour chosen by three sliders, hue, colour strength and brightness, each moved by touch or controller (research:
 * one-axis sliders that answer arrow keys suit TV and controller use), or by a swatch; the exact code is under Advanced.
 * [onKeep] gets `#RRGGBB` once a slider settles or at once for a swatch or a typed code.
 */
@Composable
internal fun ColourPicker(theme: Theme, label: String, colour: Long, showCode: Boolean = true, onChange: (Long) -> Unit,
    onKeep: (String) -> Unit) {
    var hsv by remember(colour) { mutableStateOf(ThemeColor.toHsv(colour)) }
    var advanced by remember { mutableStateOf(false) }
    val shown = ThemeColor.fromHsv(hsv[0], hsv[1], hsv[2])
    fun update(h: Float = hsv[0], s: Float = hsv[1], v: Float = hsv[2]) {
        hsv = floatArrayOf(h, s, v); onChange(ThemeColor.fromHsv(h, s, v))
    }
    fun keep() = onKeep(ThemeColor.hex(ThemeColor.fromHsv(hsv[0], hsv[1], hsv[2])))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp / 2)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(theme.metric(MetricRole.COMPACT).dp).background(Color(shown), RoundedCornerShape(8.dp))
                .border(2.dp, theme.ink(ColorRole.MUTED), RoundedCornerShape(8.dp)))
            Copy("$label  ${ThemeColor.hex(shown)}", theme, MetricRole.CAPTION)
        }
        val hues = Brush.horizontalGradient((0..6).map { Color(ThemeColor.fromHsv(it * 60f, 1f, 1f)) })
        ThemeSlider(theme, stringResource(R.string.theming1052_hue), hsv[0], 0f..360f, 5f, { "${it.roundToInt()}°" },
            hues, onChange = { update(h = it) }) { keep() }
        ThemeSlider(theme, stringResource(R.string.theming1052_strength), hsv[1] * 100f, 0f..100f, 5f, { "${it.roundToInt()}%" },
            Brush.horizontalGradient(listOf(Color(ThemeColor.fromHsv(hsv[0], 0f, hsv[2])), Color(ThemeColor.fromHsv(hsv[0], 1f, hsv[2])))),
            onChange = { update(s = it / 100f) }) { keep() }
        ThemeSlider(theme, stringResource(R.string.theming1052_brightness), hsv[2] * 100f, 0f..100f, 5f, { "${it.roundToInt()}%" },
            Brush.horizontalGradient(listOf(Color.Black, Color(ThemeColor.fromHsv(hsv[0], hsv[1], 1f)))),
            onChange = { update(v = it / 100f) }) { keep() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val palette = (listOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.TEXT, ColorRole.ACCENT, ColorRole.FOCUS)
                .map { theme.color(it) } + SWATCHES).distinct()
            palette.forEach { swatch -> Swatch(theme, swatch) { hsv = ThemeColor.toHsv(swatch); onChange(swatch); onKeep(ThemeColor.hex(swatch)) } }
        }
        if (showCode) Action(stringResource(if (advanced) R.string.theming1052_hide_code else R.string.theming1052_show_code), theme, compact = true) {
            advanced = !advanced
        }
        if (showCode && advanced) {
            var typed by remember(colour) { mutableStateOf(ThemeColor.hex(colour)) }
            SignInField(theme, stringResource(R.string.theming1052_code), typed, secret = false) { text ->
                typed = text.take(7)
                ThemeColor.parse(typed)?.let { parsed -> hsv = ThemeColor.toHsv(parsed); onChange(parsed); onKeep(ThemeColor.hex(parsed)) }
            }
        }
    }
}

/** One swatch: a colour square a press chooses; its colour code is its accessible name (DEF-03/04). */
@Composable
private fun Swatch(theme: Theme, colour: Long, onPick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val side = theme.metric(MetricRole.ACTION).dp * 0.75f
    val hex = ThemeColor.hex(colour)
    Box(
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClickLabel = hex, onClick = onPick)
            .semantics { contentDescription = hex },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.width(side).height(side)
                .background(Color(colour), RoundedCornerShape(8.dp))
                .border(if (focused) theme.metric(MetricRole.OUTLINE).dp else 1.dp,
                    if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED), RoundedCornerShape(8.dp)),
        )
    }
}
