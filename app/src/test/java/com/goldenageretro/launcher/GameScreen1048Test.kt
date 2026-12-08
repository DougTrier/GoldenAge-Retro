/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.apps.GameApps
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Baseline 1048 (INV-620; Doug, 2026-10-27: "if I launch a game it should open on the top screen, the bigger one not
 * the bottom one. Emulators should open on top screen too"): games and emulators opened from the Apps page start on
 * the Library's own screen; other apps and Android's settings stay on the companion (INV-613).
 */
class GameScreen1048Test {
    private fun source(path: String) = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/$path",
        until = "phase 4: the Apps page's state holder")

    @Test fun everyEmulatorGoldenageStartsGamesInIsAGameApp() {
        for (pkg in listOf("com.retroarch.aarch64", "com.retroarch.ra32", "org.ppsspp.ppsspp", "org.dolphinemu.dolphinemu",
                "com.github.stenzek.duckstation", "com.flycast.emulator", "com.dsemu.drastic")) {
            assertTrue("$pkg opens on the Library's screen", GameApps.isEmulator(pkg))
        }
        for (pkg in listOf("com.android.settings", "com.android.chrome", "dev.imranr.obtainium")) {
            assertFalse("$pkg stays on the companion", GameApps.isEmulator(pkg))
        }
    }

    @Test fun anAppsPageGameOrEmulatorStartsOnTheLibrarysScreen() {
        val apps = source("apps/InstalledApps.kt")
        val start = apps.substring(apps.indexOf("private fun startOnCompanion("))
        assertTrue("games and emulators are told apart", start.contains("if (GameApps.isGame(app, entry))"))
        assertTrue("they take the Library's screen", start.contains("CompanionLaunches.gameOptions(app, entry.component)"))
        assertTrue("other apps keep the companion", start.contains("CompanionLaunches.appOptions(app, entry.component)"))
        val library = source("apps/AppLibraryActions.kt").substringAfter("internal object GameApps {")
        assertTrue("tagged or added games count", library.contains("AppLibrary.state(context, entry) != AppLibraryState.NotInLibrary"))
        val launches = source("CompanionLaunches.kt")
        assertTrue("the Library's screen, only beside a companion",
            launches.contains("allowedOn(context, launcherIntent(component), library.takeIf { companion != null })"))
        assertTrue(
            "the shell publishes its own screen",
            source("FoundationShell.kt").contains("CompanionLaunches.publishLibrary(shellView.display?.displayId)"),
        )
    }
}
