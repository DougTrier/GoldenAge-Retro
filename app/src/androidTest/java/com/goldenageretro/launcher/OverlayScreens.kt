/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.hardware.display.DisplayManager
import androidx.test.platform.app.InstrumentationRegistry

/**
 * The emulator's overlay second screen, shared by the display tests (IMPLEMENTATION-BASELINE-45). Removal waits until
 * only the built-in screen is left: on API 37 a second screen that is still present, or still going away, holds
 * display focus, and the next test's activity was launched onto it and never resumed.
 */
internal object OverlayScreens {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /**
     * Android's overlay screens (OverlayDisplayAdapter) carry the unique ID "overlay:N" and the name "Overlay #N". A
     * device's own second screen, the Thor's "Screen-2", is neither, and stays (QA-09.18, baseline 1133: waiting for one
     * screen failed all 20 AttackInputTest cases on the Thor).
     */
    fun isOverlay(display: android.view.Display) =
        display.name.startsWith("Overlay #") || display.toString().contains("uniqueId \"overlay:")

    fun remove() {
        shell("settings delete global overlay_display_devices")
        val displays = instrumentation.targetContext.getSystemService(DisplayManager::class.java)
        val deadline = System.currentTimeMillis() + 10_000
        while (displays.displays.any(::isOverlay) && System.currentTimeMillis() < deadline) Thread.sleep(100)
        check(displays.displays.none(::isOverlay)) { "the overlay screen did not go away" }
        instrumentation.waitForIdleSync()
    }
}
