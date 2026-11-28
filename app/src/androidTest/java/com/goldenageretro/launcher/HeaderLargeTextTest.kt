/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.HeaderHarness.Companion.APPS
import com.goldenageretro.launcher.HeaderHarness.Companion.APPS_TITLE
import com.goldenageretro.launcher.HeaderHarness.Companion.BBS
import com.goldenageretro.launcher.HeaderHarness.Companion.BBS_OFF
import com.goldenageretro.launcher.HeaderHarness.Companion.BBS_ON
import com.goldenageretro.launcher.HeaderHarness.Companion.LIBRARY
import com.goldenageretro.launcher.HeaderHarness.Companion.MANUAL
import com.goldenageretro.launcher.HeaderHarness.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.HeaderHarness.Companion.SEARCH
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS_MESSAGE
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS_PANE
import com.goldenageretro.launcher.HeaderHarness.Companion.SETTINGS_TILE_LINE
import com.goldenageretro.launcher.HeaderHarness.Companion.TABS
import com.goldenageretro.launcher.HeaderHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-22.
/**
 * The five header tabs with twice-size text on a 360 dp phone (baseline 172; INV-19/23/24/44/48/51/52/65/66/127/131):
 * every tab opens its page by touch, every label is read whole with its whole activation area on screen, the current
 * tab is marked and the tabs keep their reading order, the header stays reachable after the long Manual is scrolled,
 * Back and the compact Manual/Settings switch still work, a key press on a focused tab opens it, and drawing or
 * focusing alone opens nothing. Profile F2_360 throughout.
 */
@RunWith(AndroidJUnit4::class)
class HeaderLargeTextTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val header = HeaderHarness(ui)

    @Before fun showTheShellAtTwiceSize() {
        header.show()
        header.assertProfile(Profile.F2_360)
    }

    @After fun restoreTouchMode() {
        header.restoreTouchMode()
    }

    // 01
    @Test fun theBbsTabOpensTheBbs() {
        header.open(BBS) { it.drawn(BBS_OFF) || it.drawn(BBS_ON) }
        assertEquals("leaving Library is one departure", 1, header.departures.get())
        header.assertNoDispatch("after opening the BBS")
    }

    // 02
    @Test fun theLibraryTabOpensTheLibrary() {
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        header.open(LIBRARY) { it.drawn(SEARCH) }
        header.assertNoDispatch("after returning to the Library")
    }

    // 03
    @Test fun theAppsTabOpensApps() {
        header.open(APPS) { it.drawn(APPS_TITLE) }
        header.assertNoDispatch("after opening Apps")
    }

    // 04
    @Test fun theManualTabOpensTheManual() {
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        header.assertNoDispatch("after opening the Manual")
    }

    // 05
    @Test fun theSettingsTabOpensSettings() {
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        assertEquals("leaving Library is one departure", 1, header.departures.get())
        header.assertNoDispatch("after opening Settings")
    }

    // 06
    @Test fun everyLabelIsWholeAndEveryTabIsOnScreen() = header.assertEveryTabReachable()

    // 07
    @Test fun theCurrentTabIsMarkedAndTheTabsKeepTheirOrder() {
        assertEquals("the tabs keep their reading order", TABS, header.tabOrder())
        assertTrue("Library is marked current at start", header.isCurrent(LIBRARY))
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        assertTrue("Settings is marked current once open", header.isCurrent(SETTINGS))
        for (other in TABS - SETTINGS) assertFalse("$other is not marked current", header.isCurrent(other))
    }

    // 08
    @Test fun theHeaderStaysReachableAfterTheLongManualIsScrolled() {
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        val (value, max) = header.scrollManualToEnd()
        assertTrue("prerequisite: the Manual scrolled to its end", max > 0f && value == max)
        header.assertEveryTabReachable()
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
    }

    // 09
    @Test fun backFromSettingsReturnsToTheLibrary() {
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
        header.back()
        assertTrue("Back returns to the Library", header.drawn(SEARCH))
        header.assertActivationOnScreen(SETTINGS)
    }

    // 10
    @Test fun theCompactSwitchAndTheSettingsTabStayReachable() {
        header.open(MANUAL) { it.drawn(MANUAL_TITLE) }
        header.assertButtonOnScreen(SETTINGS_PANE)
        header.button(SETTINGS_PANE).performClick()
        assertTrue("the switch shows the Settings pane", header.drawn(SETTINGS_MESSAGE))
        header.assertActivationOnScreen(SETTINGS)
        header.open(SETTINGS) { it.drawn(SETTINGS_TILE_LINE) }
    }

    // 11
    @Test fun aKeyPressOnAFocusedTabOpensIt() {
        header.keyboardMode()
        assertTrue("prerequisite: leaving touch mode opened nothing", header.drawn(SEARCH))
        header.focus(SETTINGS)
        header.tab(SETTINGS).performKeyInput { pressKey(Key.Enter) }
        header.await("Settings opens from its focused tab") { header.drawn(SETTINGS_TILE_LINE) }
        header.enterPageByKeyboard()
        assertTrue("page-entry focus movement opens nothing", header.drawn(SETTINGS_TILE_LINE))
        header.focus(MANUAL)
        header.tab(MANUAL).performKeyInput { pressKey(Key.Enter) }
        header.await("the Manual opens from its focused tab") { header.drawn(MANUAL_TITLE) }
        header.assertNoDispatch("after opening tabs by key")
    }

    // 12
    @Test fun drawingAndFocusingAloneOpenNothing() {
        header.keyboardMode()
        for (label in TABS) header.focus(label)
        assertTrue("focusing every tab leaves the Library open", header.drawn(SEARCH))
        assertEquals("no departure from Library", 0, header.departures.get())
        header.assertNoDispatch("after focusing every tab")
    }
}
