/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TALK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Explicit Back and the three positions (baseline 178C1; INV-20/21/89/96): the reading page's place survives a search
 * and an article and returns on Clear; the result list's own place returns after an article, also across an activity
 * recreation; and each position is checked by its own identity (the stored topic and fraction) and its geometry (that
 * topic or row at the viewport's top). The result list's place is never the selection.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchBackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val scanning = ManualAnchor("manual.scanning", 0)
    private val folders = ManualAnchor("manual.folders", 0)
    private val noMatch = "wifi transfer"

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID?): ManualPlace = (manual.stored(slot) as ManualRestored.Place).place

    /** [node] lies wholly inside the page's scrolling viewport. */
    private fun wholeInPage(node: SemanticsNode): Boolean {
        val page = manual.viewportOf(node) ?: return false
        return manual.top(node) >= manual.top(page) - ManualSearchHarness.EDGE_PX &&
            manual.top(node) + node.size.height <= manual.top(page) + page.size.height + ManualSearchHarness.EDGE_PX
    }

    // 01
    @Test fun aDistantReadingPlaceSurvivesASearchAndAnArticleAndReturnsOnClear() {
        val slot = workspace("back.01")
        // October 14, as Race06 (decided as recommended): the search is shown from the start with the reading place
        // kept on Scanning. Typing from Scanning first scrolls to the field, which is the reader's own movement by
        // design (178C2, decision of October 14), so the old route could never keep Scanning (baseline 536, (b)).
        manual.show(place = ManualPlace(query = "talk", reading = scanning), keeper = manual.keeper(slot),
            workspace = slot)
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.open(title("manual.voice"))
        manual.expect("its article") { manual.drawn(BACK_TO_RESULTS) }
        manual.back()
        manual.expect("the results again") { manual.rowTitles() == TALK.map(::title) }
        assertEquals("the words are kept", "talk", manual.query())
        // The place actually stored is named on failure (October 14), so a red says which part differs.
        runCatching {
            manual.expect("the store holds the words, the selection and the same reading place, apart") {
                storedIn(slot).let {
                    it.query == "talk" && it.selected == "manual.voice" && it.open == null && it.reading == scanning
                }
            }
        }.onFailure { throw AssertionError("${it.message}; stored ${storedIn(slot)}", it) }
        manual.clear()
        manual.expect("Clear returns to the distant topic") { manual.atTop(title("manual.scanning")) }
    }

    // 02
    @Test fun theResultListsOwnPlaceReturnsAfterAnArticle() {
        val slot = workspace("back.02")
        manual.show(place = ManualPlace(noMatch, results = folders), keeper = manual.keeper(slot), workspace = slot)
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        manual.expect("prerequisite: the list's remembered row is at the top") {
            manual.atTop(title("manual.folders"))
        }
        manual.open(title("manual.folders"))
        manual.expect("its article") { manual.drawn(BACK_TO_TOPICS) }
        manual.back()
        manual.expect("the list's own row is at the top again") { manual.atTop(title("manual.folders")) }
        manual.expect("the store holds the list's place apart from the selection") {
            storedIn(slot).let { it.results == folders && it.selected == "manual.folders" && it.open == null }
        }
    }

    // 03
    @Test fun theResultListsOwnPlaceReturnsAfterAnArticleAcrossRecreation() {
        manual.show(place = ManualPlace(noMatch, results = folders), actualShell = true)
        manual.expect("prerequisite: the list's remembered row is at the top") {
            manual.atTop(title("manual.folders"))
        }
        manual.open(title("manual.folders"))
        manual.expect("its article") { manual.drawn(BACK_TO_TOPICS) }
        ui.activityRule.scenario.recreate()
        manual.await("the article is back") { manual.drawn(BACK_TO_TOPICS) }
        manual.back()
        manual.expect("the list's own row is at the top again") { manual.atTop(title("manual.folders")) }
        assertEquals("the words are kept", noMatch, manual.query())
        manual.expect("the store holds the list's place") { storedIn(null).results == folders }
    }

    // 04
    @Test fun theResultListsPlaceIsTheReadersNotTheSelectedRow() {
        val slot = workspace("back.04")
        manual.show(place = ManualPlace(noMatch, "manual.home", results = folders), keeper = manual.keeper(slot),
            workspace = slot)
        manual.expect("the list's row, not the selected one, is at the top") { manual.atTop(title("manual.folders")) }
        assertTrue("the selection is kept apart", storedIn(slot).let { it.selected == "manual.home" &&
            it.results == folders })
    }

    // 05 (178C2)
    @Test fun aDistantSelectedRowsRevealDoesNotReplaceTheListsPlace() {
        val slot = workspace("back.05")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(noMatch, "manual.artwork", open = "manual.artwork", results = folders),
            keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the selected topic's article") { manual.drawn(BACK_TO_TOPICS) }
        manual.back()
        // October 14 (the Thor and the Odin in landscape): the list's own row at the top and the distant selected row
        // wholly in view can both hold only when the two fit in the viewport together. Where they cannot, the reveal
        // shows the selected row and the claim is the store's: the list's own place, not the reveal's (checked below).
        manual.expect("prerequisite: the topics to open") { manual.drawn(title("manual.artwork")) }
        val heading = ui.onAllNodes(androidx.compose.ui.test.hasText(title("manual.folders")), useUnmergedTree = true)
            .fetchSemanticsNodes().single(manual::inManual)
        val selected = manual.row(title("manual.artwork"))
        val viewport = checkNotNull(manual.viewportOf(heading)) { "the Manual page scrolls" }
        val span = manual.top(selected) + selected.size.height - manual.top(heading)
        if (span <= viewport.size.height) {
            manual.expect("the list's own row is at the top") { manual.atTop(title("manual.folders")) }
        } else {
            println("Back05: the list's row and the selected row span $span px, the viewport ${viewport.size.height} px")
        }
        // October 14 (baseline 536, (b)): Compose's clickable rows take focus only outside touch mode, so a touch-mode
        // Back reveals the row wholly in the page and a key's Back also focuses it, as ManualSelectedRevealTest 01/02.
        val touch = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        manual.expect("the distant selected row is revealed ${if (touch) "wholly in the page" else "and focused"}") {
            val row = manual.row(title("manual.artwork"))
            if (touch) wholeInPage(row) else manual.focused(row)
        }
        ui.waitForIdle()
        manual.expect("the store holds the list's own place, not the reveal's") {
            storedIn(slot).let { it.results == folders && it.selected == "manual.artwork" && it.open == null }
        }
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        assertEquals("the reveal itself kept nothing after Back's own place was kept", ManualKeepStatus.Kept, status)
    }
}
