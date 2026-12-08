/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-770 wiring, a JVM source check: the notice hangs off the one claim of a return (INV-21), never a second claim, and
 * Goldenage never stops another app itself (no killBackgroundProcesses, no force-stop).
 */
class StillOpenWiring1110Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    private fun source(path: String) = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/$path").readText()

    @Test fun theNoticeUsesTheOneReturnClaim() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val main = source("FoundationShell.kt")
        assertTrue("the claim is read once", "val returned = returnedOnce()" in main)
        assertTrue("the notice reads that claim", "StillOpenNotice.forReturn(context, back.launchId, back.emulatorPackage)" in main)
        assertTrue("voice uses the same claim", "returned?.takeIf { it.returnSurface == RETURN_VOICE }" in main)
        val launcher = source("launch/GameLauncher.kt")
        assertTrue("named only after an acknowledged dispatch", "if (returnRecorded) StillOpenNotice.sent(prepared.launchId, ready.title)" in launcher)
    }

    @Test fun goldenageNeverStopsAnotherAppItself() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val notice = source("launch/StillOpenNotice.kt")
        for (forbidden in listOf("killBackgroundProcesses", "forceStopPackage", "am force-stop", "Process.killProcess")) {
            assertFalse(forbidden, forbidden in notice)
        }
        assertTrue("Android's own page does the closing", "Settings.ACTION_APPLICATION_DETAILS_SETTINGS" in notice)
    }
}
