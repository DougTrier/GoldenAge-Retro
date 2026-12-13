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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.IDS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TITLES
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where the reader is comes only from the reader's own consumed movement (baseline 180; INV-19/20/21/89/91/96/129/
 * 131/367), on the shell's real Manual page with a keeper of its own over the real facade on a fixed test slot. A key
 * or a press is the reader's intent (it gives up anything old still waiting) but moves nothing, so nothing is
 * remembered from it, even after the app's own movement. A drag is remembered at its final position, a movement
 * completed while the remembered place is still on its way is remembered once it arrives, and a drag at the end of
 * the page, which moves nothing, is not remembered. Nothing here closes the keyboard or resets a store.
 */
@RunWith(AndroidJUnit4::class)
class ManualReaderProvenanceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID): ManualPlace? = (manual.stored(slot) as? ManualRestored.Place)?.place

    private fun owner(): ManualReading = checkNotNull(manual.reading) { "prerequisite: the Manual page is shown" }

    private fun viewport(): SemanticsNode = checkNotNull(manual.viewportOf(manual.field())) { "the page scrolls" }

    private fun page() = ui.onNode(manual.byId(viewport().id), useUnmergedTree = true)

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    /** With focus on the search's box (in view, so nothing is revealed), one key that moves nothing. */
    private fun aKeyThatMovesNothing() {
        val start = owner().scroll.value
        manual.keyboardMode()
        try {
            assertEquals("prerequisite: entering keyboard use moved nothing", start, owner().scroll.value)
            ui.onNode(manual.byId(manual.fieldBox().id)).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            assertTrue("prerequisite: focus is on the Manual page", manual.focused(manual.fieldBox()))
            val before = owner().scroll.value
            manual.key(KeyEvent.KEYCODE_SHIFT_LEFT)
            assertEquals("prerequisite: the key moved nothing", before, owner().scroll.value)
        } finally {
            manual.restoreTouchMode()
        }
    }

    /** Nothing was remembered since [before]: the keeper is still idle and the store reads as it did. */
    private fun assertNothingRemembered(keeper: ManualPlaceKeeper, slot: UUID, before: ManualRestored,
        moment: String) {
        ui.waitForIdle()
        assertEquals("nothing was kept $moment", ManualKeepStatus.Idle, status(keeper))
        assertEquals("the remembered place is untouched $moment", before, manual.stored(slot))
    }

    // 01
    @Test fun aKeyThatMovesNothingIsNotRemembered() {
        val slot = workspace("provenance.01")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(), keeper = keeper, workspace = slot)
        assertEquals("prerequisite: the page is at its top", 0, owner().scroll.value)
        val before = manual.stored(slot)
        aKeyThatMovesNothing()
        assertNothingRemembered(keeper, slot, before, "after a key that moved nothing")
    }

    // 02
    @Test fun aPressThatMovesNothingIsNotRemembered() {
        val slot = workspace("provenance.02")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(), keeper = keeper, workspace = slot)
        val before = manual.stored(slot)
        // At the viewport's very left edge, in the page's own padding: no control is there.
        page().performTouchInput { down(Offset(EDGE_PRESS, centerY)); up() }
        ui.waitForIdle()
        assertEquals("prerequisite: the press moved nothing", 0, owner().scroll.value)
        assertEquals("prerequisite: the press typed and opened nothing", "", manual.query())
        manual.assertNothingDispatched("after the press")
        assertNothingRemembered(keeper, slot, before, "after a press that moved nothing")
    }

    /** The topic the viewport's top lies in now, by the topics' own title positions, in reading order. */
    private fun topicAtTop(): String {
        val top = manual.top(viewport())
        // In reading order the first heading below the top ends the search. Later settings links
        // can share their text with a heading much farther down the same page.
        val above = TITLES.indices.takeWhile { manual.top(manual.label(TITLES[it])) <= top + EDGE_PX }
        return IDS[above.lastOrNull() ?: 0]
    }

    // 03
    @Test fun aDragsFinalPositionIsTheOneRemembered() {
        val slot = workspace("provenance.03")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(), keeper = keeper, workspace = slot)
        page().performTouchInput { swipeUp() }
        ui.waitForIdle()
        manual.expect("prerequisite: the drag has settled away from the top") {
            !owner().scroll.isScrollInProgress && owner().scroll.value > 0
        }
        val expected = topicAtTop()
        manual.expect("the remembered place is the topic the drag ended in ($expected)") {
            storedIn(slot)?.reading?.topic == expected && status(keeper) == ManualKeepStatus.Kept
        }
    }

    // 04
    @Test fun aMovementCompletedBeforeTheRestoreArrivesIsRememberedOnceItDoes() {
        val slot = workspace("provenance.04")
        val gate = manual.gate()
        manual.remember(ManualPlace("talk"), slot)
        manual.show(place = null, keeper = manual.keeper(slot, gate), workspace = slot)
        assertEquals("prerequisite: the remembered words are not shown while the restore is held", "", manual.query())
        page().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, ACCESSIBILITY) }
        ui.waitForIdle()
        assertTrue("prerequisite: the reader's scroll moved the page", owner().scroll.value > 0)
        gate.complete(Unit)
        ui.waitForIdle()
        manual.expect("the reader's own place is remembered once the restore arrives") {
            storedIn(slot).let { it?.query == "" && it.reading != null }
        }
        assertEquals("the late remembered words were not applied over the reader", "", manual.query())
    }

    // 05
    @Test fun aDragAtTheEndThatMovesNothingIsNotRemembered() {
        val slot = workspace("provenance.05")
        val keeper = manual.keeper(slot)
        // The last topic's end, not its top: a last topic taller than the page never brings its top to the range's end
        // (QA-01.08, 2026-11-06, after the Manual's topics grew); the page clamps the anchor to its end either way.
        val last = ManualPlace(reading = ManualAnchor(IDS.last(), ManualPlaces.WHOLE))
        manual.show(place = last, keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the page is at the end of its range") {
            owner().settled && !owner().scroll.isScrollInProgress &&
                owner().scroll.maxValue in 1 until Int.MAX_VALUE && owner().scroll.value == owner().scroll.maxValue
        }
        assertEquals("restoring the end must not write a place", ManualKeepStatus.Idle, status(keeper))
        val before = manual.stored(slot)
        val end = owner().scroll.value
        val moves = owner().moves
        page().performTouchInput { swipeUp() }
        ui.waitForIdle()
        assertEquals("prerequisite: the drag moved nothing", owner().scroll.maxValue, owner().scroll.value)
        assertEquals("the end of the page stayed in place", end, owner().scroll.value)
        assertEquals("the page consumed no movement at the end", moves, owner().moves)
        assertNothingRemembered(keeper, slot, before, "after a drag that moved nothing")
    }

    // 06
    @Test fun theAppsOwnMovementThenAKeyIsNotRemembered() {
        val slot = workspace("provenance.06")
        val keeper = manual.keeper(slot)
        val scanning = ManualPlace(reading = ManualAnchor("manual.scanning", 0))
        manual.show(place = scanning, keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        runBlocking { withContext(AndroidUiDispatcher.Main) { owner().scroll.animateScrollTo(0) } }
        ui.waitForIdle()
        assertEquals("prerequisite: the app moved the page to its top", 0, owner().scroll.value)
        val before = manual.stored(slot)
        assertEquals("prerequisite: the app's movement remembered nothing", scanning,
            (before as? ManualRestored.Place)?.place)
        aKeyThatMovesNothing()
        assertNothingRemembered(keeper, slot, before, "after the app's own movement and a key")
    }

    private companion object {
        const val ACCESSIBILITY = 400f
        const val EDGE_PRESS = 2f
        const val EDGE_PX = 1f
    }
}
