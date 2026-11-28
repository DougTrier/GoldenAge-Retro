/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.HeaderHarness.Companion.APPS
import com.goldenageretro.launcher.HeaderHarness.Companion.APPS_TITLE
import com.goldenageretro.launcher.HeaderHarness.Companion.FOLDERS
import com.goldenageretro.launcher.HeaderHarness.Companion.MANUAL
import com.goldenageretro.launcher.HeaderHarness.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.HeaderHarness.Companion.SEARCH
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS_TILE_LINE
import com.goldenageretro.launcher.HeaderHarness.Companion.TABS
import com.goldenageretro.launcher.HeaderHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The header in the other planned profiles (baseline 172; INV-19/23/44/51/52/65/191): with twice-size text on a 320 dp
 * phone every tab stays whole and reachable, Settings and the Manual open and Back returns, and the Manual keeps a
 * usable, scrollable page; at ordinary size on a 360 dp phone and a 960 dp screen the five tabs share one row as
 * before, open their pages only when pressed, and Settings always opens on its tiles. Profiles: 01–04 F2_320, 05–06
 * P360, 07–08 W960.
 */
@RunWith(AndroidJUnit4::class)
class HeaderProfilesTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val header = HeaderHarness(ui)

    private fun shown(profile: Profile) {
        header.show()
        header.assertProfile(profile)
    }

    /** At ordinary size the five tabs fit on one row, each whole and on screen. */
    private fun assertOneRowOfWholeTabs() {
        header.assertEveryTabReachable()
        val top = header.tabTop(TABS.first())
        for (label in TABS) assertEquals("the $label tab shares the tabs' one row", top, header.tabTop(label), 1f)
        assertEquals("the tabs keep their reading order", TABS, header.tabOrder())
    }

    /** Nothing opens before a press; one press opens Apps and leaves Library once. */
    private fun assertOnlyAPressOpens() {
        assertEquals("nothing leaves Library before a press", 0, header.departures.get())
        header.open(APPS) { it.drawn(APPS_TITLE) }
        assertEquals("one press is one departure", 1, header.departures.get())
        header.assertNoDispatch("after opening Apps")
    }

    // 01
    @Test fun narrowTwiceSizeLabelsAreWholeAndReachable() {
        shown(Profile.F2_320)
        header.assertEveryTabReachable()
    }

    // 02
    @Test fun narrowTwiceSizeSettingsOpensWhenPressed() {
        shown(Profile.F2_320)
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        assertEquals("one press is one departure", 1, header.departures.get())
        header.assertNoDispatch("after opening Settings")
    }

    // 03
    @Test fun narrowTwiceSizeManualOpensAndBackReturns() {
        shown(Profile.F2_320)
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        header.back()
        assertTrue("Back returns to the Library", header.drawn(SEARCH))
    }

    // 04
    @Test fun narrowTwiceSizeManualKeepsAUsableScrollingPage() {
        shown(Profile.F2_320)
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        assertTrue("the Manual keeps a page to read in", header.manualScroller().size.height > 0)
        val (value, max) = header.scrollManualToEnd()
        assertTrue("the Manual's end is reachable", max > 0f && value == max)
        header.assertEveryTabReachable()
    }

    // 05
    @Test fun phoneTabsShareOneRowWhole() {
        shown(Profile.P360)
        assertOneRowOfWholeTabs()
    }

    // 06
    @Test fun phoneTabsOpenOnlyWhenPressed() {
        shown(Profile.P360)
        assertOnlyAPressOpens()
    }

    // 07
    @Test fun wideTabsShareOneRowWhole() {
        shown(Profile.W960)
        assertOneRowOfWholeTabs()
    }

    // 08
    @Test fun wideSettingsAlwaysOpensOnItsTiles() {
        shown(Profile.W960)
        assertOnlyAPressOpens()
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        ui.onNodeWithText(FOLDERS).performClick()
        header.await("a Settings section opens") { !header.drawn(SETTINGS_TILE_LINE) }
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        assertTrue("Settings opens on its tiles, not the earlier section", header.drawn(SETTINGS_TILE_LINE))
    }
}
