/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Presentation deck mode inside The Hop (all share one single audio engine, queue & artwork repository). */
internal enum class HopDeckMode {
    VINYL,
    CD,
    TAPE,
}

/** Mechanical lid domain for GoldenAge Digital portable CD player (`HOP-CD-MECH-001`). */
internal enum class HopCdLidState {
    CLOSED_LATCHED,
    UNLATCHING,
    OPENING,
    OPEN,
    CLOSING,
}

/** Hinged transparent jewel case domain (`HOP-CD-GEO-004`). */
internal enum class HopCdCaseState {
    CLOSED,
    OPENING,
    OPEN,
    CLOSING,
}

/** Single-owner physical disc custody — a disc exists in strictly ONE location at a time (`HOP-CD-MECH-003`). */
internal enum class HopCdDiscOwner {
    IN_CASE,
    HELD,
    ALIGNING,
    SEATED_IN_PLAYER,
    RETURNING,
}

/** Visual-only optical presentation domain; NEVER acts as an independent audio clock (`HOP-CD-AUD-001`). */
internal enum class HopCdOpticalState {
    IDLE,
    SPIN_UP,
    READ_TOC,
    READY,
    PLAY_VISUAL,
    PAUSE_VISUAL,
    SEEK_VISUAL,
    SPIN_DOWN,
    ERROR_VISUAL,
}

/** Tactile controls on the GoldenAge Digital chassis front strip. */
internal enum class HopCdButton {
    PLAY,
    PAUSE,
    STOP,
    PREV,
    NEXT,
    EJECT,
    HOLD,
}

/** Normalized rigid lid pose derived around the stationary rear hinge axis (`HOP-CD-GEO-002`). */
internal data class HopCdLidPose(
    val angleDeg: Float,
    val showingInner: Boolean,
    val rimVisibility: Float,
    val discOccluded: Boolean,
    val verticalScale: Float,
)

/** Authoritative snapshot rendered inside the monochrome olive-grey segmented LCD (`HOP-CD-AUD-006`). */
internal data class HopCdLcdSnapshot(
    val trackText: String,
    val timeText: String,
    val statusText: String,
    val holdActive: Boolean,
    val playing: Boolean,
    val paused: Boolean,
    val stopped: Boolean,
    val ledOn: Boolean,
)

/**
 * Pure Red Book Compact Disc optical geometry & rigid-body projection helpers (`HOP-CD-MECH-005`).
 * Zero Android dependencies so every formula is unit-tested deterministically.
 */
internal object HopCdOptics {
    /** Standard 120mm CD program area: inner lead-in radius 25mm to outer program rim 58mm. */
    const val R_START_MM = 25f
    const val R_END_MM = 58f
    const val LID_OPEN_DEG = 95f
    const val CASE_OPEN_DEG = 152f
    const val OCCLUSION_THRESHOLD_DEG = 8f

    /**
     * Exact Constant Linear Velocity (CLV) inside-out optical pickup radius in mm for normalized album/track
     * progress `p in [0, 1]`: `r(p) = sqrt(r_start^2 + p * (r_end^2 - r_start^2))`.
     */
    fun pickupRadiusMm(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        val r2 = R_START_MM * R_START_MM + p * (R_END_MM * R_END_MM - R_START_MM * R_START_MM)
        return sqrt(r2)
    }

    /** Normalized [0..1] position along the horizontal pickup sled rail (0 = inner 25mm, 1 = outer 58mm). */
    fun pickupRailNormalized(progress: Float): Float {
        val r = pickupRadiusMm(progress)
        return ((r - R_START_MM) / (R_END_MM - R_START_MM)).coerceIn(0f, 1f)
    }

    /**
     * Visual-only CLV rotational speed (~500 RPM near inner 25mm lead-in decelerating to ~200 RPM at outer 58mm rim).
     * Strictly visual — NEVER alters or couples to the authoritative audio playback rate (`HOP-CD-MECH-005`).
     */
    fun clvVisualRpm(progress: Float): Float {
        val r = pickupRadiusMm(progress)
        // v = 1.25 m/s => RPM = (v * 60) / (2 * pi * r_m); ~477 RPM @ 25mm -> ~206 RPM @ 58mm.
        return ((1.25f * 60f) / (2f * PI.toFloat() * (r / 1000f))).coerceIn(195f, 510f)
    }

    /** Rigid lid pose about rear hinge axis H: opaque lid fully occludes the disc when closed (`HOP-CD-GFX-001`). */
    fun lidPose(angleDeg: Float): HopCdLidPose {
        val clamped = angleDeg.coerceIn(0f, LID_OPEN_DEG)
        val rad = Math.toRadians(clamped.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        // Transition from outer lid face -> chamfered edge rim -> inner lid face around ~52 degrees in front-elevated view.
        val showingInner = clamped >= 52f
        val rimVisibility = (1f - abs(clamped - 52f) / 18f).coerceIn(0f, 1f)
        val discOccluded = clamped < OCCLUSION_THRESHOLD_DEG
        val verticalScale = if (showingInner) sinA.coerceAtLeast(0.18f) else cosA.coerceAtLeast(0.16f)
        return HopCdLidPose(
            angleDeg = clamped,
            showingInner = showingInner,
            rimVisibility = rimVisibility,
            discOccluded = discOccluded,
            verticalScale = verticalScale,
        )
    }

    /** Builds authoritative LCD text from real engine state — uses `--:--` for unknown metadata, never fabricates TOC. */
    fun formatLcd(
        lidState: HopCdLidState,
        discOwner: HopCdDiscOwner,
        opticalState: HopCdOpticalState,
        holdLocked: Boolean,
        trackIndexZeroBased: Int,
        trackCount: Int,
        positionSeconds: Double,
        durationSeconds: Double,
        playing: Boolean,
        paused: Boolean,
        nonCanonicalVinylState: Boolean,
    ): HopCdLcdSnapshot {
        val discSeated = discOwner == HopCdDiscOwner.SEATED_IN_PLAYER
        val lidClosed = lidState == HopCdLidState.CLOSED_LATCHED
        val trackText = when {
            !discSeated -> "TR --"
            trackCount <= 0 || trackIndexZeroBased < 0 -> "TR --"
            else -> "TR %02d".format((trackIndexZeroBased + 1).coerceIn(1, 99))
        }
        val statusText = when {
            holdLocked -> "HOLD"
            !lidClosed -> "OPEN"
            !discSeated -> "NO DISC"
            nonCanonicalVinylState -> "VINYL"
            opticalState == HopCdOpticalState.SPIN_UP || opticalState == HopCdOpticalState.READ_TOC -> "READ"
            opticalState == HopCdOpticalState.SPIN_DOWN -> "STOP"
            opticalState == HopCdOpticalState.SEEK_VISUAL -> "SEEK"
            playing -> "PLAY"
            paused -> "PAUSE"
            else -> "STOP"
        }
        val timeText = when {
            !discSeated || !lidClosed -> "--:--"
            opticalState == HopCdOpticalState.READ_TOC || opticalState == HopCdOpticalState.SPIN_UP -> "00:00"
            durationSeconds <= 0.0 || positionSeconds.isNaN() || positionSeconds < 0.0 -> "--:--"
            else -> {
                val sec = positionSeconds.toInt().coerceAtLeast(0)
                "%02d:%02d".format((sec / 60).coerceAtMost(99), sec % 60)
            }
        }
        return HopCdLcdSnapshot(
            trackText = trackText,
            timeText = timeText,
            statusText = statusText,
            holdActive = holdLocked,
            playing = playing && discSeated && lidClosed,
            paused = paused && discSeated && lidClosed,
            stopped = !playing && !paused,
            ledOn = discSeated && lidClosed && (playing || opticalState == HopCdOpticalState.SPIN_UP ||
                opticalState == HopCdOpticalState.READ_TOC),
        )
    }
}

/**
 * Pure single-album / single-CD tracklist indexer & boundary navigator.
 * Guarantees CD playback, LCD track numbering (`TR 01..TR N`), PREV/NEXT buttons, and end-of-track auto-advance
 * stay 100% inside the currently loaded CD/album and NEVER roll into tracks from other albums.
 */
internal object HopDiscQueue {
    data class DiscPosition(
        val album: HopAlbum?,
        val trackIndexInAlbum: Int,
        val albumTrackCount: Int,
    )

    fun resolvePosition(
        albums: List<HopAlbum>,
        allTracks: List<HopTrack>,
        activeTrack: HopTrack?,
        fallbackGlobalIndex: Int,
    ): DiscPosition {
        val current = activeTrack ?: allTracks.getOrNull(fallbackGlobalIndex) ?: return DiscPosition(null, -1, 0)
        val album = albums.firstOrNull { a -> a.tracks.any { it.matchesTrack(current) } }
            ?: return DiscPosition(null, -1, 0)
        val idx = album.tracks.indexOfFirst { it.matchesTrack(current) }
        return DiscPosition(album, idx, album.tracks.size)
    }

    /**
     * Resolves the global `allTracks` index for stepping `delta` tracks strictly within `album`:
     * - `delta > 0` past the final track of this CD returns `-1` (stop cleanly at end of disc — never cross albums).
     * - `delta < 0` on Track 1 stays on Track 1 of this CD (never jumps backward into a previous album).
     */
    fun stepGlobalIndexWithinAlbum(
        album: HopAlbum?,
        allTracks: List<HopTrack>,
        currentTrack: HopTrack?,
        delta: Int,
    ): Int {
        if (album == null || album.tracks.isEmpty()) return -1
        val curIdx = if (currentTrack != null) album.tracks.indexOfFirst { it.matchesTrack(currentTrack) } else -1
        val resolvedCurrentKey = if (curIdx >= 0) album.tracks[curIdx].uri.toString() else currentTrack?.uri?.toString()
        val albumKeys = album.tracks.map { it.uri.toString() }
        val allTrackKeys = allTracks.map { it.uri.toString() }
        val direct = stepGlobalIndexByKeys(albumKeys, allTrackKeys, resolvedCurrentKey, delta)
        if (direct >= 0) return direct
        val targetInAlbum = when {
            delta > 0 -> {
                val base = if (curIdx >= 0) curIdx else 0
                if (base + delta >= album.tracks.size) return -1
                base + delta
            }
            delta < 0 -> ((if (curIdx >= 0) curIdx else 0) + delta).coerceAtLeast(0)
            else -> if (curIdx >= 0) curIdx else 0
        }
        val targetTrack = album.tracks[targetInAlbum]
        return allTracks.indexOfFirst { it.matchesTrack(targetTrack) }
    }

    /** Pure key-based single-CD stepping helper (tested directly on JVM without Android Uri stubs). */
    fun stepGlobalIndexByKeys(
        albumKeys: List<String>,
        allTrackKeys: List<String>,
        currentKey: String?,
        delta: Int,
    ): Int {
        if (albumKeys.isEmpty()) return -1
        val curIdx = currentKey?.let { albumKeys.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val targetInAlbum = when {
            delta > 0 -> {
                val next = curIdx + delta
                if (next >= albumKeys.size) return -1
                next
            }
            delta < 0 -> (curIdx + delta).coerceAtLeast(0)
            else -> curIdx
        }
        return allTrackKeys.indexOf(albumKeys[targetInAlbum])
    }
}

/**
 * Deterministic mechanical state machine for the GoldenAge Digital portable CD player & hinged jewel case.
 * Strict separation of domains (`lidState`, `caseState`, `discOwner`, `opticalState`, `holdLocked`), single-owner
 * disc custody, orderly eject-while-playing spin-down interlock, and transition-keyed mechanical SFX emission.
 */
internal class HopCdMachine {
    var lidState: HopCdLidState = HopCdLidState.CLOSED_LATCHED
        private set
    /** Observable Compose state tick bumped on discrete mechanical changes so dual-screen bars recompose live. */
    var stateRevision by mutableIntStateOf(0)
        private set
    private fun bumpState() { stateRevision++ }
    var lidAngleDeg: Float = 0f
        private set
    var caseState: HopCdCaseState = HopCdCaseState.CLOSED
        private set
    var caseAngleDeg: Float = 0f
        private set
    var discOwner: HopCdDiscOwner = HopCdDiscOwner.SEATED_IN_PLAYER
        private set
    var opticalState: HopCdOpticalState = HopCdOpticalState.READY
        private set
    var holdLocked: Boolean = false
        private set

    /** Album key currently seated inside the CD player well (null when well is empty). */
    var seatedAlbumKey: String? = null
        private set

    /** Album key currently selected in the jewel case shelf/inspector. */
    var caseAlbumKey: String? = null
        private set

    /** Unwrapped visual disc rotation angle in degrees (modulo only at draw time). */
    var discAngleDeg: Float = 0f
        private set
    var visualRpm: Float = 0f
        private set
    var pickupRailNorm: Float = 0f
        private set
    var pressedButton: HopCdButton? = null
        private set
    /** Persistent CD Shelf scroll position so inspecting or loading a CD NEVER jumps back to the start. */
    var shelfScrollIndex: Int = 0
    var shelfScrollOffset: Int = 0

    var discFlipShowingDataSide: Boolean = false
        private set
    var discTransferProgress: Float = 0f
        private set

    /** Choreographed 2.25s tactile 3D polycarbonate CD loading ritual (`0f` = idle, `0f..1f` = lid open -> 3D disc drop & snap -> lid close). */
    var loadProgress: Float = 0f
        private set
    val isLoadingDisc: Boolean get() = loadActive
    /** Latched PAUSE state for the amber PAUSE LED (`INV-HOP-CD-008`): stays on until resumed or another key is pressed. */
    var pausedLatched: Boolean = false
        private set
    private var loadActive: Boolean = false
    private var loadSeatedSfxFired: Boolean = false
    private var pendingAutoPlay: Boolean = false
    private var autoPlayReady: Boolean = false
    val wantsPlayback: Boolean get() = pendingAutoPlay || autoPlayReady

    fun consumeAutoPlayReady(): Boolean {
        if (!autoPlayReady) return false
        autoPlayReady = false
        return true
    }

    private var pendingEjectAfterSpinDown: Boolean = false
    private var initBreathSec: Float = 0f
    private var tocTimerSec: Float = 0f
    private var seekChirpTimerSec: Float = 0f
    private var buttonPressTimerSec: Float = 0f
    private val sfxQueue = ArrayDeque<HopSound>()

    /** Drains transition-keyed mechanical SFX events (one click per committed milestone, zero chatter). */
    fun drainSfx(): List<HopSound> {
        if (sfxQueue.isEmpty()) return emptyList()
        val out = sfxQueue.toList()
        sfxQueue.clear()
        return out
    }

    /** Seeds initial album custody cleanly when entering CD mode with an already-loaded album. */
    fun bindSeatedAlbum(albumKey: String?) {
        seatedAlbumKey = albumKey
        if (albumKey != null) {
            discOwner = HopCdDiscOwner.SEATED_IN_PLAYER
            if (caseAlbumKey == null) caseAlbumKey = albumKey
            if (lidState == HopCdLidState.CLOSED_LATCHED && opticalState == HopCdOpticalState.IDLE) {
                opticalState = HopCdOpticalState.READY
            }
        }
        bumpState()
    }

    /**
     * Enforces `INV-HOP-CD-009` on deck entry: audio can NEVER play with the CD lid open or a stationary disc.
     * Latches an open lid closed when live audio transitions into CD mode (or returns `true` so caller stops audio if
     * HOLD-locked or empty), and clears stale pause/load latches when entering stopped.
     */
    fun reconcileDeckEntry(audioPlaying: Boolean, audioPaused: Boolean, hasRecord: Boolean): Boolean {
        clearPendingAutoPlay()
        if (audioPlaying) {
            if (holdLocked || !hasRecord) {
                pausedLatched = false
                bumpState()
                return true
            }
            loadActive = false
            loadProgress = 0f
            initBreathSec = 0f
            tocTimerSec = 0f
            pendingEjectAfterSpinDown = false
            pausedLatched = false
            lidState = HopCdLidState.CLOSED_LATCHED
            lidAngleDeg = 0f
            discOwner = HopCdDiscOwner.SEATED_IN_PLAYER
            opticalState = HopCdOpticalState.PLAY_VISUAL
            bumpState()
            return false
        }
        loadActive = false
        loadProgress = 0f
        initBreathSec = 0f
        tocTimerSec = 0f
        pendingEjectAfterSpinDown = false
        pausedLatched = audioPaused && hasRecord && lidState == HopCdLidState.CLOSED_LATCHED &&
            discOwner == HopCdDiscOwner.SEATED_IN_PLAYER
        opticalState = when {
            pausedLatched -> HopCdOpticalState.PAUSE_VISUAL
            lidState == HopCdLidState.CLOSED_LATCHED && discOwner == HopCdDiscOwner.SEATED_IN_PLAYER ->
                HopCdOpticalState.READY
            else -> HopCdOpticalState.IDLE
        }
        bumpState()
        return false
    }

    /** Retires in-flight load/autoplay state cleanly when leaving CD mode (`INV-HOP-CD-009`). */
    fun onDeckExit() {
        clearPendingAutoPlay()
        if (loadActive) {
            loadActive = false
            loadProgress = 0f
            if (lidState != HopCdLidState.CLOSED_LATCHED) {
                lidState = HopCdLidState.CLOSED_LATCHED
                lidAngleDeg = 0f
            }
        }
        initBreathSec = 0f
        tocTimerSec = 0f
        pendingEjectAfterSpinDown = false
        bumpState()
    }

    fun selectCaseAlbum(albumKey: String) {
        caseAlbumKey = albumKey
        if (discOwner == HopCdDiscOwner.HELD || discOwner == HopCdDiscOwner.RETURNING) {
            discOwner = HopCdDiscOwner.IN_CASE
            discTransferProgress = 0f
        }
    }

    fun toggleHold() {
        holdLocked = !holdLocked
        pressButtonVisual(HopCdButton.HOLD)
        sfxQueue.addLast(HopSound.SWITCH)
        bumpState()
    }

    fun toggleDiscInspectSide() {
        if (discOwner == HopCdDiscOwner.HELD || discOwner == HopCdDiscOwner.IN_CASE) {
            discFlipShowingDataSide = !discFlipShowingDataSide
        }
    }

    /** Opens or closes the left-hinged transparent CD jewel case (`HOP-CD-GEO-004`). */
    fun toggleJewelCase() {
        caseState = when (caseState) {
            HopCdCaseState.CLOSED, HopCdCaseState.CLOSING -> {
                sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
                HopCdCaseState.OPENING
            }
            HopCdCaseState.OPEN, HopCdCaseState.OPENING -> {
                // Never close case onto a disc being extracted mid-flight — converge it safely first.
                if (discOwner == HopCdDiscOwner.HELD || discOwner == HopCdDiscOwner.ALIGNING) {
                    discOwner = HopCdDiscOwner.RETURNING
                }
                sfxQueue.addLast(HopSound.CD_LID_CLOSE)
                HopCdCaseState.CLOSING
            }
        }
    }

    /** Lifts the disc off the jewel-case center rosette so it can be inspected or seated into the open player well. */
    fun liftDiscFromCase(): Boolean {
        if (caseState != HopCdCaseState.OPEN) {
            caseState = HopCdCaseState.OPENING
        }
        if (discOwner == HopCdDiscOwner.SEATED_IN_PLAYER && lidState == HopCdLidState.CLOSED_LATCHED) {
            // Do not silently steal a disc locked inside a closed player.
            return false
        }
        discOwner = HopCdDiscOwner.HELD
        discTransferProgress = 0.5f
        sfxQueue.addLast(HopSound.CD_DISC_SEAT)
        bumpState()
        return true
    }

    /**
     * Explicit EJECT / OPEN LID action (`HOP-CD-MECH-002`, `HOP-CD-AUD-004`, `INV-HOP-CD-007`).
     * - Opening the lid during initialization (`loadActive`, `initBreathSec`, `SPIN_UP`, `READ_TOC`) immediately
     *   cancels pending mechanical sounds and spin-up.
     * - Rapid repeated taps while already transitioning (`UNLATCHING`, `OPENING`, `CLOSING`) are ignored so
     *   overlapping mechanical sequences can never stack.
     * Returns `true` if caller MUST stop authoritative audio playback before the lid unlocks.
     */
    fun requestEjectOrToggleLid(audioCurrentlyPlaying: Boolean): Boolean {
        if (holdLocked) return false
        pressButtonVisual(HopCdButton.EJECT)
        val wasPaused = pausedLatched
        pausedLatched = false
        pendingAutoPlay = false
        autoPlayReady = false
        // Cancel any in-flight loading ritual or post-latch initialization spin-up cleanly!
        val wasInitializing = loadActive || initBreathSec > 0f || tocTimerSec > 0f ||
            opticalState == HopCdOpticalState.SPIN_UP || opticalState == HopCdOpticalState.READ_TOC
        if (wasInitializing) {
            val discNotYetSeated = loadActive && loadProgress < 0.74f
            loadActive = false
            loadProgress = 0f
            initBreathSec = 0f
            tocTimerSec = 0f
            sfxQueue.removeAll { it == HopSound.CD_SPIN_UP || it == HopSound.CD_DISC_SEAT }
            if (discNotYetSeated) {
                discOwner = HopCdDiscOwner.IN_CASE
                seatedAlbumKey = null
                discTransferProgress = 0f
            }
            if (lidState == HopCdLidState.CLOSED_LATCHED || lidState == HopCdLidState.CLOSING) {
                opticalState = HopCdOpticalState.IDLE
                visualRpm = 0f
                lidState = HopCdLidState.UNLATCHING
                sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
                bumpState()
                return true
            }
            opticalState = HopCdOpticalState.IDLE
            bumpState()
            return audioCurrentlyPlaying || wasPaused
        }
        // Ignore rapid duplicate presses while the lid hinge is already mid-travel (no overlapping SFX!).
        if (lidState == HopCdLidState.UNLATCHING || lidState == HopCdLidState.OPENING || lidState == HopCdLidState.CLOSING) {
            return false
        }
        if (lidState == HopCdLidState.OPEN) {
            // Reject closing lid onto a held / misaligned disc (`HOP-CD-MECH-003`).
            if (discOwner == HopCdDiscOwner.HELD || discOwner == HopCdDiscOwner.ALIGNING) {
                return false
            }
            lidState = HopCdLidState.CLOSING
            pendingEjectAfterSpinDown = false
            bumpState()
            return false
        }
        if (audioCurrentlyPlaying || visualRpm > 40f) {
            // Orderly eject interlock: stop audio first, spin down disc, THEN unlatch and open lid!
            pendingEjectAfterSpinDown = true
            opticalState = HopCdOpticalState.SPIN_DOWN
            bumpState()
            return true
        }
        pendingEjectAfterSpinDown = false
        lidState = HopCdLidState.UNLATCHING
        sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
        bumpState()
        return wasPaused
    }

    /**
     * Starts the full tactile 3D polycarbonate CD loading ritual (`INV-HOP-CD-007`):
     * lid unlatches & springs open -> solid 3D CD glides down & snaps onto 3-ball chrome spindle ->
     * brief breathing pause -> lid swings shut & latches -> 180ms breathing pause -> motor spin-up & optical TOC seek!
     * Rapid repeated triggers for the same disc are ignored so mechanical sequences never overlap.
     */
    fun startDiscLoadAnimation(albumKey: String, autoPlayAfterLoad: Boolean = false): Boolean {
        if (holdLocked) return false
        if (loadActive && seatedAlbumKey == albumKey) {
            if (autoPlayAfterLoad) pendingAutoPlay = true
            return false
        }
        val openFrac = (lidAngleDeg / HopCdOptics.LID_OPEN_DEG).coerceIn(0f, 1f)
        val alreadyOpen = lidState == HopCdLidState.OPEN && lidAngleDeg >= HopCdOptics.LID_OPEN_DEG - 2f
        seatedAlbumKey = albumKey
        caseAlbumKey = albumKey
        discOwner = HopCdDiscOwner.SEATED_IN_PLAYER
        discFlipShowingDataSide = false
        discTransferProgress = 1f
        loadActive = true
        loadProgress = if (alreadyOpen) 0.18f else (openFrac * 0.18f)
        loadSeatedSfxFired = false
        discAngleDeg = 0f
        pausedLatched = false
        pendingAutoPlay = autoPlayAfterLoad
        autoPlayReady = false
        initBreathSec = 0f
        tocTimerSec = 0f
        pendingEjectAfterSpinDown = false
        visualRpm = 0f
        opticalState = HopCdOpticalState.IDLE
        if (!alreadyOpen) {
            lidState = HopCdLidState.OPENING
            sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
        }
        return true
    }

    /**
     * Seats a chosen album's CD cleanly onto the center spindle (single owner!).
     * Automatically opens the lid if closed & idle, seats label-up, and closes lid ready for explicit playback.
     */
    fun seatDiscInPlayer(albumKey: String): Boolean {
        if (holdLocked) return false
        if (opticalState == HopCdOpticalState.PLAY_VISUAL && lidState == HopCdLidState.CLOSED_LATCHED) {
            return false
        }
        seatedAlbumKey = albumKey
        caseAlbumKey = albumKey
        discOwner = HopCdDiscOwner.SEATED_IN_PLAYER
        discFlipShowingDataSide = false
        discTransferProgress = 1f
        sfxQueue.addLast(HopSound.CD_DISC_SEAT)
        if (lidState == HopCdLidState.OPEN || lidState == HopCdLidState.OPENING) {
            lidState = HopCdLidState.CLOSING
        } else if (lidState == HopCdLidState.CLOSED_LATCHED) {
            opticalState = HopCdOpticalState.SPIN_UP
            tocTimerSec = 0.55f
            sfxQueue.addLast(HopSound.CD_SPIN_UP)
        }
        return true
    }

    /** Removes a stopped disc from an open player back into its jewel case (`HOP-CD-MECH-003`). */
    fun removeDiscToCase(): Boolean {
        if (lidState != HopCdLidState.OPEN || visualRpm > 5f) return false
        if (discOwner != HopCdDiscOwner.SEATED_IN_PLAYER) return false
        seatedAlbumKey = null
        discOwner = HopCdDiscOwner.IN_CASE
        discTransferProgress = 0f
        opticalState = HopCdOpticalState.IDLE
        sfxQueue.addLast(HopSound.CD_DISC_SEAT)
        bumpState()
        return true
    }

    /** One-tap unload from any state: stops playback, opens lid cleanly, and returns disc to its jewel case. */
    fun unloadDiscToCase(): Boolean {
        if (holdLocked || discOwner != HopCdDiscOwner.SEATED_IN_PLAYER) return false
        loadActive = false
        pausedLatched = false
        pendingAutoPlay = false
        autoPlayReady = false
        pendingEjectAfterSpinDown = false
        visualRpm = 0f
        opticalState = HopCdOpticalState.IDLE
        seatedAlbumKey = null
        discOwner = HopCdDiscOwner.IN_CASE
        discTransferProgress = 0f
        if (lidState != HopCdLidState.OPEN) {
            lidState = HopCdLidState.OPENING
            sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
        }
        sfxQueue.addLast(HopSound.CD_DISC_SEAT)
        bumpState()
        return true
    }

    /** Clears any pending deferred auto-play (e.g. on interruption, focus loss, or system Stop — `INV-GB-04`, `INV-GB-05`). */
    fun clearPendingAutoPlay() {
        pendingAutoPlay = false
        autoPlayReady = false
    }

    /**
     * Target-state system Pause (`INV-GB-04`): idempotent, NEVER resumes playback when already paused,
     * and cancels any pending autoplay even while loading or Hold-locked.
     */
    fun pauseFromSystem(): Boolean {
        clearPendingAutoPlay()
        if (pausedLatched) return false
        if (lidState != HopCdLidState.CLOSED_LATCHED || discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || loadActive) {
            return false
        }
        val activelyPlaying = opticalState == HopCdOpticalState.PLAY_VISUAL ||
            opticalState == HopCdOpticalState.SEEK_VISUAL ||
            opticalState == HopCdOpticalState.SPIN_UP ||
            opticalState == HopCdOpticalState.READ_TOC ||
            visualRpm > 5f
        if (!activelyPlaying) return false
        pausedLatched = true
        sfxQueue.addLast(HopSound.SWITCH)
        return true
    }

    /**
     * Target-state system Stop (`INV-GB-04`): idempotent, retires pending autoplay and loading rituals
     * in every state (including Hold-locked or mid-load).
     */
    fun stopFromSystem(): Boolean {
        clearPendingAutoPlay()
        pausedLatched = false
        if (loadActive) {
            loadActive = false
            loadProgress = 0f
            if (lidState != HopCdLidState.CLOSED_LATCHED) lidState = HopCdLidState.CLOSING
        }
        tocTimerSec = 0f
        initBreathSec = 0f
        sfxQueue.removeAll { it == HopSound.CD_SPIN_UP }
        opticalState = HopCdOpticalState.SPIN_DOWN
        sfxQueue.addLast(HopSound.SWITCH)
        return true
    }

    /** Validates whether a physical transport button can be forwarded to the authoritative audio engine. */
    fun onTransportButton(button: HopCdButton): Boolean {
        if (button == HopCdButton.STOP) {
            // Stop always retires pending autoplay even if Hold-locked or mid-load (`INV-GB-04`).
            clearPendingAutoPlay()
        }
        if (holdLocked) return false
        if (button == HopCdButton.EJECT) return false
        pressButtonVisual(button)
        // Cannot start playback or seek tracks while lid is open, disc is missing, or loading ritual is running.
        if (button == HopCdButton.PLAY && (lidState != HopCdLidState.CLOSED_LATCHED || discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || loadActive)) {
            if (!loadActive && lidState == HopCdLidState.OPEN && discOwner == HopCdDiscOwner.SEATED_IN_PLAYER) {
                lidState = HopCdLidState.CLOSING
                bumpState()
            }
            return false
        }
        if ((button == HopCdButton.PREV || button == HopCdButton.NEXT) &&
            (lidState != HopCdLidState.CLOSED_LATCHED || discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || loadActive)
        ) {
            return false
        }
        if (button == HopCdButton.PAUSE) {
            if (lidState != HopCdLidState.CLOSED_LATCHED || discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || loadActive) return false
            // Never latch amber PAUSE LED while stopped at 00:00 — only toggle when playing/spinning or already paused.
            val activelyPlaying = opticalState == HopCdOpticalState.PLAY_VISUAL ||
                opticalState == HopCdOpticalState.SEEK_VISUAL ||
                opticalState == HopCdOpticalState.SPIN_UP ||
                opticalState == HopCdOpticalState.READ_TOC ||
                visualRpm > 5f
            if (!pausedLatched && !activelyPlaying) return false
            pendingAutoPlay = false
            autoPlayReady = false
            pausedLatched = !pausedLatched
            sfxQueue.addLast(HopSound.SWITCH)
            bumpState()
            return true
        }
        // Any other physical transport button clears latched PAUSE immediately (`INV-HOP-CD-008`).
        pausedLatched = false
        if (button == HopCdButton.STOP) {
            if (loadActive) {
                loadActive = false
                loadProgress = 0f
                if (lidState != HopCdLidState.CLOSED_LATCHED) lidState = HopCdLidState.CLOSING
            }
            pendingAutoPlay = false
            autoPlayReady = false
            tocTimerSec = 0f
            initBreathSec = 0f
            sfxQueue.removeAll { it == HopSound.CD_SPIN_UP }
        }
        when (button) {
            HopCdButton.PLAY -> {
                val alreadySpinningOrInit = initBreathSec > 0f || tocTimerSec > 0f ||
                    opticalState == HopCdOpticalState.SPIN_UP ||
                    opticalState == HopCdOpticalState.READ_TOC ||
                    opticalState == HopCdOpticalState.PLAY_VISUAL
                if (!alreadySpinningOrInit && (opticalState == HopCdOpticalState.READY || opticalState == HopCdOpticalState.IDLE)) {
                    opticalState = HopCdOpticalState.SPIN_UP
                    tocTimerSec = 0.58f
                    sfxQueue.addLast(HopSound.CD_SPIN_UP)
                } else {
                    sfxQueue.addLast(HopSound.SWITCH)
                }
            }
            HopCdButton.PREV, HopCdButton.NEXT -> {
                seekChirpTimerSec = 0.28f
                opticalState = HopCdOpticalState.SEEK_VISUAL
            }
            else -> sfxQueue.addLast(HopSound.SWITCH)
        }
        bumpState()
        return true
    }

    fun pressButtonVisual(button: HopCdButton) {
        pressedButton = button
        buttonPressTimerSec = 0.14f
    }

    /**
     * Deterministic fixed-substep mechanical animation update driven by monotonic delta time and
     * authoritative audio state (engine playing/paused/progress). Returns `true` while visibly animating.
     */
    fun step(
        dtSeconds: Float,
        enginePlaying: Boolean,
        enginePaused: Boolean,
        trackProgress: Float,
    ): Boolean {
        if (!dtSeconds.isFinite()) return false
        val safeProgress = if (trackProgress.isFinite()) trackProgress.coerceIn(0f, 1f) else 0f
        val dt = dtSeconds.coerceIn(0f, MAX_FRAME_DT)
        if (dt <= 0f) return false
        var rem = dt
        var active = false
        while (rem > 1e-5f) {
            val h = rem.coerceAtMost(SUBSTEP_DT)
            rem -= h
            if (stepOnce(h, enginePlaying, enginePaused, safeProgress)) active = true
        }
        return active
    }

    private fun stepLoadRitual(h: Float) {
        loadProgress = (loadProgress + h / LOAD_DURATION_SEC).coerceAtMost(1f)
        visualRpm = 0f
        when {
            loadProgress < 0.18f -> {
                val u = (loadProgress / 0.18f).coerceIn(0f, 1f)
                lidAngleDeg = u * HopCdOptics.LID_OPEN_DEG
                lidState = HopCdLidState.OPENING
            }
            loadProgress < 0.74f -> {
                lidAngleDeg = HopCdOptics.LID_OPEN_DEG
                lidState = HopCdLidState.OPEN
                if (loadProgress >= 0.68f && !loadSeatedSfxFired) {
                    loadSeatedSfxFired = true
                    sfxQueue.addLast(HopSound.CD_DISC_SEAT)
                }
            }
            loadProgress < 0.81f -> {
                // Brief natural breathing moment with the snapped CD resting visibly inside the open tray well!
                lidAngleDeg = HopCdOptics.LID_OPEN_DEG
                lidState = HopCdLidState.OPEN
            }
            else -> {
                val u = ((loadProgress - 0.81f) / 0.19f).coerceIn(0f, 1f)
                lidAngleDeg = (1f - u) * HopCdOptics.LID_OPEN_DEG
                lidState = HopCdLidState.CLOSING
            }
        }
        if (loadProgress >= 1f) {
            loadActive = false
            loadProgress = 0f
            lidAngleDeg = 0f
            lidState = HopCdLidState.CLOSED_LATCHED
            initBreathSec = LATCH_BREATH_SEC
            sfxQueue.addLast(HopSound.CD_LID_CLOSE)
        }
    }

    private fun stepOnce(h: Float, enginePlaying: Boolean, enginePaused: Boolean, trackProgress: Float): Boolean {
        var active = false
        if (loadActive) {
            stepLoadRitual(h)
            return true
        }

        // 1. Button press visual release timer
        if (buttonPressTimerSec > 0f) {
            buttonPressTimerSec = (buttonPressTimerSec - h).coerceAtLeast(0f)
            if (buttonPressTimerSec == 0f) pressedButton = null
            active = true
        }

        // 2. Hinged lid motion around fixed rear axis (`HOP-CD-GEO-002`)
        when (lidState) {
            HopCdLidState.UNLATCHING -> {
                lidAngleDeg = (lidAngleDeg + 110f * h).coerceAtMost(14f)
                if (lidAngleDeg >= 14f) lidState = HopCdLidState.OPENING
                active = true
            }
            HopCdLidState.OPENING -> {
                // Spring-assisted pop-up with smooth damped arrival at 95 deg.
                val speed = (260f * (1f - (lidAngleDeg / HopCdOptics.LID_OPEN_DEG) * 0.65f)).coerceAtLeast(55f)
                lidAngleDeg = (lidAngleDeg + speed * h).coerceAtMost(HopCdOptics.LID_OPEN_DEG)
                if (lidAngleDeg >= HopCdOptics.LID_OPEN_DEG - 0.1f) {
                    lidAngleDeg = HopCdOptics.LID_OPEN_DEG
                    lidState = HopCdLidState.OPEN
                    bumpState()
                }
                active = true
            }
            HopCdLidState.CLOSING -> {
                lidAngleDeg = (lidAngleDeg - 290f * h).coerceAtLeast(0f)
                if (lidAngleDeg <= 0.1f) {
                    lidAngleDeg = 0f
                    lidState = HopCdLidState.CLOSED_LATCHED
                    sfxQueue.addLast(HopSound.CD_LID_CLOSE)
                    if (discOwner == HopCdDiscOwner.SEATED_IN_PLAYER) {
                        // Enter cancelable breathing pause before spin-up so the lid latch breathes cleanly (`INV-HOP-CD-007`)!
                        initBreathSec = LATCH_BREATH_SEC
                    }
                    bumpState()
                }
                active = true
            }
            HopCdLidState.CLOSED_LATCHED, HopCdLidState.OPEN -> Unit
        }

        // 3. Hinged transparent jewel case motion around left spine (`HOP-CD-GEO-004`)
        when (caseState) {
            HopCdCaseState.OPENING -> {
                caseAngleDeg = (caseAngleDeg + 340f * h).coerceAtMost(HopCdOptics.CASE_OPEN_DEG)
                if (caseAngleDeg >= HopCdOptics.CASE_OPEN_DEG - 0.1f) {
                    caseAngleDeg = HopCdOptics.CASE_OPEN_DEG
                    caseState = HopCdCaseState.OPEN
                }
                active = true
            }
            HopCdCaseState.CLOSING -> {
                caseAngleDeg = (caseAngleDeg - 360f * h).coerceAtLeast(0f)
                if (caseAngleDeg <= 0.1f) {
                    caseAngleDeg = 0f
                    caseState = HopCdCaseState.CLOSED
                }
                active = true
            }
            HopCdCaseState.CLOSED, HopCdCaseState.OPEN -> Unit
        }

        // 4. Disc return convergence if canceled mid-flight
        if (discOwner == HopCdDiscOwner.RETURNING) {
            discTransferProgress = (discTransferProgress - 2.6f * h).coerceAtLeast(0f)
            if (discTransferProgress <= 0f) discOwner = HopCdDiscOwner.IN_CASE
            active = true
        }

        // 5. Optical presentation & CLV spindle/pickup motion (strictly obeying engine authority + lid interlock)
        val discReadyClosed = discOwner == HopCdDiscOwner.SEATED_IN_PLAYER && lidState == HopCdLidState.CLOSED_LATCHED
        if (seekChirpTimerSec > 0f) {
            seekChirpTimerSec = (seekChirpTimerSec - h).coerceAtLeast(0f)
            active = true
        }

        val targetRpm: Float = when {
            pendingEjectAfterSpinDown -> 0f
            !discReadyClosed -> {
                initBreathSec = 0f
                0f
            }
            initBreathSec > 0f -> {
                initBreathSec = (initBreathSec - h).coerceAtLeast(0f)
                active = true
                if (initBreathSec == 0f) {
                    // State transition: post-latch silence complete -> begin brushless spindle spin-up & optical TOC seek!
                    opticalState = HopCdOpticalState.SPIN_UP
                    tocTimerSec = 0.62f
                    sfxQueue.addLast(HopSound.CD_SPIN_UP)
                }
                0f
            }
            tocTimerSec > 0f -> {
                tocTimerSec = (tocTimerSec - h).coerceAtLeast(0f)
                opticalState = if (tocTimerSec > 0.25f) HopCdOpticalState.SPIN_UP else HopCdOpticalState.READ_TOC
                if (tocTimerSec == 0f && pendingAutoPlay) {
                    pendingAutoPlay = false
                    autoPlayReady = true
                }
                active = true
                380f
            }
            enginePlaying -> {
                pausedLatched = false
                opticalState = if (seekChirpTimerSec > 0f) HopCdOpticalState.SEEK_VISUAL else HopCdOpticalState.PLAY_VISUAL
                HopCdOptics.clvVisualRpm(trackProgress)
            }
            enginePaused || pausedLatched -> {
                opticalState = HopCdOpticalState.PAUSE_VISUAL
                0f
            }
            else -> {
                opticalState = HopCdOpticalState.READY
                0f
            }
        }

        val accel = if (targetRpm > visualRpm) 620f else 740f
        val diff = targetRpm - visualRpm
        if (abs(diff) > 0.5f) {
            val delta = (accel * h).coerceAtMost(abs(diff))
            visualRpm += if (diff > 0f) delta else -delta
            active = true
        } else {
            visualRpm = targetRpm
        }

        if (visualRpm > 0.5f) {
            // Advance unwrapped rotation angle smoothly (visual presentation speed scaled gently for 60Hz legibility).
            discAngleDeg += (visualRpm * 360f / 60f) * h
            active = true
        }

        // Complete pending eject ONLY once disc has safely spun down to rest (`HOP-CD-MECH-002`).
        if (pendingEjectAfterSpinDown && visualRpm <= 4f) {
            visualRpm = 0f
            pendingEjectAfterSpinDown = false
            opticalState = HopCdOpticalState.IDLE
            lidState = HopCdLidState.UNLATCHING
            sfxQueue.addLast(HopSound.CD_LID_UNLATCH)
            bumpState()
            active = true
        }

        // Inside-out optical pickup rail tracks `sqrt(r_start^2 + f*(r_end^2 - r_start^2))` (`HOP-CD-MECH-005`).
        val targetRail = if (discOwner == HopCdDiscOwner.SEATED_IN_PLAYER) {
            HopCdOptics.pickupRailNormalized(trackProgress)
        } else {
            0f
        }
        val railDiff = targetRail - pickupRailNorm
        if (abs(railDiff) > 0.002f) {
            val step = (2.4f * h).coerceAtMost(abs(railDiff))
            pickupRailNorm += if (railDiff > 0f) step else -step
            active = true
        } else {
            pickupRailNorm = targetRail
        }

        return active
    }

    companion object {
        private const val SUBSTEP_DT = 1f / 120f
        private const val MAX_FRAME_DT = 0.05f
        private const val LOAD_DURATION_SEC = 2.45f
        private const val LATCH_BREATH_SEC = 0.18f
    }
}
