/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualHelpHarness.Companion.ANDROID_HOME
import com.goldenageretro.launcher.ManualHelpHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.ManualHelpHarness.Companion.HOME_UNAVAILABLE
import com.goldenageretro.launcher.ManualHelpHarness.Companion.MANUAL
import com.goldenageretro.launcher.ManualHelpHarness.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SEARCH
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SETTINGS_MESSAGE
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SETTINGS_PANE
import com.goldenageretro.launcher.ManualHelpText.ARTWORK
import com.goldenageretro.launcher.ManualHelpText.HOME
import com.goldenageretro.launcher.ManualHelpText.LEAVING
import com.goldenageretro.launcher.ManualHelpText.UNAVAILABLE
import com.goldenageretro.launcher.ManualHelpText.UNAVAILABLE_TITLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-27.
/**
 * Reading the bundled Manual is passive and its routes are unchanged (baseline 167;
 * INV-19/21/23/24/44/48/51/52/65/66/127/131/321): reading and scrolling call nothing; the last topic is reached
 * through the shell's own scroll while the header tabs stay on screen; Back returns to Library; the compact Settings
 * switch keeps the Manual; wide screens show the Manual left of Settings at equal width with Android Home settings
 * unpressed until pressed; twice-size text wraps and stays reachable. Only the shell's own Home settings and
 * Library-departure callbacks are counted. Profiles: 13–17 and 24 P360, 18–19 W960, 20–23 F2.
 */
@RunWith(AndroidJUnit4::class)
class ManualHelpInteractionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var manual: ManualHelpHarness

    @Before fun showTheShell() {
        manual = ManualHelpHarness(ui)
        manual.show()
    }

    private val tabs = listOf("BBS", "Library", "Apps", MANUAL, "Settings")

    private fun assertTabsOnScreen(moment: String) = tabs.forEach {
        assertTrue("the $it tab is on screen $moment", manual.tab(it).isDisplayed())
    }

    // 13
    @Test fun readingTheManualCallsNoHomeSettings() {
        manual.assertCompact()
        manual.openManual()
        ManualHelpText.HEADINGS.forEach { manual.reach(it) }
        manual.assertNoHome("after reading every topic")
        assertEquals("one departure from Library", 1, manual.departures.get())
    }

    // 14
    @Test fun theLastTopicIsReachedThroughTheShellsScroll() {
        manual.assertCompact()
        manual.openManual()
        assertTrue("the Manual scrolls", manual.scroller() != null)
        val last = manual.reach(ARTWORK)
        assertTrue("the choices moved to reach the last topic", manual.scrolled() > 0f)
        assertTrue("the last topic ends on screen",
            last.positionInRoot.y + last.size.height <= ui.onMainRoot().fetchSemanticsNode().size.height + EDGE_PX)
        manual.assertNoHome("after scrolling")
    }

    // 15
    @Test fun backFromTheManualReturnsToLibrary() {
        manual.assertCompact()
        manual.openManual()
        manual.reach(ARTWORK)
        manual.back()
        assertTrue("Back returns to the Library", manual.drawn(SEARCH))
        assertFalse("the Manual is closed", manual.drawn(MANUAL_TITLE))
        assertEquals("one departure from Library", 1, manual.departures.get())
        manual.assertNoHome("after Back")
    }

    // 16
    @Test fun everyTabStaysReachableWhileReading() {
        manual.assertCompact()
        manual.openManual()
        manual.reach(ARTWORK)
        assertTabsOnScreen("with the last topic in view")
        manual.tab("Library").performClick()
        assertTrue("the Library tab still opens the Library", manual.drawn(SEARCH))
        manual.assertNoHome("after changing pages")
    }

    // 17
    @Test fun theCompactSwitchShowsSettingsAndBringsTheManualBack() {
        manual.assertCompact()
        manual.openManual()
        manual.button(SETTINGS_PANE).performClick()
        assertTrue("the switch shows Settings", manual.drawn(SETTINGS_MESSAGE))
        assertFalse("the Manual gives way to Settings", manual.drawn(MANUAL_TITLE))
        manual.button(MANUAL).performClick()
        assertTrue("the switch brings the Manual back", manual.drawn(MANUAL_TITLE))
        assertEquals("the Manual comes back whole", HOME, manual.paragraphAfter(MANUAL_TITLE))
        manual.reach(ARTWORK)
        manual.assertNoHome("after switching panes")
    }

    // 18
    @Test fun aWideScreenShowsTheManualLeftOfSettingsAtEqualWidth() {
        manual.assertWide()
        manual.openManual()
        assertFalse("a wide screen has no pane switch", manual.drawn(SETTINGS_PANE))
        val help = manual.textNode(HOME)
        val settings = manual.textNode(SETTINGS_MESSAGE)
        assertTrue("the Manual is left of Settings", help.positionInRoot.x < settings.positionInRoot.x)
        assertEquals("both panes give their text the same width",
            manual.layout(help).layoutInput.constraints.maxWidth.toFloat(),
            manual.layout(settings).layoutInput.constraints.maxWidth.toFloat(), EDGE_PX)
        manual.assertNoHome("with both panes shown")
    }

    // 19
    @Test fun aWideScreensHomeSettingsStayUnpressedUntilPressed() {
        manual.assertWide()
        manual.openManual()
        manual.reach(ARTWORK)
        manual.assertNoHome("after reading beside Settings")
        manual.button(ANDROID_HOME).performScrollTo().performClick()
        assertEquals("one explicit press reaches Home settings once", 1, manual.homes.get())
        assertTrue("the unavailable answer is shown", manual.drawn(HOME_UNAVAILABLE))
    }

    // 20
    @Test fun twiceSizeHeadingsWrapWhole() {
        manual.assertTwiceSize()
        manual.openManual()
        val laid = manual.assertEntire("the heading", manual.reach(UNAVAILABLE_TITLE))
        assertTrue("the heading wraps at twice size: ${laid.lineCount} lines", laid.lineCount > 1)
    }

    // 21
    @Test fun twiceSizeLongestRecoveryTextWrapsWhole() {
        manual.assertTwiceSize()
        manual.openManual()
        val laid = manual.assertEntire("the longest recovery text", manual.reach(UNAVAILABLE))
        assertTrue("it wraps at twice size: ${laid.lineCount} lines", laid.lineCount > 1)
        manual.assertReadEndToEnd("the longest recovery text", UNAVAILABLE)
    }

    // 22
    @Test fun twiceSizeArtworkAndLeavingAreReachedWhole() {
        manual.assertTwiceSize()
        manual.openManual()
        manual.assertEntire("Leaving a game", manual.reach(LEAVING))
        manual.assertReadEndToEnd("Leaving a game", LEAVING)
        manual.assertEntire("the artwork topic", manual.reach(ARTWORK))
        manual.assertReadEndToEnd("the artwork topic", ARTWORK)
        manual.assertNoHome("after reading at twice size")
    }

    // 23
    @Test fun twiceSizeTabsAndSwitchStayReachable() {
        manual.assertTwiceSize()
        manual.openManual()
        assertTabsOnScreen("at twice size")
        manual.button(SETTINGS_PANE).performScrollTo().performClick()
        assertTrue("the switch shows Settings at twice size", manual.drawn(SETTINGS_MESSAGE))
        manual.button(MANUAL).performScrollTo().performClick()
        assertTrue("the switch brings the Manual back at twice size", manual.drawn(MANUAL_TITLE))
        manual.assertNoHome("after switching at twice size")
    }

    // 24
    @Test fun repeatedVisitsCallNothingButTheirDepartures() {
        manual.assertCompact()
        repeat(VISITS) {
            manual.openManual()
            manual.reach(ARTWORK)
            manual.tab("Library").performClick()
            manual.await("the Library is shown again") { manual.drawn(SEARCH) }
        }
        assertEquals("one departure per visit", VISITS, manual.departures.get())
        manual.assertNoHome("after $VISITS visits")
    }

    private companion object { const val VISITS = 3 }
}
