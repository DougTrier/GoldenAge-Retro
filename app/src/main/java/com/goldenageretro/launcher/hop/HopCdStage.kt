/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.graphics.Camera
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.withSave
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.vinyl.VinylState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val CdDeskTop = Color(0xFF1E1A17)
private val CdDeskEdge = Color(0xFF0E0C0A)
private val CdGold = Color(0xFFE3C16F)
private val CdChampagne = Color(0xFFD6C3A5)
private val CdLcdInk = Color(0xFF1F271B)
private val CdLcdGlass = Color(0xFF939B7D)
private val CdPanelBg = Color(0xFF211B16)
private val CdBorder = Color(0xFF5A4933)

private val CdCamera = Camera()
private val CdMatrix = Matrix()

/** Normalized body layout box computed adaptively for any display aspect ratio, reserving top headroom for open lid. */
internal data class HopCdBodyRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    fun px(nx: Float, ny: Float): Offset = Offset(left + nx * width, top + ny * height)
    fun rect(l: Float, t: Float, r: Float, b: Float): Rect = Rect(left + l * width, top + t * height, left + r * width, top + b * height)
}

/** Calibrated anchors matching `app/src/main/assets/the-hop/cd-player/manifest.json`. */
internal object HopCdAnchors {
    const val BODY_ASPECT = 319f / 223f
    const val SPINDLE_X = 0.505f
    const val SPINDLE_Y = 0.352f
    const val WELL_X = 0.505f
    const val WELL_Y = 0.360f
    const val WELL_RX = 0.402f
    const val WELL_RY = 0.278f
    const val HINGE_Y = 0.044f
    const val PICKUP_INNER_X = 0.625f
    const val PICKUP_OUTER_X = 0.855f
    const val PICKUP_Y = 0.382f
    const val LED_X = 0.183f
    const val LED_Y = 0.888f

    fun bodyRect(canvasSize: Size, lidAngleDeg: Float = 0f): HopCdBodyRect {
        // Fill almost edge-to-edge when closed for large effortless button tapping; smoothly zoom back as lid opens to 95 deg.
        val openFrac = (lidAngleDeg / HopCdOptics.LID_OPEN_DEG).coerceIn(0f, 1f)
        val maxW = canvasSize.width * (0.96f - 0.14f * openFrac)
        val maxH = canvasSize.height * (0.78f - 0.25f * openFrac)
        val bodyW = minOf(maxW, maxH * BODY_ASPECT)
        val bodyH = bodyW / BODY_ASPECT
        val left = (canvasSize.width - bodyW) * 0.5f
        val closedTop = (canvasSize.height - bodyH) * 0.56f
        val openTop = canvasSize.height - bodyH - canvasSize.height * 0.03f
        val top = closedTop + (openTop - closedTop) * openFrac
        return HopCdBodyRect(left, top, bodyW, bodyH)
    }

    fun hitButton(body: HopCdBodyRect, pt: Offset): HopCdButton? {
        if (body.rect(0.055f, 0.665f, 0.195f, 0.805f).contains(pt)) return HopCdButton.HOLD
        // Top-right chassis lid latch release button & lower-right lid release notch
        if (body.rect(0.74f, -0.02f, 0.98f, 0.18f).contains(pt)) return HopCdButton.EJECT
        if (body.rect(0.81f, 0.54f, 0.96f, 0.72f).contains(pt)) return HopCdButton.EJECT
        if (pt.y !in (body.top + body.height * 0.790f)..(body.top + body.height * 1.020f)) return null
        val nx = (pt.x - body.left) / body.width.coerceAtLeast(1f)
        return when (nx) {
            in 0.450f..0.541f -> HopCdButton.PLAY
            in 0.541f..0.624f -> HopCdButton.PAUSE
            in 0.624f..0.707f -> HopCdButton.STOP
            in 0.707f..0.785f -> HopCdButton.PREV
            in 0.785f..0.862f -> HopCdButton.NEXT
            in 0.862f..0.965f -> HopCdButton.EJECT
            else -> null
        }
    }
}

/**
 * Interactive GoldenAge Digital 1992 portable CD player surface (bottom display on Thor/RG DS or full stage on
 * single-screen handhelds). Strictly shares the single authoritative [HopTurntable] / [VinylState] playback engine!
 */
@Composable
internal fun HopCdPlayerStage(
    art: HopArt,
    table: HopTurntable,
    vinylState: VinylState,
    machine: HopCdMachine,
    activeTrackIndex: Int,
    trackCount: Int,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val measurer = rememberTextMeasurer(cacheSize = 24)
    var frameTick by remember { mutableLongStateOf(0L) }
    var uiRev by remember { mutableIntStateOf(0) }
    val latestState = remember { arrayOf(vinylState) }
    latestState[0] = vinylState

    val enginePlaying = table.motor && vinylState.rate > 0.05 && table.armMode == ArmMode.DOWN
    val enginePaused = !table.motor && vinylState.position > 0.05 && table.record != null
    val nonCanonicalVinyl = table.reverse || abs(table.pitchPercent) > 0.05f

    LaunchedEffect(table.record?.track?.uri) {
        val rec = table.record
        if (rec != null) {
            machine.bindSeatedAlbum(rec.info?.album?.ifBlank { rec.track.album } ?: rec.track.album.ifBlank { rec.track.title })
            uiRev++
        }
    }

    // Monotonic physics stepper synchronized to authoritative engine playback state (`HOP-CD-AUD-001`).
    LaunchedEffect(machine, table) {
        var lastNs = 0L
        while (true) {
            var moving = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) (1f / 60f) else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
                lastNs = now
                val st = latestState[0]
                val playing = table.motor && st.rate > 0.05 && table.armMode == ArmMode.DOWN
                val paused = !table.motor && st.position > 0.05 && table.record != null
                val progress = if (table.totalFrames > 0) (st.position / table.totalFrames).toFloat().coerceIn(0f, 1f) else 0f
                moving = machine.step(dt, playing, paused, progress)
                for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
                if (moving || playing) frameTick = now
            }
            if (!moving) {
                lastNs = 0L
                delay(32L)
            }
        }
    }

    val handleButton: (HopCdButton) -> Unit = { btn ->
        when (btn) {
            HopCdButton.HOLD -> {
                machine.toggleHold()
                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH)
            }
            HopCdButton.EJECT -> {
                val mustStop = machine.requestEjectOrToggleLid(enginePlaying)
                if (mustStop) {
                    table.stop()
                }
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            }
            HopCdButton.PLAY -> {
                if (machine.onTransportButton(HopCdButton.PLAY)) {
                    table.startCleanDigitalPlayback()
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                }
            }
            HopCdButton.PAUSE -> {
                if (machine.onTransportButton(HopCdButton.PAUSE)) {
                    table.toggleDigitalPause()
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                }
            }
            HopCdButton.STOP -> {
                if (machine.onTransportButton(HopCdButton.STOP)) {
                    table.stopAndResetDigital()
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                }
            }
            HopCdButton.PREV -> {
                if (machine.onTransportButton(HopCdButton.PREV)) {
                    onPrevTrack()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                }
            }
            HopCdButton.NEXT -> {
                if (machine.onTransportButton(HopCdButton.NEXT)) {
                    onNextTrack()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                }
            }
        }
        for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
        uiRev++
        frameTick++
    }

    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(CdDeskTop, CdDeskEdge)))) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(machine, table, enginePlaying) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val body = HopCdAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.lidAngleDeg)
                        val hit = HopCdAnchors.hitButton(body, down.position)
                        if (hit != null) {
                            down.consume()
                            handleButton(hit)
                        } else if (body.rect(0.06f, 0.00f, 0.94f, 0.72f).contains(down.position) ||
                            (machine.lidState == HopCdLidState.OPEN && body.rect(0.06f, -0.78f, 0.94f, 0.04f).contains(down.position))
                        ) {
                            down.consume()
                            if (machine.lidState == HopCdLidState.OPEN) {
                                // Tap open well to close lid or re-seat disc
                                if (machine.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER) {
                                    val rec = table.record
                                    machine.seatDiscInPlayer(rec?.info?.album ?: rec?.track?.title.orEmpty())
                                } else {
                                    handleButton(HopCdButton.EJECT)
                                }
                            } else {
                                handleButton(HopCdButton.EJECT)
                            }
                            uiRev++
                            frameTick++
                        }
                    }
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            @Suppress("UNUSED_EXPRESSION")
            uiRev
            val body = HopCdAnchors.bodyRect(size, machine.lidAngleDeg)
            val st = latestState[0]
            val posSec = if (table.sampleRate > 0) st.position / table.sampleRate else 0.0
            val durSec = if (table.sampleRate > 0 && table.totalFrames > 0) table.totalFrames.toDouble() / table.sampleRate else 0.0
            val lcd = HopCdOptics.formatLcd(
                lidState = machine.lidState,
                discOwner = machine.discOwner,
                opticalState = machine.opticalState,
                holdLocked = machine.holdLocked,
                trackIndexZeroBased = activeTrackIndex,
                trackCount = trackCount,
                positionSeconds = posSec,
                durationSeconds = durSec,
                playing = enginePlaying,
                paused = enginePaused,
                nonCanonicalVinylState = nonCanonicalVinyl,
            )
            drawCdPlayerHardware(
                art = art,
                body = body,
                machine = machine,
                lcd = lcd,
                albumArt = table.record?.info?.art,
                titleText = table.record?.info?.title ?: table.record?.track?.title.orEmpty(),
                measurer = measurer,
            )
        }

        HopCdStatusOverlay(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp, start = 12.dp, end = 12.dp),
            machine = machine,
            nonCanonicalVinyl = nonCanonicalVinyl,
            onReturnToDigital = {
                table.chooseReverse(false)
                table.resetPitch()
                uiRev++
            },
        )
    }
}

@Composable
private fun HopCdStatusOverlay(
    modifier: Modifier,
    machine: HopCdMachine,
    nonCanonicalVinyl: Boolean,
    onReturnToDigital: () -> Unit,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val lidHint = when {
            machine.holdLocked -> "HOLD LOCKED · Unlock switch to control"
            machine.lidState == HopCdLidState.OPEN -> "Lid Open · Tap lid or Eject to latch shut"
            else -> "GoldenAge Digital · Tap lid or Eject to open"
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xC814100D))
                .border(1.dp, CdBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText(lidHint, style = TextStyle(color = CdChampagne, fontSize = 10.5.sp))
        }
        if (nonCanonicalVinyl) {
            CratePill("Return to 1.0× Digital", active = true, onClick = onReturnToDigital)
        }
    }
}

private fun DrawScope.drawCdPlayerHardware(
    art: HopArt,
    body: HopCdBodyRect,
    machine: HopCdMachine,
    lcd: HopCdLcdSnapshot,
    albumArt: ImageBitmap?,
    titleText: String,
    measurer: TextMeasurer,
) {
    // 1. Soft studio tabletop contact shadow beneath portable chassis
    drawOval(
        Brush.radialGradient(
            listOf(Color.Black.copy(alpha = 0.62f), Color.Transparent),
            center = Offset(body.left + body.width * 0.50f, body.bottom - body.height * 0.04f),
            radius = body.width * 0.56f,
        ),
        topLeft = Offset(body.left - body.width * 0.04f, body.bottom - body.height * 0.14f),
        size = Size(body.width * 1.08f, body.height * 0.24f),
    )

    val pose = HopCdOptics.lidPose(machine.lidAngleDeg)

    // 2. If lid is open past 52 deg, draw the raised inner lid behind the rear hinge BEFORE the chassis
    if (pose.showingInner) {
        drawHingedLidOpenBehind(art, body, pose)
    }

    // 3. Chassis body (`cd-body-empty.webp`)
    val bodyBmp = art.sprite("cd-player/cd-body-empty.webp")
    if (bodyBmp != null) {
        drawImage(
            bodyBmp,
            IntOffset.Zero,
            IntSize(bodyBmp.width, bodyBmp.height),
            IntOffset(body.left.roundToInt(), body.top.roundToInt()),
            IntSize(body.width.roundToInt(), body.height.roundToInt()),
        )
    }

    // 4. Inside-out optical pickup sled + seated Compact Disc (ONLY drawn when lid is not occluding well — `HOP-CD-GFX-001`!)
    if (!pose.discOccluded) {
        drawOpticalPickupSled(art, body, machine.pickupRailNorm)
        if (machine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER) {
            drawSeatedCompactDisc(art, body, machine.discAngleDeg, albumArt, titleText)
        }
    }

    // 5. Closed / closing / opening outer lid (`cd-lid-top.webp`) rotating strictly around rear hinge axis H (`HOP-CD-GEO-002`)
    if (!pose.showingInner) {
        drawHingedLidOuter(art, body, pose)
    }

    // 6. Monochrome olive-grey segmented LCD strictly inside registered LCD bezel (`HOP-CD-AUD-006`)
    drawMonochromeLcd(body, lcd, measurer)

    // 7. Amber LED indicator + HOLD indicator + pressed button feedback
    val ledBmp = art.sprite(if (lcd.ledOn) "cd-player/cd-led-on.webp" else "cd-player/cd-led-off.webp")
    if (ledBmp != null) {
        val ledPos = body.px(HopCdAnchors.LED_X, HopCdAnchors.LED_Y)
        val ledSz = (body.width * 0.036f).roundToInt().coerceAtLeast(8)
        drawImage(
            ledBmp,
            IntOffset.Zero,
            IntSize(ledBmp.width, ledBmp.height),
            IntOffset((ledPos.x - ledSz / 2f).roundToInt(), (ledPos.y - ledSz / 2f).roundToInt()),
            IntSize(ledSz, ledSz),
        )
    }
    if (machine.holdLocked) {
        val holdRect = body.rect(0.072f, 0.692f, 0.176f, 0.782f)
        drawRoundRect(
            Color(0xFFE08A28).copy(alpha = 0.45f),
            topLeft = holdRect.topLeft,
            size = holdRect.size,
            cornerRadius = CornerRadius(6f, 6f),
            style = Stroke(width = 2.5f),
        )
    }
    machine.pressedButton?.let { pressed ->
        val xSpan = when (pressed) {
            HopCdButton.PLAY -> 0.458f to 0.540f
            HopCdButton.PAUSE -> 0.542f to 0.623f
            HopCdButton.STOP -> 0.625f to 0.706f
            HopCdButton.PREV -> 0.708f to 0.784f
            HopCdButton.NEXT -> 0.786f to 0.861f
            HopCdButton.EJECT -> 0.863f to 0.938f
            HopCdButton.HOLD -> return@let
        }
        val bRect = body.rect(xSpan.first, 0.836f, xSpan.second, 0.942f)
        drawRoundRect(
            Color.Black.copy(alpha = 0.28f),
            topLeft = bRect.topLeft,
            size = bRect.size,
            cornerRadius = CornerRadius(5f, 5f),
        )
    }
}

private fun DrawScope.drawOpticalPickupSled(art: HopArt, body: HopCdBodyRect, railNorm: Float) {
    val pickup = art.sprite("cd-player/cd-pickup.webp") ?: return
    val nx = HopCdAnchors.PICKUP_INNER_X + railNorm.coerceIn(0f, 1f) * (HopCdAnchors.PICKUP_OUTER_X - HopCdAnchors.PICKUP_INNER_X)
    val cx = body.left + nx * body.width
    val cy = body.top + HopCdAnchors.PICKUP_Y * body.height
    val pw = body.width * 0.145f
    val ph = pw * (pickup.height.toFloat() / pickup.width.toFloat())
    drawImage(
        pickup,
        IntOffset.Zero,
        IntSize(pickup.width, pickup.height),
        IntOffset((cx - pw * 0.5f).roundToInt(), (cy - ph * 0.5f).roundToInt()),
        IntSize(pw.roundToInt(), ph.roundToInt()),
    )
}

private fun DrawScope.drawSeatedCompactDisc(
    art: HopArt,
    body: HopCdBodyRect,
    discAngleDeg: Float,
    albumArt: ImageBitmap?,
    titleText: String,
) {
    val cx = body.left + HopCdAnchors.SPINDLE_X * body.width
    val cy = body.top + HopCdAnchors.WELL_Y * body.height
    val rx = body.width * (HopCdAnchors.WELL_RX * 0.96f)
    val ry = body.height * (HopCdAnchors.WELL_RY * 0.96f)
    val discBmp = art.sprite("cd-player/cd-disc-label.webp")
    val spindleBmp = art.sprite("cd-player/cd-spindle.webp")
    val squashY = ry / rx.coerceAtLeast(1f)
    val r = rx

    // Project rotating circular CD onto the fixed perspective ellipse of the recessed well (`HOP-CD-GEO-005`).
    withTransform({
        translate(cx, cy)
        scale(1f, squashY, Offset.Zero)
    }) {
        // Clip out outer circle and transparent center spindle hole (`r_hole = 0.125 * r`)
        val discPath = Path().apply {
            addOval(Rect(-r, -r, r, r))
            addOval(Rect(-r * 0.135f, -r * 0.135f, r * 0.135f, r * 0.135f))
            fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        }
        clipPath(discPath) {
            withTransform({ rotate(discAngleDeg % 360f, Offset.Zero) }) {
                if (discBmp != null) {
                    val ri = r.roundToInt()
                    drawImage(discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2))
                }
                if (albumArt != null) {
                    val ri = (r * 0.965f).roundToInt()
                    drawImage(albumArt, IntOffset.Zero, IntSize(albumArt.width, albumArt.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2), alpha = 0.88f)
                }
                // Metallic inner clamping hub ring
                drawCircle(Color(0xFFD8D6D0), r * 0.28f, Offset.Zero, style = Stroke(width = r * 0.055f))
                drawCircle(Color(0xFF908C84).copy(alpha = 0.55f), r * 0.21f, Offset.Zero, style = Stroke(width = 2f))
                // Subtle printed label accent ring so rotation is visibly legible even on minimal artwork
                if (titleText.isNotBlank()) {
                    drawArc(
                        CdGold.copy(alpha = 0.72f),
                        startAngle = -55f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(-r * 0.86f, -r * 0.86f),
                        size = Size(r * 1.72f, r * 1.72f),
                        style = Stroke(width = r * 0.032f),
                    )
                }
            }
            // Stationary overhead listening-room specular gloss sheen over the spinning label
            drawCircle(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.28f), Color.Transparent, Color.Black.copy(alpha = 0.20f)),
                    start = Offset(-r, -r),
                    end = Offset(r, r),
                ),
                radius = r,
                center = Offset.Zero,
            )
        }
    }

    // Center metallic spindle cap emerging cleanly THROUGH the transparent CD center hole!
    if (spindleBmp != null) {
        val sw = body.width * 0.145f
        val sh = sw * (spindleBmp.height.toFloat() / spindleBmp.width.toFloat())
        val spPos = body.px(HopCdAnchors.SPINDLE_X, HopCdAnchors.SPINDLE_Y)
        drawImage(
            spindleBmp,
            IntOffset.Zero,
            IntSize(spindleBmp.width, spindleBmp.height),
            IntOffset((spPos.x - sw * 0.5f).roundToInt(), (spPos.y - sh * 0.48f).roundToInt()),
            IntSize(sw.roundToInt(), sh.roundToInt()),
        )
    }
}

private fun DrawScope.drawHingedLidOuter(art: HopArt, body: HopCdBodyRect, pose: HopCdLidPose) {
    val lidTop = art.sprite("cd-player/cd-lid-top.webp") ?: return
    val lidW = body.width * 0.892f
    val lidH = body.height * 0.735f
    val hingeX = body.left + body.width * 0.50f
    val hingeY = body.top + body.height * HopCdAnchors.HINGE_Y

    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            CdCamera.save()
            CdCamera.setLocation(0f, 0f, -30f)
            CdCamera.rotateX(pose.angleDeg * 1.15f)
            CdCamera.getMatrix(CdMatrix)
            CdCamera.restore()
            CdMatrix.preTranslate(-lidW * 0.5f, 0f)
            CdMatrix.postTranslate(hingeX, hingeY)
            concat(CdMatrix)
            drawImage(
                lidTop,
                IntOffset.Zero,
                IntSize(lidTop.width, lidTop.height),
                IntOffset.Zero,
                IntSize(lidW.roundToInt(), lidH.roundToInt()),
            )
            // Subtle champagne front rim edge thickness as lid opens through mid-angle
            if (pose.rimVisibility > 0.08f) {
                drawLine(
                    CdChampagne.copy(alpha = 0.85f * pose.rimVisibility),
                    Offset(lidW * 0.18f, lidH - 2f),
                    Offset(lidW * 0.82f, lidH - 2f),
                    strokeWidth = 5f * pose.rimVisibility,
                )
            }
        }
    }
}

private fun DrawScope.drawHingedLidOpenBehind(art: HopArt, body: HopCdBodyRect, pose: HopCdLidPose) {
    val lidInner = art.sprite("cd-player/cd-lid-inner.webp") ?: return
    val lidW = body.width * 0.90f
    val lidH = body.height * 0.775f
    val hingeX = body.left + body.width * 0.50f
    val hingeY = body.top + body.height * (HopCdAnchors.HINGE_Y + 0.055f)
    val openFrac = ((pose.angleDeg - 52f) / (HopCdOptics.LID_OPEN_DEG - 52f)).coerceIn(0f, 1f)
    val tiltFromVertical = (1f - openFrac) * 48f

    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            CdCamera.save()
            CdCamera.setLocation(0f, 0f, -34f)
            CdCamera.rotateX(-tiltFromVertical)
            CdCamera.getMatrix(CdMatrix)
            CdCamera.restore()
            CdMatrix.preTranslate(-lidW * 0.5f, -lidH)
            CdMatrix.postTranslate(hingeX, hingeY)
            concat(CdMatrix)
            drawImage(
                lidInner,
                IntOffset.Zero,
                IntSize(lidInner.width, lidInner.height),
                IntOffset.Zero,
                IntSize(lidW.roundToInt(), lidH.roundToInt()),
            )
        }
    }
}

private fun DrawScope.drawMonochromeLcd(body: HopCdBodyRect, lcd: HopCdLcdSnapshot, measurer: TextMeasurer) {
    val r = body.rect(0.234f, 0.852f, 0.428f, 0.934f)
    // Crisp retro olive-grey LCD backdrop strictly inside the bezel
    drawRoundRect(CdLcdGlass.copy(alpha = 0.90f), r.topLeft, r.size, CornerRadius(3f, 3f))
    val fontSizeSp = (r.height * 0.34f).coerceIn(7f, 13f).sp
    val smallSp = (r.height * 0.25f).coerceIn(6f, 10f).sp

    val topLine = "${lcd.trackText}  ${lcd.statusText}"
    val topLayout = measurer.measure(
        topLine,
        style = TextStyle(color = CdLcdInk, fontSize = smallSp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
        maxLines = 1,
        constraints = Constraints(maxWidth = (r.width - 8f).toInt().coerceAtLeast(16)),
    )
    drawText(topLayout, topLeft = Offset(r.left + 5f, r.top + r.height * 0.08f))

    val icon = when {
        lcd.holdActive -> "LOCK"
        lcd.playing -> "▶"
        lcd.paused -> "❚❚"
        else -> "■"
    }
    val bottomLayout = measurer.measure(
        "$icon ${lcd.timeText}",
        style = TextStyle(color = CdLcdInk, fontSize = fontSizeSp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace),
        maxLines = 1,
        constraints = Constraints(maxWidth = (r.width - 8f).toInt().coerceAtLeast(16)),
    )
    drawText(bottomLayout, topLeft = Offset(r.left + 5f, r.top + r.height * 0.44f))
}

/**
 * Interactive CD Jewel Case Shelf & Hinged Clamshell Inspector (`HOP-CD-GEO-004`).
 * Shares the exact same [HopAlbum] library & [HopArtworkRepository] — zero duplicate cache or scanner!
 * Browsing, opening cases, and flipping discs NEVER alter active playback until explicit "Load CD".
 */
@Composable
internal fun HopCdJewelCaseView(
    albums: List<HopAlbum>,
    art: HopArt,
    machine: HopCdMachine,
    onLoadAlbumToCd: (HopAlbum) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    var inspectedKey by remember { mutableStateOf<String?>(null) }
    var showDataSide by remember { mutableStateOf(false) }
    var caseOpen by remember { mutableStateOf(false) }
    var phaseDeg by remember { mutableIntStateOf(18) }

    val inspected = remember(albums, inspectedKey) { albums.firstOrNull { it.key == inspectedKey } }
    if (inspected != null) {
        val resolved by produceState(initialValue = HopResolvedArt(), key1 = inspected.key, key2 = artVer) {
            value = repo.resolveLocalFirst(context, inspected, detail = true)
        }
        LaunchedEffect(inspected.key) { repo.requestOnlineEnrichment(context, inspected) }
        HopCdJewelInspector(
            album = inspected,
            resolved = resolved,
            art = art,
            caseOpen = caseOpen,
            showDataSide = showDataSide,
            phaseDeg = phaseDeg.toFloat(),
            onToggleOpen = {
                caseOpen = !caseOpen
                machine.toggleJewelCase()
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            },
            onToggleSide = {
                showDataSide = !showDataSide
                phaseDeg = (phaseDeg + 35) % 360
                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
            },
            onLoadDisc = {
                machine.seatDiscInPlayer(inspected.key)
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onLoadAlbumToCd(inspected)
                inspectedKey = null
                caseOpen = false
                showDataSide = false
            },
            onBack = {
                inspectedKey = null
                caseOpen = false
                showDataSide = false
            },
        )
        return
    }

    LazyRow(
        Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(albums, key = { _, a -> a.key }) { _, album ->
            HopCdJewelShelfCard(
                album = album,
                art = art,
                active = machine.seatedAlbumKey == album.key,
                artVer = artVer,
                onClick = {
                    inspectedKey = album.key
                    caseOpen = true
                    showDataSide = false
                    machine.selectCaseAlbum(album.key)
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                },
            )
        }
    }
}

@Composable
private fun HopCdJewelShelfCard(
    album: HopAlbum,
    art: HopArt,
    active: Boolean,
    artVer: Long,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = false)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val cover = resolved.frontThumb ?: resolved.frontDetail ?: art.sprite("sleeve-goldenage-1.webp")
    val jewelClosed = art.sprite("cd-player/cd-jewel-closed.webp")

    Column(
        Modifier
            .width(210.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xFF2D241C) else CdPanelBg)
            .border(if (active) 2.dp else 1.dp, if (active) CdGold else CdBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().aspectRatio(238f / 204f)) {
            if (jewelClosed != null) {
                Image(jewelClosed, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            if (cover != null) {
                // Register cover art squarely inside the transparent jewel-case booklet inset (right of ribbed black spine)
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 24.dp, top = 5.dp, end = 6.dp, bottom = 5.dp)
                        .clip(RoundedCornerShape(2.dp)),
                ) {
                    Image(cover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        BasicText(
            album.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = CdGold, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
        )
        BasicText(
            HopCrate.formatBadgeText(resolved.provenance, album) + " · ${album.tracks.size} tracks",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = CdChampagne.copy(alpha = 0.8f), fontSize = 10.sp),
        )
    }
}

@Composable
private fun HopCdJewelInspector(
    album: HopAlbum,
    resolved: HopResolvedArt,
    art: HopArt,
    caseOpen: Boolean,
    showDataSide: Boolean,
    phaseDeg: Float,
    onToggleOpen: () -> Unit,
    onToggleSide: () -> Unit,
    onLoadDisc: () -> Unit,
    onBack: () -> Unit,
) {
    val cover = resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-1.webp")
    val jewelOpen = art.sprite("cd-player/cd-jewel-open.webp")
    val jewelClosed = art.sprite("cd-player/cd-jewel-closed.webp")
    val discSprite = art.sprite(if (showDataSide) "cd-player/cd-disc-rainbow.webp" else "cd-player/cd-disc-label.webp")

    Row(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.radialGradient(listOf(Color(0xFF28221D), Color(0xFF120F0D))))
            .border(1.dp, CdBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                if (!caseOpen && jewelClosed != null) {
                    val ch = h * 0.88f
                    val cw = ch * (jewelClosed.width.toFloat() / jewelClosed.height.toFloat())
                    val lx = (w - cw) * 0.5f
                    val ty = (h - ch) * 0.5f
                    drawImage(jewelClosed, IntOffset.Zero, IntSize(jewelClosed.width, jewelClosed.height), IntOffset(lx.roundToInt(), ty.roundToInt()), IntSize(cw.roundToInt(), ch.roundToInt()))
                    if (cover != null) {
                        val insetL = (lx + cw * 0.135f).roundToInt()
                        val insetT = (ty + ch * 0.032f).roundToInt()
                        val insetW = (cw * 0.832f).roundToInt()
                        val insetH = (ch * 0.936f).roundToInt()
                        drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset(insetL, insetT), IntSize(insetW, insetH))
                    }
                } else if (jewelOpen != null) {
                    val ch = h * 0.88f
                    val cw = minOf(w * 0.96f, ch * (jewelOpen.width.toFloat() / jewelOpen.height.toFloat()))
                    val actualH = cw / (jewelOpen.width.toFloat() / jewelOpen.height.toFloat())
                    val lx = (w - cw) * 0.5f
                    val ty = (h - actualH) * 0.5f
                    drawImage(jewelOpen, IntOffset.Zero, IntSize(jewelOpen.width, jewelOpen.height), IntOffset(lx.roundToInt(), ty.roundToInt()), IntSize(cw.roundToInt(), actualH.roundToInt()))
                    // Booklet cover art visible inside left hinged clear acrylic lid
                    if (cover != null) {
                        val bL = (lx + cw * 0.032f).roundToInt()
                        val bT = (ty + actualH * 0.08f).roundToInt()
                        val bW = (cw * 0.415f).roundToInt()
                        val bH = (actualH * 0.84f).roundToInt()
                        drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset(bL, bT), IntSize(bW, bH), alpha = 0.84f)
                    }
                    // Compact Disc seated cleanly on right-hand tray rosette (label or iridescent AGSL data side!)
                    val discCx = lx + cw * 0.742f
                    val discCy = ty + actualH * 0.505f
                    val discR = actualH * 0.41f
                    if (discSprite != null) {
                        val ri = discR.roundToInt()
                        drawImage(discSprite, IntOffset.Zero, IntSize(discSprite.width, discSprite.height), IntOffset((discCx - ri).roundToInt(), (discCy - ri).roundToInt()), IntSize(ri * 2, ri * 2))
                    }
                    if (showDataSide) {
                        with(HopVinylShader) {
                            drawCdDiffractionOverlay(Offset(discCx, discCy), discR * 0.98f, phaseDeg, intensity = 0.60f)
                        }
                    } else if (cover != null) {
                        val clip = Path().apply {
                            addOval(Rect(discCx - discR * 0.95f, discCy - discR * 0.95f, discCx + discR * 0.95f, discCy + discR * 0.95f))
                            addOval(Rect(discCx - discR * 0.20f, discCy - discR * 0.20f, discCx + discR * 0.20f, discCy + discR * 0.20f))
                            fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                        }
                        clipPath(clip) {
                            val ri = (discR * 0.95f).roundToInt()
                            drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset((discCx - ri).roundToInt(), (discCy - ri).roundToInt()), IntSize(ri * 2, ri * 2), alpha = 0.85f)
                        }
                    }
                }
            }
        }

        Column(
            Modifier
                .width(220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(CdPanelBg)
                .border(1.dp, CdBorder, RoundedCornerShape(10.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                album.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CdGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            BasicText(
                listOf(album.artist, HopCrate.formatBadgeText(resolved.provenance, album), "${album.tracks.size} tracks")
                    .filter(String::isNotBlank)
                    .joinToString(" · "),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CdChampagne, fontSize = 10.5.sp),
            )
            CratePill(if (caseOpen) "Close Jewel Case" else "Open Jewel Case", active = caseOpen, onClick = onToggleOpen)
            if (caseOpen) {
                CratePill(if (showDataSide) "Show Label Side" else "Flip to Data Side", active = showDataSide, onClick = onToggleSide)
            }
            CratePill("Load CD into Player", active = true, onClick = onLoadDisc)
            CratePill("Back to Shelf", active = false, onClick = onBack)
        }
    }
}
