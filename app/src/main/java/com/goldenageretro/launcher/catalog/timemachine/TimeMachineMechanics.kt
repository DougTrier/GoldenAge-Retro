/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal object TimeMachinePalette {
    val BrassBright = Color(0xFFE4BE6B)
    val BrassMid = Color(0xFFB5893D)
    val BrassDeep = Color(0xFF5D421A)
    val SteelDark = Color(0xFF282624)
    val SteelPlate = Color(0xFF3E3A35)
    val EngravedInk = Color(0xFF1D1408)
    val Parchment = Color(0xFFF3E2BA)
    val AmberGlow = Color(0xFFFFB648)
    val WarpRed = Color(0xFFFF3A2A)
    val FocusGold = Color(0xFFFFE082)
}

private val MONTH_RING = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")

/**
 * Heavy knurled brass combination-lock digit thumbwheel (`0`..`9`) with live cylindrical drag physics:
 * dragging up/down rolls the brass drum pixel-for-pixel with visible neighboring digits curving above
 * and below, snapping into mechanical brass detents with spring-pawl feel.
 */
@Composable
internal fun BrassDigitComboWheel(
    digit: Int,
    interactive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onStep: ((Int) -> Unit)? = null,
    height: Dp = 54.dp,
) {
    val cur = digit.coerceIn(0, 9)
    val prev = (cur - 1).mod(10).toString()
    val next = (cur + 1).mod(10).toString()
    BrassCylinderThumbwheel(
        prevLabel = prev,
        currentLabel = cur.toString(),
        nextLabel = next,
        wide = false,
        interactive = interactive,
        reducedMotion = reducedMotion,
        onStep = onStep,
        width = height * 0.72f,
        height = height,
        modifier = modifier,
    )
}

/**
 * Wide knurled brass combination-lock Month drum (`JAN`..`DEC`) with live cylindrical rolling physics.
 */
@Composable
internal fun BrassLabelComboWheel(
    label: String,
    interactive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onStep: ((Int) -> Unit)? = null,
    width: Dp = 74.dp,
    height: Dp = 54.dp,
) {
    val idx = MONTH_RING.indexOf(label.uppercase()).takeIf { it >= 0 } ?: 0
    val prev = MONTH_RING[(idx - 1).mod(12)]
    val next = MONTH_RING[(idx + 1).mod(12)]
    BrassCylinderThumbwheel(
        prevLabel = prev,
        currentLabel = label,
        nextLabel = next,
        wide = true,
        interactive = interactive,
        reducedMotion = reducedMotion,
        onStep = onStep,
        width = width,
        height = height,
        modifier = modifier,
    )
}

/**
 * Physical cylindrical brass combination-lock thumbwheel renderer.
 * Displays previous / current / next engraved faces curving over the knurled brass drum,
 * tracking vertical thumb drag continuously, plus top/bottom tap and D-pad Up/Down control.
 */
@Composable
private fun BrassCylinderThumbwheel(
    prevLabel: String,
    currentLabel: String,
    nextLabel: String,
    wide: Boolean,
    interactive: Boolean,
    reducedMotion: Boolean,
    onStep: ((Int) -> Unit)?,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val blankBmp = rememberTimeMachineSprite(
        if (wide) TimeMachineAssetKeys.WHEEL_BLANK_WIDE else TimeMachineAssetKeys.WHEEL_BLANK_NARROW,
    )
    val scope = rememberCoroutineScope()
    val latestStep by rememberUpdatedState(onStep)
    val rollOffset = remember { Animatable(0f) } // -1f..+1f normalized cylinder slot offset
    var focused by remember { mutableStateOf(false) }

    fun triggerDetentStep(delta: Int) {
        val cb = latestStep ?: return
        cb(delta)
        if (!reducedMotion) {
            scope.launch {
                // Start slightly behind the new digit and spring cleanly into the mechanical pawl detent!
                rollOffset.snapTo(if (delta > 0) 0.55f else -0.55f)
                rollOffset.animateTo(0f, spring(dampingRatio = 0.62f, stiffness = 520f))
            }
        }
    }

    val wheelDesc = stringResource(R.string.tm_a11y_dial_next)
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier.width(width).height(height).clip(shape).clipToBounds()
            .then(
                if (focused) Modifier.border(2.dp, TimeMachinePalette.FocusGold, shape)
                else if (interactive) Modifier.border(1.2.dp, TimeMachinePalette.BrassBright.copy(alpha = 0.70f), shape)
                else Modifier.border(1.dp, TimeMachinePalette.BrassDeep.copy(alpha = 0.70f), shape),
            )
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (interactive && onStep != null) {
                    Modifier.semantics { contentDescription = "$wheelDesc ($currentLabel)" }
                        .onPreviewKeyEvent { ev ->
                            val native = ev.nativeKeyEvent
                            if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                            when (native.keyCode) {
                                KeyEvent.KEYCODE_DPAD_UP -> { triggerDetentStep(+1); true }
                                KeyEvent.KEYCODE_DPAD_DOWN -> { triggerDetentStep(-1); true }
                                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                    triggerDetentStep(+1); true
                                }
                                else -> false
                            }
                        }
                        .focusable()
                        .pointerInput(Unit) {
                            val detentPx = (size.height * 0.42f).coerceAtLeast(22f)
                            val tapSlopPx = 8f
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val startY = down.position.y
                                var lastY = startY
                                var totalAbsDy = 0f
                                var dragAccumPx = 0f
                                var dragged = false
                                var activeId = down.id
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == activeId }
                                        ?: event.changes.firstOrNull()
                                        ?: break
                                    if (!change.pressed) {
                                        if (!dragged && totalAbsDy < tapSlopPx) {
                                            change.consume()
                                            if (startY < size.height * 0.5f) triggerDetentStep(+1) else triggerDetentStep(-1)
                                        } else {
                                            scope.launch {
                                                rollOffset.animateTo(0f, spring(dampingRatio = 0.60f, stiffness = 540f))
                                            }
                                        }
                                        break
                                    }
                                    val dy = change.position.y - lastY
                                    lastY = change.position.y
                                    totalAbsDy += abs(dy)
                                    if (totalAbsDy >= tapSlopPx || dragged) {
                                        dragged = true
                                        change.consume()
                                        dragAccumPx += dy
                                        val frac = dragAccumPx / detentPx
                                        when {
                                            frac <= -0.52f -> {
                                                latestStep?.invoke(+1)
                                                dragAccumPx += detentPx
                                                scope.launch {
                                                    rollOffset.snapTo((dragAccumPx / detentPx).coerceIn(-0.45f, 0.45f))
                                                }
                                            }
                                            frac >= 0.52f -> {
                                                latestStep?.invoke(-1)
                                                dragAccumPx -= detentPx
                                                scope.launch {
                                                    rollOffset.snapTo((dragAccumPx / detentPx).coerceIn(-0.45f, 0.45f))
                                                }
                                            }
                                            else -> {
                                                scope.launch {
                                                    rollOffset.snapTo(frac.coerceIn(-0.55f, 0.55f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                } else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 1. Knurled Brass Drum Base Shell
        if (blankBmp != null) {
            Image(
                bitmap = blankBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            ProceduralBrassWheel("", Modifier.fillMaxSize())
        }

        // 2. Three Cylindrical Rolling Engraved Faces (prev peeking above, current centered, next peeking below)
        val frac = rollOffset.value
        val baseFontSp = if (wide) (height.value * 0.31f).coerceIn(14f, 22f) else (height.value * 0.44f).coerceIn(18f, 28f)
        val entries = listOf(-1 to prevLabel, 0 to currentLabel, 1 to nextLabel)
        for ((slot, text) in entries) {
            val pos = slot + frac // -1 = top curve, 0 = center face, +1 = bottom curve
            if (abs(pos) > 1.25f) continue
            val angleRad = (pos * 0.92f).coerceIn(-1.45f, 1.45f)
            val cosA = cos(angleRad).coerceAtLeast(0.18f)
            val yShiftFraction = pos * 0.54f
            BasicText(
                text = text,
                style = TextStyle(
                    color = TimeMachinePalette.EngravedInk.copy(alpha = (cosA * 0.96f).coerceIn(0.22f, 1f)),
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = baseFontSp.sp,
                    letterSpacing = if (wide) 0.6.sp else 0.sp,
                ),
                maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    translationY = yShiftFraction * size.height * 1.45f
                    scaleY = cosA
                    scaleX = 0.88f + 0.12f * cosA
                },
            )
        }

        // 3. Realistic Cylindrical Depth Shading + Brass Side Alignment Index Pointers (real combination lock!)
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color(0xB80E0904),
                    0.22f to Color(0x280E0904),
                    0.46f to Color(0x1CFFF1C4),
                    0.78f to Color(0x280E0904),
                    1.00f to Color(0xBC0E0904),
                ),
            )
            if (interactive) {
                val midY = size.height * 0.5f
                val tri = 5.5f
                val leftPtr = Path().apply {
                    moveTo(0f, midY - tri)
                    lineTo(tri * 1.15f, midY)
                    lineTo(0f, midY + tri)
                    close()
                }
                val rightPtr = Path().apply {
                    moveTo(size.width, midY - tri)
                    lineTo(size.width - tri * 1.15f, midY)
                    lineTo(size.width, midY + tri)
                    close()
                }
                drawPath(leftPtr, TimeMachinePalette.FocusGold.copy(alpha = 0.85f))
                drawPath(rightPtr, TimeMachinePalette.FocusGold.copy(alpha = 0.85f))
            }
        }
    }
}

/**
 * Full 4-digit brass combination-lock Year + Month + Day drum bank with recessed brass frame.
 */
@Composable
internal fun BrassDateDrumBank(
    title: String,
    date: TemporalDate,
    precision: TemporalPrecision,
    interactive: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onAdjustYear: ((Int) -> Unit)? = null,
    onAdjustMonth: ((Int) -> Unit)? = null,
    onAdjustDay: ((Int) -> Unit)? = null,
    wheelHeight: Dp = 48.dp,
) {
    val digits = date.year.coerceIn(0, 9999).toString().padStart(4, '0').map { it - '0' }
    val dayDigits = date.day.coerceIn(1, 31).toString().padStart(2, '0').map { it - '0' }

    Column(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(TimeMachinePalette.SteelDark.copy(alpha = 0.92f))
            .border(1.5.dp, TimeMachinePalette.BrassMid.copy(alpha = 0.8f), RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        RivetedNameplate(text = title, height = 16.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Month brass combo wheel (shown for MONTH & DAY precision)
            if (precision == TemporalPrecision.MONTH || precision == TemporalPrecision.DAY) {
                BrassLabelComboWheel(
                    label = date.shortMonth(),
                    interactive = interactive,
                    reducedMotion = reducedMotion,
                    onStep = onAdjustMonth,
                    width = wheelHeight * 1.32f,
                    height = wheelHeight,
                )
            }
            // Day brass combo wheels (shown for DAY precision)
            if (precision == TemporalPrecision.DAY) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    BrassDigitComboWheel(dayDigits[0], interactive, reducedMotion, onStep = onAdjustDay?.let { fn -> { d -> fn(d * 10) } }, height = wheelHeight)
                    BrassDigitComboWheel(dayDigits[1], interactive, reducedMotion, onStep = onAdjustDay, height = wheelHeight)
                }
            }
            // 4-digit Year brass combination-lock wheels (thousands, hundreds, tens, ones independently interactive!)
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                BrassDigitComboWheel(
                    digits[0], interactive, reducedMotion,
                    onStep = onAdjustYear?.let { fn -> { d -> fn(if (d < 0) -100 else +100) } },
                    height = wheelHeight,
                )
                BrassDigitComboWheel(digits[1], interactive, reducedMotion, onStep = onAdjustYear?.let { fn -> { d -> fn(d * 100) } }, height = wheelHeight)
                BrassDigitComboWheel(digits[2], interactive, reducedMotion, onStep = onAdjustYear?.let { fn -> { d -> fn(d * 10) } }, height = wheelHeight)
                BrassDigitComboWheel(
                    digit = if (precision == TemporalPrecision.DECADE) 0 else digits[3],
                    interactive = interactive && precision != TemporalPrecision.DECADE,
                    reducedMotion = reducedMotion,
                    onStep = onAdjustYear,
                    height = wheelHeight,
                )
            }
        }
    }
}

/**
 * Arched antique-brass analog gauge with independently pivoting needle (needle-free face + separate needle).
 * [value] in `0f..1f` sweeps from `-52°` (left rest) through `0°` (mid) to `+52°` (redline).
 */
@Composable
internal fun BrassAnalogGauge(
    label: String,
    value: Float,
    isStability: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val faceBmp = rememberTimeMachineSprite(
        if (isStability) TimeMachineAssetKeys.GAUGE_STABILITY else TimeMachineAssetKeys.GAUGE_POWER,
    )
    val needleBmp = rememberTimeMachineSprite(
        if (isStability) TimeMachineAssetKeys.NEEDLE_BRASS else TimeMachineAssetKeys.NEEDLE_STEEL,
    )
    val targetAngle = -52f + value.coerceIn(0f, 1f) * 104f
    val angle by animateFloatAsState(
        targetValue = targetAngle,
        animationSpec = if (animate) tween(220, easing = FastOutSlowInEasing) else snap(),
        label = "gaugeNeedle",
    )

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(309f / 153f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                if (faceBmp != null) {
                    drawImage(
                        image = faceBmp,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                }
                val pivot = Offset(size.width * 0.50f, size.height * 0.84f)
                val needleH = (size.height * 0.72f).roundToInt().coerceAtLeast(16)
                val needleW = (needleH * (41f / 124f)).roundToInt().coerceAtLeast(8)
                withTransform({
                    rotate(degrees = angle, pivot = pivot)
                }) {
                    if (needleBmp != null) {
                        val top = (pivot.y - needleH * 0.835f).roundToInt()
                        val left = (pivot.x - needleW / 2f).roundToInt()
                        drawImage(
                            image = needleBmp,
                            dstOffset = IntOffset(left, top),
                            dstSize = IntSize(needleW, needleH),
                        )
                    } else {
                        drawLine(
                            color = TimeMachinePalette.EngravedInk,
                            start = pivot,
                            end = Offset(pivot.x, pivot.y - needleH * 0.78f),
                            strokeWidth = 4f,
                        )
                    }
                }
            }
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = TimeMachinePalette.BrassBright,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                letterSpacing = 1.sp,
            ),
            maxLines = 1,
        )
    }
}

/** Separate stationary etched brass bezel + rotating knurled brass knob. */
@Composable
internal fun BrassRotaryDial(
    label: String,
    angleDegrees: Float,
    reducedMotion: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 54.dp,
) {
    val bezel = rememberTimeMachineSprite(TimeMachineAssetKeys.DIAL_BEZEL)
    val knob = rememberTimeMachineSprite(TimeMachineAssetKeys.DIAL_KNOB)
    val rot by animateFloatAsState(
        targetValue = angleDegrees,
        animationSpec = if (reducedMotion) snap() else tween(140, easing = FastOutSlowInEasing),
        label = "rotaryDial",
    )
    val prevDesc = stringResource(R.string.tm_a11y_dial_prev)
    val nextDesc = stringResource(R.string.tm_a11y_dial_next)

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            MiniBrassStepButton("−", prevDesc, onPrev)
            Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                if (bezel != null) {
                    Image(bezel, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                if (knob != null) {
                    Image(
                        bitmap = knob,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(size * 0.72f)
                            .graphicsLayer {
                                rotationZ = rot
                                transformOrigin = TransformOrigin.Center
                            },
                    )
                }
            }
            MiniBrassStepButton("+", nextDesc, onNext)
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = TimeMachinePalette.Parchment,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                letterSpacing = 0.8.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MiniBrassStepButton(symbol: String, desc: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(TimeMachinePalette.SteelPlate)
            .border(
                if (focused) 2.dp else 1.dp,
                if (focused) TimeMachinePalette.FocusGold else TimeMachinePalette.BrassMid,
                CircleShape,
            )
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = symbol,
            style = TextStyle(
                color = TimeMachinePalette.BrassBright,
                fontWeight = FontWeight.Black,
                fontSize = 15.sp,
            ),
            maxLines = 1,
        )
    }
}

/** 4-State heavy red illuminated Warp Button (Off, Lit, Energized Glow, Physically Depressed). */
@Composable
internal fun BrassWarpButton(
    poweredOn: Boolean,
    energized: Boolean,
    onEngage: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val spriteKey = when {
        !poweredOn -> TimeMachineAssetKeys.WARP_OFF
        pressed -> TimeMachineAssetKeys.WARP_PRESSED
        energized -> TimeMachineAssetKeys.WARP_GLOW
        else -> TimeMachineAssetKeys.WARP_LIT
    }
    val bmp = rememberTimeMachineSprite(spriteKey)
    val desc = stringResource(R.string.tm_a11y_warp)

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .then(
                    if (focused) Modifier.border(2.5.dp, TimeMachinePalette.FocusGold, CircleShape) else Modifier,
                )
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    role = Role.Button
                    contentDescription = desc
                }
                .clickable(interactionSource = interaction, indication = null, enabled = poweredOn, onClick = onEngage),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(bmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(if (poweredOn) TimeMachinePalette.WarpRed else TimeMachinePalette.BrassDeep, CircleShape),
                )
            }
        }
        BasicText(
            text = "WARP",
            style = TextStyle(
                color = if (poweredOn) TimeMachinePalette.WarpRed else TimeMachinePalette.BrassDeep,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 10.sp,
                letterSpacing = 1.4.sp,
            ),
            maxLines = 1,
        )
    }
}

/** 3-State mechanical brass Automatic Return Lever (Up = Ready, Mid/Down = Returning to Present). */
@Composable
internal fun BrassReturnLever(
    engaged: Boolean,
    enabled: Boolean,
    onPull: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 68.dp,
) {
    var focused by remember { mutableStateOf(false) }
    val spriteKey = if (engaged) TimeMachineAssetKeys.LEVER_DOWN else TimeMachineAssetKeys.LEVER_UP
    val bmp = rememberTimeMachineSprite(spriteKey)
    val desc = stringResource(R.string.tm_a11y_return)

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .width(height * 0.62f)
                .height(height)
                .clip(RoundedCornerShape(6.dp))
                .then(if (focused) Modifier.border(2.dp, TimeMachinePalette.FocusGold, RoundedCornerShape(6.dp)) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    role = Role.Button
                    contentDescription = desc
                }
                .clickable(enabled = enabled, role = Role.Button, onClick = onPull),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(bmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        BasicText(
            text = "RETURN",
            style = TextStyle(
                color = TimeMachinePalette.BrassBright,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                letterSpacing = 1.sp,
            ),
            maxLines = 1,
        )
    }
}

/** Physical brass Power Toggle Switch with glowing amber pilot bulb when energized. */
@Composable
internal fun BrassPowerSwitch(
    poweredOn: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 58.dp,
) {
    var focused by remember { mutableStateOf(false) }
    val bmp = rememberTimeMachineSprite(if (poweredOn) TimeMachineAssetKeys.POWER_ON else TimeMachineAssetKeys.POWER_OFF)
    val desc = stringResource(R.string.tm_a11y_power)

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .width(height * 0.66f)
                .height(height)
                .clip(RoundedCornerShape(6.dp))
                .then(if (focused) Modifier.border(2.dp, TimeMachinePalette.FocusGold, RoundedCornerShape(6.dp)) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    role = Role.Button
                    contentDescription = desc
                }
                .clickable(role = Role.Button, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(bmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        BasicText(
            text = if (poweredOn) "PWR ON" else "STANDBY",
            style = TextStyle(
                color = if (poweredOn) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassDeep,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 8.sp,
            ),
            maxLines = 1,
        )
    }
}

/** Pair of vintage glass vacuum tubes + caged warning lamp reflecting drive charge & anomalies. */
@Composable
internal fun VacuumTubeAndLampCluster(
    tubeLevel: Int,
    anomalyActive: Boolean,
    charging: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
) {
    val tubeBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.tube(tubeLevel))
    val lampKey = when {
        anomalyActive -> TimeMachineAssetKeys.LAMP_RED
        charging -> TimeMachineAssetKeys.LAMP_AMBER
        else -> TimeMachineAssetKeys.LAMP_OFF
    }
    val lampBmp = rememberTimeMachineSprite(lampKey)
    Row(
        modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (tubeBmp != null) {
            Image(tubeBmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.height(height))
            Image(tubeBmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.height(height))
        }
        if (lampBmp != null) {
            Image(lampBmp, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.height(height * 0.92f))
        }
    }
}

/** Interlocking rotating antique brass gears driven by the centralized timeline angle. */
@Composable
internal fun InterlockingBrassGears(
    rotationDeg: Float,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    val large = rememberTimeMachineSprite(TimeMachineAssetKeys.GEAR_LARGE)
    val medium = rememberTimeMachineSprite(TimeMachineAssetKeys.GEAR_MEDIUM)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (large != null) {
            Image(
                bitmap = large,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size).graphicsLayer { rotationZ = rotationDeg },
            )
        }
        if (medium != null) {
            Image(
                bitmap = medium,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size * 0.72f).graphicsLayer { rotationZ = -rotationDeg * 1.4f },
            )
        }
    }
}

/** Riveted brass nameplate with crisp engraved vintage typography. */
@Composable
internal fun RivetedNameplate(
    text: String,
    modifier: Modifier = Modifier,
    height: Dp = 20.dp,
) {
    val plate = rememberTimeMachineSprite(TimeMachineAssetKeys.PLATE_LONG)
    Box(
        modifier.height(height),
        contentAlignment = Alignment.Center,
    ) {
        if (plate != null) {
            Image(plate, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(4.dp))
                    .background(TimeMachinePalette.BrassMid)
                    .border(1.dp, TimeMachinePalette.BrassDeep, RoundedCornerShape(4.dp)),
            )
        }
        BasicText(
            text = text,
            style = TextStyle(
                color = TimeMachinePalette.EngravedInk,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 11.sp,
                letterSpacing = 1.4.sp,
            ),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
private fun ProceduralBrassWheel(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(5.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        TimeMachinePalette.BrassDeep,
                        TimeMachinePalette.BrassBright,
                        TimeMachinePalette.BrassMid,
                        TimeMachinePalette.BrassDeep,
                    ),
                ),
            )
            .border(1.dp, TimeMachinePalette.BrassDeep, RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (label.isNotEmpty()) {
            BasicText(
                text = label,
                style = TextStyle(
                    color = TimeMachinePalette.EngravedInk,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 18.sp,
                ),
                maxLines = 1,
            )
        }
    }
}
