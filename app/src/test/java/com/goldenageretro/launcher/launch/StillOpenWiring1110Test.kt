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

/** INV-770: The shell consumes a single return without managing another app. */
class StillOpenWiring1110Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    private fun source(path: String) = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/$path").readText()

    @Test fun oneReturnClaimRestoresBothSurfacesWithoutPrompting() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val main = source("FoundationShell.kt")
        org.junit.Assert.assertEquals(1, Regex(Regex.escape("returnedOnce()")).findAll(main).count())
        assertTrue("a claimed return can restore the deck",
            "if (returned != null) owner.onGameReturned?.invoke()" in main)
        assertTrue("voice uses the same claim", "returned?.takeIf { it.returnSurface == RETURN_VOICE }" in main)
        for (path in listOf("FoundationShell.kt", "ThorDeckBus.kt", "launch/GameLauncher.kt")) {
            assertFalse(path, "StillOpenNotice" in source(path))
        }
    }

    @Test fun goldenageNeverStopsAnotherAppItself() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        for (path in listOf("FoundationShell.kt", "launch/GameLauncher.kt", "launch/EmulatorRoutes.kt")) {
            val code = source(path)
            for (forbidden in listOf("killBackgroundProcesses", "forceStopPackage", "am force-stop",
                "Process.killProcess", "getRunningTasks(", "getRunningAppProcesses(")) {
                assertFalse("$path uses $forbidden", forbidden in code)
            }
        }
    }
}
