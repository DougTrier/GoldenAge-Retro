/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

private data class VortexParticle(val angleRad: Float, val phase: Float, val speed: Float, val warm: Boolean)

/**
 * 60 FPS GPU-accelerated Time Machine Observation Canopy & Temporal Vortex windshield.
 * Renders the living era skybox / swirling 3D depth vortex RIGHT BEHIND the transparent glass
 * panes of `cockpit/canopy.webp`, counting years strictly from origin toward destination!
 */
@Composable
internal fun TimeMachineWindshield(
    session: TemporalSession,
    warpProgress: Float,
    clockSec: Float,
    reducedMotion: Boolean,
    reducedFlashing: Boolean,
    onSkip: (() -> Unit)?,
    onAbort: (() -> Unit)?,
    modifier: Modifier = Modifier,
    bottomSystemInset: Boolean = true,
) {
    val canopyBmp = rememberTimeMachineSprite(TimeMachineAssetKeys.CANOPY)
    val particles = remember {
        List(56) { i ->
            val angle = ((i * 137.508f) % 360f) * (PI.toFloat() / 180f)
            VortexParticle(
                angleRad = angle,
                phase = (i * 0.173f) % 1f,
                speed = 0.65f + (i % 5) * 0.22f,
                warm = i % 3 != 0,
            )
        }
    }
    val canopyDesc = stringResource(R.string.tm_a11y_canopy)
    val journey = session.activeJourney
    val displayYear = when {
        journey != null -> journey.interpolatedYear(warpProgress)
        else -> session.currentOrigin.year
    }
    val directionSign = if ((journey?.direction ?: -1) <= 0) -1f else 1f
    val intensity = when (session.phase) {
        TemporalPhase.DRIVE_CHARGING -> (0.25f + warpProgress * 0.45f).coerceIn(0f, 1f)
        TemporalPhase.TEMPORAL_ACCELERATION -> (0.55f + warpProgress * 0.45f).coerceIn(0f, 1f)
        TemporalPhase.TIME_WARP, TemporalPhase.AUTOMATIC_RETURN -> 1f
        TemporalPhase.DECELERATION -> (1f - warpProgress * 0.7f).coerceIn(0.15f, 1f)
        TemporalPhase.ARRIVAL -> 0.2f
        else -> 0f
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D16))
            .semantics { contentDescription = canopyDesc },
    ) {
        // canopy.webp native aspect ratio is 695x347 (~2:1). Never stretch it vertically on tall portrait screens!
        val canopyAspect = 695f / 347f
        val tallPortraitViewport = maxHeight > maxWidth * 0.70f

        // 1. Live Temporal Skybox & Swirling 3D Vortex (rendered directly behind transparent dome glass)
        Canvas(Modifier.fillMaxSize()) {
            drawTemporalAtmosphere(
                poweredOn = session.poweredOn,
                intensity = intensity,
                directionSign = directionSign,
                clockSec = if (reducedMotion) 0f else clockSec,
                reducedFlashing = reducedFlashing,
                particles = particles,
            )
        }

        // 2. Curved Brass & Mahogany Observation Canopy Overlay (exact 2:1 proportion on portrait!)
        if (canopyBmp != null) {
            Image(
                bitmap = canopyBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = if (tallPortraitViewport) {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .aspectRatio(canopyAspect)
                } else {
                    Modifier.fillMaxSize()
                },
            )
        }

        // 3. Period Brass Temporal Readout Banner & In-Flight Year Counter
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val statusHeading = when (session.phase) {
                TemporalPhase.STANDBY -> "TEMPORAL DRIVE IN STANDBY"
                TemporalPhase.COCKPIT_READY -> "ORIGIN: ${session.currentOrigin.format(TemporalPrecision.DAY).uppercase()}"
                TemporalPhase.DRIVE_CHARGING -> "CHARGING TEMPORAL COILS..."
                TemporalPhase.TEMPORAL_ACCELERATION -> "ACCELERATING THROUGH TIME..."
                TemporalPhase.TIME_WARP -> if (directionSign < 0f) "TRAVELING BACKWARD..." else "TRAVELING FORWARD..."
                TemporalPhase.AUTOMATIC_RETURN -> "AUTOMATIC RETURN TO PRESENT..."
                TemporalPhase.DECELERATION -> "STABILIZING AT DESTINATION..."
                TemporalPhase.ARRIVAL -> "ARRIVED: ${session.currentOrigin.format(session.precision).uppercase()}"
                else -> session.currentOrigin.format(session.precision).uppercase()
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xCC120E09))
                    .border(1.5.dp, TimeMachinePalette.BrassMid, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = statusHeading,
                    style = TextStyle(
                        color = TimeMachinePalette.Parchment,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        letterSpacing = 1.2.sp,
                    ),
                    maxLines = 1,
                )
            }

            if (session.isInFlight) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xD91A1107))
                        .border(2.dp, TimeMachinePalette.AmberGlow, RoundedCornerShape(10.dp))
                        .padding(horizontal = 22.dp, vertical = 6.dp),
                ) {
                    BasicText(
                        text = displayYear.toString(),
                        style = TextStyle(
                            color = TimeMachinePalette.AmberGlow,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Black,
                            fontSize = 34.sp,
                            letterSpacing = 4.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        // 4. Instant Skip & Abort Controls always reachable during flight (Section 24 invariant!)
        if (session.isInFlight) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .then(if (bottomSystemInset) Modifier.navigationBarsPadding() else Modifier)
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (onSkip != null) {
                    CockpitActionChip("SKIP WARP", stringResource(R.string.tm_a11y_skip), TimeMachinePalette.BrassBright, onSkip)
                }
                if (onAbort != null) {
                    CockpitActionChip("ABORT", stringResource(R.string.tm_a11y_abort), TimeMachinePalette.WarpRed, onAbort)
                }
            }
        }
    }
}

private fun DrawScope.drawTemporalAtmosphere(
    poweredOn: Boolean,
    intensity: Float,
    directionSign: Float,
    clockSec: Float,
    reducedFlashing: Boolean,
    particles: List<VortexParticle>,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.47f
    val maxR = size.minDimension * 0.78f

    // Warm observatory night sky transitioning into rich golden-amber & cobalt temporal vortex
    val centerColor = when {
        !poweredOn -> Color(0xFF0E121B)
        intensity > 0.05f -> Color(0xFFFFC15E).copy(alpha = (0.28f + intensity * 0.52f).coerceAtMost(0.82f))
        else -> Color(0xFF2B2118)
    }
    val outerColor = when {
        intensity > 0.35f -> Color(0xFF151030)
        else -> Color(0xFF090C15)
    }
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(centerColor, Color(0xFF1F1633), outerColor),
            center = Offset(cx, cy),
            radius = maxR * 1.25f,
        ),
    )

    // Converging 3D concentric temporal tunnel rings (reverse motion when traveling backward!)
    val ringCount = if (intensity > 0.05f) 11 else 5
    for (i in 0 until ringCount) {
        val base = (i.toFloat() / ringCount)
        val motion = (clockSec * (0.25f + intensity * 1.35f) * directionSign)
        val depth = (base + motion).mod(1f)
        val r = maxR * (0.08f + depth * depth * 1.08f)
        val ringAlpha = (0.12f + intensity * 0.55f) * sin(depth * PI.toFloat()).coerceIn(0f, 1f)
        val ringColor = if (i % 2 == 0) TimeMachinePalette.AmberGlow else Color(0xFF70A4FF)
        drawCircle(
            color = ringColor.copy(alpha = if (reducedFlashing) ringAlpha * 0.5f else ringAlpha),
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = 1.5f + depth * (2f + intensity * 4f)),
        )
    }

    // Bounded radial temporal light trails
    if (intensity > 0.02f || poweredOn) {
        val speedScale = 0.14f + intensity * 1.45f
        for (p in particles) {
            val raw = (p.phase + clockSec * p.speed * speedScale * directionSign).mod(1f)
            val r0 = maxR * (0.06f + raw * raw * 0.96f)
            val trailLen = (6f + intensity * 46f) * (0.3f + raw)
            val r1 = (r0 + trailLen * directionSign).coerceAtLeast(4f)
            val twist = p.angleRad + raw * intensity * 0.65f * directionSign
            val p0 = Offset(cx + cos(twist) * r0, cy + sin(twist) * r0)
            val p1 = Offset(cx + cos(twist) * r1, cy + sin(twist) * r1)
            val alpha = (0.22f + intensity * 0.72f) * sin(raw * PI.toFloat()).coerceIn(0f, 1f)
            val color = if (p.warm) TimeMachinePalette.Parchment else Color(0xFF9AC8FF)
            drawLine(
                color = color.copy(alpha = if (reducedFlashing) alpha * 0.55f else alpha),
                start = p0,
                end = p1,
                strokeWidth = 1.4f + raw * (1.2f + intensity * 2.2f),
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Signature Pre-Video-Game Era Easter Egg: plays the bundled Time Machine Easter Egg video
 * (`R.raw.tm_easter_egg`) every time someone warps before video games existed (pre-1958),
 * then automatically returns the Time Machine to the current day. Skippable anytime with a
 * resilient Canvas fallback if media playback is unavailable.
 */
@Composable
internal fun PrehistoricAnomalyScene(
    kind: PrehistoricAnomalyKind,
    clockSec: Float,
    reducedMotion: Boolean,
    soundEnabled: Boolean,
    soundVolume: Float,
    onReturnNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var videoFailed by remember { mutableStateOf(false) }

    if (!videoFailed) {
        Box(
            modifier
                .fillMaxSize()
                .background(Color(0xFF070605)),
            contentAlignment = Alignment.Center,
        ) {
            EasterEggVideoSurface(
                soundEnabled = soundEnabled,
                soundVolume = soundVolume,
                onFinished = onReturnNow,
                onError = { videoFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp, start = 12.dp, end = 12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xCC160F0A))
                    .border(1.5.dp, TimeMachinePalette.WarpRed, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = "⚠ TEMPORAL ANOMALY — BEFORE VIDEO GAMES EXISTED",
                    style = TextStyle(
                        color = TimeMachinePalette.AmberGlow,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Black,
                        fontSize = 12.sp,
                        letterSpacing = 1.sp,
                    ),
                    maxLines = 1,
                )
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp),
            ) {
                CockpitActionChip(
                    label = "SKIP · RETURN TO PRESENT",
                    desc = stringResource(R.string.tm_a11y_return),
                    accent = TimeMachinePalette.AmberGlow,
                    onClick = onReturnNow,
                )
            }
        }
        return
    }

    // Fallback Canvas skit + automatic 6.5 s return to present if MediaPlayer ever fails
    LaunchedEffect(Unit) {
        delay(6_500L)
        onReturnNow()
    }
    PrehistoricAnomalyFallbackCard(kind, clockSec, reducedMotion, onReturnNow, modifier)
}

@Composable
private fun EasterEggVideoSurface(
    soundEnabled: Boolean,
    soundVolume: Float,
    onFinished: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestFinished by rememberUpdatedState(onFinished)
    val latestError by rememberUpdatedState(onError)
    val vol = if (soundEnabled) soundVolume.coerceIn(0f, 1f) else 0f
    val latestVol by rememberUpdatedState(vol)
    val playerRef = remember { java.util.concurrent.atomic.AtomicReference<MediaPlayer?>(null) }
    val surfaceRef = remember { java.util.concurrent.atomic.AtomicReference<Surface?>(null) }
    val preparedRef = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val finishedOnce = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    fun releasePlayerSafely(mp: MediaPlayer?) {
        if (mp == null) return
        val wasPrepared = preparedRef.getAndSet(false)
        runCatching { mp.setOnPreparedListener(null) }
        runCatching { mp.setOnCompletionListener(null) }
        runCatching { mp.setOnErrorListener(null) }
        runCatching { mp.setOnVideoSizeChangedListener(null) }
        if (wasPrepared) runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.release() }
    }

    LaunchedEffect(vol) {
        if (preparedRef.get()) {
            runCatching { playerRef.get()?.setVolume(vol, vol) }
        }
    }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            val mp = playerRef.get() ?: return@LifecycleEventObserver
            if (!preparedRef.get()) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> runCatching { if (mp.isPlaying) mp.pause() }
                Lifecycle.Event.ON_START -> runCatching { if (!mp.isPlaying) mp.start() }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    DisposableEffect(Unit) {
        onDispose {
            releasePlayerSafely(playerRef.getAndSet(null))
            surfaceRef.getAndSet(null)?.let { s ->
                runCatching { s.release() }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { viewCtx ->
            TextureView(viewCtx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        val surface = Surface(st)
                        surfaceRef.getAndSet(surface)?.let { runCatching { it.release() } }
                        val player = MediaPlayer()
                        releasePlayerSafely(playerRef.getAndSet(player))
                        try {
                            player.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                    .build(),
                            )
                            player.setSurface(surface)
                            val afd = context.resources.openRawResourceFd(R.raw.tm_easter_egg)
                            afd.use { fd ->
                                player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                            }
                            player.setOnVideoSizeChangedListener { mp, vw, vh ->
                                if (playerRef.get() !== mp) return@setOnVideoSizeChangedListener
                                applyLetterboxTransform(this@apply, this@apply.width, this@apply.height, vw, vh)
                            }
                            player.setOnPreparedListener { mp ->
                                if (playerRef.get() !== mp) return@setOnPreparedListener
                                preparedRef.set(true)
                                applyLetterboxTransform(this@apply, this@apply.width, this@apply.height, mp.videoWidth, mp.videoHeight)
                                mp.setVolume(latestVol, latestVol)
                                // Never start video/audio if the Activity backgrounded during prepareAsync (INV-213).
                                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                    mp.start()
                                }
                            }
                            player.setOnCompletionListener { mp ->
                                if (playerRef.get() !== mp) return@setOnCompletionListener
                                preparedRef.set(false)
                                if (finishedOnce.compareAndSet(false, true)) {
                                    post { latestFinished() }
                                }
                            }
                            player.setOnErrorListener { mp, _, _ ->
                                if (playerRef.get() !== mp) return@setOnErrorListener true
                                preparedRef.set(false)
                                post { latestError() }
                                true
                            }
                            player.prepareAsync()
                        } catch (_: Exception) {
                            playerRef.compareAndSet(player, null)
                            releasePlayerSafely(player)
                            post { latestError() }
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        val mp = playerRef.get() ?: return
                        if (!preparedRef.get()) return
                        runCatching {
                            applyLetterboxTransform(this@apply, width, height, mp.videoWidth, mp.videoHeight)
                        }
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        releasePlayerSafely(playerRef.getAndSet(null))
                        surfaceRef.getAndSet(null)?.let { s ->
                            runCatching { s.release() }
                        }
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
    )
}

private fun applyLetterboxTransform(view: TextureView, viewW: Int, viewH: Int, videoW: Int, videoH: Int) {
    if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return
    val viewAspect = viewW.toFloat() / viewH.toFloat()
    val videoAspect = videoW.toFloat() / videoH.toFloat()
    var scaleX = 1f
    var scaleY = 1f
    if (videoAspect > viewAspect) {
        scaleY = viewAspect / videoAspect
    } else {
        scaleX = videoAspect / viewAspect
    }
    val matrix = Matrix().apply {
        setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f)
    }
    view.setTransform(matrix)
}

@Composable
private fun PrehistoricAnomalyFallbackCard(
    kind: PrehistoricAnomalyKind,
    clockSec: Float,
    reducedMotion: Boolean,
    onReturnNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase = if (reducedMotion) 0.5f else (clockSec % 4.0f)
    val blowing = phase in 1.4f..2.4f
    val shrug = phase >= 2.6f

    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF2A1C12), Color(0xFF1A120C), Color(0xFF0E0A07))),
            )
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xEE1D140C))
                .border(2.dp, TimeMachinePalette.WarpRed, RoundedCornerShape(14.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = "⚠ TEMPORAL ANOMALY — ${kind.title}",
                style = TextStyle(
                    color = TimeMachinePalette.WarpRed,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    letterSpacing = 1.2.sp,
                ),
                maxLines = 1,
            )

            // Animated Caveman + Stone Television + Flint Cartridge Canvas Skit
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(145.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF2B2016)),
            ) {
                drawPrehistoricSkit(blowing = blowing, shrug = shrug, clockSec = clockSec)
            }

            BasicText(
                text = kind.message,
                style = TextStyle(
                    color = TimeMachinePalette.Parchment,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(Modifier.height(2.dp))
            CockpitActionChip(
                label = "RETURN TO PRESENT DAY",
                desc = stringResource(R.string.tm_a11y_return),
                accent = TimeMachinePalette.AmberGlow,
                onClick = onReturnNow,
            )
        }
    }
}

private fun DrawScope.drawPrehistoricSkit(blowing: Boolean, shrug: Boolean, clockSec: Float) {
    val groundY = size.height * 0.78f
    // Prehistoric rocky horizon & sunset glow
    drawRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF4F2B17), Color(0xFF2B1A10))),
        size = Size(size.width, groundY),
    )
    drawRect(color = Color(0xFF3E332A), topLeft = Offset(0f, groundY), size = Size(size.width, size.height - groundY))

    // Left: Big Stone Television with blank rock screen + twin bone antennas
    val tvX = size.width * 0.14f
    val tvY = groundY - 76f
    drawRoundRect(color = Color(0xFF7B756D), topLeft = Offset(tvX, tvY), size = Size(92f, 72f), cornerRadius = CornerRadius(14f, 14f))
    drawRoundRect(color = Color(0xFF47433D), topLeft = Offset(tvX + 10f, tvY + 10f), size = Size(60f, 48f), cornerRadius = CornerRadius(8f, 8f))
    // Dead static crack on stone screen
    drawLine(Color(0xFF8B847B), Offset(tvX + 20f, tvY + 26f), Offset(tvX + 52f, tvY + 42f), strokeWidth = 2f)
    // Rabbit-ear wooden stick antennas
    drawLine(Color(0xFFA07C54), Offset(tvX + 42f, tvY), Offset(tvX + 24f, tvY - 22f), strokeWidth = 3f)
    drawLine(Color(0xFFA07C54), Offset(tvX + 50f, tvY), Offset(tvX + 68f, tvY - 22f), strokeWidth = 3f)

    // Center: Primitive Stone Console slab with cartridge slot
    val conX = size.width * 0.42f
    val conY = groundY - 26f
    drawRoundRect(color = Color(0xFF69635B), topLeft = Offset(conX, conY), size = Size(72f, 26f), cornerRadius = CornerRadius(6f, 6f))
    drawRect(color = Color(0xFF25221E), topLeft = Offset(conX + 16f, conY + 5f), size = Size(40f, 7f))

    // Right: The First Gamer (Caveman holding & blowing dust off a stone cartridge!)
    val cavX = size.width * 0.72f
    val headY = groundY - 68f
    // Tunic body
    val body = Path().apply {
        moveTo(cavX - 18f, groundY)
        lineTo(cavX - 12f, groundY - 46f)
        lineTo(cavX + 14f, groundY - 46f)
        lineTo(cavX + 20f, groundY)
        close()
    }
    drawPath(body, color = Color(0xFFB57A3D))
    // Head & shaggy hair
    drawCircle(color = Color(0xFFE0B18A), radius = 16f, center = Offset(cavX, headY))
    drawArc(
        color = Color(0xFF3E2614),
        startAngle = 175f,
        sweepAngle = 195f,
        useCenter = true,
        topLeft = Offset(cavX - 18f, headY - 19f),
        size = Size(36f, 24f),
    )
    // Stone cartridge held near mouth when blowing, or down near console when inserting
    val cartX = if (blowing) cavX - 38f else if (shrug) cavX - 42f else conX + 24f
    val cartY = if (blowing) headY + 2f else if (shrug) groundY - 54f else conY - 16f
    drawRoundRect(color = Color(0xFF91897E), topLeft = Offset(cartX, cartY), size = Size(24f, 18f), cornerRadius = CornerRadius(3f, 3f))

    // Animated puff of prehistoric dust when blowing on the stone cartridge!
    if (blowing) {
        val puffShift = ((clockSec * 5f) % 1f) * 18f
        for (i in 0..2) {
            drawCircle(
                color = Color(0xCCE8DFD0),
                radius = 4f + i * 2.5f,
                center = Offset(cavX - 18f - puffShift - i * 8f, headY + 6f + (i - 1) * 4f),
            )
        }
    }
}

@Composable
internal fun CockpitActionChip(
    label: String,
    desc: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xE61F1710))
            .border(1.5.dp, accent, RoundedCornerShape(8.dp))
            .semantics {
                role = Role.Button
                contentDescription = desc
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = accent,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 11.sp,
                letterSpacing = 1.sp,
            ),
            maxLines = 1,
        )
    }
}
