/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.vinyl.VinylState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private val ShowcaseBgTop = Color(0xFF211811)
private val ShowcaseBgBottom = Color(0xFF0E0A07)
private val ShowcaseCard = Color(0xFF221912)
private val ShowcaseGold = Color(0xFFE3C16F)
private val ShowcaseGoldDim = Color(0xFFA98C53)
private val ShowcaseCream = Color(0xFFF3E7D1)
private val ShowcaseBorder = Color(0xFF5C462A)
private val ShowcaseGreen = Color(0xFF42E87F)
private val ShowcaseAmber = Color(0xFFFF8A2B)

/**
 * Full-screen immersive 3D Album, CD & Cassette showcase:
 * - Giant perspective-projected cover fills the main studio stage unobstructed.
 * - Tap or swipe horizontally to flip 180° in 3D between Front Cover and Back Sleeve / Open Jewel Case / J-Card.
 * - Sleek vertical side rail tucked cleanly on the right edge hosts `Minimize`, `Flip 3D`, live status, and `Load/Unload`.
 */
@Composable
internal fun HopFullscreenMediaShowcase(
    album: HopAlbum,
    albumNumber: Int = 1,
    albumCount: Int = 1,
    deckMode: HopDeckMode,
    art: HopArt,
    status: HopMediaCardStatus,
    tapeShellStyle: HopTapeShellStyle = HopTapeShellStyle.REEL_GOLD,
    performanceGovernor: HopPerformanceGovernor? = null,
    initialShowVu: Boolean = false,
    getLiveVuState: () -> VinylState,
    onPlayToggle: () -> Unit = {},
    onPrevAlbum: () -> Unit = {},
    onNextAlbum: () -> Unit = {},
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onMinimize: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val vuMeasurer = rememberTextMeasurer(cacheSize = 24)
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer = repo.albumVersion(album.key)
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = true)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }

    var showingVu by remember { mutableStateOf(initialShowVu) }
    var railExpanded by remember { mutableStateOf(true) }
    var flipped by remember(album.key) { mutableStateOf(false) }
    var inspectMedia by remember { mutableStateOf(false) }
    var showcaseSpin by remember { mutableStateOf(false) }
    // Keep animated angle/bob in state holders read ONLY inside draw/graphicsLayer phases (ZERO recompositions/frame -> butter-smooth 60fps!).
    val spinAngleState = remember { mutableFloatStateOf(0f) }
    val bobPhaseState = remember { mutableFloatStateOf(0f) }
    var dragTiltDeg by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(showcaseSpin, showingVu, performanceGovernor) {
        if (!showcaseSpin || showingVu) return@LaunchedEffect
        var lastNs = 0L
        while (showcaseSpin && !showingVu) {
            withFrameNanos { now ->
                val minInterval = performanceGovernor?.activeProfile?.frameIntervalNs ?: 16_666_666L
                if (lastNs != 0L && (now - lastNs) < (minInterval * 0.85).toLong()) return@withFrameNanos
                val dt = if (lastNs == 0L) 1f / 60f else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
                lastNs = now
                spinAngleState.floatValue = (spinAngleState.floatValue + dt * 26f) % 360f
                bobPhaseState.floatValue += dt * 1.9f
            }
        }
    }
    val targetRotY = if (flipped) 180f else 0f
    val manualRotYState = animateFloatAsState(
        targetValue = targetRotY + dragTiltDeg,
        animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing),
        label = "hopFullscreen3dFlip",
    )
    val currentRotY: () -> Float = { if (showcaseSpin) spinAngleState.floatValue else manualRotYState.value }
    val isBackNow: () -> Boolean = {
        val norm = ((currentRotY() % 360f) + 360f) % 360f
        norm in 90f..270f
    }
    val isOutOnDeck = status == HopMediaCardStatus.LOADED || status == HopMediaCardStatus.PLAYING || status == HopMediaCardStatus.PAUSED
    val showcaseTier = performanceGovernor?.activeProfile?.showcaseTier ?: HopShowcaseTier.FULL_SPOTLIGHT

    BackHandler(onBack = onMinimize)

    val triggerFlip = {
        if (showcaseSpin) {
            val back = isBackNow()
            showcaseSpin = false
            flipped = !back
        } else {
            flipped = !flipped
        }
        dragTiltDeg = 0f
        HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(if (showcaseSpin) Color(0xFF1A140F) else ShowcaseBgTop, ShowcaseBgBottom))),
    ) {
        Row(
            Modifier.fillMaxSize().padding(if (railExpanded) 12.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (railExpanded) 12.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Main unobstructed studio stage: Giant Full-Screen Analog VU Meters OR 3D Spinning Album/CD/Tape Showcase!
            if (showingVu) {
                HopShowcaseVuStage(
                    art = art,
                    getLiveVuState = getLiveVuState,
                    vuMeasurer = vuMeasurer,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else {
                HopShowcaseStage(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    album = album,
                    deckMode = deckMode,
                    art = art,
                    resolved = resolved,
                    tapeShellStyle = tapeShellStyle,
                    inspectMedia = inspectMedia,
                    showcaseSpin = showcaseSpin,
                    showcaseTier = showcaseTier,
                    getRotY = currentRotY,
                    isBackNow = isBackNow,
                    getBobPx = { sin(bobPhaseState.floatValue) * 10f },
                    getTiltX = { 5.5f + sin(bobPhaseState.floatValue * 0.7f) * 2.5f },
                    onDragStart = {
                        if (showcaseSpin) {
                            val back = isBackNow()
                            showcaseSpin = false
                            flipped = back
                        }
                    },
                    onDragTilt = { dragTiltDeg = it },
                    onCommitFlip = triggerFlip,
                    onCancelTilt = { dragTiltDeg = 0f },
                )
            }

            // Collapsible vertical studio rail tucked cleanly off to the right edge — collapses completely for 100% immersion!
            AnimatedVisibility(
                visible = railExpanded,
                enter = expandHorizontally(expandFrom = Alignment.End),
                exit = shrinkHorizontally(shrinkTowards = Alignment.End),
            ) {
                HopShowcaseSideRail(
                    album = album,
                    albumNumber = albumNumber,
                    albumCount = albumCount,
                    deckMode = deckMode,
                    status = status,
                    isOutOnDeck = isOutOnDeck,
                    showingVu = showingVu,
                    inspectMedia = inspectMedia,
                    showcaseSpin = showcaseSpin,
                    flipped = flipped,
                    onCollapseRail = {
                        railExpanded = false
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    },
                    onToggleVu = {
                        showingVu = !showingVu
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    },
                    onToggleMedia = {
                        showingVu = false
                        inspectMedia = !inspectMedia
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    },
                    onToggleShowcase = {
                        showingVu = false
                        showcaseSpin = !showcaseSpin
                        if (showcaseSpin) spinAngleState.floatValue = if (flipped) 180f else 0f
                        HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                    },
                    onFlip = {
                        showingVu = false
                        triggerFlip()
                    },
                    onPlayToggle = onPlayToggle,
                    onPrevAlbum = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                        onPrevAlbum()
                    },
                    onNextAlbum = {
                        HapticFeedbackEngine.emit(view, context, HapticCue.HOP_GROOVE)
                        onNextAlbum()
                    },
                    onLoad = onLoad,
                    onUnload = onUnload,
                    onMinimize = onMinimize,
                )
            }
        }
        // Subtle brushed-brass pull tab pinned flush to the right edge when the control panel is collapsed.
        if (!railExpanded) {
            HopShowcaseCollapsedTab(
                modifier = Modifier.align(Alignment.CenterEnd),
                onExpand = {
                    railExpanded = true
                    HapticFeedbackEngine.emit(view, context, HapticCue.BUTTON_CLICK)
                },
            )
        }
    }
}

@Composable
private fun HopShowcaseVuStage(
    art: HopArt,
    getLiveVuState: () -> VinylState,
    vuMeasurer: androidx.compose.ui.text.TextMeasurer,
    modifier: Modifier,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF1E1610), Color(0xFF100C09))))
            .border(1.5.dp, ShowcaseBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawHopVuMetersVerticalStack(art, getLiveVuState(), vuMeasurer)
        }
    }
}

@Composable
private fun HopShowcaseCollapsedTab(modifier: Modifier, onExpand: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
            .background(Color(0xD8221912))
            .border(1.5.dp, ShowcaseGold.copy(alpha = 0.78f), RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 8.dp, vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText("◂", style = TextStyle(color = ShowcaseGold, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold))
    }
}

@Composable
private fun HopShowcaseSideRail(
    album: HopAlbum,
    albumNumber: Int,
    albumCount: Int,
    deckMode: HopDeckMode,
    status: HopMediaCardStatus,
    isOutOnDeck: Boolean,
    showingVu: Boolean,
    inspectMedia: Boolean,
    showcaseSpin: Boolean,
    flipped: Boolean,
    onCollapseRail: () -> Unit,
    onToggleVu: () -> Unit,
    onToggleMedia: () -> Unit,
    onToggleShowcase: () -> Unit,
    onFlip: () -> Unit,
    onPlayToggle: () -> Unit,
    onPrevAlbum: () -> Unit,
    onNextAlbum: () -> Unit,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onMinimize: () -> Unit,
) {
    val isPlaying = status == HopMediaCardStatus.PLAYING
    val mediaLabel = when (deckMode) {
        HopDeckMode.VINYL -> if (inspectMedia) "▣ Sleeve" else "◎ Vinyl"
        HopDeckMode.CD -> if (inspectMedia) "▣ Case" else "◎ CD Disc"
        HopDeckMode.TAPE -> if (inspectMedia) "▣ Case" else "◎ Cassette"
    }
    Column(
        Modifier
            .width(146.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(12.dp))
            .background(ShowcaseCard)
            .border(1.5.dp, ShowcaseBorder, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            ShowcaseRailButton("⤡ Min", active = true, modifier = Modifier.weight(1f), onClick = onMinimize)
            ShowcaseRailButton("▸", active = false, modifier = Modifier.width(36.dp), onClick = onCollapseRail)
        }
        val statusColor = when (status) {
            HopMediaCardStatus.PLAYING -> ShowcaseGreen
            HopMediaCardStatus.PAUSED -> ShowcaseAmber
            HopMediaCardStatus.LOADED -> ShowcaseGold
            HopMediaCardStatus.SLEEVED, HopMediaCardStatus.CASED -> ShowcaseCream.copy(alpha = 0.85f)
        }
        val statusLabel = when (status) {
            HopMediaCardStatus.PLAYING -> "● PLAYING"
            HopMediaCardStatus.PAUSED -> "❚❚ PAUSED"
            HopMediaCardStatus.LOADED -> "◎ LOADED"
            HopMediaCardStatus.SLEEVED -> "SLEEVED"
            HopMediaCardStatus.CASED -> "CASED"
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF140F0B))
                .border(1.dp, statusColor.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(statusLabel, maxLines = 1, style = TextStyle(color = statusColor, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold))
        }
        // Uniform Playback Controls right inside Full-Screen Showcase!
        val playLabel = when {
            isPlaying && deckMode == HopDeckMode.VINYL -> "■ Stop"
            isPlaying -> "❚❚ Pause"
            else -> "▶ Play"
        }
        ShowcaseRailButton(playLabel, active = isPlaying, modifier = Modifier.fillMaxWidth(), onClick = onPlayToggle)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ShowcaseRailButton("◀ Prev", active = false, modifier = Modifier.weight(1f), onClick = onPrevAlbum)
            ShowcaseRailButton("Next ▶", active = false, modifier = Modifier.weight(1f), onClick = onNextAlbum)
        }
        // Uniform Mode & 3D Inspection Controls: instant VU Meters ↔ Media Art toggle!
        ShowcaseRailButton(if (showingVu) "▣ Media Art" else "▮▮ VU Meters", active = showingVu, modifier = Modifier.fillMaxWidth(), onClick = onToggleVu)
        ShowcaseRailButton(if (isOutOnDeck) "⏏ Unload" else "◎ Load", active = isOutOnDeck, modifier = Modifier.fillMaxWidth(), onClick = if (isOutOnDeck) onUnload else onLoad)
        if (!showingVu) {
            ShowcaseRailButton(mediaLabel, active = inspectMedia, modifier = Modifier.fillMaxWidth(), onClick = onToggleMedia)
            ShowcaseRailButton(if (showcaseSpin) "✦ Stop Spin" else "✦ Showcase", active = showcaseSpin, modifier = Modifier.fillMaxWidth(), onClick = onToggleShowcase)
            ShowcaseRailButton(if (flipped) "↻ Front" else "↻ Flip 3D", active = !showcaseSpin && flipped, modifier = Modifier.fillMaxWidth(), onClick = onFlip)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(top = 2.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            BasicText(
                album.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = ShowcaseGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            BasicText(
                "$albumNumber / $albumCount · ${album.tracks.size} tracks",
                maxLines = 2,
                style = TextStyle(color = ShowcaseGoldDim, fontSize = 9.5.sp),
            )
        }
    }
}

@Composable
private fun ShowcaseRailButton(
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    HopBrassButton(
        text = text,
        active = active,
        height = 34.dp,
        modifier = modifier,
        fillWidth = true,
        onClick = onClick,
    )
}

@Composable
private fun HopShowcaseStage(
    modifier: Modifier,
    album: HopAlbum,
    deckMode: HopDeckMode,
    art: HopArt,
    resolved: HopResolvedArt,
    tapeShellStyle: HopTapeShellStyle,
    inspectMedia: Boolean,
    showcaseSpin: Boolean,
    showcaseTier: HopShowcaseTier = HopShowcaseTier.FULL_SPOTLIGHT,
    getRotY: () -> Float,
    isBackNow: () -> Boolean,
    getBobPx: () -> Float,
    getTiltX: () -> Float,
    onDragStart: () -> Unit,
    onDragTilt: (Float) -> Unit,
    onCommitFlip: () -> Unit,
    onCancelTilt: () -> Unit,
) {
    val coverAspect = when {
        inspectMedia && (deckMode == HopDeckMode.VINYL || deckMode == HopDeckMode.CD) -> 1f
        inspectMedia && deckMode == HopDeckMode.TAPE -> 294f / 180f
        deckMode == HopDeckMode.VINYL -> 1f
        deckMode == HopDeckMode.CD -> 238f / 204f
        else -> 279f / 148f
    }
    val isRoundDisc = inspectMedia && (deckMode == HopDeckMode.VINYL || deckMode == HopDeckMode.CD)
    // Authentic sharp-cornered jacket/case geometry avoids HWUI 3D-perspective rounded-rect CPU path tessellation
    // spikes near 90°/270° (`RenderThread` 100% -> <20%, p99 650ms -> ~6ms!).
    val itemShape = if (isRoundDisc) CircleShape else RectangleShape
    val discSize = Modifier.layout { measurable, constraints ->
        val side = (minOf(constraints.maxWidth, constraints.maxHeight) * if (showcaseSpin) .85f else .92f)
            .toInt().coerceAtLeast(1)
        val disc = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(side, side))
        layout(side, side) { disc.place(0, 0) }
    }
    val vinyl = inspectMedia && deckMode == HopDeckMode.VINYL
    val view = remember(album.key, vinyl) { VinylInspection() }
    val gestures = if (vinyl) Modifier.inspectPressedDisc(view) else Modifier
            .pointerInput(album.key) {
                var accum = 0f
                detectHorizontalDragGestures(
                    onDragStart = { accum = 0f; onDragStart() },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        accum += dragAmount
                        onDragTilt((accum / 6f).coerceIn(-38f, 38f))
                    },
                    onDragEnd = { if (abs(accum) > 60f) onCommitFlip() else onCancelTilt() },
                    onDragCancel = onCancelTilt,
                )
            }
    Box(
        modifier.then(if (vinyl) Modifier.clipToBounds() else Modifier)
            .then(gestures)
            .clickable(onClick = onCommitFlip),
        contentAlignment = Alignment.Center,
    ) {
        // 1. Pedestal floor glow & dynamic cast shadow strictly UNDERNEATH the spinning collectible
        if (showcaseSpin && showcaseTier == HopShowcaseTier.FULL_SPOTLIGHT) {
            HopShowcasePedestalFloor(getRotY = getRotY, getBobPx = getBobPx, modifier = Modifier.fillMaxSize())
        }
        if (vinyl) {
            // The narrow pressed edge is a second, offset layer behind both faces.
            Box(
                discSize
                    .graphicsLayer {
                        val pose = view.pose
                        val pitch = pose.pitch + if (showcaseSpin) getTiltX() else 0f
                        val angle = safeShowcaseRotationY(getRotY() + pose.yaw)
                        val depth = size.width * .009f * pose.zoom
                        translationX = pose.pan.x * size.width + depth * abs(sin(Math.toRadians(angle.toDouble()))).toFloat()
                        translationY = pose.pan.y * size.height + (if (showcaseSpin) getBobPx() else 0f) +
                            depth * abs(sin(Math.toRadians(pitch.toDouble()))).toFloat()
                        rotationX = pitch
                        rotationY = angle
                        scaleX = pose.zoom
                        scaleY = pose.zoom
                        cameraDistance = 22f * density
                    }.background(Brush.verticalGradient(listOf(Color(0xFF141316), Color(0xFF77767A), Color.Black)), CircleShape),
            )
        }
        // 2. Pure hardware-quad 3D spinning Album / CD / Cassette (`HOP-PERF-001` & `HOP-PERF-006`):
        //    zero perspective rounded-rect clip tessellation and singularity clamping around 90° / 270°.
        Box(
            (if (vinyl) discSize else Modifier
                .fillMaxHeight(if (showcaseSpin) 0.80f else 0.94f)
                .aspectRatio(coverAspect, matchHeightConstraintsFirst = true))
                .graphicsLayer {
                    val pose = view.pose
                    translationX = pose.pan.x * size.width
                    translationY = pose.pan.y * size.height + if (showcaseSpin) getBobPx() else 0f
                    scaleX = pose.zoom
                    scaleY = pose.zoom
                    rotationX = pose.pitch + if (showcaseSpin) getTiltX() else 0f
                    rotationY = safeShowcaseRotationY(getRotY() + pose.yaw)
                    cameraDistance = 22f * density
                }
                .then(if (isRoundDisc) Modifier.clip(itemShape) else Modifier)
                .background(if (isRoundDisc) Color.Transparent else Color(0xFF140F0B))
                .then(
                    if (isRoundDisc) Modifier
                    else Modifier.border(if (showcaseSpin) 2.dp else 1.5.dp, ShowcaseGold.copy(alpha = if (showcaseSpin) 0.92f else 0.72f), RectangleShape),
                ),
        ) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    rotationZ = view.pose.twist
                    alpha = if (vinyl) {
                        if (cos(Math.toRadians((getRotY() + view.pose.yaw).toDouble())) < 0) 0f else 1f
                    } else if (isBackNow()) 0f else 1f
                },
            ) {
                // Static hardware layer caches cover/vector face ONCE into a GPU texture so 3D rotation
                // renders as a single 2-triangle GPU quad with ZERO per-frame glyph/path CPU re-rasterization!
                Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                    if (inspectMedia) {
                        HopShowcasePhysicalMediaFace(album, deckMode, art, resolved, tapeShellStyle, isSideB = false)
                    } else {
                        HopFullscreenFrontFace(album, deckMode, art, resolved)
                    }
                }
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    rotationY = 180f
                    rotationZ = -view.pose.twist
                    alpha = if (vinyl) {
                        if (cos(Math.toRadians((getRotY() + view.pose.yaw).toDouble())) < 0) 1f else 0f
                    } else if (isBackNow()) 1f else 0f
                },
            ) {
                // Static hardware layer caches back-cover tracklist glyphs ONCE (fixes 100% RenderThread / GL atlas thrash!).
                Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                    if (inspectMedia) {
                        HopShowcasePhysicalMediaFace(album, deckMode, art, resolved, tapeShellStyle, isSideB = true)
                    } else {
                        HopFullscreenBackFace(album, deckMode, art, resolved)
                    }
                }
            }
            if (vinyl) {
                Canvas(Modifier.fillMaxSize()) {
                    drawVinylInspectionLight(
                        getRotY() + view.pose.yaw,
                        view.pose.pitch + if (showcaseSpin) getTiltX() else 0f,
                    )
                }
            } else HopShowcaseSurfaceReflections(
                getRotY = getRotY,
                deckMode = deckMode,
                showcaseActive = showcaseSpin,
                modifier = Modifier.fillMaxSize(),
                isRoundDisc = isRoundDisc,
            )
        }
        // 3. Volumetric overhead museum spotlight washing DOWN ON TOP OF the spinning collectible!
        if (showcaseSpin && showcaseTier == HopShowcaseTier.FULL_SPOTLIGHT) {
            HopShowcaseOverheadLightVeil(modifier = Modifier.fillMaxSize())
        }
        if (vinyl) {
            Row(Modifier.align(Alignment.BottomStart), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CratePill("Zoom +", active = false) {
                    view.pose = view.pose.adjust(Offset.Zero, 1.4f, 0f, true)
                }
                CratePill("Reset view", active = false) { view.pose = VinylPose() }
            }
        }
    }
}

@Composable
private fun HopShowcasePedestalFloor(
    getRotY: () -> Float,
    getBobPx: () -> Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val rad = Math.toRadians(getRotY().toDouble())
        val bobPx = getBobPx()
        val faceWidthFrac = abs(cos(rad)).toFloat().coerceIn(0.14f, 1f)
        val cx = size.width * 0.5f
        val floorY = size.height * 0.925f
        val poolW = size.width * 0.62f
        val poolH = size.height * 0.13f
        drawOval(
            Brush.radialGradient(
                listOf(Color(0x62F8D98E), Color(0x24E3C16F), Color.Transparent),
                center = Offset(cx, floorY),
                radius = poolW * 0.52f,
            ),
            topLeft = Offset(cx - poolW * 0.5f, floorY - poolH * 0.5f),
            size = Size(poolW, poolH),
        )
        val reflW = size.width * (0.12f + 0.44f * faceWidthFrac)
        val reflH = size.height * (0.042f - bobPx * 0.0008f).coerceIn(0.025f, 0.055f)
        drawOval(
            Brush.radialGradient(
                listOf(Color.Black.copy(alpha = 0.58f), Color.Black.copy(alpha = 0.22f), Color.Transparent),
                center = Offset(cx, floorY),
                radius = reflW * 0.52f,
            ),
            topLeft = Offset(cx - reflW * 0.5f, floorY - reflH * 0.5f),
            size = Size(reflW, reflH),
        )
        val glintX = cx + sin(rad).toFloat() * reflW * 0.28f
        drawOval(
            Brush.radialGradient(
                listOf(Color(0x55FFF2CC), Color.Transparent),
                center = Offset(glintX, floorY + reflH * 0.18f),
                radius = reflW * 0.22f,
            ),
            topLeft = Offset(glintX - reflW * 0.22f, floorY - reflH * 0.15f),
            size = Size(reflW * 0.44f, reflH * 0.65f),
        )
    }
}

/**
 * Clamps continuous 3D rotation angles away from the near-singular `90° / 270°` perspective homography band
 * (`87.5°..92.5°` mod 180°) so HWUI/Skia never stalls or drops frames during repeated 360° Showcase spins
 * (`HOP-PERF-001`, `HOP-PERF-006`).
 */
internal fun safeShowcaseRotationY(rawDeg: Float): Float {
    if (!rawDeg.isFinite()) return 0f
    val mod180 = ((rawDeg % 180f) + 180f) % 180f
    return when {
        mod180 in 87.5f..90f -> rawDeg - (mod180 - 87.5f)
        mod180 in 90f..92.5f -> rawDeg + (92.5f - mod180)
        else -> rawDeg
    }
}

/** Soft translucent overhead gallery spotlight cone cached in drawWithCache (`HOP-PERF-002`: zero per-frame Brush allocations). */
@Composable
private fun HopShowcaseOverheadLightVeil(modifier: Modifier = Modifier) {
    Box(
        modifier
            .graphicsLayer { }
            .drawWithCache {
                val cx = size.width * 0.5f
                val beamBrush = Brush.radialGradient(
                    0.00f to Color(0x46FFF2C8),
                    0.30f to Color(0x22F4D484),
                    0.68f to Color(0x0AE3C16F),
                    1.00f to Color.Transparent,
                    center = Offset(cx, size.height * 0.04f),
                    radius = size.height * 0.72f,
                )
                val lampBrush = Brush.radialGradient(
                    listOf(Color(0x78FFF7DC), Color(0x28F2CF7D), Color.Transparent),
                    center = Offset(cx, 0f),
                    radius = size.width * 0.24f,
                )
                onDrawBehind {
                    drawOval(
                        beamBrush,
                        topLeft = Offset(cx - size.width * 0.46f, -size.height * 0.14f),
                        size = Size(size.width * 0.92f, size.height * 1.02f),
                    )
                    drawCircle(lampBrush, radius = size.width * 0.24f, center = Offset(cx, 0f))
                }
            },
    )
}

@Composable
private fun HopShowcaseSurfaceReflections(
    getRotY: () -> Float,
    deckMode: HopDeckMode,
    showcaseActive: Boolean,
    modifier: Modifier = Modifier,
    isRoundDisc: Boolean = false,
) {
    // Material specular intensity: acrylic CD/cassette cases have crisp glass streaks; vinyl jackets have warm satin sheen
    val isAcrylic = deckMode == HopDeckMode.CD || deckMode == HopDeckMode.TAPE
    val peakBoost = if (showcaseActive) 1f else 0.62f
    Canvas(modifier) {
        val rad = Math.toRadians(getRotY().toDouble())
        val sinA = sin(rad).toFloat()
        val cosA = abs(cos(rad)).toFloat()
        val fresnel = (1f - cosA).coerceIn(0f, 1f)
        val w = size.width
        val h = size.height
        // 1. Sweeping diagonal overhead gallery key-light reflection band (travels smoothly across the media as it spins!)
        val sweepCx = w * (0.50f + sinA * 0.72f)
        val bandHalfW = w * (if (isAcrylic) 0.22f else 0.34f)
        val bandAlpha = (0.14f + 0.34f * abs(sinA) + 0.14f * fresnel) * peakBoost * (if (isAcrylic) 1.25f else 0.92f)
        drawRect(
            Brush.linearGradient(
                0.00f to Color.Transparent,
                0.35f to Color(0xFFFFF4D8).copy(alpha = (bandAlpha * 0.45f).coerceIn(0f, 0.45f)),
                0.50f to Color.White.copy(alpha = bandAlpha.coerceIn(0f, 0.56f)),
                0.65f to Color(0xFFFFEAB8).copy(alpha = (bandAlpha * 0.35f).coerceIn(0f, 0.38f)),
                1.00f to Color.Transparent,
                start = Offset(sweepCx - bandHalfW, 0f),
                end = Offset(sweepCx + bandHalfW * 0.65f, h),
            ),
        )
        if (isAcrylic) {
            val streakCx = w * (0.50f + sinA * 0.88f + 0.18f)
            val streakW = w * 0.065f
            val streakAlpha = (0.18f + 0.32f * abs(sinA)) * peakBoost
            drawRect(
                Brush.linearGradient(
                    0.00f to Color.Transparent,
                    0.50f to Color.White.copy(alpha = streakAlpha.coerceIn(0f, 0.52f)),
                    1.00f to Color.Transparent,
                    start = Offset(streakCx - streakW, 0f),
                    end = Offset(streakCx + streakW * 0.8f, h),
                ),
            )
        }
        val shadowSide = if (sinA >= 0f) 0f else w
        val lightSide = if (sinA >= 0f) w else 0f
        drawRect(
            Brush.horizontalGradient(
                listOf(
                    Color.Black.copy(alpha = (0.28f * fresnel).coerceIn(0f, 0.34f)),
                    Color.Transparent,
                    Color(0xFFFFF0C8).copy(alpha = (0.22f * fresnel * peakBoost).coerceIn(0f, 0.28f)),
                ),
                startX = shadowSide,
                endX = lightSide,
            ),
        )
        if (isRoundDisc) {
            drawCircle(
                Brush.linearGradient(
                    listOf(Color(0xFFFFF5D8).copy(alpha = (0.25f + 0.45f * fresnel) * peakBoost), Color.Transparent, Color.White.copy(alpha = 0.28f * peakBoost)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h),
                ),
                radius = minOf(w, h) * 0.494f,
                center = Offset(w * 0.5f, h * 0.5f),
                style = Stroke(width = 2.6f),
            )
        } else {
            val rimX = if (sinA >= 0f) w - 2f else 2f
            drawLine(
                Color(0xFFFFF5D8).copy(alpha = (0.25f + 0.55f * fresnel) * peakBoost),
                start = Offset(rimX, h * 0.04f),
                end = Offset(rimX, h * 0.96f),
                strokeWidth = if (isAcrylic) 3.2f else 2.2f,
            )
            drawLine(
                Color(0xFFFFF2C8).copy(alpha = 0.42f * peakBoost),
                start = Offset(w * 0.08f, 1.5f),
                end = Offset(w * 0.92f, 1.5f),
                strokeWidth = 2.4f,
            )
        }
    }
}

/** Renders the bare physical 12-inch Vinyl LP (Side A/B), 120mm Compact Disc (Label/Rainbow Data), or 1980s Cassette (Side A/B). */
@Composable
private fun HopShowcasePhysicalMediaFace(
    album: HopAlbum,
    deckMode: HopDeckMode,
    art: HopArt,
    resolved: HopResolvedArt,
    tapeShellStyle: HopTapeShellStyle,
    isSideB: Boolean,
) {
    val cover = resolved.frontDetail ?: resolved.frontThumb
    when (deckMode) {
        HopDeckMode.VINYL -> {
            val sideTracks = if (isSideB && album.sideB.isNotEmpty()) album.sideB else album.sideA
            val shape = art.manifest.lp
            val bands = remember(sideTracks, shape) {
                GrooveBand.compute(shape, false, 0.0, 0, sideTracks.size, sideTracks.map { it.durationSeconds })
            }
            val realLabel = resolved.vinylLabel(isSideB)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Image(HopVinylSurface.pressed, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Canvas(Modifier.fillMaxSize()) {
                    drawTrackBreaks(bands, shape, center, size.minDimension * .5f)
                }
                if (realLabel != null) {
                    // Authentic verified circular vinyl center paper label with punched center spindle hole!
                    Box(
                        Modifier
                            .fillMaxSize(0.365f)
                            .clip(CircleShape)
                            .border(1.5.dp, Color(0xFF1A1510), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(realLabel, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(
                            Modifier
                                .width(16.dp)
                                .aspectRatio(1f)
                                .clip(CircleShape)
                                .background(Color(0xFF0A0806))
                                .border(1.dp, Color(0xFF555048), CircleShape),
                        )
                    }
                } else {
                    val measurer = rememberTextMeasurer()
                    Canvas(Modifier.fillMaxSize(.355f)) {
                        val r = size.minDimension * .5f
                        drawCircle(Brush.radialGradient(listOf(Color(0xFFC94432), Color(0xFF9C291C))), r)
                        drawCircle(ShowcaseGold, r * .96f, style = Stroke(r * .019f))
                        drawCircle(Color(0xFF0A0806), r * .095f)
                        drawCircle(Color(0xFF555048), r * .095f, style = Stroke(r * .013f))
                        drawPaperText(measurer, "GoldenAge Records", center, r, -.48f, .137f, ShowcaseCream)
                        drawPaperText(measurer, if (isSideB) "33⅓ RPM · SIDE B" else "33⅓ RPM · SIDE A",
                            center, r, -.25f, .117f, ShowcaseGold)
                        drawPaperText(measurer, album.title, center, r, .41f, .132f, ShowcaseCream, lines = 2)
                    }
                }
            }
        }
        HopDeckMode.CD -> {
            val discBmp = art.sprite(if (isSideB) "cd-player/cd-disc-rainbow.webp" else "cd-player/cd-disc-label.webp")
            val cdFace = resolved.cdDiscArt ?: resolved.cdFrontDetail ?: cover
            val hasRealDiscScan = resolved.cdDiscArt != null
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!isSideB && cdFace != null) {
                    Image(cdFace, contentDescription = album.title, Modifier.fillMaxSize(if (hasRealDiscScan) 0.99f else 0.96f).clip(CircleShape), contentScale = ContentScale.Crop)
                    // Translucent metallic polycarbonate edge + clear clamping hub ring over silkscreened disc face
                    Canvas(Modifier.fillMaxSize()) {
                        val r = minOf(size.width, size.height) * 0.5f
                        val c = Offset(size.width * 0.5f, size.height * 0.5f)
                        drawCircle(Color(0xFF14110E), r * 0.145f, c)
                        drawCircle(Color(0xFFD8D0C0).copy(alpha = if (hasRealDiscScan) 0.36f else 0.72f), r * 0.27f, c, style = Stroke(width = r * 0.06f))
                        drawCircle(Color.White.copy(alpha = 0.55f), r * 0.98f, c, style = Stroke(width = 3.2f))
                    }
                } else if (discBmp != null) {
                    Image(discBmp, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        HopDeckMode.TAPE -> {
            val shell = art.sprite(tapeShellStyle.spriteName)
            val realTapeArt = if (isSideB) resolved.cassetteArtB ?: resolved.cassetteArtA else resolved.cassetteArtA
            Box(Modifier.fillMaxSize().background(Color(0xFF120E0B)), contentAlignment = Alignment.Center) {
                if (realTapeArt != null) {
                    Image(realTapeArt, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    // Dark recessed magnetic oxide tape packs + twin brushed-gold mini reel flanges visible behind cassette window!
                    Canvas(Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val lh = Offset(w * 0.285f, h * 0.485f)
                        val rh = Offset(w * 0.715f, h * 0.485f)
                        val leftR = w * (if (isSideB) 0.105f else 0.155f)
                        val rightR = w * (if (isSideB) 0.155f else 0.105f)
                        drawCircle(Color(0xFF3E2416), leftR, lh)
                        drawCircle(Color(0xFF3E2416), rightR, rh)
                        if (tapeShellStyle == HopTapeShellStyle.REEL_GOLD) {
                            drawCircle(ShowcaseGold.copy(alpha = 0.85f), w * 0.165f, lh, style = Stroke(width = w * 0.022f))
                            drawCircle(ShowcaseGold.copy(alpha = 0.85f), w * 0.165f, rh, style = Stroke(width = w * 0.022f))
                        }
                        drawCircle(Color(0xFFE7DFCE), w * 0.068f, lh, style = Stroke(width = w * 0.024f))
                        drawCircle(Color(0xFFE7DFCE), w * 0.068f, rh, style = Stroke(width = w * 0.024f))
                    }
                    if (shell != null) {
                        Image(shell, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    }
                    BasicText(
                        "${if (isSideB) "SIDE B" else "SIDE A"}  ·  ${album.title}",
                        Modifier.align(Alignment.TopCenter).padding(top = 42.dp, start = 48.dp, end = 48.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = Color(0xFF282018), fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                    )
                }
            }
        }
    }
}

@Composable
private fun HopFullscreenFrontFace(
    album: HopAlbum,
    deckMode: HopDeckMode,
    art: HopArt,
    resolved: HopResolvedArt,
) {
    val cover = resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-1.webp")
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (deckMode) {
            HopDeckMode.VINYL -> {
                if (cover != null) {
                    Image(cover, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            HopDeckMode.CD -> {
                val cdFront = resolved.cdFrontDetail ?: cover
                art.sprite("cd-player/cd-jewel-closed.webp")?.let { jc ->
                    Image(jc, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                if (cdFront != null) {
                    Box(Modifier.fillMaxSize().padding(start = 42.dp, top = 8.dp, end = 10.dp, bottom = 8.dp).clip(RoundedCornerShape(3.dp))) {
                        Image(cdFront, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
            HopDeckMode.TAPE -> {
                val tapeFront = resolved.cassetteCaseFront ?: cover
                art.sprite("tape-player/cassette-case-closed.webp")?.let { tc ->
                    Image(tc, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                if (tapeFront != null) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp).clip(RoundedCornerShape(4.dp))) {
                        Image(tapeFront, contentDescription = album.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
        }
    }
}

@Composable
private fun HopFullscreenBackFace(
    album: HopAlbum,
    deckMode: HopDeckMode,
    art: HopArt,
    resolved: HopResolvedArt,
) {
    val backArt = when (deckMode) {
        HopDeckMode.CD -> resolved.cdBackDetail ?: resolved.backDetail
        HopDeckMode.TAPE -> resolved.cassetteCaseBack ?: resolved.backDetail
        HopDeckMode.VINYL -> resolved.backDetail
    }
    val cover = when (deckMode) {
        HopDeckMode.CD -> resolved.cdFrontDetail ?: resolved.frontDetail ?: resolved.frontThumb
        HopDeckMode.TAPE -> resolved.cassetteCaseFront ?: resolved.frontDetail ?: resolved.frontThumb
        HopDeckMode.VINYL -> resolved.frontDetail ?: resolved.frontThumb
    } ?: art.sprite("sleeve-goldenage-1.webp")
    when {
        deckMode == HopDeckMode.VINYL && backArt != null -> {
            Image(backArt, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        deckMode == HopDeckMode.CD && backArt != null -> {
            Box(Modifier.fillMaxSize().background(Color(0xFF141210)).padding(8.dp)) {
                Image(backArt, contentDescription = null, Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)), contentScale = ContentScale.Crop)
            }
        }
        deckMode == HopDeckMode.TAPE && resolved.cassetteCaseBack != null -> {
            Box(Modifier.fillMaxSize()) {
                art.sprite("tape-player/cassette-case-closed.webp")?.let { tc ->
                    Image(tc, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp).clip(RoundedCornerShape(4.dp))) {
                    Image(resolved.cassetteCaseBack, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        deckMode == HopDeckMode.TAPE -> {
            Box(Modifier.fillMaxSize()) {
                art.sprite("tape-player/cassette-jcard.webp")?.let { jc ->
                    Image(jc, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.weight(0.9f).fillMaxHeight()) {
                        if (cover != null) {
                            Image(cover, contentDescription = null, Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)), contentScale = ContentScale.Crop)
                        }
                    }
                    Column(Modifier.weight(1.1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        BasicText("SIDE A", style = TextStyle(color = Color(0xFF3A2918), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold))
                        album.sideA.forEachIndexed { idx, tr ->
                            BasicText("${idx + 1}. ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Color(0xFF221810), fontSize = 11.sp))
                        }
                    }
                    Column(Modifier.weight(1.0f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        BasicText("SIDE B", style = TextStyle(color = Color(0xFF3A2918), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold))
                        album.sideB.forEachIndexed { idx, tr ->
                            BasicText("${idx + 1}. ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Color(0xFF221810), fontSize = 11.sp))
                        }
                    }
                }
            }
        }
        else -> {
            // Back sleeve / open CD back inlay with authentic printed tracklist (Side A / Side B or Red Book 1..N)
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF2A2118), Color(0xFF16110D))))
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BasicText(
                    album.title,
                    style = TextStyle(color = ShowcaseGold, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                BasicText(
                    resolved.sourceLabel,
                    style = TextStyle(color = ShowcaseGoldDim, fontSize = 10.5.sp),
                )
                if (deckMode == HopDeckMode.CD) {
                    BasicText("COMPACT DISC · DIGITAL AUDIO", style = TextStyle(color = ShowcaseGold, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp))
                    album.tracks.forEachIndexed { idx, tr ->
                        BasicText("${(idx + 1).toString().padStart(2, '0')}.  ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = ShowcaseCream, fontSize = 12.5.sp))
                    }
                } else {
                    BasicText("SIDE A", style = TextStyle(color = ShowcaseGold, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp))
                    album.sideA.forEachIndexed { idx, tr ->
                        BasicText("${idx + 1}.  ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = ShowcaseCream, fontSize = 12.5.sp))
                    }
                    if (album.sideB.isNotEmpty()) {
                        BasicText("SIDE B", Modifier.padding(top = 6.dp), style = TextStyle(color = ShowcaseGold, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp))
                        album.sideB.forEachIndexed { idx, tr ->
                            BasicText("${idx + 1}.  ${tr.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = ShowcaseCream, fontSize = 12.5.sp))
                        }
                    }
                }
            }
        }
    }
}
