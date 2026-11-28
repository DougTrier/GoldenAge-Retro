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
import com.goldenageretro.launcher.ManualFeasibility.Height
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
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
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * The result list's own place where it can and cannot reach the viewport's top (baseline 180; INV-21/89/96/131/332).
 * At 360×800 the remembered row lies below the page's last position: the case proves the clamp is real (the page at
 * its maximum, the row below the top) and that the desired place is kept apart from that effective position, with
 * nothing kept by the clamp. At 360×640 the original Back 02–05 expectations are applied unchanged, each after the
 * stated prerequisite that the row can reach the top there. The original Back cases at 360×800 are kept as they are;
 * this class never turns their result into a pass. Runner: the display set to each method's profile.
 */
@RunWith(AndroidJUnit4::class)
class ManualFeasibleAnchorTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    /** Diagnosis at a failure's own boundary, before cleanup (baseline 186); asserts nothing, rethrows. */
    @get:Rule(order = 1) val diagnosis: TestRule = ManualDiagnosticRule({ manual.boundary = it }, {
        ManualFailureBoundary.capture(manual.reading, manual.shownKeeper, manual.shownWorkspace, manual)
    })
    private val feasible = ManualFeasibility(ui, manual)
    private val folders = ManualAnchor("manual.folders", 0)
    /**
     * The list's last row, which lies below the page's last position at 360×800 whatever topics come before it
     * (October 15, 2026: October's added topics put "folders" mid-list, where it reaches the top and nothing clamps).
     */
    private val last = ManualAnchor(ManualSearchHarness.IDS.last(), 0)
    private val noMatch = "wifi transfer"

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID?): ManualPlace = (manual.stored(slot) as ManualRestored.Place).place

    private fun owner(): ManualReading = checkNotNull(manual.reading) { "prerequisite: the Manual page is shown" }

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    // 01
    @Test fun at800TheListsRowIsClampedAndItsDesiredPlaceIsKeptApart() {
        val slot = workspace("feasible.01")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(noMatch, "manual.home", results = last), keeper = keeper, workspace = slot)
        feasible.assertProfile(Height.P800)
        manual.expect("prerequisite: the list's anchor has been applied") {
            manual.drawn(noResults(noMatch)) && !owner().anchorPending
        }
        assertEquals("the page is at its closest feasible position, its maximum", owner().scroll.maxValue,
            owner().scroll.value)
        val (desired, max) = feasible.desiredAndMax(title(last.topic))
        assertTrue("the row's desired position lies beyond the range here: a real clamp ($desired > $max)",
            desired > max + manual.actionHeight())
        assertTrue("the desired place is kept apart from the clamp", storedIn(slot).let {
            it.results == last && it.selected == "manual.home"
        })
        assertEquals("the clamp itself kept nothing", ManualKeepStatus.Idle, status(keeper))
    }

    // 02 (Back 02 at 360×640)
    @Test fun at640TheResultListsOwnPlaceReturnsAfterAnArticle() {
        val slot = workspace("feasible.02")
        manual.show(place = ManualPlace(noMatch, results = folders), keeper = manual.keeper(slot), workspace = slot)
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        feasible.assertTopFeasible(title("manual.folders"))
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

    // 03 (Back 03 at 360×640)
    @Test fun at640TheResultListsOwnPlaceReturnsAfterAnArticleAcrossRecreation() {
        manual.show(place = ManualPlace(noMatch, results = folders), actualShell = true)
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        feasible.assertTopFeasible(title("manual.folders"))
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

    // 04 (Back 04 at 360×640)
    @Test fun at640TheResultListsPlaceIsTheReadersNotTheSelectedRow() {
        val slot = workspace("feasible.04")
        manual.show(place = ManualPlace(noMatch, "manual.home", results = folders), keeper = manual.keeper(slot),
            workspace = slot)
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        feasible.assertTopFeasible(title("manual.folders"))
        manual.expect("the list's row, not the selected one, is at the top") { manual.atTop(title("manual.folders")) }
        assertTrue("the selection is kept apart", storedIn(slot).let { it.selected == "manual.home" &&
            it.results == folders })
    }

    /** [row] lies wholly inside its scrolling viewport. */
    private fun wholeInViewport(row: SemanticsNode): Boolean {
        val viewport = manual.viewportOf(row) ?: return false
        return manual.top(row) >= manual.top(viewport) - 1f &&
            manual.top(row) + row.size.height <= manual.top(viewport) + viewport.size.height + 1f
    }

    /** [title]'s row ends at its viewport's bottom edge, within one action height: the least reveal that shows it. */
    private fun revealedAtTheBottom(title: String): Boolean {
        val row = manual.row(title)
        val viewport = manual.viewportOf(row) ?: return false
        val gap = manual.top(viewport) + viewport.size.height - (manual.top(row) + row.size.height)
        return gap >= -1f && gap <= manual.actionHeight()
    }

    // 05 (Back 05 at 360×640)
    @Test fun at640ADistantSelectedRowsRevealDoesNotReplaceTheListsPlace() {
        val slot = workspace("feasible.05")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(noMatch, "manual.artwork", open = "manual.artwork", results = folders),
            keeper = keeper, workspace = slot)
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the selected topic's article") { manual.drawn(BACK_TO_TOPICS) }
        manual.back()
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        feasible.assertTopFeasible(title("manual.folders"))
        // The list's place comes back first, then the selected row is revealed. Where both do not fit on one screen the
        // reveal moves the page by just what that row needs, so the list's row at the top can last one frame; the
        // row then stands at the viewport's bottom edge (October 15, 2026: since the header's record dot took a second
        // header row at 360 dp, every night).
        manual.expect("the list's own row is at the top, or the selected row's reveal moved it by just that row") {
            manual.atTop(title("manual.folders")) || revealedAtTheBottom(title("manual.artwork"))
        }
        // Back here runs in touch mode, where a clickable row takes no focus (Compose: focusable only out of touch
        // mode), so this case asks for the reveal; the focus after a real Back key is ManualSelectedRevealTest 01's
        // (October 15, 2026: the focus wait failed here every night since October 12).
        manual.expect("the distant selected row is revealed whole") {
            wholeInViewport(manual.row(title("manual.artwork")))
        }
        ui.waitForIdle()
        manual.expect("the store holds the list's own place, not the reveal's") {
            storedIn(slot).let { it.results == folders && it.selected == "manual.artwork" && it.open == null }
        }
        assertEquals("the reveal itself kept nothing after Back's own place was kept", ManualKeepStatus.Kept,
            status(keeper))
    }
}
