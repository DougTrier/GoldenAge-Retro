/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal Main routes on the existing three-file synthetic library; actual input, no replacement composition. */
@RunWith(AndroidJUnit4::class)
class NormalPanels820Test {
    @get:Rule val ui820 = createAndroidComposeRule<MainActivity>()
    private val instrumentation820 = InstrumentationRegistry.getInstrumentation()
    private val context820 get() = instrumentation820.targetContext
    private var touch820: Boolean? = null
    private val store820 get() = PanelChoice(context820)
    private val labels820 get() = listOf(R.string.panels_continue, R.string.panels_added,
        R.string.panels_clock, R.string.panels_achievements)

    @Before fun require820() {
        assertEquals("com.goldenageretro.launcher.proof", context820.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("panels820-mode"))
        assertEquals(3, runBlocking { RandomGameEngine.pool(context820).size })
        assertTrue(store820.save(emptySet()))
        touch820 = ui820.runOnIdle { ui820.activity.window.decorView.isInTouchMode }
        instrumentation820.setInTouchMode(false); instrumentation820.waitForIdleSync()
        header820(R.string.library)
    }

    @After fun restore820() { touch820?.let { instrumentation820.setInTouchMode(it) } }
    private fun text820(id820: Int) = context820.getString(id820)
    private fun tab820(id820: Int) = hasText(text820(id820)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun button820(label820: String) = hasText(label820, ignoreCase = true) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun shown820(label820: String) = ui820.onAllNodes(hasText(label820)).fetchSemanticsNodes().isNotEmpty()
    private fun await820(label820: String) { ui820.waitUntil(15_000) { shown820(label820) } }
    private fun label820(panel820: LibraryPanel, on820: Boolean) = text820(labels820[panel820.ordinal]) + ": " +
        text820(if (on820) R.string.panels_on else R.string.panels_off)

    private fun header820(id820: Int) {
        ui820.waitUntil(20_000) { ui820.onAllNodes(tab820(id820)).fetchSemanticsNodes().isNotEmpty() }
        ui820.onAllNodes(tab820(id820)).onFirst().performClick()
        ui820.waitUntil(10_000) {
            ui820.onAllNodes(tab820(id820) and isSelected()).fetchSemanticsNodes().size == 1
        }
    }

    private fun panels820() {
        header820(R.string.settings)
        // Settings opens on its groups (baseline 882); Panels lives in Look (baseline 1094).
        if (!shown820(text820(R.string.panels_subtitle))) selectSettingsCategory(ui820, SettingsCategory882.LOOK)
        if (!shown820(text820(R.string.panels_subtitle))) {
            ui820.onNode(hasText(text820(R.string.panels_title)) and hasClickAction())
                .performScrollTo().assertIsDisplayed().performClick()
        }
        await820(text820(R.string.panels_subtitle))
        ui820.waitUntil(10_000) { !shown820(text820(R.string.panels818_reading)) }
    }

    private fun platformPanel820() {
        val dropdown820 = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
        ui820.waitUntil(20_000) {
            shown820(text820(R.string.browser_platforms)) ||
                ui820.onAllNodes(dropdown820).fetchSemanticsNodes().isNotEmpty()
        }
        if (!shown820(text820(R.string.browser_platforms))) {
            ui820.onNode(dropdown820 and hasClickAction())
                .assertIsDisplayed().performClick()
        }
        await820(text820(R.string.browser_platforms))
    }

    private fun closePlatformPanel820() {
        if (ui820.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()) {
            press820(KeyEvent.KEYCODE_BACK)
            ui820.waitUntil(5_000) { ui820.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
    }

    private fun key820(code820: Int, action820: Int, down820: Long, flags820: Int = 0) {
        val source820 = when (code820) {
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER -> InputDevice.SOURCE_DPAD
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ENTER -> InputDevice.SOURCE_KEYBOARD
            else -> InputDevice.SOURCE_GAMEPAD
        }
        instrumentation820.sendKeySync(KeyEvent(down820, SystemClock.uptimeMillis(), action820, code820, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags820, source820))
        instrumentation820.waitForIdleSync(); ui820.waitForIdle()
    }

    private fun press820(code820: Int) {
        val down820 = SystemClock.uptimeMillis()
        key820(code820, KeyEvent.ACTION_DOWN, down820); key820(code820, KeyEvent.ACTION_UP, down820)
    }

    private fun focus820(label820: String) {
        val target820 = button820(label820) and isFocused()
        repeat(30) {
            if (ui820.onAllNodes(target820).fetchSemanticsNodes().size == 1) {
                ui820.onNode(target820).assertIsDisplayed()
                return
            }
            press820(KeyEvent.KEYCODE_TAB)
        }
        assertEquals("bounded normal navigation reaches " + label820, 1,
            ui820.onAllNodes(target820).fetchSemanticsNodes().size)
    }

    private fun durable820(expected820: Set<LibraryPanel>) {
        ui820.waitUntil(10_000) { store820.read() == expected820 && !shown820(text820(R.string.manual798_pending)) }
        assertFalse(shown820(text820(R.string.panels_not_saved)))
    }

    @Test fun aFourNormalChoicesConfirmOnReleaseAndSurviveNavigation() {
        panels820(); var expected820 = emptySet<LibraryPanel>()
        for ((index820, panel820) in LibraryPanel.entries.withIndex()) {
            val off820 = label820(panel820, false); await820(off820); focus820(off820)
            val confirm820 = listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A)[index820]
            val cancelled820 = SystemClock.uptimeMillis()
            key820(confirm820, KeyEvent.ACTION_DOWN, cancelled820)
            assertEquals(expected820, store820.read())
            key820(confirm820, KeyEvent.ACTION_UP, cancelled820, KeyEvent.FLAG_CANCELED)
            assertEquals(expected820, store820.read()); assertTrue(shown820(off820))
            val down820 = SystemClock.uptimeMillis()
            key820(confirm820, KeyEvent.ACTION_DOWN, down820); assertEquals(expected820, store820.read())
            key820(confirm820, KeyEvent.ACTION_UP, down820)
            expected820 = expected820 + panel820; durable820(expected820)
            await820(label820(panel820, true))
        }
        header820(R.string.library); panels820()
        for (panel820 in LibraryPanel.entries) {
            ui820.onNode(button820(label820(panel820, true))).performScrollTo().assertIsDisplayed()
        }
        assertEquals(LibraryPanel.entries.toSet(), store820.read())
        header820(R.string.library)
    }

    @Test fun bPopulatedLibraryPanelsSurviveRecreationAndSwitchOffWithoutLosingGames() {
        val games820 = runBlocking { RandomGameEngine.pool(context820) }; val titles820 = games820.map { it.title }
        panels820()
        for (panel820 in listOf(LibraryPanel.RecentlyAdded, LibraryPanel.ClockAndBattery)) {
            ui820.onNode(button820(label820(panel820, false))).performScrollTo().performClick()
            durable820(store820.read() + panel820)
        }
        header820(R.string.library); platformPanel820(); await820(text820(R.string.panels_added))
        val panelRow820 = SemanticsMatcher("panel row, distinct from a game card") {
            it.config.getOrNull(SemanticsProperties.ContentDescription) == null
        }
        for (title820 in titles820.toSet()) {
            val row820 = hasText(title820) and hasClickAction() and panelRow820
            ui820.waitUntil(10_000) {
                ui820.onAllNodes(row820).fetchSemanticsNodes().size == titles820.count { it == title820 }
            }
            repeat(titles820.count { it == title820 }) { ui820.onAllNodes(row820)[it].assertIsDisplayed() }
        }
        val clock820 = SemanticsMatcher("actual clock and battery caption") { node820 ->
            node820.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.contains(" · battery ") && it.text.endsWith("%")
            }
        }
        ui820.waitUntil(10_000) { ui820.onAllNodes(clock820).fetchSemanticsNodes().size == 1 }
        ui820.onNode(clock820).assertIsDisplayed()
        ui820.activityRule.scenario.recreate(); platformPanel820()
        await820(text820(R.string.panels_added))
        ui820.waitUntil(10_000) { ui820.onAllNodes(clock820).fetchSemanticsNodes().size == 1 }
        closePlatformPanel820(); panels820()
        for (panel820 in listOf(LibraryPanel.RecentlyAdded, LibraryPanel.ClockAndBattery)) {
            ui820.onNode(button820(label820(panel820, true))).performScrollTo().performClick()
            ui820.waitUntil(10_000) { panel820 !in store820.read() }
        }
        durable820(emptySet()); header820(R.string.library); platformPanel820()
        ui820.waitUntil(10_000) { !shown820(text820(R.string.panels_added)) }
        assertTrue(ui820.onAllNodes(clock820).fetchSemanticsNodes().isEmpty())
        val after820 = runBlocking { RandomGameEngine.pool(context820) }
        assertEquals(games820.map { it.id }.toSet(), after820.map { it.id }.toSet())
        closePlatformPanel820()
    }

    @Test fun cNormalRecoveryCanBeCancelledAndConfirmedThroughControllerInput() {
        val saved820 = File(context820.filesDir, PanelChoice.SAVED).apply { writeText("Unknown820") }
        assertFalse(store820.save(emptySet()))
        panels820(); await820(text820(R.string.panels818_unreadable))
        focus820(text820(R.string.panels819_reset)); press820(KeyEvent.KEYCODE_BUTTON_A)
        await820(text820(R.string.panels819_keep)); focus820(text820(R.string.panels819_keep))
        press820(KeyEvent.KEYCODE_DPAD_CENTER)
        await820(text820(R.string.panels819_reset)); assertEquals("Unknown820", saved820.readText())
        focus820(text820(R.string.panels819_reset)); press820(KeyEvent.KEYCODE_BUTTON_A)
        await820(text820(R.string.panels819_start)); focus820(text820(R.string.panels819_start))
        press820(KeyEvent.KEYCODE_BUTTON_A); await820(text820(R.string.panels819_ready))
        durable820(emptySet())
        val archive820 = context820.filesDir.listFiles()!!.single { it.name.startsWith("panels-preserved-") }
        assertEquals("Unknown820", File(archive820, PanelChoice.SAVED).readText())
        focus820(label820(LibraryPanel.ClockAndBattery, false)); press820(KeyEvent.KEYCODE_DPAD_CENTER)
        durable820(setOf(LibraryPanel.ClockAndBattery)); header820(R.string.library)
    }
    @Test fun dPopulatedRandomReportsActualEligibilityAndReturnsWithoutLaunching() {
        val games820 = runBlocking { RandomGameEngine.pool(context820) }
        assertTrue("populated fixture has identified games", games820.isNotEmpty())
        press820(KeyEvent.KEYCODE_BUTTON_START); await820(text820(R.string.quick_title))
        focus820(text820(R.string.reel_title)); press820(KeyEvent.KEYCODE_BUTTON_A)
        ui820.waitUntil(15_000) {
            ui820.onAllNodes(button820(text820(R.string.reel_spin))).fetchSemanticsNodes().size == 1
        }
        focus820(text820(R.string.reel_spin))
        val inCabinet820 = hasAnyAncestor(isDialog())
        val play820 = button820(text820(R.string.reel_play)) and inCabinet820
        assertTrue(ui820.onAllNodes(play820).fetchSemanticsNodes().isEmpty())
        press820(KeyEvent.KEYCODE_BUTTON_A)
        ui820.waitUntil(20_000) {
            ui820.onAllNodes(play820).fetchSemanticsNodes().size == 1
        }
        ui820.onNode(play820).assertIsDisplayed()
        assertTrue(games820.any { candidate820 ->
            val description820 = text820(R.string.reel_game) + ": " + ReelLabels.title(candidate820.title)
            ui820.onAllNodes(SemanticsMatcher("landed game belongs to the library pool") { node820 ->
                node820.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    .any { it.equals(description820, ignoreCase = true) }
            }).fetchSemanticsNodes().isNotEmpty()
        })
        press820(KeyEvent.KEYCODE_BACK)
        ui820.waitUntil(10_000) {
            ui820.onAllNodes(button820(text820(R.string.reel_spin))).fetchSemanticsNodes().isEmpty()
        }
        val after820 = runBlocking { RandomGameEngine.pool(context820) }
        assertEquals(games820.map { it.id }.toSet(), after820.map { it.id }.toSet())
        assertTrue(ui820.onAllNodes(tab820(R.string.library) and isSelected()).fetchSemanticsNodes().size == 1)
    }

    @Test fun refusedRandomPlayOpensReadOnlyDetailsAndReturnsToTheCabinet() {
        val games = runBlocking { RandomGameEngine.pool(context820) }
        val exclusions = ReelExclusions(context820)
        val original = checkNotNull(exclusions.read())
        try {
            press820(KeyEvent.KEYCODE_BUTTON_START)
            focus820(text820(R.string.reel_title))
            press820(KeyEvent.KEYCODE_BUTTON_A)
            focus820(text820(R.string.reel_spin))
            press820(KeyEvent.KEYCODE_BUTTON_A)

            val play = button820(text820(R.string.reel_play)) and hasAnyAncestor(isDialog())
            ui820.waitUntil(20_000) { ui820.onAllNodes(play).fetchSemanticsNodes().size == 1 }
            ui820.onNode(play).assertIsDisplayed().performTouchInput { click() }

            val viewGame = button820(text820(R.string.reels_view_game))
            ui820.waitUntil(15_000) { ui820.onAllNodes(viewGame).fetchSemanticsNodes().size == 1 }
            assertTrue("the refusal must name the missing emulator",
                games.any { shown820(context820.getString(R.string.launch_no_emulator, ReelLabels.platform(it.platformId))) })
            ui820.waitUntil(10_000) { exclusions.read()?.keys?.any { it !in original } == true }
            ui820.onNode(viewGame).assertIsDisplayed().performTouchInput { click() }

            val heading = hasTestTag(GAME_HEADING)
            ui820.waitUntil(10_000) { ui820.onAllNodes(heading).fetchSemanticsNodes().size == 1 }
            ui820.onNode(heading).assertIsDisplayed()
            assertTrue(ui820.onAllNodes(hasTestTag(GAME_DROPDOWNS)).fetchSemanticsNodes().isEmpty())
            assertFalse(shown820(text820(R.string.view_keys)))
            val close = button820(text820(R.string.reel_close)) and hasAnyAncestor(isDialog() and hasAnyDescendant(heading))
            assertEquals(1, ui820.onAllNodes(close).fetchSemanticsNodes().size)
            ui820.onNode(close).assertIsDisplayed().performTouchInput { click() }
            ui820.waitUntil(10_000) { ui820.onAllNodes(heading).fetchSemanticsNodes().isEmpty() }
            ui820.onNode(play).assertIsDisplayed()
            assertEquals(games.map { it.id }.toSet(), runBlocking { RandomGameEngine.pool(context820).map { it.id }.toSet() })
        } finally {
            val added = checkNotNull(exclusions.read()).keys - original.keys
            for (system in added) checkNotNull(exclusions.change(system, null))
            assertEquals(original, exclusions.read())
        }
    }

    @Test fun eDpadReachesEveryNormalPanelChoiceWithoutEditing() {
        panels820(); focus820(label820(LibraryPanel.ContinuePlaying, false))
        for (panel820 in LibraryPanel.entries.drop(1)) {
            press820(KeyEvent.KEYCODE_DPAD_DOWN)
            ui820.onNode(button820(label820(panel820, false)) and isFocused()).assertIsDisplayed()
            assertTrue(store820.read().isEmpty())
        }
        for (panel820 in LibraryPanel.entries.dropLast(1).asReversed()) {
            press820(KeyEvent.KEYCODE_DPAD_UP)
            ui820.onNode(button820(label820(panel820, false)) and isFocused()).assertIsDisplayed()
            assertTrue(store820.read().isEmpty())
        }
        header820(R.string.library)
    }

}
