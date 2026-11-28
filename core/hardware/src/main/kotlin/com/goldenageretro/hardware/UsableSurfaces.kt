/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** Whether a display could host the launcher. */
sealed interface SurfaceClass {
    /** Could host launcher UI. Not a role: roles are the user's confirmed decision (IMP-02.03). */
    data object Usable : SurfaceClass
    data class Excluded(val reason: ExclusionReason) : SurfaceClass
    /** State unknown; offered to nobody automatically. */
    data object Uncertain : SurfaceClass
}

/** Why a display cannot host the launcher. */
enum class ExclusionReason { Private, Invalid, Off }

/** A display and whether it could host the launcher. */
data class ClassifiedSurface(val display: DisplayObservation, val surface: SurfaceClass)

/**
 * The usable-surface rules of docs/baselines/IMPLEMENTATION-BASELINE-11.md §5. No model, manufacturer or name
 * is consulted, and the result for each display depends only on that display.
 */
object UsableSurfaces {

    fun classify(display: DisplayObservation): SurfaceClass = when {
        !display.valid -> SurfaceClass.Excluded(ExclusionReason.Invalid)
        // Another app's private display is never ours to draw on, whatever else it reports.
        display.private -> SurfaceClass.Excluded(ExclusionReason.Private)
        else -> when (val state = display.state) {
            is Observed.Unknown -> SurfaceClass.Uncertain
            is Observed.Known -> if (state.value == DisplayState.Off) SurfaceClass.Excluded(ExclusionReason.Off) else SurfaceClass.Usable
        }
    }

    /** Every observed display with its class, in the order given; the default display is always included. */
    fun classifyAll(observation: CapabilityObservation): List<ClassifiedSurface> =
        observation.displays.map { ClassifiedSurface(it, classify(it)) }

    fun usable(observation: CapabilityObservation): List<DisplayObservation> =
        classifyAll(observation).filter { it.surface == SurfaceClass.Usable }.map { it.display }

    /**
     * Second-display setup is offered only when at least two displays are usable. Generic is silent
     * about hardware it cannot see (DEVICE-PROFILE-MATCHING §6.4).
     */
    fun offersArrangementSetup(observation: CapabilityObservation): Boolean = usable(observation).size >= 2
}
