/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** One logical control on one input device, e.g. device 7's Confirm. */
data class HeldControl(val deviceId: Int, val control: String)

/** One input change the held-input guard is told about. */
sealed interface InputEvent {
    data class Press(val on: HeldControl) : InputEvent
    data class Release(val on: HeldControl) : InputEvent
    data class Disconnected(val deviceId: Int) : InputEvent
    data class Reconnected(val deviceId: Int) : InputEvent
    /** Focus loss, activity recreation or return from a game. */
    data object Interrupted : InputEvent
    /** Focus is back; [stillDown] are the controls the platform reports as physically held right now. */
    data class Regained(val stillDown: Set<HeldControl>) : InputEvent
    data object InputModeChanged : InputEvent
}

/** Whether a control's press is acted on, held back until it is released, or neither. */
enum class InputDecision { Accept, IgnoreUntilReleased, Neutral }

/** The guard's state after one input event, and its decision for that event. */
data class InputStep(val state: HeldInput, val decision: InputDecision)

/**
 * Held-input neutralization, docs/baselines/IMPLEMENTATION-BASELINE-15.md §3. A control held across an interruption
 * must be released and pressed again before it acts; a disconnect clears that device; a reconnect starts
 * neutral; changing input mode activates nothing.
 */
data class HeldInput(val held: Set<HeldControl> = emptySet(), val mustRelease: Set<HeldControl> = emptySet(),
    val repeating: Set<HeldControl> = emptySet()) {

    fun apply(event: InputEvent): InputStep = when (event) {
        is InputEvent.Press ->
            if (event.on in mustRelease) InputStep(this, InputDecision.IgnoreUntilReleased)
            else InputStep(copy(held = held + event.on), InputDecision.Accept)
        is InputEvent.Release ->
            InputStep(copy(held = held - event.on, mustRelease = mustRelease - event.on, repeating = repeating - event.on), InputDecision.Neutral)
        is InputEvent.Disconnected -> InputStep(HeldInput(held.filterNot { it.deviceId == event.deviceId }.toSet(),
            mustRelease.filterNot { it.deviceId == event.deviceId }.toSet(), repeating.filterNot { it.deviceId == event.deviceId }.toSet()),
            InputDecision.Neutral)
        is InputEvent.Reconnected -> apply(InputEvent.Disconnected(event.deviceId))
        InputEvent.Interrupted -> InputStep(HeldInput(), InputDecision.Neutral)
        is InputEvent.Regained -> InputStep(HeldInput(mustRelease = event.stillDown), InputDecision.Neutral)
        InputEvent.InputModeChanged -> InputStep(copy(repeating = emptySet()), InputDecision.Neutral)
    }

    /** Repeat may start only for a control that is currently held and was accepted. */
    fun startRepeat(control: HeldControl): HeldInput = if (control in held && control !in mustRelease) copy(repeating = repeating + control) else this
}

/** A touch captured at touch-down: the target's stable identity, not the position alone. */
data class TouchGesture(val place: Int, val target: String)

/** Whether a touch's release activates its target or cancels. */
enum class TouchOutcome { Activate, Cancel }

/** Touch activation by the target's identity, never its position alone. */
object TouchGestures {
    /**
     * Release activates only if the same target identity still occupies [TouchGesture.place]. A recycled or
     * vanished target, or a touchscreen removed mid-gesture, cancels; nothing new is ever activated in its place.
     */
    fun release(gesture: TouchGesture, targetNowAtPlace: String?, touchscreenPresent: Boolean): TouchOutcome =
        if (touchscreenPresent && targetNowAtPlace == gesture.target) TouchOutcome.Activate else TouchOutcome.Cancel
}
