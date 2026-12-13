/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercise the installed and per-system views using bumpers on handhelds and touch on devices
 * without a controller. Probe the input devices independently of the activity's hint visibility.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorsHubControllerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = ui.activity

    private fun text(id: Int) = context.getString(id)
    private fun drawn(value: String) =
        ui.onAllNodes(hasText(value), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(what: String, condition: () -> Boolean) {
        try {
            ui.waitUntil(WAIT_MS) { condition() }
        } catch (_: ComposeTimeoutException) {
            throw AssertionError("$what within $WAIT_MS ms")
        }
    }

    private fun pressKey(keyCode: Int) {
        ui.runOnUiThread {
            val now = SystemClock.uptimeMillis()
            ui.activity.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            ui.activity.dispatchKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private fun assertNoHints() {
        val hints = hasText(text(R.string.hint_settings_bar)) or hasText(text(R.string.hint_emulators_bar)) or
            hasText(text(R.string.hint_emulators_grant_bar)) or hasText(text(R.string.hint_emulators_systems_bar))
        ui.onAllNodes(hints, useUnmergedTree = true).assertCountEquals(0)
    }

    private fun tapTab(label: Int) {
        ui.onNode(hasText(text(label)) and hasClickAction()).assertIsDisplayed().performTouchInput { click() }
    }

    private fun assertContent(installed: Boolean) {
        val installedRows = hasText(text(R.string.emulators_hub_none_installed)) or
            hasText(text(R.string.emulators_hub_manage))
        val systemRows = hasText(text(R.string.emulators_hub_default_none)) or
            hasText(context.getString(R.string.emulators_hub_default_label, ""), substring = true)
        val rows = if (installed) installedRows else systemRows
        val tab = if (installed) R.string.emulators_hub_tab_installed else R.string.emulators_hub_tab_systems
        await("Content for ${text(tab)}") {
            ui.onAllNodes(rows, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val first = ui.onAllNodes(rows, useUnmergedTree = true).onFirst()
        if (!first.isDisplayed()) first.performScrollTo()
        first.assertIsDisplayed()
        ui.onAllNodes(if (installed) systemRows else installedRows, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun settingsHintBarAndEmulatorsHubBumperNavigationWorkEndToEnd() {
        val controller = AndroidControllerProbe.detectRealControllers().any { it.hasFaceButtons }
        await("Settings tab visible") { drawn(text(R.string.settings)) }
        ui.onNode(hasText(text(R.string.settings)) and hasClickAction()).performClick()

        await("Settings Emulators button visible") { drawn(text(R.string.emulators_tile)) }
        if (controller) {
            await("Settings pinned GamepadHintBar visible") { drawn(text(R.string.hint_settings_bar)) }
        } else assertNoHints()

        ui.onNode(hasText(text(R.string.emulators_tile)) and hasClickAction()).performClick()
        await("Emulators Hub tabs visible") {
            drawn(text(R.string.emulators_hub_tab_installed)) && drawn(text(R.string.emulators_hub_tab_systems))
        }
        assertContent(installed = true)
        if (!controller) {
            assertNoHints()
            tapTab(R.string.emulators_hub_tab_systems)
            assertContent(installed = false)
            assertNoHints()
            tapTab(R.string.emulators_hub_tab_installed)
            assertContent(installed = true)
            assertNoHints()
            return
        }
        await("Installed hint bar") {
            drawn(text(R.string.hint_emulators_bar)) || drawn(text(R.string.hint_emulators_grant_bar))
        }

        // R1 switches cleanly to By System tab.
        pressKey(KeyEvent.KEYCODE_BUTTON_R1)
        await("R1 switches to By System hint bar") { drawn(text(R.string.hint_emulators_systems_bar)) }
        assertContent(installed = false)

        // L1 switches cleanly back to Installed tab.
        pressKey(KeyEvent.KEYCODE_BUTTON_L1)
        await("L1 returns to Installed hint bar") {
            drawn(text(R.string.hint_emulators_bar)) || drawn(text(R.string.hint_emulators_grant_bar))
        }
        assertContent(installed = true)
    }

    companion object {
        private const val WAIT_MS = 15_000L
    }
}
