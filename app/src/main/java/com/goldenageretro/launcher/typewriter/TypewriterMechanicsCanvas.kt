/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import android.os.SystemClock
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal object TypewriterPalette {
    val EnamelLight = Color(0xFF5D8F8A)
    val EnamelMid = Color(0xFF426E6A)
    val EnamelDark = Color(0xFF284745)
    val KeybedWell = Color(0xFF141E1E)
    val BrassBright = Color(0xFFE6C882)
    val BrassDeep = Color(0xFF9E7B3A)
    val PaperCream = Color(0xFFF3E8CF)
    val PaperEdge = Color(0xFFD8C6A2)
    val InkCharcoal = Color(0xFF1B1917)
    val InkMuted = Color(0xFF5D5347)
    val RibbonRed = Color(0xFFB32624)
    val PlatenRubber = Color(0xFF1A1D1F)
    val IvoryLight = Color(0xFFF5EAD2)
    val IvoryPressed = Color(0xFFD8C7A4)
    val FocusGold = Color(0xFFF4C553)
}

/**
 * Full mechanical Underwood typewriter assembly: sliding cream parchment paper, chrome carriage &
 * rubber platen, animated swinging steel typebars converging at the center strike point,
 * lifting red/black ink ribbon vibrator, chrome carriage-return lever, and ringing brass bell.
 */
@Composable
internal fun FullMechanicalAssembly(
    controller: TypewriterController,
    animationsAllowed: Boolean,
    heightDp: Float,
    modifier: Modifier = Modifier,
) {
    val carriageImg = rememberTypewriterSprite(TypewriterAssetKeys.CARRIAGE_PAPER_FULL)
    val typebarCurved = rememberTypewriterSprite(TypewriterAssetKeys.TYPEBAR_CURVED)
    val typebarStraight = rememberTypewriterSprite(TypewriterAssetKeys.TYPEBAR_STRAIGHT)
    val ribbonRest = rememberTypewriterSprite(TypewriterAssetKeys.RIBBON_GUIDE_REST)
    val ribbonLift = rememberTypewriterSprite(TypewriterAssetKeys.RIBBON_GUIDE_LIFT)
    val returnLever = rememberTypewriterSprite(TypewriterAssetKeys.RETURN_LEVER)
    val bellRest = rememberTypewriterSprite(TypewriterAssetKeys.BELL_REST)
    val bellRing = rememberTypewriterSprite(TypewriterAssetKeys.BELL_RING)

    val frameNowMs = rememberMechanicalClock(controller, animationsAllowed)
    val ribbonLifted = animationsAllowed && (frameNowMs - controller.lastStrikeAtMs) in 0L..95L
    val bellRinging = animationsAllowed && (frameNowMs - controller.lastBellAtMs) in 0L..420L
    val leverPull = animationsAllowed && (frameNowMs - controller.lastCarriageReturnAtMs) in 0L..220L

    val currentLine = remember(controller.paperText, controller.paperCursor) {
        val safeCursor = controller.paperCursor.coerceIn(0, controller.paperText.length)
        val before = controller.paperText.substring(0, safeCursor)
        before.substringAfterLast('\n')
    }
    val targetCarriageShift = remember(currentLine.length) {
        (currentLine.length.coerceAtMost(24) * -3.6f)
    }
    val carriageShiftDp by animateFloatAsState(
        targetValue = if (animationsAllowed) targetCarriageShift else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "typewriterCarriageShift",
    )
    val leverAngle by animateFloatAsState(
        targetValue = if (leverPull) -24f else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "typewriterReturnLever",
    )

    val h = heightDp.coerceIn(92f, 168f).dp
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(h)
            .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .background(
                Brush.verticalGradient(
                    listOf(TypewriterPalette.KeybedWell, TypewriterPalette.EnamelDark, TypewriterPalette.EnamelMid),
                ),
            )
            .border(1.dp, TypewriterPalette.BrassDeep.copy(alpha = 0.65f), RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .clipToBounds(),
    ) {
        val boxWidth = maxWidth
        // 1. Sliding Carriage + Parchment Paper + Platen backdrop
        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset((carriageShiftDp * 0.35f).dp.roundToPx(), 0) },
            contentAlignment = Alignment.TopCenter,
        ) {
            if (carriageImg != null) {
                Image(
                    bitmap = carriageImg,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxHeight().width((boxWidth * 0.92f).coerceAtMost(540.dp)),
                )
            } else {
                ProceduralCarriageBackdrop(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 6.dp))
            }
            // Live authoritative text printed directly on the cream parchment paper
            PaperLiveTextSheet(
                text = controller.paperText,
                cursor = controller.paperCursor,
                multiline = controller.multiline,
                shiftOffsetDp = carriageShiftDp * 0.45f,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = (heightDp * 0.10f).dp)
                    .width((boxWidth * 0.56f).coerceIn(190.dp, 360.dp))
                    .height((heightDp * 0.38f).coerceIn(34f, 64f).dp),
            )
        }

        // 2. Animated Swinging Steel Typebars + Lifting Red/Black Ink Ribbon Vibrator
        Canvas(Modifier.fillMaxSize()) {
            drawSwingingTypebars(
                strikes = if (animationsAllowed) controller.activeStrikes else emptyList(),
                nowMs = frameNowMs,
                curved = typebarCurved,
                straight = typebarStraight,
            )
            drawRibbonVibrator(
                lifted = ribbonLifted,
                rest = ribbonRest,
                lift = ribbonLift,
            )
        }

        // 3. Left Chrome Carriage-Return Lever (only when not already integrated inside wide carriage photo)
        if (returnLever != null && (carriageImg == null || boxWidth <= 500.dp)) {
            Canvas(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size((heightDp * 0.42f).dp),
            ) {
                withTransform({
                    rotate(degrees = leverAngle, pivot = Offset(size.width * 0.78f, size.height * 0.28f))
                }) {
                    drawImage(
                        image = returnLever,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                }
            }
        }

        // 4. Right Vintage Brass Mechanical Bell (wobbles and gleams on margin/return ding)
        val bellBitmap = if (bellRinging && bellRing != null) bellRing else bellRest
        if (bellBitmap != null) {
            val wobble = if (bellRinging) sin((frameNowMs - controller.lastBellAtMs) * 0.06f) * 10f else 0f
            Canvas(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 10.dp)
                    .size((heightDp * 0.30f).coerceIn(28f, 46f).dp),
            ) {
                withTransform({
                    rotate(degrees = wobble, pivot = Offset(size.width * 0.5f, size.height * 0.12f))
                }) {
                    drawImage(
                        image = bellBitmap,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                }
            }
        }

        // 5. Subtle Vintage Nameplate Emblem
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 3.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(TypewriterPalette.InkCharcoal.copy(alpha = 0.88f))
                .border(1.dp, TypewriterPalette.BrassBright, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 1.dp),
        ) {
            BasicText(
                text = "GOLDENAGE RETRO",
                style = TextStyle(
                    color = TypewriterPalette.BrassBright,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Serif,
                    letterSpacing = 1.4.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

/**
 * Low-height compact mechanical strike header for small single-screen handhelds & phones.
 * Keeps library search results visible while preserving authentic seafoam enamel, parchment
 * paper readout, swinging steel typebar impact, and brass bell feedback.
 */
@Composable
internal fun CompactMechanicalStrip(
    controller: TypewriterController,
    animationsAllowed: Boolean,
    modifier: Modifier = Modifier,
) {
    val compactBezel = rememberTypewriterSprite(TypewriterAssetKeys.COMPACT_BEZEL)
    val typebarStraight = rememberTypewriterSprite(TypewriterAssetKeys.TYPEBAR_STRAIGHT)
    val bellRest = rememberTypewriterSprite(TypewriterAssetKeys.BELL_REST)
    val bellRing = rememberTypewriterSprite(TypewriterAssetKeys.BELL_RING)
    val frameNowMs = rememberMechanicalClock(controller, animationsAllowed)
    val bellRinging = animationsAllowed && (frameNowMs - controller.lastBellAtMs) in 0L..420L

    Box(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .background(
                Brush.verticalGradient(listOf(TypewriterPalette.EnamelLight, TypewriterPalette.EnamelDark)),
            )
            .border(1.dp, TypewriterPalette.BrassDeep.copy(alpha = 0.7f), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        if (compactBezel != null) {
            Image(
                bitmap = compactBezel,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                alpha = 0.25f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Mini Vintage Brand Plate
            Box(
                Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(TypewriterPalette.InkCharcoal.copy(alpha = 0.86f))
                    .border(1.dp, TypewriterPalette.BrassBright, RoundedCornerShape(5.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                BasicText(
                    text = "GAR",
                    style = TextStyle(
                        color = TypewriterPalette.BrassBright,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Serif,
                        letterSpacing = 1.sp,
                    ),
                    maxLines = 1,
                )
            }
            // Live Parchment Paper Strip mirroring the authoritative text field
            PaperLiveTextSheet(
                text = controller.paperText,
                cursor = controller.paperCursor,
                multiline = false,
                shiftOffsetDp = 0f,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            // Mini Typebar Strike & Bell Indicator
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    if (animationsAllowed && controller.activeStrikes.isNotEmpty() && typebarStraight != null) {
                        val s = controller.activeStrikes.last()
                        val progress = ((frameNowMs - s.startedAtMs).toFloat() / TypewriterController.STRIKE_LIFETIME_MS).coerceIn(0f, 1f)
                        val strike = sin(progress * PI).toFloat()
                        withTransform({
                            rotate(degrees = s.basketSlot * 32f * (1f - strike), pivot = Offset(size.width / 2f, size.height))
                        }) {
                            drawImage(
                                image = typebarStraight,
                                dstOffset = IntOffset((size.width * 0.34f).roundToInt(), ((1f - strike) * size.height * 0.4f).roundToInt()),
                                dstSize = IntSize((size.width * 0.32f).roundToInt(), (size.height * 0.85f).roundToInt()),
                            )
                        }
                    } else {
                        val b = if (bellRinging && bellRing != null) bellRing else bellRest
                        if (b != null) {
                            drawImage(
                                image = b,
                                dstOffset = IntOffset(2, 2),
                                dstSize = IntSize((size.width - 4f).roundToInt().coerceAtLeast(1), (size.height - 4f).roundToInt().coerceAtLeast(1)),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaperLiveTextSheet(
    text: String,
    cursor: Int,
    multiline: Boolean,
    shiftOffsetDp: Float,
    modifier: Modifier,
) {
    val displayText = remember(text, cursor, multiline) {
        val safeCursor = cursor.coerceIn(0, text.length)
        val withCursor = text.substring(0, safeCursor) + "│" + text.substring(safeCursor)
        if (multiline) {
            withCursor.lines().takeLast(2).joinToString("\n")
        } else {
            val tail = if (withCursor.length > 34) "…" + withCursor.takeLast(33) else withCursor
            tail
        }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(TypewriterPalette.PaperCream.copy(alpha = 0.94f))
            .border(1.dp, TypewriterPalette.PaperEdge, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = if (multiline) Alignment.CenterStart else Alignment.Center,
    ) {
        BasicText(
            text = if (text.isEmpty()) "Type on paper… │" else displayText,
            style = TextStyle(
                color = if (text.isEmpty()) TypewriterPalette.InkMuted else TypewriterPalette.InkCharcoal,
                fontSize = if (multiline) 12.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 0.4.sp,
            ),
            maxLines = if (multiline) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.offset(x = (shiftOffsetDp * 0.15f).dp),
        )
    }
}

@Composable
private fun ProceduralCarriageBackdrop(modifier: Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(TypewriterPalette.PlatenRubber)
            .border(1.dp, TypewriterPalette.BrassDeep, RoundedCornerShape(8.dp)),
    )
}

@Composable
private fun rememberMechanicalClock(controller: TypewriterController, animationsAllowed: Boolean): Long {
    var nowMs by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    val needsFrames = animationsAllowed && (
        controller.activeStrikes.isNotEmpty() ||
            (nowMs - controller.lastStrikeAtMs) in 0L..120L ||
            (nowMs - controller.lastBellAtMs) in 0L..460L ||
            (nowMs - controller.lastCarriageReturnAtMs) in 0L..260L
        )
    LaunchedEffect(needsFrames, controller.lastStrikeAtMs, controller.lastBellAtMs, controller.lastCarriageReturnAtMs) {
        nowMs = SystemClock.uptimeMillis()
        while (animationsAllowed) {
            val t = SystemClock.uptimeMillis()
            val activeAnim = controller.activeStrikes.isNotEmpty() ||
                (t - controller.lastStrikeAtMs) in 0L..120L ||
                (t - controller.lastBellAtMs) in 0L..460L ||
                (t - controller.lastCarriageReturnAtMs) in 0L..260L
            if (!activeAnim) break
            withFrameMillis { nowMs = SystemClock.uptimeMillis() }
        }
    }
    return nowMs
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSwingingTypebars(
    strikes: List<TypebarStrike>,
    nowMs: Long,
    curved: ImageBitmap?,
    straight: ImageBitmap?,
) {
    if (strikes.isEmpty()) return
    val strikeTarget = Offset(size.width * 0.5f, size.height * 0.56f)
    for (strike in strikes) {
        val elapsed = (nowMs - strike.startedAtMs).coerceAtLeast(0L)
        val raw = (elapsed.toFloat() / TypewriterController.STRIKE_LIFETIME_MS.toFloat()).coerceIn(0f, 1f)
        // Fast swing up to impact at raw = 0.42, crisp rebound back to basket
        val arc = if (raw <= 0.42f) {
            sin((raw / 0.42f) * (PI / 2.0)).toFloat()
        } else {
            sin(((1f - raw) / 0.58f) * (PI / 2.0)).toFloat()
        }
        val pivotX = size.width * (0.5f + strike.basketSlot * 0.24f)
        val pivotY = size.height * 0.98f
        val startAngle = strike.basketSlot * 48f
        val angle = startAngle * (1f - arc)
        val barHeight = size.height * (0.32f + arc * 0.30f)
        val bmp = if (kotlin.math.abs(strike.basketSlot) < 0.22f && straight != null) straight else curved
        if (bmp != null) {
            val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.18f, 0.7f)
            val barW = (barHeight * aspect).coerceAtLeast(8f)
            withTransform({
                rotate(degrees = angle, pivot = Offset(pivotX, pivotY))
                if (strike.basketSlot < 0f && bmp === curved) {
                    scale(scaleX = -1f, scaleY = 1f, pivot = Offset(pivotX, pivotY))
                }
            }) {
                drawImage(
                    image = bmp,
                    dstOffset = IntOffset((pivotX - barW * 0.5f).roundToInt(), (pivotY - barHeight).roundToInt()),
                    dstSize = IntSize(barW.roundToInt().coerceAtLeast(1), barHeight.roundToInt().coerceAtLeast(1)),
                    alpha = 0.65f + 0.35f * arc,
                )
            }
        } else {
            val tip = Offset(
                pivotX + (strikeTarget.x - pivotX) * arc,
                pivotY + (strikeTarget.y - pivotY) * arc,
            )
            drawLine(
                color = Color(0xFFD5DADF),
                start = Offset(pivotX, pivotY),
                end = tip,
                strokeWidth = 4f,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRibbonVibrator(
    lifted: Boolean,
    rest: ImageBitmap?,
    lift: ImageBitmap?,
) {
    val bmp = if (lifted && lift != null) lift else rest ?: return
    val w = (size.width * 0.20f).coerceIn(56f, 128f)
    val h = w * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat())
    val yOffset = if (lifted) size.height * 0.48f else size.height * 0.58f
    drawImage(
        image = bmp,
        dstOffset = IntOffset(((size.width - w) * 0.5f).roundToInt(), yOffset.roundToInt()),
        dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
    )
}
