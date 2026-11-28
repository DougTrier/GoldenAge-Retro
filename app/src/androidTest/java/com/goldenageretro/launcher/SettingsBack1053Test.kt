/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1053 (INV-639). Doug, 2026-10-28: "Back button should always return to the screen it came from". The
 * surface run found Back from any Settings section always showed "Library and files", whatever group the person came
 * from. Now Back returns to the tile that was opened, shown in its own group, with the controller on it. Forced red:
 * before the fix, Back shows "Library and files" and the ScreenScraper tile is not on screen.
 */
@RunWith(AndroidJUnit4::class)
class SettingsBack1053Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun press(text: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val node = ui.onAllNodesWithText(text).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        ui.waitForIdle()
    }

    private fun shown(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun backFromASectionReturnsToItsTileInItsGroup() {
        val tab = context.getString(R.string.settings)
        ui.waitUntil(30_000) { ui.onAllNodesWithText(tab).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        press(tab)
        val online = context.getString(R.string.settings882_online)
        press(context.getString(R.string.settings882_library) + " ▾")
        press(online)
        ui.waitUntil(10_000) { shown("$online ▾") }
        val scraper = context.getString(R.string.scraper_title)
        press(scraper)
        ui.waitUntil(10_000) { !shown("$online ▾") }
        // As a controller user: a D-pad press inside the section, then Back (Android shows no focus in touch mode).
        val keys = InstrumentationRegistry.getInstrumentation()
        keys.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        ui.waitForIdle()
        Espresso.pressBack()
        ui.waitUntil(10_000) { shown(scraper) }
        assertTrue("Back shows the group the person came from", shown("$online ▾"))
        val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        ui.waitUntil(5_000) {
            ui.onAllNodes(focused).fetchSemanticsNodes().any { node ->
                hasText(scraper, substring = true).matches(node) ||
                    node.children.any { hasText(scraper, substring = true).matches(it) }
            }
        }
    }
}
