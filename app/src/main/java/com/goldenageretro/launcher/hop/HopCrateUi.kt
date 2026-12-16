/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ThorDeckBus
import com.goldenageretro.vinyl.VinylState
import kotlinx.coroutines.delay

private val CrateBg = Color(0xFF15100C)
private val CrateCard = Color(0xFF241B14)
private val CrateCardActive = Color(0xFF392817)
private val CrateGold = Color(0xFFE3C16F)
private val CrateGoldDim = Color(0xFFA98C53)
private val CrateCream = Color(0xFFF3E7D1)
private val CrateBorder = Color(0xFF5C462A)
private val CrateGreen = Color(0xFF42E87F)
private val CrateAmber = Color(0xFFFF8A2B)

internal enum class CrateViewMode { CRATE, JEWEL, TAPE_CASES, ALBUMS, RECORDS, LIST }

/** Bounded LRU cover-art cache so flipping through album/record sleeves stays silky 60 fps. */
private object CrateArtCache {
    private val cache = LruCache<String, ImageBitmap>(48)
    fun get(key: String): ImageBitmap? = synchronized(cache) { cache.get(key) }
    fun put(key: String, bmp: ImageBitmap) { synchronized(cache) { cache.put(key, bmp) } }
}

/**
 * Shared live deck state published by HopScreen to the lower touchscreen on dual-screen handhelds (Thor / RG DS).
 * The lower display hosts the full-screen interactive GoldenAge Records turntable while the upper display hosts
 * the Album Sleeve Crate, Side A/B browser, live VU meters, and Pitch ±8% Strobe Sync console.
 */
internal data class ThorHopDeckState(
    val art: HopArt,
    val table: HopTurntable,
    val words: HopWords,
    val crateCount: Int,
    val crateIndex: Int,
    val focus: HopControl?,
    val playerOnTopScreen: Boolean = true,
    val tracks: List<HopTrack> = emptyList(),
    val albums: List<HopAlbum> = emptyList(),
    val activeAlbum: HopAlbum? = null,
    val folderLabel: String? = null,
    val scanning: Boolean = false,
    val onDeckControl: (HopControl) -> Unit,
    val onSelectTrack: (Int) -> Unit = {},
    val onChooseFolder: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onSwapScreens: () -> Unit = {},
    val onPrevTrack: () -> Unit = {},
    val onNextTrack: () -> Unit = {},
    val onFlipTapeSide: () -> Unit = {},
    val onCommitTapeWindSeek: (Float) -> Unit = {},
) {
    fun sameData(other: ThorHopDeckState): Boolean =
        art === other.art && table === other.table &&
            crateCount == other.crateCount && crateIndex == other.crateIndex &&
            focus == other.focus && playerOnTopScreen == other.playerOnTopScreen &&
            tracks.size == other.tracks.size && albums.size == other.albums.size &&
            activeAlbum?.key == other.activeAlbum?.key &&
            scanning == other.scanning && folderLabel == other.folderLabel
}

/**
 * Dual-screen lower touchscreen host (AYN Thor 1240×1080 & Anbernic RG DS 640×480).
 * Defaults to Browser + Crate/CD Shelf/Tapes + Tracklist + VU Meters + Touch Transport Controls on the lower
 * touchscreen while showcasing Vinyl / CD / Tape full-screen on the big 16:9 top OLED (swappable 1-tap!).
 */
@Composable
internal fun HopLowerTurntableDeck(state: ThorHopDeckState, bus: ThorDeckBus) {
    var frameTick by remember { mutableLongStateOf(0L) }
    val latest = remember { arrayOfNulls<VinylState>(1) }
    val currentOnControl by rememberUpdatedState(state.onDeckControl)

    LaunchedEffect(state.table) {
        while (true) {
            withFrameNanos { now ->
                latest[0] = state.table.engine.state()
                frameTick = now
            }
            val st = latest[0]
            val still = !state.table.motor && st != null && st.rate == 0.0 && !st.touching &&
                state.table.lift == 0f && state.table.armMode == ArmMode.REST && state.table.arrival >= 1f
            if (still) delay(120L)
        }
    }

    @Suppress("UNUSED_EXPRESSION")
    frameTick
    val vinylState = latest[0] ?: state.table.engine.state()

    if (state.playerOnTopScreen) {
        HopZoomableStage(resetKey = state.table.settings.deckMode) {
            HopUpperDualScreen(
                art = state.art,
                table = state.table,
                state = vinylState,
                tracks = state.tracks,
                albums = state.albums,
                activeIndex = state.crateIndex,
                folderLabel = state.folderLabel,
                scanning = state.scanning,
                onSelectTrack = { idx -> bus.hopSlot.act { state.onSelectTrack(idx) } },
                onChooseFolder = { bus.hopSlot.act { state.onChooseFolder() } },
                onClose = { bus.hopSlot.act { state.onClose() } },
                onSwapScreens = { bus.hopSlot.act { state.onSwapScreens() } },
                onPrevTrack = { bus.hopSlot.act { state.onPrevTrack() } },
                onNextTrack = { bus.hopSlot.act { state.onNextTrack() } },
                onFlipTapeSide = { bus.hopSlot.act { state.onFlipTapeSide() } },
            )
        }
        return
    }

    HopDeckPlayerSurface(
        art = state.art,
        table = state.table,
        words = state.words,
        vinylState = vinylState,
        frameTick = frameTick,
        crateCount = state.crateCount,
        crateIndex = state.crateIndex,
        activeAlbum = state.activeAlbum,
        focus = state.focus,
        onDeckControl = { ctrl -> bus.hopSlot.act { currentOnControl(ctrl) } },
        onPrevTrack = { bus.hopSlot.act { state.onPrevTrack() } },
        onNextTrack = { bus.hopSlot.act { state.onNextTrack() } },
        onFlipTapeSide = { bus.hopSlot.act { state.onFlipTapeSide() } },
        onCommitTapeWindSeek = { prog -> bus.hopSlot.act { state.onCommitTapeWindSeek(prog) } },
    )
}

/** Shared full-screen interactive Vinyl / GoldenAge Digital CD / GoldenAge Tape deck surface (top OR bottom display). */
@Composable
internal fun HopDeckPlayerSurface(
    art: HopArt,
    table: HopTurntable,
    words: HopWords,
    vinylState: VinylState,
    frameTick: Long,
    crateCount: Int,
    crateIndex: Int,
    activeAlbum: HopAlbum?,
    focus: HopControl?,
    onDeckControl: (HopControl) -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onFlipTapeSide: () -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit,
) {
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val currentOnControl by rememberUpdatedState(onDeckControl)

    HopZoomableStage(resetKey = table.settings.deckMode) {
        if (table.settings.deckMode == HopDeckMode.TAPE) {
            HopTapePlayerStage(
                art = art,
                table = table,
                vinylState = vinylState,
                machine = table.tapeMachine,
                onFlipSide = onFlipTapeSide,
                onCommitWindSeek = onCommitTapeWindSeek,
            )
        } else if (table.settings.deckMode == HopDeckMode.CD) {
            HopCdPlayerStage(
                art = art,
                table = table,
                vinylState = vinylState,
                machine = table.cdMachine,
                activeTrackIndex = crateIndex,
                trackCount = crateCount,
                activeAlbum = activeAlbum,
                onPrevTrack = onPrevTrack,
                onNextTrack = onNextTrack,
            )
        } else {
            Canvas(
                Modifier.fillMaxSize().background(Color(0xFF0C0A08))
                    .pointerInput(art, table) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (table.settings.lowAngleView) {
                                val hit = HopLowAngleStage.hitControl(size.toSize(), down.position)
                                if (hit != null) currentOnControl(hit)
                                else scratch(table, HopLayout(art.manifest, size.toSize(), deckOnly = true), down)
                                return@awaitEachGesture
                            }
                            val layout = HopLayout(art.manifest, size.toSize(), deckOnly = true)
                            val point = layout.deck(down.position)
                            val control = layout.controlAt(point)
                            when {
                                onArm(table, art.manifest, point) -> dragArm(table, layout, down)
                                control == HopControl.PITCH -> dragDeckPitch(table, layout, down)
                                control != null -> currentOnControl(control)
                                else -> scratch(table, layout, down)
                            }
                        }
                    },
            ) {
                val layout = HopLayout(art.manifest, size, deckOnly = true)
                val scene = HopScene(
                    art = art,
                    layout = layout,
                    table = table,
                    state = vinylState,
                    nowNanos = frameTick,
                    words = words,
                    text = measurer,
                    focus = focus?.takeIf { it in HopLayout.DECK_ONLY_CONTROLS },
                    crateCount = crateCount,
                    crateIndex = crateIndex,
                )
                if (table.settings.lowAngleView) {
                    with(HopLowAngleStage) { draw(scene, dustCoverClosed = table.settings.dustCoverClosed) }
                } else {
                    drawHopDeckOnly(scene)
                }
            }
        }
    }
}

/**
 * Dual-screen Upper Display Showcase (AYN Thor / RG DS top screen):
 * - When an album is open, its square LP cover fills the ENTIRE left height of the top screen while the right
 *   column hosts the live analog VU meters, deck/strobe controls, and Side A / Side B track list.
 * - When browsing the crate shelf, the top bar holds the hi-fi console and the full width shows the peeking-vinyl
 *   Albums / Records / List browser.
 */
@Composable
internal fun HopUpperDualScreen(
    art: HopArt,
    table: HopTurntable,
    state: VinylState,
    tracks: List<HopTrack>,
    albums: List<HopAlbum>,
    activeIndex: Int,
    folderLabel: String?,
    scanning: Boolean,
    onSelectTrack: (Int) -> Unit,
    onChooseFolder: () -> Unit,
    onClose: () -> Unit,
    onSwapScreens: () -> Unit = {},
    onPrevTrack: () -> Unit = {},
    onNextTrack: () -> Unit = {},
    onFlipTapeSide: () -> Unit = {},
) {
    var viewMode by remember { mutableStateOf(CrateViewMode.ALBUMS) }
    var userPickedTab by remember { mutableStateOf(false) }
    var openAlbumKey by remember { mutableStateOf<String?>(null) }
    var crateInspecting by remember { mutableStateOf(false) }
    LaunchedEffect(albums.size, table.settings.deckMode) {
        if (!userPickedTab && albums.isNotEmpty()) {
            viewMode = when {
                table.settings.deckMode == HopDeckMode.CD -> CrateViewMode.JEWEL
                table.settings.deckMode == HopDeckMode.TAPE -> CrateViewMode.TAPE_CASES
                albums.size > 1 -> CrateViewMode.ALBUMS
                else -> CrateViewMode.RECORDS
            }
        }
    }
    val selectedAlbum = remember(albums, openAlbumKey) { albums.firstOrNull { it.key == openAlbumKey } }

    if ((viewMode == CrateViewMode.ALBUMS || viewMode == CrateViewMode.JEWEL || viewMode == CrateViewMode.TAPE_CASES) && selectedAlbum != null) {
        HopUpperAlbumHeroLayout(
            art = art,
            table = table,
            state = state,
            album = selectedAlbum,
            tracks = tracks,
            activeIndex = activeIndex,
            onSelectTrack = onSelectTrack,
            onBackToCrate = { openAlbumKey = null },
            onChooseFolder = onChooseFolder,
            onClose = onClose,
            onPrevTrack = onPrevTrack,
            onNextTrack = onNextTrack,
            onFlipTapeSide = onFlipTapeSide,
        )
        return
    }

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF231A13), CrateBg)))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Crate Header Bar on top (horizontally scrollable so 1240×1080 bottom touchscreen & 640×480 RG DS never clip pills!)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(
                "The Hop",
                style = TextStyle(color = CrateGold, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            CratePill("Vinyl", active = table.settings.deckMode == HopDeckMode.VINYL) {
                table.updateSettings(table.settings.copy(deckMode = HopDeckMode.VINYL))
                if (viewMode == CrateViewMode.JEWEL || viewMode == CrateViewMode.TAPE_CASES) viewMode = CrateViewMode.ALBUMS
            }
            CratePill("CD", active = table.settings.deckMode == HopDeckMode.CD) {
                table.updateSettings(table.settings.copy(deckMode = HopDeckMode.CD))
                userPickedTab = true
                viewMode = CrateViewMode.JEWEL
                openAlbumKey = null
            }
            CratePill("Tape", active = table.settings.deckMode == HopDeckMode.TAPE) {
                table.updateSettings(table.settings.copy(deckMode = HopDeckMode.TAPE))
                userPickedTab = true
                viewMode = CrateViewMode.TAPE_CASES
                openAlbumKey = null
            }
            when (table.settings.deckMode) {
                HopDeckMode.CD -> CratePill("CD Cases", active = viewMode == CrateViewMode.JEWEL) {
                    userPickedTab = true
                    viewMode = CrateViewMode.JEWEL
                    openAlbumKey = null
                }
                HopDeckMode.TAPE -> CratePill("Tapes", active = viewMode == CrateViewMode.TAPE_CASES) {
                    userPickedTab = true
                    viewMode = CrateViewMode.TAPE_CASES
                    openAlbumKey = null
                }
                HopDeckMode.VINYL -> CratePill("3D Crate", active = viewMode == CrateViewMode.CRATE) {
                    userPickedTab = true
                    viewMode = CrateViewMode.CRATE
                    openAlbumKey = null
                }
            }
            CratePill(stringResource(R.string.hop_crate_albums), active = viewMode == CrateViewMode.ALBUMS) {
                userPickedTab = true
                viewMode = CrateViewMode.ALBUMS
                openAlbumKey = null
            }
            CratePill("Records", active = viewMode == CrateViewMode.RECORDS) {
                userPickedTab = true
                viewMode = CrateViewMode.RECORDS
                openAlbumKey = null
            }
            CratePill("List", active = viewMode == CrateViewMode.LIST) {
                userPickedTab = true
                viewMode = CrateViewMode.LIST
                openAlbumKey = null
            }
            CratePill("⇅ Swap", active = false, onClick = onSwapScreens)
            CratePill("Folder", active = false, onClick = onChooseFolder)
            CratePill(stringResource(R.string.hop_crate_close), active = true, onClick = onClose)
        }

        // Main 16:9 Album Sleeve Crate & Record Carousel / List Browser
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CrateBrowserBody(
                tracks = tracks,
                albums = albums,
                activeIndex = activeIndex,
                viewMode = viewMode,
                selectedAlbum = null,
                scanning = scanning,
                art = art,
                largeSleeves = true,
                cdMachine = table.cdMachine,
                tapeMachine = table.tapeMachine,
                onOpenAlbum = { openAlbumKey = it },
                onPickTrack = onSelectTrack,
                onCrateInspectingChanged = { crateInspecting = it },
            )
        }

        // Hi-Fi Control Panel & Analog Stereo VU Meters anchored at the bottom edge closest to the turntable!
        // Collapses automatically while inspecting a pulled-out 3D album sleeve so the cover fills the screen.
        if (!(viewMode == CrateViewMode.CRATE && crateInspecting)) {
            val discPos = HopDiscQueue.resolvePosition(albums, tracks, table.record?.track, activeIndex)
            val consoleIdx = if (table.settings.deckMode == HopDeckMode.CD && discPos.trackIndexInAlbum >= 0) discPos.trackIndexInAlbum else activeIndex
            val consoleCount = if (table.settings.deckMode == HopDeckMode.CD && discPos.albumTrackCount > 0) discPos.albumTrackCount else tracks.size
            HopHiFiConsoleBar(
                art = art,
                table = table,
                state = state,
                activeIndex = consoleIdx,
                trackCount = consoleCount,
                compact = false,
                onPrevTrack = onPrevTrack,
                onNextTrack = onNextTrack,
                onFlipTapeSide = onFlipTapeSide,
            )
        }
    }
}

/**
 * Full-height Album Art Hero layout for the upper display: the square LP jacket dominates the left side of the
 * screen while the right column cleanly stacks the live VU meters, deck/strobe controls, and Side A / B tracks.
 */
@Composable
private fun HopUpperAlbumHeroLayout(
    art: HopArt,
    table: HopTurntable,
    state: VinylState,
    album: HopAlbum,
    tracks: List<HopTrack>,
    activeIndex: Int,
    onSelectTrack: (Int) -> Unit,
    onBackToCrate: () -> Unit,
    onChooseFolder: () -> Unit,
    onClose: () -> Unit,
    onPrevTrack: () -> Unit = {},
    onNextTrack: () -> Unit = {},
    onFlipTapeSide: () -> Unit = {},
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    val scope = rememberCoroutineScope()
    var showBack by remember(album.key) { mutableStateOf(false) }
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = true)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val pickOverride = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { repo.setUserOverride(context, album.key, uri) }
    }
    val onlineEnabled = remember(artVer) { HopSettingsStore.load(context).onlineArtEnabled }
    val shownCover = if (showBack && resolved.backDetail != null) resolved.backDetail
    else resolved.frontDetail ?: art.sprite("sleeve-goldenage-1.webp")

    Row(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF231A13), CrateBg)))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // LEFT: Full-height square LP Album Cover Art dominating the upper screen!
        Box(
            Modifier.fillMaxHeight().aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0E0A07))
                .border(1.5.dp, CrateGold.copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
        ) {
            if (shownCover != null) {
                Image(shownCover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            // Subtle bottom frosted sleeve bar with source provenance & quick cover actions
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Color(0xCC130E0A))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    BasicText(
                        resolved.sourceLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = CrateGold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    )
                    val prov = resolved.provenance
                    val meta = HopCrate.formatBadgeText(prov, album)
                    if (meta.isNotBlank()) {
                        BasicText(meta, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = CrateCream, fontSize = 10.sp))
                    }
                }
                if (resolved.backDetail != null) {
                    CratePill(stringResource(if (showBack) R.string.hop_art_flip_front else R.string.hop_art_flip_back), active = showBack) {
                        showBack = !showBack
                    }
                }
                CratePill(stringResource(R.string.hop_art_pick_override), active = false) { pickOverride.launch("image/*") }
                if (resolved.isUserOverride) {
                    CratePill(stringResource(R.string.hop_art_reset_override), active = false) {
                        scope.launch { repo.store.clearUserOverride(album.key); repo.onOnlineArtDisabled() }
                    }
                } else if (onlineEnabled) {
                    CratePill(stringResource(R.string.hop_art_lookup_now), active = false) {
                        repo.requestOnlineEnrichment(context, album, force = true)
                    }
                }
            }
        }

        // RIGHT: Scrollable Side A / Side B Tracklist on TOP -> Control Panel & Full-Width VU Meters at BOTTOM closest to turntable!
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CratePill("← Albums", active = false, onClick = onBackToCrate)
                BasicText(
                    album.title,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGold, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                if (table.settings.deckMode != HopDeckMode.CD && album.sideB.isNotEmpty()) {
                    val onSideB = table.record?.isSideB == true
                    val targetTrack = if (onSideB) album.sideA.firstOrNull() else album.sideB.firstOrNull()
                    val targetIdx = targetTrack?.let { tt -> tracks.indexOfFirst { it.uri == tt.uri } } ?: -1
                    if (targetIdx >= 0) {
                        CratePill(if (onSideB) "↻ Flip Side A" else "↻ Flip Side B", active = true) {
                            onSelectTrack(targetIdx)
                        }
                    }
                }
                CratePill("Folder", active = false, onClick = onChooseFolder)
                CratePill(stringResource(R.string.hop_crate_close), active = true, onClick = onClose)
            }

            if (resolved.ambiguousCandidates.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(resolved.ambiguousCandidates, key = { _, c -> c.candidate.releaseMbid }) { _, sc ->
                        val c = sc.candidate
                        val tag = listOf(c.title, c.editionDate.take(4), c.country).filter(String::isNotBlank).joinToString(" · ")
                        CratePill(tag, active = false) { repo.confirmManualCandidate(context, album, sc) }
                    }
                }
            }

            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (table.settings.deckMode == HopDeckMode.CD) {
                    item(key = "hero-cd-tracks") { SideHeader("COMPACT DISC · ${album.tracks.size} TRACKS") }
                    itemsIndexed(album.tracks, key = { i, t -> "hcd-$i-${t.uri}" }) { idx, tr ->
                        val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                        TrackRow(tr.copy(trackNumber = idx + 1), active = globalIdx == activeIndex) {
                            if (globalIdx >= 0) onSelectTrack(globalIdx)
                        }
                    }
                } else {
                    item(key = "hero-side-a") { SideHeader(stringResource(R.string.hop_crate_side_a)) }
                    itemsIndexed(album.sideA, key = { i, t -> "ha-$i-${t.uri}" }) { _, tr ->
                        val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                        TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onSelectTrack(globalIdx) }
                    }
                    if (album.sideB.isNotEmpty()) {
                        item(key = "hero-side-b") { SideHeader(stringResource(R.string.hop_crate_side_b)) }
                        itemsIndexed(album.sideB, key = { i, t -> "hb-$i-${t.uri}" }) { _, tr ->
                            val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                            TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onSelectTrack(globalIdx) }
                        }
                    }
                }
            }

            val discPos = HopDiscQueue.resolvePosition(listOf(album), tracks, table.record?.track, activeIndex)
            val displayIdx = if (table.settings.deckMode == HopDeckMode.CD && discPos.trackIndexInAlbum >= 0) discPos.trackIndexInAlbum else activeIndex
            val displayTotal = if (table.settings.deckMode == HopDeckMode.CD && discPos.albumTrackCount > 0) discPos.albumTrackCount else tracks.size
            // Control Panel + Full-Width Analog Stereo VU Meters anchored right along the bottom edge closest to the player!
            HopHiFiConsoleBar(
                art = art,
                table = table,
                state = state,
                activeIndex = displayIdx,
                trackCount = displayTotal,
                compact = true,
                onPrevTrack = onPrevTrack,
                onNextTrack = onNextTrack,
                onFlipTapeSide = onFlipTapeSide,
            )
        }
    }
}

/** Shared vintage hi-fi console bar with live analog stereo VU meters, unclipped deck controls, and strobe pitch sync. */
@Composable
private fun HopHiFiConsoleBar(
    art: HopArt,
    table: HopTurntable,
    state: VinylState,
    activeIndex: Int,
    trackCount: Int,
    compact: Boolean,
    onPrevTrack: () -> Unit = {},
    onNextTrack: () -> Unit = {},
    onFlipTapeSide: () -> Unit = {},
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val playingRecord = table.record
    val nowTitle = playingRecord?.info?.title ?: playingRecord?.track?.title.orEmpty()
    val nowArtist = playingRecord?.info?.artist ?: playingRecord?.track?.artist.orEmpty()
    val synced = table.strobeLocked && table.pitchPercent == 0f
    val timeStr = if (table.sampleRate > 0 && table.totalFrames > 0) {
        val posSec = (state.position / table.sampleRate).toInt().coerceAtLeast(0)
        val totSec = (table.totalFrames / table.sampleRate).toInt().coerceAtLeast(0)
        "${posSec / 60}:${(posSec % 60).toString().padStart(2, '0')} / ${totSec / 60}:${(totSec % 60).toString().padStart(2, '0')}"
    } else ""
    val subtitle = listOf(nowArtist, timeStr, if (trackCount > 0) "${activeIndex + 1} / $trackCount" else "")
        .filter(String::isNotBlank).joinToString(" · ")

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(CrateCard)
            .border(1.dp, CrateBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (compact) {
            // Compact right-column hi-fi stack: Controls on top -> HUGE full-width Stereo VU Meters at the bottom edge closest to the turntable!
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    BasicText(
                        nowTitle.ifBlank { stringResource(R.string.hop_deck_idle) },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = CrateGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                    )
                    BasicText(
                        subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = CrateCream, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace),
                    )
                }
                if (table.settings.deckMode != HopDeckMode.CD) {
                    BasicText(
                        if (synced) "● SYNC" else "${"%+.1f".format(table.pitchPercent)}%",
                        style = TextStyle(
                            color = if (synced) CrateGreen else if (table.motor) CrateAmber else CrateGoldDim,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                    CratePill("−", active = false) { table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT) }
                    CratePill("0%", active = table.pitchPercent == 0f) { table.resetPitch() }
                    CratePill("+", active = false) { table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT) }
                }
            }
            HopTransportControlsRow(
                table = table,
                state = state,
                onPrevTrack = onPrevTrack,
                onNextTrack = onNextTrack,
                onFlipTapeSide = onFlipTapeSide,
            )
            // Big stacked vertical stereo VU meters (L over R) — 2x larger glowing amber analog dials!
            Canvas(Modifier.fillMaxWidth().height(172.dp)) {
                drawHopVuMetersVerticalStack(art, state, measurer)
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height(166.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Big stacked vertical L / R glowing backlit amber VU meter tower!
                Canvas(Modifier.width(170.dp).fillMaxHeight()) {
                    drawHopVuMetersVerticalStack(art, state, measurer)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicText(
                            nowTitle.ifBlank { stringResource(R.string.hop_deck_idle) },
                            Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = CrateGold, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                        )
                        if (table.settings.deckMode == HopDeckMode.VINYL) {
                            BasicText(
                                if (synced) "● SYNC" else "${"%+.1f".format(table.pitchPercent)}%",
                                style = TextStyle(
                                    color = if (synced) CrateGreen else if (table.motor) CrateAmber else CrateGoldDim,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                            CratePill("-0.5%", active = false) { table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT) }
                            CratePill("0%", active = table.pitchPercent == 0f) { table.resetPitch() }
                            CratePill("+0.5%", active = false) { table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT) }
                        }
                    }
                    BasicText(
                        subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = CrateCream, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    )
                    HopTransportControlsRow(
                        table = table,
                        state = state,
                        onPrevTrack = onPrevTrack,
                        onNextTrack = onNextTrack,
                        onFlipTapeSide = onFlipTapeSide,
                    )
                }
            }
        }
    }
}

@Composable
private fun HopTransportControlsRow(
    table: HopTurntable,
    state: VinylState,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onFlipTapeSide: () -> Unit,
) {
    val isPlaying = table.motor && state.rate > 0.05 && table.armMode == ArmMode.DOWN
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CratePill(if (isPlaying) "❚❚ Pause" else "▶ Play", active = isPlaying) {
            when (table.settings.deckMode) {
                HopDeckMode.CD -> {
                    if (isPlaying) {
                        if (table.cdMachine.onTransportButton(HopCdButton.PAUSE)) table.toggleDigitalPause()
                    } else if (table.cdMachine.onTransportButton(HopCdButton.PLAY)) {
                        table.startCleanDigitalPlayback()
                    }
                }
                HopDeckMode.TAPE -> {
                    if (isPlaying) {
                        if (table.tapeMachine.pressTransport(HopTapeButton.PAUSE)) table.toggleDigitalPause()
                    } else if (table.tapeMachine.pressTransport(HopTapeButton.PLAY)) {
                        table.startCleanDigitalPlayback()
                    }
                }
                HopDeckMode.VINYL -> if (isPlaying) table.stop() else table.start()
            }
        }
        CratePill("■", active = false) {
            when (table.settings.deckMode) {
                HopDeckMode.CD -> if (table.cdMachine.onTransportButton(HopCdButton.STOP)) table.stopAndResetDigital()
                HopDeckMode.TAPE -> if (table.tapeMachine.pressTransport(HopTapeButton.STOP)) table.stop()
                HopDeckMode.VINYL -> table.stop()
            }
        }
        CratePill("⏮", active = false, onClick = onPrevTrack)
        CratePill("⏭", active = false, onClick = onNextTrack)
        when (table.settings.deckMode) {
            HopDeckMode.CD -> {
                CratePill("⏏ Lid", active = table.cdMachine.lidState == HopCdLidState.OPEN) {
                    if (table.cdMachine.requestEjectOrToggleLid(isPlaying)) table.stop()
                }
                CratePill("⊙ Load", active = table.cdMachine.isLoadingDisc) {
                    val key = table.cdMachine.seatedAlbumKey ?: table.record?.track?.uri?.toString() ?: "disc"
                    table.stop()
                    table.cdMachine.startDiscLoadAnimation(key)
                }
                CratePill(if (table.cdMachine.holdLocked) "HOLD ON" else "HOLD", active = table.cdMachine.holdLocked) {
                    table.cdMachine.toggleHold()
                }
            }
            HopDeckMode.TAPE -> {
                val sideLbl = if (table.tapeMachine.activeSide == HopTapeSide.SIDE_A) "SIDE A" else "SIDE B"
                CratePill("⏏ Door", active = table.tapeMachine.doorState == HopTapeDoorState.OPEN) {
                    if (table.tapeMachine.requestEjectOrToggleDoor(isPlaying)) table.stop()
                }
                CratePill("↻ Flip $sideLbl", active = table.tapeMachine.activeSide == HopTapeSide.SIDE_B, onClick = onFlipTapeSide)
                CratePill(table.tapeMachine.shellStyle.label, active = false) { table.tapeMachine.cycleShellStyle() }
                CratePill("CNT ${table.tapeMachine.counterDigits}", active = false) { table.tapeMachine.resetCounter() }
            }
            HopDeckMode.VINYL -> {
                CratePill("Cue", active = table.lift > 0.5f) { table.cue() }
                CratePill(stringResource(R.string.hop_vinyl), active = table.authentic) { table.chooseAuthentic(!table.authentic) }
                CratePill(stringResource(R.string.hop_reverse), active = table.reverse) { table.chooseReverse(!table.reverse) }
                CratePill(stringResource(R.string.hop_single), active = table.format == HopFormat.SINGLE) {
                    table.chooseFormat(if (table.format == HopFormat.LP) HopFormat.SINGLE else HopFormat.LP)
                }
                CratePill(
                    stringResource(if (table.settings.crackleEnabled) R.string.hop_deck_crackle_on else R.string.hop_deck_crackle_off),
                    active = table.settings.crackleEnabled,
                ) { table.updateSettings(table.settings.copy(crackleEnabled = !table.settings.crackleEnabled)) }
                CratePill(
                    if (table.settings.lowAngleView) "Close-Up" else "Overhead",
                    active = table.settings.lowAngleView,
                ) { table.updateSettings(table.settings.copy(lowAngleView = !table.settings.lowAngleView)) }
                if (table.settings.lowAngleView) {
                    CratePill(
                        if (table.settings.dustCoverClosed) "Lid Closed" else "Lid Open",
                        active = table.settings.dustCoverClosed,
                    ) { table.updateSettings(table.settings.copy(dustCoverClosed = !table.settings.dustCoverClosed)) }
                }
            }
        }
    }
}

/** Single-screen slide-up Record Crate overlay opened when tapping the wooden CRATE on single-screen handhelds. */
@Composable
internal fun HopCrateDrawer(
    tracks: List<HopTrack>,
    albums: List<HopAlbum>,
    activeIndex: Int,
    folderLabel: String?,
    scanning: Boolean,
    art: HopArt,
    onSelectTrack: (Int) -> Unit,
    onChooseFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    var viewMode by remember { mutableStateOf(if (albums.size > 1) CrateViewMode.ALBUMS else CrateViewMode.RECORDS) }
    var openAlbumKey by remember { mutableStateOf<String?>(null) }
    val selectedAlbum = remember(albums, openAlbumKey) { albums.firstOrNull { it.key == openAlbumKey } }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)).clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF241A12), CrateBg)))
                .border(1.5.dp, CrateGold, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .clickable(enabled = false) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    stringResource(R.string.hop_crate_title),
                    style = TextStyle(color = CrateGold, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                BasicText(
                    folderLabel?.let { "· $it (${tracks.size})" } ?: "(${tracks.size})",
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGoldDim, fontSize = 12.sp),
                )
                CratePill("3D Crate", active = viewMode == CrateViewMode.CRATE) {
                    viewMode = CrateViewMode.CRATE
                    openAlbumKey = null
                }
                CratePill(stringResource(R.string.hop_crate_albums), active = viewMode == CrateViewMode.ALBUMS) {
                    viewMode = CrateViewMode.ALBUMS
                    openAlbumKey = null
                }
                CratePill("Records", active = viewMode == CrateViewMode.RECORDS) {
                    viewMode = CrateViewMode.RECORDS
                    openAlbumKey = null
                }
                CratePill("List", active = viewMode == CrateViewMode.LIST) {
                    viewMode = CrateViewMode.LIST
                    openAlbumKey = null
                }
                CratePill(stringResource(R.string.hop_crate_choose_folder), active = false, onClick = onChooseFolder)
                CratePill(stringResource(R.string.hop_crate_close), active = true, onClick = onDismiss)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CrateBrowserBody(
                    tracks = tracks,
                    albums = albums,
                    activeIndex = activeIndex,
                    viewMode = viewMode,
                    selectedAlbum = selectedAlbum,
                    scanning = scanning,
                    art = art,
                    largeSleeves = false,
                    onOpenAlbum = { openAlbumKey = it },
                    onPickTrack = { idx ->
                        onSelectTrack(idx)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun CrateBrowserBody(
    tracks: List<HopTrack>,
    albums: List<HopAlbum>,
    activeIndex: Int,
    viewMode: CrateViewMode,
    selectedAlbum: HopAlbum?,
    scanning: Boolean,
    art: HopArt?,
    largeSleeves: Boolean,
    cdMachine: HopCdMachine? = null,
    tapeMachine: HopTapeMachine? = null,
    onOpenAlbum: (String?) -> Unit,
    onPickTrack: (Int) -> Unit,
    onCrateInspectingChanged: (Boolean) -> Unit = {},
) {
    val albumsListState = rememberLazyListState()
    val recordsListState = rememberLazyListState()
    when {
        scanning && tracks.isEmpty() -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BasicText(stringResource(R.string.hop_crate_scanning), style = TextStyle(color = CrateGold, fontSize = 14.sp))
            }
        }
        tracks.isEmpty() -> {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                BasicText(stringResource(R.string.hop_crate_empty), style = TextStyle(color = CrateCream, fontSize = 13.sp))
            }
        }
        viewMode == CrateViewMode.TAPE_CASES && tapeMachine != null && art != null -> {
            HopTapeCaseShelfView(
                albums = albums,
                art = art,
                machine = tapeMachine,
                onInsertAlbumTape = { album, side ->
                    val sideTracks = if (side == HopTapeSide.SIDE_B && album.sideB.isNotEmpty()) album.sideB else album.sideA
                    val firstTrack = sideTracks.firstOrNull() ?: album.tracks.firstOrNull()
                    val globalIdx = firstTrack?.let { ft -> tracks.indexOfFirst { it.uri == ft.uri } } ?: -1
                    if (globalIdx >= 0) onPickTrack(globalIdx)
                    onOpenAlbum(album.key)
                },
            )
        }
        viewMode == CrateViewMode.JEWEL && cdMachine != null && art != null -> {
            HopCdJewelCaseView(
                albums = albums,
                art = art,
                machine = cdMachine,
                onLoadAlbumToCd = { album ->
                    val firstTrack = album.tracks.firstOrNull() ?: album.sideA.firstOrNull()
                    val globalIdx = firstTrack?.let { ft -> tracks.indexOfFirst { it.uri == ft.uri } } ?: -1
                    if (globalIdx >= 0) onPickTrack(globalIdx)
                    // Open this CD's exact 1..N tracklist hero on the top screen so it matches TR 01..TR N 100%!
                    onOpenAlbum(album.key)
                },
            )
        }
        viewMode == CrateViewMode.CRATE -> {
            HopPhysicalCrateView(
                albums = albums,
                art = art,
                onOpenAlbumDetail = { key -> onOpenAlbum(key) },
                onLoadAlbumToTurntable = { album ->
                    val firstTrack = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
                    val globalIdx = firstTrack?.let { ft -> tracks.indexOfFirst { it.uri == ft.uri } } ?: -1
                    if (globalIdx >= 0) onPickTrack(globalIdx)
                },
                onInspectingChanged = onCrateInspectingChanged,
            )
        }
        viewMode == CrateViewMode.ALBUMS && selectedAlbum == null -> {
            LazyRow(
                Modifier.fillMaxSize(),
                state = albumsListState,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(albums, key = { _, a -> a.key }) { idx, album ->
                    val activeInAlbum = tracks.getOrNull(activeIndex)?.let { cur -> album.tracks.any { it.uri == cur.uri } } == true
                    VinylSleeveCard(
                        coverTrack = album.coverTrack,
                        album = album,
                        title = album.title,
                        subtitle = "${album.tracks.size} records" + if (album.sideB.isNotEmpty()) " · Side A / B" else "",
                        sleeveIndex = idx,
                        active = activeInAlbum,
                        large = largeSleeves,
                        art = art,
                        onClick = { onOpenAlbum(album.key) },
                    )
                }
            }
        }
        viewMode == CrateViewMode.ALBUMS && selectedAlbum != null -> {
            AlbumDetailView(
                album = selectedAlbum,
                tracks = tracks,
                activeIndex = activeIndex,
                art = art,
                onBack = { onOpenAlbum(null) },
                onPickTrack = onPickTrack,
            )
        }
        viewMode == CrateViewMode.RECORDS -> {
            LazyRow(
                Modifier.fillMaxSize(),
                state = recordsListState,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(tracks, key = { i, t -> "rec-$i-${t.uri}" }) { idx, tr ->
                    val sub = listOf(tr.artist, tr.album).filter(String::isNotBlank).joinToString(" · ")
                    VinylSleeveCard(
                        coverTrack = tr,
                        album = albums.firstOrNull { a -> a.tracks.any { it.uri == tr.uri } },
                        title = tr.title,
                        subtitle = sub.ifBlank { "33⅓ RPM · Vinyl" },
                        sleeveIndex = idx,
                        active = idx == activeIndex,
                        large = largeSleeves,
                        art = art,
                        onClick = { onPickTrack(idx) },
                    )
                }
            }
        }
        else -> {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(tracks, key = { i, t -> "$i-${t.uri}" }) { idx, tr ->
                    TrackRow(tr, active = idx == activeIndex) { onPickTrack(idx) }
                }
            }
        }
    }
}

/** Open album view with Front/Back sleeve flip, provenance disclosure, custom cover override, and Side A/B tracks. */
@Composable
private fun AlbumDetailView(
    album: HopAlbum,
    tracks: List<HopTrack>,
    activeIndex: Int,
    art: HopArt?,
    onBack: () -> Unit,
    onPickTrack: (Int) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    val scope = rememberCoroutineScope()
    var showBack by remember(album.key) { mutableStateOf(false) }
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = true)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val pickOverride = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { repo.setUserOverride(context, album.key, uri) }
    }
    val onlineEnabled = remember(artVer) { HopSettingsStore.load(context).onlineArtEnabled }
    val shownCover = if (showBack && resolved.backDetail != null) resolved.backDetail
    else resolved.frontDetail ?: art?.sprite("sleeve-goldenage-1.webp")

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Left jacket column: 500px Front/Back cover + provenance + override controls
        Column(Modifier.width(172.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CratePill("← Albums", active = false, onClick = onBack)
            Box(
                Modifier.size(164.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF100C09))
                    .border(1.dp, CrateBorder, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (shownCover != null) {
                    Image(shownCover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            BasicText(
                resolved.sourceLabel,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CrateGoldDim, fontSize = 10.sp),
            )
            val prov = resolved.provenance
            val metaLine = listOfNotNull(
                prov?.originalDate?.takeIf(String::isNotBlank)?.let { "Orig $it" },
                prov?.editionDate?.takeIf { it.isNotBlank() && it != prov.originalDate }?.let { "Ed $it" },
                prov?.format?.takeIf(String::isNotBlank),
            ).joinToString(" · ")
            if (metaLine.isNotBlank()) {
                BasicText(metaLine, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = CrateCream, fontSize = 9.5.sp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (resolved.backDetail != null) {
                    CratePill(stringResource(if (showBack) R.string.hop_art_flip_front else R.string.hop_art_flip_back), active = showBack) {
                        showBack = !showBack
                    }
                }
                CratePill(stringResource(R.string.hop_art_pick_override), active = false) { pickOverride.launch("image/*") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (resolved.isUserOverride) {
                    CratePill(stringResource(R.string.hop_art_reset_override), active = false) {
                        scope.launch { repo.store.clearUserOverride(album.key); repo.onOnlineArtDisabled() }
                    }
                } else if (onlineEnabled) {
                    CratePill(stringResource(R.string.hop_art_lookup_now), active = false) {
                        repo.requestOnlineEnrichment(context, album, force = true)
                    }
                }
            }
        }
        // Right tracklist column: Album title + optional Ambiguous edition picker + Side A / Side B
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicText(
                album.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CrateGold, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            if (resolved.ambiguousCandidates.isNotEmpty()) {
                BasicText(
                    stringResource(R.string.hop_art_choose_edition),
                    style = TextStyle(color = CrateAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(resolved.ambiguousCandidates, key = { _, c -> c.candidate.releaseMbid }) { _, sc ->
                        val c = sc.candidate
                        val tag = listOf(c.title, c.editionDate.take(4), c.country, c.mediaFormats.firstOrNull().orEmpty())
                            .filter(String::isNotBlank).joinToString(" · ")
                        CratePill(tag, active = false) { repo.confirmManualCandidate(context, album, sc) }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item(key = "side-a-header") { SideHeader(stringResource(R.string.hop_crate_side_a)) }
                itemsIndexed(album.sideA, key = { i, t -> "a-$i-${t.uri}" }) { _, tr ->
                    val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                    TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onPickTrack(globalIdx) }
                }
                if (album.sideB.isNotEmpty()) {
                    item(key = "side-b-header") { SideHeader(stringResource(R.string.hop_crate_side_b)) }
                    itemsIndexed(album.sideB, key = { i, t -> "b-$i-${t.uri}" }) { _, tr ->
                        val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                        TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onPickTrack(globalIdx) }
                    }
                }
            }
        }
    }
}

/** Tactile physical record sleeve card with local-first / cached cover art and a peeking black vinyl LP edge. */
@Composable
private fun VinylSleeveCard(
    coverTrack: HopTrack,
    album: HopAlbum?,
    title: String,
    subtitle: String,
    sleeveIndex: Int,
    active: Boolean,
    large: Boolean,
    art: HopArt?,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val artVer by repo.version.collectAsState()
    val key = "${album?.key ?: coverTrack.uri}:$artVer"
    val cover by produceState(initialValue = CrateArtCache.get(key), key1 = key) {
        val loaded = if (album != null) {
            repo.resolveLocalFirst(context, album, detail = false).frontThumb
        } else {
            HopCrate.describe(context, coverTrack).art
        }
        if (loaded != null) {
            CrateArtCache.put(key, loaded)
            value = loaded
        }
    }
    LaunchedEffect(album?.key) { if (album != null) repo.requestOnlineEnrichment(context, album) }
    val cardW = if (large) 206.dp else 160.dp
    val artSize = if (large) 168.dp else 124.dp
    val sleeveImg = cover ?: art?.sprite("sleeve-goldenage-${(sleeveIndex % 3) + 1}.webp")
    val discImg = art?.sprite("record-lp.webp")

    Column(
        Modifier.width(cardW).clip(RoundedCornerShape(10.dp))
            .background(if (active) CrateCardActive else CrateCard)
            .border(if (active) 2.dp else 1.dp, if (active) CrateGold else CrateBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(artSize), contentAlignment = Alignment.CenterStart) {
            // Peeking black vinyl LP disc sliding slightly out the right edge of the jacket!
            if (discImg != null) {
                Image(
                    discImg,
                    contentDescription = null,
                    Modifier.size(artSize - 6.dp).align(Alignment.CenterEnd).offset(x = if (active) 4.dp else (-6).dp),
                    contentScale = ContentScale.Fit,
                )
            }
            // Square record jacket sleeve on the left
            Box(
                Modifier.size(artSize).clip(RoundedCornerShape(5.dp))
                    .background(Color(0xFF100C09))
                    .border(1.dp, if (active) CrateGold else Color(0xFF3E3022), RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (sleeveImg != null) {
                    Image(sleeveImg, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                if (cover == null) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Color(0xCC120D09)).padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        BasicText(
                            title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = CrateGold, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                        )
                    }
                }
            }
        }
        BasicText(
            if (active) "▶ $title" else title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = if (active) CrateGold else CrateCream, fontSize = 13.sp, fontWeight = FontWeight.Bold),
        )
        BasicText(
            subtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = CrateGoldDim, fontSize = 11.sp),
        )
    }
}

@Composable
private fun SideHeader(label: String) {
    BasicText(
        label.uppercase(),
        Modifier.padding(top = 4.dp, bottom = 2.dp),
        style = TextStyle(color = CrateGold, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp),
    )
}

@Composable
private fun TrackRow(track: HopTrack, active: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) CrateCardActive else CrateCard)
            .border(1.dp, if (active) CrateGold else CrateBorder.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            if (active) "▶" else if (track.trackNumber > 0) "${track.trackNumber}." else "•",
            Modifier.width(26.dp),
            style = TextStyle(color = if (active) CrateGold else CrateGoldDim, fontSize = 12.sp, fontWeight = FontWeight.Bold),
        )
        Column(Modifier.weight(1f)) {
            BasicText(
                track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = if (active) CrateGold else CrateCream, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            val meta = listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · ")
            if (meta.isNotBlank()) {
                BasicText(
                    meta,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGoldDim, fontSize = 11.sp),
                )
            }
        }
    }
}

@Composable
internal fun CratePill(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (active) CrateGold else CrateCard)
            .border(1.dp, if (active) CrateGold else CrateBorder, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        BasicText(
            text,
            maxLines = 1,
            style = TextStyle(color = if (active) Color(0xFF1A120C) else CrateCream, fontSize = 11.sp, fontWeight = FontWeight.Bold),
        )
    }
}
