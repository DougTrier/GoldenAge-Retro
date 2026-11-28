/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.DisplayObservation
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Observed
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T65 "changed display density" and T67 (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-543): changing the main
 * screen's density is not a new screen, so its saved choices are still found. It overrides the density of a disposable
 * emulator only, when Root passes [DISPLAY_ARGUMENT]; a missing authority fails as a prerequisite, never a skip, and the
 * prior density (or none) is restored in finally and verified, as LibraryFilterReturnDisplayTest does for its size.
 */
@RunWith(AndroidJUnit4::class)
class DisplayDensityIdentityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val observer = AndroidCapabilityObserver(instrumentation.targetContext)

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /** `wm density` as Android reports it: the physical density and any override, exactly. */
    private fun density(): Pair<Int, Int?> {
        val report = shell("wm density")
        val physical = Regex("Physical density: (\\d+)").find(report)?.groupValues?.get(1)?.toInt()
        assertTrue("prerequisite: wm density reports a physical density ($report)", physical != null)
        return checkNotNull(physical) to Regex("Override density: (\\d+)").find(report)?.groupValues?.get(1)?.toInt()
    }

    private fun main(): DisplayObservation = observer.observe().displays.single { it.isDefault }
    private fun dpi(display: DisplayObservation) = (display.densityDpi as? Observed.Known)?.value

    @Test fun aDensityChangeKeepsTheMainScreensIdentityAndItsSavedChoicesKey() {
        assertEquals("prerequisite: Root authorizes display override on this disposable emulator ($DISPLAY_ARGUMENT)",
            DISPLAY_AUTHORIZED, InstrumentationRegistry.getArguments().getString(DISPLAY_ARGUMENT))
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
        val original = density()
        val before = main()
        val current = dpi(before) ?: throw AssertionError("prerequisite: the main screen's density is observed")
        val changed = if (current == 240) 320 else 240
        var failure: Throwable? = null
        try {
            shell("wm density $changed")
            val deadline = SystemClock.elapsedRealtime() + 20_000
            var after = main()
            while (dpi(after) != changed) {
                assertTrue("the main screen did not report density $changed within 20 s", SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(100)
                after = main()
            }
            assertEquals("a density change is not a new screen", DisplaySignature.of(before), DisplaySignature.of(after))
            assertEquals("the key a saved arrangement or one-screen choice is found by survives a density change",
                Arrangement.configurationKey(listOf(DisplaySignature.of(before))),
                Arrangement.configurationKey(listOf(DisplaySignature.of(after))))
        } catch (thrown: Throwable) {
            failure = thrown
            throw thrown
        } finally {
            shell(original.second?.let { "wm density $it" } ?: "wm density reset")
            val restored = density()
            if (restored != original) {
                val unrestored = AssertionError("the density was not restored: $original, now $restored")
                failure?.addSuppressed(unrestored) ?: throw unrestored
            }
        }
    }

    private companion object {
        const val DISPLAY_ARGUMENT = "goldenageDisplayOverride"
        const val DISPLAY_AUTHORIZED = "avd"
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
