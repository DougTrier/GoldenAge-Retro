/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.ANCHOR_SLACK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.KEPT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.NOT_KEEPABLE
import com.goldenageretro.launcher.ManualSearchHarness.Companion.SCREEN
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TALK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's remembered place on the actual shell and store (baseline 178; INV-20/21/89/90/91/96/307): an activity
 * recreation keeps the words and results without a keyboard; the band says Keeping, then Kept, for assistive reading;
 * a restored place shows passively and takes no focus; a selected result round-trips through the store so Back
 * returns to it; a search too long to keep says so and leaves the last kept place; scrolling remembers the topic the
 * reader is in; and a remembered topic anchor is applied once its topic is measured.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchRestoreTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)

    private fun storedPlace(): ManualPlace = (manual.stored() as ManualRestored.Place).place

    /**
     * The stored place for a wait: null while the store answers Superseded. A read through the live page's session
     * can meet the reader's own scroll invalidating a restoration, which is the store's right answer, not a stored
     * place (October 15, 2026: the cast threw inside the wait instead of trying again).
     */
    private fun storedOrNull(): ManualPlace? = (manual.stored() as? ManualRestored.Place)?.place

    // 01
    @Test fun recreationKeepsTheWordsAndResultsWithoutAKeyboard() {
        manual.show(actualShell = true)
        manual.type("talk")
        manual.expect("its two results") { manual.drawn(found(2)) }
        ui.activityRule.scenario.recreate()
        manual.await("the Manual is back") { manual.drawn(found(2)) }
        assertEquals("the words came back", "talk", manual.query())
        assertEquals("with their results", TALK.map(::title), manual.rowTitles())
        assertFalse("no keyboard came back (INV-307)", manual.keyboardUp())
    }

    // 02
    @Test fun theBandSaysTheTypedPlaceIsKeptOnceItIs() {
        manual.show()
        manual.type("folders")
        manual.expect("the band reports the place kept") { manual.bandState() == KEPT }
        assertEquals("the store holds what the band reports", "folders", storedPlace().query)
    }

    // 03
    @Test fun aRestoredPlaceShowsPassivelyAndTakesNoFocus() {
        manual.show(place = ManualPlace("talk", "manual.voice", ManualSearchHarness.ANCHOR_ZERO))
        manual.expect("the remembered results") { manual.rowTitles() == TALK.map(::title) }
        assertEquals("the words came back", "talk", manual.query())
        assertFalse("no row took focus", manual.focused(manual.row(title("manual.voice"))))
        assertFalse("the field took no focus", manual.focused(manual.field()))
        assertFalse("no keyboard", manual.keyboardUp())
        manual.assertNothingDispatched("after restoring")
    }

    // 04
    @Test fun aSelectedResultAndItsArticleRoundTripThroughTheStore() {
        manual.show(place = ManualPlace("screen", "manual.arrange", ManualSearchHarness.ANCHOR_ZERO, "manual.arrange",
            ManualAnchor("manual.arrange", 0)))
        manual.expect("the remembered article") { manual.drawn(BACK_TO_RESULTS) }
        manual.back()
        manual.expect("the remembered results") { manual.drawn(found(SCREEN.size)) }
        manual.assertInView(manual.row(title("manual.arrange")), "the remembered selection")
        manual.expect("the store now holds the selection without the article") {
            storedOrNull()?.let { it.selected == "manual.arrange" && it.open == null } == true
        }
    }

    // 05
    @Test fun aSearchTooLongToKeepSaysSoAndLeavesTheLastKeptPlace() {
        manual.show()
        manual.type("folders")
        manual.expect("the short search is kept") { storedOrNull()?.query == "folders" }
        manual.type("𐌰".repeat(300))
        manual.expect("the band says it cannot be kept") { manual.drawn(NOT_KEEPABLE) }
        assertEquals("the last kept place is untouched", "folders", storedPlace().query)
        assertTrue("the full query is still shown", manual.query().endsWith("𐌰".repeat(300)))
        // A new Manual pane restores the shorter query. The rejected edit belonged to the old pane.
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        manual.show(place = null)
        manual.expect("the last saved search reopens") { manual.query() == "folders" }
        assertFalse("the restored search must not inherit the long-search warning", manual.drawn(NOT_KEEPABLE))
    }

    // 06
    @Test fun scrollingRemembersTheTopicTheReaderIsIn() {
        manual.show()
        val heading = manual.label(title("manual.folders"))
        val viewport = checkNotNull(manual.viewportOf(heading)) { "the Manual page scrolls" }
        val distance = manual.top(heading) - manual.top(viewport)
        ui.onNode(manual.byId(viewport.id)).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        ui.waitForIdle()
        manual.expect("the reading anchor names the folders topic near its start") {
            storedOrNull()?.reading?.let { it.topic == "manual.folders" && it.fraction <= ANCHOR_SLACK } == true
        }
    }

    // 07
    @Test fun aRememberedTopicAnchorIsAppliedOnceItsTopicIsMeasured() {
        manual.show(place = ManualPlace(reading = ManualAnchor("manual.scanning", 0)))
        manual.expect("the scanning topic is brought to the top") {
            val heading = manual.label(title("manual.scanning"))
            val viewport = manual.viewportOf(heading)
            viewport != null && kotlin.math.abs(manual.top(heading) - manual.top(viewport)) <= manual.actionHeight()
        }
        assertTrue("the page really scrolled", ui.onAllNodes(SemanticsMatcher.keyIsDefined(
            SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().any {
            val range = it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            (range?.value?.invoke() ?: 0f) > 0f
        })
    }
}
