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
import androidx.annotation.StringRes
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.R
import java.io.IOException

/** PPSSPP binds Android player one. The other formats identify a particular physical pad. */
internal object ControllerPad {
    class Unavailable(@StringRes val guidance: Int = R.string.controls_pad_missing) :
        IOException("Connect the selected controller before applying its profile.")

    private val faceKeys = setOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
    )

    /** Use the profile writers' own checks before asking the player to grant folder access. */
    @StringRes
    fun profileWarning(spec: EmulatorMappingSpec, pad: DetectedController?): Int? = when {
        EmulatorMappingProfiles.isPpsspp(spec.id) -> null
        spec.id == "cemu" && !CemuControllerProfile.canGenerate(pad) -> R.string.controls_cemu_pad
        pad == null -> R.string.controls_pad_missing
        spec.id == "dolphin" && !DolphinControllerProfile.supportsName(pad.name) -> R.string.controls_pad_name
        ControllerDestinations.retroArch(spec) && !RetroArchControllerProfile.supportsName(pad.name) ->
            R.string.controls_pad_name
        else -> null
    }

    /** Return the checked snapshot so Flycast resolves its filename from those same devices. */
    fun requireCompatible(
        spec: EmulatorMappingSpec,
        pad: DetectedController?,
        readPads: () -> List<DetectedController> = AndroidControllerProbe::detectRealControllers,
    ): List<DetectedController> {
        if (EmulatorMappingProfiles.isPpsspp(spec.id)) return emptyList()
        val connected = readPads()
        if (!canUse(spec, pad, connected)) {
            profileWarning(spec, pad)?.let { throw Unavailable(it) }
            if (spec.id == "cemu") throw Unavailable(R.string.controls_cemu_pad)
            throw Unavailable()
        }
        return connected
    }

    fun canUse(spec: EmulatorMappingSpec, pad: DetectedController?, connected: List<DetectedController>): Boolean {
        if (EmulatorMappingProfiles.isPpsspp(spec.id)) return true
        if (pad == null || pad != connected.firstOrNull() || !pad.isGamepad) return false
        if (profileWarning(spec, pad) != null) return false
        // Discovery also accepts joysticks. A face-layout preset needs all four actual buttons.
        if (!pad.hasFaceButtons || !pad.supportedKeys.containsAll(faceKeys)) return false
        // A separate Android input ID does not distinguish two devices in the emulator's own profile.
        return when (spec.id) {
            "cemu" -> connected.singleOrNull { it.descriptor == pad.descriptor } == pad
            "flycast" -> FlycastControllerProfile.uniquePrimaryFileName(pad, connected) != null
            "dolphin" -> connected.singleOrNull {
                it.name == pad.name && it.controllerNumber.coerceAtLeast(0) == pad.controllerNumber.coerceAtLeast(0)
            } == pad
            "retroarch", "retroarch32" -> connected.singleOrNull {
                // RetroArch can match by device name or a valid vendor/product pair.
                it.name == pad.name || (pad.vendorId > 0 && pad.productId > 0 &&
                    it.vendorId == pad.vendorId && it.productId == pad.productId)
            } == pad
            else -> false
        }
    }
}
