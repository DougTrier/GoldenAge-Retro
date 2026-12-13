/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.view.KeyEvent
import android.view.MotionEvent
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController

/** Cemu Android 0.5 (5897c6d). InputManager reads a device descriptor and decimal VPAD-to-input pairs. */
internal object CemuControllerProfile {
    /** Use the writer's full capability check before offering a profile or persisting a folder grant. */
    fun canGenerate(pad: DetectedController?): Boolean = try {
        // The two layouts consume the same keys, only the order changes.
        bindings(requireNotNull(pad), ControllerFaceLayout.NINTENDO)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    fun generate(pad: DetectedController?, layout: ControllerFaceLayout): String {
        val device = requireNotNull(pad) { "Connect a controller before setting up Cemu." }
        val inputs = bindings(device, layout)
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("<emulated_controller>")
            appendLine("  <type>Wii U GamePad</type>")
            appendLine("  <controller>")
            appendLine("    <api>Android</api>")
            append("    <uuid>").append(xml(device.descriptor)).appendLine("</uuid>")
            append("    <display_name>").append(xml(device.name)).appendLine("</display_name>")
            appendLine("    <mappings>")
            for ((index, button) in inputs.withIndex()) {
                append("      <entry><mapping>").append(index + 1).append("</mapping>")
                append("<button>").append(button).appendLine("</button></entry>")
            }
            appendLine("    </mappings>")
            appendLine("  </controller>")
            appendLine("</emulated_controller>")
        }
    }

    // Mapping order is NativeInput.VPADButton 1..24. InputMapper prefers HAT axes and digital triggers.
    // NativeInput.Axis is Cemu's numbering, distinct from the Android axes used to discover actual support.
    private fun bindings(device: DetectedController, layout: ControllerFaceLayout): IntArray {
        require(device.descriptor.isNotBlank()) { "Cemu needs the Android device descriptor." }
        requireXmlIdentity(device.descriptor)
        requireXmlIdentity(device.name)
        val axes = device.motionAxes
        val keys = device.supportedKeys
        fun key(code: Int): Int {
            require(code in keys) { "Missing Cemu gamepad button." }
            return code
        }

        fun trigger(code: Int, axis: Int, button: Int): Int {
            if (code in keys) return code
            // ControllerManager only accepts LTRIGGER/RTRIGGER, even for devices advertising BRAKE/GAS.
            require(axis in axes) { "Missing Cemu trigger." }
            return button
        }

        require(MotionEvent.AXIS_X in axes && MotionEvent.AXIS_Y in axes) { "Missing Cemu left stick." }
        require((MotionEvent.AXIS_RX in axes || MotionEvent.AXIS_Z in axes) &&
            (MotionEvent.AXIS_RY in axes || MotionEvent.AXIS_RZ in axes)) { "Missing Cemu right stick." }
        val xbox = layout == ControllerFaceLayout.XBOX
        val hatX = MotionEvent.AXIS_HAT_X in axes
        val hatY = MotionEvent.AXIS_HAT_Y in axes
        return intArrayOf(
            // Wii U A is east, B south, X north, Y west.
            key(if (xbox) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A),
            key(if (xbox) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B),
            key(if (xbox) KeyEvent.KEYCODE_BUTTON_Y else KeyEvent.KEYCODE_BUTTON_X),
            key(if (xbox) KeyEvent.KEYCODE_BUTTON_X else KeyEvent.KEYCODE_BUTTON_Y),
            key(KeyEvent.KEYCODE_BUTTON_L1), key(KeyEvent.KEYCODE_BUTTON_R1),
            trigger(KeyEvent.KEYCODE_BUTTON_L2, MotionEvent.AXIS_LTRIGGER, 42),
            trigger(KeyEvent.KEYCODE_BUTTON_R2, MotionEvent.AXIS_RTRIGGER, 43),
            key(KeyEvent.KEYCODE_BUTTON_START), key(KeyEvent.KEYCODE_BUTTON_SELECT),
            if (hatY) 34 else key(KeyEvent.KEYCODE_DPAD_UP),
            if (hatY) 35 else key(KeyEvent.KEYCODE_DPAD_DOWN),
            if (hatX) 36 else key(KeyEvent.KEYCODE_DPAD_LEFT),
            if (hatX) 37 else key(KeyEvent.KEYCODE_DPAD_RIGHT),
            key(KeyEvent.KEYCODE_BUTTON_THUMBL), key(KeyEvent.KEYCODE_BUTTON_THUMBR),
            45, 39, 44, 38, // Left stick, up/down/left/right
            47, 41, 46, 40, // Right stick, up/down/left/right
        )
    }

    private fun requireXmlIdentity(value: String) {
        require(value.none { it.isISOControl() || it == '\uFFFE' || it == '\uFFFF' } &&
            value.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == value) {
            "The controller identity cannot be represented in Cemu XML."
        }
    }

    private fun xml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
