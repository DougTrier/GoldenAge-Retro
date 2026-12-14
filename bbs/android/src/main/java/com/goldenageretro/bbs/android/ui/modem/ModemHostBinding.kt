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

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.ModemHapticCue
import com.goldenageretro.bbs.ModemPresentationMode
import com.goldenageretro.bbs.ModemTimingProfile
import com.goldenageretro.bbs.ModemTrafficMeter
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.CallSounds
import kotlinx.coroutines.delay

/**
 * Drives the centralized 30 Hz monotonic modem LED heartbeat ONLY while active (dialing, ringing,
 * handshake, incoming call, or live connected TX/RX), and manages foreground-only incoming ring audio
 * ONLY when the incoming-call prompt is rendered on-page ([ownsIncomingRingAudio] == true) so
 * [IncomingRingSmartmodemStrip] never produces overlapping double rings.
 */
@Composable
internal fun ModemLifecycleDriver(
    controller: ModemPresentationController,
    shown: AndroidBbs.View,
    started: Boolean,
    ownsIncomingRingAudio: Boolean,
) {
    val context = LocalContext.current.applicationContext
    val cfg = ModemSettingsStore.rememberConfig()
    val ringPlayer = remember(context) { CallSounds(context) }

    val incomingActive = started && shown.on && shown.waiting.isNotEmpty()
    val ringAudible = ownsIncomingRingAudio && incomingActive && cfg.enabled && cfg.incomingRingEnabled &&
        cfg.soundsEnabled && shown.sounds && !controller.speakerMuted &&
        cfg.timingProfile != ModemTimingProfile.DISABLED

    DisposableEffect(ringPlayer, context) {
        val trimCb = object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                    ModemSprites.evictAll()
                }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                ModemSprites.evictAll()
            }
        }
        context.registerComponentCallbacks(trimCb)
        onDispose {
            context.unregisterComponentCallbacks(trimCb)
            ringPlayer.release()
            ModemSprites.evictAll()
        }
    }
    LaunchedEffect(started, ringAudible, cfg.volume, controller.speakerMuted) {
        ringPlayer.setForeground(started)
        ringPlayer.setVolume(cfg.volume)
        ringPlayer.setMuted(controller.speakerMuted)
        ringPlayer.setIncomingRinging(ringAudible)
    }

    val callStatus = controller.activeCallStatus
    val liveCallActive = callStatus != null && callStatus !in TERMINAL_CALL_STATUSES
    val needsFastTick = started && cfg.enabled && cfg.timingProfile != ModemTimingProfile.DISABLED && (
        liveCallActive ||
            incomingActive ||
            shown.friendsOn > 0 ||
            controller.simulatedRxActive ||
            controller.localAudioPlaybackActive ||
            ModemTrafficMeter.isTxActive() ||
            ModemTrafficMeter.isRxActive()
        )
    LaunchedEffect(needsFastTick, controller.activeCallStatus) {
        if (!needsFastTick) {
            controller.advanceFrame()
            // Clear the 2.4 s "NO CARRIER" hang-up beat automatically once it expires so the modem returns to READY.
            if (controller.hasPendingHangUpBeat()) {
                delay(2_450L)
                controller.advanceFrame()
            }
            return@LaunchedEffect
        }
        while (true) {
            controller.advanceFrame()
            delay(33L)
        }
    }
}

/**
 * Dual-screen Thor / Retroid Pocket Duo / RG DS Command Center Smartmodem renderer.
 * Adapts automatically between full brushed-aluminum housing and compact faceplate by height.
 */
@Composable
internal fun DualScreenSmartmodemPanel(
    controller: ModemPresentationController,
    shown: AndroidBbs.View,
    onOpenConnect: () -> Unit,
    onHaptic: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cfg = ModemSettingsStore.rememberConfig()
    if (!cfg.enabled || cfg.timingProfile == ModemTimingProfile.DISABLED) return
    val hapticDispatch: ((ModemHapticCue) -> Unit)? = onHaptic?.let { cb -> { cue -> cb(cue.name) } }
    val snapshot = controller.evaluateSnapshot(
        cfg = cfg,
        hostOnline = shown.on,
        autoAnswerEnabled = shown.devices.isNotEmpty(),
        incomingWaitingCount = shown.waiting.size,
        connectedGuests = shown.friendsOn,
    )
    LaunchedEffect(snapshot.phase, snapshot.ringPulse, controller.activePacingPhase, shown.waiting.size, cfg.hapticsEnabled) {
        controller.syncAnchorsAndHaptics(snapshot, shown.waiting.size, cfg, hapticDispatch)
    }
    if (cfg.presentation == ModemPresentationMode.CONNECTION_ONLY && !snapshot.activeCall && !snapshot.incomingCall) {
        return
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val tight = maxWidth < 340.dp
        when {
            cfg.presentation == ModemPresentationMode.MINIMAL && !controller.expandedSingleScreen -> MinimalModemPill(
                snapshot = snapshot,
                onExpand = { controller.expandedSingleScreen = true },
            )
            cfg.presentation == ModemPresentationMode.MINIMAL && controller.expandedSingleScreen -> CompactSmartmodemFaceplate(
                snapshot = snapshot,
                muted = controller.speakerMuted,
                onToggleMute = controller::toggleMute,
                onHangUp = controller.onHangUpCall,
                onCollapse = { controller.expandedSingleScreen = false },
            )
            cfg.presentation == ModemPresentationMode.COMPACT || tight -> CompactSmartmodemFaceplate(
                snapshot = snapshot,
                muted = controller.speakerMuted,
                onToggleMute = controller::toggleMute,
                onHangUp = controller.onHangUpCall,
                onCollapse = null,
            )
            else -> FullSmartmodemUnit(
                snapshot = snapshot,
                muted = controller.speakerMuted,
                onToggleMute = controller::toggleMute,
                onConnectOrSkip = controller.onSkipPacing ?: onOpenConnect,
                onHangUp = controller.onHangUpCall,
                compactHeight = false,
            )
        }
    }
}

/**
 * Single-screen responsive Smartmodem overlay for Flip 2, RG556, S25, and compact displays.
 * Shows compact 7-LED faceplate during dialing/ringing/handshake/incoming call, then collapses cleanly
 * to a slim expandable 1-line pill once connected so zero permanent BBS screen space is lost.
 */
@Composable
internal fun SingleScreenSmartmodemSlot(
    controller: ModemPresentationController,
    shown: AndroidBbs.View,
    onHaptic: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cfg = ModemSettingsStore.rememberConfig()
    if (!cfg.enabled || cfg.timingProfile == ModemTimingProfile.DISABLED) return
    val hapticDispatch: ((ModemHapticCue) -> Unit)? = onHaptic?.let { cb -> { cue -> cb(cue.name) } }
    val snapshot = controller.evaluateSnapshot(
        cfg = cfg,
        hostOnline = shown.on,
        autoAnswerEnabled = shown.devices.isNotEmpty(),
        incomingWaitingCount = shown.waiting.size,
        connectedGuests = shown.friendsOn,
    )
    LaunchedEffect(snapshot.phase, snapshot.ringPulse, controller.activePacingPhase, shown.waiting.size, cfg.hapticsEnabled) {
        controller.syncAnchorsAndHaptics(snapshot, shown.waiting.size, cfg, hapticDispatch)
    }
    val inTransientHandshake = snapshot.activeCall && !snapshot.connected
    val wantsExpanded = when (cfg.presentation) {
        ModemPresentationMode.MINIMAL -> controller.expandedSingleScreen
        ModemPresentationMode.FULL, ModemPresentationMode.COMPACT -> !controller.collapsedSingleScreen
        else -> !controller.collapsedSingleScreen && (
            inTransientHandshake || snapshot.incomingCall || controller.expandedSingleScreen
            )
    }

    when {
        !snapshot.activeCall && !snapshot.incomingCall && !snapshot.connected &&
            cfg.presentation != ModemPresentationMode.FULL && cfg.presentation != ModemPresentationMode.COMPACT -> return
        snapshot.connected && !cfg.showWhileConnected -> return
        wantsExpanded && (!snapshot.connected || !cfg.autoHideSingleScreen || controller.expandedSingleScreen) -> {
            CompactSmartmodemFaceplate(
                snapshot = snapshot,
                muted = controller.speakerMuted,
                onToggleMute = controller::toggleMute,
                onHangUp = controller.onHangUpCall,
                onCollapse = {
                    controller.expandedSingleScreen = false
                    controller.collapsedSingleScreen = true
                },
                modifier = modifier,
            )
        }
        snapshot.connected || snapshot.activeCall || snapshot.incomingCall ||
            cfg.presentation == ModemPresentationMode.FULL ||
            cfg.presentation == ModemPresentationMode.COMPACT -> {
            MinimalModemPill(
                snapshot = snapshot,
                onExpand = {
                    controller.collapsedSingleScreen = false
                    controller.expandedSingleScreen = true
                },
                modifier = modifier,
            )
        }
    }
}

private val TERMINAL_CALL_STATUSES = setOf(
    BbsDialer.Status.NOT_FOUND,
    BbsDialer.Status.FULL,
    BbsDialer.Status.DECLINED,
    BbsDialer.Status.UNAVAILABLE,
    BbsDialer.Status.NOT_THE_SAME_BBS,
    BbsDialer.Status.ENDED,
)

/**
 * Synchronized incoming-call Smartmodem faceplate + foreground ring audio for the global
 * IncomingCallPrompt overlay. Non-focusable so initial controller focus stays on the caller card (INV-920).
 */
@Composable
internal fun IncomingRingSmartmodemStrip(
    callerCount: Int,
    started: Boolean,
    soundsAllowed: Boolean,
    onHaptic: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val cfg = ModemSettingsStore.rememberConfig()
    if (!cfg.enabled || cfg.timingProfile == ModemTimingProfile.DISABLED) return
    val controller = remember { ModemPresentationController() }
    val ringPlayer = remember(context) { CallSounds(context) }

    val audible = started && callerCount > 0 && cfg.incomingRingEnabled &&
        cfg.soundsEnabled && soundsAllowed && !controller.speakerMuted

    DisposableEffect(ringPlayer, context) {
        val trimCb = object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                    ModemSprites.evictAll()
                }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                ModemSprites.evictAll()
            }
        }
        context.registerComponentCallbacks(trimCb)
        onDispose {
            context.unregisterComponentCallbacks(trimCb)
            ringPlayer.release()
            ModemSprites.evictAll()
        }
    }
    LaunchedEffect(started, audible, cfg.volume, controller.speakerMuted) {
        ringPlayer.setForeground(started)
        ringPlayer.setVolume(cfg.volume)
        ringPlayer.setMuted(controller.speakerMuted)
        ringPlayer.setIncomingRinging(audible)
    }
    LaunchedEffect(started, callerCount) {
        if (!started || callerCount <= 0) return@LaunchedEffect
        while (true) {
            controller.advanceFrame()
            delay(33L)
        }
    }

    val hapticDispatch: ((ModemHapticCue) -> Unit)? = onHaptic?.let { cb -> { cue -> cb(cue.name) } }
    val snapshot = controller.evaluateSnapshot(
        cfg = cfg,
        hostOnline = true,
        autoAnswerEnabled = false,
        incomingWaitingCount = callerCount,
        connectedGuests = 0,
    )
    LaunchedEffect(snapshot.phase, snapshot.ringPulse, callerCount, cfg.hapticsEnabled) {
        controller.syncAnchorsAndHaptics(snapshot, callerCount, cfg, hapticDispatch)
    }
    CompactSmartmodemFaceplate(
        snapshot = snapshot,
        muted = controller.speakerMuted,
        onToggleMute = controller::toggleMute,
        onHangUp = null,
        onCollapse = null,
        modifier = modifier,
    )
}
