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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
internal object CrateArtCache {
    private val cache = LruCache<String, ImageBitmap>(48)
    fun get(key: String, artVer: Long): ImageBitmap? = cache.get("$artVer:$key")

    fun put(key: String, artVer: Long, bmp: ImageBitmap) {
        cache.put("$artVer:$key", bmp)
    }
    fun clear() {
        synchronized(cache) {
            cache.evictAll()
        }
    }
}

/**
 * Shared live deck state published by HopScreen to the lower touchscreen on dual-screen handhelds (Thor / RG DS).
 * The lower display hosts the full-screen interactive GoldenAge Records turntable while the upper display hosts
 * the Album Sleeve Crate, Side A/B browser, live VU meters, and Pitch ±8% Strobe Sync console.
 */
internal data class ThorHopDeckState(
    val onSearch: () -> Unit,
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
    val onPlayTrack: (HopTrack, Boolean) -> Unit = { _, _ -> },
    val onChooseFolder: () -> Unit = {},
    val onOpenNetwork: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onSwapScreens: () -> Unit = {},
    val onPrevTrack: () -> Unit = {},
    val onNextTrack: () -> Unit = {},
    val onFlipTapeSide: () -> Unit = {},
    val onFlipVinylSide: () -> Unit = {},
    val onCommitTapeWindSeek: (Float) -> Unit = {},
) {
    fun sameData(other: ThorHopDeckState): Boolean =
        art === other.art && table === other.table &&
            crateCount == other.crateCount && crateIndex == other.crateIndex &&
            focus == other.focus && playerOnTopScreen == other.playerOnTopScreen &&
            tracks === other.tracks && albums === other.albums &&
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
    val currentOnControl by rememberUpdatedState(state.onDeckControl)

    if (state.playerOnTopScreen) {
        // Performance-critical dual-screen split:
        // - `vuLiveState` updates at 60fps and is read ONLY inside the VU meter `Canvas` draw block (ZERO recompositions!).
        // - `uiCoarseState` updates only when playback status or integer second changes (~1Hz, NOT 60Hz!), keeping
        //   the 50/50 media shelf AND Full-Screen 3D Showcase at silky locked 60fps while music plays on the top OLED!
        val vuLiveState = remember(state.table) { mutableStateOf(state.table.engine.state()) }
        var uiCoarseState by remember(state.table) { mutableStateOf(state.table.engine.state()) }
        LaunchedEffect(state.table) {
            var lastSec = -1
            var lastPlaying = false
            var lastVuNs = 0L
            while (true) {
                withFrameNanos { now ->
                    val profile = state.table.performanceGovernor.activeProfile
                    val vuDue = lastVuNs == 0L || (now - lastVuNs) >= (profile.vuIntervalNs * 0.85).toLong()
                    if (!vuDue) return@withFrameNanos
                    lastVuNs = now
                    val st = state.table.engine.state()
                    vuLiveState.value = st
                    val sr = state.table.sampleRate
                    val sec = if (sr > 0) (state.table.playbackFrame(st) / sr).toInt() else 0
                    val playing = state.table.isActivelyPlaying(st)
                    if (sec != lastSec || playing != lastPlaying) {
                        lastSec = sec
                        lastPlaying = playing
                        uiCoarseState = st
                    }
                }
                val st = vuLiveState.value
                val armSettled = (state.table.armMode == ArmMode.REST && state.table.lift <= 0f) ||
                    (state.table.armMode == ArmMode.CUED && state.table.lift >= 1f)
                val still = !state.table.motor && st.rate == 0.0 && !st.touching &&
                    armSettled && state.table.arrival >= 1f && state.table.flipProgress >= 1f && !state.table.unloading
                if (still) {
                    lastVuNs = 0L
                    delay(120L)
                }
            }
        }
        HopZoomableStage(resetKey = state.table.settings.deckMode) {
            HopUpperDualScreen(
                onSearch = { bus.hopSlot.act { it.onSearch() } },
                art = state.art,
                table = state.table,
                state = uiCoarseState,
                getLiveVuState = { vuLiveState.value },
                tracks = state.tracks,
                albums = state.albums,
                activeIndex = state.crateIndex,
                folderLabel = state.folderLabel,
                scanning = state.scanning,
                onSelectTrack = { idx -> bus.hopSlot.act { it.onSelectTrack(idx) } },
                onPlayTrack = { tr, play -> bus.hopSlot.act { it.onPlayTrack(tr, play) } },
                onChooseFolder = { bus.hopSlot.act { it.onChooseFolder() } },
                onOpenNetwork = { bus.hopSlot.act { it.onOpenNetwork() } },
                onClose = { bus.hopSlot.act { it.onClose() } },
                onSwapScreens = { bus.hopSlot.act { it.onSwapScreens() } },
                onPrevTrack = { bus.hopSlot.act { it.onPrevTrack() } },
                onNextTrack = { bus.hopSlot.act { it.onNextTrack() } },
                onDeckControl = { ctrl -> bus.hopSlot.act { it.onDeckControl(ctrl) } },
                onFlipTapeSide = { bus.hopSlot.act { it.onFlipTapeSide() } },
                onFlipVinylSide = { bus.hopSlot.act { it.onFlipVinylSide() } },
                onCommitTapeWindSeek = { prog -> bus.hopSlot.act { it.onCommitTapeWindSeek(prog) } },
            )
        }
        return
    }

    val tickState = remember { mutableLongStateOf(0L) }
    val liveVinylState = remember(state.table) { mutableStateOf(state.table.engine.state()) }
    LaunchedEffect(state.table) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { now ->
                val profile = state.table.performanceGovernor.activeProfile
                if (lastNs != 0L && (now - lastNs) < (profile.frameIntervalNs * 0.85).toLong()) {
                    return@withFrameNanos
                }
                lastNs = now
                liveVinylState.value = state.table.engine.state()
                tickState.longValue = now
            }
            val st = liveVinylState.value
            val armSettled = (state.table.armMode == ArmMode.REST && state.table.lift <= 0f) ||
                (state.table.armMode == ArmMode.CUED && state.table.lift >= 1f)
            val still = !state.table.motor && st.rate == 0.0 && !st.touching &&
                armSettled && state.table.arrival >= 1f && state.table.flipProgress >= 1f && !state.table.unloading
            if (still) {
                lastNs = 0L
                delay(120L)
            }
        }
    }

    HopDeckPlayerSurface(
        art = state.art,
        table = state.table,
        words = state.words,
        getVinylState = { liveVinylState.value },
        getFrameTick = { tickState.longValue },
        crateCount = state.crateCount,
        crateIndex = state.crateIndex,
        activeAlbum = state.activeAlbum,
        focus = state.focus,
        onDeckControl = { ctrl -> bus.hopSlot.act { it.onDeckControl(ctrl) } },
        onPrevTrack = { bus.hopSlot.act { it.onPrevTrack() } },
        onNextTrack = { bus.hopSlot.act { it.onNextTrack() } },
        onFlipTapeSide = { bus.hopSlot.act { it.onFlipTapeSide() } },
        onFlipVinylSide = { bus.hopSlot.act { it.onFlipVinylSide() } },
        onCommitTapeWindSeek = { prog -> bus.hopSlot.act { it.onCommitTapeWindSeek(prog) } },
    )
}

/** Shared full-screen interactive Vinyl / GoldenAge Digital CD / GoldenAge Tape deck surface (top OR bottom display). */
@Composable
internal fun HopDeckPlayerSurface(
    art: HopArt,
    table: HopTurntable,
    words: HopWords,
    getVinylState: () -> VinylState,
    getFrameTick: () -> Long,
    crateCount: Int,
    crateIndex: Int,
    activeAlbum: HopAlbum?,
    focus: HopControl?,
    onDeckControl: (HopControl) -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onFlipTapeSide: () -> Unit,
    onFlipVinylSide: () -> Unit = {},
    onCommitTapeWindSeek: (Float) -> Unit,
) {
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val currentOnControl by rememberUpdatedState(onDeckControl)
    val currentOnFlipVinyl by rememberUpdatedState(onFlipVinylSide)
    val lastPlatterTap = remember { LongArray(1) }
    val lastPlatterPos = remember { arrayOf(Offset.Zero) }

    HopZoomableStage(resetKey = table.settings.deckMode) {
        if (table.settings.deckMode == HopDeckMode.TAPE) {
            HopTapePlayerStage(
                art = art,
                table = table,
                activeAlbum = activeAlbum,
                getVinylState = getVinylState,
                machine = table.tapeMachine,
                onFlipSide = onFlipTapeSide,
                onCommitWindSeek = onCommitTapeWindSeek,
            )
        } else if (table.settings.deckMode == HopDeckMode.CD) {
            HopCdPlayerStage(
                art = art,
                table = table,
                getVinylState = getVinylState,
                machine = table.cdMachine,
                activeTrackIndex = crateIndex,
                trackCount = crateCount,
                activeAlbum = activeAlbum,
                onPrevTrack = onPrevTrack,
                onNextTrack = onNextTrack,
            )
        } else {
            Box(Modifier.fillMaxSize()) {
                Canvas(
                    Modifier.fillMaxSize().background(Color(0xFF0C0A08))
                        .pointerInput(art, table) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (table.settings.lowAngleView) {
                                    val hit = HopLowAngleStage.hitControl(
                                        size.toSize(), down.position, table.needleCamera,
                                    )
                                    if (hit != null) {
                                        if (awaitCleanSingleTap(down)) currentOnControl(hit)
                                        return@awaitEachGesture
                                    }
                                    if (!table.motor && tryPlatterDoubleTapFlip(down, lastPlatterTap, lastPlatterPos, currentOnFlipVinyl)) {
                                        return@awaitEachGesture
                                    }
                                    scratch(table, HopLayout(art.manifest, size.toSize(), deckOnly = true), down)
                                    return@awaitEachGesture
                                }
                                val layout = HopLayout(art.manifest, size.toSize(), deckOnly = true)
                                val point = layout.deck(down.position)
                                val control = layout.controlAt(point)
                                when {
                                    onArm(table, art.manifest, point) -> dragArm(table, layout, down)
                                    control == HopControl.PITCH -> dragDeckPitch(table, layout, down)
                                    control != null -> if (awaitCleanSingleTap(down)) currentOnControl(control)
                                    !table.motor && tryPlatterDoubleTapFlip(down, lastPlatterTap, lastPlatterPos, currentOnFlipVinyl) -> Unit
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
                        state = getVinylState(),
                        nowNanos = getFrameTick(),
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
                if (table.settings.lowAngleView) {
                    HopVinylCloseUpOverlay(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp, start = 12.dp, end = 12.dp),
                        table = table,
                        onDeckControl = currentOnControl,
                        onFlipVinylSide = currentOnFlipVinyl,
                    )
                }
            }
        }
    }
}

@Composable
internal fun HopVinylCloseUpOverlay(
    modifier: Modifier,
    table: HopTurntable,
    onDeckControl: (HopControl) -> Unit,
    onFlipVinylSide: () -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    val playing = table.motor && table.armMode == ArmMode.DOWN
    val armRaised = table.armMode != ArmMode.DOWN
    val sideChar = if (table.record?.isSideB == true) "B" else "A"
    val is45 = table.platterRpm == com.goldenageretro.vinyl.Rpm.RPM_45
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xC814100C))
            .border(1.dp, CrateBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CratePill(if (playing) "■ Stop" else "▶ Play", active = playing) {
            onDeckControl(if (playing) HopControl.STOP else HopControl.START)
        }
        if (expanded) {
            CratePill(if (armRaised) "▼ Arm" else "▲ Arm", active = !armRaised) { onDeckControl(HopControl.CUE) }
            CratePill("↻ Flip $sideChar", active = table.record?.isSideB == true, onClick = onFlipVinylSide)
            CratePill(if (is45) "45" else "33⅓", active = is45) { onDeckControl(if (is45) HopControl.SPEED_33 else HopControl.SPEED_45) }
            val needleActive = table.needleCamera && table.record != null &&
                table.armMode in listOf(ArmMode.DOWN, ArmMode.LANDING, ArmMode.CUED, ArmMode.RUNOUT)
            CratePill("Needle", active = needleActive) {
                table.needleCamera = !table.needleCamera
            }
            CratePill("Overhead", active = false) {
                table.needleCamera = false
                table.updateSettings(table.settings.copy(lowAngleView = false))
            }
        }
        CratePill(if (expanded) "▴" else "▾", active = false) { expanded = !expanded }
    }
}

@Composable
private fun HopSourceFilterAndPagerRow(
    sourceFilter: String,
    roots: List<HopNetworkFolderRoot>,
    page: HopNetworkIndexDb.TrackPageResult,
    large: Boolean,
    onSelect: (String) -> Unit,
    onOpenNetwork: () -> Unit,
    search: @Composable () -> Unit,
    onLoadMore: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        search()
        Box(Modifier.weight(1f)) {
            HopSourceFilterStrip(
                selected = sourceFilter,
                roots = roots,
                large = large,
                onSelect = onSelect,
                onOpenNetwork = onOpenNetwork,
            )
        }
        if (page.hasMore) {
            CratePill(
                text = "Load More (${page.nextOffset}/${page.totalTracks})",
                active = true,
                large = large,
                onClick = onLoadMore,
            )
        }
    }
}

/** Pure JVM-testable browse-source filter resolver keeping local evidence for filtered offline badges (INV-5D-06). */
internal fun <T> mergeScopedNetworkBrowseItems(
    sourceFilter: String,
    localOnly: List<T>,
    networkItems: List<T>,
    localUriOf: (T) -> String,
    networkKeyOf: (T) -> String,
    copyRecords: Map<String, HopLocalCopyRecord>,
    activeTree: String?,
    markLocalWithNetworkLink: (T, T) -> T,
    markNetworkHasOfflineCopy: (T) -> T,
    verifyLocalContent: (HopLocalCopyRecord, T, T) -> Boolean,
): List<T> = HopUnifiedLibraryMerger.mergeUnifiedItems(
    localItems = localOnly,
    networkItems = networkItems,
    localUriOf = localUriOf,
    networkKeyOf = networkKeyOf,
    copyRecords = copyRecords,
    preferLocalInUnified = sourceFilter == "ALL",
    markLocalWithNetworkLink = markLocalWithNetworkLink,
    markNetworkHasOfflineCopy = markNetworkHasOfflineCopy,
    expectedTreeUri = activeTree,
    isTrustedRecord = verifyLocalContent,
)

internal fun mergeScopedNetworkBrowseTracks(
    sourceFilter: String,
    localOnly: List<HopTrack>,
    networkTracks: List<HopTrack>,
    copyRecords: Map<String, HopLocalCopyRecord>,
    activeTree: String?,
    verifyLocalContent: (HopLocalCopyRecord, HopTrack, HopTrack) -> Boolean,
): List<HopTrack> = mergeScopedNetworkBrowseItems(
    sourceFilter = sourceFilter,
    localOnly = localOnly,
    networkItems = networkTracks,
    localUriOf = { it.uri.toString() },
    networkKeyOf = { HopUnifiedLibraryMerger.canonicalDownloadKey(it) },
    copyRecords = copyRecords,
    activeTree = activeTree,
    markLocalWithNetworkLink = { local, net ->
        local.copy(
            hasLocalCopy = true,
            sourceAvailable = true,
            linkedNetworkSourceName = net.sourceName,
            linkedNetworkSourceKind = net.sourceKind,
            linkedNetworkSourceId = net.sourceId,
            linkedNetworkUri = net.uri,
            linkedNetworkAvailable = net.sourceAvailable,
            folderArtUri = local.folderArtUri ?: net.folderArtUri,
            backArtUri = local.backArtUri ?: net.backArtUri,
        )
    },
    markNetworkHasOfflineCopy = { net -> net.copy(hasLocalCopy = true) },
    verifyLocalContent = verifyLocalContent,
)

private fun resolveFilteredBrowseTracks(
    tracks: List<HopTrack>,
    sourceFilter: String,
    scopedNetPage: HopNetworkIndexDb.TrackPageResult,
    browseLimit: Int,
): List<HopTrack> = when {
    sourceFilter == "LOCAL" || sourceFilter == "SD_CARD" -> filterTracksBySource(tracks, sourceFilter)
    sourceFilter != "ALL" -> scopedNetPage.tracks
    browseLimit > HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW && scopedNetPage.tracks.isNotEmpty() -> scopedNetPage.tracks
    else -> tracks
}

@Composable
private fun rememberScopedNetworkPage(
    sourceFilter: String,
    browseLimit: Int,
    tracks: List<HopTrack>,
    netRoots: List<HopNetworkFolderRoot>,
): HopNetworkIndexDb.TrackPageResult {
    val ctx = LocalContext.current
    val netManager = remember(ctx) { HopNetworkLibraryManager.shared(ctx) }
    val downloader = remember(ctx) { HopNetworkDownloader.shared(ctx) }
    val netIdxVer by netManager.indexVersionFlow.collectAsState()
    val localDlVer by downloader.localChangeVersionFlow.collectAsState()
    val localOnly = remember(tracks) { tracks.filter { !it.isNetwork } }
    val scopedNetPage by produceState(
        initialValue = HopNetworkIndexDb.TrackPageResult(emptyList(), false, 0, 0),
        key1 = sourceFilter,
        key2 = "$browseLimit|$netIdxVer|$localDlVer|${netRoots.size}|${localOnly.size}",
    ) {
        value = if (sourceFilter == "LOCAL" || sourceFilter == "SD_CARD") {
            HopNetworkIndexDb.TrackPageResult(emptyList(), false, 0, 0)
        } else {
            withContext(Dispatchers.IO) {
                val rootIds: Set<String>? = when {
                    sourceFilter.startsWith("ROOT:") -> setOf(sourceFilter.removePrefix("ROOT:"))
                    sourceFilter == "NAS" -> {
                        val nasProfiles = netManager.profiles().filter { it.enabled && it.sourceKind == HopSourceKind.NAS }.map { it.id }.toSet()
                        netRoots.filter { it.enabled && it.profileId in nasProfiles }.map { it.id }.toSet()
                    }
                    sourceFilter == "NET" || sourceFilter == "NETWORK_SHARE" -> {
                        val shareProfiles = netManager.profiles().filter { it.enabled && it.sourceKind == HopSourceKind.NETWORK_SHARE }.map { it.id }.toSet()
                        netRoots.filter { it.enabled && it.profileId in shareProfiles }.map { it.id }.toSet()
                    }
                    sourceFilter != "ALL" && netRoots.any { it.id == sourceFilter } -> setOf(sourceFilter)
                    else -> null
                }
                val page = netManager.loadCachedNetworkTracksPage(filterRootIds = rootIds, limit = browseLimit, offset = 0)
                if (sourceFilter == "ALL" && browseLimit <= HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW) {
                    page
                } else {
                    val activeTree = HopCrate.savedFolder(ctx)?.toString()
                    val copyRecords = runCatching { downloader.registry.allRecords() }.getOrDefault(emptyMap())
                    val merged = mergeScopedNetworkBrowseTracks(
                        sourceFilter = sourceFilter,
                        localOnly = localOnly,
                        networkTracks = page.tracks,
                        copyRecords = copyRecords,
                        activeTree = activeTree,
                        verifyLocalContent = { rec, loc, netTrack ->
                            downloader.verifyRecordForBrowse(rec, loc, netTrack, activeTree)
                        },
                    )
                    page.copy(tracks = merged)
                }
            }
        }
    }
    return scopedNetPage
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
    onSearch: () -> Unit,
    art: HopArt,
    table: HopTurntable,
    state: VinylState,
    tracks: List<HopTrack>,
    albums: List<HopAlbum>,
    activeIndex: Int,
    folderLabel: String?,
    scanning: Boolean,
    onSelectTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit = { _, _ -> },
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onClose: () -> Unit,
    onSwapScreens: () -> Unit = {},
    onPrevTrack: () -> Unit = {},
    onNextTrack: () -> Unit = {},
    onDeckControl: (HopControl) -> Unit = {},
    onFlipTapeSide: () -> Unit = {},
    onFlipVinylSide: () -> Unit = {},
    onCommitTapeWindSeek: (Float) -> Unit = {},
    getLiveVuState: () -> VinylState = { state },
) {
    var viewMode by remember { mutableStateOf(CrateViewMode.ALBUMS) }
    var userPickedTab by remember { mutableStateOf(false) }
    var openAlbumKey by remember { mutableStateOf<String?>(null) }
    var fullWidthInspecting by remember { mutableStateOf(false) }
    var controlsExpanded by remember { mutableStateOf(false) }
    var fullscreenAlbumKey by remember { mutableStateOf<String?>(null) }
    var fullscreenStartVu by remember { mutableStateOf(false) }
    val sourceFilter = table.shelfMemory.filter
    val browseLimit = table.shelfMemory.limit
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val netManager = remember(ctx) { HopNetworkLibraryManager.shared(ctx) }
    val netRoots by netManager.rootsFlow.collectAsState()
    val scopedNetPage = rememberScopedNetworkPage(sourceFilter, browseLimit, tracks, netRoots)
    val filteredTracks = remember(tracks, sourceFilter, scopedNetPage, browseLimit) {
        resolveFilteredBrowseTracks(tracks, sourceFilter, scopedNetPage, browseLimit)
    }
    val filteredAlbums = remember(albums, filteredTracks, sourceFilter, browseLimit) {
        if (sourceFilter == "ALL" && browseLimit <= HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW) albums
        else HopCrate.groupAlbums(filteredTracks)
    }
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
    val fullscreenAlbum = remember(filteredAlbums, fullscreenAlbumKey) { filteredAlbums.firstOrNull { it.key == fullscreenAlbumKey } }
    if (fullscreenAlbum != null) {
        val curAlbIdx = remember(filteredAlbums, fullscreenAlbum.key) {
            filteredAlbums.indexOfFirst { it.key == fullscreenAlbum.key }.coerceAtLeast(0)
        }
        HopFullscreenAlbumHost(
            album = fullscreenAlbum, albumNumber = curAlbIdx + 1, albumCount = filteredAlbums.size,
            table = table, state = state, getLiveVuState = getLiveVuState, initialShowVu = fullscreenStartVu,
            art = art, onDeckControl = onDeckControl,
            onPrevAlbum = { if (filteredAlbums.size > 1) fullscreenAlbumKey = filteredAlbums[(curAlbIdx - 1 + filteredAlbums.size) % filteredAlbums.size].key },
            onNextAlbum = { if (filteredAlbums.size > 1) fullscreenAlbumKey = filteredAlbums[(curAlbIdx + 1) % filteredAlbums.size].key },
            onPlayTrack = onPlayTrack, onCommitTapeWindSeek = onCommitTapeWindSeek,
            onMinimize = { fullscreenAlbumKey = null; fullscreenStartVu = false },
        )
        return
    }
    val selectedAlbum = remember(filteredAlbums, openAlbumKey) { filteredAlbums.firstOrNull { it.key == openAlbumKey } }
    // Adaptive pill sizing: generous large pills on Thor (1240×1080), compact legible pills on RG DS (640×480).
    val largePills = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() >= 440.dp }

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF231A13), CrateBg)))
            .padding(horizontal = if (largePills) 12.dp else 7.dp, vertical = if (largePills) 8.dp else 5.dp),
        verticalArrangement = Arrangement.spacedBy(if (largePills) 8.dp else 5.dp),
    ) {
        // 1. Always-visible SINGLE High-Value Bar (essential playback + Controls drawer — Load/Unload lives right on each cover!)
        HopPrimaryTransportBar(
            table = table,
            state = state,
            onSwapScreens = onSwapScreens,
            controlsExpanded = controlsExpanded,
            onToggleControls = { controlsExpanded = !controlsExpanded },
            onDeckControl = onDeckControl,
            onPrevTrack = onPrevTrack,
            onNextTrack = onNextTrack,
            onFlipVinylSide = onFlipVinylSide,
            onCommitTapeWindSeek = onCommitTapeWindSeek,
        )

        // Deck, view, library and exit actions live in the drawer.
        AnimatedVisibility(
            visible = controlsExpanded,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            HopCollapsibleControlDrawer(
                table = table,
                albums = albums,
                viewMode = viewMode,
                large = largePills,
                onSelectDeck = { mode ->
                    table.updateSettings(table.settings.copy(deckMode = mode))
                    val curAlb = HopDiscQueue.resolvePosition(albums, tracks, table.record?.track, activeIndex).album
                    if (curAlb != null) {
                        val canonKey = HopCrate.canonicalAlbumKey(curAlb.coverTrack)
                        scope.launch(Dispatchers.IO) {
                            netManager.mediumStore.set(curAlb.key, mode)
                            if (canonKey != curAlb.key) netManager.mediumStore.set(canonKey, mode)
                        }
                    }
                    userPickedTab = true
                    fullWidthInspecting = false
                    openAlbumKey = null
                    viewMode = when (mode) {
                        HopDeckMode.CD -> CrateViewMode.JEWEL
                        HopDeckMode.TAPE -> CrateViewMode.TAPE_CASES
                        HopDeckMode.VINYL -> CrateViewMode.ALBUMS
                    }
                },
                onSelectView = { mode ->
                    userPickedTab = true
                    fullWidthInspecting = false
                    viewMode = mode
                    openAlbumKey = null
                },
                onDeckControl = onDeckControl,
                onFlipTapeSide = onFlipTapeSide,
                onChooseFolder = onChooseFolder,
                onOpenNetwork = onOpenNetwork,
                onClose = onClose,
            )
        }

        if (netRoots.isNotEmpty() || tracks.isNotEmpty()) {
            HopSourceFilterAndPagerRow(
                sourceFilter = sourceFilter,
                roots = netRoots.filter { it.enabled },
                page = scopedNetPage,
                large = largePills,
                onSelect = { table.shelfMemory.selectSource(it); openAlbumKey = null },
                onOpenNetwork = onOpenNetwork,
                search = {
                    CratePill(stringResource(R.string.hop_search_shortcut), active = false, onClick = onSearch)
                    if (table.record != null) PocketWatchButton { table.onPocketWatch?.invoke() }
                },
                onLoadMore = { table.shelfMemory.limit += HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW },
            )
        }

        val discPos = HopDiscQueue.resolvePosition(albums, tracks, table.record?.track, activeIndex)
        val consoleIdx = if (table.settings.deckMode == HopDeckMode.CD && discPos.trackIndexInAlbum >= 0) discPos.trackIndexInAlbum else activeIndex
        val consoleCount = if (table.settings.deckMode == HopDeckMode.CD && discPos.albumTrackCount > 0) discPos.albumTrackCount else tracks.size

        // 3. Full-height 50 / 50 Immersion Stage: Giant Stacked L/R VU Tower (left) + Vertical Media Art Shelf (right)!
        HopDualImmersionBody(
            art = art,
            table = table,
            state = state,
            getLiveVuState = getLiveVuState,
            tracks = tracks,
            filteredTracks = filteredTracks,
            albums = albums,
            filteredAlbums = filteredAlbums,
            selectedAlbum = selectedAlbum,
            activeIndex = activeIndex,
            consoleIdx = consoleIdx,
            consoleCount = consoleCount,
            discPos = discPos,
            viewMode = viewMode,
            scanning = scanning,
            largePills = largePills,
            fullWidthInspecting = fullWidthInspecting,
            onExpandVu = {
                val target = discPos.album?.let { a -> filteredAlbums.firstOrNull { it.key == a.key } } ?: filteredAlbums.firstOrNull()
                if (target != null) {
                    fullscreenStartVu = true
                    fullscreenAlbumKey = target.key
                }
            },
            onOpenAlbum = { openAlbumKey = it },
            onSelectTrack = onSelectTrack,
            onPlayTrack = onPlayTrack,
            onExpandAlbum = { album -> fullscreenStartVu = false; fullscreenAlbumKey = album.key },
            onChooseFolder = onChooseFolder, onOpenNetwork = onOpenNetwork,
            onCrateInspectingChanged = { fullWidthInspecting = it }, modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@Composable
private fun HopDualImmersionBody(
    art: HopArt,
    table: HopTurntable,
    state: VinylState,
    getLiveVuState: () -> VinylState,
    tracks: List<HopTrack>,
    filteredTracks: List<HopTrack>,
    albums: List<HopAlbum>,
    filteredAlbums: List<HopAlbum>,
    selectedAlbum: HopAlbum?,
    activeIndex: Int,
    consoleIdx: Int,
    consoleCount: Int,
    discPos: HopDiscQueue.DiscPosition,
    viewMode: CrateViewMode,
    scanning: Boolean,
    largePills: Boolean,
    fullWidthInspecting: Boolean,
    onExpandVu: () -> Unit,
    onOpenAlbum: (String?) -> Unit,
    onSelectTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit,
    onExpandAlbum: (HopAlbum) -> Unit,
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit,
    onCrateInspectingChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(if (largePills) 12.dp else 7.dp),
    ) {
        if (!fullWidthInspecting && viewMode != CrateViewMode.CRATE) {
            HopGiantVuTowerPanel(
                art = art,
                table = table,
                showCover = false,
                state = state,
                getLiveVuState = getLiveVuState,
                activeIndex = consoleIdx,
                trackCount = consoleCount,
                liveTrack = table.record?.track?.let { cur -> tracks.firstOrNull { it.matchesTrack(cur) } },
                onExpandVu = onExpandVu,
                modifier = Modifier.weight(0.48f).fillMaxHeight(),
            )
        }
        Box(Modifier.weight(if (!fullWidthInspecting && viewMode != CrateViewMode.CRATE) 0.52f else 1f).fillMaxHeight()) {
            if (selectedAlbum != null && viewMode != CrateViewMode.LIST) {
                HopSplitTracklistPane(
                    album = selectedAlbum,
                    table = table,
                    tracks = tracks,
                    activeIndex = activeIndex,
                    art = art,
                    onBack = { onOpenAlbum(null) },
                    onPlayTrack = { tr -> onPlayTrack(tr, true) },
                )
            } else {
                CrateBrowserBody(
                    tracks = tracks,
                    displayTracks = filteredTracks,
                    albums = filteredAlbums,
                    activeIndex = activeIndex,
                    viewMode = viewMode,
                    selectedAlbum = null,
                    scanning = scanning,
                    art = art,
                    largeSleeves = true,
                    vertical = true,
                    table = table,
                    vinylState = state,
                    cdMachine = table.cdMachine,
                    tapeMachine = table.tapeMachine,
                    onOpenAlbum = onOpenAlbum,
                    onPickTrack = onSelectTrack,
                    onPlayTrack = onPlayTrack,
                    onExpandAlbum = onExpandAlbum,
                    onChooseFolder = onChooseFolder,
                    onOpenNetwork = onOpenNetwork,
                    onCrateInspectingChanged = onCrateInspectingChanged,
                )
            }
        }
    }
}

/**
 * Single crisp, always-accessible High-Value Bar: Play, Stop, essential physical action (Arm/Lid/Door/Flip),
 * collapsible `Controls ▾` drawer handle, and `Done` — keeps ~90% of the screen pure VU & album immersion!
 */
@Composable
private fun HopPrimaryTransportBar(
    table: HopTurntable,
    state: VinylState,
    onSwapScreens: () -> Unit,
    controlsExpanded: Boolean,
    onToggleControls: () -> Unit,
    onDeckControl: (HopControl) -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onFlipVinylSide: () -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit = {},
) {
    val playing = table.isActivelyPlaying(state)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = hopTransportHeight(maxWidth.value, table.settings.deckMode, LocalDensity.current.fontScale).dp
        val gap = if (maxWidth >= 480.dp) 5.dp else 3.dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap)) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                HopTransportKeys(
                    table, playing, height, onDeckControl, onPrevTrack,
                    onNextTrack, onFlipVinylSide, onCommitTapeWindSeek,
                )
            }
            val compact = this@BoxWithConstraints.maxWidth.value / LocalDensity.current.fontScale.coerceAtLeast(1f) < 390f
            HopBrassButton(if (compact) "⇅ Swap" else "⇅ Swap Screens", active = false, height = height, onClick = onSwapScreens)
            HopBrassButton(if (controlsExpanded) "▲ Controls" else "⚙ Controls ▾",
                active = controlsExpanded, height = height, onClick = onToggleControls)
        }
    }
}

internal fun hopTransportHeight(widthDp: Float, deck: HopDeckMode, fontScale: Float): Int {
    val room = widthDp / fontScale.coerceAtLeast(1f)
    return when {
        room >= 600f -> 38
        room >= 500f && deck == HopDeckMode.VINYL -> 35
        room >= 500f -> 32
        else -> 30
    }
}

@Composable
private fun HopTransportKeys(
    table: HopTurntable,
    playing: Boolean,
    height: androidx.compose.ui.unit.Dp,
    onDeckControl: (HopControl) -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onFlipVinylSide: () -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit = {},
) {
    @Composable
    fun TransportKey(label: String, active: Boolean, onClick: () -> Unit) {
        HopBrassButton(label, active, height, onClick = onClick)
    }
    when (table.settings.deckMode) {
        HopDeckMode.VINYL -> {
            val sideChar = if (table.record?.isSideB == true) "B" else "A"
            TransportKey("▶ Play", active = playing) {
                if (!playing) onDeckControl(HopControl.START)
            }
            TransportKey("■ Stop", active = !playing) {
                if (table.motor || table.armMode != ArmMode.REST) table.stop()
            }
            TransportKey(if (table.armMode == ArmMode.DOWN) "▲ Arm" else "▼ Arm", active = table.armMode == ArmMode.DOWN) {
                onDeckControl(HopControl.CUE)
            }
            TransportKey("↻ Flip $sideChar", active = table.record?.isSideB == true, onClick = onFlipVinylSide)
        }
        HopDeckMode.CD -> {
            val m = table.cdMachine
            @Suppress("UNUSED_EXPRESSION") // Subscribe Compose to CD machine transitions.
            m.stateRevision
            val lidOpen = m.lidState == HopCdLidState.OPEN
            TransportKey(if (playing) "❚❚ Pause" else "▶ Play", active = playing) {
                if (playing) {
                    if (m.onTransportButton(HopCdButton.PAUSE)) table.toggleDigitalPause()
                } else if (m.onTransportButton(HopCdButton.PLAY)) {
                    table.startCleanDigitalPlayback()
                }
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("■ Stop", active = !playing) {
                if (m.onTransportButton(HopCdButton.STOP)) table.stopAndResetDigital()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("⏮", active = false) {
                if (m.onTransportButton(HopCdButton.PREV)) onPrevTrack()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("⏭", active = false) {
                if (m.onTransportButton(HopCdButton.NEXT)) onNextTrack()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey(if (lidOpen) "⏏ Close" else "⏏ Open", active = lidOpen) {
                if (m.requestEjectOrToggleLid(playing || table.motor || table.armMode == ArmMode.CUED)) {
                    table.stopAndResetDigital()
                }
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
        }
        HopDeckMode.TAPE -> {
            val m = table.tapeMachine
            @Suppress("UNUSED_EXPRESSION") // Subscribe Compose to Tape machine transitions.
            m.stateRevision
            val doorOpen = m.doorState == HopTapeDoorState.OPEN
            TransportKey(if (playing) "❚❚ Pause" else "▶ Play", active = playing) {
                if (playing) {
                    if (m.pressTransport(HopTapeButton.PAUSE)) table.toggleDigitalPause()
                } else {
                    val shouldCommitWind = m.transport == HopTapeTransport.FAST_FORWARD ||
                        m.transport == HopTapeTransport.REWIND || m.hasPendingWindSeek
                    if (m.pressTransport(HopTapeButton.PLAY)) {
                        if (shouldCommitWind) {
                            m.clearPendingWindSeek()
                            onCommitTapeWindSeek(HopTapePhysics.canonicalXToSideProgress(m.canonicalX, m.activeSide))
                        } else {
                            table.startCleanDigitalPlayback()
                        }
                    }
                }
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("■ Stop", active = !playing) {
                if (m.pressTransport(HopTapeButton.STOP)) table.stop()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("« Rew", active = m.transport == HopTapeTransport.REWIND) {
                if (m.pressTransport(HopTapeButton.REWIND) && playing) table.stop()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey("FF »", active = m.transport == HopTapeTransport.FAST_FORWARD) {
                if (m.pressTransport(HopTapeButton.FAST_FORWARD) && playing) table.stop()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
            TransportKey(if (doorOpen) "⏏ Close" else "⏏ Open", active = doorOpen) {
                if (m.requestEjectOrToggleDoor(playing || table.motor || table.armMode == ArmMode.CUED)) table.stop()
                for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
            }
        }
    }
}

/**
 * Collapsible brushed-brass Hi-Fi control panel (like a hinged vintage Marantz/McIntosh deck door):
 * folds out smoothly with generous spacing for Deck Mode, View, RPM, Load/Unload, Flip, Crackle, Folder and Games,
 * then tucks cleanly out of sight so the VU meters and artwork remain completely immersive.
 */
@Composable
private fun HopCollapsibleControlDrawer(
    table: HopTurntable,
    albums: List<HopAlbum>,
    viewMode: CrateViewMode,
    large: Boolean,
    onSelectDeck: (HopDeckMode) -> Unit,
    onSelectView: (CrateViewMode) -> Unit,
    onDeckControl: (HopControl) -> Unit,
    onFlipTapeSide: () -> Unit,
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val downloader = remember(context) { HopNetworkDownloader.shared(context) }
    val dlStatus by downloader.statusFlow.collectAsState()
    val scrape by repo.scrapeStatus.collectAsState()
    val gap = if (large) 8.dp else 5.dp
    val rawActiveTrack = table.record?.track
    val activeAlbum = rawActiveTrack?.let { cur -> albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(cur) } } }
    val activeTrack = rawActiveTrack?.let { cur -> activeAlbum?.tracks?.firstOrNull { it.matchesTrack(cur) } } ?: rawActiveTrack
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF281E15), Color(0xFF1A130D))))
            .border(1.5.dp, CrateBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = if (large) 12.dp else 8.dp, vertical = if (large) 10.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (large) 8.dp else 5.dp),
    ) {
        // Row A: Player Selection & System Utilities wrapped via FlowRow so nothing clips off-screen on 1240px Thor bottom (LIVE-03).
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (large) 6.dp else 4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "DECK",
                style = TextStyle(color = CrateGoldDim, fontSize = if (large) 11.sp else 9.5.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp),
            )
            CratePill("Vinyl", active = table.settings.deckMode == HopDeckMode.VINYL, large = large) { onSelectDeck(HopDeckMode.VINYL) }
            CratePill("CD", active = table.settings.deckMode == HopDeckMode.CD, large = large) { onSelectDeck(HopDeckMode.CD) }
            CratePill("Tape", active = table.settings.deckMode == HopDeckMode.TAPE, large = large) { onSelectDeck(HopDeckMode.TAPE) }
            CratePill(
                text = if (scrape.active) "🎨 Scraping ${scrape.done}/${scrape.total}…" else "🎨 Scrape Art",
                active = scrape.active,
                large = large,
            ) {
                // Explicit one-off scrape: NEVER silently re-enables automatic online lookups when opted out (R02).
                repo.scrapeCrateArt(context, albums, force = true, oneOffExplicit = true)
            }
            CratePill(table.settings.qualityMode.label, active = table.settings.qualityMode != HopQualityMode.AUTO, large = large) {
                val next = table.performanceGovernor.cycleMode()
                table.updateSettings(table.settings.copy(qualityMode = next))
            }
            CratePill("Network", active = false, large = large, onClick = onOpenNetwork)
            CratePill("Folder", active = false, large = large, onClick = onChooseFolder)
            // Download controls appear and disappear as the selected track changes. Keep Games stationary.
            CratePill(stringResource(R.string.hop_games), active = true, large = large, onClick = onClose)
            if (activeTrack != null && activeTrack.isNetwork && activeTrack.sourceAvailable && !activeTrack.hasLocalCopy) {
                CratePill("⬇ Save Track", active = dlStatus.active, large = large) {
                    downloader.downloadTracks(listOf(activeTrack), label = activeTrack.title)
                }
            }
            if (activeAlbum != null && activeAlbum.tracks.any { it.isNetwork && it.sourceAvailable && !it.hasLocalCopy }) {
                CratePill("⬇ Save Album", active = false, large = large) {
                    downloader.downloadTracks(activeAlbum.tracks, label = activeAlbum.title)
                }
            }
        }
        HopDownloadStatusBar(
            status = dlStatus,
            onCancel = { downloader.cancelDownloads() },
            onDismiss = { downloader.dismissBanner() },
        )
        // Row B: Deck-Specific Options & Shelf View wrapped via FlowRow so every view pill remains visible (LIVE-03).
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (large) 6.dp else 4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "VIEW",
                style = TextStyle(color = CrateGoldDim, fontSize = if (large) 11.sp else 9.5.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp),
            )
            when (table.settings.deckMode) {
                HopDeckMode.VINYL -> {
                    val is45 = table.platterRpm == com.goldenageretro.vinyl.Rpm.RPM_45
                    CratePill(if (table.settings.lowAngleView) "Close-Up" else "Overhead", active = table.settings.lowAngleView, large = large) {
                        if (table.settings.lowAngleView) table.needleCamera = false
                        table.updateSettings(table.settings.copy(lowAngleView = !table.settings.lowAngleView))
                    }
                    CratePill(if (is45) "45" else "33⅓", active = is45, large = large) {
                        onDeckControl(if (is45) HopControl.SPEED_33 else HopControl.SPEED_45)
                    }
                    CratePill(
                        stringResource(if (table.settings.crackleEnabled) R.string.hop_deck_crackle_on else R.string.hop_deck_crackle_off),
                        active = table.settings.crackleEnabled,
                        large = large,
                    ) {
                        table.updateSettings(table.settings.copy(crackleEnabled = !table.settings.crackleEnabled))
                    }
                    CratePill("Crate", active = viewMode == CrateViewMode.CRATE, large = large) { onSelectView(CrateViewMode.CRATE) }
                    CratePill(stringResource(R.string.hop_crate_albums), active = viewMode == CrateViewMode.ALBUMS, large = large) { onSelectView(CrateViewMode.ALBUMS) }
                    CratePill("List", active = viewMode == CrateViewMode.LIST, large = large) { onSelectView(CrateViewMode.LIST) }
                }
                HopDeckMode.CD -> {
                    CratePill("CD Cases", active = viewMode == CrateViewMode.JEWEL, large = large) { onSelectView(CrateViewMode.JEWEL) }
                    CratePill("List", active = viewMode == CrateViewMode.LIST, large = large) { onSelectView(CrateViewMode.LIST) }
                }
                HopDeckMode.TAPE -> {
                    val m = table.tapeMachine
                    @Suppress("UNUSED_EXPRESSION") // Subscribe Compose to Tape side flips.
                    m.stateRevision
                    val sideChar = if (m.activeSide == HopTapeSide.SIDE_A) "A" else "B"
                    CratePill("↻ Flip Side $sideChar", active = m.activeSide == HopTapeSide.SIDE_B, large = large) {
                        if (m.startCassetteFlipAnimation(table.motor)) table.stop()
                        for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                    CratePill(m.shellStyle.label, active = false, large = large) { m.cycleShellStyle() }
                    CratePill("Tapes", active = viewMode == CrateViewMode.TAPE_CASES, large = large) { onSelectView(CrateViewMode.TAPE_CASES) }
                    CratePill("List", active = viewMode == CrateViewMode.LIST, large = large) { onSelectView(CrateViewMode.LIST) }
                }
            }
        }
    }
}

/**
 * Giant 50%-screen vertical stacked stereo analog VU meter tower (`L` on top, `R` below) with a slim brushed-brass
 * Now Playing nameplate directly underneath — pure vintage hi-fi visual focus with zero duplicate transport buttons.
 */
@Composable
internal fun HopGiantVuTowerPanel(
    art: HopArt,
    table: HopTurntable,
    showCover: Boolean,
    state: VinylState,
    activeIndex: Int,
    trackCount: Int,
    modifier: Modifier = Modifier,
    liveTrack: HopTrack? = null,
    getLiveVuState: () -> VinylState = { state },
    onExpandVu: (() -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val playingRecord = table.record
    val nowTitle = playingRecord?.info?.title ?: playingRecord?.track?.title.orEmpty()
    val nowArtist = playingRecord?.info?.artist ?: playingRecord?.track?.artist.orEmpty()
    val synced = table.strobeLocked && table.pitchPercent == 0f
    val timeStr = if (table.sampleRate > 0 && table.totalFrames > 0) {
        val posSec = (table.playbackFrame(state) / table.sampleRate).toInt().coerceAtLeast(0)
        val totSec = (table.totalFrames / table.sampleRate).toInt().coerceAtLeast(0)
        "${posSec / 60}:${(posSec % 60).toString().padStart(2, '0')} / ${totSec / 60}:${(totSec % 60).toString().padStart(2, '0')}"
    } else ""
    val metaLine = listOf(timeStr, if (trackCount > 0) "${activeIndex + 1} / $trackCount" else "")
        .filter(String::isNotBlank)
        .joinToString(" · ")

    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF1D1610), Color(0xFF120D0A))))
            .border(1.5.dp, CrateBorder, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Canvas(Modifier.fillMaxSize()) {
                drawHopVuMetersVerticalStack(art, getLiveVuState(), measurer)
            }
            if (onExpandVu != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xD0120D09))
                        .border(1.dp, CrateGold.copy(alpha = 0.72f), RoundedCornerShape(6.dp))
                        .clickable(onClick = onExpandVu)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    BasicText("⤢", style = TextStyle(color = CrateGold, fontSize = 12.sp, fontWeight = FontWeight.Bold))
                }
            }
        }
        // The companion has its own sleeve column. Reserve the left column for the meters.
        val cover = playingRecord?.info?.coverFor(table.settings.deckMode)
        if (showCover && cover != null) {
            val coverSize = with(LocalDensity.current) {
                (LocalWindowInfo.current.containerSize.height.toDp() * 0.22f).coerceIn(48.dp, 100.dp)
            }
            Image(
                bitmap = cover,
                contentDescription = playingRecord.info.album.ifBlank { nowTitle },
                modifier = Modifier.align(Alignment.CenterHorizontally).size(coverSize)
                    .clip(RoundedCornerShape(6.dp)).border(1.dp, CrateBorder, RoundedCornerShape(6.dp)),
                contentScale = ContentScale.Fit,
            )
        }
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(CrateCard)
                .border(1.dp, CrateBorder.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val idlePrompt = when (table.settings.deckMode) {
                    HopDeckMode.VINYL -> stringResource(R.string.hop_deck_idle)
                    HopDeckMode.CD -> stringResource(R.string.hop_deck_idle_cd)
                    HopDeckMode.TAPE -> stringResource(R.string.hop_deck_idle_tape)
                }
                BasicText(
                    nowTitle.ifBlank { idlePrompt },
                    Modifier.weight(1f).hopCaption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGold, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                if (table.settings.deckMode == HopDeckMode.VINYL) {
                    BasicText(
                        if (synced) "● SYNC" else "${"%+.1f".format(table.pitchPercent)}%",
                        style = TextStyle(
                            color = if (synced) CrateGreen else if (table.motor) CrateAmber else CrateGoldDim,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }
            if (metaLine.isNotBlank() || nowArtist.isNotBlank()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val metaStyle = TextStyle(color = CrateCream, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    if (nowArtist.isNotBlank()) {
                        BasicText(nowArtist, Modifier.weight(1f).hopCaption(), maxLines = 1, style = metaStyle)
                    }
                    if (metaLine.isNotBlank()) BasicText(metaLine, maxLines = 1, style = metaStyle)
                }
            }
            (liveTrack ?: playingRecord?.track)?.let { tr -> HopSourceBadge(tr.badgeInfo(), compact = true) }
        }
    }
}

@Composable
private fun Modifier.hopCaption(): Modifier =
    if (com.goldenageretro.launcher.LocalReducedMotion.current) horizontalScroll(rememberScrollState())
    else basicMarquee(iterations = Int.MAX_VALUE)

/** Compact right-half open album cover + scrollable tracklist while the giant VU tower dances on the left half. */
@Composable
private fun HopSplitTracklistPane(
    album: HopAlbum,
    table: HopTurntable,
    tracks: List<HopTrack>,
    activeIndex: Int,
    art: HopArt,
    onBack: () -> Unit,
    onPlayTrack: (HopTrack) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val downloader = remember(context) { HopNetworkDownloader.shared(context) }
    val dlStatus by downloader.statusFlow.collectAsState()
    val artVer = repo.albumVersion(album.key)
    var selectMode by remember(album.key) { mutableStateOf(false) }
    var selectedUris by remember(album.key) { mutableStateOf<Set<String>>(emptySet()) }
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = true)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val cover = resolved.frontDetail ?: resolved.frontThumb ?: art.sprite("sleeve-goldenage-1.webp")
    fun toggleTrackSelect(tr: HopTrack) {
        val k = tr.uri.toString()
        selectedUris = if (k in selectedUris) selectedUris - k else selectedUris + k
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(CrateCard)
                .border(1.dp, CrateBorder, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (cover != null) {
                Image(
                    cover,
                    contentDescription = null,
                    Modifier.size(72.dp).clip(RoundedCornerShape(6.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    album.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGold, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                BasicText(
                    listOf(album.artist, "${album.tracks.size} tracks").filter(String::isNotBlank).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGoldDim, fontSize = 11.sp),
                )
                HopSourceBadge(album.badgeInfo(), compact = false)
            }
            CratePill("← Back", active = false, onClick = onBack)
        }
        HopAlbumDownloadBar(
            album = album,
            selectMode = selectMode,
            selectedCount = selectedUris.size,
            status = dlStatus,
            onDownloadAlbum = { downloader.downloadTracks(album.tracks, label = album.title) },
            onToggleSelectMode = { selectMode = !selectMode; if (!selectMode) selectedUris = emptySet() },
            onDownloadSelected = {
                val chosen = album.tracks.filter { it.uri.toString() in selectedUris }
                downloader.downloadTracks(chosen, label = "${album.title} (${chosen.size})")
                selectMode = false
                selectedUris = emptySet()
            },
            onCancel = { downloader.cancelDownloads() },
            onDismissStatus = { downloader.dismissBanner() },
        )
        val playingTrack = table.record?.track
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (table.settings.deckMode == HopDeckMode.CD) {
                item(key = "sp-cd-h") { SideHeader("COMPACT DISC · ${album.tracks.size} TRACKS") }
                itemsIndexed(album.tracks, key = { i, t -> "scd-$i-${t.uri}" }) { idx, tr ->
                    val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                    val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                    TrackRow(
                        track = tr.copy(trackNumber = idx + 1),
                        active = isActive,
                        selectMode = selectMode,
                        selected = tr.uri.toString() in selectedUris,
                        onDownloadTrack = if (tr.isNetwork && tr.sourceAvailable && !tr.hasLocalCopy) {
                            { downloader.downloadTracks(listOf(tr), label = tr.title) }
                        } else null,
                    ) {
                        if (selectMode) toggleTrackSelect(tr)
                        else onPlayTrack(tr)
                    }
                }
            } else {
                item(key = "sp-sa") { SideHeader(stringResource(R.string.hop_crate_side_a)) }
                itemsIndexed(album.sideA, key = { i, t -> "ssa-$i-${t.uri}" }) { _, tr ->
                    val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                    val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                    TrackRow(
                        track = tr,
                        active = isActive,
                        selectMode = selectMode,
                        selected = tr.uri.toString() in selectedUris,
                        onDownloadTrack = if (tr.isNetwork && tr.sourceAvailable && !tr.hasLocalCopy) {
                            { downloader.downloadTracks(listOf(tr), label = tr.title) }
                        } else null,
                    ) {
                        if (selectMode) toggleTrackSelect(tr)
                        else onPlayTrack(tr)
                    }
                }
                if (album.sideB.isNotEmpty()) {
                    item(key = "sp-sb") { SideHeader(stringResource(R.string.hop_crate_side_b)) }
                    itemsIndexed(album.sideB, key = { i, t -> "ssb-$i-${t.uri}" }) { _, tr ->
                        val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                        val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                        TrackRow(
                            track = tr,
                            active = isActive,
                            selectMode = selectMode,
                            selected = tr.uri.toString() in selectedUris,
                            onDownloadTrack = if (tr.isNetwork && tr.sourceAvailable && !tr.hasLocalCopy) {
                                { downloader.downloadTracks(listOf(tr), label = tr.title) }
                            } else null,
                        ) {
                            if (selectMode) toggleTrackSelect(tr)
                            else onPlayTrack(tr)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Returns `true` ONLY when a single finger lifts cleanly without dragging (>14px) or adding a second finger,
 * ensuring pinch-zoom, pan, and multi-touch gestures NEVER accidentally activate mechanical deck controls.
 */
internal suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.awaitCleanSingleTap(
    down: androidx.compose.ui.input.pointer.PointerInputChange,
): Boolean {
    val startPos = down.position
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.size > 1) return false
        val change = ev.changes.firstOrNull { it.id == down.id } ?: return false
        if (change.isConsumed || (change.position - startPos).getDistance() > 14f) return false
        if (!change.pressed) {
            change.consume()
            return true
        }
    }
}

/** Detects a clean stationary double-tap on a stopped vinyl platter without stealing drags, scratches, or pinch-zoom. */
internal suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.tryPlatterDoubleTapFlip(
    down: androidx.compose.ui.input.pointer.PointerInputChange,
    lastTapMs: LongArray,
    lastTapPos: Array<Offset>,
    onFlipVinyl: () -> Unit,
): Boolean {
    val startPos = down.position
    val nowMs = down.uptimeMillis
    val prevMs = lastTapMs[0]
    val isSecondTap = prevMs > 0L && (nowMs - prevMs) <= 380L && (startPos - lastTapPos[0]).getDistance() <= 56f
    // Wait briefly to see if a single finger lifts cleanly without dragging (multi-touch or >14px cancels immediately!)
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.size > 1) {
            lastTapMs[0] = 0L
            return false
        }
        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
        if (change.isConsumed || (change.position - startPos).getDistance() > 14f) {
            lastTapMs[0] = 0L
            return false
        }
        if (!change.pressed) {
            change.consume()
            if (isSecondTap) {
                lastTapMs[0] = 0L
                onFlipVinyl()
            } else {
                lastTapMs[0] = change.uptimeMillis
                lastTapPos[0] = startPos
            }
            return true
        }
    }
    return false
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
    table: HopTurntable? = null,
    onSelectTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit = { _, _ -> },
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val memory = table?.shelfMemory ?: remember { HopShelfMemory() }
    val deck = table?.settings?.deckMode ?: HopDeckMode.VINYL
    val shelf = when (deck) {
        HopDeckMode.CD -> CrateViewMode.JEWEL
        HopDeckMode.TAPE -> CrateViewMode.TAPE_CASES
        HopDeckMode.VINYL -> CrateViewMode.CRATE
    }
    var viewMode by remember(deck) {
        val initial = if (deck != HopDeckMode.VINYL) shelf else if (albums.size > 1) CrateViewMode.ALBUMS else CrateViewMode.RECORDS
        mutableStateOf(memory.mode?.takeIf { memory.deck == deck } ?: initial)
    }
    androidx.compose.runtime.SideEffect { memory.mode = viewMode; memory.deck = deck }
    var openAlbumKey by remember(deck) { mutableStateOf<String?>(null) }
    val sourceFilter = memory.filter
    val browseLimit = memory.limit
    val ctx = LocalContext.current
    val netManager = remember(ctx) { HopNetworkLibraryManager.shared(ctx) }
    val netRoots by netManager.rootsFlow.collectAsState()
    val scopedNetPage = rememberScopedNetworkPage(sourceFilter, browseLimit, tracks, netRoots)
    val filteredTracks = remember(tracks, sourceFilter, scopedNetPage, browseLimit) {
        resolveFilteredBrowseTracks(tracks, sourceFilter, scopedNetPage, browseLimit)
    }
    val filteredAlbums = remember(albums, filteredTracks, sourceFilter, browseLimit) {
        if (sourceFilter == "ALL" && browseLimit <= HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW) albums
        else HopCrate.groupAlbums(filteredTracks)
    }
    val selectedAlbum = remember(filteredAlbums, openAlbumKey) { filteredAlbums.firstOrNull { it.key == openAlbumKey } }

    val portrait = LocalWindowInfo.current.containerSize.let { it.height > it.width }
    var pickingView by rememberSaveable { mutableStateOf(false) }
    if (pickingView) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { pickingView = false }) {
            Column(
                Modifier.fillMaxWidth().background(CrateBg, RoundedCornerShape(12.dp))
                    .padding(14.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val shelfName = when (deck) {
                    HopDeckMode.VINYL -> "3D Crate"
                    HopDeckMode.CD -> "CD Shelf"
                    HopDeckMode.TAPE -> "Tapes"
                }
                for ((name, mode) in listOf(shelfName to shelf, "Albums" to CrateViewMode.ALBUMS,
                    "Records" to CrateViewMode.RECORDS, "List" to CrateViewMode.LIST)) {
                    DeckKey(name, Modifier.fillMaxWidth(), viewMode == mode) {
                        viewMode = mode
                        openAlbumKey = null
                        pickingView = false
                    }
                }
                DeckKey(stringResource(R.string.hop_crate_choose_folder), Modifier.fillMaxWidth()) {
                    pickingView = false; onChooseFolder()
                }
                DeckKey("Network", Modifier.fillMaxWidth()) { pickingView = false; onOpenNetwork() }
                DeckKey("Close", Modifier.fillMaxWidth()) { pickingView = false }
            }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f))
            .focusProperties { canFocus = false }.clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth(0.94f).fillMaxHeight(if (portrait) 0.9f else 0.97f)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF241A12), CrateBg)))
                .border(1.5.dp, CrateGold, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .clickable(enabled = false) {}
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    val title = when (deck) {
                        HopDeckMode.CD -> "CD Library"
                        HopDeckMode.TAPE -> "Tape Library"
                        HopDeckMode.VINYL -> stringResource(R.string.hop_crate_title)
                    }
                    BasicText(title, style = TextStyle(CrateGold, 16.sp,
                        FontWeight.Bold, fontFamily = FontFamily.Serif))
                    BasicText(
                        listOfNotNull(folderLabel, "(${tracks.size})").joinToString(" "),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(CrateGoldDim, 12.sp),
                    )
                }
                DeckKey("View ▾", Modifier.width(76.dp)) { pickingView = true }
                DeckKey(stringResource(R.string.hop_crate_close), Modifier.width(64.dp), action = onDismiss)
            }
            if (netRoots.isNotEmpty() || tracks.isNotEmpty()) {
                HopDrawerSources(
                    sourceFilter = sourceFilter,
                    roots = netRoots.filter { it.enabled },
                    page = scopedNetPage,
                    onSelect = { memory.selectSource(it); openAlbumKey = null },
                    onOpenNetwork = onOpenNetwork,
                    search = { HopMusicSearchButton(tracks, netManager) { onPlayTrack(it, true); onDismiss() } },
                    onLoadMore = { memory.limit += HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CrateBrowserBody(
                    tracks = tracks,
                    displayTracks = filteredTracks,
                    albums = filteredAlbums,
                    activeIndex = activeIndex,
                    viewMode = viewMode,
                    selectedAlbum = selectedAlbum,
                    scanning = scanning,
                    art = art,
                    largeSleeves = false,
                    vertical = portrait,
                    table = table,
                    cdMachine = table?.cdMachine,
                    tapeMachine = table?.tapeMachine,
                    vinylState = table?.engine?.state(),
                    onOpenAlbum = { openAlbumKey = it },
                    onPickTrack = { idx ->
                        onSelectTrack(idx)
                        onDismiss()
                    },
                    onPlayTrack = { tr, play ->
                        onPlayTrack(tr, play)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun HopDrawerSources(
    sourceFilter: String,
    roots: List<HopNetworkFolderRoot>,
    page: HopNetworkIndexDb.TrackPageResult,
    onSelect: (String) -> Unit,
    onOpenNetwork: () -> Unit,
    search: @Composable () -> Unit,
    onLoadMore: () -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val choices = listOf(
        "ALL" to "All Music", "LOCAL" to "Local", "SD_CARD" to "SD Card",
        "NAS" to "NAS", "NETWORK_SHARE" to "Share",
    ) + roots.map { it.id to it.displayName }
    val label = choices.firstOrNull { it.first == sourceFilter }?.second ?: "Sources"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        search()
        DeckKey("$label ▾", Modifier.weight(1f)) { picking = true }
        if (page.hasMore) DeckKey("More", Modifier.width(64.dp), action = onLoadMore)
    }
    if (picking) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { picking = false }) {
            Column(Modifier.fillMaxWidth().background(CrateBg, RoundedCornerShape(12.dp))
                .padding(12.dp).verticalScroll(rememberScrollState())) {
                for ((id, name) in choices) {
                    DeckKey(name, Modifier.fillMaxWidth(), sourceFilter == id) { picking = false; onSelect(id) }
                }
                DeckKey("Network", Modifier.fillMaxWidth()) { picking = false; onOpenNetwork() }
                DeckKey("Close", Modifier.fillMaxWidth()) { picking = false }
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
    vertical: Boolean = false,
    table: HopTurntable? = null,
    vinylState: VinylState? = null,
    cdMachine: HopCdMachine? = null,
    tapeMachine: HopTapeMachine? = null,
    displayTracks: List<HopTrack> = tracks,
    onOpenAlbum: (String?) -> Unit,
    onPickTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit = { tr, _ ->
        val idx = tracks.indexOfFirst { it.matchesTrack(tr) }
        if (idx >= 0) onPickTrack(idx)
    },
    onExpandAlbum: ((HopAlbum) -> Unit)? = null,
    onChooseFolder: (() -> Unit)? = null,
    onOpenNetwork: (() -> Unit)? = null,
    onCrateInspectingChanged: (Boolean) -> Unit = {},
) {
    val memory = table?.shelfMemory ?: remember { HopShelfMemory() }
    val playing = table?.record?.track
    val playingKey = remember(albums, playing) {
        playing?.let { tr -> albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(tr) } }?.key }
    }
    val albumKeys = remember(albums) { albums.map { it.key } }
    val trackKeys = remember(displayTracks) { displayTracks.map { it.uri.toString() } }
    val enginePlaying = table != null && vinylState != null && table.isActivelyPlaying(vinylState)
    val enginePaused = table != null && !enginePlaying && (
        (table.settings.deckMode == HopDeckMode.VINYL && table.motor && table.armMode != ArmMode.DOWN) ||
            (table.settings.deckMode == HopDeckMode.CD && table.cdMachine.pausedLatched) ||
            (table.settings.deckMode == HopDeckMode.TAPE && table.tapeMachine.transport == HopTapeTransport.PAUSED)
        )
    when {
        scanning && tracks.isEmpty() -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BasicText(stringResource(R.string.hop_crate_scanning), style = TextStyle(color = CrateGold, fontSize = 14.sp))
            }
        }
        tracks.isEmpty() -> {
            // LIVE-05: Direct Folder & Network actions in empty crate so first-time users never hit a dead end.
            Column(
                Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(stringResource(R.string.hop_crate_empty), style = TextStyle(color = CrateCream, fontSize = 13.sp))
                if (onChooseFolder != null || onOpenNetwork != null) {
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        onChooseFolder?.let { CratePill("Folder", active = true, large = largeSleeves, onClick = it) }
                        onOpenNetwork?.let { CratePill("Network", active = false, large = largeSleeves, onClick = it) }
                    }
                }
            }
        }
        viewMode == CrateViewMode.TAPE_CASES && tapeMachine != null && art != null -> {
            HopTapeCaseShelfView(
                albums = albums,
                listState = rememberHopShelf(memory, viewMode, albumKeys, playingKey),
                art = art,
                machine = tapeMachine,
                vertical = vertical,
                enginePlaying = enginePlaying,
                enginePaused = enginePaused,
                onInspectingChanged = onCrateInspectingChanged,
                onInsertAlbumTape = { album, side ->
                    val sideTracks = if (side == HopTapeSide.SIDE_B && album.sideB.isNotEmpty()) album.sideB else album.sideA
                    val firstTrack = sideTracks.firstOrNull() ?: album.tracks.firstOrNull()
                    if (firstTrack != null) onPlayTrack(firstTrack, true)
                    onOpenAlbum(album.key)
                },
                onQuickLoadTape = { album ->
                    val firstTrack = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
                    if (firstTrack != null && !(firstTrack.isNetwork && !firstTrack.sourceAvailable)) {
                        onPlayTrack(firstTrack, true)
                    }
                },
                onQuickUnloadTape = {
                    table?.clearRecord()
                    tapeMachine.unloadCassetteToCase()
                    table?.let { t -> for (sfx in tapeMachine.drainSfx()) HopSounds.play(t.engine, sfx) }
                },
                onExpandTape = onExpandAlbum,
            )
        }
        viewMode == CrateViewMode.JEWEL && cdMachine != null && art != null -> {
            HopCdJewelCaseView(
                albums = albums,
                listState = rememberHopShelf(memory, viewMode, albumKeys, playingKey),
                art = art,
                machine = cdMachine,
                vertical = vertical,
                enginePlaying = enginePlaying,
                enginePaused = enginePaused,
                onInspectingChanged = onCrateInspectingChanged,
                onLoadAlbumToCd = { album ->
                    val firstTrack = album.tracks.firstOrNull() ?: album.sideA.firstOrNull()
                    if (firstTrack != null) onPlayTrack(firstTrack, true)
                    onOpenAlbum(album.key)
                },
                onQuickLoadCd = { album ->
                    val firstTrack = album.tracks.firstOrNull() ?: album.sideA.firstOrNull()
                    if (firstTrack != null && !(firstTrack.isNetwork && !firstTrack.sourceAvailable)) {
                        onPlayTrack(firstTrack, true)
                    }
                },
                onQuickUnloadCd = {
                    if (cdMachine.unloadDiscToCase()) {
                        table?.clearRecord()
                    }
                    table?.let { t -> for (sfx in cdMachine.drainSfx()) HopSounds.play(t.engine, sfx) }
                },
                onExpandCd = onExpandAlbum,
            )
        }
        (viewMode == CrateViewMode.ALBUMS || viewMode == CrateViewMode.CRATE) && selectedAlbum != null -> {
            AlbumDetailView(
                album = selectedAlbum,
                tracks = tracks,
                activeIndex = activeIndex,
                playingTrack = table?.record?.track,
                art = art,
                onBack = { onOpenAlbum(null) },
                onPlayTrack = { tr -> onPlayTrack(tr, true) },
            )
        }
        viewMode == CrateViewMode.CRATE -> {
            HopPhysicalCrateView(
                albums = albums,
                memory = memory,
                playingKey = playingKey,
                art = art,
                onOpenAlbumDetail = { key -> onOpenAlbum(key) },
                onLoadAlbumToTurntable = { album ->
                    val firstTrack = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
                    if (firstTrack != null) onPlayTrack(firstTrack, true)
                },
                onInspectingChanged = onCrateInspectingChanged,
            )
        }
        viewMode == CrateViewMode.ALBUMS && selectedAlbum == null -> {
            HopAlbumsShelfList(
                albums = albums,
                table = table,
                art = art,
                vertical = vertical,
                largeSleeves = largeSleeves,
                enginePlaying = enginePlaying,
                enginePaused = enginePaused,
                listState = rememberHopShelf(memory, viewMode, albumKeys, playingKey),
                onOpenAlbum = onOpenAlbum,
                onPlayTrack = onPlayTrack,
                onExpandAlbum = onExpandAlbum,
            )
        }
        viewMode == CrateViewMode.RECORDS -> {
            val playingTrack = table?.record?.track
            LazyRow(
                Modifier.fillMaxSize(),
                state = rememberHopShelf(memory, viewMode, trackKeys, playing?.uri?.toString()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(displayTracks, key = { i, t -> "rec-$i-${t.uri}" }) { idx, tr ->
                    val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                    val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                    val sub = listOf(tr.artist, tr.album).filter(String::isNotBlank).joinToString(" · ")
                    VinylSleeveCard(
                        coverTrack = tr,
                        album = albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(tr) } },
                        title = tr.title,
                        subtitle = sub.ifBlank { "33⅓ RPM · Vinyl" },
                        sleeveIndex = idx,
                        active = isActive,
                        large = largeSleeves,
                        art = art,
                        onClick = { onPlayTrack(tr, true) },
                    )
                }
            }
        }
        else -> {
            val playingTrack = table?.record?.track
            LazyColumn(Modifier.fillMaxSize(), state = rememberHopShelf(memory, viewMode, trackKeys, playing?.uri?.toString()),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(displayTracks, key = { i, t -> "$i-${t.uri}" }) { _, tr ->
                    val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                    val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                    TrackRow(tr, active = isActive) { onPlayTrack(tr, true) }
                }
            }
        }
    }
}

private fun unloadActiveDeckMedia(table: HopTurntable?) {
    table ?: return
    when (table.settings.deckMode) {
        HopDeckMode.VINYL -> table.unloadToSleeve()
        HopDeckMode.CD -> {
            if (table.cdMachine.unloadDiscToCase()) table.clearRecord()
            for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
        }
        HopDeckMode.TAPE -> {
            table.clearRecord()
            table.tapeMachine.unloadCassetteToCase()
            for (sfx in table.tapeMachine.drainSfx()) HopSounds.play(table.engine, sfx)
        }
    }
}

@Composable
private fun HopAlbumsShelfList(
    albums: List<HopAlbum>,
    table: HopTurntable?,
    art: HopArt?,
    vertical: Boolean,
    largeSleeves: Boolean,
    enginePlaying: Boolean,
    enginePaused: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onOpenAlbum: (String?) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit,
    onExpandAlbum: ((HopAlbum) -> Unit)? = null,
) {
    val loadedTrack = table?.record?.takeIf { !table.unloading }?.track
    val loadAlbumVinyl: (HopAlbum) -> Unit = { album ->
        val firstTrack = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
        if (firstTrack != null && !(firstTrack.isNetwork && !firstTrack.sourceAvailable)) {
            onPlayTrack(firstTrack, false)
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
            itemsIndexed(albums, key = { _, a -> a.key }) { idx, album ->
                val isLoaded = loadedTrack != null && album.tracks.any { it.matchesTrack(loadedTrack) }
                val cardStatus = when {
                    !isLoaded -> HopMediaCardStatus.SLEEVED
                    enginePlaying -> HopMediaCardStatus.PLAYING
                    enginePaused -> HopMediaCardStatus.PAUSED
                    else -> HopMediaCardStatus.LOADED
                }
                VinylSleeveCard(
                    coverTrack = album.coverTrack,
                    album = album,
                    title = album.title,
                    subtitle = "${album.tracks.size} records" + if (album.sideB.isNotEmpty()) " · Side A / B" else "",
                    sleeveIndex = idx,
                    active = isLoaded,
                    large = largeSleeves,
                    fullWidth = true,
                    art = art,
                    mediaStatus = cardStatus,
                    onLoadMedia = { loadAlbumVinyl(album) },
                    onUnloadMedia = { unloadActiveDeckMedia(table) },
                    onExpandMedia = onExpandAlbum?.let { fn -> { fn(album) } },
                    onClick = { onOpenAlbum(album.key) },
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
            itemsIndexed(albums, key = { _, a -> a.key }) { idx, album ->
                val isLoaded = loadedTrack != null && album.tracks.any { it.matchesTrack(loadedTrack) }
                val cardStatus = when {
                    !isLoaded -> HopMediaCardStatus.SLEEVED
                    enginePlaying -> HopMediaCardStatus.PLAYING
                    enginePaused -> HopMediaCardStatus.PAUSED
                    else -> HopMediaCardStatus.LOADED
                }
                VinylSleeveCard(
                    coverTrack = album.coverTrack,
                    album = album,
                    title = album.title,
                    subtitle = "${album.tracks.size} records" + if (album.sideB.isNotEmpty()) " · Side A / B" else "",
                    sleeveIndex = idx,
                    active = isLoaded,
                    large = largeSleeves,
                    art = art,
                    mediaStatus = cardStatus,
                    onLoadMedia = { loadAlbumVinyl(album) },
                    onUnloadMedia = { unloadActiveDeckMedia(table) },
                    onExpandMedia = onExpandAlbum?.let { fn -> { fn(album) } },
                    onClick = { onOpenAlbum(album.key) },
                )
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
    playingTrack: HopTrack?,
    art: HopArt?,
    onBack: () -> Unit,
    onPlayTrack: (HopTrack) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val downloader = remember(context) { HopNetworkDownloader.shared(context) }
    val dlStatus by downloader.statusFlow.collectAsState()
    val artVer = repo.albumVersion(album.key)
    val scope = rememberCoroutineScope()
    var showBack by remember(album.key) { mutableStateOf(false) }
    var selectMode by remember(album.key) { mutableStateOf(false) }
    var selectedUris by remember(album.key) { mutableStateOf<Set<String>>(emptySet()) }
    fun toggleTrackSelect(tr: HopTrack) {
        val k = tr.uri.toString()
        selectedUris = if (k in selectedUris) selectedUris - k else selectedUris + k
    }
    val resolved by produceState(initialValue = HopResolvedArt(), key1 = album.key, key2 = artVer) {
        value = repo.resolveLocalFirst(context, album, detail = true)
    }
    LaunchedEffect(album.key) { repo.requestOnlineEnrichment(context, album) }
    val pickOverride = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { repo.setUserOverride(context, album.key, uri) }
    }
    val shownCover = if (showBack && resolved.backDetail != null) resolved.backDetail
    else resolved.frontDetail ?: art?.sprite("sleeve-goldenage-1.webp")

    HopMediaSplit(Modifier.fillMaxSize(), album = true, art = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (resolved.backDetail != null) {
                    CratePill(stringResource(if (showBack) R.string.hop_art_flip_front else R.string.hop_art_flip_back), active = showBack) {
                        showBack = !showBack
                    }
                }
                CratePill(stringResource(R.string.hop_art_pick_override), active = false) { pickOverride.launch("image/*") }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (resolved.isUserOverride) {
                    CratePill(stringResource(R.string.hop_art_reset_override), active = false) {
                        scope.launch { repo.store.clearUserOverride(album.key); repo.onOnlineArtDisabled() }
                    }
                } else {
                    // Explicit one-off lookup always available even when automatic online lookups are off (`INV-GB-17`).
                    CratePill(stringResource(R.string.hop_art_lookup_now), active = false) {
                        repo.requestOnlineEnrichment(context, album, force = true, oneOffExplicit = true)
                    }
                }
            }
        }
    }) {
        // Right tracklist column: Album title + source badge + download bar + Side A / Side B
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(
                    album.title,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGold, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif),
                )
                HopSourceBadge(album.badgeInfo(), compact = false)
            }
            HopAlbumDownloadBar(
                album = album,
                selectMode = selectMode,
                selectedCount = selectedUris.size,
                status = dlStatus,
                onDownloadAlbum = { downloader.downloadTracks(album.tracks, label = album.title) },
                onToggleSelectMode = { selectMode = !selectMode; if (!selectMode) selectedUris = emptySet() },
                onDownloadSelected = {
                    val chosen = album.tracks.filter { it.uri.toString() in selectedUris }
                    downloader.downloadTracks(chosen, label = "${album.title} (${chosen.size})")
                    selectMode = false
                    selectedUris = emptySet()
                },
                onCancel = { downloader.cancelDownloads() },
                onDismissStatus = { downloader.dismissBanner() },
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
                        CratePill(tag, active = false) {
                            repo.confirmManualCandidate(context, album, sc, oneOffExplicit = true)
                        }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item(key = "side-a-header") { SideHeader(stringResource(R.string.hop_crate_side_a)) }
                itemsIndexed(album.sideA, key = { i, t -> "a-$i-${t.uri}" }) { _, tr ->
                    val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                    val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                    TrackRow(
                        track = tr,
                        active = isActive,
                        selectMode = selectMode,
                        selected = tr.uri.toString() in selectedUris,
                        onDownloadTrack = if (tr.isNetwork && tr.sourceAvailable && !tr.hasLocalCopy) {
                            { downloader.downloadTracks(listOf(tr), label = tr.title) }
                        } else null,
                    ) {
                        if (selectMode) toggleTrackSelect(tr)
                        else onPlayTrack(tr)
                    }
                }
                if (album.sideB.isNotEmpty()) {
                    item(key = "side-b-header") { SideHeader(stringResource(R.string.hop_crate_side_b)) }
                    itemsIndexed(album.sideB, key = { i, t -> "b-$i-${t.uri}" }) { _, tr ->
                        val globalIdx = tracks.indexOfFirst { it.matchesTrack(tr) }
                        val isActive = playingTrack?.matchesTrack(tr) == true || (playingTrack == null && globalIdx == activeIndex)
                        TrackRow(
                            track = tr,
                            active = isActive,
                            selectMode = selectMode,
                            selected = tr.uri.toString() in selectedUris,
                            onDownloadTrack = if (tr.isNetwork && tr.sourceAvailable && !tr.hasLocalCopy) {
                                { downloader.downloadTracks(listOf(tr), label = tr.title) }
                            } else null,
                        ) {
                            if (selectMode) toggleTrackSelect(tr)
                            else onPlayTrack(tr)
                        }
                    }
                }
            }
        }
    }
}

internal enum class HopMediaCardStatus { SLEEVED, CASED, LOADED, PLAYING, PAUSED }

/**
 * Bottom-corner media state badge (bottom-left: PLAYING / PAUSED / LOADED / SLEEVED / CASED) and direct
 * physical media Load / Unload action pill (bottom-right) overlaid cleanly on Vinyl, CD & Cassette covers.
 */
@Composable
private fun HopFullscreenAlbumHost(
    album: HopAlbum,
    albumNumber: Int,
    albumCount: Int,
    table: HopTurntable,
    state: VinylState,
    getLiveVuState: () -> VinylState,
    initialShowVu: Boolean,
    art: HopArt,
    onDeckControl: (HopControl) -> Unit,
    onPrevAlbum: () -> Unit,
    onNextAlbum: () -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit = {},
    onMinimize: () -> Unit,
) {
    val enginePlaying = table.isActivelyPlaying(state)
    val enginePaused = !enginePlaying && (
        (table.settings.deckMode == HopDeckMode.VINYL && table.motor && table.armMode != ArmMode.DOWN) ||
            (table.settings.deckMode == HopDeckMode.CD && table.cdMachine.pausedLatched) ||
            (table.settings.deckMode == HopDeckMode.TAPE && table.tapeMachine.transport == HopTapeTransport.PAUSED)
        )
    val isOut = when (table.settings.deckMode) {
        HopDeckMode.VINYL -> table.record?.takeIf { !table.unloading }?.track?.let { cur -> album.tracks.any { it.matchesTrack(cur) } } == true
        HopDeckMode.CD -> table.cdMachine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER && table.cdMachine.seatedAlbumKey == album.key
        HopDeckMode.TAPE -> table.tapeMachine.tapeOwner == HopTapeOwner.SEATED && table.tapeMachine.seatedAlbumKey == album.key
    }
    val status = when {
        !isOut -> if (table.settings.deckMode == HopDeckMode.VINYL) HopMediaCardStatus.SLEEVED else HopMediaCardStatus.CASED
        enginePlaying -> HopMediaCardStatus.PLAYING
        enginePaused -> HopMediaCardStatus.PAUSED
        else -> HopMediaCardStatus.LOADED
    }
    val loadThisAlbum = {
        val first = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
        if (first != null && !(first.isNetwork && !first.sourceAvailable)) {
            when (table.settings.deckMode) {
                HopDeckMode.VINYL -> onPlayTrack(first, false)
                HopDeckMode.CD, HopDeckMode.TAPE -> onPlayTrack(first, true)
            }
        }
    }
    HopFullscreenMediaShowcase(
        album = album,
        albumNumber = albumNumber,
        albumCount = albumCount,
        deckMode = table.settings.deckMode,
        art = art,
        status = status,
        tapeShellStyle = table.tapeMachine.shellStyle,
        performanceGovernor = table.performanceGovernor,
        initialShowVu = initialShowVu,
        getLiveVuState = getLiveVuState,
        onPlayToggle = {
            if (!isOut) {
                val first = album.sideA.firstOrNull() ?: album.tracks.firstOrNull()
                if (first != null) onPlayTrack(first, true)
            } else {
                when (table.settings.deckMode) {
                    HopDeckMode.VINYL -> if (enginePlaying) table.stop() else onDeckControl(HopControl.START)
                    HopDeckMode.CD -> {
                        val m = table.cdMachine
                        if (enginePlaying) {
                            if (m.onTransportButton(HopCdButton.PAUSE)) table.toggleDigitalPause()
                        } else if (m.onTransportButton(HopCdButton.PLAY)) {
                            table.startCleanDigitalPlayback()
                        }
                        for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                    HopDeckMode.TAPE -> {
                        val m = table.tapeMachine
                        if (enginePlaying) {
                            if (m.pressTransport(HopTapeButton.PAUSE)) table.toggleDigitalPause()
                        } else {
                            val shouldCommitWind = m.transport == HopTapeTransport.FAST_FORWARD ||
                                m.transport == HopTapeTransport.REWIND || m.hasPendingWindSeek
                            if (m.pressTransport(HopTapeButton.PLAY)) {
                                if (shouldCommitWind) {
                                    m.clearPendingWindSeek()
                                    onCommitTapeWindSeek(
                                        HopTapePhysics.canonicalXToSideProgress(m.canonicalX, m.activeSide),
                                    )
                                } else {
                                    table.startCleanDigitalPlayback()
                                }
                            }
                        }
                        for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                }
            }
        },
        onPrevAlbum = onPrevAlbum,
        onNextAlbum = onNextAlbum,
        onLoad = loadThisAlbum,
        onUnload = {
            when (table.settings.deckMode) {
                HopDeckMode.VINYL -> table.unloadToSleeve()
                HopDeckMode.CD -> {
                    if (table.cdMachine.unloadDiscToCase()) table.clearRecord()
                    for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                }
                HopDeckMode.TAPE -> {
                    table.clearRecord(); table.tapeMachine.unloadCassetteToCase()
                    for (sfx in table.tapeMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                }
            }
        },
        onMinimize = onMinimize,
    )
}

/**
 * Dedicated action footer rendered CLEANLY BELOW the album / CD / cassette cover artwork
 * (never obstructing or covering the physical cover art!).
 */
@Composable
internal fun HopCoverActionFooter(
    status: HopMediaCardStatus,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onExpand: (() -> Unit)? = null,
) {
    val isOutOnDeck = status == HopMediaCardStatus.LOADED || status == HopMediaCardStatus.PLAYING || status == HopMediaCardStatus.PAUSED
    val badgeText = when (status) {
        HopMediaCardStatus.PLAYING -> "● PLAYING"
        HopMediaCardStatus.PAUSED -> "❚❚ PAUSED"
        HopMediaCardStatus.LOADED -> "◎ LOADED"
        HopMediaCardStatus.SLEEVED -> "SLEEVED"
        HopMediaCardStatus.CASED -> "CASED"
    }
    val badgeColor = when (status) {
        HopMediaCardStatus.PLAYING -> CrateGreen
        HopMediaCardStatus.PAUSED -> CrateAmber
        HopMediaCardStatus.LOADED -> CrateGold
        HopMediaCardStatus.SLEEVED, HopMediaCardStatus.CASED -> CrateCream.copy(alpha = 0.82f)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {},
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(Color(0xFF140F0B))
                .border(1.dp, if (isOutOnDeck) badgeColor.copy(alpha = 0.75f) else CrateBorder, RoundedCornerShape(5.dp))
                .padding(horizontal = 7.dp, vertical = 5.dp),
        ) {
            BasicText(
                badgeText,
                maxLines = 1,
                style = TextStyle(color = badgeColor, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.4.sp),
            )
        }
        Spacer(Modifier.weight(1f))
        if (onExpand != null) {
            HopBrassButton(text = "Full Screen", active = false, height = 34.dp, onClick = onExpand)
        }
        HopBrassButton(
            text = if (isOutOnDeck) "Unload" else "Load",
            active = isOutOnDeck,
            height = 34.dp,
            onClick = if (isOutOnDeck) onUnload else onLoad,
        )
    }
}

/** Tactile physical record sleeve card with local-first / cached cover art, live deck status & Load/Unload corners. */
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
    fullWidth: Boolean = false,
    mediaStatus: HopMediaCardStatus? = null,
    onLoadMedia: (() -> Unit)? = null,
    onUnloadMedia: (() -> Unit)? = null,
    onExpandMedia: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { HopArtworkRepository.shared(context) }
    val key = album?.key ?: coverTrack.uri.toString()
    val artVer = repo.albumVersion(key)
    val cover by produceState(initialValue = CrateArtCache.get(key, artVer), key1 = key, key2 = artVer) {
        val loaded = if (album != null) {
            repo.resolveLocalFirst(context, album, detail = false).frontThumb
        } else {
            HopCrate.describe(context, coverTrack).art
        }
        if (loaded != null) {
            CrateArtCache.put(key, artVer, loaded)
            value = loaded
        }
    }
    LaunchedEffect(album?.key) { if (album != null) repo.requestOnlineEnrichment(context, album) }
    val cardW = if (large) 206.dp else 160.dp
    val artSize = if (fullWidth) 196.dp else if (large) 168.dp else 124.dp
    val sleeveImg = cover ?: art?.sprite("sleeve-goldenage-${(sleeveIndex % 3) + 1}.webp")
    val discImg = art?.sprite("record-lp.webp")
    val recordIsInsideSleeve = mediaStatus == null || mediaStatus == HopMediaCardStatus.SLEEVED

    Column(
        (if (fullWidth) Modifier.fillMaxWidth() else Modifier.width(cardW)).clip(RoundedCornerShape(10.dp))
            .background(if (active) CrateCardActive else CrateCard)
            .border(if (active) 2.dp else 1.dp, if (active) CrateGold else CrateBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(artSize).hopRemoteFocus().clickable(onClick = onClick),
            contentAlignment = Alignment.CenterStart) {
            // Peeking black vinyl LP disc visible ONLY while the record is sleeved (empty jacket while on platter!)
            if (discImg != null && recordIsInsideSleeve) {
                Image(
                    discImg,
                    contentDescription = null,
                    Modifier.size(artSize - 6.dp).align(Alignment.CenterEnd).offset(x = (-6).dp),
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
                if (cover == null && mediaStatus == null) {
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
        if (mediaStatus != null && onLoadMedia != null && onUnloadMedia != null) {
            HopCoverActionFooter(status = mediaStatus, onLoad = onLoadMedia, onUnload = onUnloadMedia, onExpand = onExpandMedia)
        }
        Column(Modifier.fillMaxWidth().hopRemoteFocus().clickable(onClick = onClick),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                if (active) "▶ $title" else title,
                Modifier.fillMaxWidth().hopCaption(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = if (active) CrateGold else CrateCream, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(
                    subtitle,
                    Modifier.weight(1f).hopCaption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = CrateGoldDim, fontSize = 11.sp),
                )
                HopSourceBadge(album?.badgeInfo() ?: coverTrack.badgeInfo(), compact = true)
            }
        }
    }
}

private fun filterTracksBySource(tracks: List<HopTrack>, filter: String): List<HopTrack> = when (filter) {
    "ALL" -> tracks
    "LOCAL" -> tracks.filter { !it.isNetwork || it.hasLocalCopy }
    "SD_CARD" -> tracks.filter { it.sourceKind == HopSourceKind.SD_CARD }
    "NAS" -> tracks.filter { it.sourceKind == HopSourceKind.NAS || it.linkedNetworkSourceKind == HopSourceKind.NAS }
        .map { it.asExplicitNetworkSource() }
    "NETWORK_SHARE" -> tracks.filter { it.sourceKind == HopSourceKind.NETWORK_SHARE || it.linkedNetworkSourceKind == HopSourceKind.NETWORK_SHARE }
        .map { it.asExplicitNetworkSource() }
    else -> tracks.filter { it.sourceId == filter || it.linkedNetworkSourceId == filter }
        .map { it.asExplicitNetworkSource() }
}

private fun HopTrack.asExplicitNetworkSource(): HopTrack =
    if (!isNetwork && linkedNetworkUri != null && linkedNetworkSourceKind != null) {
        copy(
            uri = linkedNetworkUri,
            sourceKind = linkedNetworkSourceKind,
            sourceName = linkedNetworkSourceName,
            sourceId = linkedNetworkSourceId.ifBlank { sourceId },
            sourceAvailable = linkedNetworkAvailable,
        )
    } else {
        this
    }

@Composable
private fun HopSourceFilterStrip(
    selected: String,
    roots: List<HopNetworkFolderRoot>,
    large: Boolean,
    onSelect: (String) -> Unit,
    onOpenNetwork: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(if (large) 6.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CratePill("All Music", active = selected == "ALL", large = false) { onSelect("ALL") }
        CratePill("Local", active = selected == "LOCAL", large = false) { onSelect("LOCAL") }
        CratePill("SD Card", active = selected == "SD_CARD", large = false) { onSelect("SD_CARD") }
        CratePill("NAS", active = selected == "NAS", large = false) { onSelect("NAS") }
        CratePill("Share", active = selected == "NETWORK_SHARE", large = false) { onSelect("NETWORK_SHARE") }
        roots.forEach { r ->
            CratePill(r.displayName, active = selected == r.id, large = false) { onSelect(r.id) }
        }
        CratePill("Network", active = false, large = false, onClick = onOpenNetwork)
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
internal fun TrackRow(
    track: HopTrack,
    active: Boolean,
    modifier: Modifier = Modifier,
    selectMode: Boolean = false,
    selected: Boolean = false,
    onDownloadTrack: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (active || selected) CrateCardActive else CrateCard)
            .border(1.dp, if (active || selected) CrateGold else CrateBorder.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .hopRemoteFocus().clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(
            when {
                selectMode && selected -> "☑"
                selectMode -> "☐"
                active -> "▶"
                track.trackNumber > 0 -> "${track.trackNumber}."
                else -> "•"
            },
            Modifier.width(24.dp),
            style = TextStyle(color = if (active || selected) CrateGold else CrateGoldDim, fontSize = 12.sp, fontWeight = FontWeight.Bold),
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
        HopSourceBadge(track.badgeInfo(), compact = true)
        if (!selectMode && onDownloadTrack != null) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0xFF14100C))
                    .border(1.dp, CrateGold.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
                    .clickable(onClick = onDownloadTrack)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            ) {
                BasicText("⬇", style = TextStyle(color = CrateGold, fontSize = 11.sp, fontWeight = FontWeight.Bold))
            }
        }
    }
}

@Composable
internal fun CratePill(text: String, active: Boolean, large: Boolean = false, onClick: () -> Unit) {
    HopBrassButton(
        text = text,
        active = active,
        height = if (large) 38.dp else 30.dp,
        onClick = onClick,
    )
}
