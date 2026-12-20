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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.layout.onSizeChanged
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
        val maxH = canvasSize.height * (0.78f - 0.30f * openFrac)
        val bodyW = minOf(maxW, maxH * BODY_ASPECT)
        val bodyH = bodyW / BODY_ASPECT
        val left = (canvasSize.width - bodyW) * 0.5f
        val closedTop = (canvasSize.height - bodyH) * 0.56f
        val openTop = canvasSize.height - bodyH - canvasSize.height * 0.02f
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
    getVinylState: () -> VinylState,
    machine: HopCdMachine,
    activeTrackIndex: Int,
    trackCount: Int,
    activeAlbum: HopAlbum? = null,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val measurer = rememberTextMeasurer(cacheSize = 24)
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer = repo.albumVersion(activeAlbum?.key)
    val loaded = activeAlbum?.takeIf { table.record != null }
    val resolvedDiscArt by androidx.compose.runtime.key(loaded?.key, loaded?.coverTrack?.uri) {
        produceState(initialValue = HopResolvedArt(), key1 = artVer) {
            if (loaded != null) value = repo.resolveLocalFirst(context, loaded, detail = true)
        }
    }
    LaunchedEffect(loaded?.key) {
        loaded?.let { repo.requestOnlineEnrichment(context, it) }
    }
    val discCoverArt = resolvedDiscArt.cdDiscArt ?: resolvedDiscArt.cdFrontDetail ?: resolvedDiscArt.frontDetail ?: resolvedDiscArt.frontThumb ?: table.record?.info?.art
    var frameTick by remember { mutableLongStateOf(0L) }
    var uiRev by remember { mutableIntStateOf(0) }
    var stageSize by remember { mutableStateOf(Size.Zero) }
    val currentGetVinylState by androidx.compose.runtime.rememberUpdatedState(getVinylState)
    val currentOnPrevTrack by androidx.compose.runtime.rememberUpdatedState(onPrevTrack)
    val currentOnNextTrack by androidx.compose.runtime.rememberUpdatedState(onNextTrack)
    val currentActiveAlbum by androidx.compose.runtime.rememberUpdatedState(activeAlbum)

    val nonCanonicalVinyl = table.reverse || abs(table.pitchPercent) > 0.05f || abs(table.nominalRate - 1.0) > 0.01

    LaunchedEffect(table.record?.track?.uri, activeAlbum?.key) {
        val rec = table.record
        if (rec != null) {
            machine.bindSeatedAlbum(activeAlbum?.key ?: rec.info?.album?.ifBlank { rec.track.album } ?: rec.track.album.ifBlank { rec.track.title })
            uiRev++
        }
    }

    // Monotonic physics stepper synchronized to authoritative engine playback state (`HOP-CD-AUD-001`).
    LaunchedEffect(machine, table) {
        runCdStepperLoop(machine, table, { currentGetVinylState() }, onUiChange = { uiRev++ }, onFrameTick = { frameTick = it })
    }

    val handleButton: (HopCdButton) -> Unit = { btn ->
        val stNow = currentGetVinylState()
        val livePlaying = table.isActivelyPlaying(stNow)
        when (btn) {
            HopCdButton.HOLD -> {
                machine.toggleHold()
                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH)
            }
            HopCdButton.EJECT -> {
                if (machine.requestEjectOrToggleLid(livePlaying || table.motor || table.armMode == ArmMode.CUED)) {
                    table.stopAndResetDigital()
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
                    currentOnPrevTrack()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                }
            }
            HopCdButton.NEXT -> {
                if (machine.onTransportButton(HopCdButton.NEXT)) {
                    currentOnNextTrack()
                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                }
            }
        }
        for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
        uiRev++
        frameTick++
    }
    val currentHandleButton by androidx.compose.runtime.rememberUpdatedState(handleButton)

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(CdDeskTop, CdDeskEdge)))
            .onSizeChanged { stageSize = Size(it.width.toFloat(), it.height.toFloat()) },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(machine, table) {
                    detectTapGestures(
                        onTap = { pos ->
                            val body = HopCdAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.lidAngleDeg)
                            val hit = HopCdAnchors.hitButton(body, pos)
                            if (hit != null) currentHandleButton(hit)
                        },
                        onDoubleTap = { pos ->
                            val body = HopCdAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.lidAngleDeg)
                            val onLid = body.rect(0.06f, 0.00f, 0.94f, 0.72f).contains(pos) ||
                                (machine.lidState == HopCdLidState.OPEN && body.rect(0.06f, -0.78f, 0.94f, 0.04f).contains(pos))
                            if (onLid) {
                                val canReseat = machine.lidState == HopCdLidState.OPEN &&
                                    machine.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER &&
                                    currentActiveAlbum?.key != null && table.record != null
                                if (canReseat) {
                                    currentActiveAlbum?.key?.let { machine.seatDiscInPlayer(it) }
                                } else {
                                    currentHandleButton(HopCdButton.EJECT)
                                }
                                uiRev++
                                frameTick++
                            }
                        },
                    )
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            @Suppress("UNUSED_EXPRESSION")
            uiRev
            // Read stateRevision to subscribe the Canvas draw phase to CD machine transitions.
            @Suppress("UNUSED_EXPRESSION")
            machine.stateRevision
            val body = HopCdAnchors.bodyRect(size, machine.lidAngleDeg)
            val st = currentGetVinylState()
            val livePlaying = table.isActivelyPlaying(st)
            val livePaused = !livePlaying && machine.pausedLatched
            val posSec = if (table.sampleRate > 0) table.playbackFrame(st) / table.sampleRate else 0.0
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
                playing = livePlaying,
                paused = livePaused,
                nonCanonicalVinylState = nonCanonicalVinyl,
            )
            drawCdPlayerHardware(
                art = art,
                body = body,
                machine = machine,
                lcd = lcd,
                albumArt = discCoverArt,
                titleText = activeAlbum?.title ?: table.record?.info?.title ?: table.record?.track?.title.orEmpty(),
                measurer = measurer,
            )
        }

        HopCdAccessibleLayer(stageSize, uiRev, machine, table, { currentGetVinylState() }, { currentHandleButton(it) })

        HopCdStatusOverlay(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp, start = 12.dp, end = 12.dp),
            machine = machine,
            nonCanonicalVinyl = nonCanonicalVinyl,
            onLoadDiscAnim = {
                val key = machine.seatedAlbumKey ?: table.record?.track?.uri?.toString()
                if (!machine.holdLocked && table.record != null && key != null) {
                    table.stopAndResetDigital()
                    machine.startDiscLoadAnimation(key)
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    uiRev++
                }
            },
            onReturnToDigital = {
                table.chooseReverse(false)
                table.resetPitch()
                table.choosePlatterRpm(if (table.format == HopFormat.SINGLE) com.goldenageretro.vinyl.Rpm.RPM_45 else com.goldenageretro.vinyl.Rpm.RPM_33)
                uiRev++
            },
        )
    }
}

internal fun stepCdTransport(
    machine: HopCdMachine,
    table: HopTurntable,
    dt: Float,
    playing: Boolean,
    st: VinylState,
): Boolean {
    val paused = !playing && machine.pausedLatched
    val progress = if (table.totalFrames > 0) (table.playbackFrame(st) / table.totalFrames).toFloat().coerceIn(0f, 1f) else 0f
    val moving = machine.step(dt, playing, paused, progress)
    if (machine.consumeAutoPlayReady() && machine.onTransportButton(HopCdButton.PLAY)) {
        table.startCleanDigitalPlayback()
    }
    for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
    return moving
}

private suspend fun runCdStepperLoop(
    machine: HopCdMachine,
    table: HopTurntable,
    getVinylState: () -> VinylState,
    onUiChange: () -> Unit,
    onFrameTick: (Long) -> Unit,
) {
    var lastNs = 0L
    var prevOverlayState = Triple(machine.isLoadingDisc, machine.lidState, machine.holdLocked)
    while (true) {
        var moving = false
        withFrameNanos { now ->
            val dt = if (lastNs == 0L) (1f / 60f) else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
            lastNs = now
            val st = getVinylState()
            val playing = table.isActivelyPlaying(st)
            moving = stepCdTransport(machine, table, dt, playing, st)
            val nextOverlayState = Triple(machine.isLoadingDisc, machine.lidState, machine.holdLocked)
            if (nextOverlayState != prevOverlayState) {
                prevOverlayState = nextOverlayState
                onUiChange()
            }
            if (moving || playing) onFrameTick(now)
        }
        if (!moving) {
            lastNs = 0L
            delay(32L)
        }
    }
}

@Composable
private fun HopCdStatusOverlay(
    modifier: Modifier,
    machine: HopCdMachine,
    nonCanonicalVinyl: Boolean,
    onLoadDiscAnim: () -> Unit,
    onReturnToDigital: () -> Unit,
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val lidHint = when {
            machine.isLoadingDisc -> "GoldenAge Digital · Loading Disc..."
            machine.holdLocked -> "HOLD LOCKED · Unlock switch to control"
            machine.lidState == HopCdLidState.OPEN -> "Lid Open · Double-tap lid or tap Eject to close"
            else -> "Double-tap lid or tap Eject"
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
        CratePill("⊙ Load Disc", active = machine.isLoadingDisc, onClick = onLoadDiscAnim)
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

    val loadingInAir = machine.isLoadingDisc && machine.loadProgress in 0.18f..0.74f
    val loadingBeforeEntry = machine.isLoadingDisc && machine.loadProgress < 0.18f

    // 4. Inside-out optical pickup sled + seated Compact Disc (ONLY drawn when lid is not occluding well — `HOP-CD-GFX-001`!)
    if (!pose.discOccluded) {
        drawOpticalPickupSled(art, body, machine.pickupRailNorm)
        if (machine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER && !loadingInAir && !loadingBeforeEntry) {
            with(HopCdDisc3D) {
                drawSeatedCompactDisc3D(art, body, machine.discAngleDeg, albumArt, titleText)
            }
        } else if (loadingBeforeEntry) {
            with(HopCdDisc3D) {
                drawCenterSpindleCap(art, body)
            }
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
    val activeCdBtn = when {
        lcd.playing -> HopCdButton.PLAY
        lcd.paused -> HopCdButton.PAUSE
        machine.lidState == HopCdLidState.OPEN -> HopCdButton.EJECT
        machine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER -> HopCdButton.STOP
        else -> null
    }
    if (activeCdBtn != null) drawCdIlluminatedButton(body, activeCdBtn)
    machine.pressedButton?.takeIf { it != HopCdButton.HOLD && it != activeCdBtn }?.let { pressed ->
        drawCdIlluminatedButton(body, pressed)
    }

    // 8. Floating 3D solid polycarbonate Compact Disc gliding down & snapping onto the 3-ball spindle (drawn ON TOP of chassis!)
    if (loadingInAir) {
        val u = ((machine.loadProgress - 0.18f) / 0.56f).coerceIn(0f, 1f)
        with(HopCdDisc3D) {
            drawLoadingCompactDisc3D(art, body, u, albumArt, titleText)
        }
    }
}

private val CdLedGreen = Color(0xFF34F274)
private val CdLedRed = Color(0xFFFF3E3E)
private val CdLedAmber = Color(0xFFFFBE3B)
private val cdIconPath = androidx.compose.ui.graphics.Path()

private fun DrawScope.drawCdIlluminatedButton(body: HopCdBodyRect, btn: HopCdButton) {
    val (cxNorm, cyNorm, iwNorm, ihNorm) = when (btn) {
        HopCdButton.PLAY -> floatArrayOf(0.5016f, 0.8969f, 0.0215f, 0.0305f)
        HopCdButton.PAUSE -> floatArrayOf(0.5878f, 0.8946f, 0.0180f, 0.0315f)
        HopCdButton.STOP -> floatArrayOf(0.6661f, 0.8924f, 0.0185f, 0.0285f)
        HopCdButton.PREV -> floatArrayOf(0.7445f, 0.8857f, 0.0310f, 0.0245f)
        HopCdButton.NEXT -> floatArrayOf(0.8220f, 0.8857f, 0.0310f, 0.0245f)
        HopCdButton.EJECT -> floatArrayOf(0.9000f, 0.8834f, 0.0245f, 0.0305f)
        HopCdButton.HOLD -> return
    }
    val ledColor = when (btn) {
        HopCdButton.PLAY, HopCdButton.PREV, HopCdButton.NEXT -> CdLedGreen
        HopCdButton.STOP -> CdLedRed
        HopCdButton.PAUSE, HopCdButton.EJECT -> CdLedAmber
        HopCdButton.HOLD -> return
    }
    val cx = body.left + cxNorm * body.width
    val cy = body.top + cyNorm * body.height
    val iw = iwNorm * body.width
    val ih = ihNorm * body.height
    val haloR = maxOf(iw, ih) * 0.95f
    // Subtle tight LED halo localized strictly to the engraved icon symbol (brushed metal key cap stays clean!)
    drawCircle(
        Brush.radialGradient(
            listOf(ledColor.copy(alpha = 0.52f), ledColor.copy(alpha = 0.16f), Color.Transparent),
            center = Offset(cx, cy),
            radius = haloR,
        ),
        radius = haloR,
        center = Offset(cx, cy),
    )
    drawIlluminatedTransportGlyph(btn.name, cx, cy, iw, ih, ledColor, cdIconPath)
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
    val fontSizeSp = minOf(r.height * 0.34f, r.width * 0.115f).coerceIn(6.5f, 12.5f).sp
    val smallSp = minOf(r.height * 0.24f, r.width * 0.082f).coerceIn(5.5f, 9.5f).sp

    val topLine = "${lcd.trackText} ${lcd.statusText}"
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
    listState: androidx.compose.foundation.lazy.LazyListState,
    albums: List<HopAlbum>,
    art: HopArt,
    machine: HopCdMachine,
    vertical: Boolean = false,
    enginePlaying: Boolean = false,
    enginePaused: Boolean = false,
    onInspectingChanged: (Boolean) -> Unit = {},
    onLoadAlbumToCd: (HopAlbum) -> Unit,
    onQuickLoadCd: (HopAlbum) -> Unit = onLoadAlbumToCd,
    onQuickUnloadCd: () -> Unit = {},
    onExpandCd: ((HopAlbum) -> Unit)? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    var inspectedKey by remember { mutableStateOf<String?>(null) }
    var showDataSide by remember { mutableStateOf(false) }
    var caseOpen by remember { mutableStateOf(false) }
    var phaseDeg by remember { mutableIntStateOf(18) }
    val inspected = remember(albums, inspectedKey) { albums.firstOrNull { it.key == inspectedKey } }
    LaunchedEffect(inspected != null) { onInspectingChanged(inspected != null) }
    if (inspected != null) {
        val artVer = repo.albumVersion(inspected.key)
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
                val sfx = if (caseOpen) HopSound.CD_LID_UNLATCH else HopSound.CD_LID_CLOSE
                if ((caseOpen && machine.caseState == HopCdCaseState.CLOSED) ||
                    (!caseOpen && machine.caseState != HopCdCaseState.CLOSED)
                ) {
                    machine.toggleJewelCase()
                }
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                if (sfx == HopSound.CD_LID_UNLATCH && machine.caseState == HopCdCaseState.CLOSING) {
                    machine.toggleJewelCase()
                }
            },
            onToggleSide = {
                showDataSide = !showDataSide
                phaseDeg = (phaseDeg + 35) % 360
                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
            },
            onLoadDisc = {
                if (!machine.holdLocked) {
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    onLoadAlbumToCd(inspected)
                    inspectedKey = null
                    caseOpen = false
                    showDataSide = false
                }
            },
            onBack = {
                inspectedKey = null
                caseOpen = false
                showDataSide = false
            },
        )
        return
    }

    val statusFor: (HopAlbum) -> HopMediaCardStatus = { album ->
        val seated = machine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER && machine.seatedAlbumKey == album.key
        when {
            !seated -> HopMediaCardStatus.CASED
            enginePlaying -> HopMediaCardStatus.PLAYING
            enginePaused -> HopMediaCardStatus.PAUSED
            else -> HopMediaCardStatus.LOADED
        }
    }
    if (vertical) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 44.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(albums, key = { _, a -> a.key }) { _, album ->
                val st = statusFor(album)
                HopCdJewelShelfCard(
                    album = album,
                    art = art,
                    active = st != HopMediaCardStatus.CASED,
                    status = st,
                    fullWidth = true,
                    onQuickLoad = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickLoadCd(album)
                    },
                    onQuickUnload = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickUnloadCd()
                    },
                    onExpand = onExpandCd?.let { fn -> { fn(album) } },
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
    } else {
        LazyRow(
            Modifier.fillMaxSize(),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(albums, key = { _, a -> a.key }) { _, album ->
                val st = statusFor(album)
                HopCdJewelShelfCard(
                    album = album,
                    art = art,
                    active = st != HopMediaCardStatus.CASED,
                    status = st,
                    fullWidth = false,
                    onQuickLoad = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickLoadCd(album)
                    },
                    onQuickUnload = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickUnloadCd()
                    },
                    onExpand = onExpandCd?.let { fn -> { fn(album) } },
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
}

@Composable
private fun HopCdJewelShelfCard(
    album: HopAlbum,
    art: HopArt,
    active: Boolean,
    status: HopMediaCardStatus,
    fullWidth: Boolean = false,
    onQuickLoad: () -> Unit,
    onQuickUnload: () -> Unit,
    onExpand: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer = repo.albumVersion(album.key)
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = false)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val cover = resolved.cdFrontDetail ?: resolved.frontThumb ?: resolved.frontDetail ?: art.sprite("sleeve-goldenage-1.webp")
    val jewelClosed = art.sprite("cd-player/cd-jewel-closed.webp")

    Column(
        (if (fullWidth) Modifier.fillMaxWidth() else Modifier.width(210.dp).fillMaxHeight())
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xFF2D241C) else CdPanelBg)
            .border(if (active) 2.dp else 1.dp, if (active) CdGold else CdBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Click strictly on the jewel-case art or title to inspect/open case — NEVER intercepting HopCoverActionFooter! (`INV-HOP-UI-001`)
        Box(
            (if (fullWidth) Modifier.fillMaxWidth().aspectRatio(238f / 204f)
            else Modifier.weight(1f).fillMaxWidth().aspectRatio(238f / 204f))
                .hopRemoteFocus().clickable(onClick = onClick),
        ) {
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
        HopCoverActionFooter(status = status, onLoad = onQuickLoad, onUnload = onQuickUnload, onExpand = onExpand)
        Column(Modifier.fillMaxWidth().hopRemoteFocus().clickable(onClick = onClick),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                album.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CdGold, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(
                    (resolved.provenance?.let { HopCrate.formatBadgeText(it,
                        album) } ?: "Virtual CD") + " · ${album.tracks.size} tracks",
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CdChampagne.copy(alpha = 0.8f), fontSize = 10.sp),
                )
                HopSourceBadge(album.badgeInfo(), compact = true)
            }
        }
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
    val cover = resolved.cdFrontDetail ?: resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-1.webp")
    val discFaceArt = resolved.cdDiscArt ?: cover
    val jewelOpen = art.sprite("cd-player/cd-jewel-open.webp")
    val jewelClosed = art.sprite("cd-player/cd-jewel-closed.webp")
    val flipDeg by animateFloatAsState(
        targetValue = if (showDataSide) 180f else 0f,
        animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
        label = "cdJewelDiscFlip3D",
    )
    val showingBack = flipDeg > 90f
    val discSprite = art.sprite(if (showingBack) "cd-player/cd-disc-rainbow.webp" else "cd-player/cd-disc-label.webp")

    HopMediaSplit(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.radialGradient(listOf(Color(0xFF28221D), Color(0xFF120F0D))))
            .border(1.dp, CdBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        art = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    if (!caseOpen && jewelClosed != null) {
                        val ratio = jewelClosed.width.toFloat() / jewelClosed.height.toFloat()
                        val ch = minOf(h * 0.88f, w * 0.96f / ratio)
                        val cw = ch * ratio
                        val lx = (w - cw) * 0.5f
                        val ty = (h - ch) * 0.5f
                        drawImage(jewelClosed, IntOffset.Zero, IntSize(jewelClosed.width, jewelClosed.height),
                            IntOffset(lx.roundToInt(), ty.roundToInt()), IntSize(cw.roundToInt(), ch.roundToInt()))
                        if (cover != null) {
                            val insetL = (lx + cw * 0.135f).roundToInt()
                            val insetT = (ty + ch * 0.032f).roundToInt()
                            val insetW = (cw * 0.832f).roundToInt()
                            val insetH = (ch * 0.936f).roundToInt()
                            drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height),
                                IntOffset(insetL, insetT), IntSize(insetW, insetH))
                        }
                    } else if (jewelOpen != null) {
                        val ch = h * 0.88f
                        val cw = minOf(w * 0.96f, ch * (jewelOpen.width.toFloat() / jewelOpen.height.toFloat()))
                        val actualH = cw / (jewelOpen.width.toFloat() / jewelOpen.height.toFloat())
                        val lx = (w - cw) * 0.5f
                        val ty = (h - actualH) * 0.5f
                        drawImage(jewelOpen, IntOffset.Zero, IntSize(jewelOpen.width, jewelOpen.height),
                            IntOffset(lx.roundToInt(), ty.roundToInt()), IntSize(cw.roundToInt(), actualH.roundToInt()))
                        // Booklet cover art visible inside left hinged clear acrylic lid
                        if (cover != null) {
                            val bL = (lx + cw * 0.032f).roundToInt()
                            val bT = (ty + actualH * 0.08f).roundToInt()
                            val bW = (cw * 0.415f).roundToInt()
                            val bH = (actualH * 0.84f).roundToInt()
                            drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height),
                                IntOffset(bL, bT), IntSize(bW, bH), alpha = 0.84f)
                        }
                        // Flip the disc between the label and data sides on the tray.
                        val discCx = lx + cw * 0.742f
                        val discCy = ty + actualH * 0.505f
                        val discR = actualH * 0.41f
                        val flipLift = kotlin.math.sin(Math.toRadians(flipDeg.toDouble())).toFloat().coerceIn(0f, 1f)
                        val equivYaw = if (showingBack) flipDeg - 180f else flipDeg
                        if (flipLift > 0.02f) {
                            drawOval(
                                Color.Black.copy(alpha = 0.42f * flipLift),
                                Offset(discCx - discR * (0.95f - flipLift * 0.35f),
                                    discCy - discR * 0.90f + flipLift * 14f),
                                Size(discR * 2f * (0.95f - flipLift * 0.35f), discR * 1.85f),
                            )
                        }
                        val edgeSlices = if (flipLift > 0.04f) 8 else 0
                        for (s in edgeSlices downTo 1) {
                            val xOff = (s - edgeSlices * 0.5f) * 2.2f * flipLift
                            drawIntoCanvas { c ->
                                c.nativeCanvas.withSave {
                                    CdCamera.save()
                                    CdCamera.setLocation(0f, 0f, -38f)
                                    CdCamera.rotateY(equivYaw)
                                    CdCamera.getMatrix(CdMatrix)
                                    CdCamera.restore()
                                    CdMatrix.postScale(1f + flipLift * 0.08f, 1f + flipLift * 0.08f)
                                    CdMatrix.postTranslate(discCx + xOff, discCy - flipLift * 14f)
                                    concat(CdMatrix)
                                    val edgeCol = if (s % 2 == 0) Color(0xFFE6F4FF) else Color(0xFF8AA8C0)
                                    drawCircle(edgeCol.copy(alpha = 0.92f), discR,
                                        Offset.Zero, style = Stroke(width = 4.5f))
                                }
                            }
                        }
                        drawIntoCanvas { c ->
                            c.nativeCanvas.withSave {
                                CdCamera.save()
                                CdCamera.setLocation(0f, 0f, -38f)
                                CdCamera.rotateY(equivYaw)
                                CdCamera.getMatrix(CdMatrix)
                                CdCamera.restore()
                                CdMatrix.postScale(1f + flipLift * 0.08f, 1f + flipLift * 0.08f)
                                CdMatrix.postTranslate(discCx, discCy - flipLift * 14f)
                                concat(CdMatrix)
                                if (discSprite != null) {
                                    val ri = discR.roundToInt()
                                    drawImage(discSprite, IntOffset.Zero, IntSize(discSprite.width,
                                        discSprite.height), IntOffset(-ri, -ri), IntSize(ri * 2, ri * 2))
                                }
                                if (showingBack) {
                                    with(HopVinylShader) {
                                        drawCdDiffractionOverlay(Offset.Zero, discR * 0.98f,
                                            phaseDeg + flipDeg, intensity = 0.65f)
                                    }
                                } else if (discFaceArt != null) {
                                    val clip = Path().apply {
                                        addOval(Rect(-discR * 0.95f, -discR * 0.95f, discR * 0.95f, discR * 0.95f))
                                        addOval(Rect(-discR * 0.28f, -discR * 0.28f, discR * 0.28f, discR * 0.28f))
                                        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                                    }
                                    clipPath(clip) {
                                        val ri = (discR * 0.95f).roundToInt()
                                        drawImage(discFaceArt, IntOffset.Zero, IntSize(discFaceArt.width,
                                            discFaceArt.height), IntOffset(-ri, -ri),
                                            IntSize(ri * 2, ri * 2), alpha = 0.94f)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(CdPanelBg)
                .border(1.dp, CdBorder, RoundedCornerShape(10.dp))
                .verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                album.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CdGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            BasicText(
                listOf(album.artist, (resolved.provenance?.let { HopCrate.formatBadgeText(it,
                    album) } ?: "Virtual CD"), "${album.tracks.size} tracks")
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
