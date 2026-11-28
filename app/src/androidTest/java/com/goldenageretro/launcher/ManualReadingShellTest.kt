/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.MANUAL
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SEARCH
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SETTINGS_MESSAGE
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SETTINGS_PANE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader's place in the actual Manual page survives actual activity recreation (baseline 171;
 * INV-19/21/23/40/44/51/65/90/96/127/131): the middle, the end and the top return to the same place, twice over (decision
 * 23, C1: the same topic within one caption line, not the exact pixel), with the last
 * help topic still in view; the compact Settings switch, Back and every tab still work afterwards; the reader's newer
 * scrolling is never overwritten; a rotation's recreation clamps to the new range; restoring leaves the app in front;
 * and twice-size text returns to the same place too. Cases 01–11 need the compact, ordinary-text profile; 12 twice-size text.
 */
@RunWith(AndroidJUnit4::class)
class ManualReadingShellTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val shell = ManualReadingShellFixture(ui)

    private fun compactManual() {
        shell.openManual()
        shell.assertProfile()
    }

    // 01
    @Test fun theMiddleOfTheManualReturnsExactly() {
        compactManual()
        val before = shell.scrollTo(HALF)
        assertTrue("prerequisite: the middle is below the top", before.value > 0f)
        val topic = shell.topicAtTop()
        shell.recreate()
        // Decision 23 (October 13), C1: the same place, not the exact pixel.
        shell.assertSamePlace("the middle of the Manual returns", topic, before.value)
    }

    // 02
    @Test fun theEndOfTheManualReturnsExactly() {
        compactManual()
        val before = shell.scrollTo(1f)
        assertEquals("prerequisite: scrolled to the end", before.max, before.value)
        val topic = shell.topicAtTop()
        shell.recreate()
        // Decision 23 (October 13), C1: the same place, not the exact pixel. A caption above can change the page's
        // length by a line (baseline 546).
        shell.assertSamePlace("the end of the Manual returns", topic, before.value)
    }

    // 03
    @Test fun theTopStaysAtTheTop() {
        compactManual()
        assertEquals("prerequisite: the Manual opens at the top", 0f, shell.range().value)
        shell.recreate()
        assertEquals("the top stays at the top", 0f, shell.range().value)
    }

    // 04
    @Test fun twoRecreationsInARowKeepThePlace() {
        compactManual()
        val before = shell.scrollTo(1f)
        assertEquals("prerequisite: scrolled to the end", before.max, before.value)
        val topic = shell.topicAtTop()
        shell.recreate()
        shell.recreate()
        // Decision 23, C1: the same place, not the exact pixel.
        shell.assertSamePlace("two recreations in a row keep the place", topic, before.value)
    }

    // 05
    @Test fun theLastTopicIsStillInViewAfterRecreation() {
        compactManual()
        ui.onNode(hasText(ManualHelpText.ARTWORK), useUnmergedTree = true).performScrollTo()
        assertTrue("prerequisite: the last topic is in view", artworkShown())
        shell.recreate()
        assertTrue("the last topic is still in view after recreation", artworkShown())
    }

    private fun artworkShown() = ui.onNode(hasText(ManualHelpText.ARTWORK), useUnmergedTree = true).isDisplayed()

    // 06
    @Test fun theCompactSettingsSwitchStillWorksAfterRestoring() {
        compactManual()
        val before = shell.scrollTo(1f)
        val topic = shell.topicAtTop()
        shell.recreate()
        shell.assertSamePlace("prerequisite: the place was restored", topic, before.value)
        shell.button(SETTINGS_PANE).performScrollTo().performClick()
        assertTrue("the switch shows Settings", shell.drawn(SETTINGS_MESSAGE))
        shell.button(MANUAL).performScrollTo().performClick()
        assertTrue("the switch brings the Manual back", shell.drawn(MANUAL_TITLE))
    }

    // 07
    @Test fun backAfterRestoringReturnsToTheLibrary() {
        compactManual()
        shell.scrollTo(1f)
        shell.recreate()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        assertTrue("Back returns to the Library", shell.drawn(SEARCH))
        assertFalse("the Manual is closed", shell.drawn(MANUAL_TITLE))
    }

    // 08
    @Test fun everyTabIsReachableAfterRestoring() {
        compactManual()
        shell.scrollTo(1f)
        shell.recreate()
        for (label in listOf("BBS", "Library", "Apps", MANUAL, "Settings")) {
            assertTrue("the $label tab is on screen after restoring", shell.tab(label).isDisplayed())
        }
    }

    // 09
    @Test fun theReadersNewerScrollingIsNeverOverwritten() {
        compactManual()
        val before = shell.scrollTo(1f)
        val topic = shell.topicAtTop()
        shell.recreate()
        shell.assertSamePlace("prerequisite: the place was restored", topic, before.value)
        shell.scrollBy(-shell.range().max - shell.viewportHeight())
        assertEquals("prerequisite: the reader scrolled back to the top", 0f, shell.range().value)
        shell.tab(MANUAL).performClick()
        shell.button(SETTINGS_PANE).performClick()
        shell.button(MANUAL).performClick()
        ui.waitForIdle()
        assertEquals("the reader's newer scrolling is never overwritten", 0f, shell.range().value)
    }

    private fun current(): Activity {
        var activity: Activity? = null
        ui.activityRule.scenario.onActivity { activity = it }
        return checkNotNull(activity)
    }

    private fun landscape(activity: Activity) =
        activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** The drawn root is wider than it is tall: the new window really is landscape, not only asked to be. */
    private fun drawnLandscape(): Boolean = ui.onMainRoot().fetchSemanticsNode().size.let { it.width > it.height }

    // 10
    @Test fun aRotationsRecreationClampsToTheNewRange() {
        compactManual()
        shell.scrollTo(1f)
        // Decision 23 C1 compares topics, so the reader's top is inside a topic's text: at the very end it can stand in
        // the gap before the last title, where the app rightly keeps the next topic and the title-based reading here
        // still names the one before (October 15, 2026, API 30: kept "copies", read "collections").
        shell.scrollBy(-shell.viewportHeight() / 2f)
        val topic = shell.topicAtTop()
        shell.printReadingGeometry("before rotation")
        val portrait = current()
        var original = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        try {
            ui.activityRule.scenario.onActivity {
                original = it.requestedOrientation
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            // Baseline 173: a title already on screen proves nothing; wait for the actual new instance in landscape.
            shell.await("a new activity instance replaces the portrait one") { current() !== portrait }
            shell.await("the new activity's configuration is landscape") { landscape(current()) }
            shell.await("the rotated activity shows the Manual") { shell.drawn(MANUAL_TITLE) }
            ui.waitForIdle()
            assertTrue("prerequisite: the drawn page is landscape-shaped", drawnLandscape())
            val after = shell.range()
            shell.printReadingGeometry("after rotation")
            // Decision 23, C1: the same place, not the same pixel. The rotated page reflows (on a wide screen the Manual
            // shares the width with Settings and grows longer; October 14 on API 37: 62,413 px became 68,772), so no
            // pixel is compared: the reader's topic is at the top, within the page's range, not lost to the top.
            assertEquals("the rotated page keeps the reader's topic (${after.value} of ${after.max})", topic,
                shell.topicAtTop())
            assertTrue("within the rotated page's range", after.value <= after.max)
            assertTrue("and is not lost to the top", after.value > 0f)
        } finally {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = original }
        }
    }

    // 11
    @Test fun restoringLeavesTheAppInFront() {
        compactManual()
        shell.scrollTo(1f)
        shell.recreate()
        assertEquals("the app is still the resumed activity", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        var focused = false
        ui.activityRule.scenario.onActivity { focused = it.hasWindowFocus() }
        assertTrue("and still has the window's focus: nothing else was opened", focused)
    }

    // 12
    @Test fun twiceSizeTextReturnsExactlyToo() {
        shell.openManual()
        shell.assertProfile(twiceSize = true)
        val before = shell.scrollTo(1f)
        val topic = shell.topicAtTop()
        shell.recreate()
        shell.assertSamePlace("at twice size the end returns", topic, before.value)
    }

    private companion object {
        const val HALF = 0.5f
    }
}
