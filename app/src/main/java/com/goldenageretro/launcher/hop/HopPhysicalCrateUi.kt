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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.withSave
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val BinWalnutDark = Color(0xFF281A10)
private val BinWalnutMid = Color(0xFF452C1B)
private val BinWalnutLight = Color(0xFF6B4429)
private val BinGold = Color(0xFFE3C16F)
private val BinCream = Color(0xFFF3E7D1)
private val BinCard = Color(0xFF241B14)
private val BinBorder = Color(0xFF5C462A)
private val BinCardboard = Color(0xFF211C17)
private val BinSpinePaper = Color(0xFFE6DAC3)

private val CrateCamera = Camera()
private val CrateMatrix = Matrix()

/**
 * Interactive physical 3D Record Crate, rigid cardboard sleeve inspector (`0° Front -> 90° Spine -> 180° Back`),
 * world-anchored AGSL listening-room lamp reflection, and right-side vinyl disc extraction with exact sleeve-mouth
 * occlusion. Browsing, tipping, inspecting, and flipping NEVER alter playback until explicit Load (`HOP-AUD-001`).
 */
@Composable
internal fun HopPhysicalCrateView(
    albums: List<HopAlbum>,
    art: HopArt?,
    onOpenAlbumDetail: (String) -> Unit,
    onLoadAlbumToTurntable: (HopAlbum) -> Unit,
    onInspectingChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val controller = remember { HopCratePhysicsController(albums.map { it.key }) }
    val resolvedMap = remember { mutableStateMapOf<String, HopResolvedArt>() }
    var frameTick by remember { mutableLongStateOf(0L) }
    var uiRevision by remember { mutableIntStateOf(0) }

    LaunchedEffect(albums) {
        controller.syncAlbums(albums.map { it.key })
        uiRevision++
    }

    val activeAlbum = albums.getOrNull(controller.selectedIndex)
    val activeArt = activeAlbum?.let { resolvedMap[it.key] }
    val inspecting = controller.mode != HopCrateMode.BROWSING

    LaunchedEffect(inspecting) { onInspectingChanged(inspecting) }
    DisposableEffect(Unit) { onDispose { onInspectingChanged(false) } }

    // Bounded window prefetch + eviction: keep at most active album + visible neighbors in memory (`HOP-DATA-003`).
    LaunchedEffect(albums, controller.selectedIndex, artVer) {
        val start = (controller.selectedIndex - 1).coerceAtLeast(0)
        val end = (controller.selectedIndex + HopPhysicalGeometry.MAX_VISIBLE_SLEEVES).coerceAtMost(albums.size)
        val keepStart = (controller.selectedIndex - 4).coerceAtLeast(0)
        val keepEnd = (controller.selectedIndex + HopPhysicalGeometry.MAX_VISIBLE_SLEEVES + 4).coerceAtMost(albums.size)
        val keepKeys = HashSet<String>((keepEnd - keepStart).coerceAtLeast(0))
        for (i in keepStart until keepEnd) keepKeys.add(albums[i].key)
        resolvedMap.keys.toList().forEach { k -> if (k !in keepKeys) resolvedMap.remove(k) }
        for (i in start until end) {
            val album = albums[i]
            resolvedMap[album.key] = repo.resolveLocalFirst(context, album, detail = i == controller.selectedIndex)
            if (i <= controller.selectedIndex + 2) {
                repo.requestOnlineEnrichment(context, album)
            }
        }
    }

    // Monotonic physics stepper: runs smoothly during active springs/transitions and rests idle when settled (`HOP-PERF-001`).
    LaunchedEffect(controller) {
        var lastNs = 0L
        while (true) {
            var active = false
            withFrameNanos { now ->
                val dt = if (lastNs == 0L) (1f / 60f) else ((now - lastNs) / 1e9f).coerceIn(0f, 0.05f)
                lastNs = now
                active = controller.step(dt)
                if (active || controller.dragActive) frameTick = now
            }
            if (!active && !controller.dragActive) {
                lastNs = 0L
                delay(32L)
            }
        }
    }

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HopPhysicalCrateStageBox(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            albums = albums,
            activeAlbum = activeAlbum,
            activeArt = activeArt,
            controller = controller,
            resolvedMap = resolvedMap,
            art = art,
            measurer = measurer,
            frameTick = frameTick,
            uiRevision = uiRevision,
            inspecting = inspecting,
            onLoadAlbumToTurntable = onLoadAlbumToTurntable,
            onTick = { frameTick++ },
            onRevision = { uiRevision++ },
            onHaptic = { HapticFeedbackEngine.emit(view, context, it) },
        )
        if (!inspecting) {
            HopPhysicalCrateControlBar(
                activeAlbum = activeAlbum,
                activeArt = activeArt,
                controller = controller,
                inspecting = false,
                onOpenAlbumDetail = onOpenAlbumDetail,
                onLoadAlbumToTurntable = onLoadAlbumToTurntable,
                onMutated = {
                    uiRevision++
                    frameTick++
                },
                onHaptic = { HapticFeedbackEngine.emit(view, context, it) },
            )
        }
    }
}

@Composable
private fun HopPhysicalCrateStageBox(
    modifier: Modifier,
    albums: List<HopAlbum>,
    activeAlbum: HopAlbum?,
    activeArt: HopResolvedArt?,
    controller: HopCratePhysicsController,
    resolvedMap: Map<String, HopResolvedArt>,
    art: HopArt?,
    measurer: TextMeasurer,
    frameTick: Long,
    uiRevision: Int,
    inspecting: Boolean,
    onLoadAlbumToTurntable: (HopAlbum) -> Unit,
    onTick: () -> Unit,
    onRevision: () -> Unit,
    onHaptic: (HapticCue) -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.radialGradient(listOf(Color(0xFF2D2016), Color(0xFF120C08))))
            .border(1.dp, BinBorder, RoundedCornerShape(12.dp)),
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(albums, controller) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var totalDx = 0f
                        var totalDy = 0f
                        var lastVelX = 0f
                        var lastVelY = 0f
                        var moved = false
                        drag(down.id) { change ->
                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y
                            if (abs(totalDx) > 8f || abs(totalDy) > 8f) moved = true
                            change.consume()
                            if (controller.mode == HopCrateMode.BROWSING) {
                                val deltaDeg = (delta.y * 0.16f - delta.x * 0.10f)
                                lastVelY = deltaDeg * 45f
                                if (controller.dragBrowse(deltaDeg)) {
                                    onHaptic(HapticCue.HOP_GROOVE)
                                    onRevision()
                                }
                                onTick()
                            } else {
                                val orient = HopPhysicalGeometry.sleeveOrientation(controller.inspectYawDeg)
                                if (!orient.showingBack && controller.extractProgress > 0.05f) {
                                    controller.dragExtract(delta.x / (size.width * 0.34f).coerceAtLeast(1f))
                                } else {
                                    val dYaw = delta.x * 0.42f
                                    lastVelX = dYaw * 45f
                                    controller.dragInspectYaw(dYaw)
                                }
                                onTick()
                            }
                        }
                        if (!moved) {
                            if (controller.mode == HopCrateMode.BROWSING) {
                                if (controller.beginInspect()) {
                                    onHaptic(HapticCue.BUTTON_CLICK)
                                    onRevision()
                                }
                            } else {
                                controller.toggleFlipBack()
                                onHaptic(HapticCue.BUTTON_CLICK)
                                onRevision()
                            }
                        } else if (controller.mode == HopCrateMode.BROWSING) {
                            if (controller.releaseBrowse(lastVelY)) onHaptic(HapticCue.HOP_GROOVE)
                            onRevision()
                        } else {
                            if (controller.extractProgress > 0.05f && controller.extractProgress < 0.99f) {
                                controller.releaseExtract()
                            } else {
                                controller.releaseInspectYaw(lastVelX)
                            }
                            onRevision()
                        }
                        onTick()
                    }
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            @Suppress("UNUSED_EXPRESSION")
            uiRevision
            if (albums.isEmpty()) return@Canvas
            drawWalnutBinBackdrop(size, binFade = (1f - controller.liftProgress).coerceIn(0f, 1f))
            if (controller.liftProgress < 0.99f) {
                drawStackedCrateSleeves(
                    albums = albums,
                    controller = controller,
                    resolvedMap = resolvedMap,
                    art = art,
                    measurer = measurer,
                    fade = (1f - controller.liftProgress).coerceIn(0f, 1f),
                )
            }
            if (controller.liftProgress > 0.01f && activeAlbum != null) {
                drawInspectedRigidSleeve(
                    album = activeAlbum,
                    resolved = activeArt,
                    controller = controller,
                    art = art,
                    measurer = measurer,
                )
            }
        }

        @Suppress("UNUSED_EXPRESSION")
        frameTick
        @Suppress("UNUSED_EXPRESSION")
        uiRevision
        val orientNow = HopPhysicalGeometry.sleeveOrientation(controller.inspectYawDeg)
        val hintText = when {
            !inspecting -> "Drag jacket to flip crate · Tap to inspect"
            orientNow.showingBack -> "Back Cover · Tap or drag to flip to Front"
            controller.extractProgress > 0.25f -> "Disc extracted · Drop on Turntable when ready"
            else -> "Tap or drag sleeve to flip Front ↔ Back"
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xB8140E0A))
                .border(1.dp, BinBorder.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText(hintText, style = TextStyle(color = BinCream, fontSize = 10.5.sp))
        }

        if (inspecting && activeAlbum != null) {
            HopInspectFloatingSidebar(
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 14.dp),
                activeAlbum = activeAlbum,
                activeArt = activeArt,
                controller = controller,
                showingBack = orientNow.showingBack,
                onLoadAlbumToTurntable = onLoadAlbumToTurntable,
                onMutated = {
                    onRevision()
                    onTick()
                },
                onHaptic = onHaptic,
            )
        }
    }
}

@Composable
private fun HopInspectFloatingSidebar(
    modifier: Modifier,
    activeAlbum: HopAlbum,
    activeArt: HopResolvedArt?,
    controller: HopCratePhysicsController,
    showingBack: Boolean,
    onLoadAlbumToTurntable: (HopAlbum) -> Unit,
    onMutated: () -> Unit,
    onHaptic: (HapticCue) -> Unit,
) {
    val extracted = controller.extractTarget > 0.5f && !showingBack
    val nextMat = when (controller.materialProfile) {
        HopMaterialProfile.SEMI_GLOSS_JACKET -> HopMaterialProfile.GLOSS_LAMINATE
        HopMaterialProfile.GLOSS_LAMINATE -> HopMaterialProfile.CLEAR_PROTECTOR
        HopMaterialProfile.CLEAR_PROTECTOR -> HopMaterialProfile.UNCOATED_CARDBOARD
        else -> HopMaterialProfile.SEMI_GLOSS_JACKET
    }
    val matLabel = when (controller.materialProfile) {
        HopMaterialProfile.SEMI_GLOSS_JACKET -> "Finish: Semi-Gloss"
        HopMaterialProfile.GLOSS_LAMINATE -> "Finish: Gloss"
        HopMaterialProfile.CLEAR_PROTECTOR -> "Finish: Poly Sleeve"
        else -> "Finish: Matte"
    }
    Column(
        modifier
            .width(210.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xDD1A130D))
            .border(1.dp, BinBorder, RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                }
            }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            activeAlbum.title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = BinGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
        )
        val badge = HopCrate.formatBadgeText(activeArt?.provenance, activeAlbum)
        BasicText(
            listOf(activeAlbum.artist, badge, "${activeAlbum.tracks.size} tracks").filter(String::isNotBlank).joinToString(" · "),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = BinCream.copy(alpha = 0.85f), fontSize = 10.5.sp),
        )
        CratePill(if (showingBack) "Flip to Front" else "Flip to Back", active = showingBack) {
            controller.toggleFlipBack()
            onHaptic(HapticCue.BUTTON_CLICK)
            onMutated()
        }
        CratePill(if (extracted) "Return Disc" else "Slide Disc Out", active = extracted) {
            controller.toggleExtractDisc()
            onHaptic(HapticCue.BUTTON_CLICK)
            onMutated()
        }
        CratePill(matLabel, active = false) {
            controller.materialProfile = nextMat
            onMutated()
        }
        CratePill("Drop on Turntable", active = true) {
            if (controller.commitLoadToTurntable() != null) {
                onHaptic(HapticCue.BUTTON_CLICK)
                onLoadAlbumToTurntable(activeAlbum)
            }
            onMutated()
        }
        CratePill("Return to Crate", active = false) {
            controller.handleBack()
            onHaptic(HapticCue.BUTTON_CLICK)
            onMutated()
        }
    }
}

@Composable
private fun HopPhysicalCrateControlBar(
    activeAlbum: HopAlbum?,
    activeArt: HopResolvedArt?,
    controller: HopCratePhysicsController,
    inspecting: Boolean,
    onOpenAlbumDetail: (String) -> Unit,
    onLoadAlbumToTurntable: (HopAlbum) -> Unit,
    onMutated: () -> Unit,
    onHaptic: (HapticCue) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(BinCard)
            .border(1.dp, BinBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            BasicText(
                activeAlbum?.title ?: "Record Crate",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = BinGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            val badge = HopCrate.formatBadgeText(activeArt?.provenance, activeAlbum)
            val infoLine = listOf(
                activeAlbum?.artist.orEmpty(),
                badge,
                activeAlbum?.let { "${it.tracks.size} tracks" }.orEmpty(),
            ).filter(String::isNotBlank).joinToString(" · ")
            BasicText(
                infoLine,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = BinCream, fontSize = 11.sp),
            )
        }
        if (!inspecting) {
            CratePill("← Prev", active = false) {
                if (controller.stepBrowse(-1)) onHaptic(HapticCue.HOP_GROOVE)
                onMutated()
            }
            CratePill("Next →", active = false) {
                if (controller.stepBrowse(1)) onHaptic(HapticCue.HOP_GROOVE)
                onMutated()
            }
            CratePill("Inspect", active = true) {
                if (controller.beginInspect()) onHaptic(HapticCue.BUTTON_CLICK)
                onMutated()
            }
            if (activeAlbum != null) {
                CratePill("Tracks", active = false) { onOpenAlbumDetail(activeAlbum.key) }
                CratePill("Play", active = false) { onLoadAlbumToTurntable(activeAlbum) }
            }
        }
    }
}

private fun DrawScope.drawWalnutBinBackdrop(canvasSize: Size, binFade: Float = 1f) {
    val w = canvasSize.width
    val h = canvasSize.height
    // Warm listening-room glow from upper-left window / lamp.
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0x38FFE7BD), Color(0x14E3C16F), Color.Transparent),
            center = Offset(w * 0.24f, h * 0.14f),
            radius = w * 0.55f,
        ),
        radius = w * 0.55f,
        center = Offset(w * 0.24f, h * 0.14f),
    )
    if (binFade <= 0.02f) return
    // Lower wooden walnut crate floor & front rail lip (fades away cleanly when lifting sleeve out to inspect).
    val floorY = h * 0.84f
    drawRoundRect(
        Brush.verticalGradient(listOf(BinWalnutLight, BinWalnutMid, BinWalnutDark), floorY - 12f, h),
        topLeft = Offset(w * 0.12f, floorY - 8f),
        size = Size(w * 0.76f, h - floorY + 8f),
        cornerRadius = CornerRadius(12f, 12f),
        alpha = binFade,
    )
    drawLine(
        BinGold.copy(alpha = 0.35f * binFade),
        Offset(w * 0.14f, floorY - 6f),
        Offset(w * 0.86f, floorY - 6f),
        strokeWidth = 2f,
    )
}

private fun DrawScope.drawStackedCrateSleeves(
    albums: List<HopAlbum>,
    controller: HopCratePhysicsController,
    resolvedMap: Map<String, HopResolvedArt>,
    art: HopArt?,
    measurer: TextMeasurer,
    fade: Float,
) {
    val w = size.width
    val h = size.height
    val baseSize = minOf(w * 0.40f, h * 0.64f)
    val cx = w * 0.50f
    val floorY = h * 0.86f
    val visible = HopPhysicalGeometry.MAX_VISIBLE_SLEEVES.coerceAtMost(albums.size - controller.selectedIndex)

    // Render back-to-front so nearer jackets strictly occlude deeper jackets (`HOP-PHY-004`).
    for (depth in (visible - 1) downTo 0) {
        val albumIdx = controller.selectedIndex + depth
        val album = albums.getOrNull(albumIdx) ?: continue
        val resolved = resolvedMap[album.key]
        val cover = resolved?.frontDetail ?: resolved?.frontThumb
            ?: art?.sprite("sleeve-goldenage-${(albumIdx % 3) + 1}.webp")
        val (leanDeg, _) = HopPhysicalGeometry.neighborPose(depth, controller.tipAngleDeg)
        val depthScale = 1f - depth * 0.022f
        val sleeveSide = baseSize * depthScale
        val slotFloorY = floorY - depth * (h * 0.056f)
        val dimShade = (depth * 0.11f).coerceAtMost(0.52f)

        // Stable contact shadow resting right along the crate floor hinge.
        drawOval(
            Color.Black.copy(alpha = (0.36f - depth * 0.04f).coerceAtLeast(0.08f) * fade),
            topLeft = Offset(cx - sleeveSide * 0.52f, slotFloorY - 8f),
            size = Size(sleeveSide * 1.04f, 18f),
        )

        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.withSave {
                // Pivot strictly around the stationary bottom horizontal hinge line (`HOP-PHY-001`)!
                CrateCamera.save()
                CrateCamera.setLocation(0f, 0f, -24f)
                CrateCamera.rotateX(-leanDeg)
                CrateCamera.getMatrix(CrateMatrix)
                CrateCamera.restore()
                CrateMatrix.preTranslate(-sleeveSide * 0.5f, -sleeveSide)
                CrateMatrix.postTranslate(cx, slotFloorY)
                concat(CrateMatrix)

                drawJacketFrontContent(
                    cover = cover,
                    album = album,
                    sidePx = sleeveSide,
                    alpha = fade,
                    dimOverlay = dimShade,
                    pitchDeg = leanDeg,
                    yawDeg = 0f,
                    profile = controller.materialProfile,
                    measurer = measurer,
                )
                // Crisp top cardboard rim edge so stacked sleeves read like physical LP jackets in a crate.
                drawLine(
                    BinSpinePaper.copy(alpha = (0.45f - depth * 0.05f).coerceAtLeast(0.14f) * fade),
                    Offset(3f, 2f),
                    Offset(sleeveSide - 3f, 2f),
                    strokeWidth = 2.5f,
                )
            }
        }
    }

    // Front wooden crate lip rail overlapping the bottom 5% of the front jacket so records sit INSIDE the walnut bin.
    if (fade > 0.05f) {
        val lipTop = floorY - h * 0.045f
        drawRoundRect(
            Brush.verticalGradient(listOf(BinWalnutLight, BinWalnutMid, BinWalnutDark), lipTop, h),
            topLeft = Offset(w * 0.13f, lipTop),
            size = Size(w * 0.74f, h - lipTop),
            cornerRadius = CornerRadius(10f, 10f),
            alpha = fade,
        )
        drawLine(
            BinGold.copy(alpha = 0.45f * fade),
            Offset(w * 0.15f, lipTop + 1.5f),
            Offset(w * 0.85f, lipTop + 1.5f),
            strokeWidth = 2f,
        )
    }
}

private fun DrawScope.drawInspectedRigidSleeve(
    album: HopAlbum,
    resolved: HopResolvedArt?,
    controller: HopCratePhysicsController,
    art: HopArt?,
    measurer: TextMeasurer,
) {
    val w = size.width
    val h = size.height
    val lift = controller.liftProgress
    // Pulled-out album sleeve fills ~92% of the full stage height so front & back covers are large and crystal-clear.
    val sidePx = minOf(w * 0.56f, h * 0.92f) * (0.72f + 0.28f * lift)
    val extract = controller.extractProgress
    val orient = HopPhysicalGeometry.sleeveOrientation(controller.inspectYawDeg)
    // Center clearly to the left of the floating right-hand inspector sidebar; glide gently left as disc slides out.
    val baseCx = w * 0.41f
    val cx = baseCx - extract * sidePx * 0.18f
    val cy = h * (0.54f - 0.04f * lift)
    val cover = resolved?.frontDetail ?: resolved?.frontThumb ?: art?.sprite("sleeve-goldenage-1.webp")
    val backCover = resolved?.backDetail

    // Soft studio drop shadow floating beneath the lifted sleeve.
    drawOval(
        Brush.radialGradient(
            listOf(Color.Black.copy(alpha = 0.44f * lift), Color.Transparent),
            center = Offset(cx, cy + sidePx * 0.54f),
            radius = sidePx * 0.62f,
        ),
        topLeft = Offset(cx - sidePx * 0.60f, cy + sidePx * 0.46f),
        size = Size(sidePx * 1.20f, sidePx * 0.18f),
    )

    // 1. Sliding circular vinyl disc extracted out of the sleeve's right mouth (drawn BEHIND the sleeve front face
    //    so the portion still inside is cleanly occluded by the rigid cardboard jacket — `HOP-PHY-005`!).
    if (extract > 0.01f && !orient.showingBack) {
        val discRadius = sidePx * 0.475f
        val discCx = cx + extract * sidePx * 0.64f
        val discSprite = HopSprites.lpSpriteForTrackCount(album.sideA.size)
        val discBmp = art?.sprite(discSprite) ?: art?.sprite("vinyl-gloss-blank.webp") ?: art?.sprite("record-lp.webp")
        // Clip strictly to the right of the sleeve's inner left spine so the disc NEVER pokes out the spine!
        clipRect(left = cx - sidePx * 0.46f, top = 0f, right = w, bottom = h) {
            withTransform({ translate(discCx, cy) }) {
                if (discBmp != null) {
                    val r = discRadius.roundToInt()
                    drawImage(discBmp, IntOffset.Zero, IntSize(discBmp.width, discBmp.height), IntOffset(-r, -r), IntSize(r * 2, r * 2))
                }
                val lr = discRadius * 0.335f
                drawCircle(Color(0xFFC85A43), lr, Offset.Zero)
                drawCircle(Color(0xFFF4EBD6).copy(alpha = 0.55f), lr * 0.90f, Offset.Zero, style = Stroke(1.5f))
                drawCircle(Color(0xFF0B0A09), discRadius * 0.025f, Offset.Zero)
                // Soft inner sleeve-mouth cast shadow falling across the emerging vinyl edge.
                val mouthX = (cx + sidePx * 0.50f) - discCx
                if (mouthX > -discRadius && mouthX < discRadius) {
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent),
                            startX = mouthX,
                            endX = mouthX + sidePx * 0.14f,
                        ),
                        topLeft = Offset(mouthX, -discRadius),
                        size = Size(sidePx * 0.14f, discRadius * 2f),
                    )
                }
            }
        }
    }

    // 2. Rigid 3D cardboard jacket (front face, physical 90° spine strip, un-mirrored 180° back face!).
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.withSave {
            val equivYaw = if (orient.showingBack) controller.inspectYawDeg - 180f else controller.inspectYawDeg
            CrateCamera.save()
            CrateCamera.setLocation(0f, 0f, -28f)
            CrateCamera.rotateY(equivYaw)
            CrateCamera.getMatrix(CrateMatrix)
            CrateCamera.restore()
            CrateMatrix.preTranslate(-sidePx * 0.5f, -sidePx * 0.5f)
            CrateMatrix.postTranslate(cx, cy)

            // Physical cardboard spine edge rendered smoothly near grazing 90° so jacket never vanishes (`HOP-PHY-002`).
            if (orient.spineVisibility > 0.12f) {
                val spineW = (6f + 16f * orient.spineVisibility)
                drawRoundRect(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF3E352B), BinSpinePaper, Color(0xFF8B7A62)),
                        cx - spineW * 0.5f,
                        cx + spineW * 0.5f,
                    ),
                    topLeft = Offset(cx - spineW * 0.5f, cy - sidePx * 0.50f),
                    size = Size(spineW, sidePx),
                    cornerRadius = CornerRadius(3f, 3f),
                )
            }

            concat(CrateMatrix)
            if (orient.showingBack) {
                drawJacketBackContent(
                    backCover = backCover,
                    album = album,
                    resolved = resolved,
                    sidePx = sidePx,
                    yawDeg = controller.inspectYawDeg,
                    profile = controller.materialProfile,
                    measurer = measurer,
                )
            } else {
                drawJacketFrontContent(
                    cover = cover,
                    album = album,
                    sidePx = sidePx,
                    alpha = lift,
                    dimOverlay = 0f,
                    pitchDeg = 0f,
                    yawDeg = controller.inspectYawDeg,
                    profile = controller.materialProfile,
                    measurer = measurer,
                )
            }
        }
    }
}

private fun DrawScope.drawJacketFrontContent(
    cover: ImageBitmap?,
    album: HopAlbum,
    sidePx: Float,
    alpha: Float,
    dimOverlay: Float,
    pitchDeg: Float,
    yawDeg: Float,
    profile: HopMaterialProfile,
    measurer: TextMeasurer,
) {
    val sInt = sidePx.roundToInt().coerceAtLeast(1)
    drawRect(BinCardboard, size = Size(sidePx, sidePx), alpha = alpha)
    if (cover != null) {
        drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset.Zero, IntSize(sInt, sInt), alpha = alpha)
    }
    if (dimOverlay > 0.01f) {
        drawRect(Color.Black.copy(alpha = dimOverlay * alpha), size = Size(sidePx, sidePx))
    }
    // World-anchored AGSL listening-room lamp reflection (API 33+) / matched Fresnel fallback (API 30-32)!
    with(HopVinylShader) {
        drawJacketMaterialLighting(sidePx, sidePx, pitchDeg = pitchDeg, yawDeg = yawDeg, profile = profile)
    }
    // Crisp cardboard outer edge & right-side sleeve opening bevel.
    drawRect(BinGold.copy(alpha = 0.55f * alpha), size = Size(sidePx, sidePx), style = Stroke(2.2f))
    drawLine(Color.Black.copy(alpha = 0.45f * alpha), Offset(sidePx - 2f, 2f), Offset(sidePx - 2f, sidePx - 2f), strokeWidth = 3f)
    if (cover == null) {
        val style = TextStyle(color = BinGold, fontSize = (sidePx * 0.075f).toSp(), fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Serif, textAlign = TextAlign.Center)
        val w = (sidePx * 0.84f).roundToInt().coerceAtLeast(1)
        val m = measurer.measure(album.title, style, overflow = TextOverflow.Ellipsis, maxLines = 2, constraints = Constraints(maxWidth = w))
        drawText(m, topLeft = Offset((sidePx - m.size.width) * 0.5f, sidePx * 0.42f))
    }
}

private fun DrawScope.drawJacketBackContent(
    backCover: ImageBitmap?,
    album: HopAlbum,
    resolved: HopResolvedArt?,
    sidePx: Float,
    yawDeg: Float,
    profile: HopMaterialProfile,
    measurer: TextMeasurer,
) {
    val sInt = sidePx.roundToInt().coerceAtLeast(1)
    if (backCover != null) {
        drawImage(backCover, IntOffset.Zero, IntSize(backCover.width, backCover.height), IntOffset.Zero, IntSize(sInt, sInt))
    } else {
        // Authentic GoldenAge Records archival cardboard back with verified tracklist & catalog metadata (no invented facts).
        drawRect(
            Brush.verticalGradient(listOf(Color(0xFF282018), Color(0xFF1A140F)), 0f, sidePx),
            size = Size(sidePx, sidePx),
        )
        drawRect(BinGold.copy(alpha = 0.35f), Offset(10f, 10f), Size(sidePx - 20f, sidePx - 20f), style = Stroke(1.2f))
        val pad = sidePx * 0.08f
        val textW = (sidePx - pad * 2f).roundToInt().coerceAtLeast(1)
        val titleStyle = TextStyle(color = BinGold, fontSize = (sidePx * 0.068f).toSp(), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif)
        val mTitle = measurer.measure(album.title, titleStyle, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = textW))
        drawText(mTitle, topLeft = Offset(pad, pad))

        val subText = listOf(album.artist, HopCrate.formatBadgeText(resolved?.provenance, album))
            .filter(String::isNotBlank).joinToString(" · ")
        val subStyle = TextStyle(color = BinCream.copy(alpha = 0.85f), fontSize = (sidePx * 0.042f).toSp(), fontStyle = FontStyle.Italic)
        val mSub = measurer.measure(subText, subStyle, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = textW))
        drawText(mSub, topLeft = Offset(pad, pad + mTitle.size.height + 4f))

        val rowStyle = TextStyle(color = BinCream, fontSize = (sidePx * 0.038f).toSp(), fontFamily = FontFamily.Monospace)
        val hdrStyle = TextStyle(color = BinGold, fontSize = (sidePx * 0.036f).toSp(), fontWeight = FontWeight.Bold)
        var y = pad + mTitle.size.height + mSub.size.height + sidePx * 0.06f
        val lineH = sidePx * 0.056f
        fun drawSideList(label: String, items: List<HopTrack>) {
            if (items.isEmpty() || y > sidePx - pad * 1.4f) return
            val mh = measurer.measure(label, hdrStyle, maxLines = 1, constraints = Constraints(maxWidth = textW))
            drawText(mh, topLeft = Offset(pad, y))
            y += lineH * 0.92f
            for ((idx, tr) in items.take(5).withIndex()) {
                if (y > sidePx - pad * 1.2f) break
                val mt = measurer.measure("${idx + 1}. ${tr.title}", rowStyle, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = textW))
                drawText(mt, topLeft = Offset(pad + 6f, y))
                y += lineH
            }
            y += sidePx * 0.025f
        }
        drawSideList("SIDE A", album.sideA)
        drawSideList("SIDE B", album.sideB)
    }
    with(HopVinylShader) {
        drawJacketMaterialLighting(sidePx, sidePx, pitchDeg = 0f, yawDeg = yawDeg, profile = profile)
    }
    drawRect(BinGold.copy(alpha = 0.55f), size = Size(sidePx, sidePx), style = Stroke(2.2f))
}
