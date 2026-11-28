/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualFeasibility.Height
import com.goldenageretro.launcher.ManualReading.Reveal
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The distant selected row's reveal after Back is the app's own page movement, apart from the list's own place, and
 * the reader's movement during it is the reader's from its first delta (baseline 186; INV-20/21/89/96/131/332), at
 * the 360×640 profile where the list's row can reach the top. Compose's clickable rows can take focus only outside
 * touch mode, so FeasibleAnchor 05's touch-mode Back cannot meet its "focused" step: a route prerequisite, recorded,
 * its original assertion unchanged. Here a real Back key must reveal and focus the selected row; a touch-mode Back must
 * reveal it wholly in the page's viewport; either way the store keeps the list's own place. A real drag while the Back
 * reveal is in flight (the test clock paused to catch it) pre-empts it: the drag owns the page from its first delta,
 * and its place is the one kept. (Focus after a pre-empted reveal is not asserted: the drag's own touch re-enters
 * touch mode, where a row cannot take focus anyway, so no check could fail.) On the actual shell, Manual page,
 * keeper and store.
 */
@RunWith(AndroidJUnit4::class)
class ManualSelectedRevealTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val feasible = ManualFeasibility(ui, manual)
    private val input = ManualRevealInput(ui) { manual.reading }
    private val folders = ManualAnchor("manual.folders", 0)
    private val noMatch = "wifi transfer"

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID): ManualPlace? = (manual.stored(slot) as? ManualRestored.Place)?.place

    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    /** [node] lies wholly inside the page's scrolling viewport. */
    private fun wholeInPage(node: SemanticsNode): Boolean {
        val page = manual.viewportOf(node) ?: return false
        return manual.top(node) >= manual.top(page) - EDGE_PX &&
            manual.top(node) + node.size.height <= manual.top(page) + page.size.height + EDGE_PX
    }

    /** The selected topic's article shown at 360×640, ready for Back. */
    private fun articleShown(slot: UUID, keeper: ManualPlaceKeeper) {
        manual.show(place = ManualPlace(noMatch, "manual.artwork", open = "manual.artwork", results = folders),
            keeper = keeper, workspace = slot)
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the selected topic's article") { manual.drawn(BACK_TO_TOPICS) }
    }

    private fun assertListsPlaceKept(slot: UUID) {
        ui.waitForIdle()
        manual.expect("the store holds the list's own place, not the reveal's") {
            storedIn(slot).let { it?.results == folders && it.selected == "manual.artwork" && it.open == null }
        }
    }

    // 01
    @Test fun at640ARealBackKeyRevealsAndFocusesTheDistantSelectedRow() {
        val slot = workspace("selected186.01")
        articleShown(slot, manual.keeper(slot))
        try {
            manual.keyboardMode()
            assertTrue("prerequisite: the window has left touch mode", !inTouchMode())
            manual.key(KeyEvent.KEYCODE_BACK)
            manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
            feasible.assertTopFeasible(title("manual.folders"))
            manual.expect("the distant selected row is revealed and focused after a real Back key") {
                manual.focused(manual.row(title("manual.artwork")))
            }
            assertTrue("the focused selected row lies wholly in the page",
                wholeInPage(manual.row(title("manual.artwork"))))
            assertListsPlaceKept(slot)
        } finally {
            manual.restoreTouchMode()
        }
    }

    // 02
    @Test fun at640ATouchModeBackRevealsTheDistantSelectedRowAndKeepsTheListsPlace() {
        val slot = workspace("selected186.02")
        articleShown(slot, manual.keeper(slot))
        assertTrue("prerequisite: the route is touch mode (FeasibleAnchor 05's own)", inTouchMode())
        manual.back()
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(noMatch)) }
        feasible.assertTopFeasible(title("manual.folders"))
        manual.expect("the distant selected row is revealed wholly in the page after Back") {
            wholeInPage(manual.row(title("manual.artwork")))
        }
        println("186 observation: in touch mode the selected row focused = " +
            manual.focused(manual.row(title("manual.artwork"))))
        assertListsPlaceKept(slot)
    }

    // 03
    @Test fun at640ADragDuringTheBackRevealIsTheReadersFromItsFirstDelta() {
        val slot = workspace("selected186.03")
        val keeper = manual.keeper(slot)
        articleShown(slot, keeper)
        val page = checkNotNull(manual.viewportOf(manual.label(BACK_TO_TOPICS))) { "prerequisite: the page scrolls" }
        val before = input.frame()
        val frames = input.paused {
            input.key(KeyEvent.KEYCODE_BACK)
            val caught = input.frames { it.revealing > 0 && it.own != before.own }.last()
            assertTrue("prerequisite BLOCKED unless the Back reveal is caught moving the page within " +
                "${ManualRevealInput.FRAMES} frames", caught.revealing > 0 && caught.own != before.own)
            input.drag(page)
            listOf(caught) + input.frames { it.revealing == 0 && !it.scrolling }
        }
        input.assertAccounted("the Back reveal and the reader's drag", frames)
        input.assertTheReaderOwnsFromTheFirstDelta("drag", frames)
        assertTrue("the reader's drag pre-empted the Back reveal", frames.any { it.last == Reveal.Interrupted })
        ui.waitForIdle()
        manual.expect("the reader's own place in the list from that drag is kept") {
            status(keeper) == ManualKeepStatus.Kept && storedIn(slot)?.results != folders
        }
    }
}
