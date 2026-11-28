/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchReport
import com.goldenageretro.launcher.launch.LaunchReports
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.20, INV-782 through the game's own Launch reports window: a launch that reached its emulator says so, with
 * when Goldenage was back; one stopped first says what stopped it, in the launcher's own words; Keep holds a report.
 */
@RunWith(AndroidJUnit4::class)
class LaunchReportDialog1118Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val folder = File(app.cacheDir, "launch-reports-dialog-1118-${UUID.randomUUID()}")
    private val gameId = UUID.randomUUID().toString()
    private val now = System.currentTimeMillis()

    @After fun clean() { folder.deleteRecursively() }

    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)

    @Test fun reachedAndStoppedLaunchesAreToldApartAndOneCanBeKept() {
        val store = LaunchReports(folder) { now }
        val reached = LaunchReport(LaunchReports.newId(), gameId, "psp", "Star Racer", now - 600_000, true, null, null,
            "PPSSPP", "org.ppsspp.ppsspp", "1.18.1", "ppsspp.view", "android.intent.action.VIEW · data content", "launch-1",
            returnedMillis = now - 600_000 + 95_000)
        val stopped = LaunchReport(LaunchReports.newId(), gameId, "psp", "Star Racer", now - 60_000, false,
            LaunchOutcome.Reason.EmulatorRefused.name, null, "PPSSPP", "org.ppsspp.ppsspp", "1.18.1", "ppsspp.view", null, null)
        assertTrue(store.write(reached)); assertTrue(store.write(stopped))
        ui.setContent { LaunchReportDialog(theme, gameId, store) {} }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.report1118_handed_over, "PPSSPP"))).fetchSemanticsNodes().isNotEmpty() }
        val why = launchMessage(app.resources, stopped.refusal()!!, "PlayStation Portable")!!
        assertTrue("the refusal is said as the launcher says it", why.contains("PPSSPP"))
        ui.onNode(hasText(text(R.string.report1118_back, "01:35"))).assertExists()
        ui.onAllNodes(hasText(text(R.string.report1118_stopped, ""), substring = true)).fetchSemanticsNodes().let {
            assertTrue("one launch stopped before handoff", it.size == 1)
        }
        screenshot("report1118-open")
        // Keep the reached one: its button turns to Let go and the store holds it past seven days.
        ui.onAllNodes(hasText(text(R.string.report1118_keep)))[1].performScrollTo().performClick()
        ui.waitUntil(10_000) { store.forGame(gameId).any { it.kept } }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.report1118_let_go))).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the older, reached launch is the kept one", store.forGame(gameId).single { it.kept }.id == reached.id)
        screenshot("report1118-kept")
    }

    @Test fun aGameWithNoRecentLaunchSaysSo() {
        ui.setContent { LaunchReportDialog(theme, gameId, LaunchReports(folder) { now }) {} }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.report1118_none))).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun screenshot(name: String) {
        ui.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(app.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
