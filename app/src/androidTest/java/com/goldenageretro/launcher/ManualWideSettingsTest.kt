/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SETTINGS_MESSAGE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The wide Manual workspace's Settings pane (baseline 532; INV-437): from 600 dp wide the Manual and Settings stand
 * side by side, and each section button in that Settings pane opens its section on the Settings page exactly as the
 * compact pane's does. Before baseline 532 the wide pane was given no section handler, so Arrange your screens, Voice
 * search and Advanced did nothing there. Since the October 13 workspace (IMP-13.02), Arrange and Advanced open in place
 * beside the Manual and Voice search on the Settings page (INV-437 as amended in baseline 664); opening one in place
 * crashed the app on an unbounded second scroll until baseline 664 (INV-563). Profile: a wide shell at ordinary text
 * size (the runner sets the emulator to 1920x1080 at density 320, 960 x 540 dp, and resets it afterwards).
 */
@RunWith(AndroidJUnit4::class)
class ManualWideSettingsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val shell = ManualReadingShellFixture(ui)

    /** Opens the wide Manual, presses [label] in its Settings pane and checks Settings opened on that section. */
    private fun pressOpensItsSection(label: String) {
        shell.openManual()
        shell.assertProfile(compact = false)
        shell.await("the wide workspace shows its Settings pane beside the Manual") {
            shell.drawn(MANUAL_TITLE) && shell.drawn(SETTINGS_MESSAGE)
        }
        shell.button(label).performScrollTo().performClick()
        expect("pressing $label leaves the Manual for Settings") { !shell.drawn(MANUAL_TITLE) && settingsTabSelected() }
        assertFalse("$label opened its section, not the Settings panel", shell.drawn(SETTINGS_MESSAGE))
        assertFalse("$label opened its section, not Settings' tiles", shell.drawn(TILE_LINE))
    }

    /** The behaviour under test, given a bounded time; unlike the fixture's prerequisites, a miss here is the defect. */
    private fun expect(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("$what within $WAIT_MS ms", met)
    }

    private fun tabSelected(label: String) = ui.onAllNodes(hasText(label) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
        SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().isNotEmpty()

    private fun settingsTabSelected() = ui.onAllNodes(hasText(SETTINGS) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and
        SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().isNotEmpty()

    /** Presses [label] in the wide Settings pane and checks its section opened in place, beside the Manual. */
    private fun pressOpensItsSectionInPlace(label: String, sectionText: String) {
        shell.openManual()
        shell.assertProfile(compact = false)
        shell.await("the wide workspace shows its Settings pane beside the Manual") {
            shell.drawn(MANUAL_TITLE) && shell.drawn(SETTINGS_MESSAGE)
        }
        shell.button(label).performScrollTo().performClick()
        // The Manual stays in front; with Follow settings on its pane may move to the section's own topic, so its list
        // title is not required.
        expect("pressing $label opens it in place, beside the Manual") {
            tabSelected(MANUAL) && shell.drawn(BACK_TO_SETTINGS) && shell.drawn(sectionText)
        }
        assertFalse("$label replaced the Settings panel", shell.drawn(SETTINGS_MESSAGE))
    }

    // 01
    @Test fun arrangeInTheWidePaneOpensArrange() = pressOpensItsSectionInPlace(ARRANGE, ARRANGE_SECTION)

    // 02
    @Test fun voiceSearchInTheWidePaneOpensVoiceSearch() = pressOpensItsSection(VOICE)

    // 03
    @Test fun advancedInTheWidePaneOpensAdvanced() = pressOpensItsSectionInPlace(ADVANCED, ADVANCED_SECTION)

    private companion object {
        const val SETTINGS = "Settings"
        const val WAIT_MS = 10_000L
        const val ARRANGE = "Arrange your screens"
        const val VOICE = "Voice search"
        const val ADVANCED = "Advanced"
        const val BACK_TO_SETTINGS = "Back to Settings"
        const val MANUAL = "Manual"
        const val ARRANGE_SECTION = "One screen is in use"
        const val ADVANCED_SECTION = "Clear games database"
        const val TILE_LINE = "Which screen shows games and which shows your library"
    }
}
