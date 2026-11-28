/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.ANCHOR_SLACK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.PENDING
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TITLES
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Nothing the Manual shows or hides above the reader's place moves the text being read (baseline 546): the shell's
 * real Manual page with a keeper of its own over the real facade on a fixed test slot, whose keeps wait at a gate this
 * case opens, so "Keeping your place…" is certainly shown while the page is measured and certainly gone afterwards.
 * Past the search band, the topic in view and where the page ends do not move by more than a pixel while the caption
 * appears or leaves, the page returns exactly where it was, and the place kept is taken on the layout the reader sees;
 * at the page's head the caption still takes its line in view, as before.
 */
@RunWith(AndroidJUnit4::class)
class ManualTextStaysStillTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    /** Diagnosis at a failure's own boundary, before cleanup (baseline 186); asserts nothing, rethrows. */
    @get:Rule(order = 1) val diagnosis: TestRule = ManualDiagnosticRule({ manual.boundary = it }, {
        ManualFailureBoundary.capture(manual.reading, manual.shownKeeper, manual.shownWorkspace, manual)
    })
    private val scanning = ManualAnchor("manual.scanning", 0)

    @After fun dispose() = manual.dispose()

    /** A keeper of its own on [slot] whose every keep is written but not reported until [held] is completed. */
    private fun heldKeeper(slot: UUID, held: CompletableDeferred<Unit>): ManualPlaceKeeper =
        manual.keeper(slot, await = { ticket ->
            held.await()
            ticket.await()
        })

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus = ui.runOnIdle { keeper.keep.value.status }

    private fun storedIn(slot: UUID): ManualPlace? = (manual.stored(slot) as? ManualRestored.Place)?.place

    /** The page's own scroll owner, as shown now. */
    private fun scrollOwner(): ManualReading = checkNotNull(manual.reading) { "prerequisite: the Manual page is shown" }

    /** The page's scroll position and range, in pixels, read on the main thread. */
    private fun range(): Pair<Int, Int> = scrollOwner().let { ui.runOnIdle { it.scroll.value to it.scroll.maxValue } }

    /** Where the label reading [text] is placed against its scrolling viewport's top, in pixels. */
    private fun offset(text: String): Float {
        val label = manual.label(text)
        val viewport = checkNotNull(manual.viewportOf(label)) { "the Manual page scrolls" }
        return manual.top(label) - manual.top(viewport)
    }

    /** The search band, and so the captions under it, lies wholly above the viewport's top: the reader is past it. */
    private fun assertPastTheBand() {
        val band = manual.fieldBox()
        val viewport = checkNotNull(manual.viewportOf(band)) { "the Manual page scrolls" }
        assertTrue("prerequisite: the reader is past the search band",
            manual.top(band) + band.size.height <= manual.top(viewport) + ManualSearchHarness.EDGE_PX)
    }

    /** No caption shown and nothing being kept, as the page rests before this case's keep. */
    private fun assertResting(keeper: ManualPlaceKeeper) {
        ui.waitForIdle()
        assertEquals("prerequisite: nothing is being kept", ManualKeepStatus.Idle, status(keeper))
        assertFalse("prerequisite: no keep caption is shown", manual.drawn(PENDING))
    }

    /** The keeper's real admission of [place] (as a recreated pane keeps its place again); its report waits. */
    private fun keepAgain(keeper: ManualPlaceKeeper, place: ManualPlace) {
        ui.runOnUiThread { keeper.keep(place, FACTS, false) }
        manual.expect("the keep caption appears") { manual.drawn(PENDING) }
        manual.expect("and stays while the keep waits") { status(keeper) == ManualKeepStatus.Pending }
        ui.waitForIdle()
    }

    /** Lets the held keep report: kept, and the caption leaves. */
    private fun release(held: CompletableDeferred<Unit>, keeper: ManualPlaceKeeper) {
        held.complete(Unit)
        manual.expect("the place is reported kept and the caption leaves") {
            status(keeper) == ManualKeepStatus.Kept && !manual.drawn(PENDING)
        }
        ui.waitForIdle()
    }

    // 01
    @Test fun aMiddleTopicStaysStillWhileTheKeepCaptionAppearsAndLeaves() {
        val slot = workspace("still.01")
        val held = manual.gate()
        val keeper = heldKeeper(slot, held)
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        assertResting(keeper)
        assertPastTheBand()
        val topic = title("manual.scanning")
        val before = offset(topic)
        val (value, max) = range()
        keepAgain(keeper, ManualPlace(reading = scanning))
        assertTrue("prerequisite: the caption takes its line in the page", range().second > max)
        assertEquals("the topic in view did not move while the caption appeared", before, offset(topic), EDGE_PX)
        release(held, keeper)
        assertEquals("nor once it left", before, offset(topic), EDGE_PX)
        assertEquals("the page is back exactly where it was", value to max, range())
        assertEquals("and the place kept is still that topic", ManualPlace(reading = scanning), storedIn(slot))
    }

    // 02
    @Test fun theEndStaysTheEndWhileTheKeepCaptionAppearsAndLeaves() {
        val slot = workspace("still.02")
        val held = manual.gate()
        val keeper = heldKeeper(slot, held)
        manual.show(keeper = keeper, workspace = slot)
        runBlocking {
            val reading = scrollOwner()
            withContext(AndroidUiDispatcher.Main) { reading.scroll.scrollTo(reading.scroll.maxValue) }
        }
        assertResting(keeper)
        assertPastTheBand()
        val (value, max) = range()
        assertEquals("prerequisite: the page is at its end", max, value)
        val last = TITLES.last()
        val before = offset(last)
        keepAgain(keeper, ManualPlace())
        range().let { (shown, range) ->
            assertTrue("prerequisite: the caption takes its line in the page", range > max)
            assertEquals("the end is still the end while the caption shows", range, shown)
        }
        assertEquals("the last topic did not move while the caption appeared", before, offset(last), EDGE_PX)
        release(held, keeper)
        assertEquals("nor once it left", before, offset(last), EDGE_PX)
        assertEquals("the page is back at the same end", value to max, range())
    }

    // 03
    @Test fun atThePagesHeadTheKeepCaptionTakesItsLineAsBefore() {
        val slot = workspace("still.03")
        val held = manual.gate()
        val keeper = heldKeeper(slot, held)
        manual.show(keeper = keeper, workspace = slot)
        assertResting(keeper)
        val first = title("manual.home")
        val before = offset(first)
        val (value, max) = range()
        assertEquals("prerequisite: the page is at its head", 0, value)
        keepAgain(keeper, ManualPlace())
        val line = range().second - max
        assertTrue("prerequisite: the caption takes its line in the page", line > 0)
        assertEquals("the page stays at its head", 0, range().first)
        manual.assertInView(manual.label(PENDING), "the keep caption")
        assertEquals("the topics move down by the caption's line, as before", before + line, offset(first), EDGE_PX)
        release(held, keeper)
        assertEquals("and back once it left", before, offset(first), EDGE_PX)
    }

    // 04
    @Test fun aReadersScrollWhileTheCaptionAppearsEndsWhereTheReaderAskedAndIsKeptThere() {
        val slot = workspace("still.04")
        val held = manual.gate()
        val keeper = heldKeeper(slot, held)
        manual.show(keeper = keeper, workspace = slot)
        assertResting(keeper)
        val topic = title("manual.folders")
        val heading = manual.label(topic)
        val viewport = checkNotNull(manual.viewportOf(heading)) { "the Manual page scrolls" }
        val distance = manual.top(heading) - manual.top(viewport)
        ui.onNode(manual.byId(viewport.id), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        ui.waitForIdle()
        manual.expect("prerequisite: the reader's scroll is being kept") { manual.drawn(PENDING) }
        ui.waitForIdle()
        assertEquals("the reader's scroll ended at the folders topic though the caption appeared", 0f, offset(topic),
            EDGE_PX)
        release(held, keeper)
        assertEquals("and it stays there once the caption left", 0f, offset(topic), EDGE_PX)
        manual.expect("the place kept is the folders topic at its start, as the reader sees it") {
            storedIn(slot)?.reading?.let { it.topic == "manual.folders" && it.fraction <= ANCHOR_SLACK } == true
        }
    }

    private companion object {
        /** One pixel: the topic in view may not move by more. */
        const val EDGE_PX = 1f
    }
}
