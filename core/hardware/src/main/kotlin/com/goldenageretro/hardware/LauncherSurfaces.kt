/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** The launcher's two screens: the main one, and the companion on a second screen. */
enum class SurfaceRole { Main, Companion }

/** Whether a launch is being prepared; only one at a time. */
sealed interface LaunchGate {
    data object Idle : LaunchGate
    /** Preparing or dispatching exactly one [target]; every other activation is refused until it finishes. */
    data class Busy(val target: String, val activation: String) : LaunchGate
}

/**
 * The one state both screens render, docs/baselines/IMPLEMENTATION-BASELINE-15.md §2. [selected] is a stable target ID,
 * never a position; [owner] is the single controller focus owner; [revision] rises with every change.
 */
data class LauncherState(
    val surfaces: Map<SurfaceRole, Int>,
    val owner: SurfaceRole,
    val selected: String?,
    val gate: LaunchGate,
    val revision: Long,
) {
    init { require(owner in surfaces) { "The focus owner must be a present surface" } }

    companion object {
        fun start(mainSessionId: Int) = LauncherState(mapOf(SurfaceRole.Main to mainSessionId), SurfaceRole.Main, null, LaunchGate.Idle, 0)
    }
}

/** One event on either launcher screen. */
sealed interface SurfaceEvent {
    data class Navigate(val on: SurfaceRole, val target: String) : SurfaceEvent
    data class Touch(val on: SurfaceRole, val target: String) : SurfaceEvent
    /** A companion view resuming or an image finishing loading: never an ownership signal. */
    data class CompanionActivity(val on: SurfaceRole) : SurfaceEvent
    data class Activate(val on: SurfaceRole, val target: String, val activation: String) : SurfaceEvent
    data class GateFinished(val activation: String) : SurfaceEvent
    data class SurfaceLost(val role: SurfaceRole) : SurfaceEvent
    data class SurfaceAppeared(val role: SurfaceRole, val sessionId: Int) : SurfaceEvent
    /** Activity recreation or return from a game: never a launch. */
    data object Recreated : SurfaceEvent
}

/** What one screen event did. */
sealed interface SurfaceOutcome {
    data object Changed : SurfaceOutcome
    data object Ignored : SurfaceOutcome
    data class Started(val target: String) : SurfaceOutcome
    /** Another activation is already preparing: the UI names it. */
    data class Duplicate(val preparing: String) : SurfaceOutcome
    /** The last surface cannot be removed; the launcher always keeps one. */
    data object LastSurface : SurfaceOutcome
}

/** The shared state after one screen event, and what that event did. */
data class SurfaceStep(val state: LauncherState, val outcome: SurfaceOutcome)

/** The one state machine both launcher screens share: focus, selection and the launch gate. */
object LauncherSurfaces {

    fun apply(state: LauncherState, event: SurfaceEvent): SurfaceStep {
        fun changed(next: LauncherState) = SurfaceStep(next.copy(revision = state.revision + 1), SurfaceOutcome.Changed)
        fun ignored() = SurfaceStep(state, SurfaceOutcome.Ignored)
        return when (event) {
            is SurfaceEvent.Navigate ->
                if (event.on != state.owner) ignored() else changed(state.copy(selected = event.target))
            is SurfaceEvent.Touch ->
                if (event.on !in state.surfaces) ignored() else changed(state.copy(owner = event.on, selected = event.target))
            is SurfaceEvent.CompanionActivity -> ignored()
            is SurfaceEvent.Activate -> when (val gate = state.gate) {
                is LaunchGate.Busy -> SurfaceStep(state, SurfaceOutcome.Duplicate(gate.target))
                LaunchGate.Idle -> if (event.on !in state.surfaces) ignored() else SurfaceStep(
                    state.copy(gate = LaunchGate.Busy(event.target, event.activation), selected = event.target, revision = state.revision + 1),
                    SurfaceOutcome.Started(event.target))
            }
            is SurfaceEvent.GateFinished -> {
                val gate = state.gate
                // A stale completion for another activation never frees the gate.
                if (gate is LaunchGate.Busy && gate.activation == event.activation) changed(state.copy(gate = LaunchGate.Idle)) else ignored()
            }
            is SurfaceEvent.SurfaceLost -> when {
                event.role !in state.surfaces -> ignored()
                state.surfaces.size == 1 -> SurfaceStep(state, SurfaceOutcome.LastSurface)
                else -> {
                    val remaining = state.surfaces - event.role
                    val owner = if (state.owner == event.role) remaining.keys.sorted().first() else state.owner
                    changed(state.copy(surfaces = remaining, owner = owner))
                }
            }
            // A screen appearing is recorded; it never takes focus and never launches anything.
            is SurfaceEvent.SurfaceAppeared ->
                if (state.surfaces[event.role] == event.sessionId) ignored()
                else changed(state.copy(surfaces = state.surfaces + (event.role to event.sessionId)))
            SurfaceEvent.Recreated ->
                if (state.gate == LaunchGate.Idle) ignored() else changed(state.copy(gate = LaunchGate.Idle))
        }
    }
}
