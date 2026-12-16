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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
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

private val TapeDeskTop = Color(0xFF201A15)
private val TapeDeskEdge = Color(0xFF0E0B09)
private val TapeGold = Color(0xFFE3C16F)
private val TapeCream = Color(0xFFF3E7D1)
private val TapePanelBg = Color(0xFF231C16)
private val TapeBorder = Color(0xFF5D4B34)
private val TapeOxideDark = Color(0xFF2B1910)
private val TapeOxideMid = Color(0xFF472B1C)
private val TapeOxideRim = Color(0xFF6B432C)
private val TapeCounterBg = Color(0xFF171A15)
private val TapeCounterDigit = Color(0xFFE7DFCE)

private val TapeCamera = Camera()
private val TapeMatrix = Matrix()

/** Calibrated body coordinate box matching `app/src/main/assets/the-hop/tape-player/manifest.json`. */
internal object HopTapeAnchors {
    const val BODY_ASPECT = 358f / 198f
    const val HINGE_Y = 0.045f

    fun bodyRect(canvasSize: Size, doorAngleDeg: Float = 0f): HopCdBodyRect {
        // Fill ~96% width when closed so the 6 champagne mechanical keys & counter are huge and effortless to tap!
        val openFrac = (doorAngleDeg / HopTapePhysics.DOOR_OPEN_DEG).coerceIn(0f, 1f)
        val maxW = canvasSize.width * (0.96f - 0.12f * openFrac)
        val maxH = canvasSize.height * (0.76f - 0.24f * openFrac)
        val bodyW = minOf(maxW, maxH * BODY_ASPECT)
        val bodyH = bodyW / BODY_ASPECT
        val left = (canvasSize.width - bodyW) * 0.5f
        val closedTop = (canvasSize.height - bodyH) * 0.56f
        val openTop = canvasSize.height - bodyH - canvasSize.height * 0.04f
        val top = closedTop + (openTop - closedTop) * openFrac
        return HopCdBodyRect(left, top, bodyW, bodyH)
    }

    fun hitButton(body: HopCdBodyRect, pt: Offset): HopTapeButton? {
        if (pt.y !in (body.top + body.height * 0.760f)..(body.top + body.height * 1.010f)) return null
        val nx = (pt.x - body.left) / body.width.coerceAtLeast(1f)
        return when (nx) {
            in 0.190f..0.288f -> HopTapeButton.PLAY
            in 0.288f..0.384f -> HopTapeButton.PAUSE
            in 0.384f..0.480f -> HopTapeButton.STOP
            in 0.480f..0.578f -> HopTapeButton.REWIND
            in 0.578f..0.674f -> HopTapeButton.FAST_FORWARD
            in 0.674f..0.774f -> HopTapeButton.EJECT
            else -> null
        }
    }
}

/**
 * Interactive GoldenAge Tape 1980s portable cassette player surface.
 * Strictly shares the single authoritative [HopTurntable] / [VinylState] engine (`HOP-TAPE-AUD-001`) while
 * driving true conservation-of-tape reel radii, differential hub angular speeds, mechanical 3-digit counter,
 * smoked-acrylic hinged door, and physical Side A/B flipping (`HOP-TAPE-MECH-001..009`).
 */
@Composable
internal fun HopTapePlayerStage(
    art: HopArt,
    table: HopTurntable,
    vinylState: VinylState,
    machine: HopTapeMachine,
    onFlipSide: () -> Unit,
    onCommitWindSeek: (sideProgress: Float) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val measurer = rememberTextMeasurer(cacheSize = 24)
    var frameTick by remember { mutableLongStateOf(0L) }
    var uiRev by remember { mutableIntStateOf(0) }
    val latestState = remember { arrayOf(vinylState) }
    latestState[0] = vinylState

    val enginePlaying = table.motor && vinylState.rate > 0.05 && table.armMode == ArmMode.DOWN
    val nonCanonicalVinyl = table.reverse || abs(table.pitchPercent) > 0.05f

    LaunchedEffect(table.record?.track?.uri, table.record?.isSideB) {
        val rec = table.record
        if (rec != null) {
            machine.bindSeatedAlbum(rec.info?.album ?: rec.track.album.ifBlank { rec.track.title }, sideB = rec.isSideB)
            uiRev++
        }
    }

    // Monotonic conservation-of-tape stepper synchronized to authoritative engine playback (`HOP-TAPE-MECH-006`).
    LaunchedEffect(machine, table) {
        var lastNs = 0L
        while (true) {
            var moving = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) (1f / 60f) else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
                lastNs = now
                val st = latestState[0]
                val playing = table.motor && st.rate > 0.05 && table.armMode == ArmMode.DOWN
                val rec = table.record
                val posSec = if (table.sampleRate > 0) st.position / table.sampleRate else 0.0
                val durSec = if (table.sampleRate > 0 && table.totalFrames > 0) table.totalFrames.toDouble() / table.sampleRate else 180.0
                val sideDurs = rec?.sideDurations?.takeIf { it.isNotEmpty() }
                    ?: List((rec?.sideTrackCount ?: 1).coerceAtLeast(1)) { durSec }
                val sideProg = HopTapePhysics.trackTimeToSideProgress(sideDurs, rec?.sideTrackIndex ?: 0, posSec)
                val sideTotal = sideDurs.sum().coerceAtLeast(60.0)
                moving = machine.step(dt, playing, sideProg, sideTotal)
                if (machine.consumeFlipCompleted()) {
                    onFlipSide()
                }
                for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
                if (moving || playing) frameTick = now
            }
            if (!moving) {
                lastNs = 0L
                delay(32L)
            }
        }
    }

    val handleButton: (HopTapeButton) -> Unit = { btn ->
        when (btn) {
            HopTapeButton.EJECT -> {
                val mustStop = machine.requestEjectOrToggleDoor(enginePlaying)
                if (mustStop) table.stop()
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            }
            HopTapeButton.PLAY -> {
                val wasWinding = machine.transport == HopTapeTransport.FAST_FORWARD || machine.transport == HopTapeTransport.REWIND
                if (machine.pressTransport(HopTapeButton.PLAY)) {
                    if (wasWinding) {
                        val targetSideProg = HopTapePhysics.canonicalXToSideProgress(machine.canonicalX, machine.activeSide)
                        onCommitWindSeek(targetSideProg)
                    } else {
                        table.startCleanDigitalPlayback()
                    }
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                }
            }
            HopTapeButton.PAUSE -> {
                if (machine.pressTransport(HopTapeButton.PAUSE)) {
                    table.toggleDigitalPause()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH)
                }
            }
            HopTapeButton.STOP -> {
                val wasWinding = machine.transport == HopTapeTransport.FAST_FORWARD || machine.transport == HopTapeTransport.REWIND
                if (machine.pressTransport(HopTapeButton.STOP)) {
                    if (wasWinding) {
                        val targetSideProg = HopTapePhysics.canonicalXToSideProgress(machine.canonicalX, machine.activeSide)
                        onCommitWindSeek(targetSideProg)
                    }
                    table.stop()
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                }
            }
            HopTapeButton.FAST_FORWARD, HopTapeButton.REWIND -> {
                if (machine.pressTransport(btn)) {
                    // Authentic tape fast-wind pauses music cleanly without ever reversing audio (`HOP-TAPE-AUD-004`).
                    if (enginePlaying) table.stop()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                }
            }
        }
        for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
        uiRev++
        frameTick++
    }

    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(TapeDeskTop, TapeDeskEdge)))) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(machine, table, enginePlaying) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val body = HopTapeAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.doorAngleDeg)
                        val hit = HopTapeAnchors.hitButton(body, down.position)
                        when {
                            hit != null -> {
                                down.consume()
                                handleButton(hit)
                            }
                            body.rect(0.810f, 0.640f, 0.960f, 0.765f).contains(down.position) -> {
                                down.consume()
                                machine.resetCounter()
                                for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
                                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH)
                                uiRev++
                                frameTick++
                            }
                            body.rect(0.06f, 0.02f, 0.94f, 0.62f).contains(down.position) ||
                                (machine.doorState == HopTapeDoorState.OPEN && body.rect(0.06f, -0.78f, 0.94f, 0.06f).contains(down.position)) -> {
                                down.consume()
                                handleButton(HopTapeButton.EJECT)
                            }
                        }
                    }
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            @Suppress("UNUSED_EXPRESSION")
            uiRev
            val body = HopTapeAnchors.bodyRect(size, machine.doorAngleDeg)
            val rec = table.record
            val labelTitle = rec?.info?.album?.ifBlank { rec.track.album } ?: rec?.track?.title ?: "GoldenAge Mixtape"
            drawTapePlayerHardware(
                art = art,
                body = body,
                machine = machine,
                enginePlaying = enginePlaying,
                labelTitle = labelTitle,
                measurer = measurer,
            )
        }

        @Suppress("UNUSED_EXPRESSION")
        frameTick
        @Suppress("UNUSED_EXPRESSION")
        uiRev
        HopTapeStatusOverlay(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp, start = 12.dp, end = 12.dp),
            machine = machine,
            doorOpen = machine.doorState == HopTapeDoorState.OPEN,
            nonCanonicalVinyl = nonCanonicalVinyl,
            onFlipSide = {
                val mustStop = machine.startCassetteFlipAnimation(enginePlaying)
                if (mustStop) table.stop()
                for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
                uiRev++
                frameTick++
            },
            onCycleShell = {
                machine.cycleShellStyle()
                uiRev++
                frameTick++
            },
            onReturnToNormalSpeed = {
                table.chooseReverse(false)
                table.resetPitch()
                uiRev++
            },
        )
    }
}

@Composable
private fun HopTapeStatusOverlay(
    modifier: Modifier,
    machine: HopTapeMachine,
    doorOpen: Boolean,
    nonCanonicalVinyl: Boolean,
    onFlipSide: () -> Unit,
    onCycleShell: () -> Unit,
    onReturnToNormalSpeed: () -> Unit,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val sideTag = if (machine.activeSide == HopTapeSide.SIDE_A) "SIDE A" else "SIDE B"
        val stateTag = when {
            machine.isFlipping -> "FLIPPING"
            doorOpen -> "DOOR OPEN"
            machine.transport == HopTapeTransport.PLAYING -> "PLAY"
            machine.transport == HopTapeTransport.PAUSED -> "PAUSE"
            machine.transport == HopTapeTransport.FAST_FORWARD -> "FF »"
            machine.transport == HopTapeTransport.REWIND -> "« REW"
            machine.transport == HopTapeTransport.END_OF_SIDE -> "END"
            else -> "STOP"
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC14100C))
                .border(1.dp, TapeBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText("GoldenAge Tape · $sideTag · $stateTag", style = TextStyle(color = TapeCream, fontSize = 10.5.sp))
        }
        CratePill("↻ Flip $sideTag", active = machine.activeSide == HopTapeSide.SIDE_B, onClick = onFlipSide)
        CratePill(machine.shellStyle.label, active = false, onClick = onCycleShell)
        if (nonCanonicalVinyl) {
            CratePill("Return to 1.0×", active = true, onClick = onReturnToNormalSpeed)
        }
    }
}

private fun DrawScope.drawTapePlayerHardware(
    art: HopArt,
    body: HopCdBodyRect,
    machine: HopTapeMachine,
    enginePlaying: Boolean,
    labelTitle: String,
    measurer: TextMeasurer,
) {
    // 1. Soft tabletop contact shadow under chassis
    drawOval(
        Brush.radialGradient(
            listOf(Color.Black.copy(alpha = 0.60f), Color.Transparent),
            center = Offset(body.left + body.width * 0.50f, body.bottom - body.height * 0.04f),
            radius = body.width * 0.55f,
        ),
        topLeft = Offset(body.left - body.width * 0.04f, body.bottom - body.height * 0.14f),
        size = Size(body.width * 1.08f, body.height * 0.24f),
    )

    val showingInnerDoor = machine.doorAngleDeg >= 44f
    if (showingInnerDoor) {
        drawTapeDoorOpenBehind(art, body, machine.doorAngleDeg)
    }

    // 2. Empty cassette deck chassis (`tape-body-empty.webp`)
    art.sprite("tape-player/tape-body-empty.webp")?.let { bmp ->
        drawImage(
            bmp,
            IntOffset.Zero,
            IntSize(bmp.width, bmp.height),
            IntOffset(body.left.roundToInt(), body.top.roundToInt()),
            IntSize(body.width.roundToInt(), body.height.roundToInt()),
        )
    }

    // 3. Seated physical cassette with exact conservation-of-tape dynamic packs & spinning hubs (`HOP-TAPE-GFX-001`)!
    //    During a Side A <-> Side B flip, lifts cleanly out of the well and rotates 180 deg in 3D without distortion!
    if (machine.tapeOwner == HopTapeOwner.SEATED) {
        val baseWell = body.rect(0.088f, 0.095f, 0.912f, 0.555f)
        if (machine.isFlipping && machine.flipProgress in 0.22f..0.78f) {
            val u = ((machine.flipProgress - 0.22f) / 0.56f).coerceIn(0f, 1f)
            val lift = kotlin.math.sin(Math.PI * u).toFloat()
            val yawDeg = u * 180f
            val equivYaw = if (yawDeg > 90f) yawDeg - 180f else yawDeg
            val cx = baseWell.center.x
            val cy = baseWell.center.y - lift * body.height * 0.34f
            val scaleUp = 1f + 0.16f * lift
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.withSave {
                    TapeCamera.save()
                    TapeCamera.setLocation(0f, 0f, -42f)
                    TapeCamera.rotateY(equivYaw)
                    TapeCamera.getMatrix(TapeMatrix)
                    TapeCamera.restore()
                    TapeMatrix.preScale(scaleUp, scaleUp)
                    TapeMatrix.preTranslate(-baseWell.width * 0.5f, -baseWell.height * 0.5f)
                    TapeMatrix.postTranslate(cx, cy)
                    concat(TapeMatrix)
                    drawSeatedCassetteWithConservedReels(
                        art = art,
                        wellRect = Rect(0f, 0f, baseWell.width, baseWell.height),
                        machine = machine,
                        labelTitle = labelTitle,
                        measurer = measurer,
                    )
                }
            }
        } else {
            drawSeatedCassetteWithConservedReels(
                art = art,
                wellRect = baseWell,
                machine = machine,
                labelTitle = labelTitle,
                measurer = measurer,
            )
        }
    }

    // 4. Translucent smoked-acrylic cassette door pivoting around rear hinge so spools stay visible through glass!
    if (!showingInnerDoor) {
        drawTapeDoorClosedOuter(art, body, machine.doorAngleDeg)
    }

    // 5. Glowing amber transport LED + 3-digit mechanical rolling counter + depressed latch feedback
    val ledOn = enginePlaying || machine.transport == HopTapeTransport.FAST_FORWARD || machine.transport == HopTapeTransport.REWIND
    art.sprite(if (ledOn) "tape-player/tape-led-on.webp" else "tape-player/tape-led-off.webp")?.let { led ->
        val pos = body.px(0.728f, 0.680f)
        val lw = body.width * 0.070f
        val lh = lw * (led.height.toFloat() / led.width.toFloat())
        drawImage(
            led,
            IntOffset.Zero,
            IntSize(led.width, led.height),
            IntOffset((pos.x - lw * 0.5f).roundToInt(), (pos.y - lh * 0.5f).roundToInt()),
            IntSize(lw.roundToInt(), lh.roundToInt()),
        )
    }

    drawMechanicalCounter(body, machine.counterDigits, measurer)
    drawLatchedKeyHighlight(body, machine)
}

private fun DrawScope.drawSeatedCassetteWithConservedReels(
    art: HopArt,
    wellRect: Rect,
    machine: HopTapeMachine,
    labelTitle: String,
    measurer: TextMeasurer,
) {
    val spools = HopTapePhysics.computeSpools(machine.canonicalX, machine.activeSide, 0f)
    val leftHubCenter = Offset(wellRect.left + wellRect.width * 0.285f, wellRect.top + wellRect.height * 0.485f)
    val rightHubCenter = Offset(wellRect.left + wellRect.width * 0.715f, wellRect.top + wellRect.height * 0.485f)
    // Scale physical mm -> pixels inside cassette well so constant hub matches exact shell hub hole!
    val pxPerMm = (wellRect.width * 0.088f) / HopTapePhysics.HUB_RADIUS_MM
    val hubRadiusPx = HopTapePhysics.HUB_RADIUS_MM * pxPerMm
    val leftPackRx = spools.screenLeftMm * pxPerMm
    val rightPackRx = spools.screenRightMm * pxPerMm
    val packSquashY = (wellRect.height / wellRect.width) * (294f / 180f)

    clipRect(wellRect.left, wellRect.top, wellRect.right, wellRect.bottom) {
        // Dark neutral interior cavity behind the transparent window & hub cutouts
        drawRoundRect(
            Color(0xFF151210),
            topLeft = Offset(wellRect.left + wellRect.width * 0.06f, wellRect.top + wellRect.height * 0.14f),
            size = Size(wellRect.width * 0.88f, wellRect.height * 0.72f),
            cornerRadius = CornerRadius(6f, 6f),
        )

        // Dynamic brown magnetic oxide tape packs (exact area conservation: left shrinks as right grows!)
        drawMagneticTapePack(leftHubCenter, leftPackRx, hubRadiusPx, packSquashY)
        drawMagneticTapePack(rightHubCenter, rightPackRx, hubRadiusPx, packSquashY)

        // Continuous magnetic oxide tape ribbon running between both reels
        drawLine(
            TapeOxideMid,
            Offset(leftHubCenter.x, leftHubCenter.y + leftPackRx * packSquashY * 0.85f),
            Offset(rightHubCenter.x, rightHubCenter.y + rightPackRx * packSquashY * 0.85f),
            strokeWidth = 3.5f,
        )

        // Rotating constant-diameter beige hubs (`cassette-hub.webp`) at exact differential speeds omega = |v|/r!
        val hubBmp = art.sprite("tape-player/cassette-hub.webp")
        drawSpinningCassetteHub(hubBmp, leftHubCenter, hubRadiusPx, packSquashY, machine.leftHubAngleDeg)
        drawSpinningCassetteHub(hubBmp, rightHubCenter, hubRadiusPx, packSquashY, machine.rightHubAngleDeg)

        // Window-masked cassette shell cleanly OVER packs & hubs (ZERO double-baked reels — `HOP-TAPE-GFX-001`!)
        art.sprite(machine.shellStyle.spriteName)?.let { shell ->
            drawImage(
                shell,
                IntOffset.Zero,
                IntSize(shell.width, shell.height),
                IntOffset(wellRect.left.roundToInt(), wellRect.top.roundToInt()),
                IntSize(wellRect.width.roundToInt(), wellRect.height.roundToInt()),
            )
        }

        // Crisp album title + Side A/B indicator printed on the cassette's upper cream label area
        val sideChar = if (machine.activeSide == HopTapeSide.SIDE_A) "A" else "B"
        val labelFontSp = (wellRect.height * 0.105f).coerceIn(8f, 14f).sp
        val layout = measurer.measure(
            "$sideChar · $labelTitle",
            style = TextStyle(color = Color(0xFF282018), fontSize = labelFontSp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = (wellRect.width * 0.68f).toInt().coerceAtLeast(32)),
        )
        drawText(
            layout,
            topLeft = Offset(wellRect.left + wellRect.width * 0.16f, wellRect.top + wellRect.height * 0.165f),
        )
    }
}

private fun DrawScope.drawMagneticTapePack(center: Offset, outerRx: Float, hubR: Float, squashY: Float) {
    if (outerRx <= hubR + 0.5f) return
    withTransform({
        translate(center.x, center.y)
        scale(1f, squashY, Offset.Zero)
    }) {
        drawCircle(
            Brush.radialGradient(
                0.00f to TapeOxideDark,
                (hubR / outerRx).coerceIn(0.15f, 0.90f) to TapeOxideDark,
                0.82f to TapeOxideMid,
                0.96f to TapeOxideRim,
                1.00f to TapeOxideDark,
                center = Offset.Zero,
                radius = outerRx,
            ),
            radius = outerRx,
            center = Offset.Zero,
        )
        // Subtle wound magnetic tape layer rings (never vinyl music grooves)
        val rings = 3
        for (i in 1..rings) {
            val rr = hubR + (outerRx - hubR) * (i.toFloat() / (rings + 1))
            drawCircle(Color.Black.copy(alpha = 0.24f), rr, Offset.Zero, style = Stroke(width = 1.2f))
        }
    }
}

private fun DrawScope.drawSpinningCassetteHub(
    hubBmp: androidx.compose.ui.graphics.ImageBitmap?,
    center: Offset,
    radiusPx: Float,
    squashY: Float,
    angleDeg: Float,
) {
    withTransform({
        translate(center.x, center.y)
        scale(1f, squashY, Offset.Zero)
        rotate(angleDeg % 360f, Offset.Zero)
    }) {
        if (hubBmp != null) {
            val r = radiusPx.roundToInt().coerceAtLeast(4)
            drawImage(hubBmp, IntOffset.Zero, IntSize(hubBmp.width, hubBmp.height), IntOffset(-r, -r), IntSize(r * 2, r * 2))
        } else {
            drawCircle(TapeCream, radiusPx, Offset.Zero, style = Stroke(width = 4f))
        }
    }
}

private fun DrawScope.drawTapeDoorClosedOuter(art: HopArt, body: HopCdBodyRect, doorAngleDeg: Float) {
    val door = art.sprite("tape-player/tape-door-outer.webp") ?: return
    // Pixel-calibrated against `tape-player-closed.webp` reference: sits flush on champagne chassis rim!
    val dw = body.width * 0.952f
    val dh = body.height * 0.715f
    val hingeX = body.left + body.width * 0.50f
    val hingeY = body.top - body.height * 0.115f
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            TapeCamera.save()
            TapeCamera.setLocation(0f, 0f, -34f)
            TapeCamera.rotateX(doorAngleDeg * 1.15f)
            TapeCamera.getMatrix(TapeMatrix)
            TapeCamera.restore()
            TapeMatrix.preTranslate(-dw * 0.5f, 0f)
            TapeMatrix.postTranslate(hingeX, hingeY)
            concat(TapeMatrix)
            // Keep smoked acrylic door gently translucent so moving tape packs stay crisp & legible through glass!
            drawImage(door, IntOffset.Zero, IntSize(door.width, door.height), IntOffset.Zero, IntSize(dw.roundToInt(), dh.roundToInt()), alpha = 0.72f)
        }
    }
}

private fun DrawScope.drawTapeDoorOpenBehind(art: HopArt, body: HopCdBodyRect, doorAngleDeg: Float) {
    val doorInner = art.sprite("tape-player/tape-door-inner.webp") ?: return
    // Pixel-calibrated against `tape-player-open.webp`: vertically flipped so brass hinges join chassis rim cleanly!
    val dw = body.width * 0.935f
    val dh = body.height * 0.695f
    val hingeX = body.left + body.width * 0.50f
    val hingeY = body.top + body.height * 0.095f
    val openFrac = ((doorAngleDeg - 44f) / (HopTapePhysics.DOOR_OPEN_DEG - 44f)).coerceIn(0f, 1f)
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            TapeCamera.save()
            TapeCamera.setLocation(0f, 0f, -38f)
            TapeCamera.rotateX(-(1f - openFrac) * 44f)
            TapeCamera.getMatrix(TapeMatrix)
            TapeCamera.restore()
            // Flip inner-door sprite vertically around its vertical midpoint so the two brass hinges sit at the bottom seam!
            TapeMatrix.preTranslate(-dw * 0.5f, 0f)
            TapeMatrix.preScale(1f, -1f)
            TapeMatrix.postTranslate(hingeX, hingeY)
            concat(TapeMatrix)
            drawImage(doorInner, IntOffset.Zero, IntSize(doorInner.width, doorInner.height), IntOffset.Zero, IntSize(dw.roundToInt(), dh.roundToInt()))
        }
    }
}

private fun DrawScope.drawMechanicalCounter(body: HopCdBodyRect, digits: String, measurer: TextMeasurer) {
    val r = body.rect(0.816f, 0.648f, 0.922f, 0.720f)
    drawRoundRect(TapeCounterBg, r.topLeft, r.size, CornerRadius(3f, 3f))
    val fontSp = (r.height * 0.56f).coerceIn(8f, 15f).sp
    val layout = measurer.measure(
        digits,
        style = TextStyle(color = TapeCounterDigit, fontSize = fontSp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace),
        maxLines = 1,
        constraints = Constraints(maxWidth = r.width.toInt().coerceAtLeast(16)),
    )
    drawText(
        layout,
        topLeft = Offset(r.left + (r.width - layout.size.width) * 0.5f, r.top + (r.height - layout.size.height) * 0.5f),
    )
}

private fun DrawScope.drawLatchedKeyHighlight(body: HopCdBodyRect, machine: HopTapeMachine) {
    val latchedBtn = when (machine.transport) {
        HopTapeTransport.PLAYING -> HopTapeButton.PLAY
        HopTapeTransport.PAUSED -> HopTapeButton.PAUSE
        HopTapeTransport.FAST_FORWARD -> HopTapeButton.FAST_FORWARD
        HopTapeTransport.REWIND -> HopTapeButton.REWIND
        else -> machine.pressedButton
    } ?: return
    val xSpan = when (latchedBtn) {
        HopTapeButton.PLAY -> 0.195f to 0.286f
        HopTapeButton.PAUSE -> 0.290f to 0.382f
        HopTapeButton.STOP -> 0.386f to 0.478f
        HopTapeButton.REWIND -> 0.482f to 0.576f
        HopTapeButton.FAST_FORWARD -> 0.580f to 0.672f
        HopTapeButton.EJECT -> 0.676f to 0.768f
    }
    val rect = body.rect(xSpan.first, 0.788f, xSpan.second, 0.925f)
    drawRoundRect(Color.Black.copy(alpha = 0.26f), rect.topLeft, rect.size, CornerRadius(4f, 4f))
    drawRoundRect(TapeGold.copy(alpha = 0.55f), rect.topLeft, rect.size, CornerRadius(4f, 4f), style = Stroke(width = 2f))
}

/**
 * Interactive Clear Cassette Case Shelf & Unfolded Trifold J-Card Inspector (`HOP-TAPE-GEO-003`).
 * Shares the exact same [HopAlbum] library & [HopArtworkRepository] — zero duplicate cache or scanner!
 */
@Composable
internal fun HopTapeCaseShelfView(
    albums: List<HopAlbum>,
    art: HopArt,
    machine: HopTapeMachine,
    onInsertAlbumTape: (HopAlbum, HopTapeSide) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    var inspectedKey by remember { mutableStateOf<String?>(null) }
    var showJCard by remember { mutableStateOf(false) }

    val inspected = remember(albums, inspectedKey) { albums.firstOrNull { it.key == inspectedKey } }
    if (inspected != null) {
        val resolved by produceState(initialValue = HopResolvedArt(), key1 = inspected.key, key2 = artVer) {
            value = repo.resolveLocalFirst(context, inspected, detail = true)
        }
        LaunchedEffect(inspected.key) { repo.requestOnlineEnrichment(context, inspected) }
        HopTapeCaseInspector(
            album = inspected,
            resolved = resolved,
            art = art,
            showJCard = showJCard,
            onToggleJCard = {
                showJCard = !showJCard
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            },
            onInsertSide = { side ->
                machine.seatCassette(inspected.key, side)
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                onInsertAlbumTape(inspected, side)
                inspectedKey = null
                showJCard = false
            },
            onBack = {
                inspectedKey = null
                showJCard = false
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
            HopTapeCaseShelfCard(
                album = album,
                art = art,
                active = machine.seatedAlbumKey == album.key,
                artVer = artVer,
                onClick = {
                    inspectedKey = album.key
                    showJCard = true
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                },
            )
        }
    }
}

@Composable
private fun HopTapeCaseShelfCard(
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
    val cover = resolved.frontThumb ?: resolved.frontDetail ?: art.sprite("sleeve-goldenage-2.webp")
    val caseClosed = art.sprite("tape-player/cassette-case-closed.webp")

    Column(
        Modifier
            .width(230.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xFF2D241C) else TapePanelBg)
            .border(if (active) 2.dp else 1.dp, if (active) TapeGold else TapeBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().aspectRatio(279f / 145f)) {
                if (caseClosed != null) {
                    Image(caseClosed, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                if (cover != null) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp).clip(RoundedCornerShape(3.dp))) {
                        Image(cover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
        }
        BasicText(
            album.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = TapeGold, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
        )
        BasicText(
            "Cassette · Side A (${album.sideA.size}) / B (${album.sideB.size})",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = TapeCream.copy(alpha = 0.8f), fontSize = 10.sp),
        )
    }
}

@Composable
private fun HopTapeCaseInspector(
    album: HopAlbum,
    resolved: HopResolvedArt,
    art: HopArt,
    showJCard: Boolean,
    onToggleJCard: () -> Unit,
    onInsertSide: (HopTapeSide) -> Unit,
    onBack: () -> Unit,
) {
    val cover = resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-2.webp")
    val jcard = art.sprite("tape-player/cassette-jcard.webp")
    val caseOpen = art.sprite("tape-player/cassette-case-open.webp")

    Row(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.radialGradient(listOf(Color(0xFF282019), Color(0xFF120E0B))))
            .border(1.dp, TapeBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (showJCard && jcard != null) {
                Box(Modifier.fillMaxWidth(0.95f).aspectRatio(262f / 142f)) {
                    Image(jcard, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Left J-Card front panel with verified cover art
                        Box(Modifier.weight(0.9f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            if (cover != null) {
                                Image(cover, contentDescription = null, Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop)
                            }
                        }
                        // Center & right unfolded cream paper tracklist panels (Side A / Side B)
                        Column(Modifier.weight(1.1f).fillMaxHeight().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText("SIDE A", style = TextStyle(color = Color(0xFF3A2918), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold))
                            album.sideA.take(6).forEachIndexed { idx, tr ->
                                BasicText("${idx + 1}. ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Color(0xFF261C12), fontSize = 10.sp))
                            }
                        }
                        Column(Modifier.weight(1.0f).fillMaxHeight().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText("SIDE B", style = TextStyle(color = Color(0xFF3A2918), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold))
                            if (album.sideB.isEmpty()) {
                                BasicText("(Single-sided virtual tape)", style = TextStyle(color = Color(0xFF6B5B4B), fontSize = 9.5.sp))
                            } else {
                                album.sideB.take(6).forEachIndexed { idx, tr ->
                                    BasicText("${idx + 1}. ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Color(0xFF261C12), fontSize = 10.sp))
                                }
                            }
                        }
                    }
                }
            } else if (caseOpen != null) {
                Image(caseOpen, contentDescription = null, Modifier.fillMaxHeight(0.9f), contentScale = ContentScale.Fit)
            }
        }

        Column(
            Modifier
                .width(220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(TapePanelBg)
                .border(1.dp, TapeBorder, RoundedCornerShape(10.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                album.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = TapeGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            BasicText(
                "Virtual Cassette · ${album.tracks.size} tracks",
                style = TextStyle(color = TapeCream, fontSize = 10.5.sp),
            )
            CratePill(if (showJCard) "View Open Case" else "Unfold J-Card", active = showJCard, onClick = onToggleJCard)
            CratePill("Insert Side A", active = true) { onInsertSide(HopTapeSide.SIDE_A) }
            if (album.sideB.isNotEmpty()) {
                CratePill("Insert Side B", active = false) { onInsertSide(HopTapeSide.SIDE_B) }
            }
            CratePill("Back to Shelf", active = false, onClick = onBack)
        }
    }
}
