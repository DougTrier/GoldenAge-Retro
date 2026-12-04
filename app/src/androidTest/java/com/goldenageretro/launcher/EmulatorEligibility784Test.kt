/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Metadata and intent checks only: no emulator process, personal game or stored choice is touched. */
@RunWith(AndroidJUnit4::class)
class EmulatorEligibility784Test {
    @Before fun admitOperator() {
        assumeTrue("explicit eligibility operator784",
            InstrumentationRegistry.getArguments().getString("route784-mode") == "operator")
        assertEquals("com.goldenageretro.launcher.proof",
            InstrumentationRegistry.getInstrumentation().targetContext.packageName)
    }

    @Test fun integratedFlycastUsesTheSameQualifiedContractInRelease() {
        assertTrue(EmulatorRoutes.ALL.any { it.id == "flycast.view" })
        assertEquals(EmulatorRoutes.ALL.single { it.id == "flycast.view" },
            EmulatorRoutes.RELEASE_ROUTES.single { it.id == "flycast.view" })
    }

    @Test fun everyOtherReleaseRecordAndItsOrderSurvive() {
        val all = EmulatorRoutes.ALL
        val release = EmulatorRoutes.RELEASE_ROUTES
        val ids = release.map { it.id }
        assertEquals(emptySet<String>(), all.map { it.id }.toSet() - ids.toSet())
        assertTrue(all.map { it.id }.containsAll(ids))
        assertEquals(ids.size, ids.toSet().size)
        val positions = release.map { route ->
            val original = all.single { it.id == route.id }
            assertEquals(original, route)
            all.indexOf(original)
        }
        assertEquals(positions.sorted(), positions)
    }

    @Test fun debugUsesReviewedDocumentContractWithTaskReset() {
        assertTrue(EmulatorRoutes.offered().any { it.id == "flycast.view" })
        val route = EmulatorRoutes.offered().single { it.id == "flycast.view" }
        val intent = checkNotNull(EmulatorRoutes.intent(route,
            "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            "primary:Download/Route784.chd", android.net.Uri.parse("content://example.invalid/game")))
        assertEquals("com.flycast.emulator", intent.component?.packageName)
        assertEquals("com.flycast.emulator.MainActivity", intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("content://example.invalid/game", intent.dataString)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP, intent.flags)
        assertEquals(intent.data, intent.clipData?.getItemAt(0)?.uri)
    }
}
