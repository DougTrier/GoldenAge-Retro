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
import kotlin.math.floor
import kotlin.math.sqrt

internal enum class HopTapeDoorState {
    CLOSED_LATCHED,
    OPENING,
    OPEN,
    CLOSING,
}

internal enum class HopTapeOwner {
    IN_CASE,
    HELD,
    SEATED,
    RETURNING,
}

internal enum class HopTapeTransport {
    STOPPED,
    PLAYING,
    PAUSED,
    FAST_FORWARD,
    REWIND,
    END_OF_SIDE,
}

internal enum class HopTapeSide {
    SIDE_A,
    SIDE_B,
}

internal enum class HopTapeShellStyle(val spriteName: String, val label: String) {
    REEL_GOLD("tape-player/cassette-clear.webp", "Reel Gold"),
    CLEAR("tape-player/cassette-clear.webp", "Clear Shell"),
    CREAM("tape-player/cassette-cream.webp", "Cream Shell"),
    CHARCOAL("tape-player/cassette-charcoal.webp", "Charcoal Shell"),
}

internal enum class HopTapeButton {
    PLAY,
    PAUSE,
    STOP,
    REWIND,
    FAST_FORWARD,
    EJECT,
}

/** Screen-space reel radii (mm) and instantaneous angular speeds (rad/s) obeying exact tape area conservation. */
internal data class HopTapeSpoolGeometry(
    val canonicalLeftMm: Float,
    val canonicalRightMm: Float,
    val screenLeftMm: Float,
    val screenRightMm: Float,
    val screenLeftOmegaRadPerSec: Float,
    val screenRightOmegaRadPerSec: Float,
)

/**
 * Pure compact-cassette physical conservation model (`HOP-TAPE-MECH-001..005`).
 * Zero Android dependencies so every invariant is deterministically unit-tested.
 */
internal object HopTapePhysics {
    /** Standard compact cassette central hub radius (mm) — strictly constant during playback! */
    const val HUB_RADIUS_MM = 10.5f

    /** Maximum wound magnetic tape pack outer radius (mm). */
    const val MAX_PACK_RADIUS_MM = 25.5f

    /** Total conserved magnetic tape cross-sectional area (`r_max^2 - r_0^2`, mm^2). */
    const val TOTAL_TAPE_AREA_MM2 = MAX_PACK_RADIUS_MM * MAX_PACK_RADIUS_MM - HUB_RADIUS_MM * HUB_RADIUS_MM

    /** Standard Philips compact cassette linear tape velocity: 4.76 cm/s (1 7/8 in/s) = 47.6 mm/s. */
    const val PLAY_LINEAR_SPEED_MM_S = 47.6f

    /** Compressed fast-wind linear velocity (~20x play speed for responsive UI seeking). */
    const val WIND_LINEAR_SPEED_MM_S = 950f

    const val DOOR_OPEN_DEG = 82f

    /**
     * Exact tape area conservation (`HOP-TAPE-MECH-001`, `HOP-TAPE-MECH-002`):
     * `rL = sqrt(r0^2 + (1 - x) * A)`, `rR = sqrt(r0^2 + x * A)` so `(rL^2 - r0^2) + (rR^2 - r0^2) == A` everywhere!
     * Side flip swaps visual left/right roles without changing canonical `x` or total tape area (`HOP-TAPE-MECH-004`).
     */
    fun computeSpools(
        canonicalX: Float,
        side: HopTapeSide,
        linearSpeedMmPerSec: Float,
    ): HopTapeSpoolGeometry {
        val x = canonicalX.coerceIn(0f, 1f)
        val r0Sq = HUB_RADIUS_MM * HUB_RADIUS_MM
        val rCanonL = sqrt((r0Sq + (1f - x) * TOTAL_TAPE_AREA_MM2).coerceAtLeast(r0Sq))
        val rCanonR = sqrt((r0Sq + x * TOTAL_TAPE_AREA_MM2).coerceAtLeast(r0Sq))
        val screenL = if (side == HopTapeSide.SIDE_A) rCanonL else rCanonR
        val screenR = if (side == HopTapeSide.SIDE_A) rCanonR else rCanonL
        // Angular velocity magnitude omega = |v| / r: smaller pack spins faster, larger pack spins slower!
        val omegaL = abs(linearSpeedMmPerSec) / screenL.coerceAtLeast(HUB_RADIUS_MM)
        val omegaR = abs(linearSpeedMmPerSec) / screenR.coerceAtLeast(HUB_RADIUS_MM)
        val sign = when {
            linearSpeedMmPerSec > 0f -> 1f
            linearSpeedMmPerSec < 0f -> -1f
            else -> 0f
        }
        return HopTapeSpoolGeometry(
            canonicalLeftMm = rCanonL,
            canonicalRightMm = rCanonR,
            screenLeftMm = screenL,
            screenRightMm = screenR,
            screenLeftOmegaRadPerSec = omegaL * sign,
            screenRightOmegaRadPerSec = omegaR * sign,
        )
    }

    /** Maps side-relative progress `s in [0, 1]` to canonical physical tape coordinate `x in [0, 1]`. */
    fun sideProgressToCanonicalX(sideProgress: Float, side: HopTapeSide): Float {
        val s = sideProgress.coerceIn(0f, 1f)
        return if (side == HopTapeSide.SIDE_A) s else 1f - s
    }

    /** Inverse mapping from canonical `x in [0, 1]` to side-relative progress `s in [0, 1]` (`HOP-TAPE-MECH-005`). */
    fun canonicalXToSideProgress(canonicalX: Float, side: HopTapeSide): Float {
        val x = canonicalX.coerceIn(0f, 1f)
        return if (side == HopTapeSide.SIDE_A) x else 1f - x
    }

    /** Deterministic prefix-sum lookup mapping side time (sec) to `(trackIdxInSide, positionInTrackSec)`. */
    fun resolveSideSeek(sideDurationsSec: List<Double>, targetSideSec: Double): Pair<Int, Double> {
        if (sideDurationsSec.isEmpty()) return 0 to 0.0
        var acc = 0.0
        val clamped = targetSideSec.coerceAtLeast(0.0)
        for (i in sideDurationsSec.indices) {
            val dur = sideDurationsSec[i].coerceAtLeast(1.0)
            if (clamped < acc + dur || i == sideDurationsSec.lastIndex) {
                return i to (clamped - acc).coerceIn(0.0, dur)
            }
            acc += dur
        }
        return sideDurationsSec.lastIndex to 0.0
    }

    /** Maps `(trackIdxInSide, posInTrackSec)` to side-relative progress `[0, 1]` using prefix sums. */
    fun trackTimeToSideProgress(sideDurationsSec: List<Double>, trackIdxInSide: Int, posSec: Double): Float {
        if (sideDurationsSec.isEmpty()) return 0f
        val safeIdx = trackIdxInSide.coerceIn(0, sideDurationsSec.lastIndex)
        val total = sideDurationsSec.sumOf { it.coerceAtLeast(1.0) }.coerceAtLeast(1.0)
        var before = 0.0
        for (i in 0 until safeIdx) before += sideDurationsSec[i].coerceAtLeast(1.0)
        val curDur = sideDurationsSec[safeIdx].coerceAtLeast(1.0)
        return ((before + posSec.coerceIn(0.0, curDur)) / total).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * Deterministic mechanical state machine for GoldenAge Tape portable cassette player (`HOP-TAPE-MECH-001..009`).
 * Shares the single authoritative audio engine — never runs a second player or reverses music during rewind!
 */
internal class HopTapeMachine {
    var doorState: HopTapeDoorState = HopTapeDoorState.CLOSED_LATCHED
        private set
    /** Observable Compose tick bumped on discrete mechanical/style changes so both screens stay in sync. */
    var stateRevision by mutableIntStateOf(0)
        private set
    private fun bumpState() { stateRevision++ }

    /** True once REW/FF moves the tape until Play commits or a new track loads (`INV-HOP-TAPE-011`). */
    var hasPendingWindSeek: Boolean = false
        private set

    fun clearPendingWindSeek() { hasPendingWindSeek = false }
    var doorAngleDeg: Float = 0f
        private set
    var tapeOwner: HopTapeOwner = HopTapeOwner.SEATED
        private set
    var transport: HopTapeTransport = HopTapeTransport.STOPPED
        private set
    var activeSide: HopTapeSide = HopTapeSide.SIDE_A
        private set
    var shellStyle: HopTapeShellStyle = HopTapeShellStyle.REEL_GOLD

    /** Canonical physical tape coordinate `x in [0, 1]` preserved faithfully across Side A/B flips! */
    var canonicalX: Float = 0.06f
        private set

    /** Unwrapped screen-left & screen-right hub angles (degrees, modulo only at draw time). */
    var leftHubAngleDeg: Float = 0f
        private set
    var rightHubAngleDeg: Float = 0f
        private set

    /** Head & pinch-roller engagement [0..1] (engages on PLAY, retracts on STOP/FF/RW/EJECT). */
    var headEngagement: Float = 0f
        private set

    /** Belt-driven 3-digit mechanical tape counter driven by cumulative take-up spindle revolutions (`000..999`). */
    private var counterRevolutions: Double = 0.0
    private var counterZeroOffset: Double = 0.0

    /** Persistent Tape Shelf scroll position so inspecting or loading a cassette NEVER jumps back to the start. */
    var shelfScrollIndex: Int = 0
    var shelfScrollOffset: Int = 0

    var seatedAlbumKey: String? = null
        private set
    var pressedButton: HopTapeButton? = null
        private set

    /** Choreographed 2.0s physical 3D Side A <-> Side B flip progress (`0f` = idle, `0f..1f` = flipping). */
    var flipProgress: Float = 0f
        private set
    val isFlipping: Boolean get() = flipActive
    private var flipActive: Boolean = false
    private var flipSwappedMidpoint: Boolean = false
    private var flipWasPlaying: Boolean = false

    /** Choreographed 2.1s physical 3D cassette insertion ritual (`0f` = idle, `0f..1f` = door open -> 3D load -> latch). */
    var loadProgress: Float = 0f
        private set
    val isLoadingCassette: Boolean get() = loadActive
    private var loadActive: Boolean = false
    private var loadSeatedSoundFired: Boolean = false
    private var pendingAutoPlay: Boolean = false
    private var autoPlayReady: Boolean = false
    val wantsPlayback: Boolean get() = pendingAutoPlay || autoPlayReady

    fun consumeAutoPlayReady(): Boolean {
        if (!autoPlayReady) return false
        autoPlayReady = false
        return true
    }

    private var buttonTimerSec: Float = 0f
    private var pendingDoorOpenAfterStop: Boolean = false
    private val sfxQueue = ArrayDeque<HopSound>()

    val counterDigits: String
        get() {
            val raw = floor((counterRevolutions - counterZeroOffset) * 2.5).toInt()
            val wrapped = ((raw % 1000) + 1000) % 1000
            return "%03d".format(wrapped)
        }

    fun drainSfx(): List<HopSound> {
        if (sfxQueue.isEmpty()) return emptyList()
        val out = sfxQueue.toList()
        sfxQueue.clear()
        return out
    }

    fun resetCounter() {
        counterZeroOffset = counterRevolutions
        sfxQueue.addLast(HopSound.SWITCH)
    }

    fun cycleShellStyle() {
        val all = HopTapeShellStyle.entries
        shellStyle = all[(shellStyle.ordinal + 1) % all.size]
        bumpState()
    }

    fun bindSeatedAlbum(albumKey: String?, sideB: Boolean) {
        seatedAlbumKey = albumKey
        if (albumKey != null) {
            tapeOwner = HopTapeOwner.SEATED
            if (!flipActive && !loadActive) {
                activeSide = if (sideB) HopTapeSide.SIDE_B else HopTapeSide.SIDE_A
            }
        }
        bumpState()
    }

    /**
     * Enforces `INV-HOP-TAPE-011` on deck entry: audio can NEVER play while the cassette door is open or while reels
     * fast-wind at 20x. Latches an open door closed and aligns transport when live audio enters Tape mode.
     */
    fun reconcileDeckEntry(audioPlaying: Boolean, audioPaused: Boolean, hasRecord: Boolean): Boolean {
        clearPendingAutoPlay()
        hasPendingWindSeek = false
        if (audioPlaying) {
            if (!hasRecord) {
                transport = HopTapeTransport.STOPPED
                bumpState()
                return true
            }
            loadActive = false
            loadProgress = 0f
            flipActive = false
            flipProgress = 0f
            flipCompletedPending = false
            pendingDoorOpenAfterStop = false
            doorState = HopTapeDoorState.CLOSED_LATCHED
            doorAngleDeg = 0f
            tapeOwner = HopTapeOwner.SEATED
            transport = HopTapeTransport.PLAYING
            headEngagement = 1f
            bumpState()
            return false
        }
        loadActive = false
        loadProgress = 0f
        flipActive = false
        flipProgress = 0f
        flipCompletedPending = false
        pendingDoorOpenAfterStop = false
        transport = if (audioPaused && hasRecord && doorState == HopTapeDoorState.CLOSED_LATCHED &&
            tapeOwner == HopTapeOwner.SEATED
        ) {
            HopTapeTransport.PAUSED
        } else {
            HopTapeTransport.STOPPED
        }
        bumpState()
        return false
    }

    /** Retires in-flight load/flip/wind/autoplay state cleanly when leaving Tape mode (`INV-HOP-TAPE-011`). */
    fun onDeckExit() {
        clearPendingAutoPlay()
        hasPendingWindSeek = false
        if (loadActive || flipActive) {
            loadActive = false
            loadProgress = 0f
            flipActive = false
            flipProgress = 0f
            flipCompletedPending = false
            if (doorState != HopTapeDoorState.CLOSED_LATCHED) {
                doorState = HopTapeDoorState.CLOSED_LATCHED
                doorAngleDeg = 0f
            }
        }
        if (transport == HopTapeTransport.FAST_FORWARD || transport == HopTapeTransport.REWIND) {
            transport = HopTapeTransport.STOPPED
        }
        pendingDoorOpenAfterStop = false
        bumpState()
    }

    /** Halts any active REW/FF winding when an external track selection cues playback (`INV-HOP-TAPE-011`). */
    fun cancelWindingForTrackCue() {
        hasPendingWindSeek = false
        if (transport == HopTapeTransport.FAST_FORWARD || transport == HopTapeTransport.REWIND) {
            transport = HopTapeTransport.STOPPED
            bumpState()
        }
    }

    /**
     * Flips the cassette physically 180° between Side A and Side B (`HOP-TAPE-MECH-004`).
     * Preserves canonical `x` and wound magnetic tape area strictly — NEVER resets both reels!
     */
    fun flipCassetteSide(): HopTapeSide {
        activeSide = if (activeSide == HopTapeSide.SIDE_A) HopTapeSide.SIDE_B else HopTapeSide.SIDE_A
        // Swap unwrapped visual hub angles along with the physical flip so spokes match swapped hubs
        val tmp = leftHubAngleDeg
        leftHubAngleDeg = rightHubAngleDeg
        rightHubAngleDeg = tmp
        sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        bumpState()
        return activeSide
    }

    /**
     * Starts the full 1.8-second choreographed 3D physical cassette flip (door open -> lift & 180° flip -> seat -> door close).
     * Returns `true` if caller MUST stop active audio while the cassette is flipped.
     */
    fun startCassetteFlipAnimation(audioCurrentlyPlaying: Boolean): Boolean {
        if (flipActive || loadActive || tapeOwner != HopTapeOwner.SEATED) return false
        val openFrac = (doorAngleDeg / HopTapePhysics.DOOR_OPEN_DEG).coerceIn(0f, 1f)
        val alreadyOpen = doorState == HopTapeDoorState.OPEN && doorAngleDeg >= HopTapePhysics.DOOR_OPEN_DEG - 4f
        pendingDoorOpenAfterStop = false
        pendingAutoPlay = false
        autoPlayReady = false
        flipCompletedPending = false
        flipActive = true
        // If door is already open or partway open, resume smoothly from current angle with zero snap!
        flipProgress = if (alreadyOpen) 0.18f else (openFrac * 0.18f)
        flipSwappedMidpoint = false
        flipWasPlaying = audioCurrentlyPlaying
        transport = HopTapeTransport.STOPPED
        if (audioCurrentlyPlaying) sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
        if (!alreadyOpen) sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        bumpState()
        return audioCurrentlyPlaying
    }

    /** Returns `true` once on the frame a choreographed flip completes so the caller can cue the newly flipped side. */
    fun consumeFlipCompleted(): Boolean {
        if (!flipCompletedPending) return false
        flipCompletedPending = false
        return true
    }
    private var flipCompletedPending: Boolean = false

    /**
     * Starts the full 2.1s tactile 3D cassette loading ritual (door unlatches & swings open -> solid 3D cassette
     * descends into the recessed well and clicks onto both chrome spindles -> optical-glass door swings shut & latches).
     */
    fun startCassetteLoadAnimation(
        albumKey: String,
        side: HopTapeSide = HopTapeSide.SIDE_A,
        autoPlayAfterLoad: Boolean = false,
    ) {
        val openFrac = (doorAngleDeg / HopTapePhysics.DOOR_OPEN_DEG).coerceIn(0f, 1f)
        val alreadyOpen = doorState == HopTapeDoorState.OPEN && doorAngleDeg >= HopTapePhysics.DOOR_OPEN_DEG - 4f
        flipActive = false
        flipProgress = 0f
        flipCompletedPending = false
        pendingDoorOpenAfterStop = false
        loadActive = true
        loadProgress = if (alreadyOpen) 0.20f else (openFrac * 0.20f)
        loadSeatedSoundFired = false
        pendingAutoPlay = autoPlayAfterLoad
        autoPlayReady = false
        transport = HopTapeTransport.STOPPED
        seatedAlbumKey = albumKey
        activeSide = side
        tapeOwner = HopTapeOwner.SEATED
        canonicalX = HopTapePhysics.sideProgressToCanonicalX(0f, side)
        hasPendingWindSeek = false
        if (!alreadyOpen) sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        bumpState()
    }

    /** Seats a cassette into the well and closes the smoked acrylic door (`HOP-TAPE-MECH-009`). */
    fun seatCassette(albumKey: String, side: HopTapeSide = HopTapeSide.SIDE_A): Boolean {
        if (transport == HopTapeTransport.PLAYING || transport == HopTapeTransport.FAST_FORWARD || transport == HopTapeTransport.REWIND) {
            return false
        }
        seatedAlbumKey = albumKey
        activeSide = side
        tapeOwner = HopTapeOwner.SEATED
        canonicalX = HopTapePhysics.sideProgressToCanonicalX(0f, side)
        sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        if (doorState == HopTapeDoorState.OPEN || doorState == HopTapeDoorState.OPENING) {
            doorState = HopTapeDoorState.CLOSING
        }
        return true
    }

    /**
     * Explicit EJECT / OPEN DOOR action (`HOP-TAPE-MECH-007`).
     * Returns `true` if caller MUST stop active audio before the door unlatches!
     */
    fun requestEjectOrToggleDoor(audioCurrentlyPlaying: Boolean): Boolean {
        pressVisual(HopTapeButton.EJECT)
        pendingAutoPlay = false
        autoPlayReady = false
        if (loadActive || flipActive) {
            val discNotYetSeated = loadActive && loadProgress < 0.70f
            loadActive = false
            loadProgress = 0f
            flipActive = false
            flipProgress = 0f
            flipCompletedPending = false
            pendingDoorOpenAfterStop = false
            hasPendingWindSeek = false
            transport = HopTapeTransport.STOPPED
            if (discNotYetSeated) {
                tapeOwner = HopTapeOwner.IN_CASE
                seatedAlbumKey = null
            }
            if (doorState != HopTapeDoorState.OPEN && doorState != HopTapeDoorState.OPENING) {
                doorState = HopTapeDoorState.OPENING
                sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
            }
            bumpState()
            return true
        }
        if (doorState == HopTapeDoorState.OPEN || doorState == HopTapeDoorState.OPENING) {
            if (tapeOwner == HopTapeOwner.HELD) return false
            doorState = HopTapeDoorState.CLOSING
            pendingDoorOpenAfterStop = false
            bumpState()
            return false
        }
        if (audioCurrentlyPlaying || transport == HopTapeTransport.PLAYING ||
            transport == HopTapeTransport.PAUSED ||
            transport == HopTapeTransport.FAST_FORWARD || transport == HopTapeTransport.REWIND
        ) {
            transport = HopTapeTransport.STOPPED
            hasPendingWindSeek = false
            pendingDoorOpenAfterStop = true
            sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
            bumpState()
            return true
        }
        doorState = HopTapeDoorState.OPENING
        hasPendingWindSeek = false
        sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        bumpState()
        return false
    }

    /** One-tap unload from any state: stops transport, springs door open, and returns cassette cleanly to its case. */
    fun unloadCassetteToCase(): Boolean {
        if (tapeOwner != HopTapeOwner.SEATED) return false
        flipActive = false
        flipProgress = 0f
        flipCompletedPending = false
        loadActive = false
        loadProgress = 0f
        pendingDoorOpenAfterStop = false
        pendingAutoPlay = false
        autoPlayReady = false
        transport = HopTapeTransport.STOPPED
        seatedAlbumKey = null
        tapeOwner = HopTapeOwner.IN_CASE
        if (doorState != HopTapeDoorState.OPEN) {
            doorState = HopTapeDoorState.OPENING
            sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
        }
        hasPendingWindSeek = false
        bumpState()
        return true
    }

    /** Clears any pending deferred auto-play (e.g. on interruption, focus loss, or Stop — `INV-GB-04`, `INV-GB-05`). */
    fun clearPendingAutoPlay() {
        pendingAutoPlay = false
        autoPlayReady = false
    }

    /**
     * Target-state system Pause (`INV-GB-04`): idempotent, NEVER resumes playback when already paused,
     * and cancels any pending autoplay.
     */
    fun pauseFromSystem(): Boolean {
        clearPendingAutoPlay()
        if (loadActive || flipActive || doorState != HopTapeDoorState.CLOSED_LATCHED || tapeOwner != HopTapeOwner.SEATED) {
            return false
        }
        if (transport != HopTapeTransport.PLAYING) return false
        transport = HopTapeTransport.PAUSED
        sfxQueue.addLast(HopSound.SWITCH)
        return true
    }

    /**
     * Target-state system Stop (`INV-GB-04`): idempotent, retires pending autoplay in EVERY state
     * including during cassette load or flip animation.
     */
    fun stopFromSystem(): Boolean {
        clearPendingAutoPlay()
        if (transport != HopTapeTransport.STOPPED) {
            transport = HopTapeTransport.STOPPED
            sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
        }
        return true
    }

    /** Exclusive mechanical transport key actions (no simultaneous FF + RW — `HOP-TAPE-INP-003`). */
    fun pressTransport(button: HopTapeButton): Boolean {
        if (button == HopTapeButton.EJECT) return false
        pressVisual(button)
        if (button == HopTapeButton.STOP) {
            // Stop retires pending autoplay in EVERY transport/load state (`INV-GB-04`).
            clearPendingAutoPlay()
        }
        if (loadActive || flipActive || doorState != HopTapeDoorState.CLOSED_LATCHED || tapeOwner != HopTapeOwner.SEATED) {
            if (!loadActive && !flipActive && button == HopTapeButton.PLAY &&
                doorState == HopTapeDoorState.OPEN && tapeOwner == HopTapeOwner.SEATED
            ) {
                doorState = HopTapeDoorState.CLOSING
                bumpState()
            }
            return false
        }
        when (button) {
            HopTapeButton.PLAY -> {
                pendingAutoPlay = false
                autoPlayReady = false
                transport = HopTapeTransport.PLAYING
                sfxQueue.addLast(HopSound.TAPE_PLAY_CLUNK)
            }
            HopTapeButton.PAUSE -> {
                // Only toggle PAUSE while actively PLAYING or already PAUSED (never start music from STOPPED!).
                if (transport != HopTapeTransport.PLAYING && transport != HopTapeTransport.PAUSED) return false
                pendingAutoPlay = false
                autoPlayReady = false
                transport = if (transport == HopTapeTransport.PAUSED) HopTapeTransport.PLAYING else HopTapeTransport.PAUSED
                sfxQueue.addLast(HopSound.SWITCH)
            }
            HopTapeButton.STOP -> {
                pendingAutoPlay = false
                autoPlayReady = false
                transport = HopTapeTransport.STOPPED
                sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
            }
            HopTapeButton.FAST_FORWARD -> {
                transport = if (transport == HopTapeTransport.FAST_FORWARD) {
                    HopTapeTransport.STOPPED
                } else {
                    hasPendingWindSeek = true
                    HopTapeTransport.FAST_FORWARD
                }
                sfxQueue.addLast(HopSound.TAPE_WIND_CLICK)
            }
            HopTapeButton.REWIND -> {
                transport = if (transport == HopTapeTransport.REWIND) {
                    HopTapeTransport.STOPPED
                } else {
                    hasPendingWindSeek = true
                    HopTapeTransport.REWIND
                }
                sfxQueue.addLast(HopSound.TAPE_WIND_CLICK)
            }
            HopTapeButton.EJECT -> return false
        }
        bumpState()
        return true
    }

    private fun pressVisual(button: HopTapeButton) {
        pressedButton = button
        buttonTimerSec = 0.14f
    }

    /**
     * Fixed-substep physics update driven by authoritative engine state + monotonic delta time.
     * Reconciles `canonicalX` directly with authoritative audio timeline during normal PLAY (`HOP-TAPE-MECH-006`).
     */
    fun step(
        dtSeconds: Float,
        enginePlaying: Boolean,
        engineSideProgress: Float,
        sideTotalSeconds: Double,
    ): Boolean {
        if (!dtSeconds.isFinite()) return false
        val safeSideProgress = if (engineSideProgress.isFinite()) engineSideProgress.coerceIn(0f, 1f) else 0f
        val safeSideTotal = if (sideTotalSeconds.isFinite()) sideTotalSeconds.coerceAtLeast(60.0) else 180.0
        val dt = dtSeconds.coerceIn(0f, MAX_FRAME_DT)
        if (dt <= 0f) return false
        var rem = dt
        var moving = false
        while (rem > 1e-5f) {
            val h = rem.coerceAtMost(SUBSTEP_DT)
            rem -= h
            if (stepOnce(h, enginePlaying, safeSideProgress, safeSideTotal)) moving = true
        }
        return moving
    }

    private fun stepOnce(h: Float, enginePlaying: Boolean, engineSideProgress: Float, sideTotalSeconds: Double): Boolean {
        var active = false
        if (buttonTimerSec > 0f) {
            buttonTimerSec = (buttonTimerSec - h).coerceAtLeast(0f)
            if (buttonTimerSec == 0f) pressedButton = null
            active = true
        }

        // 0a. Choreographed 2.1s tactile 3D cassette loading ritual (door open -> 3D cassette descends onto spindles -> door shut)
        if (loadActive) {
            loadProgress = (loadProgress + h / LOAD_DURATION_SEC).coerceAtMost(1f)
            headEngagement = (headEngagement - 10f * h).coerceAtLeast(0f)
            when {
                loadProgress < 0.20f -> {
                    val u = (loadProgress / 0.20f).coerceIn(0f, 1f)
                    doorAngleDeg = u * HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.OPENING
                }
                loadProgress < 0.78f -> {
                    doorAngleDeg = HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.OPEN
                    if (loadProgress >= 0.70f && !loadSeatedSoundFired) {
                        loadSeatedSoundFired = true
                        sfxQueue.addLast(HopSound.TAPE_WIND_CLICK)
                    }
                }
                else -> {
                    val u = ((loadProgress - 0.78f) / 0.22f).coerceIn(0f, 1f)
                    doorAngleDeg = (1f - u) * HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.CLOSING
                }
            }
            if (loadProgress >= 1f) {
                loadActive = false
                loadProgress = 0f
                doorAngleDeg = 0f
                doorState = HopTapeDoorState.CLOSED_LATCHED
                if (pendingAutoPlay) {
                    pendingAutoPlay = false
                    autoPlayReady = true
                }
                sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
            }
            return true
        }

        // 0b. Choreographed 2.0s physical 3D cassette flip (open door -> lift & solid 3D 180° flip -> seat -> latch door)
        if (flipActive) {
            flipProgress = (flipProgress + h / FLIP_DURATION_SEC).coerceAtMost(1f)
            headEngagement = (headEngagement - 10f * h).coerceAtLeast(0f)
            when {
                flipProgress < 0.18f -> {
                    val u = (flipProgress / 0.18f).coerceIn(0f, 1f)
                    doorAngleDeg = u * HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.OPENING
                }
                flipProgress < 0.82f -> {
                    doorAngleDeg = HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.OPEN
                    if (flipProgress >= 0.50f && !flipSwappedMidpoint) {
                        flipSwappedMidpoint = true
                        flipCassetteSide()
                    }
                }
                else -> {
                    val u = ((flipProgress - 0.82f) / 0.18f).coerceIn(0f, 1f)
                    doorAngleDeg = (1f - u) * HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.CLOSING
                }
            }
            if (flipProgress >= 1f) {
                flipActive = false
                flipProgress = 0f
                doorAngleDeg = 0f
                doorState = HopTapeDoorState.CLOSED_LATCHED
                sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
                flipCompletedPending = true
                bumpState()
            }
            return true
        }

        // 1. Hinged door animation around rear axis (`HOP-TAPE-GEO-001`)
        when (doorState) {
            HopTapeDoorState.OPENING -> {
                doorAngleDeg = (doorAngleDeg + 250f * h).coerceAtMost(HopTapePhysics.DOOR_OPEN_DEG)
                if (doorAngleDeg >= HopTapePhysics.DOOR_OPEN_DEG - 0.1f) {
                    doorAngleDeg = HopTapePhysics.DOOR_OPEN_DEG
                    doorState = HopTapeDoorState.OPEN
                    bumpState()
                }
                active = true
            }
            HopTapeDoorState.CLOSING -> {
                doorAngleDeg = (doorAngleDeg - 270f * h).coerceAtLeast(0f)
                if (doorAngleDeg <= 0.1f) {
                    doorAngleDeg = 0f
                    doorState = HopTapeDoorState.CLOSED_LATCHED
                    bumpState()
                    sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
                }
                active = true
            }
            HopTapeDoorState.CLOSED_LATCHED, HopTapeDoorState.OPEN -> Unit
        }

        // 2. Head & pinch roller engagement / orderly eject interlock (`HOP-TAPE-MECH-007`)
        val targetHead = if (doorState == HopTapeDoorState.CLOSED_LATCHED && (enginePlaying || transport == HopTapeTransport.PLAYING)) 1f else 0f
        val headDiff = targetHead - headEngagement
        if (abs(headDiff) > 0.005f) {
            val step = (8f * h).coerceAtMost(abs(headDiff))
            headEngagement = (headEngagement + if (headDiff > 0f) step else -step).coerceIn(0f, 1f)
            active = true
        } else {
            headEngagement = targetHead
        }
        if (pendingDoorOpenAfterStop && headEngagement <= 0.05f) {
            pendingDoorOpenAfterStop = false
            doorState = HopTapeDoorState.OPENING
            sfxQueue.addLast(HopSound.TAPE_DOOR_LATCH)
            active = true
        }

        // 3. Linear tape motion & exact area-conserving hub speeds (`HOP-TAPE-MECH-001..006`)
        val closedSeated = doorState == HopTapeDoorState.CLOSED_LATCHED && tapeOwner == HopTapeOwner.SEATED
        var linearSpeed = 0f
        if (closedSeated) {
            when {
                transport == HopTapeTransport.FAST_FORWARD -> {
                    val sideDur = sideTotalSeconds.coerceAtLeast(60.0).toFloat()
                    val deltaSide = (24f * h) / sideDur
                    val nextSide = (HopTapePhysics.canonicalXToSideProgress(canonicalX, activeSide) + deltaSide).coerceIn(0f, 1f)
                    canonicalX = HopTapePhysics.sideProgressToCanonicalX(nextSide, activeSide)
                    linearSpeed = HopTapePhysics.WIND_LINEAR_SPEED_MM_S
                    if (nextSide >= 0.999f) {
                        transport = HopTapeTransport.END_OF_SIDE
                        sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
                        bumpState()
                    }
                    active = true
                }
                transport == HopTapeTransport.REWIND -> {
                    val sideDur = sideTotalSeconds.coerceAtLeast(60.0).toFloat()
                    val deltaSide = (24f * h) / sideDur
                    val nextSide = (HopTapePhysics.canonicalXToSideProgress(canonicalX, activeSide) - deltaSide).coerceIn(0f, 1f)
                    canonicalX = HopTapePhysics.sideProgressToCanonicalX(nextSide, activeSide)
                    linearSpeed = -HopTapePhysics.WIND_LINEAR_SPEED_MM_S
                    if (nextSide <= 0.001f) {
                        transport = HopTapeTransport.STOPPED
                        sfxQueue.addLast(HopSound.TAPE_STOP_RELEASE)
                        bumpState()
                    }
                    active = true
                }
                enginePlaying -> {
                    if (transport != HopTapeTransport.PLAYING) {
                        transport = HopTapeTransport.PLAYING
                        bumpState()
                    }
                    hasPendingWindSeek = false
                    canonicalX = HopTapePhysics.sideProgressToCanonicalX(engineSideProgress, activeSide)
                    linearSpeed = HopTapePhysics.PLAY_LINEAR_SPEED_MM_S
                    active = true
                }
                else -> {
                    if (transport == HopTapeTransport.PLAYING) {
                        transport = HopTapeTransport.STOPPED
                        bumpState()
                    }
                }
            }
        }

        if (abs(linearSpeed) > 0.1f) {
            val spools = HopTapePhysics.computeSpools(canonicalX, activeSide, linearSpeed)
            val radToDeg = (180.0 / PI).toFloat()
            // Forward playback pulls tape left->right (counter-clockwise on standard top-down cassette view)
            leftHubAngleDeg -= spools.screenLeftOmegaRadPerSec * radToDeg * h
            rightHubAngleDeg -= spools.screenRightOmegaRadPerSec * radToDeg * h
            // Belt-driven 3-digit counter follows take-up hub turns (nonlinear with elapsed time!)
            counterRevolutions += (spools.screenRightOmegaRadPerSec * h) / (2.0 * PI)
        }
        return active
    }

    companion object {
        private const val SUBSTEP_DT = 1f / 120f
        private const val MAX_FRAME_DT = 0.05f
        private const val FLIP_DURATION_SEC = 2.0f
        private const val LOAD_DURATION_SEC = 2.1f
    }
}
