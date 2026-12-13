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
 * Pure controller classification and filtering (INV-917).
 *
 * Filters out non-gamepad kernel input devices (biometric sensors, touchscreens, power keys) and
 * resolves live Android controllers against Goldenage's bundled clean-room controller database,
 * with a 1-button bottom-face disambiguator for mode-switchable handhelds (Xbox vs Nintendo layout)
 * and interactive key-press calibration fallback.
 */
enum class ControllerFaceLayout { NINTENDO, XBOX }

data class DetectedController(
    val id: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val descriptor: String,
    val isGamepad: Boolean,
    val isExternal: Boolean,
    val hasAnalogTriggers: Boolean,
    val hasFaceButtons: Boolean,
    val hasStickAxes: Boolean,
    /** Android's controller number differs from its transient input device ID. Zero means unassigned. */
    val controllerNumber: Int = 0,
    val motionAxes: Set<Int> = emptySet(),
    val supportedKeys: Set<Int> = emptySet(),
    val motionAxisSources: Map<Int, Int> = emptyMap(),
) {
    // Android MotionEvent constants. Preserve a pure Kotlin hardware module.
    val hasHatAxes: Boolean get() = 15 in motionAxes && 16 in motionAxes

    val leftTriggerAxis: Int? get() = when {
        17 in motionAxes -> 17 // LTRIGGER
        23 in motionAxes -> 23 // BRAKE
        else -> null
    }

    val rightTriggerAxis: Int? get() = when {
        18 in motionAxes -> 18 // RTRIGGER
        22 in motionAxes -> 22 // GAS
        else -> null
    }
}

data class ControllerDbEntry(
    val id: String,
    val name: String,
    val displayName: String,
    val vendorId: Int?,
    val productId: Int?,
    val faceLayoutHint: String,
    val analogTriggers: Boolean,
    val source: String,
)

data class ControllerMatch(
    val controller: DetectedController,
    val matchedEntries: List<ControllerDbEntry>,
    val needsBottomButtonProbe: Boolean,
    val inferredLayout: ControllerFaceLayout?,
)

object ControllerClassifier {
    const val KEYCODE_BUTTON_A = 96
    const val KEYCODE_BUTTON_B = 97

    private val DUMMY_SUBSTRINGS = listOf(
        "qbt_key_input",
        "fts_ts",
        "gpio-keys",
        "qpnp_pon",
        "power button",
        "qwerty",
        "fingerprint",
        "uinput-fpc",
        "goodix",
    )

    /** Returns true only for genuine gamepads/joysticks, never kernel sensors or dummy inputs (INV-917). */
    fun isRealGamepad(device: DetectedController): Boolean {
        if (!device.isGamepad) return false
        val low = device.name.lowercase()
        if (DUMMY_SUBSTRINGS.any { low.contains(it) }) return false
        if (!device.hasFaceButtons && !device.hasStickAxes) return false
        if (device.vendorId <= 1 && device.productId <= 1 && !device.hasStickAxes) return false
        return true
    }

    /** Filters and prioritizes genuine controllers (face buttons + real VID first). */
    fun filterRealGamepads(raw: List<DetectedController>): List<DetectedController> =
        raw.filter(::isRealGamepad).sortedWith(
            compareByDescending<DetectedController> { it.hasFaceButtons }
                .thenByDescending { it.vendorId > 1 }
                .thenBy { it.isExternal }
        )

    /**
     * Resolves a live controller against bundled clean-room database entries.
     * When a controller matches both Xbox and Nintendo layouts (or is mode-switchable / unknown),
     * [ControllerMatch.needsBottomButtonProbe] is true so a single bottom-face press locks the layout.
     */
    fun match(controller: DetectedController, catalog: List<ControllerDbEntry>): ControllerMatch {
        val vid = controller.vendorId
        val pid = controller.productId
        val normName = controller.name.trim().lowercase()
        val exactVp = if (vid > 1 && pid > 0) {
            catalog.filter { it.vendorId == vid && it.productId == pid }
        } else {
            emptyList()
        }
        val hits = exactVp.ifEmpty {
            catalog.filter { it.name.trim().lowercase() == normName }
        }
        val hints = hits.map { it.faceLayoutHint.uppercase() }.toSet()
        val hasXbox = hints.any { it.contains("XBOX") }
        val hasNintendo = hints.any { it.contains("NINTENDO") }
        val switchable = hints.any { it.contains("SWITCHABLE") } || (hasXbox && hasNintendo)
        val inferred = when {
            switchable -> null
            hasXbox -> ControllerFaceLayout.XBOX
            hasNintendo -> ControllerFaceLayout.NINTENDO
            else -> null
        }
        val needsProbe = hits.isEmpty() || switchable || inferred == null
        return ControllerMatch(
            controller = controller,
            matchedEntries = hits,
            needsBottomButtonProbe = needsProbe,
            inferredLayout = inferred,
        )
    }

    /** Disambiguates Xbox (bottom = A/96) vs Nintendo (bottom = B/97) from one physical press (INV-917). */
    fun layoutFromBottomButtonKeyCode(keyCode: Int): ControllerFaceLayout? = when (keyCode) {
        KEYCODE_BUTTON_A -> ControllerFaceLayout.XBOX
        KEYCODE_BUTTON_B -> ControllerFaceLayout.NINTENDO
        else -> null
    }
}
