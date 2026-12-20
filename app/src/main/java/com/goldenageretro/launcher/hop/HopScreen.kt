/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.CompanionWall
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.launcher.LocalCompanionSurface
import com.goldenageretro.launcher.LocalReducedMotion
import com.goldenageretro.launcher.LocalThorDeckBus
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.isCompanionDeckInteractiveReady
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.VinylState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Hop: the GoldenAge Records turntable, full screen.
 *
 * It opens over the launcher like the other signature screens. Back closes it and stops the record.
 */
@Composable
internal fun HopPanel(
    theme: com.goldenageretro.theme.Theme?,
    initialTrack: HopTrack?,
    initialDeckMode: HopDeckMode?,
    player: HopPlayer,
    visible: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var art by remember { mutableStateOf<HopArt?>(null) }
    var missing by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            val loaded = HopSprites.load(context)
            if (loaded != null) art = loaded
            missing = loaded == null
        } else {
            // Keep the engine and manifest. Decorative textures belong to the full-screen window.
            art = art?.let { HopArt(it.manifest, emptyMap()) }
            HopSprites.evictAll()
            HopLowAngleStage.clearCaches()
            HopVuPlateCache.clear()
            HopOverheadDeckCache.clear()
            HopButtonSprites.clear()
            CrateArtCache.clear()
        }
    }
    val loaded = art
    if (loaded != null) {
        androidx.compose.runtime.CompositionLocalProvider(LocalHopVoiceTheme provides theme) {
            HopStage(loaded, LocalView.current, theme, initialTrack, initialDeckMode, player, visible, onClose)
        }
    }
    if (visible && loaded?.sprite("deck.webp") == null) {
        HopWindow(onClose) { if (missing) HopMissing() }
    }
}

@Composable
private fun HopWindow(onClose: () -> Unit, content: @Composable (View) -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowInsetsControllerCompat(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        RegisterLocalCompanionInput()
        BackHandler(onBack = onClose)
        Box(Modifier.fillMaxSize().background(Color(0xFF0C0A08))) { content(view) }
    }
}

@Composable
private fun HopMissing() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(stringResource(R.string.hop_art_missing), style = TextStyle(color = Color(0xFFE3C16F)))
    }
}

/** The listener's crate and which record of it is out. */
private class CrateState(val restoreKey: ByteArray? = null) {
    var restoredIndex = -1
    val publishMutex = Mutex()
    var openFolderJob: Job? = null
    var describeJob: Job? = null
    var sideDurationJob: Job? = null
    var targetApplied: Boolean = false
    var userSelectedTrack: Boolean = false
    var localTracks: List<HopTrack> = emptyList()
    var pinnedTrack: HopTrack? = null
    var tracks by mutableStateOf<List<HopTrack>>(emptyList())
    var albums by mutableStateOf<List<HopAlbum>>(emptyList())
    var index by mutableIntStateOf(0)
    var scanning by mutableStateOf(false)
    var folderLabel by mutableStateOf<String?>(null)
}

/** What a thumbstick is asking for. Written by the view's motion listener, read by the frame loop. */
private class StickState {
    @Volatile var x = 0f
    var jogging = false
    var jogFrame = 0.0
}

@Composable
private fun rememberWords(): HopWords = HopWords(
    brand = stringResource(R.string.hop_brand),
    crate = stringResource(R.string.hop_crate),
    vinyl = stringResource(R.string.hop_vinyl),
    reverse = stringResource(R.string.hop_reverse),
    single = stringResource(R.string.hop_single),
    noRecord = stringResource(R.string.hop_no_record),
    failed = stringResource(R.string.hop_failed),
    refused = stringResource(R.string.hop_output_refused),
    hints = listOf(
        stringResource(R.string.hop_hint_select), stringResource(R.string.hop_hint_cue),
        stringResource(R.string.hop_hint_records), stringResource(R.string.hop_hint_stick),
        stringResource(R.string.hop_hint_touch), stringResource(R.string.hop_hint_close),
    ),
    speed33 = stringResource(R.string.hop_speed_33),
    speed45 = stringResource(R.string.hop_speed_45),
    pitch = stringResource(R.string.hop_pitch),
    strobeSync = stringResource(R.string.hop_strobe_sync),
)

private fun launchTrackDescribe(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    track: HopTrack,
    album: HopAlbum?,
    isSideB: Boolean,
) {
    crate.describeJob?.cancel()
    val gen = table.nextDescribeGeneration()
    crate.describeJob = scope.launch {
        table.describe(track, HopCrate.describe(context, track, album = album, isSideB = isSideB), gen)
    }
}

private fun loadTrackIntoTurntable(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    index: Int,
    play: Boolean,
    fromUser: Boolean = true,
) {
    val track = crate.tracks.getOrNull(index) ?: return
    loadTrackIntoTurntable(context, scope, crate, table, track, play, knownIndex = index, fromUser = fromUser)
}

private fun loadTrackIntoTurntable(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    track: HopTrack,
    play: Boolean,
    knownIndex: Int = -1,
    fromUser: Boolean = true,
) {
    // INV-HOP-NET-006: Never corrupt playback or mechanical state by attempting to load an offline network track.
    if (track.isNetwork && !track.sourceAvailable) return
    if (table.settings.deckMode == HopDeckMode.CD && table.cdMachine.holdLocked) return
    if (fromUser) crate.userSelectedTrack = true
    val prevTrack = table.record?.track
    val prevAlbum = prevTrack?.let { pt -> crate.albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(pt) } } }
    val prevIsSideB = table.record?.isSideB == true
    val matchedIdx = if (knownIndex >= 0) knownIndex else crate.tracks.indexOfFirst { it.matchesTrack(track) }
    if (matchedIdx >= 0) crate.index = matchedIdx
    val album = crate.albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(track) } }
    val sideAIdx = album?.sideA?.indexOfFirst { it.matchesTrack(track) } ?: -1
    val sideBIdx = album?.sideB?.indexOfFirst { it.matchesTrack(track) } ?: -1
    val isSideB = sideBIdx >= 0
    val sideIdx = if (isSideB) sideBIdx else sideAIdx.coerceAtLeast(0)
    val sideCount = if (isSideB) album?.sideB?.size ?: 1 else album?.sideA?.size ?: 1

    // Enforce physical lid/door interlock (`HOP-TAPE-MECH-007` & `HOP-CD-MECH-002`):
    // NEVER start music playback from the upper tracklist while the cassette door or CD lid is open or loading!
    val doorBlocked = when (table.settings.deckMode) {
        HopDeckMode.TAPE -> table.tapeMachine.doorState != HopTapeDoorState.CLOSED_LATCHED ||
            table.tapeMachine.isFlipping ||
            table.tapeMachine.isLoadingCassette
        HopDeckMode.CD -> table.cdMachine.lidState != HopCdLidState.CLOSED_LATCHED || table.cdMachine.isLoadingDisc
        HopDeckMode.VINYL -> false
    }
    val effectivePlay = play && !doorBlocked

    val mediaSeatedOnDeck = when (table.settings.deckMode) {
        HopDeckMode.CD -> table.cdMachine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER
        HopDeckMode.TAPE -> table.tapeMachine.tapeOwner == HopTapeOwner.SEATED
        HopDeckMode.VINYL -> table.record != null && !table.unloading
    }
    val sameAlbum = mediaSeatedOnDeck && album != null && prevAlbum != null && album.key == prevAlbum.key
    when {
        sameAlbum && isSideB != prevIsSideB -> {
            val tapeAlreadyOnTargetSide = (table.tapeMachine.activeSide == HopTapeSide.SIDE_B) == isSideB
            when {
                // INV-HOP-TAPE-010: Never re-trigger flip animation when `tapeMachine.activeSide` already matches target!
                table.settings.deckMode == HopDeckMode.TAPE && !table.tapeMachine.isFlipping && !tapeAlreadyOnTargetSide -> {
                    table.tapeMachine.startCassetteFlipAnimation(audioCurrentlyPlaying = table.motor)
                    table.stop()
                    table.load(track, play = false, sideTrackIndex = sideIdx, sideTrackCount = sideCount, isSideB = isSideB)
                }
                table.settings.deckMode == HopDeckMode.TAPE -> {
                    table.load(track, play = false, sideTrackIndex = sideIdx, sideTrackCount = sideCount, isSideB = isSideB)
                }
                table.settings.deckMode == HopDeckMode.CD -> {
                    table.cueToTrackOnSameSide(track, sideIdx, sideCount, isSideB, effectivePlay)
                }
                else -> table.flipToSide(track, isSideB, sideIdx, sideCount, effectivePlay)
            }
        }
        sameAlbum && isSideB == prevIsSideB -> {
            if (table.settings.deckMode == HopDeckMode.TAPE) table.tapeMachine.cancelWindingForTrackCue()
            table.cueToTrackOnSameSide(track, sideIdx, sideCount, isSideB, effectivePlay)
        }
        !sameAlbum && album != null && table.settings.deckMode == HopDeckMode.CD -> {
            table.stop()
            table.cdMachine.startDiscLoadAnimation(album.key, autoPlayAfterLoad = play)
            table.load(track, play = false, sideTrackIndex = sideIdx, sideTrackCount = sideCount, isSideB = isSideB)
        }
        !sameAlbum && album != null && table.settings.deckMode == HopDeckMode.TAPE -> {
            table.stop()
            table.tapeMachine.startCassetteLoadAnimation(
                album.key,
                if (isSideB) HopTapeSide.SIDE_B else HopTapeSide.SIDE_A,
                autoPlayAfterLoad = play,
            )
            table.load(track, play = false, sideTrackIndex = sideIdx, sideTrackCount = sideCount, isSideB = isSideB)
        }
        else -> table.load(track, effectivePlay, sideTrackIndex = sideIdx, sideTrackCount = sideCount, isSideB = isSideB)
    }
    val sideList = if (album != null) (if (isSideB) album.sideB else album.sideA) else emptyList()
    if (sideList.size >= 2 && table.record?.sideDurations?.size != sideList.size) {
        crate.sideDurationJob?.cancel()
        crate.sideDurationJob = scope.launch {
            val durations = HopCrate.resolveSideDurations(context, sideList)
            val activeNow = table.record?.track
            if (activeNow != null && (activeNow.matchesTrack(track) || sideList.any { it.matchesTrack(activeNow) })) {
                table.updateSideDurations(durations)
            }
        }
    }
    launchTrackDescribe(context, scope, crate, table, track, album, isSideB)
}

private fun dropNeedleIntoSideTrack(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    targetSideIdx: Int,
    seekProgress: Double,
): Boolean {
    val current = table.record?.track ?: return false
    val album = crate.albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(current) } } ?: return false
    val isSideB = table.record?.isSideB == true
    val sideList = if (isSideB) album.sideB else album.sideA
    val targetTrack = sideList.getOrNull(targetSideIdx) ?: return false
    if (targetTrack.isNetwork && !targetTrack.sourceAvailable) return false
    val globalIdx = crate.tracks.indexOfFirst { it.matchesTrack(targetTrack) }
    if (globalIdx >= 0) crate.index = globalIdx
    table.dropIntoTrackOnSameSide(
        track = targetTrack,
        sideTrackIndex = targetSideIdx,
        sideTrackCount = sideList.size,
        isSideB = isSideB,
        seekProgress = seekProgress,
    )
    launchTrackDescribe(context, scope, crate, table, targetTrack, album, isSideB)
    return true
}

private fun advanceWithinCurrentSide(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
): Boolean {
    val current = table.record?.track ?: return false
    val album = crate.albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(current) } } ?: return false
    if (table.settings.deckMode == HopDeckMode.CD) {
        // In CD mode, advance strictly across THIS CD's 1..N tracklist and keep Side A/B metadata accurate for Vinyl.
        val curIdx = album.tracks.indexOfFirst { it.matchesTrack(current) }
        if (curIdx < 0 || curIdx + 1 >= album.tracks.size) return false
        val nextTrack = album.tracks[curIdx + 1]
        if (nextTrack.isNetwork && !nextTrack.sourceAvailable) return false
        val nextGlobalIdx = crate.tracks.indexOfFirst { it.matchesTrack(nextTrack) }
        if (nextGlobalIdx >= 0) crate.index = nextGlobalIdx
        val sideBIdx = album.sideB.indexOfFirst { it.matchesTrack(nextTrack) }
        val nextIsSideB = sideBIdx >= 0
        val nextSideIdx = if (nextIsSideB) sideBIdx else {
            album.sideA.indexOfFirst { it.matchesTrack(nextTrack) }.coerceAtLeast(0)
        }
        val nextSideCount = if (nextIsSideB) album.sideB.size else album.sideA.size.coerceAtLeast(1)
        table.advanceInSide(
            nextTrack, sideTrackIndex = nextSideIdx, sideTrackCount = nextSideCount, isSideB = nextIsSideB,
        )
        launchTrackDescribe(context, scope, crate, table, nextTrack, album, isSideB = nextIsSideB)
        return true
    }
    val isSideB = table.record?.isSideB == true
    val sideList = if (isSideB) album.sideB else album.sideA
    val curInSide = sideList.indexOfFirst { it.matchesTrack(current) }
    if (curInSide < 0 || curInSide + 1 >= sideList.size) return false
    val nextTrack = sideList[curInSide + 1]
    if (nextTrack.isNetwork && !nextTrack.sourceAvailable) return false
    val nextGlobalIdx = crate.tracks.indexOfFirst { it.matchesTrack(nextTrack) }
    if (nextGlobalIdx >= 0) crate.index = nextGlobalIdx
    table.advanceInSide(nextTrack, sideTrackIndex = curInSide + 1, sideTrackCount = sideList.size, isSideB = isSideB)
    launchTrackDescribe(context, scope, crate, table, nextTrack, album, isSideB)
    return true
}

private fun dispatchHopControl(
    control: HopControl,
    table: HopTurntable,
    hasCrateTracks: Boolean,
    onLaunchPicker: () -> Unit,
    onOpenCrate: () -> Unit,
) {
    when (control) {
        HopControl.SPEED_33 -> table.choosePlatterRpm(Rpm.RPM_33)
        HopControl.SPEED_45 -> table.choosePlatterRpm(Rpm.RPM_45)
        HopControl.KNOB -> table.choosePlatterRpm(if (table.platterRpm == Rpm.RPM_33) Rpm.RPM_45 else Rpm.RPM_33)
        HopControl.CUE, HopControl.LIFT -> table.cue()
        HopControl.START -> when {
            table.record != null -> table.playPause()
            hasCrateTracks -> onOpenCrate()
            else -> onLaunchPicker()
        }
        HopControl.STOP -> table.stop()
        HopControl.CRATE -> if (!hasCrateTracks) onLaunchPicker() else onOpenCrate()
        HopControl.VINYL -> table.chooseAuthentic(!table.authentic)
        HopControl.REVERSE -> table.chooseReverse(!table.reverse)
        HopControl.SINGLE -> table.chooseFormat(if (table.format == HopFormat.LP) HopFormat.SINGLE else HopFormat.LP)
        HopControl.PITCH -> table.resetPitch()
    }
}

private suspend fun publishUnifiedCrate(
    context: android.content.Context,
    crate: CrateState,
    local: List<HopTrack>? = null,
    localUpdater: ((List<HopTrack>) -> List<HopTrack>)? = null,
    currentTrackProvider: () -> HopTrack? = { null },
) {
    crate.publishMutex.withLock {
        val effectiveLocal = when {
            localUpdater != null -> localUpdater(crate.localTracks).also { crate.localTracks = it }
            local != null -> local.also { crate.localTracks = it }
            else -> crate.localTracks
        }
        val pinned = crate.pinnedTrack
        val restore = crate.restoreKey?.takeIf { !crate.userSelectedTrack && currentTrackProvider() == null }
        val (merged, grouped, restoredIndex) = withContext(Dispatchers.IO) {
            val mgr = HopNetworkLibraryManager.shared(context)
            val dl = HopNetworkDownloader.shared(context)
            val netPage = runCatching { mgr.loadCachedNetworkTracksPage() }.getOrDefault(
                HopNetworkIndexDb.TrackPageResult(emptyList(), false, 0, 0),
            )
            val net = netPage.tracks
            val activeTreeUri = HopCrate.savedFolder(context)?.toString()
            val copyRecords = dl.registry.allRecords()
            val base = HopUnifiedLibraryMerger.mergeTracks(
                localTracks = effectiveLocal,
                networkTracks = net,
                copyRecords = copyRecords,
                preferLocalInUnified = true,
                expectedTreeUri = activeTreeUri,
                verifyLocalContent = { rec, loc, netTrack ->
                    dl.verifyRecordForBrowse(rec, loc, netTrack, activeTreeUri)
                },
            )
            val all = if (
                pinned != null &&
                (!pinned.isNetwork || mgr.profilesFlow.value.any { it.id == pinned.profileId && it.enabled }) &&
                base.none { it.matchesTrack(pinned) }
            ) {
                val albumExtra = if (pinned.isNetwork) runCatching { mgr.loadAlbumTracksForTrack(pinned) }.getOrDefault(emptyList()) else emptyList()
                val extra = if (albumExtra.any { it.matchesTrack(pinned) }) albumExtra else listOf(pinned) + albumExtra
                val seen = base.mapTo(HashSet(base.size)) { it.uri }
                extra.filter { seen.add(it.uri) } + base
            } else {
                base
            }
            val index = if (restore == null) -1
            else HopRotation.find(restore, all) { it.uri.toString() }
            Triple(all, HopCrate.groupAlbums(all), index)
        }
        crate.restoredIndex = if (crate.userSelectedTrack) -1 else restoredIndex
        crate.tracks = merged
        crate.albums = grouped
        val currentTrack = currentTrackProvider()
        if (currentTrack != null) {
            val syncedIdx = merged.indexOfFirst { it.matchesTrack(currentTrack) }
            if (syncedIdx >= 0) crate.index = syncedIdx
        }
    }
}

private fun openCrateFolder(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    folder: Uri,
    play: Boolean,
    target: HopTrack?,
    onPut: (Int, Boolean, Boolean) -> Unit,
) {
    crate.folderLabel = HopCrate.savedFolderLabel(context)
    crate.openFolderJob?.cancel()
    lateinit var job: Job
    job = scope.launch {
        try {
            val cached = withContext(Dispatchers.IO) { HopCrate.loadCachedIndex(context, folder) }
            publishUnifiedCrate(context, crate, local = cached.orEmpty(), currentTrackProvider = { table.record?.track })
            if (crate.tracks.isNotEmpty() && !crate.userSelectedTrack &&
                (play || target != null || crate.restoreKey == null || crate.restoredIndex >= 0)
            ) {
                val targetIdx = target?.let { t -> crate.tracks.indexOfFirst { it.matchesTrack(t) } }?.takeIf { it >= 0 }
                    ?: crate.restoredIndex.takeIf { !play && it in crate.tracks.indices } ?: 0
                if (table.record == null || (target != null && !crate.targetApplied)) {
                    if (target != null) {
                        crate.targetApplied = true
                        crate.pinnedTrack = null
                    }
                    onPut(targetIdx, play || target != null, false)
                }
            }
            crate.scanning = true
            val dl = HopNetworkDownloader.shared(context)
            val listingWatermark = dl.beginLocalListing(folder)
            val scanResult = HopCrate.listDetailed(context, folder)
            if (scanResult != null) {
                // Reconcile using scan-start watermark (`INV-GB-08`): retire pre-scan history so deleted
                // downloads never resurrect, while keeping concurrent downloads that finished mid-scan.
                // When incomplete (`INV-GB-14`), preserve previously known tracks not refuted by a complete listing.
                val mergedFound = if (scanResult.complete) {
                    dl.reconcileLocalListing(folder, listingWatermark, scanResult.tracks)
                } else {
                    val existingByUri = LinkedHashMap<Uri, HopTrack>(crate.localTracks.size + scanResult.tracks.size)
                    crate.localTracks.forEach { existingByUri[it.uri] = it }
                    scanResult.tracks.forEach { existingByUri[it.uri] = it }
                    dl.snapshotRecentDownloads(folder).forEach { existingByUri.putIfAbsent(it.uri, it) }
                    existingByUri.values.toList()
                }
                publishUnifiedCrate(context, crate, local = mergedFound, currentTrackProvider = { table.record?.track })
            }
            if (table.settings.onlineArtEnabled) {
                // Retrieve & cache network album artwork strictly ON DEMAND as cards appear or load — never auto-scrape 5,700+ NAS folders!
                val localAlbums = crate.albums.filter { !it.coverTrack.isNetwork }
                if (localAlbums.isNotEmpty()) {
                    HopArtworkRepository.shared(context).scrapeCrateArt(context, localAlbums, force = false)
                }
            }
            val shouldApplyTarget = target != null && !crate.targetApplied && !crate.userSelectedTrack
            if (crate.tracks.isNotEmpty() && !crate.userSelectedTrack && (table.record == null || shouldApplyTarget)) {
                val idx = target?.let { t -> crate.tracks.indexOfFirst { it.matchesTrack(t) } }?.takeIf { it >= 0 }
                    ?: crate.restoredIndex.takeIf { !play && it in crate.tracks.indices } ?: 0
                if (shouldApplyTarget) {
                    crate.targetApplied = true
                    crate.pinnedTrack = null
                }
                onPut(idx, play || shouldApplyTarget, false)
            }
        } finally {
            if (crate.openFolderJob === job) crate.scanning = false
        }
    }
    crate.openFolderJob = job
}

private fun bindTableSideCallbacks(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    onPut: (Int, Boolean) -> Unit,
) {
    table.onNextTrackInSide = { advanceWithinCurrentSide(context, scope, crate, table) }
    table.onDropIntoSideTrack = { sideIdx, progress ->
        dropNeedleIntoSideTrack(context, scope, crate, table, sideIdx, progress)
    }
    table.onSideEnded = {
        // Strictly stay inside the currently loaded CD, Tape side, or LP — NEVER roll into tracks from other albums!
        val cur = table.record?.track
        val pos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, cur, crate.index)
        if (table.settings.deckMode == HopDeckMode.CD) {
            val nextGlobal = HopDiscQueue.stepGlobalIndexWithinAlbum(pos.album, crate.tracks, cur, +1)
            if (nextGlobal >= 0) onPut(nextGlobal, true) else table.stopAndResetDigital()
        }
    }
}

private fun finishHiddenTapeFlip(table: HopTurntable, crate: CrateState, load: (Int) -> Unit) {
    val pos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val album = pos.album
    if (album != null && table.record?.isSideB != (table.tapeMachine.activeSide == HopTapeSide.SIDE_B)) {
        val side = if (table.tapeMachine.activeSide == HopTapeSide.SIDE_B) album.sideB else album.sideA
        val idx = crate.tracks.indexOfFirst { it.uri == side.firstOrNull()?.uri }
        if (idx >= 0) load(idx)
    }
}

private fun stepPlayer(table: HopTurntable, crate: CrateState, by: Int, play: (Int) -> Unit) {
    if (crate.tracks.isEmpty()) return
    val pos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    if (table.settings.deckMode == HopDeckMode.CD) {
        val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(pos.album, crate.tracks, table.record?.track, by)
        if (idx >= 0) play(idx) else if (by > 0) table.stopAndResetDigital()
    } else {
        play(Math.floorMod(crate.index + by, crate.tracks.size))
    }
}

@Composable
private fun HopStage(
    art: HopArt,
    view: View,
    theme: com.goldenageretro.theme.Theme? = null,
    initialTrack: HopTrack?,
    initialDeckMode: HopDeckMode? = null,
    player: HopPlayer,
    visible: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val deckBus = LocalThorDeckBus.current
    val words = rememberWords()
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val table = remember(player) {
        HopTurntable(context, art.manifest) { feel -> HapticFeedbackEngine.emit(view, context, cueFor(feel)) }
    }
    val crate = rememberSaveable(saver = Saver<CrateState, ByteArray>(
        save = { state ->
            table.record?.track?.let { HopRotation.key(it.uri.toString()) }
                ?: state.restoreKey?.takeUnless { state.userSelectedTrack }
        },
        restore = { CrateState(it) },
    )) { CrateState() }
    val stick = remember { StickState() }
    var focus by remember { mutableStateOf(HopControl.START) }
    var showFocus by remember { mutableStateOf(false) }
    var crateDrawerOpen by rememberSaveable { mutableStateOf(false) }
    var networkDialogOpen by remember { mutableStateOf(false) }
    var pickerUnavailable by remember { mutableStateOf(false) }
    val tv = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    val netManager = remember(context) { HopNetworkLibraryManager.shared(context) }
    val downloader = remember(context) { HopNetworkDownloader.shared(context) }
    val tickState = remember { mutableLongStateOf(0L) }
    val liveVinylState = remember { mutableStateOf(table.engine.state()) }
    val latest = remember { arrayOfNulls<VinylState>(1) }
    val focusRequester = remember { FocusRequester() }

    fun put(index: Int, play: Boolean, fromUser: Boolean = true) = loadTrackIntoTurntable(context, scope, crate, table, index, play, fromUser = fromUser)
    fun putTrack(track: HopTrack, play: Boolean) = loadTrackIntoTurntable(context, scope, crate, table, track, play, fromUser = true)
    if (visible) LaunchedEffect(table) {
        HopArtworkRepository.shared(context).version.collectLatest {
            val current = table.record?.track ?: return@collectLatest
            val album = crate.albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(current) } }
            val isSideB = album?.sideB?.any { it.matchesTrack(current) } == true
            val gen = table.nextDescribeGeneration()
            table.describe(current, HopCrate.describe(context, current, album = album, isSideB = isSideB), gen)
        }
    }
    fun open(folder: Uri, play: Boolean, target: HopTrack? = null) =
        openCrateFolder(context, scope, crate, table, folder, play, target, ::put)
    val chooseFolder = rememberHopFolderPicker(context, tv, crate, { folder, play -> open(folder, play) }) {
        pickerUnavailable = true
    }
    fun step(by: Int) = stepPlayer(table, crate, by) { put(it, play = true) }
    val press: (HopControl) -> Unit = {
        dispatchHopControl(it, table, crate.tracks.isNotEmpty(), chooseFolder) { crateDrawerOpen = true }
    }
    val currentPress by rememberUpdatedState(press)
    val commitWindSeek: (Float) -> Unit = { commitTapeWindSeekToTurntable(context, scope, crate, table, it) }
    val mediaSession = rememberHopMediaSession(context, table, commitWindSeek) { step(it) }
    BindHopPlayer(player, table, mediaSession, visible)
    BindMusicWatch(player, table, crate.albums, visible)
    BindHopNetworkAndDownloadEffects(context, table, crate, netManager, downloader, visible)
    if (visible) BindHopInitialCrateEffect(
        context = context,
        scope = scope,
        table = table,
        crate = crate,
        netManager = netManager,
        initialTrack = initialTrack,
        initialDeckMode = initialDeckMode,
        focusRequester = focusRequester,
        onPut = { idx, play, fromUser -> put(idx, play, fromUser) },
        onOpenFolder = { folder, play, target -> open(folder, play, target) },
    )
    HopLifecycle(context, table, mediaSession)
    val dualScreen = rememberDualScreenHopActive(deckBus)
    var playerOnTopScreen by remember { mutableStateOf(true) }
    var searchWords by remember { mutableStateOf<String?>(null) }
    val openSearch = { if (!networkDialogOpen && searchWords == null) searchWords = "" }
    val openNetwork = { if (theme != null && searchWords == null) networkDialogOpen = true }
    BindHopDualDeck(
        deckBus = deckBus.takeIf { visible && dualScreen && !networkDialogOpen && searchWords == null && player.watch == null },
        onSearch = openSearch,
        art = art,
        table = table,
        words = words,
        crate = crate,
        focus = focus.takeIf { showFocus },
        playerOnTopScreen = playerOnTopScreen,
        onDeckControl = currentPress,
        onSelectTrack = { idx -> put(idx, play = true) },
        onPlayTrack = { tr, play -> putTrack(tr, play) },
        onChooseFolder = chooseFolder,
        onOpenNetwork = openNetwork,
        onClose = onClose,
        onSwapScreens = { playerOnTopScreen = !playerOnTopScreen },
    )

    HopFrameLoop(table, stick, mediaSession, reduced, latest, visible, onTapeFlip = {
        finishHiddenTapeFlip(table, crate) { put(it, play = false) }
    }) { now, st ->
        liveVinylState.value = st
        tickState.longValue = now
    }

    if (!visible || art.sprite("deck.webp") == null) return
    HopWindow(onClose) { view ->
        HopMotionInput(view, stick)
        BackHandler(enabled = crateDrawerOpen) { crateDrawerOpen = false }
        val keyModifier = Modifier.fillMaxSize()
            .focusRequester(focusRequester)
            .hopDeckKeyControls(
                art = art,
                view = view,
                table = table,
                crate = crate,
                dualScreen = dualScreen,
                getFocus = { focus },
                isFocusVisible = { showFocus },
                onFocusMoved = { focus = it; showFocus = true },
                onPress = { press(it) },
                onStep = { step(it) },
                onSelectTrack = { idx -> put(idx, play = true) },
                onFlipSide = { flipActiveSideInPlace(crate, table) { idx -> put(idx, play = false) } },
                onCommitTapeWindSeek = commitWindSeek,
            )
            .then(if (dualScreen) Modifier.focusable() else Modifier)

        Box(keyModifier) {
            if (dualScreen) {
                HopDualPrimaryContent(
                    onSearch = openSearch,
                    art = art,
                    table = table,
                    crate = crate,
                    words = words,
                    getVinylState = { liveVinylState.value },
                    getTick = { tickState.longValue },
                    focus = focus.takeIf { showFocus },
                    playerOnTopScreen = playerOnTopScreen,
                    onDeckControl = currentPress,
                    onSelectTrack = { idx -> put(idx, play = true) },
                    onPlayTrack = { tr, play -> putTrack(tr, play) },
                    onStepTrack = { step(it) },
                    onChooseFolder = chooseFolder,
                    onOpenNetwork = openNetwork,
                    onClose = onClose,
                    onSwapScreens = { playerOnTopScreen = !playerOnTopScreen },
                )
            } else {
                HopSingleScreenStage(
                    media = mediaSession,
                    art = art,
                    table = table,
                    crate = crate,
                    words = words,
                    measurer = measurer,
                    getVinylState = { liveVinylState.value },
                    getTick = { tickState.longValue },
                    focus = focus.takeIf { showFocus },
                    crateDrawerOpen = crateDrawerOpen,
                    onControlFocus = { focus = it; showFocus = false },
                    onPress = currentPress,
                    onSelectTrack = { idx -> put(idx, play = true) },
                    onPlayTrack = { tr, play -> putTrack(tr, play) },
                    onChooseFolder = chooseFolder,
                    onOpenNetwork = openNetwork,
                    onDismissCrate = { crateDrawerOpen = false },
                    onSearch = openSearch,
                    onClose = onClose,
                )
            }
            HopPlayerVoice(
                table, crate, netManager, networkDialogOpen, crateDrawerOpen,
                query = searchWords, onQuery = { searchWords = it },
                onFlip = { flipActiveSideInPlace(crate, table) { put(it, play = false) } },
                onPlay = { track -> crateDrawerOpen = false; putTrack(track, true) },
            )
            if (pickerUnavailable) HopFolderUnavailable(
                onDismiss = { pickerUnavailable = false },
                onNetwork = if (theme == null) null else ({ pickerUnavailable = false; openNetwork() }),
            )
            if (networkDialogOpen && theme != null) {
                HopNetworkLibraryDialog(theme = theme, onClose = { networkDialogOpen = false })
            }
        }
    }
}

@Composable
private fun rememberHopFolderPicker(
    context: android.content.Context,
    tv: Boolean,
    crate: CrateState,
    openFolder: (Uri, Boolean) -> Unit,
    unavailable: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            scope.launch {
                if (HopCrate.rememberAsync(context, folder)) {
                    crate.userSelectedTrack = false
                    openFolder(folder, true)
                }
            }
        }
    }
    return {
        // Some TV images advertise a system DocumentsStub that immediately cancels every request.
        val target = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
        if (tv &&
            target.resolveActivity(context.packageManager)?.packageName == "com.android.tv.frameworkpackagestubs") {
            unavailable()
        } else {
            try {
                picker.launch(HopCrate.pickerStart(context))
            } catch (_: android.content.ActivityNotFoundException) {
                unavailable()
            }
        }
    }
}

@Composable
private fun HopPlayerVoice(
    table: HopTurntable,
    crate: CrateState,
    manager: HopNetworkLibraryManager,
    networkOpen: Boolean,
    drawerOpen: Boolean,
    query: String?,
    onQuery: (String?) -> Unit,
    onFlip: () -> Unit,
    onPlay: (HopTrack) -> Unit,
) {
    HopVoiceInput(
        onTap = {
            if (!networkOpen && !drawerOpen) {
                when (table.settings.deckMode) {
                    HopDeckMode.CD -> handleCdKey(KeyEvent.KEYCODE_BUTTON_Y, table, crate) { }
                    HopDeckMode.TAPE -> handleTapeKey(KeyEvent.KEYCODE_BUTTON_Y, table, onFlip) { }
                    HopDeckMode.VINYL -> if (table.motor) table.cue() else onFlip()
                }
            }
        },
        onMusic = { words -> if (!networkOpen && query == null) onQuery(words) },
    )
    query?.let { HopMusicSearchDialog(crate.tracks, manager, it, { onQuery(null) }, onPlay) }
}

@Composable
private fun BindHopInitialCrateEffect(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    table: HopTurntable,
    crate: CrateState,
    netManager: HopNetworkLibraryManager,
    initialTrack: HopTrack?,
    initialDeckMode: HopDeckMode?,
    focusRequester: FocusRequester,
    onPut: (Int, Boolean, Boolean) -> Unit,
    onOpenFolder: (Uri, Boolean, HopTrack?) -> Unit,
) {
    LaunchedEffect(table, initialTrack, initialDeckMode) {
        if (initialTrack == null && table.record != null && crate.tracks.isNotEmpty()) {
            runCatching { focusRequester.requestFocus() }
            return@LaunchedEffect
        }
        crate.pinnedTrack = initialTrack
        crate.targetApplied = false
        crate.userSelectedTrack = false
        if (initialTrack != null) {
            val savedPref = withContext(Dispatchers.IO) {
                HopCrate.resolveSavedMediumPref(initialTrack, netManager.mediumStore.all())
            }
            val targetDeck = initialDeckMode ?: HopCrate.resolveDeckModeForTrack(initialTrack, explicitPreference = savedPref)
            if (table.settings.deckMode != targetDeck) {
                table.updateSettings(table.settings.copy(deckMode = targetDeck))
            }
        }
        bindTableSideCallbacks(context, scope, crate, table) { idx, p -> onPut(idx, p, false) }
        val saved = HopCrate.savedFolder(context)
        if (saved != null) {
            onOpenFolder(saved, initialTrack != null, initialTrack)
        } else {
            publishUnifiedCrate(context, crate, local = emptyList(), currentTrackProvider = { table.record?.track })
            if (initialTrack != null) {
                val idx = crate.tracks.indexOfFirst { it.matchesTrack(initialTrack) }
                crate.targetApplied = true
                crate.pinnedTrack = null
                if (idx >= 0) onPut(idx, true, false) else {
                    val prepended = listOf(initialTrack) + crate.tracks
                    val grouped = withContext(Dispatchers.IO) { HopCrate.groupAlbums(prepended) }
                    crate.tracks = prepended
                    crate.albums = grouped
                    onPut(0, true, false)
                }
            } else if (crate.tracks.isNotEmpty() && table.record == null) {
                onPut(crate.restoredIndex.takeIf { it in crate.tracks.indices } ?: 0, false, false)
            }
        }
        runCatching { focusRequester.requestFocus() }
    }
}

@Composable
private fun BindHopNetworkAndDownloadEffects(
    context: android.content.Context,
    table: HopTurntable,
    crate: CrateState,
    netManager: HopNetworkLibraryManager,
    downloader: HopNetworkDownloader,
    visible: Boolean,
) {
    LaunchedEffect(table.motor) {
        netManager.setPlaybackPriority(table.motor)
        HopArtworkRepository.shared(context).playbackPriority(table.motor)
        downloader.playbackPriorityActive = table.motor
    }
    DisposableEffect(netManager, downloader, table) {
        onDispose {
            netManager.setPlaybackPriority(false)
            downloader.playbackPriorityActive = false
            HopArtworkRepository.shared(context).playbackPriority(false)
        }
    }
    if (!visible) return
    LaunchedEffect(netManager, downloader) {
        launch {
            netManager.indexVersionFlow.collect {
                publishUnifiedCrate(context, crate, currentTrackProvider = { table.record?.track })
            }
        }
        launch {
            val initialLocalVer = downloader.localChangeVersionFlow.value
            downloader.localChangeVersionFlow.collect { ver ->
                if (ver > initialLocalVer) {
                    val savedFolder = HopCrate.savedFolder(context)
                    val refreshed = withContext(Dispatchers.IO) {
                        savedFolder?.let { HopCrate.loadCachedIndex(context, it) }
                    }
                    val recent = downloader.snapshotRecentDownloads(savedFolder)
                    publishUnifiedCrate(
                        context = context,
                        crate = crate,
                        localUpdater = { existingLocal ->
                            val baseLocal = if (refreshed != null && refreshed.size >= existingLocal.size) {
                                refreshed
                            } else {
                                existingLocal
                            }
                            val mergedLocal = LinkedHashMap<Uri, HopTrack>(baseLocal.size + recent.size)
                            baseLocal.forEach { mergedLocal[it.uri] = it }
                            refreshed?.forEach { mergedLocal.putIfAbsent(it.uri, it) }
                            recent.forEach { mergedLocal[it.uri] = it }
                            mergedLocal.values.toList()
                        },
                        currentTrackProvider = { table.record?.track },
                    )
                }
            }
        }
    }
    DisposableEffect(netManager, downloader) {
        onDispose {
            crate.openFolderJob?.cancel()
            crate.describeJob?.cancel()
            crate.sideDurationJob?.cancel()
            crate.scanning = false
            netManager.cancelAllScans()
            downloader.cancelDownloads()
            HopArtworkRepository.shared(context).cancelAllInFlight()
        }
    }
}

@Composable
private fun rememberHopMediaSession(
    context: android.content.Context,
    table: HopTurntable,
    onCommitTapeWindSeek: (Float) -> Unit,
    onStep: (Int) -> Unit,
): HopMediaSession {
    val currentStep by rememberUpdatedState(onStep)
    val currentCommitWind by rememberUpdatedState(onCommitTapeWindSeek)
    val mediaSession = remember(table) {
        HopMediaSession(
            context = context,
            onPlay = {
                when (table.settings.deckMode) {
                    HopDeckMode.VINYL -> if (table.record != null) table.start()
                    HopDeckMode.CD -> {
                        if (table.record != null && table.cdMachine.onTransportButton(HopCdButton.PLAY)) {
                            table.startCleanDigitalPlayback()
                        }
                        for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                    HopDeckMode.TAPE -> {
                        val m = table.tapeMachine
                        val shouldCommitWind = m.transport == HopTapeTransport.FAST_FORWARD ||
                            m.transport == HopTapeTransport.REWIND || m.hasPendingWindSeek
                        if (table.record != null && m.pressTransport(HopTapeButton.PLAY)) {
                            if (shouldCommitWind) {
                                m.clearPendingWindSeek()
                                currentCommitWind(HopTapePhysics.canonicalXToSideProgress(m.canonicalX, m.activeSide))
                            } else {
                                table.startCleanDigitalPlayback()
                            }
                        }
                        for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                }
            },
            onPause = {
                when (table.settings.deckMode) {
                    HopDeckMode.VINYL -> if (table.armMode == ArmMode.DOWN) table.cue() else table.pauseDigital()
                    HopDeckMode.CD -> {
                        if (table.cdMachine.pauseFromSystem()) table.pauseDigital() else table.pauseDigital()
                        for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                    HopDeckMode.TAPE -> {
                        if (table.tapeMachine.pauseFromSystem()) table.pauseDigital() else table.pauseDigital()
                        for (sfx in table.tapeMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                }
            },
            onStop = {
                when (table.settings.deckMode) {
                    HopDeckMode.VINYL -> table.stop()
                    HopDeckMode.CD -> {
                        table.cdMachine.stopFromSystem()
                        table.stopAndResetDigital()
                        for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                    HopDeckMode.TAPE -> {
                        table.tapeMachine.stopFromSystem()
                        table.stop()
                        for (sfx in table.tapeMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                    }
                }
            },
            onNext = {
                if (table.settings.deckMode == HopDeckMode.CD) {
                    if (table.cdMachine.onTransportButton(HopCdButton.NEXT)) currentStep(1)
                    for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                } else {
                    currentStep(1)
                }
            },
            onPrevious = {
                if (table.settings.deckMode == HopDeckMode.CD) {
                    if (table.cdMachine.onTransportButton(HopCdButton.PREV)) currentStep(-1)
                    for (sfx in table.cdMachine.drainSfx()) HopSounds.play(table.engine, sfx)
                } else {
                    currentStep(-1)
                }
            },
        )
    }
    DisposableEffect(mediaSession) { onDispose { mediaSession.close() } }
    return mediaSession
}

@Composable
private fun rememberDualScreenHopActive(deckBus: com.goldenageretro.launcher.ThorDeckBus?): Boolean {
    val companion = LocalCompanionSurface.current
    val coverWallOn = CompanionWall.rememberOn()
    return deckBus != null &&
        companion != null &&
        isCompanionDeckInteractiveReady(
            hasDisplay = companion.display != null,
            reservedForGames = companion.reservedForGames,
            coverWallOn = coverWallOn,
            detailsCount = companion.occupation.details,
            restingShown = companion.occupation.restingShown,
            restingRefused = companion.occupation.restingRefused,
        )
}

/**
 * Flips the currently seated Vinyl or Cassette to the opposite side (`INV-HOP-VINYL-012`):
 * refuses to materialize records on an empty platter or fake Side B on a single-sided album, and routes Vinyl flips
 * through `onLoadStopped` so metadata, vinyl label artwork, `crate.index`, and groove durations stay intact.
 */
private fun flipActiveSideInPlace(crate: CrateState, table: HopTurntable, onLoadStopped: (Int) -> Unit) {
    val current = table.record?.track ?: return
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, current, crate.index)
    val alb = discPos.album ?: return
    if (alb.sideB.isEmpty()) return
    val currentlySideB = if (table.settings.deckMode == HopDeckMode.TAPE) {
        table.tapeMachine.activeSide == HopTapeSide.SIDE_B
    } else {
        table.record?.isSideB == true
    }
    val wantB = !currentlySideB
    val targetSide = if (wantB) alb.sideB else alb.sideA
    val first = targetSide.firstOrNull() ?: return
    val gIdx = crate.tracks.indexOfFirst { it.matchesTrack(first) }
    if (gIdx < 0) return
    if (table.settings.deckMode == HopDeckMode.TAPE) {
        // Let HopTapePlayerStage.consumeFlipCompleted() cue the flipped side once at animation end (no double-flip!).
        if (table.tapeMachine.startCassetteFlipAnimation(table.motor)) table.stop()
        for (sfx in table.tapeMachine.drainSfx()) HopSounds.play(table.engine, sfx)
        return
    }
    onLoadStopped(gIdx)
}

private fun commitTapeWindSeekToTurntable(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    crate: CrateState,
    table: HopTurntable,
    sideProg: Float,
) {
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val alb = discPos.album ?: return
    val wantB = table.tapeMachine.activeSide == HopTapeSide.SIDE_B && alb.sideB.isNotEmpty()
    val targetSide = if (wantB) alb.sideB else alb.sideA
    val durs = table.record?.sideDurations?.takeIf { it.size == targetSide.size } ?: List(targetSide.size) { 180.0 }
    val (sideIdx, posSec) = HopTapePhysics.resolveSideSeek(durs, sideProg * durs.sum())
    val target = targetSide.getOrNull(sideIdx) ?: return
    val gIdx = crate.tracks.indexOfFirst { it.matchesTrack(target) }
    if (gIdx >= 0) crate.index = gIdx
    val prog = (posSec / durs.getOrElse(sideIdx) { 180.0 }).coerceIn(0.0, 0.99)
    table.dropIntoTrackOnSameSide(target, sideIdx, targetSide.size, wantB, prog)
    launchTrackDescribe(context, scope, crate, table, target, alb, wantB)
}

// Keep dual-screen deck focus unchanged. On one screen, the actual buttons own focus,
// so handle physical gamepad shortcuts before a focused button can consume them.
private fun Modifier.routeDeckKeys(
    dualScreen: Boolean,
    route: (androidx.compose.ui.input.key.KeyEvent) -> Boolean,
): Modifier = if (dualScreen) onKeyEvent(route) else onPreviewKeyEvent(route)

private fun Modifier.hopDeckKeyControls(
    art: HopArt,
    view: View,
    table: HopTurntable,
    crate: CrateState,
    dualScreen: Boolean,
    getFocus: () -> HopControl,
    isFocusVisible: () -> Boolean,
    onFocusMoved: (HopControl) -> Unit,
    onPress: (HopControl) -> Unit,
    onStep: (Int) -> Unit,
    onSelectTrack: (Int) -> Unit,
    onFlipSide: () -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit,
): Modifier = routeDeckKeys(dualScreen) { event ->
    val native = event.nativeKeyEvent
    if (native.keyCode == KeyEvent.KEYCODE_BUTTON_Y) return@routeDeckKeys true
    if (native.action != KeyEvent.ACTION_DOWN) return@routeDeckKeys false
    // Hand the remote to Compose so arrows can traverse the console and the shelf.
    val gamepad = native.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
        native.device?.supportsSource(InputDevice.SOURCE_GAMEPAD) == true
    if (!dualScreen && !gamepad &&
        (native.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER ||
            native.keyCode == KeyEvent.KEYCODE_ENTER)
    ) return@routeDeckKeys false
    when (table.settings.deckMode) {
        HopDeckMode.CD -> handleCdKey(native.keyCode, table, crate, onSelectTrack)
        HopDeckMode.TAPE -> handleTapeKey(native.keyCode, table, onFlipSide, onCommitTapeWindSeek)
        HopDeckMode.VINYL -> {
            val layout = HopLayout(art.manifest, Size(view.width.toFloat(), view.height.toFloat()),
                deckOnly = dualScreen || view.height > view.width)
            val focus = getFocus()
            when (native.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (table.settings.lowAngleView) onStep(-1) else onFocusMoved(layout.neighbour(focus, -1, 0))
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (table.settings.lowAngleView) onStep(1) else onFocusMoved(layout.neighbour(focus, 1, 0))
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (table.settings.lowAngleView) table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT)
                    else onFocusMoved(layout.neighbour(focus, 0, -1))
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (table.settings.lowAngleView) table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT)
                    else onFocusMoved(layout.neighbour(focus, 0, 1))
                    true
                }
                // Consistent across ALL decks & views: A = Play/Start (or focused deck button in Overhead), X = Stop, Y = Cue/Flip!
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (table.settings.lowAngleView || !isFocusVisible()) onPress(HopControl.START) else onPress(focus)
                    true
                }
                KeyEvent.KEYCODE_BUTTON_X -> { table.stop(); true }
                KeyEvent.KEYCODE_BUTTON_SELECT -> {
                    table.updateSettings(table.settings.copy(lowAngleView = !table.settings.lowAngleView))
                    true
                }
                KeyEvent.KEYCODE_BUTTON_L1 -> { onStep(-1); true }
                KeyEvent.KEYCODE_BUTTON_R1 -> { onStep(1); true }
                KeyEvent.KEYCODE_BUTTON_L2 -> { table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT); true }
                KeyEvent.KEYCODE_BUTTON_R2 -> { table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT); true }
                else -> false
            }
        }
    }
}

private fun handleCdKey(keyCode: Int, table: HopTurntable, crate: CrateState, onSelectTrack: (Int) -> Unit): Boolean {
    val m = table.cdMachine
    val playing = table.motor && table.armMode == ArmMode.DOWN
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val handled = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
            if (playing) {
                if (m.onTransportButton(HopCdButton.PAUSE)) table.toggleDigitalPause()
            } else if (m.onTransportButton(HopCdButton.PLAY)) {
                table.startCleanDigitalPlayback()
            }
            true
        }
        KeyEvent.KEYCODE_BUTTON_X -> {
            if (m.onTransportButton(HopCdButton.STOP)) table.stopAndResetDigital()
            true
        }
        KeyEvent.KEYCODE_BUTTON_Y -> {
            if (m.requestEjectOrToggleLid(playing || table.motor || table.armMode == ArmMode.CUED)) {
                table.stopAndResetDigital()
            }
            true
        }
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (m.onTransportButton(HopCdButton.PREV)) {
                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, -1)
                if (idx >= 0) onSelectTrack(idx)
            }
            true
        }
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            if (m.onTransportButton(HopCdButton.NEXT)) {
                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, +1)
                if (idx >= 0) onSelectTrack(idx) else table.stopAndResetDigital()
            }
            true
        }
        KeyEvent.KEYCODE_BUTTON_L2 -> {
            val key = m.seatedAlbumKey ?: table.record?.track?.uri?.toString()
            if (!m.holdLocked && table.record != null && key != null) {
                table.stopAndResetDigital()
                m.startDiscLoadAnimation(key)
            }
            true
        }
        KeyEvent.KEYCODE_BUTTON_R2 -> { m.toggleHold(); true }
        else -> false
    }
    for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
    return handled
}

private fun handleTapeKey(
    keyCode: Int,
    table: HopTurntable,
    onFlipSide: () -> Unit,
    onCommitTapeWindSeek: (Float) -> Unit,
): Boolean {
    val m = table.tapeMachine
    val playing = table.motor && table.armMode == ArmMode.DOWN
    val handled = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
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
            true
        }
        KeyEvent.KEYCODE_BUTTON_X -> {
            if (m.pressTransport(HopTapeButton.STOP)) table.stop()
            true
        }
        KeyEvent.KEYCODE_BUTTON_Y -> {
            if (m.requestEjectOrToggleDoor(playing || table.motor || table.armMode == ArmMode.CUED)) table.stop()
            true
        }
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (m.pressTransport(HopTapeButton.REWIND) && playing) table.stop()
            true
        }
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            if (m.pressTransport(HopTapeButton.FAST_FORWARD) && playing) table.stop()
            true
        }
        KeyEvent.KEYCODE_BUTTON_L2 -> { onFlipSide(); true }
        KeyEvent.KEYCODE_BUTTON_R2 -> { m.cycleShellStyle(); true }
        else -> false
    }
    for (sfx in m.drainSfx()) HopSounds.play(table.engine, sfx)
    return handled
}

@Composable
private fun HopDualPrimaryContent(
    onSearch: () -> Unit,
    art: HopArt,
    table: HopTurntable,
    crate: CrateState,
    words: HopWords,
    getVinylState: () -> VinylState,
    getTick: () -> Long,
    focus: HopControl?,
    playerOnTopScreen: Boolean,
    onDeckControl: (HopControl) -> Unit,
    onSelectTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit,
    onStepTrack: (Int) -> Unit,
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onClose: () -> Unit,
    onSwapScreens: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val flipTapeSide = {
        val alb = discPos.album
        if (alb != null && alb.sideB.isNotEmpty()) {
            val wantB = table.tapeMachine.activeSide == HopTapeSide.SIDE_B
            val targetSide = if (wantB) alb.sideB else alb.sideA
            val first = targetSide.firstOrNull()
            if (first != null) onPlayTrack(first, false)
        }
    }
    val flipVinylSide = {
        flipActiveSideInPlace(crate, table) { idx ->
            crate.tracks.getOrNull(idx)?.let { onPlayTrack(it, false) }
        }
    }
    val commitWindSeek: (Float) -> Unit = { sideProg ->
        commitTapeWindSeekToTurntable(context, scope, crate, table, sideProg)
    }
    if (playerOnTopScreen) {
        val useAlbumScope = table.settings.deckMode == HopDeckMode.CD && discPos.album != null
        HopDeckPlayerSurface(
            art = art,
            table = table,
            words = words,
            getVinylState = getVinylState,
            getFrameTick = getTick,
            crateCount = if (useAlbumScope) discPos.albumTrackCount else crate.tracks.size,
            crateIndex = if (useAlbumScope) discPos.trackIndexInAlbum else crate.index,
            activeAlbum = discPos.album,
            focus = focus,
            onDeckControl = onDeckControl,
            onPrevTrack = {
                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, -1)
                if (idx >= 0) onSelectTrack(idx)
            },
            onNextTrack = {
                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, +1)
                if (idx >= 0) onSelectTrack(idx) else table.stopAndResetDigital()
            },
            onFlipTapeSide = flipTapeSide,
            onFlipVinylSide = flipVinylSide,
            onCommitTapeWindSeek = commitWindSeek,
        )
    } else {
        var coarseState by remember(table) { mutableStateOf(table.engine.state()) }
        LaunchedEffect(table) {
            var lastSec = -1
            var lastPlaying = false
            while (true) {
                val st = table.engine.state()
                val sr = table.sampleRate
                val sec = if (sr > 0) (table.playbackFrame(st) / sr).toInt() else 0
                val playing = table.isActivelyPlaying(st)
                if (sec != lastSec || playing != lastPlaying) {
                    lastSec = sec
                    lastPlaying = playing
                    coarseState = st
                }
                delay(250L)
            }
        }
        HopZoomableStage(resetKey = table.settings.deckMode) {
            HopUpperDualScreen(
                onSearch = onSearch,
                art = art,
                table = table,
                state = coarseState,
                getLiveVuState = getVinylState,
                tracks = crate.tracks,
                albums = crate.albums,
                activeIndex = crate.index,
                folderLabel = crate.folderLabel,
                scanning = crate.scanning,
                onSelectTrack = onSelectTrack,
                onPlayTrack = onPlayTrack,
                onChooseFolder = onChooseFolder,
                onOpenNetwork = onOpenNetwork,
                onClose = onClose,
                onSwapScreens = onSwapScreens,
                onPrevTrack = { onStepTrack(-1) },
                onNextTrack = { onStepTrack(1) },
                onDeckControl = onDeckControl,
                onFlipTapeSide = flipTapeSide,
                onFlipVinylSide = flipVinylSide,
                onCommitTapeWindSeek = commitWindSeek,
            )
        }
    }
}

@Composable
private fun HopFrameLoop(
    table: HopTurntable,
    stick: StickState,
    mediaSession: HopMediaSession,
    reduced: Boolean,
    latest: Array<VinylState?>,
    visible: Boolean,
    onTapeFlip: () -> Unit,
    onFrame: (Long, VinylState) -> Unit,
) {
    LaunchedEffect(table, reduced, visible) {
        var transportMoving = false
        var lastRendered = 0L
        while (true) {
            withFrameNanos { now ->
                val profile = table.performanceGovernor.activeProfile
                val elapsedNs = if (lastRendered == 0L) profile.frameIntervalNs else now - lastRendered
                if (lastRendered != 0L && elapsedNs < (profile.frameIntervalNs * 0.85).toLong()) {
                    return@withFrameNanos
                }
                val workStartNs = System.nanoTime()
                val dtSec = if (lastRendered == 0L) 1f / 60f else (elapsedNs / 1e9f).coerceIn(0f, 0.1f)
                val state = table.frame(now, reduced)
                val dt = dtSec.coerceIn(0f, 0.05f)
                if (!visible) {
                    val playing = table.isActivelyPlaying(state)
                    transportMoving = when (table.settings.deckMode) {
                        HopDeckMode.CD -> stepCdTransport(table.cdMachine, table, dt, playing, state)
                        HopDeckMode.TAPE -> stepTapeTransport(table.tapeMachine, table, dt, playing, state, onTapeFlip)
                        HopDeckMode.VINYL -> false
                    }
                } else if (table.settings.deckMode == HopDeckMode.VINYL) {
                    jog(table, stick, state, dt)
                }
                val wasFirst = lastRendered == 0L
                lastRendered = now
                latest[0] = state
                if (visible) onFrame(now, state)
                if (!wasFirst && visible) {
                    val workMs = (System.nanoTime() - workStartNs) / 1_000_000f
                    val droppedVsync = elapsedNs > (profile.frameIntervalNs * 1.15).toLong()
                    val sampleMs = maxOf(workMs, if (droppedVsync) elapsedNs / 1_000_000f else 6f)
                    table.performanceGovernor.recordFrameSample(sampleMs, dtSec)
                }
                val rec = table.record
                if (rec != null && table.sampleRate > 0) {
                    val posMs = (table.playbackFrame(state) / table.sampleRate * 1000.0).toLong()
                    val durMs = (table.totalFrames.toDouble() / table.sampleRate * 1000.0).toLong()
                    val isPlaying = table.armMode == ArmMode.DOWN && table.motor
                    val speed = if (isPlaying) {
                        val r = state.rate.toFloat()
                        if (kotlin.math.abs(r) > 0.01f) r else if (table.reverse) -1f else 1f
                    } else 0f
                    mediaSession.update(
                        title = rec.info?.title ?: rec.track.title,
                        artist = rec.info?.artist ?: rec.track.artist,
                        album = rec.info?.album ?: rec.track.album,
                        playing = isPlaying,
                        positionMs = posMs,
                        durationMs = durMs,
                        trackKey = rec.track.uri.toString(),
                        playbackSpeed = speed,
                    )
                } else if (rec == null) {
                    mediaSession.setStopped()
                }
            }
            val state = latest[0]
            val armSettled = (table.armMode == ArmMode.REST && table.lift <= 0f) ||
                (table.armMode == ArmMode.CUED && table.lift >= 1f)
            val still = !transportMoving && !table.playbackRequested && state != null && state.rate == 0.0 && !state.touching &&
                armSettled && table.arrival >= 1f && table.flipProgress >= 1f && !table.unloading && stick.x == 0f
            if (!visible && !still) delay(38L)
            if (still) {
                lastRendered = 0L
                delay(IDLE_POLL_MILLIS)
            }
        }
    }
}

@Composable
private fun HopSingleScreenStage(
    media: HopMediaSession,
    art: HopArt,
    table: HopTurntable,
    crate: CrateState,
    words: HopWords,
    measurer: androidx.compose.ui.text.TextMeasurer,
    getVinylState: () -> VinylState,
    getTick: () -> Long,
    focus: HopControl?,
    crateDrawerOpen: Boolean,
    onControlFocus: (HopControl) -> Unit,
    onPress: (HopControl) -> Unit,
    onSelectTrack: (Int) -> Unit,
    onPlayTrack: (HopTrack, Boolean) -> Unit,
    onChooseFolder: () -> Unit,
    onOpenNetwork: () -> Unit = {},
    onDismissCrate: () -> Unit,
    onSearch: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mode = table.settings.deckMode
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val flipSingleVinyl = {
        flipActiveSideInPlace(crate, table) { idx ->
            crate.tracks.getOrNull(idx)?.let { onPlayTrack(it, false) }
        }
    }
    val flip: () -> Unit = {
        if (mode == HopDeckMode.TAPE) {
            flipActiveSideInPlace(crate, table) { idx -> crate.tracks.getOrNull(idx)?.let { onPlayTrack(it, false) } }
        } else {
            flipSingleVinyl()
        }
    }
    HopSingleConsole(table, media, onPress, flip, onChooseFolder, onOpenNetwork, onSearch, onClose) { portrait ->
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (!portrait && mode != HopDeckMode.VINYL) {
                    HopGiantVuTowerPanel(
                        art = art,
                        table = table,
                        showCover = true,
                        state = table.engine.state(),
                        getLiveVuState = getVinylState,
                        activeIndex = if (mode == HopDeckMode.CD) discPos.trackIndexInAlbum
                            .coerceAtLeast(0) else crate.index,
                        trackCount = if (mode == HopDeckMode.CD) discPos.albumTrackCount else crate.tracks.size,
                        liveTrack = table.record?.track?.let { cur ->
                            crate.tracks.firstOrNull { it.matchesTrack(cur) } },
                        modifier = Modifier.fillMaxWidth(0.26f).fillMaxHeight().padding(6.dp),
                    )
                }
                when (mode) {
                    HopDeckMode.TAPE -> HopZoomableStage(resetKey = HopDeckMode.TAPE,
                        modifier = Modifier.fillMaxSize()) {
                        HopTapePlayerStage(
                            art = art,
                            table = table,
                            activeAlbum = discPos.album,
                            getVinylState = getVinylState,
                            machine = table.tapeMachine,
                            onFlipSide = {
                                val alb = discPos.album ?: return@HopTapePlayerStage
                                if (alb.sideB.isEmpty()) return@HopTapePlayerStage
                                val wantB = table.tapeMachine.activeSide == HopTapeSide.SIDE_B
                                val targetSide = if (wantB) alb.sideB else alb.sideA
                                val first = targetSide.firstOrNull() ?: return@HopTapePlayerStage
                                onPlayTrack(first, false)
                            },
                            onCommitWindSeek = { sideProg ->
                                commitTapeWindSeekToTurntable(context, scope, crate, table, sideProg)
                            },
                        )
                    }
                    HopDeckMode.CD -> HopZoomableStage(resetKey = HopDeckMode.CD, modifier = Modifier.fillMaxSize()) {
                        HopCdPlayerStage(
                            art = art,
                            table = table,
                            getVinylState = getVinylState,
                            machine = table.cdMachine,
                            activeTrackIndex = discPos.trackIndexInAlbum,
                            trackCount = discPos.albumTrackCount,
                            activeAlbum = discPos.album,
                            onPrevTrack = {
                                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album,
                                    crate.tracks, table.record?.track, -1)
                                if (idx >= 0) onSelectTrack(idx)
                            },
                            onNextTrack = {
                                val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album,
                                    crate.tracks, table.record?.track, +1)
                                if (idx >= 0) onSelectTrack(idx) else table.stopAndResetDigital()
                            },
                        )
                    }
                    HopDeckMode.VINYL -> HopSingleScreenVinylDeck(
                        art, table, crate, words, measurer, getVinylState, getTick, focus, portrait,
                        onControlFocus, onPress, flipSingleVinyl,
                    )
                }
            }
            if (portrait) HopPhoneMeters(art, table, getVinylState, measurer)
        }
    }
    if (crateDrawerOpen) {
        // A focusable window prevents a remote from reaching transport buttons behind the drawer.
        androidx.compose.ui.window.Popup(
            onDismissRequest = onDismissCrate,
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) {
            HopCrateDrawer(
                tracks = crate.tracks,
                albums = crate.albums,
                activeIndex = crate.index,
                folderLabel = crate.folderLabel,
                scanning = crate.scanning,
                art = art,
                table = table,
                onSelectTrack = onSelectTrack,
                onPlayTrack = onPlayTrack,
                onChooseFolder = onChooseFolder,
                onOpenNetwork = onOpenNetwork,
                onDismiss = onDismissCrate,
            )
        }
    }
}

@Composable
private fun HopSingleScreenVinylDeck(
    art: HopArt,
    table: HopTurntable,
    crate: CrateState,
    words: HopWords,
    measurer: androidx.compose.ui.text.TextMeasurer,
    getVinylState: () -> VinylState,
    getTick: () -> Long,
    focus: HopControl?,
    deckOnly: Boolean,
    onControlFocus: (HopControl) -> Unit,
    onPress: (HopControl) -> Unit,
    flipSingleVinyl: () -> Unit,
) {
    val lastPlatterTap = remember { LongArray(1) }
    val lastPlatterPos = remember { arrayOf(Offset.Zero) }
    HopZoomableStage(resetKey = HopDeckMode.VINYL, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(art, table, deckOnly) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (table.settings.lowAngleView) {
                            val hit = HopLowAngleStage.hitControl(size.toSize(), down.position, table.needleCamera)
                            if (hit != null) {
                                if (awaitCleanSingleTap(down)) onPress(hit)
                                return@awaitEachGesture
                            }
                            if (!table.motor && tryPlatterDoubleTapFlip(down,
                                lastPlatterTap, lastPlatterPos, flipSingleVinyl)) {
                                return@awaitEachGesture
                            }
                            scratch(table, HopLayout(art.manifest, size.toSize(), deckOnly = true), down)
                            return@awaitEachGesture
                        }
                        val layout = HopLayout(art.manifest, size.toSize(), deckOnly)
                        val point = layout.deck(down.position)
                        val control = layout.controlAt(point)
                        when {
                            onArm(table, art.manifest, point) -> dragArm(table, layout, down)
                            control == HopControl.PITCH -> {
                                onControlFocus(HopControl.PITCH)
                                if (deckOnly) dragDeckPitch(table, layout, down) else dragPitch(table, layout, down)
                            }
                            control != null -> {
                                if (awaitCleanSingleTap(down)) {
                                    onControlFocus(control)
                                    onPress(control)
                                }
                            }
                            !table.motor && tryPlatterDoubleTapFlip(down, lastPlatterTap,
                                lastPlatterPos, flipSingleVinyl) -> Unit
                            else -> scratch(table, layout, down)
                        }
                    }
                },
            ) {
                val now = getTick()
                val state = getVinylState()
                val layout = HopLayout(art.manifest, size, deckOnly = deckOnly || table.settings.lowAngleView)
                val scene = HopScene(art, layout, table, state, now, words,
                    measurer, focus, crate.tracks.size, crate.index)
                if (table.settings.lowAngleView) {
                    with(HopLowAngleStage) { draw(scene, dustCoverClosed = table.settings.dustCoverClosed) }
                } else if (deckOnly) {
                    drawHopDeckOnly(scene)
                } else {
                    drawHop(scene)
                }
            }
        }
    }
}

/** Publishes the full-screen interactive GoldenAge Records turntable / CD player to the lower screen on dual-screen devices. */
@Composable
private fun BindHopDualDeck(
    // The primary window owns the search dialog and Typewriter input session for both displays.
    onSearch: () -> Unit,
    deckBus: com.goldenageretro.launcher.ThorDeckBus?,
    art: HopArt,
    table: HopTurntable,
    words: HopWords,
    crate: CrateState,
    focus: HopControl?,
    playerOnTopScreen: Boolean,
    onDeckControl: (HopControl) -> Unit,
    onSelectTrack: (Int) -> Unit = {},
    onPlayTrack: (HopTrack, Boolean) -> Unit = { _, _ -> },
    onChooseFolder: () -> Unit = {},
    onOpenNetwork: () -> Unit = {},
    onClose: () -> Unit = {},
    onSwapScreens: () -> Unit = {},
) {
    if (deckBus == null) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val discPos = HopDiscQueue.resolvePosition(crate.albums, crate.tracks, table.record?.track, crate.index)
    val useAlbumScope = table.settings.deckMode == HopDeckMode.CD && discPos.album != null
    val hopDeckState = ThorHopDeckState(
        onSearch = onSearch,
        art = art,
        table = table,
        words = words,
        crateCount = if (useAlbumScope) discPos.albumTrackCount else crate.tracks.size,
        crateIndex = if (useAlbumScope) discPos.trackIndexInAlbum else crate.index,
        focus = focus,
        playerOnTopScreen = playerOnTopScreen,
        tracks = crate.tracks,
        albums = crate.albums,
        activeAlbum = discPos.album,
        folderLabel = crate.folderLabel,
        scanning = crate.scanning,
        onDeckControl = onDeckControl,
        onSelectTrack = onSelectTrack,
        onPlayTrack = onPlayTrack,
        onChooseFolder = onChooseFolder,
        onOpenNetwork = onOpenNetwork,
        onClose = onClose,
        onSwapScreens = onSwapScreens,
        onPrevTrack = {
            val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, -1)
            if (idx >= 0) onSelectTrack(idx)
        },
        onNextTrack = {
            val idx = HopDiscQueue.stepGlobalIndexWithinAlbum(discPos.album, crate.tracks, table.record?.track, +1)
            if (idx >= 0) onSelectTrack(idx) else table.stopAndResetDigital()
        },
        onFlipTapeSide = {
            val alb = discPos.album ?: return@ThorHopDeckState
            if (alb.sideB.isEmpty()) return@ThorHopDeckState
            val wantB = table.tapeMachine.activeSide == HopTapeSide.SIDE_B
            val targetSide = if (wantB) alb.sideB else alb.sideA
            val first = targetSide.firstOrNull() ?: return@ThorHopDeckState
            onPlayTrack(first, false)
        },
        onFlipVinylSide = {
            flipActiveSideInPlace(crate, table) { idx ->
                crate.tracks.getOrNull(idx)?.let { onPlayTrack(it, false) }
            }
        },
        onCommitTapeWindSeek = { sideProg ->
            commitTapeWindSeekToTurntable(context, scope, crate, table, sideProg)
        },
    )
    SideEffect { deckBus.hop = hopDeckState }
    DisposableEffect(deckBus) { onDispose { deckBus.hop = null } }
}

@Composable
private fun HopMotionInput(view: View, stick: StickState) {
    DisposableEffect(view, stick) {
        view.setOnGenericMotionListener { _, event ->
            val pad = event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
                event.source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD
            if (!pad || event.action != MotionEvent.ACTION_MOVE) return@setOnGenericMotionListener false
            val raw = event.getAxisValue(MotionEvent.AXIS_X)
            stick.x = if (abs(raw) <= STICK_DEADZONE) 0f else raw
            stick.x != 0f
        }
        onDispose {
            stick.x = 0f
            view.setOnGenericMotionListener(null)
        }
    }
}

@Composable
private fun HopLifecycle(
    context: android.content.Context,
    table: HopTurntable,
    mediaSession: HopMediaSession,
) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(table, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (!HopHandoff.shouldPreservePlaybackOnStop()) {
                        table.standDown()
                        mediaSession.setStopped()
                        mediaSession.setActive(false)
                    }
                }
                Lifecycle.Event.ON_START -> {
                    HopHandoff.clearExternalReferenceBrowse()
                    mediaSession.setActive(true)
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            HapticFeedbackEngine.cancelPending()
            HopLowAngleStage.clearCaches()
            HopVuPlateCache.clear()
            HopOverheadDeckCache.clear()
            CrateArtCache.clear()
            HopButtonSprites.clear()
            HopSprites.evictAll()
            HopArtworkRepository.shared(context).clearMemoryCaches()
            table.close()
        }
    }
}

/**
 * The thumbstick: with the arm hovering it carries the arm across the record; with the stylus down it turns the
 * record under the stylus like a hand would, forward or back, and lets go when the stick centres.
 */
private fun jog(table: HopTurntable, stick: StickState, state: VinylState, seconds: Float) {
    val push = stick.x
    val canJog = push != 0f && table.armMode == ArmMode.DOWN && table.sampleRate > 0
    if (canJog) {
        if (!stick.jogging) {
            stick.jogging = true
            stick.jogFrame = state.position
            table.engine.touchBegin()
        }
        val rate = push * JOG_SPEED
        stick.jogFrame = (stick.jogFrame + rate * table.sampleRate * seconds).coerceIn(0.0, (table.totalFrames - 1).toDouble())
        table.engine.touchMove(stick.jogFrame, rate.toDouble())
    } else if (stick.jogging) {
        stick.jogging = false
        table.engine.touchEnd()
    }
    if (push != 0f && table.armMode == ArmMode.CUED) table.nudgeArm(-push * ARM_UNITS_PER_SECOND * seconds)
}

/** True when a touch at [point] takes hold of the tonearm: on the headshell, or along the tube away from the pivot. */
internal fun onArm(table: HopTurntable, manifest: HopManifest, point: DeckPoint): Boolean {
    val arm = manifest.arm
    val stylus = arm.stylusAt(table.armRadius)
    if (point.distanceTo(stylus) <= HEADSHELL_REACH) return true
    val alongX = stylus.x - arm.pivot.x
    val alongY = stylus.y - arm.pivot.y
    val t = ((point.x - arm.pivot.x) * alongX + (point.y - arm.pivot.y) * alongY) / (alongX * alongX + alongY * alongY)
    if (t < TUBE_FROM || t > 1f) return false
    return hypot(point.x - (arm.pivot.x + alongX * t), point.y - (arm.pivot.y + alongY * t)) <= TUBE_REACH
}

internal suspend fun AwaitPointerEventScope.dragArm(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val arm = layout.manifest.arm
    val offset = arm.bearingAt(table.armRadius) - arm.bearingTo(layout.deck(down.position))
    table.grabArm()
    try {
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.changes.size > 1) break
            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            table.swingArm(arm.bearingTo(layout.deck(change.position)) + offset)
            change.consume()
        }
    } finally {
        table.releaseArm()
    }
}

private suspend fun AwaitPointerEventScope.dragPitch(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val panel = layout.rect(HopLayout.PITCH_PANEL)
    val trackLeft = panel.left + 12f * layout.scale
    val trackWidth = (panel.width - 24f * layout.scale).coerceAtLeast(1f)
    fun percentFor(x: Float): Float {
        val frac = ((x - trackLeft) / trackWidth).coerceIn(0f, 1f)
        return (frac * 2f - 1f) * StrobePhysics.PITCH_RANGE_PERCENT
    }
    var dragged = false
    val startX = down.position.x
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.size > 1) return
        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) break
        if (abs(change.position.x - startX) > 6f) dragged = true
        if (dragged) table.setPitch(percentFor(change.position.x), snapCenter = true)
        change.consume()
    }
    if (!dragged) {
        val rel = (startX - panel.center.x) / (panel.width / 2f)
        when {
            abs(rel) <= 0.30f -> table.resetPitch()
            rel < 0f -> table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT)
            else -> table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT)
        }
    }
}

/** Horizontal Pitch ±8% strobe-sync fader drag directly on the full-screen lower turntable deck. */
internal suspend fun AwaitPointerEventScope.dragDeckPitch(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val panel = layout.rect(HopLayout.DECK_PITCH_SLIDER)
    val trackLeft = panel.left + 14f * layout.scale
    val trackWidth = (panel.width - 28f * layout.scale).coerceAtLeast(1f)
    fun percentFor(x: Float): Float {
        val frac = ((x - trackLeft) / trackWidth).coerceIn(0f, 1f)
        return (frac * 2f - 1f) * StrobePhysics.PITCH_RANGE_PERCENT
    }
    var dragged = false
    val startX = down.position.x
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.size > 1) return
        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) break
        if (abs(change.position.x - startX) > 6f) dragged = true
        if (dragged) table.setPitch(percentFor(change.position.x), snapCenter = true)
        change.consume()
    }
    if (!dragged) {
        val rel = (startX - panel.center.x) / (panel.width / 2f)
        when {
            abs(rel) <= 0.25f -> table.resetPitch()
            rel < 0f -> table.stepPitch(-StrobePhysics.PITCH_STEP_PERCENT)
            else -> table.stepPitch(StrobePhysics.PITCH_STEP_PERCENT)
        }
    }
}

/** A finger on the record: the audio follows the hand, by the angle it has turned about the spindle. */
internal suspend fun AwaitPointerEventScope.scratch(table: HopTurntable, layout: HopLayout, down: PointerInputChange) {
    val spindle = layout.px(layout.manifest.spindle)
    val radius = table.shape.radius * layout.scale
    fun distance(change: PointerInputChange) = hypot(change.position.x - spindle.x, change.position.y - spindle.y)
    if (distance(down) > radius) return
    val tracker = table.scratchTracker() ?: return
    fun angle(x: Float, y: Float) = atan2((y - spindle.y).toDouble(), (x - spindle.x).toDouble())
    // Too near the spindle a millimetre of finger is a large angle; the record is simply held there.
    fun steady(x: Float, y: Float) = hypot(x - spindle.x, y - spindle.y) > radius * 0.12f
    table.engine.touchBegin()
    tracker.begin(angle(down.position.x, down.position.y), table.engine.state().position, down.uptimeMillis * NANOS_PER_MILLI)
    try {
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.changes.size > 1) break
            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            // Every sample the touch panel delivered, in order, with its own time.
            for (past in change.historical) {
                tracker.move(angle(past.position.x, past.position.y), past.uptimeMillis * NANOS_PER_MILLI,
                    steady(past.position.x, past.position.y))
            }
            val target = tracker.move(angle(change.position.x, change.position.y), change.uptimeMillis * NANOS_PER_MILLI,
                steady(change.position.x, change.position.y))
            table.engine.touchMove(target.frame, target.rate)
            change.consume()
        }
    } finally {
        table.engine.touchEnd()
    }
}

private fun cueFor(feel: HopFeel): HapticCue = when (feel) {
    HopFeel.SWITCH -> HapticCue.HOP_SWITCH
    HopFeel.NEEDLE_DROP -> HapticCue.HOP_NEEDLE_DROP
    HopFeel.ARM_LIFT -> HapticCue.HOP_ARM_LIFT
    HopFeel.GROOVE -> HapticCue.HOP_GROOVE
    HopFeel.ARM_REST -> HapticCue.HOP_ARM_REST
}

private const val IDLE_POLL_MILLIS = 120L
private const val STICK_DEADZONE = 0.18f
private const val JOG_SPEED = 3f
private const val ARM_UNITS_PER_SECOND = 55f
private const val HEADSHELL_REACH = 30f
private const val TUBE_REACH = 13f
private const val TUBE_FROM = 0.3f
private const val NANOS_PER_MILLI = 1_000_000L
