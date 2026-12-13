/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.goldenageretro.hardware.ControllerClassifier
import com.goldenageretro.hardware.ControllerDbEntry
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.hardware.DetectedController
import org.json.JSONArray
import org.json.JSONObject

/**
 * Live Android controller discovery and bundled clean-room database lookup (INV-917).
 * Uses only public Android InputDevice APIs and local app assets; works 100% offline.
 */
internal object AndroidControllerProbe {
    private const val ASSET_NAME = "goldenage-controller-db.json"

    private val faceButtons = intArrayOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
    )
    private val gamepadKeys = faceButtons + intArrayOf(
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    )
    private val triggerAxes = setOf(
        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS,
    )

    @Volatile
    private var cachedCatalog: List<ControllerDbEntry>? = null

    fun detectRealControllers(): List<DetectedController> {
        val raw = ArrayList<DetectedController>()
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            if (dev.isVirtual) continue
            val sources = dev.sources
            val isGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (!isGamepad) continue
            // Touch and sensor ranges on a composite device are not controller sticks. Prefer the
            // joystick source if the same axis also appears on the D-pad or gamepad source.
            val axisSources = mutableMapOf<Int, Int>()
            for (range in dev.motionRanges) {
                if (range.source != InputDevice.SOURCE_JOYSTICK && range.source != InputDevice.SOURCE_GAMEPAD &&
                    range.source != InputDevice.SOURCE_DPAD) continue
                if (range.max <= 0f || (range.min >= 0f && range.axis !in triggerAxes)) continue
                if (range.axis !in axisSources || range.source == InputDevice.SOURCE_JOYSTICK) {
                    axisSources[range.axis] = range.source
                }
            }
            val keys = dev.hasKeys(*gamepadKeys)
            val supported = gamepadKeys.filterIndexed { index, _ -> keys.getOrNull(index) == true }.toSet()
            raw += DetectedController(
                id = id,
                name = dev.name ?: "Generic Gamepad",
                vendorId = dev.vendorId,
                productId = dev.productId,
                descriptor = dev.descriptor ?: "",
                isGamepad = isGamepad,
                isExternal = dev.isExternal,
                hasAnalogTriggers = axisSources.keys.any { it in triggerAxes },
                hasFaceButtons = faceButtons.all { it in supported },
                hasStickAxes = MotionEvent.AXIS_X in axisSources && MotionEvent.AXIS_Y in axisSources,
                controllerNumber = dev.controllerNumber,
                motionAxes = axisSources.keys.toSet(),
                supportedKeys = supported,
                motionAxisSources = axisSources.toMap(),
            )
        }
        return ControllerClassifier.filterRealGamepads(raw)
    }

    fun loadCatalog(context: Context): List<ControllerDbEntry> {
        cachedCatalog?.let { return it }
        val loaded = try {
            val text = context.assets.open(ASSET_NAME).use { String(it.readBytes(), Charsets.UTF_8) }
            parseCatalogJson(text)
        } catch (_: Exception) {
            emptyList()
        }
        if (loaded.isNotEmpty()) cachedCatalog = loaded
        return loaded
    }

    fun detectAndMatchPrimary(context: Context): ControllerMatch? {
        val primary = detectRealControllers().firstOrNull() ?: return null
        return ControllerClassifier.match(primary, loadCatalog(context))
    }

    internal fun parseCatalogJson(text: String): List<ControllerDbEntry> {
        val root = JSONObject(text)
        val out = ArrayList<ControllerDbEntry>()
        parseSection(root.optJSONArray("goldenage_first_party_verified"), out)
        parseSection(root.optJSONArray("retroarch_android"), out)
        parseSection(root.optJSONArray("sdl_android"), out)
        return out
    }

    private fun parseSection(array: JSONArray?, out: MutableList<ControllerDbEntry>) {
        if (array == null) return
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val name = obj.optString("name").trim()
            if (name.isEmpty()) continue
            val vid = if (obj.isNull("vendor_id")) null else obj.optInt("vendor_id")
            val pid = if (obj.isNull("product_id")) null else obj.optInt("product_id")
            out += ControllerDbEntry(
                id = obj.optString("id", name),
                name = name,
                displayName = obj.optString("display_name", name),
                vendorId = vid,
                productId = pid,
                faceLayoutHint = obj.optString("face_layout", "CUSTOM"),
                analogTriggers = obj.optBoolean("analog_triggers", false),
                source = obj.optString("source", ""),
            )
        }
    }
}
