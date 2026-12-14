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

    /** User collapse/expand state for single-screen compact presentation. */
    var expandedSingleScreen by mutableStateOf(false)

    /** Live active call hooks registered by the Connect screen when a call is underway. */
    var activePacingPhase by mutableStateOf<ConnectPacing.Phase?>(null)
    var activeCallStatus by mutableStateOf<BbsDialer.Status?>(null)
    var activeCallTarget by mutableStateOf("")
    var activeAudioPositionProvider: (() -> Long)? = null
    var onSkipPacing: (() -> Unit)? = null
    var onHangUpCall: (() -> Unit)? = null
    var onToggleMuteCallback: ((Boolean) -> Unit)? = null

    /** Monotonic heartbeat frame counter driving 30 Hz LED animation only while active. */
    var frameTickMs by mutableLongStateOf(SystemClock.elapsedRealtime())
        private set

    fun beginSession(): Long {
        sessionId += 1L
        lastPacingPhase = null
        phaseStartedMs = SystemClock.elapsedRealtime()
        lastEmittedPhase = null
        lastRingPulse = false
        return sessionId
    }

    fun currentSessionId(): Long = sessionId

    fun noteHangUp() {
        lastHangUpMs = SystemClock.elapsedRealtime()
        ModemTrafficMeter.clearActivity()
    }

    fun toggleMute() {
        speakerMuted = !speakerMuted
        onToggleMuteCallback?.invoke(speakerMuted)
    }

    fun advanceFrame() {
        frameTickMs = SystemClock.elapsedRealtime()
    }

    /** Evaluates the single authoritative synchronized modem snapshot and emits discrete haptic edges. */
    fun evaluateSnapshot(
        cfg: ModemConfig,
        hostOnline: Boolean,
        autoAnswerEnabled: Boolean,
        incomingWaitingCount: Int,
        connectedGuests: Int,
        onHaptic: ((ModemHapticCue) -> Unit)?,
    ): ModemPresentationSnapshot {
        val now = frameTickMs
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

        val elapsedForPhase = when {
            activeCallStatus != null && callPhase != null && callPhase != ConnectPacing.Phase.DONE -> {
                val audioPos = activeAudioPositionProvider?.invoke() ?: 0L
                val mono = (now - phaseStartedMs).coerceAtLeast(0L)
                if (audioPos > 0L) audioPos else mono
            }
            incomingWaitingCount > 0 -> (now - incomingStartedMs).coerceAtLeast(0L)
            else -> (now - phaseStartedMs).coerceAtLeast(0L)
        }

        val hangUpRecent = (now - lastHangUpMs) in 0L..2_400L && activeCallStatus == null
        val snapshot = ModemChoreography.evaluate(
            pacingPhase = callPhase,
            phaseElapsedMs = elapsedForPhase,
            realCallStatus = activeCallStatus,
            hostOnline = hostOnline,
            autoAnswerEnabled = autoAnswerEnabled,
            incomingWaitingCount = incomingWaitingCount,
            connectedGuests = connectedGuests,
            realTxActive = ModemTrafficMeter.isTxActive(now),
            realRxActive = ModemTrafficMeter.isRxActive(now),
            showRealActivity = cfg.showRealActivity,
            profile = cfg.timingProfile,
            destination = activeCallTarget,
            hangUpRecent = hangUpRecent,
        )

        // Emit discrete haptics strictly on state transitions — NEVER per packet or per negotiation burst!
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
        return snapshot
    }
}

internal val LocalModemController = compositionLocalOf<ModemPresentationController?> { null }
