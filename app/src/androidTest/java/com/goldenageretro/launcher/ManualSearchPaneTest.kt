/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Instrumentation
import android.content.IntentFilter
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.HINT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.NO_RESULTS_HINT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.SCREEN
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TALK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TITLES
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TOO_LONG
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Searching the bundled Manual on the actual shell (baseline 178; INV-50/51/130/131/307/332/367): focus alone opens no
 * keyboard; typed words show the engine's literal results first and an exact phrase's topic after them, in order;
 * nothing matching offers every topic; a query too long to search says so; a result opens its article and Back returns
 * to it; Clear returns to reading; nothing selects a setting or leaves the page; each row is one whole target reached
 * by the D-pad. Expected answers pin the literal and phrase rankings across all sixty bundled topics.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchPaneTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui, checkReaderTouches = true)
    private val screen = SCREEN.map(::title)
    private val talk = TALK.map(::title)
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private var originalTouchMode: Boolean? = null

    /** Retire the activity's startup shell before the case opens its own real, disposable Manual place. */
    @Before fun openManual() {
        originalTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        instrumentation.setInTouchMode(true)
        val slot = ManualSearchHarness.workspace("manual-search-pane")
        manual.show(keeper = manual.keeper(slot), workspace = slot)
    }

    @After fun releaseManual() {
        try {
            // Retire the field, its IME connection and the reading observer before the keeper they use.
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
        } finally {
            try {
                manual.dispose()
            } finally {
                originalTouchMode?.let { instrumentation.setInTouchMode(it) }
            }
        }
    }

    // 01
    @Test fun focusAloneOpensNoKeyboardAndTypesNothing() {
        manual.keyboardMode()
        try {
            ui.onNode(manual.byId(manual.fieldBox().id)).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            manual.assertNothingDispatched("after focus alone")
            assertTrue("prerequisite: the search box has focus", manual.focused(manual.fieldBox()))
            assertFalse("focus alone opens no keyboard (INV-307)", manual.keyboardUp())
            assertEquals("focus alone types nothing", "", manual.query())
            assertTrue("the hint still shows", manual.drawn(HINT))
        } finally {
            manual.restoreTouchMode()
        }
    }

    // 02
    @Test fun typedWordsShowTheLiteralResultsInOrder() {
        manual.type("screen")
        manual.expect("every result") { manual.drawn(found(SCREEN.size)) }
        assertEquals("literal ranking, as the engine orders it", screen, manual.rowTitles())
    }

    // 03
    @Test fun anExactPhraseAddsItsTopicAfterTheLiteralOnes() {
        manual.type("layout not saved")
        manual.expect("two results") { manual.drawn(found(2)) }
        assertEquals("the literal topic, then the phrase's", listOf(title("manual.unavailable"),
            title("manual.not_remembered")), manual.rowTitles())
    }

    // 04
    @Test fun nothingMatchingOffersEveryTopicToOpen() {
        manual.type("wifi transfer")
        manual.expect("the no-results page") { manual.drawn(noResults("wifi transfer")) }
        assertTrue("it suggests what to do", manual.drawn(NO_RESULTS_HINT))
        assertEquals("every topic, in reading order", TITLES, manual.rowTitles())
    }

    // 05
    @Test fun aQueryTooLongToSearchSaysSoAndIsNotNoResults() {
        manual.type("x".repeat(513))
        manual.expect("the too-long message") { manual.drawn(TOO_LONG) }
        assertFalse("it is not 'no results'", manual.drawn(NO_RESULTS_HINT))
        assertEquals("no rows", emptyList<String>(), manual.rowTitles())
    }

    // 06
    @Test fun aResultOpensItsArticleAndBackReturnsToIt() {
        manual.type("screen")
        manual.expect("the results") { manual.drawn(found(SCREEN.size)) }
        manual.open(title("manual.arrange"))
        manual.expect("the article with Back to results") { manual.drawn(BACK_TO_RESULTS) }
        assertEquals("no result rows while reading the article", emptyList<String>(), manual.rowTitles())
        manual.back()
        manual.expect("the results again") { manual.drawn(found(SCREEN.size)) }
        assertEquals("the words are kept", "screen", manual.query())
        manual.assertInView(manual.row(title("manual.arrange")), "the result just read")
    }

    // 07
    @Test fun aTopicOpenedFromNoResultsGoesBackToTheTopics() {
        manual.type("wifi transfer")
        manual.expect("no results") { manual.drawn(noResults("wifi transfer")) }
        manual.open(title("manual.leaving"))
        manual.expect("Back to topics") { manual.drawn(BACK_TO_TOPICS) }
        manual.press(BACK_TO_TOPICS)
        manual.expect("the topics again") { manual.drawn(noResults("wifi transfer")) }
    }

    // 08
    @Test fun clearReturnsToReadingWithTheSearchEmpty() {
        manual.type("talk")
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.clear()
        assertEquals("the field is empty", "", manual.query())
        assertTrue("the hint is back", manual.drawn(HINT))
        assertTrue("the reading page is back", manual.drawn("Make yourself at home"))
        assertEquals("no result rows", emptyList<String>(), manual.rowTitles())
    }

    // 09
    @Test fun openingHelpLeavesSettingsAlone() {
        val settingsBefore = manual.drawn("Settings pane") to manual.drawn("Settings")
        manual.type("screen")
        manual.expect("the results") { manual.drawn(found(SCREEN.size)) }
        manual.open(title("manual.arrange"))
        manual.expect("the article") { manual.drawn(BACK_TO_RESULTS) }
        manual.back()
        manual.expect("back at the search results") { manual.drawn(found(SCREEN.size)) }
        // Narrow layouts temporarily hide the pane switch while the software keyboard occupies its space.
        if (manual.keyboardUp()) {
            manual.key(KeyEvent.KEYCODE_BACK)
            manual.await("the keyboard closes") { !manual.keyboardUp() }
        }
        manual.expect("the pane switch returns") { manual.drawn("Settings pane") == settingsBefore.first }
        assertEquals("the search stays in the Manual", "screen", manual.query())
        assertEquals("the Settings pane or its switch is as it was", settingsBefore,
            manual.drawn("Settings pane") to manual.drawn("Settings"))
        manual.assertNothingDispatched("after searching and reading")
    }

    // 10
    @Test fun searchingAndReadingStartNothing() {
        val monitor = instrumentation.addMonitor(null as IntentFilter?, null, false)
        try {
            manual.type("sign out")
            manual.expect("the two sign-in topics") {
                manual.rowTitles() == listOf(title("manual.scraper"), title("manual.protected_account"))
            }
            manual.open(title("manual.scraper"))
            manual.back()
            instrumentation.waitForIdleSync()
            assertEquals("no activity was started", 0, monitor.hits)
            manual.assertNothingDispatched("after a query naming an action")
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    // 11
    @Test fun eachResultIsOneWholeTarget() {
        manual.type("screen")
        manual.expect("the results") { manual.drawn(found(SCREEN.size)) }
        manual.await("typing opened the real keyboard") { manual.keyboardUp() }
        for (each in screen) {
            assertEquals("'$each' is one target", 1, manual.rowCount(each))
            val row = manual.revealedInView(each, "'$each'")
            assertTrue("'$each' is at least the action height", row.size.height >= manual.actionHeight() - 1f)
            manual.assertWhole(each)
        }
    }

    // 12
    @Test fun theDPadReachesAResultOpensItAndComesBack() {
        manual.type("talk")
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.await("typing opened the real keyboard") { manual.keyboardUp() }
        manual.key(KeyEvent.KEYCODE_BACK)
        manual.await("one Back dismissed only the keyboard") { !manual.keyboardUp() }
        assertEquals("prerequisite: dismissing the keyboard kept the search", "talk", manual.query())
        assertTrue("prerequisite: the results remain", manual.drawn(found(2)))
        manual.keyboardMode()
        try {
            val target = title("manual.voice")
            repeat(KEYS) { if (!manual.focused(manual.row(target))) manual.key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertTrue("the D-pad reaches the result", manual.focused(manual.row(target)))
            manual.key(KeyEvent.KEYCODE_DPAD_CENTER)
            manual.expect("its article") { manual.drawn(BACK_TO_RESULTS) }
            manual.key(KeyEvent.KEYCODE_BACK)
            manual.expect("the results again") { manual.rowTitles() == talk }
            manual.expect("focus returns to it") { manual.focused(manual.row(target)) }
            manual.assertNothingDispatched("after D-pad reading")
        } finally {
            manual.restoreTouchMode()
        }
    }

    private companion object {
        const val KEYS = 12
    }
}
