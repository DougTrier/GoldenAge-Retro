/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * A fact about the device, or an explicit statement that it is not known and why.
 *
 * Unknown is never folded into a default: an absent capability and an unknown one are different
 * answers, and a launcher that confuses them either offers hardware it cannot see or hides hardware
 * that is there. See docs/baselines/IMPLEMENTATION-BASELINE-11.md §3.
 */
sealed interface Observed<out T> {
    data class Known<T>(val value: T) : Observed<T>
    data class Unknown(val reason: UnknownReason) : Observed<Nothing>

    companion object {
        /** A platform string: null or blank is not data. */
        fun text(value: String?, ifMissing: UnknownReason = UnknownReason.ReadFailed): Observed<String> =
            if (value.isNullOrBlank()) Unknown(ifMissing) else Known(value)
    }
}

/** Why a device fact could not be observed. */
enum class UnknownReason {
    /** The public API needs a newer Android than this device runs. */
    ApiUnavailable,

    /** No public API exposes it on any supported version. */
    NotExposed,

    /** The call exists but failed or returned an unusable value. */
    ReadFailed,
}

/**
 * Device fields for matching (DEVICE-PROFILE-MATCHING §2). Manufacturer and brand are deliberately
 * absent: the contract marks them unreliable for identification, and this model has no field that
 * could hold a per-unit identifier.
 */
data class DeviceFields(
    val model: Observed<String>,
    val device: Observed<String>,
    val board: Observed<String>,
    val supportedAbis: Observed<List<String>>,
    val fingerprint: Observed<String>,
    val socModel: Observed<String>,
)

/** A display's power state as Android reports it. */
enum class DisplayState { On, Off, Doze, Other }

/** One display mode: its size in pixels and refresh rate. */
data class DisplayMode(val widthPx: Int, val heightPx: Int, val refreshHz: Float)

/**
 * One display as the platform reports it now. [sessionId] addresses it for this session only and
 * never contributes to identity; Android reassigns it across reconnects and reboots.
 */
data class DisplayObservation(
    val sessionId: Int,
    val isDefault: Boolean,
    val valid: Boolean,
    val name: Observed<String>,
    val state: Observed<DisplayState>,
    val private: Boolean,
    val presentation: Boolean,
    val secure: Boolean,
    val builtIn: Observed<Boolean>,
    val productName: Observed<String>,
    val currentMode: Observed<DisplayMode>,
    val supportedModes: Observed<List<DisplayMode>>,
    val densityDpi: Observed<Int>,
    val physicalSizeMm: Observed<Pair<Float, Float>>,
    val rotationDegrees: Observed<Int>,
)

/** The input devices present now: controllers, touchscreens and a keyboard. */
data class InputObservation(
    val gamepads: Int,
    val touchscreens: Int,
    val hardwareKeyboard: Boolean,
    val touchscreenFeature: Observed<Boolean>,
    /** Which display a touchscreen drives is not public API on the supported range. */
    val touchscreenDisplay: Observed<Int> = Observed.Unknown(UnknownReason.NotExposed),
)

/** Everything observed about this device at once: its fields, displays and input. */
data class CapabilityObservation(
    val device: DeviceFields,
    val displays: List<DisplayObservation>,
    val displayOverflow: Int,
    val input: InputObservation,
) {
    init {
        require(displays.size <= MAX_DISPLAYS) { "At most $MAX_DISPLAYS displays are observed" }
        require(displayOverflow >= 0)
        require(displays.map { it.sessionId }.toSet().size == displays.size) { "Session IDs must be distinct" }
    }

    companion object {
        const val MAX_DISPLAYS = 8

        /** Keeps the first [MAX_DISPLAYS] in the platform's order and counts the rest; order carries no meaning. */
        fun bounded(device: DeviceFields, displays: List<DisplayObservation>, input: InputObservation) =
            CapabilityObservation(device, displays.take(MAX_DISPLAYS), maxOf(0, displays.size - MAX_DISPLAYS), input)
    }
}
