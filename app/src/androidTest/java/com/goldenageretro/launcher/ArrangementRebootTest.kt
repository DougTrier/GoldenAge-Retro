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
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Resolution
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T67 "Reboot" (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-543), in two phases around a real reboot of a disposable
 * emulator: the arrangement kept before it is read back and applied after it, although the process, the screens' session
 * IDs and the overlay screen itself are all new. Root runs one phase per instrumentation, with [PHASE_ARGUMENT] set to
 * `before` or `after`, and reboots the emulator between them. Without that argument, or on anything but an emulator, each
 * phase fails as a prerequisite and changes nothing.
 */
@RunWith(AndroidJUnit4::class)
class ArrangementRebootTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val observer = AndroidCapabilityObserver(context)
    private val marker get() = File(context.noBackupFilesDir, MARKER)

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun phase(expected: String) {
        assertEquals("prerequisite: Root runs this phase ($PHASE_ARGUMENT=$expected) around an emulator reboot",
            expected, InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT))
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
    }

    private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).also {
        assertTrue("prerequisite: Android reports its boot count", it >= 0)
    }

    /** The built-in screen and the overlay screen, once Android shows both. */
    private fun twoScreens(): CapabilityObservation {
        val displays = context.getSystemService(DisplayManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (displays.displays.size != 2) {
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: the overlay screen was not present within 20 s" }
            SystemClock.sleep(100)
        }
        return observer.observe()
    }

    @Test fun beforeTheRebootAnArrangementIsKept() {
        phase("before")
        shell("settings put global overlay_display_devices 1280x720/213")
        var kept = false
        try {
            val observed = twoScreens()
            val main = observed.displays.single { it.isDefault }
            val second = observed.displays.single { !it.isDefault }
            val arrangement = Arrangement(mapOf(Label.One to DisplaySignature.of(main), Label.Two to DisplaySignature.of(second)),
                PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
            val digest = DisplayArrangements.configurationDigest(arrangement.configurationKey)
            val result = runBlocking {
                val store = DisplayArrangements.open(context)
                val current = store.read(digest)
                store.confirm(digest, ArrangementCodec.encode(arrangement), current?.encoded, current?.revision ?: 0L, UUID.randomUUID())
            }
            val record = (result as? DisplayArrangementResult.Recorded)?.record
                ?: throw AssertionError("the arrangement was not kept before the reboot: $result")
            marker.writeText(listOf(bootCount(), digest, record.revision, main.sessionId, second.sessionId).joinToString("\n"))
            kept = true
        } finally {
            // Kept, the overlay setting stays on purpose: Android restores it at boot, so the screen returns by itself.
            if (!kept) OverlayScreens.remove()
        }
    }

    @Test fun afterTheRebootTheKeptArrangementIsReadAndApplied() {
        phase("after")
        val lines = marker.takeIf { it.isFile }?.readLines()
            ?: throw AssertionError("prerequisite: the before phase kept an arrangement on this emulator")
        try {
            assertTrue("prerequisite: the emulator rebooted between the phases", bootCount() > lines[0].toInt())
            val observed = twoScreens()
            val main = observed.displays.single { it.isDefault }
            val second = observed.displays.single { !it.isDefault }
            val ids = "before the reboot main ${lines[3]} and second ${lines[4]}, now ${main.sessionId} and ${second.sessionId}"
            val digest = DisplayArrangements.configurationDigest(
                Arrangement.configurationKey(UsableSurfaces.usable(observed).map(DisplaySignature::of)))
            assertEquals("the same screens give the same saved-choice key after a reboot ($ids)", lines[1], digest)
            val record = runBlocking { DisplayArrangements.open(context).read(digest) }
                ?: throw AssertionError("the arrangement kept before the reboot is gone")
            assertEquals("the kept revision is unchanged", lines[2].toLong(), record.revision)
            val arrangement = ArrangementCodec.decode(record.encoded)
                ?: throw AssertionError("the kept arrangement no longer decodes")
            val resolution = ArrangementResolver.resolve(observed, listOf(arrangement), gameplayActive = false)
            val applied = resolution as? Resolution.Apply
                ?: throw AssertionError("the kept arrangement must apply after a reboot ($ids); got $resolution")
            assertEquals("the roles follow the screens ($ids)",
                mapOf(Label.One to main.sessionId, Label.Two to second.sessionId), applied.assignment)
        } finally {
            marker.delete()
            OverlayScreens.remove()
        }
    }

    private companion object {
        const val PHASE_ARGUMENT = "goldenageArrangementReboot"
        const val MARKER = "arrangement-reboot-543.txt"
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
