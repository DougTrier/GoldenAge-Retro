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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end real-hardware controller & UI regression test for Settings › Emulators Hub:
 * verifies pinned Settings hint bar, Emulators Hub entry focus, and L1/R1 bumper tab switching.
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

    @Test fun settingsHintBarAndEmulatorsHubBumperNavigationWorkEndToEnd() {
        await("Settings tab visible") { drawn(text(R.string.settings)) }
        ui.onNode(hasText(text(R.string.settings)) and hasClickAction()).performClick()

        await("Settings Emulators button visible") { drawn(text(R.string.emulators_tile)) }
        await("Settings pinned GamepadHintBar visible") { drawn(text(R.string.hint_settings_bar)) }

        ui.onNode(hasText(text(R.string.emulators_tile)) and hasClickAction()).performClick()
        await("Emulators Hub tabs visible") {
            drawn(text(R.string.emulators_hub_tab_installed)) && drawn(text(R.string.emulators_hub_tab_systems))
        }
        await("Emulators Hub finishes initial scan") {
            drawn(text(R.string.hint_emulators_bar)) || drawn(text(R.string.hint_emulators_grant_bar))
        }

        // R1 switches cleanly to By System tab.
        pressKey(KeyEvent.KEYCODE_BUTTON_R1)
        await("R1 switches to By System hint bar") { drawn(text(R.string.hint_emulators_systems_bar)) }

        // L1 switches cleanly back to Installed tab.
        pressKey(KeyEvent.KEYCODE_BUTTON_L1)
        await("L1 returns to Installed hint bar") {
            drawn(text(R.string.hint_emulators_bar)) || drawn(text(R.string.hint_emulators_grant_bar))
        }
    }

    companion object {
        private const val WAIT_MS = 15_000L
    }
}
