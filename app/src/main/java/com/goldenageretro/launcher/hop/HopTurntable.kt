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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.vinyl.PcmDecoder
import com.goldenageretro.vinyl.Rpm
import com.goldenageretro.vinyl.ScratchTracker
import com.goldenageretro.vinyl.VinylAudioSession
import com.goldenageretro.vinyl.VinylDeck
import com.goldenageretro.vinyl.VinylEngine
import com.goldenageretro.vinyl.VinylMath
import com.goldenageretro.vinyl.VinylState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/** Where the tonearm is in its routine. */
internal enum class ArmMode {
    /** On its rest, beside the platter. */
    REST,
    /** Lifted and swinging by itself to a place it was sent. */
    TRAVEL,
    /** Lifted, in the listener's fingers. */
    HELD,
    /** Lifted and hovering over the record on the cue lever. */
    CUED,
    /** Coming down on the cue lever's damper. */
    LANDING,
    /** Stylus in the groove. */
    DOWN,
    /** Past the last groove, circling by the label. */
    RUNOUT,
}

/** With the stylus lifted, the platter can turn for minutes without playing another sample. */
internal fun trackClockFrame(mode: ArmMode, rolling: Double, held: Double, frames: Long): Double {
    val position = when (mode) {
        ArmMode.DOWN -> rolling
        ArmMode.CUED, ArmMode.LANDING, ArmMode.HELD -> held
        ArmMode.RUNOUT -> frames.toDouble()
        ArmMode.REST, ArmMode.TRAVEL -> 0.0
    }
    return if (position.isFinite()) position.coerceIn(0.0, frames.coerceAtLeast(0).toDouble()) else 0.0
}

internal enum class HopFormat { LP, SINGLE }

/** A moment the hand should feel. The screen turns these into haptics. */
internal enum class HopFeel { SWITCH, NEEDLE_DROP, ARM_LIFT, GROOVE, ARM_REST }

/** The record on the platter. [info] arrives a moment after the record does, once its tags/art have been resolved. */
internal class HopNowPlaying(
    val track: HopTrack,
    val info: HopRecordInfo?,
    val labelColour: Int,
    val sleeve: Int,
    val sideTrackIndex: Int = 0,
    val sideTrackCount: Int = 1,
    val isSideB: Boolean = false,
    val sideDurations: List<Double> = emptyList(),
) {
    fun described(by: HopRecordInfo) =
        HopNowPlaying(track, by, labelColour, sleeve, sideTrackIndex, sideTrackCount, isSideB, sideDurations)
    fun withSideDurations(durations: List<Double>) =
        HopNowPlaying(track, info, labelColour, sleeve, sideTrackIndex, sideTrackCount, isSideB, durations)
}

/**
 * The turntable as a machine: one record, one platter, one tonearm.
 *
 * The vinyl engine is the only clock. This class never keeps a playing position of its own: while the stylus is
 * down the arm's place is computed from the engine's cursor, and the platter's angle is the engine's turn count.
 * What it adds is the arm's routine (lift, swing, lower, run-out, return) and the rule a real deck obeys that
 * the engine does not model: a lifted stylus stays over the groove it left while the platter turns under it.
 *
 * Everything here runs on the main thread, driven by [frame] once per display frame.
 */
internal class HopTurntable(
    context: Context,
    private val manifest: HopManifest,
    private val feel: (HopFeel) -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private val deck = VinylDeck()
    val engine: VinylEngine get() = deck.engine
    private val session = VinylAudioSession(app, engine) {
        playIntentGate.invalidateOnInterruption()
        interrupted = true
    }
    /** Monotonic playback-intent gate (`INV-GB-05`) invalidating stale async start/seek intents on interruption. */
    val playIntentGate = HopPlaybackIntentGate()
    @Volatile private var interrupted = false
    @Volatile private var decodeFailed = false

    var record by mutableStateOf<HopNowPlaying?>(null)
        private set
    var format by mutableStateOf(HopFormat.LP)
        private set
    var platterRpm by mutableStateOf(Rpm.RPM_33)
        private set
    var authentic by mutableStateOf(true)
        private set
    var reverse by mutableStateOf(false)
        private set
    var playerVolume by androidx.compose.runtime.mutableFloatStateOf(1f)
        private set

    var motor by mutableStateOf(false)
        private set
    /** Fine pitch trim (-8% .. +8%) controlled by the manual strobe-sync fader; 0% is Quartz-Lock nominal speed. */
    var pitchPercent by mutableFloatStateOf(0f)
        private set
    /** Persisted turntable preferences (crackle, mechanical SFX, auto-drop, auto-return, background playback). */
    var settings by mutableStateOf(HopSettingsStore.load(context))
        private set
    /** Single shared GoldenAge Digital portable CD player state owner across dual/single screens (`HOP-CD-AUD-001`). */
    val shelfMemory = HopShelfMemory()
    val cdMachine = HopCdMachine()
    /** Single shared GoldenAge Tape portable cassette player state owner across dual/single screens (`HOP-TAPE-AUD-001`). */
    val tapeMachine = HopTapeMachine()
    /** Adaptive frame-pacing & visual fidelity governor with hysteresis (`HOP-PERF-001..002`). */
    val performanceGovernor = HopPerformanceGovernor(settings.qualityMode)
    var needleCamera by mutableStateOf(false)

    /** Optical dot phases for the four mirror rows (+6.4%, +3.3%, 0%, -3.3%). */
    var strobePhase = 0.0
        private set
    var strobePhasePlus6 = 0.0
        private set
    var strobePhasePlus33 = 0.0
        private set
    var strobePhaseMinus33 = 0.0
        private set
    /** True when the motor is running and platter velocity is locked within stroboscopic sync tolerance. */
    var strobeLocked by mutableStateOf(false)
        private set
    /** The record on the platter could not be decoded. */
    var failed by mutableStateOf(false)
        private set
    /** Android would not give this app the audio output (another app holds it and will not share). */
    var outputRefused by mutableStateOf(false)
        private set
    /** Called when a side has played out and the arm is back on its rest. */
    var onSideEnded: (() -> Unit)? = null
    /** Called when a non-final track on Side A/B finishes: returns true if the next track on the SAME side was loaded seamlessly. */
    var onNextTrackInSide: (() -> Boolean)? = null
    /** Called when the listener manually drops the lifted needle into a DIFFERENT track band on the same album side. */
    var onDropIntoSideTrack: ((sideTrackIndex: Int, seekProgress: Double) -> Boolean)? = null

    var armMode by mutableStateOf(ArmMode.REST)
        private set
    var armRadius = manifest.arm.restRadius
        private set
    /** 0 with the stylus on the record or the arm on its rest, 1 fully raised. */
    var lift = 0f
        private set
    /** 0 while a record is still in its sleeve, 1 once it lies on the platter. */
    var arrival = 1f
        private set
    /** True while physically pulling the loaded vinyl off the platter and sliding it back into its sleeve (`1 -> 0`). */
    var unloading by mutableStateOf(false)
        private set
    /** 0..1 animation progress while flipping the vinyl disc over from Side A to Side B (1 = flat on platter). */
    var flipProgress by mutableFloatStateOf(1f)
        private set
    /** Track count of the side we are flipping FROM so the disc visibly swaps ring counts right at 90 degrees! */
    var flipFromSideTrackCount: Int = 1
        private set

    private var travelTarget = armRadius
    private var afterTravel = ArmMode.REST
    private val platterPhase = HopPlatterPhase()
    private var heldFrame = 0.0
    private var armMoved = false
    private var enteringSide = false
    private var landedAtNanos = 0L
    private var runoutStartTurns = 0.0
    private var runoutTicks = 0
    private var sideEnding = false
    val playbackRequested: Boolean get() = motor || playWhenReady || pendingContinuousPlay ||
        cdMachine.wantsPlayback || tapeMachine.wantsPlayback
    private var playWhenReady = false
    private var pendingContinuousPlay = false
    private var pendingDropSeekProgress: Double? = null
    private var syncedTrack: com.goldenageretro.vinyl.VinylTrackInfo? = null
    private var streamOpen = false
    private var lastNanos = 0L
    private var lastReviveCheckNanos = 0L
    private var lastGroove = 0
    private var describeGeneration = 0L

    init {
        deck.onError = { decodeFailed = true }
        HopSounds.load(engine)
        authentic = settings.authenticVinylDefault
        applySettingsToEngine()
    }

    val shape: RecordShape get() = if (format == HopFormat.SINGLE) manifest.single else manifest.lp
    /** Physically scaled RIAA groove band for the current track/side so radial tonearm travel matches real vinyl. */
    val grooveBand: GrooveBand
        get() {
            val durSec = if (sampleRate > 0 && totalFrames > 0) totalFrames.toDouble() / sampleRate else 0.0
            val rec = record
            return GrooveBand.compute(
                shape = shape,
                isSingle = format == HopFormat.SINGLE,
                trackDurationSeconds = durSec,
                sideTrackIndex = rec?.sideTrackIndex ?: 0,
                sideTrackCount = rec?.sideTrackCount ?: 1,
                sideDurationsSeconds = rec?.sideDurations.orEmpty(),
            )
        }
    private val recordRpm: Rpm get() = if (format == HopFormat.SINGLE) Rpm.RPM_45 else Rpm.RPM_33
    val nominalRate: Double get() = VinylMath.authenticRate(recordRpm, platterRpm)
    val totalFrames: Long get() = deck.track?.totalFrames ?: 0L
    val sampleRate: Int get() = deck.track?.sampleRate ?: 0
    val armLifted: Boolean get() = armMode == ArmMode.TRAVEL || armMode == ArmMode.HELD || armMode == ArmMode.CUED

    /** Authoritative playback predicate across forward and reverse rates (`INV-HOP-VINYL-012`). */
    fun isActivelyPlaying(state: VinylState): Boolean =
        motor && abs(state.rate) > 0.05 && armMode == ArmMode.DOWN

    // ---- Once per display frame. ----

    /** Advances the arm and the record's arrival, and returns the engine's reading for this frame. */
    fun frame(nowNanos: Long, reducedMotion: Boolean): VinylState {
        val elapsed = if (lastNanos == 0L) 0f else ((nowNanos - lastNanos) / 1e9f).coerceIn(0f, MAX_STEP_SECONDS)
        lastNanos = nowNanos
        val state = engine.state()
        if (interrupted) {
            interrupted = false
            halt(state, releaseFocus = true)
        }
        if (streamOpen && (nowNanos - lastReviveCheckNanos) >= 250_000_000L) {
            lastReviveCheckNanos = nowNanos
            session.reviveIfDisconnected()
        }
        if (decodeFailed) {
            decodeFailed = false
            failed = true
            playIntentGate.invalidateOnInterruption()
            playWhenReady = false
            pendingContinuousPlay = false
            pendingDropSeekProgress = null
        }
        val raise = if (reducedMotion) 1f else elapsed / if (armLifted) LIFT_SECONDS else LOWER_SECONDS
        lift = if (armLifted) (lift + raise).coerceAtMost(1f) else (lift - raise).coerceAtLeast(0f)
        // VinylDeck.openTrack posts kCmdReset to C++ (which clears motor_ = false and rate_ = 0).
        // The instant the new VinylTrackInfo attaches, re-sync motor & playback mode into C++ ONLY if
        // the current playback intent has not been invalidated by an interruption (`INV-GB-05`).
        val activeTrack = deck.track
        platterPhase.update(state.turns, activeTrack != null, state.rate, elapsed.toDouble())
        if (activeTrack != null && activeTrack !== syncedTrack) {
            syncedTrack = activeTrack
            applyMode()
            if (motor && !interrupted && playIntentGate.isCurrentIntentActive() && openOutput()) {
                engine.setMotor(true)
            }
        }
        if (pendingContinuousPlay && totalFrames > 0) {
            val allowed = !interrupted && playIntentGate.consumePendingStart()
            pendingContinuousPlay = false
            val targetProgress = pendingDropSeekProgress?.coerceIn(0.0, 0.995) ?: 0.0
            pendingDropSeekProgress = null
            if (allowed && openOutput()) {
                motor = true
                engine.setMotor(true)
                applyMode()
                val seekFrame = targetProgress * (totalFrames - 1)
                engine.seekTo(seekFrame)
                engine.setStylusDown(true)
                armRadius = grooveBand.radiusAt(targetProgress)
                armMode = ArmMode.DOWN
                landedAtNanos = nowNanos
            } else if (allowed) {
                halt(state)
            }
        }
        when (armMode) {
            ArmMode.TRAVEL -> travel(elapsed, reducedMotion)
            ArmMode.LANDING -> if (lift <= 0f && (totalFrames > 0 || failed)) land(nowNanos)
            ArmMode.DOWN -> follow(state, nowNanos)
            ArmMode.RUNOUT -> circle(state)
            ArmMode.REST, ArmMode.HELD, ArmMode.CUED -> Unit
        }
        // The engine parks the platter at the end of the audio. With the stylus up there is no end: keep it turning.
        if (armMode != ArmMode.DOWN && motor && (state.atEnd || state.atStart)) engine.seekTo(totalFrames / 2.0)
        if (unloading) {
            arrival = (arrival - elapsed / if (reducedMotion) REDUCED_ARRIVAL_SECONDS else UNLOAD_SECONDS).coerceAtLeast(0f)
            if (arrival <= 0f) {
                unloading = false
                record = null
                syncedTrack = null
                deck.unload()
                arrival = 1f
                runMotor(false)
                engine.setStylusDown(false)
            }
        } else if (arrival < 1f) {
            arrival = (arrival + elapsed / if (reducedMotion) REDUCED_ARRIVAL_SECONDS else ARRIVAL_SECONDS).coerceAtMost(1f)
        }
        if (flipProgress < 1f) flipProgress = (flipProgress + elapsed / if (reducedMotion) REDUCED_ARRIVAL_SECONDS else FLIP_SECONDS)
            .coerceAtMost(1f)
        if (!unloading && playWhenReady && arrival >= 1f && flipProgress >= 1f && totalFrames > 0) {
            val allowed = !interrupted && playIntentGate.consumePendingStart()
            playWhenReady = false
            if (allowed) start()
        }
        // Model the apparent drift between flashes without flashing the player's screen.
        // At 0.0% pitch, the center 0% row freezes still while +6.4%/+3.3% drift CCW and -3.3% drifts CW (opposite)!
        val nominal = nominalRate
        strobeLocked = StrobePhysics.isLocked(motor, state.rate, nominal)
        if (elapsed > 0f) {
            val dt = elapsed.toDouble()
            strobePhase = StrobePhysics.advancePhase(
                strobePhase, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_NOMINAL), dt, platterRpm.perMinute,
            )
            strobePhasePlus6 = StrobePhysics.advancePhase(
                strobePhasePlus6, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_PLUS_6), dt, platterRpm.perMinute,
            )
            strobePhasePlus33 = StrobePhysics.advancePhase(
                strobePhasePlus33, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_PLUS_33), dt, platterRpm.perMinute,
            )
            strobePhaseMinus33 = StrobePhysics.advancePhase(
                strobePhaseMinus33, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_MINUS_33), dt, platterRpm.perMinute,
            )
        }
        return state
    }

    private fun travel(elapsed: Float, reducedMotion: Boolean) {
        if (lift < TRAVEL_CLEARANCE) return
        val step = if (reducedMotion) Float.MAX_VALUE else TRAVEL_UNITS_PER_SECOND * elapsed
        armRadius = if (abs(travelTarget - armRadius) <= step) travelTarget
        else armRadius + if (travelTarget > armRadius) step else -step
        if (armRadius != travelTarget) return
        armMode = afterTravel
        if (armMode != ArmMode.REST) return
        playSfx(HopSound.ARM_REST)
        feel(HopFeel.ARM_REST)
        if (sideEnding) {
            sideEnding = false
            runMotor(false)
            onSideEnded?.invoke()
        }
    }

    private fun land(nowNanos: Long) {
        val total = totalFrames
        val playing = record
        if (playing == null || total <= 0 || !shape.covers(armRadius)) {
            send(manifest.arm.restRadius, ArmMode.REST)
            return
        }
        val band = grooveBand
        // Manual lift-and-drop into ANY visual track band on this album side:
        // if the listener dropped the needle into a different song's groove band, switch straight to that song!
        if (armMoved) {
            val dropHit = band.trackAtRadius(armRadius)
            if (dropHit != null && dropHit.first != playing.sideTrackIndex) {
                if (onDropIntoSideTrack?.invoke(dropHit.first, dropHit.second) == true) {
                    playSfx(HopSound.NEEDLE_DROP)
                    feel(HopFeel.NEEDLE_DROP)
                    return
                }
            }
        }
        val frame = if (armMoved) band.progressAt(armRadius) * (total - 1) else heldFrame
        if (motor && openOutput()) {
            engine.setMotor(true)
            applyMode()
        }
        engine.seekTo(frame.coerceIn(0.0, (total - 1).toDouble()))
        engine.setStylusDown(true)
        playSfx(HopSound.NEEDLE_DROP)
        feel(HopFeel.NEEDLE_DROP)
        enteringSide = !armMoved && frame == 0.0 && playing.sideTrackIndex == 0 && armRadius == shape.dropRadius
        if (!enteringSide) armRadius = band.radiusAt(frame / total)
        armMode = ArmMode.DOWN
        landedAtNanos = nowNanos
    }

    private fun follow(state: VinylState, nowNanos: Long) {
        val total = totalFrames
        if (total <= 0) return
        // The seek that put the stylus here is still on its way to the audio thread for a few milliseconds.
        if (nowNanos - landedAtNanos < SETTLE_NANOS) return
        val progress = state.position / total
        if (enteringSide && (state.touching || state.position >= sampleRate)) enteringSide = false
        armRadius = if (enteringSide) {
            grooveBand.enteringRadius(shape, progress, state.position / sampleRate.coerceAtLeast(1))
        } else {
            grooveBand.radiusAt(progress)
        }
        if (state.touching) return
        val margin = sampleRate * END_MARGIN_SECONDS
        val ranOut = state.atEnd || (state.rate > 0 && state.position >= total - margin)
        val ranBack = state.atStart || (state.rate < 0 && state.position <= margin)
        if (ranOut) {
            // If more tracks remain on THIS album side (e.g. Side A Track 1 -> Track 2), stay in the groove seamlessly!
            if (onNextTrackInSide?.invoke() == true) return
            engine.setStylusDown(false)
            engine.seekTo(total / 2.0)
            armMode = ArmMode.RUNOUT
            runoutStartTurns = state.turns
            runoutTicks = 0
            playSfx(HopSound.RUNOUT)
        } else if (ranBack) {
            // Played backward off the front of the record: the arm goes home; there is no groove before the first.
            engine.setStylusDown(false)
            sideEnding = false
            send(manifest.arm.restRadius, ArmMode.REST)
            runMotor(false)
        }
    }

    private fun circle(state: VinylState) {
        val turned = abs(state.turns - runoutStartTurns)
        armRadius = shape.leadOut - RUNOUT_INSET + RUNOUT_SWING * sin(2 * PI * turned).toFloat()
        val ticks = floor(turned).toInt()
        if (ticks > runoutTicks) {
            runoutTicks = ticks
            playSfx(HopSound.RUNOUT)
        }
        if (turned >= RUNOUT_TURNS || !motor) {
            if (settings.autoReturnTonearm || !motor) {
                sideEnding = motor
                send(manifest.arm.restRadius, ArmMode.REST)
            }
        }
    }

    // ---- The deck's controls. ----

    /** START: the platter turns and, from rest, travel-to-rest, or the cue lever, the stylus goes to the record. */
    fun start() {
        if (record == null || failed) return
        interrupted = false
        playIntentGate.recordExplicitPlay()
        if (!openOutput()) return
        runMotor(true)
        when (armMode) {
            ArmMode.REST, ArmMode.TRAVEL, ArmMode.RUNOUT -> cueSelectedTrack(ArmMode.LANDING)
            ArmMode.CUED -> armMode = ArmMode.LANDING
            else -> Unit
        }
    }

    /** STOP: the arm lifts and goes home and the platter brakes. */
    fun stop() {
        playIntentGate.invalidateOnInterruption()
        sideEnding = false
        playWhenReady = false
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        cdMachine.clearPendingAutoPlay()
        tapeMachine.clearPendingAutoPlay()
        raiseStylus()
        if (armMode != ArmMode.REST && armMode != ArmMode.HELD) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
    }

    /** Completely clears the seated record (used when physically unloading a CD or Cassette back to its case). */
    fun clearRecord() {
        stop()
        unloading = false
        arrival = 1f
        flipProgress = 1f
        record = null
        syncedTrack = null
        deck.unload()
    }

    /** CUE: raises the stylus while keeping the platter spinning, or lowers it back to the groove it left. */
    fun cue() {
        when (armMode) {
            ArmMode.DOWN -> {
                pendingContinuousPlay = false
                playWhenReady = false
                raiseStylus()
                armMode = ArmMode.CUED
            }
            ArmMode.CUED -> {
                if (record != null && !failed && openOutput()) {
                    playIntentGate.recordExplicitPlay()
                    runMotor(true)
                }
                armMode = ArmMode.LANDING
            }
            ArmMode.REST -> {
                if (record == null || failed) return
                if (openOutput()) {
                    playIntentGate.recordExplicitPlay()
                    runMotor(true)
                }
                cueSelectedTrack(ArmMode.CUED)
            }
            ArmMode.RUNOUT -> send(manifest.arm.restRadius, ArmMode.REST)
            ArmMode.TRAVEL, ArmMode.HELD, ArmMode.LANDING -> return
        }
        playSfx(HopSound.CUE_LEVER)
        feel(HopFeel.SWITCH)
    }

    /** One button for a controller: pause on the cue lever if playing, otherwise play. */
    fun playPause() {
        if (armMode == ArmMode.DOWN) cue() else start()
    }

    fun choosePlatterRpm(rpm: Rpm) {
        if (platterRpm == rpm) return
        platterRpm = rpm
        applyMode()
        click()
    }

    fun chooseFormat(next: HopFormat) {
        if (format == next) return
        val playing = armMode == ArmMode.DOWN
        val progress = when {
            playing && totalFrames > 0 -> engine.state().position / totalFrames
            armMoved -> grooveBand.progressAt(armRadius)
            else -> heldFrame / totalFrames.coerceAtLeast(1L)
        }
        format = next
        platterRpm = recordRpm
        applyMode()
        enteringSide = false
        if (playing) armRadius = grooveBand.radiusAt(progress)
        val cueing = armMode == ArmMode.TRAVEL && afterTravel != ArmMode.REST
        if (armMode == ArmMode.CUED || armMode == ArmMode.LANDING || cueing) {
            val nextRadius = if (!armMoved && heldFrame == 0.0) selectedCueRadius() else grooveBand.radiusAt(progress)
            if (armMode == ArmMode.TRAVEL) travelTarget = nextRadius else armRadius = nextRadius
        }
        click()
    }

    fun chooseAuthentic(on: Boolean) {
        authentic = on
        applyMode()
        click()
    }

    fun chooseReverse(on: Boolean) {
        reverse = on
        applyMode()
        click()
    }

    /** Adjusts the manual strobe-sync pitch trim in percent (-8% .. +8%), snapping gently to 0% near center detent. */
    fun setPitch(percent: Float, snapCenter: Boolean = true) {
        val clamped = StrobePhysics.clampPitch(percent)
        val snapped = if (snapCenter && abs(clamped) < 0.25f) 0f else (clamped * 10f).toInt() / 10f
        if (snapped == pitchPercent) return
        val crossedZero = (pitchPercent != 0f && snapped == 0f)
        pitchPercent = snapped
        applyMode()
        if (crossedZero) feel(HopFeel.SWITCH)
    }

    fun stepPitch(deltaPercent: Float) {
        setPitch(pitchPercent + deltaPercent, snapCenter = true)
        click()
    }

    fun resetPitch() {
        if (pitchPercent == 0f) return
        pitchPercent = 0f
        applyMode()
        click()
    }

    fun updateSettings(next: HopSettings) {
        val prevMode = settings.deckMode
        settings = next
        performanceGovernor.mode = next.qualityMode
        HopSettingsStore.save(app, next)
        applySettingsToEngine()
        if (next.deckMode != prevMode) {
            reconcileDeckSwitch(prevMode, next.deckMode)
        }
    }

    /**
     * Reconciles deck state when switching between Vinyl, CD, and Tape (`INV-HOP-CD-009`, `INV-HOP-TAPE-011`):
     * retires departing load/autoplay state and guarantees audio never plays with an open CD lid or Tape door.
     */
    private fun reconcileDeckSwitch(from: HopDeckMode, to: HopDeckMode) {
        when (from) {
            HopDeckMode.CD -> cdMachine.onDeckExit()
            HopDeckMode.TAPE -> tapeMachine.onDeckExit()
            HopDeckMode.VINYL -> Unit
        }
        val playingNow = motor && (armMode == ArmMode.DOWN || armMode == ArmMode.LANDING || armMode == ArmMode.TRAVEL)
        val pausedNow = !playingNow && armMode == ArmMode.CUED && record != null
        when (to) {
            HopDeckMode.CD -> {
                if (cdMachine.reconcileDeckEntry(playingNow, pausedNow, record != null)) {
                    stopAndResetDigital()
                }
            }
            HopDeckMode.TAPE -> {
                if (tapeMachine.reconcileDeckEntry(playingNow, pausedNow, record != null)) {
                    stop()
                }
            }
            HopDeckMode.VINYL -> Unit
        }
    }

    /**
     * Engages clean digital playback immediately for CD and Tape without waiting for vinyl tonearm travel/landing
     * (`INV-HOP-CD-009`, `INV-HOP-TAPE-011`), preventing startup STOP-LED flashes and open-lid/door races.
     */
    fun startCleanDigitalPlayback() {
        if (record == null || failed) return
        interrupted = false
        sideEnding = false
        playWhenReady = false
        playIntentGate.recordExplicitPlay()
        if (!openOutput()) return
        runMotor(true)
        applyMode()
        if (totalFrames > 0) {
            val targetFrame = heldFrame.coerceIn(0.0, (totalFrames - 1).toDouble())
            val progress = (targetFrame / totalFrames.toDouble()).coerceIn(0.0, 0.995)
            lift = 0f
            armRadius = grooveBand.radiusAt(progress)
            engine.seekTo(targetFrame)
            engine.setStylusDown(true)
            armMode = ArmMode.DOWN
            landedAtNanos = lastNanos
            pendingContinuousPlay = false
        } else {
            pendingDropSeekProgress = 0.0
            pendingContinuousPlay = true
        }
    }

    /** Idempotent target-state digital pause for system MediaSession commands (`INV-GB-04`); never resumes. */
    fun pauseDigital() {
        if (record == null) return
        playIntentGate.invalidateOnInterruption()
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        playWhenReady = false
        if (armMode == ArmMode.DOWN || (motor && armMode != ArmMode.CUED)) {
            if (armMode == ArmMode.TRAVEL || armMode == ArmMode.LANDING) {
                armRadius = selectedCueRadius()
                heldFrame = 0.0
                armMoved = false
            } else {
                raiseStylus()
            }
            armMode = ArmMode.CUED
            runMotor(false)
        }
    }

    /** Pauses or resumes clean digital playback using the single authoritative audio engine without losing cursor position. */
    fun toggleDigitalPause() {
        if (record == null) return
        if (armMode == ArmMode.DOWN || (motor && armMode != ArmMode.CUED)) {
            pauseDigital()
        } else {
            startCleanDigitalPlayback()
        }
    }

    /** Stops CD playback cleanly and returns transport cursor to start of track (`00:00`). */
    fun stopAndResetDigital() {
        stop()
        heldFrame = 0.0
        engine.seekTo(0.0)
    }

    var onPocketWatch: (() -> Unit)? = null

    fun adjustPlayerVolume(value: Float) {
        if (!value.isFinite()) return
        playerVolume = value.coerceIn(0f, 1f)
        applySettingsToEngine()
    }

    fun playbackFrame(state: VinylState): Double = trackClockFrame(
        armMode, state.position, if (armMoved) previewFrame() ?: heldFrame else heldFrame, totalFrames,
    )

    fun seekFromPlayer(fraction: Float) {
        if (!fraction.isFinite() || totalFrames <= 0 || armMode !in listOf(ArmMode.DOWN, ArmMode.CUED)) return
        enteringSide = false
        heldFrame = (totalFrames - 1).toDouble() * fraction.coerceIn(0f, 1f)
        armMoved = false
        engine.seekTo(heldFrame)
        armRadius = grooveBand.radiusAt(fraction.toDouble())
        landedAtNanos = lastNanos
    }

    private fun applySettingsToEngine() {
        // Vinyl crackle is strictly suppressed in CD mode without mutating the saved vinyl setting (`HOP-CD-AUD-005`).
        val effectiveCrackle = if (settings.deckMode == HopDeckMode.VINYL && settings.crackleEnabled) {
            settings.crackleIntensity.toDouble()
        } else {
            0.0
        }
        engine.setCrackle(effectiveCrackle)
        val fxGain = if (settings.mechanicalSfxEnabled || effectiveCrackle > 0.0) 1.0 else 0.0
        session.setGains(playerVolume.toDouble(), fxGain * playerVolume)
    }

    private fun playSfx(sound: HopSound) {
        if (!settings.mechanicalSfxEnabled) return
        if (settings.deckMode == HopDeckMode.CD) {
            // Suppress vinyl tonearm/needle sounds in CD mode; cueing a track plays a short CD acknowledgment beep.
            when (sound) {
                HopSound.NEEDLE_DROP -> HopSounds.play(engine, HopSound.CD_OPTICAL_SEEK)
                HopSound.NEEDLE_LIFT,
                HopSound.CUE_LEVER,
                HopSound.MOTOR_START,
                HopSound.RUNOUT,
                HopSound.ARM_REST,
                -> return
                else -> HopSounds.play(engine, sound)
            }
            return
        }
        if (settings.deckMode == HopDeckMode.TAPE) {
            // Suppress vinyl needle/motor sounds in Tape mode; mechanical cassette SFX come from HopTapeMachine.
            when (sound) {
                HopSound.NEEDLE_DROP,
                HopSound.NEEDLE_LIFT,
                HopSound.CUE_LEVER,
                HopSound.MOTOR_START,
                HopSound.RUNOUT,
                HopSound.ARM_REST,
                -> return
                else -> HopSounds.play(engine, sound)
            }
            return
        }
        HopSounds.play(engine, sound)
    }

    private fun click() {
        playSfx(HopSound.SWITCH)
        feel(HopFeel.SWITCH)
    }

    /** Authentic Vinyl moves speed and pitch together with the platter's inertia; Digital keeps pitch and starts at once. */
    private fun applyMode() {
        engine.setRecordRpm(recordRpm)
        engine.setKeepPitch(!authentic)
        if (authentic) engine.setInertia(SPIN_UP_SECONDS, SPIN_DOWN_SECONDS) else engine.setInertia(0.0, 0.0)
        val pitchFactor = 1.0 + pitchPercent / 100.0
        engine.setRate(nominalRate * pitchFactor * if (reverse) -1 else 1)
    }

    // ---- The tonearm in the hand. ----

    fun grabArm() {
        pendingContinuousPlay = false
        playWhenReady = false
        if (armMode == ArmMode.DOWN || armMode == ArmMode.RUNOUT) {
            raiseStylus()
            playSfx(HopSound.NEEDLE_LIFT)
        }
        feel(HopFeel.ARM_LIFT)
        sideEnding = false
        armMode = ArmMode.HELD
    }

    /** The hand swings the arm so that it points along [bearing]. */
    fun swingArm(bearing: Double) {
        if (armMode == ArmMode.HELD) moveArmTo(manifest.arm.radiusAt(bearing))
    }

    /** A thumbstick pushes the hovering arm across the record, [units] deck units toward the rim (negative: inward). */
    fun nudgeArm(units: Float) {
        if (armMode == ArmMode.CUED) moveArmTo((armRadius + units).coerceIn(shape.leadOut, shape.leadIn))
    }

    private fun moveArmTo(radius: Float) {
        val inner = maxOf(manifest.arm.innerLimit, shape.leadOut - RUNOUT_INSET)
        armRadius = radius.coerceIn(inner, manifest.arm.outerLimit)
        armMoved = true
        val groove = (armRadius / GROOVE_FEEL_UNITS).toInt()
        if (groove != lastGroove && shape.covers(armRadius) && record != null) feel(HopFeel.GROOVE)
        lastGroove = groove
    }

    /** The hand lets go: over the record the stylus comes down where it hovers, anywhere else the arm goes home. */
    fun releaseArm() {
        if (armMode != ArmMode.HELD) return
        if (record != null && !failed && totalFrames > 0 && shape.covers(armRadius) && openOutput()) {
            runMotor(true)
            armMode = ArmMode.LANDING
        } else {
            send(manifest.arm.restRadius, ArmMode.REST)
        }
    }

    /** Where in the recording the hovering stylus would land, in frames, or null when it is not over the record. */
    fun previewFrame(): Double? {
        val total = totalFrames
        if (!armLifted || total <= 0 || record == null || !shape.covers(armRadius)) return null
        return if (armMoved) grooveBand.progressAt(armRadius) * (total - 1) else heldFrame
    }

    /** Returns `(sideTrackIndex, seekProgress)` for the visual groove band currently under the lifted stylus. */
    fun previewTrackDrop(): Pair<Int, Double>? {
        if (!armLifted || record == null || !shape.covers(armRadius)) return null
        return grooveBand.trackAtRadius(armRadius)
    }

    /** Updates cached per-track durations for the active album side so proportional groove bands refine smoothly. */
    fun updateSideDurations(durations: List<Double>) {
        val cur = record ?: return
        if (durations.size == cur.sideTrackCount && durations.all { it > 5.0 }) {
            record = cur.withSideDurations(durations)
        }
    }

    /** Drops directly into [track] on the current side at [seekProgress] after the user manually placed the needle there. */
    fun dropIntoTrackOnSameSide(
        track: HopTrack,
        sideTrackIndex: Int,
        sideTrackCount: Int,
        isSideB: Boolean,
        seekProgress: Double,
    ) {
        if (track.isNetwork && !track.sourceAvailable) return
        val current = record
        sideEnding = false
        playWhenReady = false
        unloading = false
        failed = false
        decodeFailed = false
        record = HopNowPlaying(
            track = track,
            info = null,
            labelColour = current?.labelColour ?: Math.floorMod(track.fileName.hashCode(), manifest.labelColours.size),
            sleeve = current?.sleeve ?: 0,
            sideTrackIndex = sideTrackIndex,
            sideTrackCount = sideTrackCount,
            isSideB = isSideB,
            sideDurations = current?.sideDurations.orEmpty(),
        )
        arrival = 1f
        flipProgress = 1f
        playIntentGate.recordPendingStart()
        pendingDropSeekProgress = seekProgress.coerceIn(0.0, 0.995)
        pendingContinuousPlay = true
        platterPhase.switchingTrack()
        deck.load { PcmDecoder.open(app, track.uri) }
        runMotor(true)
        applyMode()
        armRadius = grooveBand.radiusAt(seekProgress)
        armMode = ArmMode.DOWN
        landedAtNanos = lastNanos
    }

    private fun raiseStylus() {
        enteringSide = false
        if (armMode != ArmMode.DOWN && armMode != ArmMode.RUNOUT) return
        if (armMode == ArmMode.DOWN) {
            heldFrame = engine.state().position
            armMoved = false
        } else {
            armMoved = true
        }
        engine.setStylusDown(false)
    }

    private fun selectedCueRadius() = grooveBand.cueRadius(shape, record?.sideTrackIndex ?: 0)

    private fun cueSelectedTrack(then: ArmMode) {
        // Metadata can change band boundaries during travel. Only a manual move may select a different track.
        armMoved = false
        heldFrame = 0.0
        send(selectedCueRadius(), then)
    }

    private fun send(radius: Float, then: ArmMode) {
        travelTarget = radius
        afterTravel = then
        armMode = ArmMode.TRAVEL
    }

    // ---- Records. ----

    /** Takes whatever is on the platter off and puts [track] on. [play] starts it once it has arrived. */
    fun load(track: HopTrack, play: Boolean, sideTrackIndex: Int = 0, sideTrackCount: Int = 1, isSideB: Boolean = false) {
        if (track.isNetwork && !track.sourceAvailable) return
        raiseStylus()
        sideEnding = false
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        if (armMode != ArmMode.REST) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
        unloading = false
        failed = false
        decodeFailed = false
        val name = track.fileName.hashCode()
        record = HopNowPlaying(
            track = track,
            info = null,
            labelColour = Math.floorMod(name, manifest.labelColours.size),
            sleeve = Math.floorMod(name / 7, SLEEVES),
            sideTrackIndex = sideTrackIndex,
            sideTrackCount = sideTrackCount,
            isSideB = isSideB,
        )
        arrival = 0f
        flipProgress = 1f
        val wantAutoPlay = play && settings.autoDropOnLoad
        if (wantAutoPlay) playIntentGate.recordPendingStart() else playIntentGate.invalidateOnInterruption()
        playWhenReady = wantAutoPlay
        platterPhase.replaceDisc()
        deck.load { PcmDecoder.open(app, track.uri) }
        engine.setStylusDown(false)
        applyMode()
    }

    /** Pulls the vinyl smoothly off the turntable platter and slides it back into its album sleeve. */
    fun unloadToSleeve() {
        if (record == null || unloading) return
        playIntentGate.invalidateOnInterruption()
        playWhenReady = false
        sideEnding = false
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        raiseStylus()
        if (armMode != ArmMode.REST) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
        engine.setStylusDown(false)
        flipProgress = 1f
        arrival = arrival.coerceAtLeast(0.01f)
        unloading = true
        feel(HopFeel.ARM_LIFT)
    }

    /**
     * Manually cues to another track on the SAME album side already on the platter:
     * keeps the turntable & album spinning continuously while the tonearm lifts smoothly, glides just past the
     * target track's separator stripe, and drops cleanly back down into the groove to play!
     */
    fun cueToTrackOnSameSide(
        track: HopTrack,
        sideTrackIndex: Int,
        sideTrackCount: Int,
        isSideB: Boolean,
        play: Boolean = true,
    ) {
        if (track.isNetwork && !track.sourceAvailable) return
        val current = record
        engine.setStylusDown(false)
        sideEnding = false
        playWhenReady = false
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        unloading = false
        failed = false
        decodeFailed = false
        record = HopNowPlaying(
            track = track,
            info = null,
            labelColour = current?.labelColour ?: Math.floorMod(track.fileName.hashCode(), manifest.labelColours.size),
            sleeve = current?.sleeve ?: 0,
            sideTrackIndex = sideTrackIndex,
            sideTrackCount = sideTrackCount,
            isSideB = isSideB,
            sideDurations = current?.sideDurations.orEmpty(),
        )
        arrival = 1f
        flipProgress = 1f
        platterPhase.switchingTrack()
        deck.load { PcmDecoder.open(app, track.uri) }
        applyMode()
        if (play) playIntentGate.recordExplicitPlay()
        if (settings.deckMode == HopDeckMode.CD || settings.deckMode == HopDeckMode.TAPE) {
            heldFrame = 0.0
            if (play) {
                pendingDropSeekProgress = 0.0
                pendingContinuousPlay = true
                if (openOutput()) runMotor(true)
            } else {
                armMode = ArmMode.REST
                runMotor(false)
            }
            return
        }
        if (play && openOutput()) runMotor(true) else if (motor) runMotor(true)
        playSfx(HopSound.NEEDLE_LIFT)
        cueSelectedTrack(if (play) ArmMode.LANDING else ArmMode.CUED)
    }

    /**
     * Continues seamlessly into the next track on the SAME side when Track N finishes playing naturally:
     * keeps the platter spinning and the stylus riding continuously across the inter-track rill (no arm return!),
     * waiting cleanly for [VinylDeck.load] to finish attaching the PCM track before engaging the stylus.
     */
    fun advanceInSide(track: HopTrack, sideTrackIndex: Int, sideTrackCount: Int, isSideB: Boolean) {
        if (track.isNetwork && !track.sourceAvailable) return
        val current = record
        sideEnding = false
        playWhenReady = false
        pendingDropSeekProgress = null
        unloading = false
        failed = false
        decodeFailed = false
        record = HopNowPlaying(
            track = track,
            info = null,
            labelColour = current?.labelColour ?: Math.floorMod(track.fileName.hashCode(), manifest.labelColours.size),
            sleeve = current?.sleeve ?: 0,
            sideTrackIndex = sideTrackIndex,
            sideTrackCount = sideTrackCount,
            isSideB = isSideB,
            sideDurations = current?.sideDurations.orEmpty(),
        )
        arrival = 1f
        flipProgress = 1f
        playIntentGate.recordPendingStart()
        pendingContinuousPlay = true
        platterPhase.switchingTrack()
        deck.load { PcmDecoder.open(app, track.uri) }
        runMotor(true)
        applyMode()
        enteringSide = false
        armRadius = grooveBand.outerRadius
        armMode = ArmMode.DOWN
        landedAtNanos = lastNanos
    }

    /**
     * Physically flips the record currently on the platter over to the opposite side (Side A <-> Side B),
     * lifting the arm cleanly, animating the 3D flip over the spindle, and dropping the needle onto track 1.
     */
    fun flipToSide(track: HopTrack, isSideB: Boolean, sideTrackIndex: Int, sideTrackCount: Int, play: Boolean = true) {
        if (track.isNetwork && !track.sourceAvailable) return
        val current = record
        raiseStylus()
        sideEnding = false
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        if (armMode != ArmMode.REST) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
        unloading = false
        failed = false
        decodeFailed = false
        record = HopNowPlaying(
            track = track,
            info = null,
            labelColour = current?.labelColour ?: Math.floorMod(track.fileName.hashCode(), manifest.labelColours.size),
            sleeve = current?.sleeve ?: 0,
            sideTrackIndex = sideTrackIndex,
            sideTrackCount = sideTrackCount,
            isSideB = isSideB,
            sideDurations = emptyList(),
        )
        arrival = 1f
        flipFromSideTrackCount = current?.sideTrackCount ?: sideTrackCount
        flipProgress = 0f
        if (play) playIntentGate.recordPendingStart() else playIntentGate.invalidateOnInterruption()
        playWhenReady = play
        platterPhase.replaceDisc()
        deck.load { PcmDecoder.open(app, track.uri) }
        engine.setStylusDown(false)
        applyMode()
        feel(HopFeel.ARM_REST)
    }

    fun nextDescribeGeneration(): Long = ++describeGeneration

    fun describe(track: HopTrack, info: HopRecordInfo, generation: Long = describeGeneration) {
        if (generation < describeGeneration) return
        record?.takeIf { it.track.matchesTrack(track) }?.let { record = it.described(info) }
    }

    fun scratchTracker(): ScratchTracker? {
        if (record == null || arrival < 1f) return null
        return deck.track?.let { ScratchTracker(VinylMath.framesPerTurn(recordRpm, it.sampleRate), it.sampleRate) }
    }

    /** The platter's angle now, in degrees: the engine's turn count carried forward to this instant. */
    fun platterDegrees(state: VinylState, nowNanos: Long): Float {
        val ahead = ((nowNanos - state.positionNanos) / 1e9).coerceIn(0.0, MAX_STEP_SECONDS.toDouble())
        val turns = state.turns + state.rate * recordRpm.perMinute / 60.0 * ahead
        return platterPhase.degrees(turns)
    }

    // ---- The output. ----

    private fun openOutput(): Boolean {
        if (streamOpen) {
            session.reviveIfDisconnected()
            return true
        }
        streamOpen = session.start() > 0
        outputRefused = !streamOpen
        return streamOpen
    }

    private fun runMotor(on: Boolean) {
        if (motor == on) return
        motor = on
        engine.setMotor(on)
        if (on) playSfx(HopSound.MOTOR_START)
    }

    /** Another app took the audio, or the headphones came out: the stylus goes up, intents invalidate, platter stops (`INV-GB-05`). */
    private fun halt(state: VinylState, releaseFocus: Boolean = false) {
        playIntentGate.invalidateOnInterruption()
        pendingContinuousPlay = false
        pendingDropSeekProgress = null
        cdMachine.clearPendingAutoPlay()
        tapeMachine.clearPendingAutoPlay()
        if (armMode == ArmMode.DOWN) {
            heldFrame = state.position
            armMoved = false
            engine.setStylusDown(false)
            armMode = ArmMode.CUED
        }
        playWhenReady = false
        runMotor(false)
        if (releaseFocus && streamOpen) {
            session.stop()
            streamOpen = false
        }
    }

    /** The app is leaving the screen: stop cleanly and give the output back. The record and arm stay as they are. */
    fun standDown() {
        halt(engine.state(), releaseFocus = true)
        lastNanos = 0L
    }

    override fun close() {
        session.stop()
        streamOpen = false
        deck.close()
    }

    private companion object {
        const val MAX_STEP_SECONDS = 0.05f
        const val LIFT_SECONDS = 0.22f
        const val LOWER_SECONDS = 0.42f
        const val TRAVEL_CLEARANCE = 0.85f
        const val TRAVEL_UNITS_PER_SECOND = 210f
        const val ARRIVAL_SECONDS = 1.6f
        const val UNLOAD_SECONDS = 1.15f
        const val FLIP_SECONDS = 2.0f
        const val REDUCED_ARRIVAL_SECONDS = 0.12f
        const val SETTLE_NANOS = 150_000_000L
        const val END_MARGIN_SECONDS = 0.06
        const val RUNOUT_TURNS = 2.2
        const val RUNOUT_INSET = 3f
        const val RUNOUT_SWING = 1.1f
        const val GROOVE_FEEL_UNITS = 6f
        const val SPIN_UP_SECONDS = 0.7
        const val SPIN_DOWN_SECONDS = 0.9
        const val SLEEVES = 3
    }
}

/**
 * Pure-Kotlin monotonic playback-intent gate (`INV-GB-05`).
 *
 * Only play intent strictly newer than the last permanent interruption (audio focus loss,
 * route removal, activity stop, explicit pause/stop, or decode error) may request audio
 * output or engage the motor.
 */
internal class HopPlaybackIntentGate {
    private val lock = Any()
    private var generation: Long = 0L
    private var activeIntentGen: Long = -1L
    private var pendingStartGen: Long = -1L

    fun recordExplicitPlay(): Long = synchronized(lock) {
        val g = ++generation
        activeIntentGen = g
        pendingStartGen = -1L
        g
    }

    fun recordPendingStart(): Long = synchronized(lock) {
        val g = ++generation
        activeIntentGen = g
        pendingStartGen = g
        g
    }

    fun invalidateOnInterruption(): Long = synchronized(lock) {
        val g = ++generation
        activeIntentGen = -1L
        pendingStartGen = -1L
        g
    }

    fun isCurrentIntentActive(): Boolean = synchronized(lock) {
        activeIntentGen == generation && activeIntentGen > 0L
    }

    fun hasPendingStart(): Boolean = synchronized(lock) {
        pendingStartGen == generation && pendingStartGen > 0L
    }

    fun consumePendingStart(): Boolean = synchronized(lock) {
        val allowed = pendingStartGen == generation && pendingStartGen > 0L
        pendingStartGen = -1L
        allowed
    }
}
