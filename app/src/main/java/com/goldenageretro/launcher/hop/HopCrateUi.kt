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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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

internal enum class CrateViewMode { ALBUMS, RECORDS, LIST }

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
    val onDeckControl: (HopControl) -> Unit,
) {
    fun sameData(other: ThorHopDeckState): Boolean =
        art === other.art && table === other.table &&
            crateCount == other.crateCount && crateIndex == other.crateIndex &&
            focus == other.focus
}

/**
 * Full-screen edge-to-edge interactive GoldenAge Records turntable hosted on the lower touchscreen of
 * dual-screen handhelds (AYN Thor 1240x1080 & Anbernic RG DS 640x480).
 */
@Composable
internal fun HopLowerTurntableDeck(state: ThorHopDeckState, bus: ThorDeckBus) {
    val measurer = rememberTextMeasurer(cacheSize = 48)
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

    Canvas(
        Modifier.fillMaxSize().background(Color(0xFF0C0A08))
            .pointerInput(state.art, state.table) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val layout = HopLayout(state.art.manifest, size.toSize(), deckOnly = true)
                    val point = layout.deck(down.position)
                    val control = layout.controlAt(point)
                    when {
                        onArm(state.table, state.art.manifest, point) -> dragArm(state.table, layout, down)
                        control == HopControl.PITCH -> dragDeckPitch(state.table, layout, down)
                        control != null -> bus.hopSlot.act { currentOnControl(control) }
                        else -> scratch(state.table, layout, down)
                    }
                }
            },
    ) {
        val now = frameTick
        val vinylState = latest[0] ?: state.table.engine.state()
        val layout = HopLayout(state.art.manifest, size, deckOnly = true)
        drawHopDeckOnly(
            HopScene(
                art = state.art,
                layout = layout,
                table = state.table,
                state = vinylState,
                nowNanos = now,
                words = state.words,
                text = measurer,
                focus = state.focus?.takeIf { it in HopLayout.DECK_ONLY_CONTROLS },
                crateCount = state.crateCount,
                crateIndex = state.crateIndex,
            ),
        )
    }
}

/**
 * Dual-screen Upper Display Showcase (AYN Thor / RG DS top screen):
 * Live Analog Stereo VU Meters + Now Spinning + Pitch ±8% Strobe Sync Console + Full 16:9 Album Sleeve Crate.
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
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    var viewMode by remember { mutableStateOf(CrateViewMode.ALBUMS) }
    var userPickedTab by remember { mutableStateOf(false) }
    var openAlbumKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(albums.size) {
        if (!userPickedTab && albums.isNotEmpty()) {
            viewMode = if (albums.size > 1) CrateViewMode.ALBUMS else CrateViewMode.RECORDS
        }
    }
    val selectedAlbum = remember(albums, openAlbumKey) { albums.firstOrNull { it.key == openAlbumKey } }
    val playingRecord = table.record
    val nowTitle = playingRecord?.info?.title ?: playingRecord?.track?.title.orEmpty()
    val nowArtist = playingRecord?.info?.artist ?: playingRecord?.track?.artist.orEmpty()
    val synced = table.strobeLocked && table.pitchPercent == 0f

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF231A13), CrateBg)))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top Vintage Hi-Fi Instrument Console: Live VU Meters + Now Spinning + Pitch ±8% Strobe Sync
        Row(
            Modifier.fillMaxWidth().height(98.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(CrateCard)
                .border(1.dp, CrateBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Canvas(Modifier.width(235.dp).fillMaxHeight()) {
                drawHopVuMetersBox(art, state, measurer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(
                    nowTitle.ifBlank { stringResource(R.string.hop_deck_idle) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGold, fontSize = 17.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                val timeStr = if (table.sampleRate > 0 && table.totalFrames > 0) {
                    val posSec = (state.position / table.sampleRate).toInt().coerceAtLeast(0)
                    val totSec = (table.totalFrames / table.sampleRate).toInt().coerceAtLeast(0)
                    "${posSec / 60}:${(posSec % 60).toString().padStart(2, '0')} / ${totSec / 60}:${(totSec % 60).toString().padStart(2, '0')}"
                } else ""
                val subtitle = listOf(nowArtist, timeStr, if (tracks.isNotEmpty()) "${activeIndex + 1} / ${tracks.size}" else "")
                    .filter(String::isNotBlank).joinToString("  ·  ")
                BasicText(
                    subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateCream, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CratePill(stringResource(R.string.hop_vinyl), active = table.authentic) { table.chooseAuthentic(!table.authentic) }
                    CratePill(stringResource(R.string.hop_reverse), active = table.reverse) { table.chooseReverse(!table.reverse) }
                    CratePill(stringResource(R.string.hop_single), active = table.format == HopFormat.SINGLE) {
                        table.chooseFormat(if (table.format == HopFormat.LP) HopFormat.SINGLE else HopFormat.LP)
                    }
                    CratePill(
                        stringResource(if (table.settings.crackleEnabled) R.string.hop_deck_crackle_on else R.string.hop_deck_crackle_off),
                        active = table.settings.crackleEnabled,
                    ) { table.updateSettings(table.settings.copy(crackleEnabled = !table.settings.crackleEnabled)) }
                }
            }
            // Strobe Pitch Sync trim block (adjusts bottom turntable's illuminated rim strobe dots in real time!)
            Column(
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF19130E))
                    .border(1.dp, if (synced) CrateGreen.copy(alpha = 0.7f) else CrateBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                BasicText(
                    if (synced) "● STROBE SYNC" else "PITCH ${"%+.1f".format(table.pitchPercent)}%",
                    style = TextStyle(
                        color = if (synced) CrateGreen else if (table.motor) CrateAmber else CrateGoldDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    CratePill("-0.5%", active = false) { table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT) }
                    CratePill("0%", active = table.pitchPercent == 0f) { table.resetPitch() }
                    CratePill("+0.5%", active = false) { table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT) }
                }
            }
        }

        // Crate Header Bar
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                stringResource(R.string.hop_crate_title),
                style = TextStyle(color = CrateGold, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
            )
            BasicText(
                folderLabel?.let { "· $it (${tracks.size} records)" } ?: "(${tracks.size} records)",
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = CrateGoldDim, fontSize = 12.sp),
            )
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
            CratePill(stringResource(R.string.hop_crate_choose_folder), active = false, onClick = onChooseFolder)
            CratePill(stringResource(R.string.hop_crate_close), active = true, onClick = onClose)
        }

        // Main 16:9 Album Sleeve Crate & Record Carousel / List Browser
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CrateBrowserBody(
                tracks = tracks,
                albums = albums,
                activeIndex = activeIndex,
                viewMode = viewMode,
                selectedAlbum = selectedAlbum,
                scanning = scanning,
                art = art,
                largeSleeves = true,
                onOpenAlbum = { openAlbumKey = it },
                onPickTrack = onSelectTrack,
            )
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
    onOpenAlbum: (String?) -> Unit,
    onPickTrack: (Int) -> Unit,
) {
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
        viewMode == CrateViewMode.ALBUMS && selectedAlbum == null -> {
            LazyRow(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(albums, key = { _, a -> a.key }) { idx, album ->
                    val activeInAlbum = tracks.getOrNull(activeIndex)?.let { cur -> album.tracks.any { it.uri == cur.uri } } == true
                    VinylSleeveCard(
                        coverTrack = album.coverTrack,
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
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CratePill("← Albums", active = false) { onOpenAlbum(null) }
                    BasicText(
                        selectedAlbum.title,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = CrateGold, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                    )
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item(key = "side-a-header") { SideHeader(stringResource(R.string.hop_crate_side_a)) }
                    itemsIndexed(selectedAlbum.sideA, key = { i, t -> "a-$i-${t.uri}" }) { _, tr ->
                        val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                        TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onPickTrack(globalIdx) }
                    }
                    if (selectedAlbum.sideB.isNotEmpty()) {
                        item(key = "side-b-header") { SideHeader(stringResource(R.string.hop_crate_side_b)) }
                        itemsIndexed(selectedAlbum.sideB, key = { i, t -> "b-$i-${t.uri}" }) { _, tr ->
                            val globalIdx = tracks.indexOfFirst { it.uri == tr.uri }
                            TrackRow(tr, active = globalIdx == activeIndex) { if (globalIdx >= 0) onPickTrack(globalIdx) }
                        }
                    }
                }
            }
        }
        viewMode == CrateViewMode.RECORDS -> {
            LazyRow(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(tracks, key = { i, t -> "rec-$i-${t.uri}" }) { idx, tr ->
                    val sub = listOf(tr.artist, tr.album).filter(String::isNotBlank).joinToString(" · ")
                    VinylSleeveCard(
                        coverTrack = tr,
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

/** Tactile physical record sleeve card with real embedded/folder cover art and a peeking black vinyl LP edge. */
@Composable
private fun VinylSleeveCard(
    coverTrack: HopTrack,
    title: String,
    subtitle: String,
    sleeveIndex: Int,
    active: Boolean,
    large: Boolean,
    art: HopArt?,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val key = coverTrack.uri.toString()
    val cover by produceState(initialValue = CrateArtCache.get(key), key1 = key) {
        if (value == null) {
            val loaded = HopCrate.describe(context, coverTrack).art
            if (loaded != null) {
                CrateArtCache.put(key, loaded)
                value = loaded
            }
        }
    }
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
private fun CratePill(text: String, active: Boolean, onClick: () -> Unit) {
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
