/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.graphics.Camera
import android.graphics.Matrix
import android.media.AudioManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.mutableFloatStateOf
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
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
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
private val TapeSrcQuad = FloatArray(8)
private val TapeDstQuad = FloatArray(8)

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
private fun triggerTapeFlipAndSfx(
    machine: HopTapeMachine,
    table: HopTurntable,
    st: VinylState,
    view: android.view.View,
    context: Context,
) {
    val livePlayingNow = table.isActivelyPlaying(st)
    if (machine.startCassetteFlipAnimation(livePlayingNow)) table.stop()
    for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
}

@Composable
internal fun HopTapePlayerStage(
    art: HopArt,
    table: HopTurntable,
    activeAlbum: HopAlbum?,
    getVinylState: () -> VinylState,
    machine: HopTapeMachine,
    onFlipSide: () -> Unit,
    onCommitWindSeek: (sideProgress: Float) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val measurer = rememberTextMeasurer(cacheSize = 24)
    var frameTick by remember { mutableLongStateOf(0L) }
    var uiRev by remember { mutableIntStateOf(0) }
    var stageSize by remember { mutableStateOf(Size.Zero) }
    val currentGetVinylState by androidx.compose.runtime.rememberUpdatedState(getVinylState)
    val currentOnFlipSide by androidx.compose.runtime.rememberUpdatedState(onFlipSide)
    val currentOnCommitWindSeek by androidx.compose.runtime.rememberUpdatedState(onCommitWindSeek)
    val audioMgr = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    var volumeNorm by remember(audioMgr) { mutableFloatStateOf(readMusicVolumeNorm(audioMgr)) }
    var wheelPhase by remember { mutableFloatStateOf(volumeNorm * 14f) }
    var wheelDragging by remember { mutableStateOf(false) }
    var volumeHudUntilMs by remember { mutableLongStateOf(0L) }

    val nonCanonicalVinyl = table.reverse || abs(table.pitchPercent) > 0.05f || abs(table.nominalRate - 1.0) > 0.01

    LaunchedEffect(table.record?.track?.uri, table.record?.isSideB, activeAlbum?.key) {
        val rec = table.record
        if (rec != null) {
            machine.bindSeatedAlbum(activeAlbum?.key ?: rec.track.album.ifBlank { rec.track.title }, sideB = rec.isSideB)
            uiRev++
        }
    }

    LaunchedEffect(volumeHudUntilMs) {
        val remaining = volumeHudUntilMs - android.os.SystemClock.uptimeMillis()
        if (remaining > 0L) {
            delay(remaining + 20L)
            uiRev++
        }
    }

    // Monotonic conservation-of-tape stepper synchronized to authoritative engine playback (`HOP-TAPE-MECH-006`).
    LaunchedEffect(machine, table) {
        runTapeStepperLoop(machine, table, { currentGetVinylState() }, { currentOnFlipSide() }) { now -> frameTick = now }
    }

    val applyVolumeNorm: (Float) -> Unit = { targetNorm ->
        val clamped = targetNorm.coerceIn(0f, 1f)
        val stepped = setMusicVolumeNorm(audioMgr, clamped)
        volumeNorm = clamped
        volumeHudUntilMs = android.os.SystemClock.uptimeMillis() + 1800L
        if (stepped) HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
        uiRev++
        frameTick++
    }

    val handleButton: (HopTapeButton) -> Unit = { btn ->
        val stNow = currentGetVinylState()
        val livePlaying = table.isActivelyPlaying(stNow)
        dispatchTapeButton(btn, machine, table, livePlaying, view, context) { currentOnCommitWindSeek(it) }
        uiRev++
        frameTick++
    }
    val currentHandleButton by androidx.compose.runtime.rememberUpdatedState(handleButton)

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(TapeDeskTop, TapeDeskEdge)))
            .onSizeChanged { stageSize = Size(it.width.toFloat(), it.height.toFloat()) },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .tapeVolumeWheelDrag(
                    machine = machine,
                    audioMgr = audioMgr,
                    onDraggingChanged = { wheelDragging = it },
                    onSpinDelta = { deltaPhase, nextNorm ->
                        wheelPhase += deltaPhase
                        applyVolumeNorm(nextNorm)
                    },
                )
                .pointerInput(machine, table, audioMgr) {
                    detectTapGestures(
                        onTap = { pos ->
                            val body = HopTapeAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.doorAngleDeg)
                            val hit = HopTapeAnchors.hitButton(body, pos)
                            val wheelHit = body.rect(0.785f, 0.765f, 0.975f, 0.985f)
                            when {
                                hit != null -> currentHandleButton(hit)
                                wheelHit.contains(pos) -> {
                                    val dir = if (pos.x >= wheelHit.center.x) 1 else -1
                                    val next = stepMusicVolumeBy(audioMgr, dir)
                                    wheelPhase += dir * 0.95f
                                    volumeNorm = next
                                    volumeHudUntilMs = android.os.SystemClock.uptimeMillis() + 1800L
                                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                                    uiRev++
                                    frameTick++
                                }
                                body.rect(0.810f, 0.640f, 0.960f, 0.765f).contains(pos) -> {
                                    machine.resetCounter()
                                    for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
                                    HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH)
                                    uiRev++
                                    frameTick++
                                }
                            }
                        },
                        onDoubleTap = { pos ->
                            val body = HopTapeAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.doorAngleDeg)
                            if (machine.doorState == HopTapeDoorState.OPEN) {
                                val onRaisedDoor = body.rect(0.06f, -0.78f, 0.94f, 0.05f).contains(pos)
                                val onExposedCassette = body.rect(0.08f, 0.06f, 0.92f, 0.58f).contains(pos)
                                when {
                                    onRaisedDoor -> currentHandleButton(HopTapeButton.EJECT)
                                    onExposedCassette -> {
                                        // INV-HOP-TAPE-010: Start exactly ONE choreographed 3D flip; `runTapeStepperLoop`
                                        // syncs the track side once on `consumeFlipCompleted()` so flipping NEVER loops.
                                        triggerTapeFlipAndSfx(machine, table, currentGetVinylState(), view, context)
                                        uiRev++
                                        frameTick++
                                    }
                                }
                            } else if (body.rect(0.06f, 0.02f, 0.94f, 0.62f).contains(pos)) {
                                currentHandleButton(HopTapeButton.EJECT)
                            }
                        },
                    )
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            @Suppress("UNUSED_EXPRESSION")
            uiRev
            @Suppress("UNUSED_EXPRESSION") // Subscribe Canvas draw phase to Tape machine transitions.
            machine.stateRevision
            val body = HopTapeAnchors.bodyRect(size, machine.doorAngleDeg)
            val rec = table.record
            val st = currentGetVinylState()
            val livePlayingNow = table.isActivelyPlaying(st)
            val labelTitle = if (rec == null) "GoldenAge Mixtape" else activeAlbum?.title ?: rec.track.album.ifBlank { rec.track.title }
            drawTapePlayerHardware(
                art = art,
                body = body,
                machine = machine,
                enginePlaying = livePlayingNow,
                labelTitle = labelTitle,
                measurer = measurer,
                volumeNorm = volumeNorm,
                wheelPhase = wheelPhase,
                wheelActive = wheelDragging,
            )
        }

        HopTapeAccessibleLayer(
            stageSize = stageSize,
            uiRev = uiRev,
            machine = machine,
            table = table,
            getVinylState = { currentGetVinylState() },
            onButton = { currentHandleButton(it) },
            onFlipCassette = { triggerTapeFlipAndSfx(machine, table, currentGetVinylState(), view, context); uiRev++; frameTick++ },
            onResetCounter = { machine.resetCounter(); for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx); HapticFeedbackEngine.emit(view, context, HapticCue.HOP_SWITCH); uiRev++; frameTick++ },
        )

        @Suppress("UNUSED_EXPRESSION")
        frameTick
        @Suppress("UNUSED_EXPRESSION")
        uiRev
        val showVolHud = wheelDragging || android.os.SystemClock.uptimeMillis() < volumeHudUntilMs
        HopTapeStatusOverlay(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp, start = 12.dp, end = 12.dp),
            side = machine.activeSide,
            stateTag = machine.statusLabel(),
            shellLabel = machine.shellStyle.label,
            nonCanonicalVinyl = nonCanonicalVinyl,
            volumePercent = if (showVolHud) (volumeNorm * 100f).roundToInt() else null,
            onFlipSide = { triggerTapeFlipAndSfx(machine, table, currentGetVinylState(), view, context); uiRev++; frameTick++ },
            onCycleShell = {
                machine.cycleShellStyle()
                uiRev++
                frameTick++
            },
            onReturnToNormalSpeed = {
                table.chooseReverse(false)
                table.resetPitch()
                table.choosePlatterRpm(if (table.format == HopFormat.SINGLE) Rpm.RPM_45 else Rpm.RPM_33)
                uiRev++
            },
        )
    }
}

private fun Modifier.tapeVolumeWheelDrag(
    machine: HopTapeMachine,
    audioMgr: AudioManager?,
    onDraggingChanged: (Boolean) -> Unit,
    onSpinDelta: (deltaPhase: Float, nextNorm: Float) -> Unit,
): Modifier = pointerInput(machine, audioMgr) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val body = HopTapeAnchors.bodyRect(Size(size.width.toFloat(), size.height.toFloat()), machine.doorAngleDeg)
        val wheelHit = body.rect(0.785f, 0.765f, 0.975f, 0.985f)
        if (!wheelHit.contains(down.position)) return@awaitEachGesture
        var lastX = down.position.x
        var accumDrag = 0f
        var dragged = false
        var workingVol = readMusicVolumeNorm(audioMgr)
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.changes.size > 1) {
                onDraggingChanged(false)
                break
            }
            val ch = ev.changes.firstOrNull() ?: break
            if (!ch.pressed) {
                onDraggingChanged(false)
                break
            }
            val dx = ch.position.x - lastX
            lastX = ch.position.x
            accumDrag += abs(dx)
            if (accumDrag > 8f) {
                dragged = true
                onDraggingChanged(true)
            }
            if (dragged && abs(dx) > 0.25f) {
                ch.consume()
                val span = (body.width * 0.14f).coerceAtLeast(36f)
                workingVol = (workingVol + dx / (span * 1.65f)).coerceIn(0f, 1f)
                onSpinDelta((dx / span) * 4.5f, workingVol)
            }
        }
    }
}

internal fun stepTapeTransport(
    machine: HopTapeMachine,
    table: HopTurntable,
    dt: Float,
    playing: Boolean,
    st: VinylState,
    onFlipSide: () -> Unit,
): Boolean {
    val rec = table.record
    val posSec = if (table.sampleRate > 0) table.playbackFrame(st) / table.sampleRate else 0.0
    val durSec = if (table.sampleRate > 0 && table.totalFrames > 0) table.totalFrames.toDouble() / table.sampleRate else 180.0
    val sideDurs = rec?.sideDurations?.takeIf { it.isNotEmpty() }
        ?: List((rec?.sideTrackCount ?: 1).coerceAtLeast(1)) { durSec }
    val sideProg = HopTapePhysics.trackTimeToSideProgress(sideDurs, rec?.sideTrackIndex ?: 0, posSec)
    val sideTotal = sideDurs.sum().coerceAtLeast(60.0)
    val moving = machine.step(dt, playing, sideProg, sideTotal)
    if (machine.consumeFlipCompleted()) onFlipSide()
    if (machine.consumeAutoPlayReady() && machine.pressTransport(HopTapeButton.PLAY)) {
        table.startCleanDigitalPlayback()
    }
    for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
    return moving
}

private suspend fun runTapeStepperLoop(
    machine: HopTapeMachine,
    table: HopTurntable,
    getVinylState: () -> VinylState,
    onFlipSide: () -> Unit,
    onFrameTick: (Long) -> Unit,
) {
    var lastNs = 0L
    while (true) {
        var moving = false
        withFrameNanos { now ->
            val dt = if (lastNs == 0L) (1f / 60f) else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
            lastNs = now
            val st = getVinylState()
            val playing = table.isActivelyPlaying(st)
            val previousTransport = machine.transport
            val previousRev = machine.stateRevision
            moving = stepTapeTransport(machine, table, dt, playing, st, onFlipSide)
            if (moving || playing || previousTransport != machine.transport || previousRev != machine.stateRevision) {
                onFrameTick(now)
            }
        }
        if (!moving) {
            lastNs = 0L
            delay(32L)
        }
    }
}

private fun dispatchTapeButton(
    btn: HopTapeButton,
    machine: HopTapeMachine,
    table: HopTurntable,
    enginePlaying: Boolean,
    view: android.view.View,
    context: Context,
    onCommitWindSeek: (sideProgress: Float) -> Unit,
) {
    when (btn) {
        HopTapeButton.EJECT -> {
            if (machine.requestEjectOrToggleDoor(enginePlaying || table.motor || table.armMode == ArmMode.CUED)) {
                table.stop()
            }
            HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
        }
        HopTapeButton.PLAY -> {
            val shouldCommitWind = machine.transport == HopTapeTransport.FAST_FORWARD ||
                machine.transport == HopTapeTransport.REWIND || machine.hasPendingWindSeek
            if (machine.pressTransport(HopTapeButton.PLAY)) {
                if (shouldCommitWind) {
                    machine.clearPendingWindSeek()
                    onCommitWindSeek(HopTapePhysics.canonicalXToSideProgress(machine.canonicalX, machine.activeSide))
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
            if (machine.pressTransport(HopTapeButton.STOP)) {
                table.stop()
                HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
            }
        }
        HopTapeButton.FAST_FORWARD, HopTapeButton.REWIND -> {
            if (machine.pressTransport(btn)) {
                if (enginePlaying) table.stop()
                HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
            }
        }
    }
    for (sfx in machine.drainSfx()) HopSounds.play(table.engine, sfx)
}

private fun readMusicVolumeNorm(audioMgr: AudioManager?): Float {
    audioMgr ?: return 0.5f
    val max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return (audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max).coerceIn(0f, 1f)
}

private fun setMusicVolumeNorm(audioMgr: AudioManager?, norm: Float): Boolean {
    audioMgr ?: return false
    val max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val target = (norm.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
    val current = audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC)
    if (target == current) return false
    audioMgr.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    return true
}

private fun stepMusicVolumeBy(audioMgr: AudioManager?, deltaSteps: Int): Float {
    audioMgr ?: return 0.5f
    val max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val current = audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC)
    val target = (current + deltaSteps).coerceIn(0, max)
    if (target != current) audioMgr.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    return target.toFloat() / max
}

// The machine mutates in place. Pass values to Compose so it cannot skip a changed caption.
internal fun HopTapeMachine.statusLabel(): String = when {
    isLoadingCassette -> "LOADING"
    isFlipping -> "FLIPPING"
    doorState == HopTapeDoorState.OPEN -> "DOOR OPEN"
    transport == HopTapeTransport.PLAYING -> "PLAY"
    transport == HopTapeTransport.PAUSED -> "PAUSE"
    transport == HopTapeTransport.FAST_FORWARD -> "FF »"
    transport == HopTapeTransport.REWIND -> "« REW"
    transport == HopTapeTransport.END_OF_SIDE -> "END"
    else -> "STOP"
}

@Composable
private fun HopTapeStatusOverlay(
    modifier: Modifier,
    side: HopTapeSide,
    stateTag: String,
    shellLabel: String,
    nonCanonicalVinyl: Boolean,
    volumePercent: Int? = null,
    onFlipSide: () -> Unit,
    onCycleShell: () -> Unit,
    onReturnToNormalSpeed: () -> Unit,
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val sideTag = if (side == HopTapeSide.SIDE_A) "SIDE A" else "SIDE B"
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC14100C))
                .border(1.dp, TapeBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText("$sideTag · $stateTag", style = TextStyle(color = TapeCream, fontSize = 10.5.sp))
        }
        if (volumePercent != null) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xE0261D12))
                    .border(1.dp, TapeGold, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                BasicText("VOL $volumePercent%", style = TextStyle(color = TapeGold, fontSize = 10.5.sp, fontWeight = FontWeight.Bold))
            }
        }
        CratePill("↻ Flip $sideTag", active = side == HopTapeSide.SIDE_B, onClick = onFlipSide)
        CratePill(shellLabel, active = false, onClick = onCycleShell)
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
    volumeNorm: Float = 0.5f,
    wheelPhase: Float = 0f,
    wheelActive: Boolean = false,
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

    val flippingInAir = machine.isFlipping && machine.flipProgress in 0.18f..0.82f
    val loadingInAir = machine.isLoadingCassette && machine.loadProgress in 0.20f..0.78f
    val loadingBeforeEntry = machine.isLoadingCassette && machine.loadProgress < 0.20f

    // 3. Seated physical cassette projected FLAT onto the 3D perspective well floor via exact 4-point homography
    //    (`HOP-TAPE-GEO-002`): both cassette hubs land dead-center on the chassis spindles and every circle foreshortens naturally!
    if (machine.tapeOwner == HopTapeOwner.SEATED && !flippingInAir && !loadingInAir && !loadingBeforeEntry) {
        val localW = 294f
        val localH = 180f
        // Exact 4-point perspective trapezoid of the recessed cassette well floor (calibrated against `tape-body-empty.webp`)
        TapeSrcQuad[0] = 0f; TapeSrcQuad[1] = 0f
        TapeSrcQuad[2] = localW; TapeSrcQuad[3] = 0f
        TapeSrcQuad[4] = localW; TapeSrcQuad[5] = localH
        TapeSrcQuad[6] = 0f; TapeSrcQuad[7] = localH

        TapeDstQuad[0] = body.left + body.width * 0.118f; TapeDstQuad[1] = body.top + body.height * 0.082f
        TapeDstQuad[2] = body.left + body.width * 0.892f; TapeDstQuad[3] = body.top + body.height * 0.082f
        TapeDstQuad[4] = body.left + body.width * 0.928f; TapeDstQuad[5] = body.top + body.height * 0.522f
        TapeDstQuad[6] = body.left + body.width * 0.082f; TapeDstQuad[7] = body.top + body.height * 0.522f

        TapeMatrix.reset()
        TapeMatrix.setPolyToPoly(TapeSrcQuad, 0, TapeDstQuad, 0, 4)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                concat(TapeMatrix)
                drawSeatedCassetteLocalFlat(art, localW, localH, machine, labelTitle, measurer)
            }
        }
    }

    // 4. Crystal-clear optical glass cassette door pivoting around rear hinge with etched 100-50-0 tape gauge & studio sheen!
    if (!showingInnerDoor) {
        drawTapeDoorClosedOuter(art, body, machine.doorAngleDeg, measurer)
    }

    // 5. Glowing amber transport LED + 3-digit mechanical rolling counter + depressed latch feedback (on chassis, behind air-lifted tape!)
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
    drawVolumeThumbwheelOverlay(body, volumeNorm, wheelPhase, wheelActive)
    drawLatchedKeyHighlight(body, machine)

    // 6. Floating 3D extruded solid cassette during flip OR tactile load ritual — rendered ON TOP of the entire chassis!
    if (machine.tapeOwner == HopTapeOwner.SEATED) {
        if (flippingInAir) {
            val u = ((machine.flipProgress - 0.18f) / 0.64f).coerceIn(0f, 1f)
            with(HopTapeCassette3D) {
                drawFlippingCassette3D(art, body, machine, u, labelTitle, measurer)
            }
        } else if (loadingInAir) {
            val u = ((machine.loadProgress - 0.20f) / 0.58f).coerceIn(0f, 1f)
            with(HopTapeCassette3D) {
                drawLoadingCassette3D(art, body, machine, u, labelTitle, measurer)
            }
        }
    }
}

/** Draws the complete cassette in true undistorted circular 294x180 local coordinates (projected by 3D homography). */
internal fun DrawScope.drawSeatedCassetteLocalFlat(
    art: HopArt,
    w: Float,
    h: Float,
    machine: HopTapeMachine,
    labelTitle: String,
    measurer: TextMeasurer,
) {
    val spools = HopTapePhysics.computeSpools(machine.canonicalX, machine.activeSide, 0f)
    val leftHubCenter = Offset(w * 0.285f, h * 0.485f)
    val rightHubCenter = Offset(w * 0.715f, h * 0.485f)
    // True circular local geometry (`squashY = 1f`): the 4-point perspective homography handles foreshortening naturally!
    val pxPerMm = (w * 0.088f) / HopTapePhysics.HUB_RADIUS_MM
    val hubRadiusPx = HopTapePhysics.HUB_RADIUS_MM * pxPerMm
    val leftPackR = spools.screenLeftMm * pxPerMm
    val rightPackR = spools.screenRightMm * pxPerMm

    clipRect(0f, 0f, w, h) {
        // Deep rich dark obsidian cavity behind the window so spinning reels, tape packs & chrome pins pop cleanly
        drawRoundRect(
            Color(0xFF0A0908),
            topLeft = Offset(w * 0.05f, h * 0.12f),
            size = Size(w * 0.90f, h * 0.76f),
            cornerRadius = CornerRadius(6f, 6f),
        )

        // True circular brown magnetic oxide tape packs (exact area conservation: left shrinks as right grows!)
        drawMagneticTapePack(leftHubCenter, leftPackR, hubRadiusPx, 1f)
        drawMagneticTapePack(rightHubCenter, rightPackR, hubRadiusPx, 1f)

        // Continuous magnetic oxide tape ribbon running taut between both reels
        drawLine(
            TapeOxideMid,
            Offset(leftHubCenter.x, leftHubCenter.y + leftPackR * 0.85f),
            Offset(rightHubCenter.x, rightHubCenter.y + rightPackR * 0.85f),
            strokeWidth = 2.8f,
        )

        // Rotating brushed champagne-gold mini reel-to-reel flanges (Reel Gold) + toothed hubs + glinting chrome spindles!
        val hubBmp = art.sprite("tape-player/cassette-hub.webp")
        val showGoldFlanges = machine.shellStyle == HopTapeShellStyle.REEL_GOLD
        val flangeR = w * 0.185f
        if (showGoldFlanges) {
            drawStudioGoldReelFlange(leftHubCenter, flangeR, hubRadiusPx, 1f, machine.leftHubAngleDeg)
            drawStudioGoldReelFlange(rightHubCenter, flangeR, hubRadiusPx, 1f, machine.rightHubAngleDeg)
        }
        drawSpinningCassetteHub(hubBmp, leftHubCenter, hubRadiusPx, 1f, machine.leftHubAngleDeg)
        drawSpinningCassetteHub(hubBmp, rightHubCenter, hubRadiusPx, 1f, machine.rightHubAngleDeg)
        drawChromeDriveSpindlePin(leftHubCenter, hubRadiusPx * 0.52f, 1f, machine.leftHubAngleDeg)
        drawChromeDriveSpindlePin(rightHubCenter, hubRadiusPx * 0.52f, 1f, machine.rightHubAngleDeg)

        // Window-masked cassette shell cleanly OVER packs & hubs (ZERO double-baked reels — `HOP-TAPE-GFX-001`!)
        art.sprite(machine.shellStyle.spriteName)?.let { shell ->
            drawImage(
                shell,
                IntOffset.Zero,
                IntSize(shell.width, shell.height),
                IntOffset.Zero,
                IntSize(w.roundToInt(), h.roundToInt()),
            )
        }

        // Crisp album title + Side A/B indicator printed on the cassette's upper cream label strip (local-px DPI-independent!)
        val sideChar = if (machine.activeSide == HopTapeSide.SIDE_A) "A" else "B"
        val labelFontSp = (h * 0.068f).toSp()
        val layout = measurer.measure(
            "SIDE $sideChar  ·  $labelTitle",
            style = TextStyle(color = Color(0xFF282018), fontSize = labelFontSp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Serif),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = (w * 0.68f).toInt().coerceAtLeast(32)),
        )
        drawText(
            layout,
            topLeft = Offset(
                (w - layout.size.width) * 0.5f,
                h * 0.175f + (h * 0.125f - layout.size.height) * 0.5f,
            ),
        )
    }
}

/** Brushed champagne-gold studio mini reel-to-reel flange with 3 curved 120° cutouts revealing the conserved tape pack below. */
private fun DrawScope.drawStudioGoldReelFlange(
    center: Offset,
    outerR: Float,
    hubR: Float,
    squashY: Float,
    angleDeg: Float,
) {
    withTransform({
        translate(center.x, center.y)
        scale(1f, squashY, Offset.Zero)
        rotate(angleDeg % 360f, Offset.Zero)
    }) {
        // Outer metallic rim ring + 3 radial brushed-gold spokes at 120° intervals leaving 3 wide windows showing tape underneath
        val midR = (outerR + hubR) * 0.5f
        val ringWidth = (outerR - hubR) * 0.24f
        drawCircle(
            Brush.linearGradient(
                listOf(Color(0xFFE7CE8F), Color(0xFFB59254), Color(0xFFF3DEAA), Color(0xFF8C6E3B)),
                start = Offset(-outerR, -outerR),
                end = Offset(outerR, outerR),
            ),
            radius = outerR - ringWidth * 0.5f,
            center = Offset.Zero,
            style = Stroke(width = ringWidth),
        )
        drawCircle(
            Color(0xFFD6B572),
            radius = hubR * 1.18f,
            center = Offset.Zero,
            style = Stroke(width = ringWidth * 0.72f),
        )
        for (spoke in 0 until 3) {
            val startDeg = spoke * 120f - 22f
            drawArc(
                Brush.linearGradient(
                    listOf(Color(0xFFEBD294), Color(0xFFA98648), Color(0xFFF1DBA3)),
                    start = Offset(-outerR, -outerR),
                    end = Offset(outerR, outerR),
                ),
                startAngle = startDeg,
                sweepAngle = 44f,
                useCenter = false,
                topLeft = Offset(-midR, -midR),
                size = Size(midR * 2f, midR * 2f),
                style = Stroke(width = (outerR - hubR) * 0.68f),
            )
        }
        drawCircle(Color(0xFF3E2F1A).copy(alpha = 0.55f), outerR, Offset.Zero, style = Stroke(width = 1.6f))
    }
}

/** Glossy black collar + glinting metallic chrome drive spindle protruding right inside each spinning cassette hub. */
private fun DrawScope.drawChromeDriveSpindlePin(
    center: Offset,
    pinR: Float,
    squashY: Float,
    angleDeg: Float,
) {
    withTransform({
        translate(center.x, center.y)
        scale(1f, squashY, Offset.Zero)
    }) {
        drawCircle(Color(0xFF141312), pinR * 1.25f, Offset.Zero)
        // Rotating 6-tooth dark splined drive collar
        withTransform({ rotate(angleDeg % 360f, Offset.Zero) }) {
            for (tooth in 0 until 6) {
                val a = Math.toRadians(tooth * 60.0)
                val x0 = (kotlin.math.cos(a) * pinR * 0.55f).toFloat()
                val y0 = (kotlin.math.sin(a) * pinR * 0.55f).toFloat()
                val x1 = (kotlin.math.cos(a) * pinR * 1.18f).toFloat()
                val y1 = (kotlin.math.sin(a) * pinR * 1.18f).toFloat()
                drawLine(Color(0xFFE0D9C8).copy(alpha = 0.85f), Offset(x0, y0), Offset(x1, y1), strokeWidth = 2.6f)
            }
        }
        // Stationary chrome center shaft with pinpoint studio highlight (matches real Walkman spindle reflection!)
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFFF7F8FA), Color(0xFF8C929A), Color(0xFF232528)),
                center = Offset(-pinR * 0.18f, -pinR * 0.22f),
                radius = pinR * 0.65f,
            ),
            radius = pinR * 0.52f,
            center = Offset.Zero,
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

private fun DrawScope.drawTapeDoorClosedOuter(art: HopArt, body: HopCdBodyRect, doorAngleDeg: Float, measurer: TextMeasurer) {
    val door = art.sprite("tape-player/tape-door-outer.webp") ?: return
    // Exact 4-point 3D perspective trapezoid calibrated to `tape-player-closed.webp` so the closed lid lies
    // 100% flat & flush along the tapered chassis walls (never lifted at the back!) and pivots cleanly on open.
    val dw = 326f
    val dh = 156f
    val openFrac = (doorAngleDeg / 44f).coerceIn(0f, 1f)
    val backY = body.top - body.height * 0.035f
    val frontY = body.top + body.height * (0.585f - openFrac * 0.56f)
    val backInset = 0.068f
    val frontInset = 0.024f + openFrac * 0.030f

    TapeSrcQuad[0] = 0f; TapeSrcQuad[1] = 0f
    TapeSrcQuad[2] = dw; TapeSrcQuad[3] = 0f
    TapeSrcQuad[4] = dw; TapeSrcQuad[5] = dh
    TapeSrcQuad[6] = 0f; TapeSrcQuad[7] = dh

    TapeDstQuad[0] = body.left + body.width * backInset; TapeDstQuad[1] = backY
    TapeDstQuad[2] = body.left + body.width * (1f - backInset); TapeDstQuad[3] = backY
    TapeDstQuad[4] = body.left + body.width * (1f - frontInset); TapeDstQuad[5] = frontY
    TapeDstQuad[6] = body.left + body.width * frontInset; TapeDstQuad[7] = frontY

    TapeMatrix.reset()
    TapeMatrix.setPolyToPoly(TapeSrcQuad, 0, TapeDstQuad, 0, 4)

    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            concat(TapeMatrix)

            // Draw solid frame + crystal-clear tinted acrylic glass at full crisp alpha = 1f!
            drawImage(door, IntOffset.Zero, IntSize(door.width, door.height), IntOffset.Zero, IntSize(dw.roundToInt(), dh.roundToInt()))

            // Silk-screened white-champagne `100  | | |  50  | | |  0` tape progress scale + directional arrow etched on glass!
            val gx0 = dw * 0.21f
            val gx1 = dw * 0.79f
            val scaleY = dh * 0.728f
            val ink = Color(0xC8F2EDE0)
            val tickStyle = TextStyle(color = ink, fontSize = (dh * 0.068f).toSp(), fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
            drawLine(ink.copy(alpha = 0.68f), Offset(gx0, scaleY + dh * 0.044f), Offset(gx1 - 5f, scaleY + dh * 0.044f), strokeWidth = 0.9f)
            drawLine(ink.copy(alpha = 0.80f), Offset(gx1 - 7.5f, scaleY + dh * 0.028f), Offset(gx1, scaleY + dh * 0.044f), strokeWidth = 1.1f)
            drawLine(ink.copy(alpha = 0.80f), Offset(gx1 - 7.5f, scaleY + dh * 0.060f), Offset(gx1, scaleY + dh * 0.044f), strokeWidth = 1.1f)
            for (i in 0..8) {
                val tx = gx0 + (gx1 - gx0) * (i / 8f)
                val major = i == 0 || i == 4 || i == 8
                val tickH = if (major) dh * 0.036f else dh * 0.020f
                drawLine(ink.copy(alpha = if (major) 0.85f else 0.50f), Offset(tx, scaleY - tickH), Offset(tx, scaleY), strokeWidth = if (major) 1.2f else 0.85f)
                if (major) {
                    val num = when (i) {
                        0 -> "100"
                        4 -> "50"
                        else -> "0"
                    }
                    val tl = measurer.measure(num, style = tickStyle, maxLines = 1)
                    drawText(tl, topLeft = Offset(tx - tl.size.width * 0.5f, scaleY - tickH - tl.size.height - 1.5f))
                }
            }

            // Stationary studio optical glass diagonal glare + crisp hairline inner rim specular highlight
            val glassRect = Rect(dw * 0.065f, dh * 0.145f, dw * 0.935f, dh * 0.815f)
            drawRoundRect(
                Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = 0.16f),
                    0.28f to Color.White.copy(alpha = 0.03f),
                    0.55f to Color.Transparent,
                    0.82f to Color.White.copy(alpha = 0.07f),
                    1.00f to Color.Transparent,
                    start = glassRect.topLeft,
                    end = glassRect.bottomRight,
                ),
                topLeft = glassRect.topLeft,
                size = glassRect.size,
                cornerRadius = CornerRadius(6f, 6f),
            )
            drawRoundRect(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.34f), Color.Transparent, Color.White.copy(alpha = 0.18f)),
                    start = glassRect.topLeft,
                    end = glassRect.bottomRight,
                ),
                topLeft = glassRect.topLeft,
                size = glassRect.size,
                cornerRadius = CornerRadius(6f, 6f),
                style = Stroke(width = 1.2f),
            )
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

private fun DrawScope.drawVolumeThumbwheelOverlay(
    body: HopCdBodyRect,
    volumeNorm: Float,
    wheelPhase: Float,
    active: Boolean,
) {
    val slot = body.rect(0.818f, 0.798f, 0.930f, 0.934f)
    val bandTop = body.top + body.height * 0.840f
    val bandBottom = body.top + body.height * 0.878f
    val halfW = slot.width * 0.5f
    val cx = slot.center.x
    clipRect(slot.left, slot.top, slot.right, slot.bottom) {
        // Animated rolling cylindrical knurling ridges projected across the curved front face of the thumbwheel
        val toothSpacing = 0.24f
        val offset = ((wheelPhase % toothSpacing) + toothSpacing) % toothSpacing
        var theta = -1.36f + offset
        while (theta <= 1.36f) {
            val x = cx + sin(theta) * halfW
            val facing = cos(theta).coerceIn(0f, 1f)
            val stroke = (slot.width * 0.022f).coerceAtLeast(1f)
            drawLine(
                Color.Black.copy(alpha = 0.42f * facing),
                Offset(x, slot.top + 1f),
                Offset(x, slot.bottom - 1f),
                strokeWidth = stroke,
            )
            drawLine(
                Color(0xFFF3DEAA).copy(alpha = (0.28f + if (active) 0.16f else 0f) * facing),
                Offset(x + stroke * 0.8f, slot.top + 2f),
                Offset(x + stroke * 0.8f, slot.bottom - 2f),
                strokeWidth = stroke * 0.6f,
            )
            theta += toothSpacing
        }
        // Subtle painted brass volume index notch gliding across the brass equator from 0% (left) to 100% (right)
        val markerX = slot.left + slot.width * (0.12f + volumeNorm.coerceIn(0f, 1f) * 0.76f)
        val bandH = (bandBottom - bandTop).coerceAtLeast(2f)
        drawRoundRect(
            Color(0xFFE07A2E).copy(alpha = if (active) 0.95f else 0.78f),
            topLeft = Offset(markerX - bandH * 0.26f, bandTop + bandH * 0.14f),
            size = Size(bandH * 0.52f, bandH * 0.72f),
            cornerRadius = CornerRadius(2f, 2f),
        )
    }
    if (active) {
        drawRoundRect(
            TapeGold.copy(alpha = 0.72f),
            topLeft = slot.topLeft,
            size = slot.size,
            cornerRadius = CornerRadius(5f, 5f),
            style = Stroke(width = 2f),
        )
    }
}

private val TapeLedGreen = Color(0xFF34F274)
private val TapeLedRed = Color(0xFFFF3E3E)
private val TapeLedAmber = Color(0xFFFFBE3B)
private val tapeIconPath = androidx.compose.ui.graphics.Path()

private fun DrawScope.drawLatchedKeyHighlight(body: HopCdBodyRect, machine: HopTapeMachine) {
    val activeBtn = when {
        machine.doorState == HopTapeDoorState.OPEN && machine.pressedButton == HopTapeButton.EJECT -> HopTapeButton.EJECT
        machine.transport == HopTapeTransport.PLAYING -> HopTapeButton.PLAY
        machine.transport == HopTapeTransport.PAUSED -> HopTapeButton.PAUSE
        machine.transport == HopTapeTransport.FAST_FORWARD -> HopTapeButton.FAST_FORWARD
        machine.transport == HopTapeTransport.REWIND -> HopTapeButton.REWIND
        machine.pressedButton != null -> machine.pressedButton
        machine.doorState == HopTapeDoorState.OPEN -> HopTapeButton.EJECT
        machine.tapeOwner == HopTapeOwner.SEATED -> HopTapeButton.STOP
        else -> null
    } ?: return
    drawTapeIlluminatedButton(body, activeBtn)
    if (machine.doorState == HopTapeDoorState.OPEN && activeBtn != HopTapeButton.EJECT) {
        drawTapeIlluminatedButton(body, HopTapeButton.EJECT)
    }
}

private fun DrawScope.drawTapeIlluminatedButton(body: HopCdBodyRect, btn: HopTapeButton) {
    val (cxNorm, cyNorm, iwNorm, ihNorm) = when (btn) {
        HopTapeButton.PLAY -> floatArrayOf(0.2444f, 0.8611f, 0.0315f, 0.0565f)
        HopTapeButton.PAUSE -> floatArrayOf(0.3394f, 0.8636f, 0.0255f, 0.0510f)
        HopTapeButton.STOP -> floatArrayOf(0.4344f, 0.8636f, 0.0305f, 0.0505f)
        HopTapeButton.REWIND -> floatArrayOf(0.5293f, 0.8611f, 0.0425f, 0.0460f)
        HopTapeButton.FAST_FORWARD -> floatArrayOf(0.6243f, 0.8611f, 0.0425f, 0.0460f)
        HopTapeButton.EJECT -> floatArrayOf(0.7193f, 0.8611f, 0.0365f, 0.0560f)
    }
    val ledColor = when (btn) {
        HopTapeButton.PLAY, HopTapeButton.REWIND, HopTapeButton.FAST_FORWARD -> TapeLedGreen
        HopTapeButton.STOP -> TapeLedRed
        HopTapeButton.PAUSE, HopTapeButton.EJECT -> TapeLedAmber
    }
    val cx = body.left + cxNorm * body.width
    val cy = body.top + cyNorm * body.height
    val iw = iwNorm * body.width
    val ih = ihNorm * body.height
    val haloR = maxOf(iw, ih) * 0.95f
    // Subtle tight LED halo localized strictly to the engraved icon (never washing over the metal button cap!)
    drawCircle(
        Brush.radialGradient(
            listOf(ledColor.copy(alpha = 0.52f), ledColor.copy(alpha = 0.16f), Color.Transparent),
            center = Offset(cx, cy),
            radius = haloR,
        ),
        radius = haloR,
        center = Offset(cx, cy),
    )
    drawIlluminatedTransportGlyph(btn.name, cx, cy, iw, ih, ledColor, tapeIconPath)
}

internal fun DrawScope.drawIlluminatedTransportGlyph(
    kind: String,
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    color: Color,
    path: androidx.compose.ui.graphics.Path,
) {
    val core = Color.White.copy(alpha = 0.55f)
    val hw = w * 0.5f
    val hh = h * 0.5f
    when (kind) {
        "PLAY" -> {
            path.reset()
            path.moveTo(cx - hw, cy - hh)
            path.lineTo(cx + hw, cy)
            path.lineTo(cx - hw, cy + hh)
            path.close()
            drawPath(path, color)
            drawPath(path, core, style = Stroke(width = 1.4f))
        }
        "PAUSE" -> {
            val barW = w * 0.34f
            drawRect(color, Offset(cx - hw, cy - hh), Size(barW, h))
            drawRect(color, Offset(cx + hw - barW, cy - hh), Size(barW, h))
            drawRect(core, Offset(cx - hw + barW * 0.25f, cy - hh + 1f), Size(barW * 0.5f, (h - 2f).coerceAtLeast(1f)))
            drawRect(core, Offset(cx + hw - barW * 0.75f, cy - hh + 1f), Size(barW * 0.5f, (h - 2f).coerceAtLeast(1f)))
        }
        "STOP" -> {
            drawRect(color, Offset(cx - hw, cy - hh), Size(w, h))
            drawRect(core, Offset(cx - hw * 0.6f, cy - hh * 0.6f), Size(w * 0.6f, h * 0.6f))
        }
        "REWIND", "PREV" -> {
            path.reset()
            path.moveTo(cx, cy - hh); path.lineTo(cx - hw, cy); path.lineTo(cx, cy + hh); path.close()
            path.moveTo(cx + hw, cy - hh); path.lineTo(cx, cy); path.lineTo(cx + hw, cy + hh); path.close()
            drawPath(path, color)
            drawPath(path, core, style = Stroke(width = 1.2f))
        }
        "FAST_FORWARD", "NEXT" -> {
            path.reset()
            path.moveTo(cx - hw, cy - hh); path.lineTo(cx, cy); path.lineTo(cx - hw, cy + hh); path.close()
            path.moveTo(cx, cy - hh); path.lineTo(cx + hw, cy); path.lineTo(cx, cy + hh); path.close()
            drawPath(path, color)
            drawPath(path, core, style = Stroke(width = 1.2f))
        }
        "EJECT" -> {
            val triBot = cy + hh * 0.22f
            path.reset()
            path.moveTo(cx, cy - hh); path.lineTo(cx + hw, triBot); path.lineTo(cx - hw, triBot); path.close()
            drawPath(path, color)
            drawRect(color, Offset(cx - hw, cy + hh * 0.52f), Size(w, (hh * 0.46f).coerceAtLeast(2f)))
            drawPath(path, core, style = Stroke(width = 1.1f))
        }
    }
}

/**
 * Interactive Clear Cassette Case Shelf & Unfolded Trifold J-Card Inspector (`HOP-TAPE-GEO-003`).
 * Shares the exact same [HopAlbum] library & [HopArtworkRepository] — zero duplicate cache or scanner!
 */
@Composable
internal fun HopTapeCaseShelfView(
    listState: androidx.compose.foundation.lazy.LazyListState,
    albums: List<HopAlbum>,
    art: HopArt,
    machine: HopTapeMachine,
    vertical: Boolean = false,
    enginePlaying: Boolean = false,
    enginePaused: Boolean = false,
    onInspectingChanged: (Boolean) -> Unit = {},
    onInsertAlbumTape: (HopAlbum, HopTapeSide) -> Unit,
    onQuickLoadTape: (HopAlbum) -> Unit = { alb -> onInsertAlbumTape(alb, HopTapeSide.SIDE_A) },
    onQuickUnloadTape: () -> Unit = {},
    onExpandTape: ((HopAlbum) -> Unit)? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    var inspectedKey by remember { mutableStateOf<String?>(null) }
    var showJCard by remember { mutableStateOf(false) }
    val inspected = remember(albums, inspectedKey) { albums.firstOrNull { it.key == inspectedKey } }
    LaunchedEffect(inspected != null) { onInspectingChanged(inspected != null) }
    if (inspected != null) {
        val artVer = repo.albumVersion(inspected.key)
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

    val statusFor: (HopAlbum) -> HopMediaCardStatus = { album ->
        val seated = machine.tapeOwner == HopTapeOwner.SEATED && machine.seatedAlbumKey == album.key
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
                HopTapeCaseShelfCard(
                    album = album,
                    art = art,
                    active = st != HopMediaCardStatus.CASED,
                    status = st,
                    fullWidth = true,
                    onQuickLoad = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickLoadTape(album)
                    },
                    onQuickUnload = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickUnloadTape()
                    },
                    onExpand = onExpandTape?.let { fn -> { fn(album) } },
                    onClick = {
                        inspectedKey = album.key
                        showJCard = true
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
                HopTapeCaseShelfCard(
                    album = album,
                    art = art,
                    active = st != HopMediaCardStatus.CASED,
                    status = st,
                    fullWidth = false,
                    onQuickLoad = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickLoadTape(album)
                    },
                    onQuickUnload = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                        onQuickUnloadTape()
                    },
                    onExpand = onExpandTape?.let { fn -> { fn(album) } },
                    onClick = {
                        inspectedKey = album.key
                        showJCard = true
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    },
                )
            }
        }
    }
}

@Composable
private fun HopTapeCaseShelfCard(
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
    val cover = resolved.cassetteCaseFront ?: resolved.frontThumb ?: resolved.frontDetail ?: art.sprite("sleeve-goldenage-2.webp")
    val caseClosed = art.sprite("tape-player/cassette-case-closed.webp")

    Column(
        (if (fullWidth) Modifier.fillMaxWidth() else Modifier.width(230.dp).fillMaxHeight())
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0xFF2D241C) else TapePanelBg)
            .border(if (active) 2.dp else 1.dp, if (active) TapeGold else TapeBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            (if (fullWidth) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth())
                .hopRemoteFocus().clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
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
        HopCoverActionFooter(status = status, onLoad = onQuickLoad, onUnload = onQuickUnload, onExpand = onExpand)
        Column(Modifier.fillMaxWidth().hopRemoteFocus().clickable(onClick = onClick),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                album.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = TapeGold, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(
                    "Cassette · Side A (${album.sideA.size}) / B (${album.sideB.size})",
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = TapeCream.copy(alpha = 0.8f), fontSize = 10.sp),
                )
                HopSourceBadge(album.badgeInfo(), compact = true)
            }
        }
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
    val cover = resolved.cassetteCaseFront ?: resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-2.webp")
    val backJCard = resolved.cassetteCaseBack ?: resolved.backDetail
    val jcard = art.sprite("tape-player/cassette-jcard.webp")
    val caseOpen = art.sprite("tape-player/cassette-case-open.webp")

    HopMediaSplit(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.radialGradient(listOf(Color(0xFF282019), Color(0xFF120E0B))))
            .border(1.dp, TapeBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        art = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (showJCard && backJCard != null) {
                    Box(Modifier.fillMaxWidth(0.95f).aspectRatio(262f / 142f).clip(RoundedCornerShape(6.dp))
                        .border(1.dp, TapeBorder, RoundedCornerShape(6.dp))) {
                        Image(backJCard, contentDescription = null, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop)
                    }
                } else if (showJCard && jcard != null) {
                    Box(Modifier.fillMaxWidth(0.95f).aspectRatio(262f / 142f)) {
                        Image(jcard, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            // Left J-Card front panel with verified cover art
                            Box(Modifier.weight(0.9f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                if (cover != null) {
                                    Image(cover, contentDescription = null,
                                        Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)),
                                        contentScale = ContentScale.Crop)
                                }
                            }
                            // Center & right unfolded cream paper tracklist panels (Side A / Side B)
                            Column(Modifier.weight(1.1f).fillMaxHeight().padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText("SIDE A", style = TextStyle(color = Color(0xFF3A2918),
                                    fontSize = 11.sp, fontWeight = FontWeight.ExtraBold))
                                album.sideA.take(6).forEachIndexed { idx, tr ->
                                    BasicText("${idx + 1}. ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Color(0xFF261C12), fontSize = 10.sp))
                                }
                            }
                            Column(Modifier.weight(1.0f).fillMaxHeight().padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText("SIDE B", style = TextStyle(color = Color(0xFF3A2918),
                                    fontSize = 11.sp, fontWeight = FontWeight.ExtraBold))
                                if (album.sideB.isEmpty()) {
                                    BasicText("(Single-sided virtual tape)",
                                        style = TextStyle(color = Color(0xFF6B5B4B), fontSize = 9.5.sp))
                                } else {
                                    album.sideB.take(6).forEachIndexed { idx, tr ->
                                        BasicText("${idx + 1}. ${tr.title}", maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(color = Color(0xFF261C12), fontSize = 10.sp))
                                    }
                                }
                            }
                        }
                    }
                } else if (caseOpen != null) {
                    Image(caseOpen, contentDescription = null, Modifier.fillMaxHeight(0.9f),
                        contentScale = ContentScale.Fit)
                }
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(TapePanelBg)
                .border(1.dp, TapeBorder, RoundedCornerShape(10.dp))
                .verticalScroll(rememberScrollState()).padding(10.dp),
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
