/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.R
import kotlin.math.roundToInt

/**
 * Pure-Kotlin accessible control descriptor matching one drawn hardware control on The Hop CD or Cassette deck
 * (`INV-HOP-A11Y-001`, Astra R07).
 *
 * All spoken labels and states resolve through translatable Android string resources (`labelRes`, `stateRes`)
 * while retaining deterministic plain-text summaries (`label`, `stateText`) for JVM unit-test verification.
 */
internal data class HopAccessibleDeckControl(
    val id: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val stateRes: Int,
    val stateArg: String? = null,
    val label: String,
    val stateText: String,
    val enabled: Boolean,
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float,
)

/** Builds deterministic accessible control models with live mechanical interlocks for CD and Cassette decks. */
internal object HopDeckAccessibilitySpecs {
    const val CD_PLAY = "hop_cd_play"
    const val CD_PAUSE = "hop_cd_pause"
    const val CD_STOP = "hop_cd_stop"
    const val CD_PREV = "hop_cd_prev"
    const val CD_NEXT = "hop_cd_next"
    const val CD_EJECT = "hop_cd_eject"
    const val CD_HOLD = "hop_cd_hold"

    const val TAPE_PLAY = "hop_tape_play"
    const val TAPE_PAUSE = "hop_tape_pause"
    const val TAPE_STOP = "hop_tape_stop"
    const val TAPE_REWIND = "hop_tape_rewind"
    const val TAPE_FAST_FORWARD = "hop_tape_ff"
    const val TAPE_EJECT = "hop_tape_eject"
    const val TAPE_FLIP = "hop_tape_flip"
    const val TAPE_COUNTER_RESET = "hop_tape_counter_reset"

    fun cdControls(machine: HopCdMachine, livePlaying: Boolean): List<HopAccessibleDeckControl> {
        val hold = machine.holdLocked
        val lidClosed = machine.lidState == HopCdLidState.CLOSED_LATCHED
        val seated = machine.discOwner == HopCdDiscOwner.SEATED_IN_PLAYER
        val canTransport = !hold && lidClosed && seated && !machine.isLoadingDisc
        val canPause = canTransport && (livePlaying || machine.pausedLatched)
        val lidOpenish = machine.lidState == HopCdLidState.OPEN || machine.lidState == HopCdLidState.OPENING
        val lidLabelRes = if (lidOpenish) R.string.hop_a11y_cd_close_lid else R.string.hop_a11y_cd_open_lid
        val lidLabel = if (lidOpenish) "Close CD Lid" else "Open CD Lid / Eject"
        val (lidStateRes, lidStateText) = when (machine.lidState) {
            HopCdLidState.OPEN, HopCdLidState.OPENING -> R.string.hop_a11y_state_lid_open to "Lid Open"
            HopCdLidState.CLOSING -> R.string.hop_a11y_state_closing to "Closing"
            HopCdLidState.UNLATCHING -> R.string.hop_a11y_state_unlatching to "Unlatching"
            HopCdLidState.CLOSED_LATCHED -> R.string.hop_a11y_state_lid_closed to "Lid Closed"
        }
        val (lockRes, lockText) = when {
            hold -> R.string.hop_a11y_state_locked_hold to "Locked by Hold switch"
            !lidClosed -> R.string.hop_a11y_state_lid_open to "Lid Open"
            !seated -> R.string.hop_a11y_state_no_disc to "No disc seated"
            machine.isLoadingDisc -> R.string.hop_a11y_state_loading_disc to "Loading disc"
            else -> R.string.hop_a11y_state_ready to "Ready"
        }
        return listOf(
            HopAccessibleDeckControl(
                id = CD_PLAY,
                labelRes = R.string.hop_a11y_cd_play,
                stateRes = if (livePlaying) R.string.hop_a11y_state_playing else if (canTransport) R.string.hop_a11y_state_stopped else lockRes,
                label = "CD Play",
                stateText = if (livePlaying) "Playing" else if (canTransport) "Stopped" else lockText,
                enabled = canTransport,
                leftNorm = 0.450f,
                topNorm = 0.790f,
                rightNorm = 0.541f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_PAUSE,
                labelRes = R.string.hop_a11y_cd_pause,
                stateRes = if (machine.pausedLatched) R.string.hop_a11y_state_paused else if (canPause) R.string.hop_a11y_state_ready_pause else lockRes,
                label = "CD Pause",
                stateText = if (machine.pausedLatched) "Paused" else if (canPause) "Ready to pause" else lockText,
                enabled = canPause,
                leftNorm = 0.541f,
                topNorm = 0.790f,
                rightNorm = 0.624f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_STOP,
                labelRes = R.string.hop_a11y_cd_stop,
                stateRes = if (!livePlaying && !machine.pausedLatched && lidClosed) R.string.hop_a11y_state_stopped else if (canTransport) R.string.hop_a11y_state_active else lockRes,
                label = "CD Stop",
                stateText = if (!livePlaying && !machine.pausedLatched && lidClosed) "Stopped" else if (canTransport) "Active" else lockText,
                enabled = !hold,
                leftNorm = 0.624f,
                topNorm = 0.790f,
                rightNorm = 0.707f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_PREV,
                labelRes = R.string.hop_a11y_cd_prev,
                stateRes = if (canTransport) R.string.hop_a11y_state_ready else lockRes,
                label = "CD Previous Track",
                stateText = if (canTransport) "Ready" else lockText,
                enabled = canTransport,
                leftNorm = 0.707f,
                topNorm = 0.790f,
                rightNorm = 0.785f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_NEXT,
                labelRes = R.string.hop_a11y_cd_next,
                stateRes = if (canTransport) R.string.hop_a11y_state_ready else lockRes,
                label = "CD Next Track",
                stateText = if (canTransport) "Ready" else lockText,
                enabled = canTransport,
                leftNorm = 0.785f,
                topNorm = 0.790f,
                rightNorm = 0.862f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_EJECT,
                labelRes = lidLabelRes,
                stateRes = if (hold) R.string.hop_a11y_state_locked_hold else lidStateRes,
                label = lidLabel,
                stateText = if (hold) "Locked by Hold switch" else lidStateText,
                enabled = !hold,
                leftNorm = 0.862f,
                topNorm = 0.790f,
                rightNorm = 0.965f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = CD_HOLD,
                labelRes = R.string.hop_a11y_cd_hold,
                stateRes = if (hold) R.string.hop_a11y_state_hold_on else R.string.hop_a11y_state_hold_off,
                label = "CD Hold Switch",
                stateText = if (hold) "Hold On" else "Hold Off",
                enabled = true,
                leftNorm = 0.055f,
                topNorm = 0.665f,
                rightNorm = 0.195f,
                bottomNorm = 0.805f,
            ),
        )
    }

    fun tapeControls(machine: HopTapeMachine, livePlaying: Boolean): List<HopAccessibleDeckControl> {
        val doorClosed = machine.doorState == HopTapeDoorState.CLOSED_LATCHED
        val doorOpen = machine.doorState == HopTapeDoorState.OPEN
        val seated = machine.tapeOwner == HopTapeOwner.SEATED
        val busy = machine.isFlipping || machine.isLoadingCassette
        val canTransport = doorClosed && seated && !busy
        val (lockRes, lockText) = when {
            busy -> R.string.hop_a11y_state_busy to "Mechanism busy"
            !doorClosed -> R.string.hop_a11y_state_door_open to "Door Open"
            !seated -> R.string.hop_a11y_state_no_tape to "No cassette seated"
            else -> R.string.hop_a11y_state_ready to "Ready"
        }
        val doorOpenish = doorOpen || machine.doorState == HopTapeDoorState.OPENING
        val doorLabelRes = if (doorOpenish) R.string.hop_a11y_tape_close_door else R.string.hop_a11y_tape_open_door
        val doorLabel = if (doorOpenish) "Close Cassette Door" else "Open Cassette Door / Eject"
        val (doorStateRes, doorStateText) = when (machine.doorState) {
            HopTapeDoorState.OPEN, HopTapeDoorState.OPENING -> R.string.hop_a11y_state_door_open to "Door Open"
            HopTapeDoorState.CLOSING -> R.string.hop_a11y_state_closing to "Closing"
            HopTapeDoorState.CLOSED_LATCHED -> R.string.hop_a11y_state_door_closed to "Door Closed"
        }
        val sideDesc = if (machine.activeSide == HopTapeSide.SIDE_B) "Side B" else "Side A"
        val playing = livePlaying || machine.transport == HopTapeTransport.PLAYING
        val flipReady = doorOpen && seated && !busy
        val canPauseTape = canTransport &&
            (machine.transport == HopTapeTransport.PLAYING || machine.transport == HopTapeTransport.PAUSED)
        return listOf(
            HopAccessibleDeckControl(
                id = TAPE_PLAY,
                labelRes = R.string.hop_a11y_tape_play,
                stateRes = if (playing) R.string.hop_a11y_state_playing_side else if (canTransport) R.string.hop_a11y_state_stopped else lockRes,
                stateArg = if (playing) sideDesc else null,
                label = "Cassette Play",
                stateText = if (playing) "Playing ($sideDesc)" else if (canTransport) "Stopped" else lockText,
                enabled = canTransport,
                leftNorm = 0.190f,
                topNorm = 0.760f,
                rightNorm = 0.288f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_PAUSE,
                labelRes = R.string.hop_a11y_tape_pause,
                stateRes = when {
                    machine.transport == HopTapeTransport.PAUSED -> R.string.hop_a11y_state_paused
                    canPauseTape -> R.string.hop_a11y_state_ready
                    else -> lockRes
                },
                label = "Cassette Pause",
                stateText = when {
                    machine.transport == HopTapeTransport.PAUSED -> "Paused"
                    canPauseTape -> "Ready"
                    else -> lockText
                },
                enabled = canPauseTape,
                leftNorm = 0.288f,
                topNorm = 0.760f,
                rightNorm = 0.384f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_STOP,
                labelRes = R.string.hop_a11y_tape_stop,
                stateRes = when {
                    machine.transport == HopTapeTransport.STOPPED -> R.string.hop_a11y_state_stopped
                    canTransport -> R.string.hop_a11y_state_active
                    else -> lockRes
                },
                label = "Cassette Stop",
                stateText = when {
                    machine.transport == HopTapeTransport.STOPPED -> "Stopped"
                    canTransport -> "Active"
                    else -> lockText
                },
                enabled = canTransport,
                leftNorm = 0.384f,
                topNorm = 0.760f,
                rightNorm = 0.480f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_REWIND,
                labelRes = R.string.hop_a11y_tape_rew,
                stateRes = if (machine.transport == HopTapeTransport.REWIND) R.string.hop_a11y_state_rewinding else if (canTransport) R.string.hop_a11y_state_ready else lockRes,
                label = "Cassette Rewind",
                stateText = if (machine.transport == HopTapeTransport.REWIND) "Rewinding" else if (canTransport) "Ready" else lockText,
                enabled = canTransport,
                leftNorm = 0.480f,
                topNorm = 0.760f,
                rightNorm = 0.578f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_FAST_FORWARD,
                labelRes = R.string.hop_a11y_tape_ff,
                stateRes = if (machine.transport == HopTapeTransport.FAST_FORWARD) R.string.hop_a11y_state_ff else if (canTransport) R.string.hop_a11y_state_ready else lockRes,
                label = "Cassette Fast Forward",
                stateText = if (machine.transport == HopTapeTransport.FAST_FORWARD) "Fast Forwarding" else if (canTransport) "Ready" else lockText,
                enabled = canTransport,
                leftNorm = 0.578f,
                topNorm = 0.760f,
                rightNorm = 0.674f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_EJECT,
                labelRes = doorLabelRes,
                stateRes = doorStateRes,
                label = doorLabel,
                stateText = doorStateText,
                enabled = !busy,
                leftNorm = 0.674f,
                topNorm = 0.760f,
                rightNorm = 0.774f,
                bottomNorm = 0.990f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_FLIP,
                labelRes = R.string.hop_a11y_tape_flip,
                stateRes = if (flipReady) R.string.hop_a11y_state_side_ready_flip else R.string.hop_a11y_state_side_open_to_flip,
                stateArg = sideDesc,
                label = "Flip Cassette Side",
                stateText = if (flipReady) "$sideDesc (ready to flip)" else "$sideDesc (open door to flip)",
                enabled = flipReady,
                leftNorm = 0.200f,
                topNorm = 0.140f,
                rightNorm = 0.800f,
                bottomNorm = 0.520f,
            ),
            HopAccessibleDeckControl(
                id = TAPE_COUNTER_RESET,
                labelRes = R.string.hop_a11y_tape_counter_reset,
                stateRes = R.string.hop_a11y_state_counter,
                stateArg = machine.counterDigits,
                label = "Reset Tape Counter",
                stateText = "Counter ${machine.counterDigits}",
                enabled = true,
                leftNorm = 0.810f,
                topNorm = 0.640f,
                rightNorm = 0.960f,
                bottomNorm = 0.765f,
            ),
        )
    }
}

/**
 * Transparent, focusable Compose semantics overlay positioned directly over drawn hardware buttons so TalkBack,
 * Switch Access, and keyboard navigation can inspect state, move focus cleanly, and trigger every mechanical
 * control without blocking touch gestures on the underlying hardware Canvas (`INV-HOP-A11Y-001`, R07).
 */
@Composable
internal fun HopDeckAccessibleOverlay(
    body: HopCdBodyRect,
    controls: List<HopAccessibleDeckControl>,
    onActivate: (String) -> Unit,
) {
    if (body.width <= 1f || body.height <= 1f) return
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize()) {
        for (ctrl in controls) {
            val rect = body.rect(ctrl.leftNorm, ctrl.topNorm, ctrl.rightNorm, ctrl.bottomNorm)
            val widthDp = with(density) { rect.width.coerceAtLeast(1f).toDp() }
            val heightDp = with(density) { rect.height.coerceAtLeast(1f).toDp() }
            val spokenLabel = stringResource(ctrl.labelRes)
            val spokenState = if (ctrl.stateArg != null) {
                stringResource(ctrl.stateRes, ctrl.stateArg)
            } else {
                stringResource(ctrl.stateRes)
            }
            var focused by remember(ctrl.id) { mutableStateOf(false) }
            val gestureOwner = remember(ctrl.id) { HopFocusedDeckControlGesture() }
            Box(
                Modifier
                    .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                    .size(widthDp, heightDp)
                    .onFocusChanged {
                        focused = it.isFocused
                        if (!it.isFocused) gestureOwner.reset()
                    }
                    .focusable(enabled = ctrl.enabled)
                    .onKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        val activateKey = HopFocusedDeckControlGesture.isActivationKey(event.key)
                        if (!activateKey) return@onKeyEvent false
                        val action = gestureOwner.onKey(
                            isKeyDown = event.type == KeyEventType.KeyDown,
                            isKeyUp = event.type == KeyEventType.KeyUp,
                            repeatCount = native.repeatCount,
                            canceled = native.isCanceled,
                            enabled = ctrl.enabled,
                        )
                        if (action.invokeActivate) onActivate(ctrl.id)
                        action.consumed
                    }
                    .then(
                        if (focused) {
                            Modifier.border(2.dp, Color(0xFFFFD54F), RoundedCornerShape(6.dp))
                        } else {
                            Modifier
                        },
                    )
                    .semantics {
                        testTag = ctrl.id
                        contentDescription = spokenLabel
                        stateDescription = spokenState
                        role = Role.Button
                        if (!ctrl.enabled) disabled()
                        onClick(label = spokenLabel) {
                            if (ctrl.enabled) {
                                onActivate(ctrl.id)
                                true
                            } else {
                                false
                            }
                        }
                    },
            )
        }
    }
}

@Composable
internal fun HopCdAccessibleLayer(
    stageSize: Size,
    uiRev: Int,
    machine: HopCdMachine,
    table: HopTurntable,
    getVinylState: () -> com.goldenageretro.vinyl.VinylState,
    onButton: (HopCdButton) -> Unit,
) {
    if (stageSize.width <= 1f || stageSize.height <= 1f) return
    @Suppress("UNUSED_EXPRESSION")
    uiRev
    val body = HopCdAnchors.bodyRect(stageSize, machine.lidAngleDeg)
    val st = getVinylState()
    val livePlaying = table.isActivelyPlaying(st)
    HopDeckAccessibleOverlay(
        body = body,
        controls = HopDeckAccessibilitySpecs.cdControls(machine, livePlaying),
        onActivate = { id ->
            when (id) {
                HopDeckAccessibilitySpecs.CD_PLAY -> onButton(HopCdButton.PLAY)
                HopDeckAccessibilitySpecs.CD_PAUSE -> onButton(HopCdButton.PAUSE)
                HopDeckAccessibilitySpecs.CD_STOP -> onButton(HopCdButton.STOP)
                HopDeckAccessibilitySpecs.CD_PREV -> onButton(HopCdButton.PREV)
                HopDeckAccessibilitySpecs.CD_NEXT -> onButton(HopCdButton.NEXT)
                HopDeckAccessibilitySpecs.CD_EJECT -> onButton(HopCdButton.EJECT)
                HopDeckAccessibilitySpecs.CD_HOLD -> onButton(HopCdButton.HOLD)
            }
        },
    )
}

@Composable
internal fun HopTapeAccessibleLayer(
    stageSize: Size,
    uiRev: Int,
    machine: HopTapeMachine,
    table: HopTurntable,
    getVinylState: () -> com.goldenageretro.vinyl.VinylState,
    onButton: (HopTapeButton) -> Unit,
    onFlipCassette: () -> Unit,
    onResetCounter: () -> Unit,
) {
    if (stageSize.width <= 1f || stageSize.height <= 1f) return
    @Suppress("UNUSED_EXPRESSION")
    uiRev
    val body = HopTapeAnchors.bodyRect(stageSize, machine.doorAngleDeg)
    val st = getVinylState()
    val livePlaying = table.isActivelyPlaying(st)
    HopDeckAccessibleOverlay(
        body = body,
        controls = HopDeckAccessibilitySpecs.tapeControls(machine, livePlaying),
        onActivate = { id ->
            when (id) {
                HopDeckAccessibilitySpecs.TAPE_PLAY -> onButton(HopTapeButton.PLAY)
                HopDeckAccessibilitySpecs.TAPE_PAUSE -> onButton(HopTapeButton.PAUSE)
                HopDeckAccessibilitySpecs.TAPE_STOP -> onButton(HopTapeButton.STOP)
                HopDeckAccessibilitySpecs.TAPE_REWIND -> onButton(HopTapeButton.REWIND)
                HopDeckAccessibilitySpecs.TAPE_FAST_FORWARD -> onButton(HopTapeButton.FAST_FORWARD)
                HopDeckAccessibilitySpecs.TAPE_EJECT -> onButton(HopTapeButton.EJECT)
                HopDeckAccessibilitySpecs.TAPE_FLIP -> onFlipCassette()
                HopDeckAccessibilitySpecs.TAPE_COUNTER_RESET -> onResetCounter()
            }
        },
    )
}

/**
 * Pure-Kotlin focused deck control key gesture owner (`INV-GB-20`).
 *
 * Claims the complete activation gesture (`KeyDown` + repeats + `KeyUp`) on the focused accessible
 * deck control so parent shortcuts (such as global Play/Pause) NEVER hijack or double-fire when
 * a focused control like Stop, Eject, or Rewind is activated.
 */
internal class HopFocusedDeckControlGesture {
    data class KeyDecision(val consumed: Boolean, val invokeActivate: Boolean)

    private var pressed: Boolean = false

    fun reset() {
        pressed = false
    }

    fun onKey(
        isKeyDown: Boolean,
        isKeyUp: Boolean,
        repeatCount: Int,
        canceled: Boolean,
        enabled: Boolean,
    ): KeyDecision {
        if (!enabled) {
            pressed = false
            return KeyDecision(consumed = isKeyDown || isKeyUp, invokeActivate = false)
        }
        if (isKeyDown) {
            if (repeatCount == 0) pressed = true
            return KeyDecision(consumed = true, invokeActivate = false)
        }
        if (isKeyUp) {
            val shouldFire = pressed && !canceled
            pressed = false
            return KeyDecision(consumed = true, invokeActivate = shouldFire)
        }
        return KeyDecision(consumed = false, invokeActivate = false)
    }

    companion object {
        fun isActivationKey(key: Key): Boolean = key == Key.Enter ||
            key == Key.Spacebar ||
            key == Key.DirectionCenter ||
            key == Key.ButtonA
    }
}
