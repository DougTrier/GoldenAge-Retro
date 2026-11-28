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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualHelpHarness.Companion.MANUAL
import com.goldenageretro.launcher.ManualHelpHarness.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SEARCH
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SETTINGS_MESSAGE
import com.goldenageretro.launcher.ManualHelpHarness.Companion.SETTINGS_PANE
import com.goldenageretro.launcher.ManualSetupText.ALL_HEADINGS
import com.goldenageretro.launcher.ManualSetupText.APPEARANCE
import com.goldenageretro.launcher.ManualSetupText.FOLDERS
import com.goldenageretro.launcher.ManualSetupText.FOLDERS_TITLE
import com.goldenageretro.launcher.ManualSetupText.SCRAPER
import com.goldenageretro.launcher.ManualSetupText.SETUP_HEADINGS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The six setup topics in the actual Manual (baseline 174; INV-19/20/21/22/23/24/40/44/48/51/52/65/66/127/131/321):
 * every heading in reading order with artwork still last; reading and scrolling call nothing; Back, the tabs and the
 * compact switch still work; wide screens keep the Manual left of Settings at equal width; and twice-size text reads
 * the new headings and longest paragraphs whole, end to end. Only the shell's own Home settings and Library-departure
 * callbacks are counted. Profiles: 01–06 P360, 07–08 W960, 09–12 F2.
 */
@RunWith(AndroidJUnit4::class)
class ManualSetupInteractionTest {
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

    // 01
    @Test fun everyHeadingIsInOrderWithArtworkLast() {
        manual.assertCompact()
        manual.openManual()
        val headings = manual.reading().filter { it in ALL_HEADINGS }
        assertEquals("every heading in reading order, the six setup topics just before artwork", ALL_HEADINGS, headings)
        assertEquals("the earlier topics keep their own order", ManualHelpText.HEADINGS,
            headings.filter { it in ManualHelpText.HEADINGS })
        assertEquals("artwork is still the last topic", ManualHelpText.ARTWORK_TITLE, headings.last())
    }

    // 02
    @Test fun readingTheSetupTopicsCallsNothing() {
        manual.assertCompact()
        manual.openManual()
        SETUP_HEADINGS.forEach { manual.reach(it) }
        manual.assertNoHome("after reading every setup topic")
        assertEquals("one departure from Library", 1, manual.departures.get())
    }

    // 03
    @Test fun theLastSetupTopicAndArtworkAreReachedThroughTheShellsScroll() {
        manual.assertCompact()
        manual.openManual()
        assertTrue("the Manual scrolls", manual.scroller() != null)
        manual.reach(APPEARANCE)
        assertTrue("the choices moved to reach the last setup topic", manual.scrolled() > 0f)
        manual.reach(ManualHelpText.ARTWORK)
        manual.assertNoHome("after scrolling to the end")
    }

    // 04
    @Test fun backAfterReadingReturnsToTheLibrary() {
        manual.assertCompact()
        manual.openManual()
        manual.reach(SCRAPER)
        manual.back()
        assertTrue("Back returns to the Library", manual.drawn(SEARCH))
        assertFalse("the Manual is closed", manual.drawn(MANUAL_TITLE))
        manual.assertNoHome("after Back")
    }

    // 05
    @Test fun everyTabStaysReachableWhileReadingTheSetupTopics() {
        manual.assertCompact()
        manual.openManual()
        manual.reach(APPEARANCE)
        assertTabsOnScreen("with the last setup topic in view")
        manual.tab("Library").performClick()
        assertTrue("the Library tab still opens the Library", manual.drawn(SEARCH))
    }

    // 06
    @Test fun theCompactSwitchBringsTheSetupTopicsBack() {
        manual.assertCompact()
        manual.openManual()
        manual.button(SETTINGS_PANE).performClick()
        assertTrue("the switch shows Settings", manual.drawn(SETTINGS_MESSAGE))
        assertFalse("the setup topics give way to Settings", manual.drawn(FOLDERS_TITLE))
        manual.button(MANUAL).performClick()
        assertEquals("the setup topics come back whole", FOLDERS, manual.paragraphAfter(FOLDERS_TITLE))
        manual.assertNoHome("after switching panes")
    }

    // 07
    @Test fun aWideScreenKeepsTheManualLeftOfSettingsAtEqualWidth() {
        manual.assertWide()
        manual.openManual()
        val help = manual.textNode(FOLDERS)
        val settings = manual.textNode(SETTINGS_MESSAGE)
        assertTrue("the Manual is left of Settings", help.positionInRoot.x < settings.positionInRoot.x)
        assertEquals("both panes give their text the same width",
            manual.layout(help).layoutInput.constraints.maxWidth.toFloat(),
            manual.layout(settings).layoutInput.constraints.maxWidth.toFloat(), ManualHelpHarness.EDGE_PX)
        manual.assertNoHome("with both panes shown")
    }

    // 08
    @Test fun aWideScreenReachesEverySetupTopicWhole() {
        manual.assertWide()
        manual.openManual()
        SETUP_HEADINGS.forEach { manual.assertEntire("'$it'", manual.reach(it)) }
        manual.assertEntire("the last setup topic", manual.reach(APPEARANCE))
        manual.assertNoHome("after reading beside Settings")
    }

    // 09
    @Test fun twiceSizeSetupHeadingsWrapWhole() {
        manual.assertTwiceSize()
        manual.openManual()
        for (heading in SETUP_HEADINGS) {
            val laid = manual.assertEntire("'$heading'", manual.reach(heading))
            if (heading == FOLDERS_TITLE) assertTrue("the first setup heading wraps at twice size", laid.lineCount > 1)
        }
    }

    // 10
    @Test fun twiceSizeLongestSetupParagraphsAreReadEndToEnd() {
        manual.assertTwiceSize()
        manual.openManual()
        for ((what, text) in listOf("the folders topic" to FOLDERS, "the ScreenScraper topic" to SCRAPER)) {
            val laid = manual.assertEntire(what, manual.reach(text))
            assertTrue("$what wraps at twice size", laid.lineCount > 1)
            manual.assertReadEndToEnd(what, text)
        }
    }

    // 11
    @Test fun twiceSizeLastSetupTopicAndArtworkAreReadEndToEnd() {
        manual.assertTwiceSize()
        manual.openManual()
        manual.assertEntire("the appearance topic", manual.reach(APPEARANCE))
        manual.assertReadEndToEnd("the appearance topic", APPEARANCE)
        manual.assertReadEndToEnd("the artwork topic", ManualHelpText.ARTWORK)
        manual.assertNoHome("after reading at twice size")
    }

    // 12
    @Test fun twiceSizeTabsAndSwitchStayReachableWithTheSetupTopics() {
        manual.assertTwiceSize()
        manual.openManual()
        manual.reach(SCRAPER)
        assertTabsOnScreen("at twice size with a setup topic in view")
        manual.button(SETTINGS_PANE).performScrollTo().performClick()
        assertTrue("the switch shows Settings at twice size", manual.drawn(SETTINGS_MESSAGE))
        manual.button(MANUAL).performScrollTo().performClick()
        assertTrue("the switch brings the Manual back at twice size", manual.drawn(MANUAL_TITLE))
        manual.assertNoHome("after switching at twice size")
    }
}
