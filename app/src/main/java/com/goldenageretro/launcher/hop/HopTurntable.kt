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

internal enum class HopFormat { LP, SINGLE }

/** A moment the hand should feel. The screen turns these into haptics. */
internal enum class HopFeel { SWITCH, NEEDLE_DROP, ARM_LIFT, GROOVE, ARM_REST }

/** The record on the platter. [info] arrives a moment after the record does, once its tags have been read. */
internal class HopNowPlaying(val track: HopTrack, val info: HopRecordInfo?, val labelColour: Int, val sleeve: Int) {
    fun described(by: HopRecordInfo) = HopNowPlaying(track, by, labelColour, sleeve)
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
    private val session = VinylAudioSession(app, engine) { interrupted = true }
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
    var motor by mutableStateOf(false)
        private set
    /** Fine pitch trim (-8% .. +8%) controlled by the manual strobe-sync fader; 0% is Quartz-Lock nominal speed. */
    var pitchPercent by mutableFloatStateOf(0f)
        private set
    /** Persisted turntable preferences (crackle, mechanical SFX, auto-drop, auto-return, background playback). */
    var settings by mutableStateOf(HopSettingsStore.load(context))
        private set
    /** Normalized optical stroboscopic dot phases [0, 1) for the 4 authentic beveled platter bands (+6%, +3.3%, 0%, -3.3%). */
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

    private var travelTarget = armRadius
    private var afterTravel = ArmMode.REST
    private var heldFrame = 0.0
    private var armMoved = false
    private var landedAtNanos = 0L
    private var runoutStartTurns = 0.0
    private var runoutTicks = 0
    private var sideEnding = false
    private var playWhenReady = false
    private var streamOpen = false
    private var lastNanos = 0L
    private var lastGroove = 0

    init {
        deck.onError = { decodeFailed = true }
        HopSounds.load(engine)
        authentic = settings.authenticVinylDefault
        applySettingsToEngine()
    }

    val shape: RecordShape get() = if (format == HopFormat.SINGLE) manifest.single else manifest.lp
    private val recordRpm: Rpm get() = if (format == HopFormat.SINGLE) Rpm.RPM_45 else Rpm.RPM_33
    val nominalRate: Double get() = VinylMath.authenticRate(recordRpm, platterRpm)
    val totalFrames: Long get() = deck.track?.totalFrames ?: 0L
    val sampleRate: Int get() = deck.track?.sampleRate ?: 0
    val armLifted: Boolean get() = armMode == ArmMode.TRAVEL || armMode == ArmMode.HELD || armMode == ArmMode.CUED

    // ---- Once per display frame. ----

    /** Advances the arm and the record's arrival, and returns the engine's reading for this frame. */
    fun frame(nowNanos: Long, reducedMotion: Boolean): VinylState {
        val elapsed = if (lastNanos == 0L) 0f else ((nowNanos - lastNanos) / 1e9f).coerceIn(0f, MAX_STEP_SECONDS)
        lastNanos = nowNanos
        val state = engine.state()
        if (interrupted) {
            interrupted = false
            halt(state)
        }
        if (decodeFailed) {
            decodeFailed = false
            failed = true
            playWhenReady = false
        }
        val raise = if (reducedMotion) 1f else elapsed / if (armLifted) LIFT_SECONDS else LOWER_SECONDS
        lift = if (armLifted) (lift + raise).coerceAtMost(1f) else (lift - raise).coerceAtLeast(0f)
        when (armMode) {
            ArmMode.TRAVEL -> travel(elapsed, reducedMotion)
            ArmMode.LANDING -> if (lift <= 0f) land(nowNanos)
            ArmMode.DOWN -> follow(state, nowNanos)
            ArmMode.RUNOUT -> circle(state)
            ArmMode.REST, ArmMode.HELD, ArmMode.CUED -> Unit
        }
        // The engine parks the platter at the end of the audio. With the stylus up there is no end: keep it turning.
        if (armMode != ArmMode.DOWN && motor && (state.atEnd || state.atStart)) engine.seekTo(totalFrames / 2.0)
        if (arrival < 1f) arrival = (arrival + elapsed / if (reducedMotion) REDUCED_ARRIVAL_SECONDS else ARRIVAL_SECONDS)
            .coerceAtMost(1f)
        if (playWhenReady && arrival >= 1f && totalFrames > 0) {
            playWhenReady = false
            start()
        }
        // Optical stroboscopic dot drift under the 60 Hz neon lamp across all 4 beveled platter rows:
        // At 0.0% pitch, the center 0% row freezes still while +6%/+3.3% drift CCW and -3.3% drifts CW (opposite)!
        val nominal = nominalRate
        strobeLocked = StrobePhysics.isLocked(motor, state.rate, nominal)
        if (elapsed > 0f) {
            val dt = elapsed.toDouble()
            strobePhase = StrobePhysics.advancePhase(
                strobePhase, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_NOMINAL), dt, 1.0,
            )
            strobePhasePlus6 = StrobePhysics.advancePhase(
                strobePhasePlus6, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_PLUS_6), dt, 1.25,
            )
            strobePhasePlus33 = StrobePhysics.advancePhase(
                strobePhasePlus33, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_PLUS_33), dt, 1.25,
            )
            strobePhaseMinus33 = StrobePhysics.advancePhase(
                strobePhaseMinus33, StrobePhysics.bandDriftRatio(state.rate, nominal, StrobePhysics.TARGET_MINUS_33), dt, 1.25,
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
        if (record == null || total <= 0 || !shape.covers(armRadius)) {
            send(manifest.arm.restRadius, ArmMode.REST)
            return
        }
        val frame = if (armMoved) shape.progressAt(armRadius) * (total - 1) else heldFrame
        engine.seekTo(frame.coerceIn(0.0, (total - 1).toDouble()))
        engine.setStylusDown(true)
        playSfx(HopSound.NEEDLE_DROP)
        feel(HopFeel.NEEDLE_DROP)
        armRadius = shape.radiusAt(frame / total)
        armMode = ArmMode.DOWN
        landedAtNanos = nowNanos
    }

    private fun follow(state: VinylState, nowNanos: Long) {
        val total = totalFrames
        if (total <= 0) return
        // The seek that put the stylus here is still on its way to the audio thread for a few milliseconds.
        if (nowNanos - landedAtNanos < SETTLE_NANOS) return
        armRadius = shape.radiusAt(state.position / total)
        if (state.touching) return
        val margin = sampleRate * END_MARGIN_SECONDS
        val ranOut = state.atEnd || (state.rate > 0 && state.position >= total - margin)
        val ranBack = state.atStart || (state.rate < 0 && state.position <= margin)
        if (ranOut) {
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

    /** START: the platter turns and, from rest or from the cue lever, the stylus goes to the record. */
    fun start() {
        if (record == null || failed || !openOutput()) return
        runMotor(true)
        when (armMode) {
            ArmMode.REST -> {
                armMoved = true
                send(shape.leadIn, ArmMode.LANDING)
            }
            ArmMode.CUED -> armMode = ArmMode.LANDING
            else -> Unit
        }
    }

    /** STOP: the arm lifts and goes home and the platter brakes. */
    fun stop() {
        sideEnding = false
        playWhenReady = false
        raiseStylus()
        if (armMode != ArmMode.REST && armMode != ArmMode.HELD) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
    }

    /** CUE: raises the stylus where it is, or lowers it back to the groove it left. From rest it goes to the first groove. */
    fun cue() {
        when (armMode) {
            ArmMode.DOWN -> {
                raiseStylus()
                armMode = ArmMode.CUED
            }
            ArmMode.CUED -> armMode = ArmMode.LANDING
            ArmMode.REST -> if (record != null && !failed) {
                armMoved = true
                send(shape.leadIn, ArmMode.CUED)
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
        val progress = if (playing && totalFrames > 0) engine.state().position / totalFrames else 0.0
        format = next
        platterRpm = recordRpm
        applyMode()
        if (playing) armRadius = shape.radiusAt(progress) else if (armMode == ArmMode.CUED) armRadius = shape.leadIn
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
        settings = next
        HopSettingsStore.save(app, next)
        applySettingsToEngine()
    }

    private fun applySettingsToEngine() {
        engine.setCrackle(if (settings.crackleEnabled) settings.crackleIntensity.toDouble() else 0.0)
        val fxGain = if (settings.mechanicalSfxEnabled || settings.crackleEnabled) 1.0 else 0.0
        session.setGains(1.0, fxGain)
    }

    private fun playSfx(sound: HopSound) {
        if (settings.mechanicalSfxEnabled) HopSounds.play(engine, sound)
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
        return if (armMoved) shape.progressAt(armRadius) * (total - 1) else heldFrame
    }

    private fun raiseStylus() {
        if (armMode != ArmMode.DOWN && armMode != ArmMode.RUNOUT) return
        if (armMode == ArmMode.DOWN) {
            heldFrame = engine.state().position
            armMoved = false
        } else {
            armMoved = true
        }
        engine.setStylusDown(false)
    }

    private fun send(radius: Float, then: ArmMode) {
        travelTarget = radius
        afterTravel = then
        armMode = ArmMode.TRAVEL
    }

    // ---- Records. ----

    /** Takes whatever is on the platter off and puts [track] on. [play] starts it once it has arrived. */
    fun load(track: HopTrack, play: Boolean) {
        raiseStylus()
        sideEnding = false
        if (armMode != ArmMode.REST) send(manifest.arm.restRadius, ArmMode.REST)
        runMotor(false)
        failed = false
        decodeFailed = false
        val name = track.fileName.hashCode()
        record = HopNowPlaying(track, null, Math.floorMod(name, manifest.labelColours.size), Math.floorMod(name / 7, SLEEVES))
        arrival = 0f
        playWhenReady = play && settings.autoDropOnLoad
        deck.load { PcmDecoder.open(app, track.uri) }
        engine.setStylusDown(false)
        applyMode()
    }

    fun describe(track: HopTrack, info: HopRecordInfo) {
        record?.takeIf { it.track === track }?.let { record = it.described(info) }
    }

    fun scratchTracker(): ScratchTracker? {
        if (record == null || arrival < 1f) return null
        return deck.track?.let { ScratchTracker(VinylMath.framesPerTurn(recordRpm, it.sampleRate), it.sampleRate) }
    }

    /** The platter's angle now, in degrees: the engine's turn count carried forward to this instant. */
    fun platterDegrees(state: VinylState, nowNanos: Long): Float {
        val ahead = ((nowNanos - state.positionNanos) / 1e9).coerceIn(0.0, MAX_STEP_SECONDS.toDouble())
        val turns = state.turns + state.rate * recordRpm.perMinute / 60.0 * ahead
        return ((turns - floor(turns)) * 360.0).toFloat()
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

    /** Another app took the audio, or the headphones came out: the stylus goes up and the platter stops. */
    private fun halt(state: VinylState) {
        if (armMode == ArmMode.DOWN) {
            heldFrame = state.position
            armMoved = false
            engine.setStylusDown(false)
            armMode = ArmMode.CUED
        }
        playWhenReady = false
        runMotor(false)
    }

    /** The app is leaving the screen: stop cleanly and give the output back. The record and arm stay as they are. */
    fun standDown() {
        halt(engine.state())
        if (streamOpen) session.stop()
        streamOpen = false
        lastNanos = 0L
    }

    override fun close() {
        if (streamOpen) session.stop()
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
