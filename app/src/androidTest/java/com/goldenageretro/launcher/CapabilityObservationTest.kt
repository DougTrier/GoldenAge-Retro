/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ExclusionReason
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.SurfaceClass
import com.goldenageretro.hardware.UnknownReason
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T78 (INV-78).
/** docs/baselines/IMPLEMENTATION-BASELINE-11.md §6, on the owned API 30 and API 37 AVD profiles. */
@RunWith(AndroidJUnit4::class)
class CapabilityObservationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val observer = AndroidCapabilityObserver(context)

    @Test fun defaultDisplayIsObservedUsableAndBuiltIn() {
        val observation = observer.observe()
        val main = observation.displays.single { it.isDefault }
        assertEquals(SurfaceClass.Usable, UsableSurfaces.classify(main))
        assertEquals(Observed.Known(true), main.builtIn)
        assertTrue(main.currentMode is Observed.Known); assertTrue(main.densityDpi is Observed.Known)
        assertFalse(main.private)
    }

    @Test fun apiGatedFieldsAreUnknownBelowTheirApiAndObservedAbove() {
        val observation = observer.observe()
        val main = observation.displays.single { it.isDefault }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            assertEquals(Observed.Unknown(UnknownReason.ApiUnavailable), observation.device.socModel)
            assertEquals(Observed.Unknown(UnknownReason.ApiUnavailable), main.productName)
        } else {
            // Present on the platform, but a device may still leave it blank: either way it is never ApiUnavailable.
            assertNotEquals(Observed.Unknown(UnknownReason.ApiUnavailable), observation.device.socModel)
            assertNotEquals(Observed.Unknown(UnknownReason.ApiUnavailable), main.productName)
        }
        assertTrue(observation.device.model is Observed.Known)
        assertTrue(observation.device.supportedAbis is Observed.Known)
    }

    @Test fun anotherAppsPrivateDisplayIsNeverUsableAndDisappearsWhenReleased() {
        val manager = context.getSystemService(DisplayManager::class.java)
        val reader = ImageReader.newInstance(640, 480, PixelFormat.RGBA_8888, 2)
        // Flags 0: a private virtual display, owned by its creator and closed to everyone else.
        val virtual = manager.createVirtualDisplay("goldenage-test-private", 640, 480, 160, reader.surface, 0)
        try {
            val id = virtual.display.displayId
            val observed = observer.observe().displays.single { it.sessionId == id }
            assertTrue(observed.private)
            assertEquals(SurfaceClass.Excluded(ExclusionReason.Private), UsableSurfaces.classify(observed))
            assertFalse(UsableSurfaces.offersArrangementSetup(observer.observe()))
            virtual.release()
            assertTrue(observer.observe().displays.none { it.sessionId == id })
        } finally {
            virtual.release(); reader.close()
        }
    }

    /**
     * A real secondary display through the mechanism DISPLAYS.md verified on this AVD. Unlike a private
     * virtual display, the launcher may draw on it, so two usable surfaces must offer arrangement setup.
     */
    @Test fun anOverlaySecondDisplayIsUsableAndOffersArrangementSetup() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) = automation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        val before = observer.observe().displays.map { it.sessionId }.toSet()
        shell("settings put global overlay_display_devices 1280x720/213")
        try {
            var second: com.goldenageretro.hardware.DisplayObservation? = null
            repeat(50) {
                if (second == null) {
                    second = observer.observe().displays.firstOrNull { it.sessionId !in before && !it.isDefault }
                    if (second == null) Thread.sleep(100)
                }
            }
            val added = requireNotNull(second) { "Overlay display did not appear" }
            assertFalse(added.private)
            assertEquals(SurfaceClass.Usable, UsableSurfaces.classify(added))
            // Built-in versus external is not public for a non-default display: unknown, never guessed.
            assertEquals(Observed.Unknown(UnknownReason.NotExposed), added.builtIn)
            assertTrue(UsableSurfaces.offersArrangementSetup(observer.observe()))
        } finally {
            shell("settings delete global overlay_display_devices")
            repeat(50) { if (observer.observe().displays.size > before.size) Thread.sleep(100) }
        }
        assertFalse(UsableSurfaces.offersArrangementSetup(observer.observe()))
    }

    @Test fun requestedPermissionsMatchReviewedSurface() {
        val requested = context.packageManager.getPackageInfo(context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        // Hardware observation needs no permission. The app's platform permissions are exactly those Doug approved: the
        // microphone for push-to-talk (2026-09-25; IMPLEMENTATION-BASELINE-29) and the background scan's foreground service
        // and notification (2026-09-26; IMPLEMENTATION-BASELINE-38); the BBS's internet, special-use service type and network
        // state (DOC-26.05; IMPLEMENTATION-BASELINE-74), optional owner-enabled shared-storage browsing (baseline275), and
        // handing this app's own confirmed update to Android's installer (Doug 2026-09-24; baseline 495).
        // Declaring all-files access does not grant it. The other is the build's signature-protected receiver guard.
        val approved = setOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.FOREGROUND_SERVICE,
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.POST_NOTIFICATIONS",
            android.Manifest.permission.INTERNET, "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            android.Manifest.permission.ACCESS_NETWORK_STATE, "android.permission.ACCESS_LOCAL_NETWORK",
            android.Manifest.permission.MANAGE_EXTERNAL_STORAGE, android.Manifest.permission.REQUEST_INSTALL_PACKAGES,
            android.Manifest.permission.REQUEST_DELETE_PACKAGES, "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            // Share Goldenage's hotspot on Android 13+ (baseline 1070): never for location.
            "android.permission.NEARBY_WIFI_DEVICES", android.Manifest.permission.CHANGE_WIFI_STATE,
            // The Library's own task brought forward on Play, never another app's (INV-851, baseline 1161).
            android.Manifest.permission.REORDER_TASKS)
        assertTrue(requested.toString(), requested.all { it in approved || it.endsWith("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") })
    }
}
