/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.InputDevice
import android.view.Surface
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.DeviceFields
import com.goldenageretro.hardware.DisplayMode
import com.goldenageretro.hardware.DisplayObservation
import com.goldenageretro.hardware.DisplayState
import com.goldenageretro.hardware.InputObservation
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.UnknownReason

/**
 * Fills the capability model from public platform APIs and does no reasoning of its own
 * (docs/baselines/IMPLEMENTATION-BASELINE-11.md §2). It requests no permission, reads no per-unit identifier and
 * never reads manufacturer or brand. Every read that can fail becomes an explicit unknown.
 */
class AndroidCapabilityObserver(private val context: Context) {

    fun observe(): CapabilityObservation {
        val displays = context.getSystemService(DisplayManager::class.java)?.displays.orEmpty()
            .map(::display)
        return CapabilityObservation.bounded(device(), displays, input())
    }

    private fun device() = DeviceFields(
        model = Observed.text(Build.MODEL),
        device = Observed.text(Build.DEVICE),
        board = Observed.text(Build.BOARD),
        supportedAbis = Build.SUPPORTED_ABIS?.toList()?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }?.let { Observed.Known(it) } ?: Observed.Unknown(UnknownReason.ReadFailed),
        fingerprint = Observed.text(Build.FINGERPRINT),
        socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Observed.text(Build.SOC_MODEL)
            else Observed.Unknown(UnknownReason.ApiUnavailable),
    )

    private fun display(display: Display): DisplayObservation {
        val isDefault = display.displayId == Display.DEFAULT_DISPLAY
        val flags = display.flags
        val product = productName(display)
        return DisplayObservation(
            sessionId = display.displayId,
            isDefault = isDefault,
            valid = display.isValid,
            name = Observed.text(display.name),
            state = state(display.state),
            private = (flags and Display.FLAG_PRIVATE) != 0,
            presentation = (flags and Display.FLAG_PRESENTATION) != 0,
            secure = (flags and Display.FLAG_SECURE) != 0,
            // The default display is the built-in panel; for any other display built-in versus external is not public.
            builtIn = if (isDefault) Observed.Known(true) else Observed.Unknown(UnknownReason.NotExposed),
            productName = product,
            currentMode = read { display.mode.let { DisplayMode(it.physicalWidth, it.physicalHeight, it.refreshRate) } },
            supportedModes = read { display.supportedModes.map { DisplayMode(it.physicalWidth, it.physicalHeight, it.refreshRate) } },
            densityDpi = read { metrics(display).densityDpi },
            physicalSizeMm = read {
                val mode = display.mode
                // getRealMetrics pixel bounds can follow the last resumed window on another screen. A mode names
                // this panel's physical pixels; combine those with its physical DPI, never a window's dimensions.
                metrics(display).let {
                    check(it.xdpi > 0f && it.ydpi > 0f) { "Non-positive physical DPI" }
                    mode.physicalWidth / it.xdpi * MM_PER_INCH to
                        mode.physicalHeight / it.ydpi * MM_PER_INCH
                }
            },
            rotationDegrees = when (display.rotation) {
                Surface.ROTATION_0 -> Observed.Known(0); Surface.ROTATION_90 -> Observed.Known(90)
                Surface.ROTATION_180 -> Observed.Known(180); Surface.ROTATION_270 -> Observed.Known(270)
                else -> Observed.Unknown(UnknownReason.ReadFailed)
            },
        )
    }

    private fun productName(display: Display): Observed<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val info = try { display.deviceProductInfo } catch (_: RuntimeException) { null }
            // Absent product information is common and says nothing about the panel.
            if (info == null) Observed.Unknown(UnknownReason.NotExposed) else Observed.text(info.name, UnknownReason.NotExposed)
        } else Observed.Unknown(UnknownReason.ApiUnavailable)

    private fun state(value: Int): Observed<DisplayState> = when (value) {
        Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> Observed.Known(DisplayState.On)
        Display.STATE_OFF -> Observed.Known(DisplayState.Off)
        Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> Observed.Known(DisplayState.Doze)
        Display.STATE_UNKNOWN -> Observed.Unknown(UnknownReason.ReadFailed)
        else -> Observed.Known(DisplayState.Other)
    }

    @Suppress("DEPRECATION") // getRealMetrics is the only public per-display physical metric on API 30.
    private fun metrics(display: Display) = DisplayMetrics().also { display.getRealMetrics(it) }

    private fun input(): InputObservation {
        val manager = context.getSystemService(InputManager::class.java)
        var gamepads = 0
        var touchscreens = 0
        for (id in manager?.inputDeviceIds ?: IntArray(0)) {
            val device = manager?.getInputDevice(id) ?: continue
            val sources = device.sources
            if ((sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) gamepads++
            if ((sources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) touchscreens++
        }
        return InputObservation(
            gamepads = gamepads,
            touchscreens = touchscreens,
            hardwareKeyboard = context.resources.configuration.keyboard == Configuration.KEYBOARD_QWERTY,
            touchscreenFeature = Observed.Known(context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)),
        )
    }

    private inline fun <T> read(block: () -> T): Observed<T> =
        try { Observed.Known(block()) } catch (_: RuntimeException) { Observed.Unknown(UnknownReason.ReadFailed) }

    private companion object { const val MM_PER_INCH = 25.4f }
}
