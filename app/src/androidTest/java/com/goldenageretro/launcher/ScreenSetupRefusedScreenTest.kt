/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ActivityOptions
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A second screen that will not take the setup's window (baseline 564; INV-496): with Goldenage started on an external
 * screen, the built-in screen is the second, and showing Arrange your screens' number window there is refused. The page
 * says Screen 2 isn't available and stays there; it never rebuilds the window in a loop (which grew the app to about
 * 26,000 Views and out of memory in 18 s). Owned disposable emulator only: Root passes goldenageDisplayOverride=avd, and
 * the overlay screen this test adds is removed again (or the setting put back as found).
 */
@RunWith(AndroidJUnit4::class)
class ScreenSetupRefusedScreenTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

    /** Every text on the screens now, for a failure's message. */
    private fun pageText(): String = runCatching {
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.Text].joinToString(" ") }.distinct().joinToString(" | ")
    }.getOrElse { "unreadable: $it" }
    private fun tap(id: Int) {
        ui.waitUntil(10_000) { shown(id) }
        ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst().scrollIfNeeded().performClick()
        ui.waitForIdle()
    }

    /** The app's live Android Views, as Android counts them for the process. */
    private fun views(): Int = Regex("""Views:\s+(\d+)""")
        .find(shell("dumpsys meminfo ${context.packageName}"))?.groupValues?.get(1)?.toInt() ?: -1

    private fun overlay(): Display {
        val manager = context.getSystemService(DisplayManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (true) {
            manager.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }?.let { return it }
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: the overlay screen was not present within 20 s" }
            SystemClock.sleep(100)
        }
    }

    @Test fun aSecondScreenThatRefusesTheSetupWindowIsNotRetriedInALoop() {
        assertEquals("prerequisite: Root passes goldenageDisplayOverride=avd (this test adds an overlay screen)",
            "avd", InstrumentationRegistry.getArguments().getString("goldenageDisplayOverride"))
        assertTrue("prerequisite: an emulator, never a physical device", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val found = shell("settings get global overlay_display_devices").trim()
        try {
            shell("settings put global overlay_display_devices $SCREEN")
            val external = overlay()
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(external.displayId).toBundle()
            ActivityScenario.launch<MainActivity>(intent, options).use { scenario ->
                scenario.onActivity { assertEquals("prerequisite: started on the external screen",
                    external.displayId, it.display?.displayId) }
                ui.waitUntil(20_000) {
                    var focused = false
                    scenario.onActivity { focused = it.hasWindowFocus() }
                    focused
                }
                ui.waitUntil(20_000) { shown(R.string.settings) }
                tap(R.string.settings)
                selectSettingsCategory(ui, SettingsCategory882.DEVICE)
                tap(R.string.arrange_title)
                // Long enough for a loop to pass the limit (it grew about 2,000 Views a second) and short of the out of
                // memory it reaches within seconds, so the check names the loop; Compose advances throughout.
                repeat(SETTLE_STEPS) { runCatching { ui.waitUntil(STEP_MS) { false } } }
                val live = views()
                assertTrue("prerequisite: Android reports the app's Views", live >= 0)
                assertTrue("the refused second screen's window is not rebuilt in a loop ($live Views)", live < MAX_VIEWS)
                // INV-496's words are for a refused screen. The API 37 image refuses the number window on the built-in
                // screen; the API 30 image shows it (October 14), and then the page offers the numbers, never a loop.
                if (shown(R.string.arrange_look)) {
                    assertFalse("numbers shown, so nothing was refused (it says: ${pageText()})",
                        shown(R.string.arrange_unavailable))
                } else {
                    assertTrue("the page says Screen 2 isn't available (it says: ${pageText()})",
                        shown(R.string.arrange_unavailable))
                }
            }
        } finally {
            if (found == "null" || found.isEmpty()) shell("settings delete global overlay_display_devices")
            else shell("settings put global overlay_display_devices $found")
        }
    }

    companion object {
        const val SCREEN = "1280x720/213"
        const val SETTLE_STEPS = 8
        const val STEP_MS = 250L
        const val MAX_VIEWS = 1_500
    }
}
