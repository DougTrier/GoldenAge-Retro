/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android.ui.modem

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.ConnectPacing
import com.goldenageretro.bbs.ModemChoreography
import com.goldenageretro.bbs.ModemHapticCue
import com.goldenageretro.bbs.ModemPhase
import com.goldenageretro.bbs.ModemPresentationSnapshot
import com.goldenageretro.bbs.ModemTrafficMeter

/**
 * Single centralized presentation controller coordinating audio phase, monotonic timeline,
 * LED choreography, real traffic activity, incoming/outgoing calls, and discrete haptics
 * across both the primary BBS UI and dual-screen Command Center deck.
 */
@Stable
internal class ModemPresentationController {
    private var sessionId = 0L
    private var lastPacingPhase: ConnectPacing.Phase? = null
    private var phaseStartedMs = SystemClock.elapsedRealtime()
    private var incomingStartedMs = 0L
    private var lastHangUpMs = 0L
    private var lastEmittedPhase: ModemPhase? = null
    private var lastRingPulse = false

    /** Live speaker mute override (preserves synchronized visual timeline while muted). */
    var speakerMuted by mutableStateOf(false)

    /** User collapse/expand state for single-screen and minimal dual-screen presentations. */
    var expandedSingleScreen by mutableStateOf(false)
    var collapsedSingleScreen by mutableStateOf(false)

    /** Live active call hooks registered by the Connect screen when a call is underway. */
    var activePacingPhase by mutableStateOf<ConnectPacing.Phase?>(null)
    var activeCallStatus by mutableStateOf<BbsDialer.Status?>(null)
    var activeCallTarget by mutableStateOf("")
    /** Local-only simulated RX blink (e.g. Abuse Hotline voice skit) without polluting global [ModemTrafficMeter]. */
    var simulatedRxActive by mutableStateOf(false)
    /** True strictly while local voice audio (Abuse Hotline) is actively playing; never asserts CD. */
    var localAudioPlaybackActive by mutableStateOf(false)
    var activeAudioPositionProvider: ((ConnectPacing.Phase) -> Long)? = null
    var onSkipPacing: (() -> Unit)? = null
    var onHangUpCall: (() -> Unit)? = null
    var onToggleMuteCallback: ((Boolean) -> Unit)? = null

    /** Monotonic heartbeat frame counter driving 30 Hz LED animation only while active. */
    var frameTickMs by mutableLongStateOf(SystemClock.elapsedRealtime())
        private set

    fun beginSession(): Long {
        sessionId += 1L
        lastHangUpMs = 0L
        lastPacingPhase = null
        phaseStartedMs = SystemClock.elapsedRealtime()
        lastEmittedPhase = null
        lastRingPulse = false
        collapsedSingleScreen = false
        simulatedRxActive = false
        localAudioPlaybackActive = false
        return sessionId
    }

    fun currentSessionId(): Long = sessionId

    fun noteHangUp(expectedSessionId: Long? = null, clearGlobalMeter: Boolean = true) {
        if (expectedSessionId != null && expectedSessionId != sessionId) return
        lastHangUpMs = SystemClock.elapsedRealtime()
        simulatedRxActive = false
        localAudioPlaybackActive = false
        if (clearGlobalMeter) ModemTrafficMeter.clearActivity()
    }

    fun clearSessionIfCurrent(expectedSessionId: Long) {
        if (expectedSessionId != sessionId) return
        activePacingPhase = null
        activeCallStatus = null
        activeCallTarget = ""
        simulatedRxActive = false
        localAudioPlaybackActive = false
    }

    fun hasPendingHangUpBeat(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return lastHangUpMs > 0L && (now - lastHangUpMs) in 0L..2_400L && activeCallStatus == null
    }

    fun toggleMute() {
        speakerMuted = !speakerMuted
        onToggleMuteCallback?.invoke(speakerMuted)
    }

    fun advanceFrame() {
        frameTickMs = SystemClock.elapsedRealtime()
    }

    /** Pure evaluation of the single authoritative synchronized modem snapshot (no side effects during Composition). */
    fun evaluateSnapshot(
        cfg: ModemConfig,
        hostOnline: Boolean,
        autoAnswerEnabled: Boolean,
        incomingWaitingCount: Int,
        connectedGuests: Int,
    ): ModemPresentationSnapshot {
        val now = frameTickMs
        val callPhase = activePacingPhase
        val elapsedForPhase = when {
            activeCallStatus != null && callPhase != null && callPhase != ConnectPacing.Phase.DONE -> {
                val audioPos = activeAudioPositionProvider?.invoke(callPhase) ?: 0L
                val mono = if (callPhase == lastPacingPhase) (now - phaseStartedMs).coerceAtLeast(0L) else 0L
                if (audioPos > 0L) audioPos else mono
            }
            incomingWaitingCount > 0 && incomingStartedMs > 0L -> (now - incomingStartedMs).coerceAtLeast(0L)
            else -> (now - phaseStartedMs).coerceAtLeast(0L)
        }

        val hangUpRecent = lastHangUpMs > 0L && (now - lastHangUpMs) in 0L..2_400L && activeCallStatus == null
        // Query ModemTrafficMeter in its own monotonic clock domain so deep-sleep offset never suppresses RD/SD LEDs.
        return ModemChoreography.evaluate(
            pacingPhase = callPhase,
            phaseElapsedMs = elapsedForPhase,
            realCallStatus = activeCallStatus,
            hostOnline = hostOnline,
            autoAnswerEnabled = autoAnswerEnabled,
            incomingWaitingCount = incomingWaitingCount,
            connectedGuests = connectedGuests,
            realTxActive = ModemTrafficMeter.isTxActive(),
            realRxActive = ModemTrafficMeter.isRxActive() || simulatedRxActive,
            showRealActivity = cfg.showRealActivity,
            profile = cfg.timingProfile,
            destination = activeCallTarget,
            hangUpRecent = hangUpRecent,
            localAudioRxActive = localAudioPlaybackActive,
        )
    }

    /** Updates phase timing anchors and emits discrete transition haptics from a Compose effect (never during Composition). */
    fun syncAnchorsAndHaptics(
        snapshot: ModemPresentationSnapshot,
        incomingWaitingCount: Int,
        cfg: ModemConfig,
        onHaptic: ((ModemHapticCue) -> Unit)?,
    ) {
        val now = SystemClock.elapsedRealtime()
        val callPhase = activePacingPhase
        if (callPhase != lastPacingPhase) {
            lastPacingPhase = callPhase
            phaseStartedMs = now
        }
        if (incomingWaitingCount > 0) {
            if (incomingStartedMs == 0L) incomingStartedMs = now
        } else {
            incomingStartedMs = 0L
        }
        if (cfg.hapticsEnabled && onHaptic != null) {
            val prev = lastEmittedPhase
            if (snapshot.phase != prev) {
                when (snapshot.phase) {
                    ModemPhase.OFF_HOOK -> onHaptic(ModemHapticCue.RELAY_CLICK)
                    ModemPhase.CONNECTED -> onHaptic(ModemHapticCue.CARRIER_LOCK)
                    ModemPhase.HANG_UP -> if (prev == ModemPhase.CONNECTED || prev == ModemPhase.NEGOTIATING) {
                        onHaptic(ModemHapticCue.HANG_UP)
                    }
                    ModemPhase.FAILED, ModemPhase.BUSY -> onHaptic(ModemHapticCue.ERROR)
                    else -> Unit
                }
                lastEmittedPhase = snapshot.phase
            }
            if (snapshot.phase == ModemPhase.INCOMING_RING && snapshot.ringPulse && !lastRingPulse) {
                onHaptic(ModemHapticCue.INCOMING_RING)
            }
            lastRingPulse = snapshot.ringPulse
        }
    }
}

internal val LocalModemController = compositionLocalOf<ModemPresentationController?> { null }
