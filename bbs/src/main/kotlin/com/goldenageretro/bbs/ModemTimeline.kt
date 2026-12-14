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

package com.goldenageretro.bbs

/** Authoritative presentation phase for the synchronized vintage Hayes Smartmodem. */
enum class ModemPhase {
    STANDBY,
    OFF_HOOK,
    DIALING,
    RINGING,
    INCOMING_RING,
    REMOTE_ANSWER,
    NEGOTIATING,
    AUTHENTICATING,
    CONNECTED,
    BUSY,
    HANG_UP,
    FAILED,
}

/** Configurable nostalgic connection timing profile. */
enum class ModemTimingProfile(val storageKey: String) {
    AUTHENTIC("authentic"),
    REDUCED("reduced"),
    INSTANT("instant"),
    DISABLED("disabled"),
    ;

    fun next(): ModemTimingProfile = when (this) {
        AUTHENTIC -> REDUCED
        REDUCED -> INSTANT
        INSTANT -> DISABLED
        DISABLED -> AUTHENTIC
    }

    companion object {
        fun fromStorage(raw: String?): ModemTimingProfile =
            entries.firstOrNull { it.storageKey == raw } ?: AUTHENTIC
    }
}

/** Responsive visual presentation mode for the modem unit. */
enum class ModemPresentationMode(val storageKey: String) {
    AUTO("auto"),
    FULL("full"),
    COMPACT("compact"),
    CONNECTION_ONLY("connection_only"),
    MINIMAL("minimal"),
    ;

    fun next(): ModemPresentationMode = when (this) {
        AUTO -> FULL
        FULL -> COMPACT
        COMPACT -> CONNECTION_ONLY
        CONNECTION_ONLY -> MINIMAL
        MINIMAL -> AUTO
    }

    companion object {
        fun fromStorage(raw: String?): ModemPresentationMode =
            entries.firstOrNull { it.storageKey == raw } ?: AUTO
    }
}

/** Discrete haptic cues emitted only at meaningful electromechanical modem events. */
enum class ModemHapticCue {
    RELAY_CLICK,
    INCOMING_RING,
    CARRIER_LOCK,
    HANG_UP,
    ERROR,
}

/** Exact state of the seven iconic Hayes Smartmodem front-panel red LEDs. */
data class ModemLedState(
    val aa: Boolean = false,
    val cd: Boolean = false,
    val oh: Boolean = false,
    val rd: Boolean = false,
    val sd: Boolean = false,
    val tr: Boolean = false,
    val mr: Boolean = false,
)

/** Unified presentation snapshot consumed by both Thor Command Center and single-screen BBS UI. */
data class ModemPresentationSnapshot(
    val phase: ModemPhase,
    val statusText: String,
    val detailText: String,
    val leds: ModemLedState,
    val ringPulse: Boolean = false,
    val activeCall: Boolean = false,
    val incomingCall: Boolean = false,
    val connected: Boolean = false,
)

/**
 * Pure, deterministic, audio-synchronized modem choreography derived from the actual measured
 * waveforms of `bbs_dial.ogg` (3,150 ms), `BbsSounds.ringback` (6,000 ms), `bbs_handshake.ogg`
 * (20,220 ms), and `BbsSounds.handshake` (5,710 ms).
 *
 * Critical invariant: Carrier Detect (`cd`) NEVER illuminates unless authoritative network state
 * confirms an established connection AND presentation has reached carrier lock.
 */
object ModemChoreography {

    /** Exact measured DTMF digit intervals (ms) in `bbs_dial.ogg` (11 digits across 900..3030 ms). */
    private val DIAL_DTMF_WINDOWS: List<LongRange> = listOf(
        900L..1020L,
        1100L..1225L,
        1300L..1425L,
        1500L..1625L,
        1700L..1825L,
        1900L..2025L,
        2100L..2225L,
        2300L..2425L,
        2500L..2625L,
        2700L..2825L,
        2900L..3030L,
    )

    const val AUTHENTIC_DIAL_MS = 3_150L
    const val AUTHENTIC_HANDSHAKE_MS = 20_220L
    const val REDUCED_DIAL_MS = 1_400L
    const val REDUCED_HANDSHAKE_MS = 5_710L
    const val RINGBACK_CYCLE_MS = 6_000L
    const val RINGBACK_ON_MS = 2_000L
    const val INCOMING_RING_CYCLE_MS = 5_000L
    const val INCOMING_RING_ON_MS = 1_600L

    fun dialDurationMs(profile: ModemTimingProfile): Long = when (profile) {
        ModemTimingProfile.AUTHENTIC -> AUTHENTIC_DIAL_MS
        ModemTimingProfile.REDUCED -> REDUCED_DIAL_MS
        ModemTimingProfile.INSTANT, ModemTimingProfile.DISABLED -> 0L
    }

    fun handshakeDurationMs(profile: ModemTimingProfile): Long = when (profile) {
        ModemTimingProfile.AUTHENTIC -> AUTHENTIC_HANDSHAKE_MS
        ModemTimingProfile.REDUCED -> REDUCED_HANDSHAKE_MS
        ModemTimingProfile.INSTANT, ModemTimingProfile.DISABLED -> 0L
    }

    /** Evaluates the synchronized Hayes Smartmodem state for the current audio/monotonic timestamp. */
    fun evaluate(
        pacingPhase: ConnectPacing.Phase?,
        phaseElapsedMs: Long,
        realCallStatus: BbsDialer.Status?,
        hostOnline: Boolean,
        autoAnswerEnabled: Boolean,
        incomingWaitingCount: Int,
        connectedGuests: Int,
        realTxActive: Boolean,
        realRxActive: Boolean,
        showRealActivity: Boolean,
        profile: ModemTimingProfile,
        destination: String = "",
        hangUpRecent: Boolean = false,
        localAudioRxActive: Boolean = false,
    ): ModemPresentationSnapshot {
        val elapsed = phaseElapsedMs.coerceAtLeast(0L)
        val mr = hostOnline || realCallStatus != null
        val tr = true
        val aa = hostOnline && autoAnswerEnabled
        val tx = showRealActivity && realTxActive
        val rx = showRealActivity && realRxActive

        // 1. Outgoing call active (or pacing in progress)
        if (realCallStatus != null) {
            return evaluateOutgoing(
                pacingPhase = pacingPhase,
                elapsedMs = elapsed,
                realStatus = realCallStatus,
                aa = aa,
                tr = tr,
                mr = true,
                tx = tx,
                rx = rx,
                profile = profile,
                destination = destination,
                localAudioRxActive = localAudioRxActive,
            )
        }

        // 2. Incoming call waiting for SYSOP approval (synchronized to 1.6s on / 3.4s off ring cadence)
        if (hostOnline && incomingWaitingCount > 0) {
            val cyclePos = elapsed % INCOMING_RING_CYCLE_MS
            val ringOn = cyclePos < INCOMING_RING_ON_MS
            val detail = if (incomingWaitingCount == 1) "INCOMING CALLER" else "$incomingWaitingCount INCOMING CALLS"
            return ModemPresentationSnapshot(
                phase = ModemPhase.INCOMING_RING,
                statusText = if (ringOn) "RING... RING..." else "INCOMING CALL",
                detailText = detail,
                leds = ModemLedState(
                    aa = aa || ringOn,
                    cd = false,
                    oh = false,
                    rd = ringOn && ((cyclePos / 120L) % 2L == 0L),
                    sd = false,
                    tr = tr,
                    mr = true,
                ),
                ringPulse = ringOn,
                activeCall = false,
                incomingCall = true,
                connected = false,
            )
        }

        // 3. Host actively serving connected guest(s)
        if (hostOnline && connectedGuests > 0) {
            val detail = if (connectedGuests == 1) "1 FRIEND ONLINE" else "$connectedGuests FRIENDS ONLINE"
            return ModemPresentationSnapshot(
                phase = ModemPhase.CONNECTED,
                statusText = "CONNECTED",
                detailText = detail,
                leds = ModemLedState(
                    aa = aa,
                    cd = true,
                    oh = true,
                    rd = rx,
                    sd = tx,
                    tr = tr,
                    mr = true,
                ),
                activeCall = true,
                connected = true,
            )
        }

        // 4. Recent hang-up / carrier drop visual beat
        if (hangUpRecent) {
            return ModemPresentationSnapshot(
                phase = ModemPhase.HANG_UP,
                statusText = "NO CARRIER",
                detailText = if (hostOnline) "MODEM READY" else "LINE IDLE",
                leds = ModemLedState(aa = aa, cd = false, oh = false, rd = false, sd = false, tr = tr, mr = hostOnline),
            )
        }

        // 5. Idle Standby
        return ModemPresentationSnapshot(
            phase = ModemPhase.STANDBY,
            statusText = if (hostOnline) "MODEM READY" else "STANDBY",
            detailText = if (hostOnline) "LISTENING FOR CALLS" else "BBS OFF",
            leds = ModemLedState(aa = aa, cd = false, oh = false, rd = false, sd = false, tr = tr, mr = hostOnline),
        )
    }

    private fun evaluateOutgoing(
        pacingPhase: ConnectPacing.Phase?,
        elapsedMs: Long,
        realStatus: BbsDialer.Status,
        aa: Boolean,
        tr: Boolean,
        mr: Boolean,
        tx: Boolean,
        rx: Boolean,
        profile: ModemTimingProfile,
        destination: String,
        localAudioRxActive: Boolean = false,
    ): ModemPresentationSnapshot {
        val target = destination.ifBlank { "REMOTE BBS" }
        val isRealConnected = realStatus == BbsDialer.Status.CONNECTED
        val isRealFailed = realStatus in setOf(
            BbsDialer.Status.NOT_FOUND,
            BbsDialer.Status.FULL,
            BbsDialer.Status.DECLINED,
            BbsDialer.Status.UNAVAILABLE,
            BbsDialer.Status.NOT_THE_SAME_BBS,
            BbsDialer.Status.ENDED,
        )

        // Instant or Disabled mode bypasses simulated pacing and shows truthful live network status
        val effectivePhase = if (profile == ModemTimingProfile.INSTANT || profile == ModemTimingProfile.DISABLED) {
            ConnectPacing.Phase.DONE
        } else {
            pacingPhase ?: ConnectPacing.Phase.DONE
        }

        return when (effectivePhase) {
            ConnectPacing.Phase.DIALING -> {
                val offHookOnly = elapsedMs < 145L
                val dialToneOnly = elapsedMs in 145L..895L
                val dtmfLit = if (profile == ModemTimingProfile.REDUCED) {
                    elapsedMs >= 350L && ((elapsedMs - 350L) % 160L) < 95L
                } else {
                    DIAL_DTMF_WINDOWS.any { elapsedMs in it }
                }
                val phase = if (offHookOnly || dialToneOnly) ModemPhase.OFF_HOOK else ModemPhase.DIALING
                val status = when {
                    offHookOnly -> "OFF HOOK"
                    dialToneOnly -> "DIAL TONE"
                    else -> "DIALING..."
                }
                ModemPresentationSnapshot(
                    phase = phase,
                    statusText = status,
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = dtmfLit, tr = tr, mr = mr),
                    activeCall = true,
                )
            }

            ConnectPacing.Phase.RINGING -> {
                val cyclePos = elapsedMs % RINGBACK_CYCLE_MS
                val ringOn = cyclePos < RINGBACK_ON_MS
                ModemPresentationSnapshot(
                    phase = ModemPhase.RINGING,
                    statusText = if (ringOn) "RINGING..." else "WAITING...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
                    ringPulse = ringOn,
                    activeCall = true,
                )
            }

            ConnectPacing.Phase.HANDSHAKE -> {
                if (isRealFailed) {
                    failureSnapshot(realStatus, target, aa, tr, mr)
                } else {
                    evaluateHandshake(elapsedMs, isRealConnected, profile, target, aa, tr, mr)
                }
            }

            ConnectPacing.Phase.BUSY -> {
                val busyPulse = (elapsedMs % 1_000L) < 500L
                ModemPresentationSnapshot(
                    phase = ModemPhase.BUSY,
                    statusText = "BUSY",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = busyPulse, sd = false, tr = tr, mr = mr),
                    activeCall = true,
                )
            }

            ConnectPacing.Phase.DONE -> {
                when {
                    isRealConnected -> ModemPresentationSnapshot(
                        phase = ModemPhase.CONNECTED,
                        statusText = "CONNECTED",
                        detailText = target,
                        leds = ModemLedState(aa = aa, cd = true, oh = true, rd = rx, sd = tx, tr = tr, mr = mr),
                        activeCall = true,
                        connected = true,
                    )
                    isRealFailed -> failureSnapshot(realStatus, target, aa, tr, mr)
                    realStatus == BbsDialer.Status.WAITING -> ModemPresentationSnapshot(
                        phase = ModemPhase.RINGING,
                        statusText = "WAITING FOR SYSOP...",
                        detailText = target,
                        leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
                        activeCall = true,
                    )
                    localAudioRxActive -> ModemPresentationSnapshot(
                        // Local voice playback (e.g. Abuse Hotline): OH steady, RD tracks live audio envelope,
                        // SD dark, and CD strictly false so local audio never fakes an authenticated peer carrier.
                        phase = ModemPhase.NEGOTIATING,
                        statusText = "RECEIVING MESSAGE...",
                        detailText = target,
                        leds = ModemLedState(aa = aa, cd = false, oh = true, rd = rx, sd = false, tr = tr, mr = mr),
                        activeCall = true,
                    )
                    else -> ModemPresentationSnapshot(
                        phase = ModemPhase.AUTHENTICATING,
                        statusText = "AUTHENTICATING...",
                        detailText = target,
                        leds = ModemLedState(
                            aa = aa, cd = false, oh = true,
                            rd = (elapsedMs / 180L) % 2L == 0L,
                            sd = (elapsedMs / 180L) % 2L == 1L,
                            tr = tr, mr = mr,
                        ),
                        activeCall = true,
                    )
                }
            }
        }
    }

    /** Exact waveform-authored LED choreography for `bbs_handshake.ogg` (20,220 ms) and `BbsSounds.handshake()` (5,710 ms). */
    private fun evaluateHandshake(
        elapsedMs: Long,
        realConnected: Boolean,
        profile: ModemTimingProfile,
        target: String,
        aa: Boolean,
        tr: Boolean,
        mr: Boolean,
    ): ModemPresentationSnapshot = if (profile == ModemTimingProfile.REDUCED) {
        evaluateReducedHandshake(elapsedMs, realConnected, target, aa, tr, mr)
    } else {
        evaluateAuthenticHandshake(elapsedMs, realConnected, target, aa, tr, mr)
    }

    private fun evaluateReducedHandshake(
        elapsedMs: Long,
        realConnected: Boolean,
        target: String,
        aa: Boolean,
        tr: Boolean,
        mr: Boolean,
    ): ModemPresentationSnapshot = when {
        elapsedMs < 2_700L -> {
            // V.8 ANSam 2100 Hz with 450 ms phase reversals
            val revDip = (elapsedMs % 450L) < 40L
            ModemPresentationSnapshot(
                phase = ModemPhase.REMOTE_ANSWER,
                statusText = "REMOTE MODEM ANSWERED",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = !revDip, sd = false, tr = tr, mr = mr),
                activeCall = true,
            )
        }
        elapsedMs < 2_850L -> ModemPresentationSnapshot(
            phase = ModemPhase.NEGOTIATING,
            statusText = "NEGOTIATING...",
            detailText = target,
            leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
            activeCall = true,
        )
        elapsedMs < 4_110L -> {
            val step = (elapsedMs - 2_850L)
            val sdOn = step in 0L..400L || step in 960L..1260L
            val rdOn = step in 480L..880L
            ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = rdOn, sd = sdOn, tr = tr, mr = mr),
                activeCall = true,
            )
        }
        elapsedMs < 4_210L -> ModemPresentationSnapshot(
            phase = ModemPhase.NEGOTIATING,
            statusText = "NEGOTIATING...",
            detailText = target,
            leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
            activeCall = true,
        )
        elapsedMs < 5_450L -> {
            val pulse = (elapsedMs / 75L) % 2L == 0L
            ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "TRAINING CARRIER...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = true, sd = pulse, tr = tr, mr = mr),
                activeCall = true,
            )
        }
        else -> ModemPresentationSnapshot(
            phase = if (realConnected) ModemPhase.CONNECTED else ModemPhase.AUTHENTICATING,
            statusText = if (realConnected) "CONNECTED" else "AUTHENTICATING...",
            detailText = target,
            leds = ModemLedState(aa = aa, cd = realConnected, oh = true, rd = false, sd = false, tr = tr, mr = mr),
            activeCall = true,
            connected = realConnected,
        )
    }

    private fun evaluateAuthenticHandshake(
        elapsedMs: Long,
        realConnected: Boolean,
        target: String,
        aa: Boolean,
        tr: Boolean,
        mr: Boolean,
    ): ModemPresentationSnapshot = when {
            elapsedMs < 700L -> ModemPresentationSnapshot(
                phase = ModemPhase.REMOTE_ANSWER,
                statusText = "REMOTE MODEM ANSWERED",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = true, sd = false, tr = tr, mr = mr),
                activeCall = true,
            )
            elapsedMs < 1_450L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = true, tr = tr, mr = mr),
                activeCall = true,
            )
            elapsedMs < 1_650L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
                activeCall = true,
            )
            elapsedMs < 2_400L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = true, sd = false, tr = tr, mr = mr),
                activeCall = true,
            )
            elapsedMs < 2_680L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = true, tr = tr, mr = mr),
                activeCall = true,
            )
            // Exact 1,000 ms silent negotiation turnaround pause in bbs_handshake.ogg (2680..3680 ms)
            elapsedMs < 3_680L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "NEGOTIATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = false, sd = false, tr = tr, mr = mr),
                activeCall = true,
            )
            // 2100 Hz ANSam echo-canceller disable tone (3680..5650 ms)
            elapsedMs < 5_650L -> {
                val revDip = ((elapsedMs - 3_680L) % 450L) < 40L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "NEGOTIATING...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = !revDip, sd = false, tr = tr, mr = mr),
                    activeCall = true,
                )
            }
            // V.34 INFO0 / line-probing chirps (5650..7200 ms)
            elapsedMs < 7_200L -> {
                val flip = ((elapsedMs - 5_650L) / 140L) % 2L == 0L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "NEGOTIATING...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = flip, sd = !flip, tr = tr, mr = mr),
                    activeCall = true,
                )
            }
            // Iconic bong-bong L1/L2 probing bursts (7200..8450 ms)
            elapsedMs < 8_450L -> {
                val slot = ((elapsedMs - 7_200L) / 110L) % 3L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "LINE PROBING...",
                    detailText = target,
                    leds = ModemLedState(
                        aa = aa, cd = false, oh = true,
                        rd = slot != 1L,
                        sd = slot != 0L,
                        tr = tr, mr = mr,
                    ),
                    activeCall = true,
                )
            }
            // High-band equalizer training hiss (8450..10900 ms)
            elapsedMs < 10_900L -> {
                val flutter = (elapsedMs / 65L) % 2L == 0L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "TRAINING CARRIER...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = true, sd = flutter, tr = tr, mr = mr),
                    activeCall = true,
                )
            }
            // Mid-band equalizer training (10900..15150 ms)
            elapsedMs < 15_150L -> {
                val flutter = (elapsedMs / 90L) % 3L != 0L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "TRAINING CARRIER...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = flutter, sd = !flutter, tr = tr, mr = mr),
                    activeCall = true,
                )
            }
            // Rate renegotiation MP sequence (15150..17400 ms)
            elapsedMs < 17_400L -> {
                val flip = (elapsedMs / 120L) % 2L == 0L
                ModemPresentationSnapshot(
                    phase = ModemPhase.NEGOTIATING,
                    statusText = "RATE NEGOTIATION...",
                    detailText = target,
                    leds = ModemLedState(aa = aa, cd = false, oh = true, rd = !flip, sd = flip, tr = tr, mr = mr),
                    activeCall = true,
                )
            }
            // Final full-duplex carrier lock training (17400..19800 ms)
            elapsedMs < 19_800L -> ModemPresentationSnapshot(
                phase = ModemPhase.NEGOTIATING,
                statusText = "LOCKING CARRIER...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = false, oh = true, rd = true, sd = true, tr = tr, mr = mr),
                activeCall = true,
            )
            // Carrier establishment cue (19800..20220 ms): CD ONLY when real network is CONNECTED!
            else -> ModemPresentationSnapshot(
                phase = if (realConnected) ModemPhase.CONNECTED else ModemPhase.AUTHENTICATING,
                statusText = if (realConnected) "CONNECTED" else "AUTHENTICATING...",
                detailText = target,
                leds = ModemLedState(aa = aa, cd = realConnected, oh = true, rd = false, sd = false, tr = tr, mr = mr),
                activeCall = true,
                connected = realConnected,
            )
        }

    private fun failureSnapshot(
        status: BbsDialer.Status,
        target: String,
        aa: Boolean,
        tr: Boolean,
        mr: Boolean,
    ): ModemPresentationSnapshot {
        val text = when (status) {
            BbsDialer.Status.NOT_FOUND -> "NO ANSWER"
            BbsDialer.Status.FULL -> "LINE BUSY"
            BbsDialer.Status.DECLINED -> "CALL DECLINED"
            BbsDialer.Status.NOT_THE_SAME_BBS -> "KEY MISMATCH"
            BbsDialer.Status.ENDED -> "NO CARRIER"
            else -> "NO CARRIER"
        }
        return ModemPresentationSnapshot(
            phase = if (status == BbsDialer.Status.ENDED) ModemPhase.HANG_UP else ModemPhase.FAILED,
            statusText = text,
            detailText = target,
            leds = ModemLedState(aa = aa, cd = false, oh = false, rd = false, sd = false, tr = tr, mr = mr),
            activeCall = false,
            connected = false,
        )
    }
}
