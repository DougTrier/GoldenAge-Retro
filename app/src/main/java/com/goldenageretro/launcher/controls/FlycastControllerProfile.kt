/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController

/**
 * Flycast 44e4c7b50, core/input/gamepad_device.cpp and core/input/mapping.cpp.
 * The Android Dreamcast fallback is keyed by the native name. Per-game, arcade and instance mappings
 * have their own filenames and take precedence. Never replace one of those to force this profile into use.
 */
internal object FlycastControllerProfile {
    private const val PREFIX = "Android_"
    private const val EXTENSION = ".cfg"
    private const val FOLDER = "mappings/"
    private const val RESERVED_EXTRA = "Android_GoldenAge_Pad_Secondary.cfg"
    private const val LEGACY = "Android_GoldenAge_Pad.cfg"
    private const val REPLACED = "/\\:?*|\"<>"
    // Leave room in the same 255-byte component limit for the vault's timestamp, digest, prefix and suffix.
    private const val MAX_BYTES = 150
    private val instanceSuffix = Regex("-[0-9A-Fa-f]{40}$")

    /** Never invent a device, trim a native name, or truncate two long names to the same target. */
    fun primaryFileNameOrNull(pad: DetectedController?): String? {
        if (pad == null || !pad.isGamepad || pad.name.isBlank()) return null
        val file = buildString {
            append(PREFIX)
            for (c in pad.name) append(if (c in REPLACED) '-' else c)
            append(EXTENSION)
        }
        return file.takeIf { isPrimaryFileName(it) && !it.equals(LEGACY, ignoreCase = true) }
    }

    fun primaryFileName(pad: DetectedController?): String = requireNotNull(primaryFileNameOrNull(pad)) {
        "No safe Flycast controller filename."
    }

    /** Multiple attached pads can share a filename, even with different raw names, after Flycast's escaping. */
    fun uniquePrimaryFileName(pad: DetectedController?, attached: Collection<DetectedController>): String? {
        val expected = primaryFileNameOrNull(pad) ?: return null
        val owner = attached.singleOrNull { expected.equals(primaryFileNameOrNull(it), ignoreCase = true) }
        return expected.takeIf { owner == pad }
    }

    /** Validate an already stored leaf as-is. Recovery must never sanitize or rebind it to the current pad. */
    fun isPrimaryFileName(name: String): Boolean {
        if (!name.startsWith(PREFIX) || !name.endsWith(EXTENSION) || name.toByteArray().size > MAX_BYTES ||
            name.equals(RESERVED_EXTRA, ignoreCase = true) || ".." in name) return false
        val native = name.removePrefix(PREFIX).removeSuffix(EXTENSION)
        if (native.isBlank() || native.endsWith("_arcade", ignoreCase = true) ||
            native.endsWith(EXTENSION, ignoreCase = true) || instanceSuffix.containsMatchIn(native)) return false
        return native.none {
            it in REPLACED || it.isISOControl() || it.isSurrogate() || it.category == CharCategory.FORMAT ||
                it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
        }
    }

    fun storedPrimaryFileName(path: String?): String? =
        path?.takeIf { it.startsWith(FOLDER) }?.removePrefix(FOLDER)?.takeIf(::isPrimaryFileName)

    /** Version 3 uses two independent, gap-free sequences. The mapping label is never part of device matching. */
    fun generate(pad: DetectedController?, layout: ControllerFaceLayout): String {
        val digital = mutableListOf<String>()
        val analog = mutableListOf<String>()
        val triggers = mutableListOf<Int>()
        val xbox = layout == ControllerFaceLayout.XBOX
        digital += if (xbox) "96:btn_a" else "97:btn_a"
        digital += if (xbox) "97:btn_b" else "96:btn_b"
        digital += if (xbox) "99:btn_x" else "100:btn_x"
        digital += if (xbox) "100:btn_y" else "99:btn_y"
        digital += listOf("108:btn_start", "109:btn_menu")
        digital += listOf("19:btn_dpad1_up", "20:btn_dpad1_down", "21:btn_dpad1_left", "22:btn_dpad1_right")
        if (pad?.hasStickAxes == true) {
            analog += listOf("0-:btn_analog_left", "0+:btn_analog_right", "1-:btn_analog_up", "1+:btn_analog_down")
        }
        if (pad?.hasHatAxes == true) {
            analog += listOf("15-:btn_dpad1_left", "15+:btn_dpad1_right", "16-:btn_dpad1_up", "16+:btn_dpad1_down")
        }
        val axes = pad?.motionAxes.orEmpty()
        val right = when {
            11 in axes && 14 in axes -> 11 to 14
            12 in axes && 13 in axes -> 12 to 13
            else -> null
        }
        right?.let { (x, y) ->
            analog += listOf("$x-:axis2_left", "$x+:axis2_right", "$y-:axis2_up", "$y+:axis2_down")
        }
        fun trigger(side: String, axis: Int?, shoulder: Int, key: Int, extra: String) {
            if (axis != null) {
                analog += "$axis+:btn_trigger_$side"
                triggers += axis
                digital += "$shoulder:btn_$extra"
            } else {
                val button = if (key in pad?.supportedKeys.orEmpty()) key else shoulder
                digital += "$button:btn_trigger_$side"
            }
        }
        trigger("left", pad?.leftTriggerAxis, 102, 104, "z")
        trigger("right", pad?.rightTriggerAxis, 103, 105, "c")
        return buildString {
            appendLine("[analog]")
            analog.forEachIndexed { index, binding -> appendLine("bind$index = $binding") }
            appendLine("\n[digital]")
            digital.forEachIndexed { index, binding -> appendLine("bind$index = $binding") }
            appendLine("\n[emulator]")
            appendLine("dead_zone = 10")
            appendLine("mapping_name = Goldenage Retro")
            appendLine("saturation = 100")
            appendLine("version = 3")
            if (triggers.isNotEmpty()) appendLine("triggers = ${triggers.joinToString(",")}")
        }
    }
}
