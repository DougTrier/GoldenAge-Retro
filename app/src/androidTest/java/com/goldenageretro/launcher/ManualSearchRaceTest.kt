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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * The reader against a remembered place still on its way, and programmatic movement (baseline 178C1; INV-20/21/91/
 * 96/129): the shell's real Manual page with a keeper of its own over the real facade on a fixed test slot. The
 * keeper's first open (its restore) is held at a gate, so the reader's key, touch or wheel certainly comes first; a
 * control case without input shows the gate itself lets the remembered place through. An applied anchor and a
 * re-measured layout write nothing; only the reader's own movement is remembered.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchRaceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    /** Diagnosis at a failure's own boundary, before cleanup (baseline 186); asserts nothing, rethrows. */
    @get:Rule(order = 1) val diagnosis: TestRule = ManualDiagnosticRule({ manual.boundary = it }, {
        ManualFailureBoundary.capture(manual.reading, manual.shownKeeper, manual.shownWorkspace, manual)
    })
    private val scanning = ManualAnchor("manual.scanning", 0)

    @After fun dispose() = manual.dispose()

    private fun storedIn(workspace: UUID): ManualPlace? = (manual.stored(workspace) as? ManualRestored.Place)?.place

    /** The page with "talk" remembered on [slot] and its restore held; returns the gate that lets it through. */
    private fun heldRestore(slot: UUID): CompletableDeferred<Unit> {
        val gate = manual.gate()
        manual.remember(ManualPlace("talk"), slot)
        manual.show(place = null, keeper = manual.keeper(slot, gate), workspace = slot)
        assertEquals("prerequisite: the remembered words are not shown while the restore is held", "", manual.query())
        return gate
    }

    private fun page() = ui.onNode(manual.byId(checkNotNull(manual.viewportOf(manual.field())).id),
        useUnmergedTree = true)

    /** After the reader acted first and the restore was let through: the reader's place stands, and is the one kept. */
    private fun assertTheReaderWon(slot: UUID, gate: CompletableDeferred<Unit>) {
        gate.complete(Unit)
        ui.waitForIdle()
        manual.expect("the reader's own place is kept") { storedIn(slot)?.query == "" }
        assertEquals("the late remembered words were not applied over the reader", "", manual.query())
    }

    // 01
    @Test fun withoutInputTheHeldRestoreStillArrives() {
        val slot = workspace("race.01")
        val gate = heldRestore(slot)
        gate.complete(Unit)
        manual.expect("the remembered words arrive") { manual.query() == "talk" }
        manual.expect("with their two results") { manual.drawn(found(2)) }
    }

    // 02
    @Test fun aKeyBeforeTheRestoreArrivesKeepsTheReadersPlace() {
        val slot = workspace("race.02")
        val gate = heldRestore(slot)
        try {
            manual.keyboardMode()
            ui.onNode(manual.byId(manual.fieldBox().id)).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            assertTrue("prerequisite: focus is on the Manual page", manual.focused(manual.fieldBox()))
            manual.key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertTheReaderWon(slot, gate)
        } finally {
            manual.restoreTouchMode()
        }
    }

    // 03
    @Test fun aTouchBeforeTheRestoreArrivesKeepsTheReadersPlace() {
        val slot = workspace("race.03")
        val gate = heldRestore(slot)
        page().performTouchInput { swipeUp() }
        assertTheReaderWon(slot, gate)
    }

    // 04
    @OptIn(ExperimentalTestApi::class)
    @Test fun aWheelBeforeTheRestoreArrivesKeepsTheReadersPlace() {
        val slot = workspace("race.04")
        val gate = heldRestore(slot)
        page().performMouseInput { moveTo(center); scroll(WHEEL) }
        assertTheReaderWon(slot, gate)
    }

    // 05
    @Test fun anAppliedAnchorIsNotTakenForReadingAndWritesNothing() {
        val slot = workspace("race.05")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        manual.expect("the remembered topic is brought to the top") { manual.atTop(title("manual.scanning")) }
        ui.waitForIdle()
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        assertEquals("moving the page there programmatically kept nothing", ManualKeepStatus.Idle, status)
        assertEquals("the remembered place is untouched", ManualPlace(reading = scanning), storedIn(slot))
    }

    // 06
    @Test fun anAnchorWaitsForTopicsMeasuredAgainAfterTheirOldLayoutWasDetached() {
        val slot = workspace("race.06")
        // October 14 (decided as recommended): the results are shown from the start, with the reading place kept on
        // Scanning, so no reader's scroll to the field (178C2: the reader's, rightly the new place) clouds the claim.
        manual.show(place = ManualPlace(query = "folders", reading = scanning), keeper = manual.keeper(slot),
            workspace = slot)
        manual.expect("prerequisite: the topics' old layout is gone") { manual.rowTitles().isNotEmpty() }
        manual.clear()
        manual.expect("the remembered topic is back at the top") { manual.atTop(title("manual.scanning")) }
        manual.expect("and the reading place kept is still that topic") {
            storedIn(slot).let { it?.query == "" && it.reading == scanning }
        }
    }

    // 07 (CONDITIONAL order: the recreation is not forced before the first application; the order seen is reported)
    @Test fun aRecreationAroundTheFirstAnchorStillEndsThereAndKeepsIt() {
        manual.show(place = ManualPlace(reading = scanning), actualShell = true)
        val appliedBefore = manual.atTop(title("manual.scanning"))
        ui.activityRule.scenario.recreate()
        manual.await("the Manual is back") { manual.drawn(title("manual.scanning")) }
        manual.expect("the remembered topic is at the top (applied before recreation: $appliedBefore)") {
            manual.atTop(title("manual.scanning"))
        }
        manual.expect("and the place kept is that topic, never a transient zero") {
            (manual.stored() as? ManualRestored.Place)?.place?.reading == scanning
        }
    }

    /** The page's own scroll owner, as shown now. */
    private fun scrollOwner(): ManualReading = checkNotNull(manual.reading) { "prerequisite: the Manual page is shown" }

    /** Moves the page's own scroll owner programmatically, by an animation, and waits for it to end. */
    private fun animateTo(target: Int) = runBlocking {
        val reading = scrollOwner()
        withContext(AndroidUiDispatcher.Main) { reading.scroll.animateScrollTo(target) }
        ui.waitForIdle()
    }

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    // 08 (178C2)
    @Test fun aProgrammaticAnimationWhileTheRestoreIsHeldDoesNotDefeatIt() {
        val slot = workspace("race.08")
        val gate = heldRestore(slot)
        val before = scrollOwner().scroll.value
        animateTo(before + PROGRAMMATIC)
        assertTrue("prerequisite: the page really moved programmatically", scrollOwner().scroll.value != before)
        assertEquals("prerequisite: the restore is still held", "", manual.query())
        gate.complete(Unit)
        manual.expect("the remembered words still arrive after the app's own animation") { manual.query() == "talk" }
    }

    // 09 (178C2)
    @Test fun programmaticMovementAfterSettlingWritesNothing() {
        val slot = workspace("race.09")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        assertEquals("prerequisite: nothing kept yet", ManualKeepStatus.Idle, status(keeper))
        animateTo(0)
        assertEquals("prerequisite: the page really moved programmatically", 0, scrollOwner().scroll.value)
        assertEquals("the app's own movement kept nothing", ManualKeepStatus.Idle, status(keeper))
        assertEquals("the remembered place is untouched", ManualPlace(reading = scanning), storedIn(slot))
    }

    // 10 (178C2)
    @Test fun anAccessibilityScrollBeforeTheRestoreArrivesKeepsTheReadersPlace() {
        val slot = workspace("race.10")
        val gate = heldRestore(slot)
        page().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, ACCESSIBILITY) }
        ui.waitForIdle()
        assertTheReaderWon(slot, gate)
    }

    // 11 (178C2)
    @Test fun anAccessibilityScrollsSettledPositionIsTheOneKept() {
        val slot = workspace("race.11")
        val keeper = manual.keeper(slot)
        manual.show(keeper = keeper, workspace = slot)
        val heading = manual.label(title("manual.folders"))
        val viewport = checkNotNull(manual.viewportOf(heading)) { "the Manual page scrolls" }
        val distance = manual.top(heading) - manual.top(viewport)
        page().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        ui.waitForIdle()
        manual.expect("the settled reading place names the folders topic near its start") {
            storedIn(slot)?.reading
                ?.let { it.topic == "manual.folders" && it.fraction <= ManualSearchHarness.ANCHOR_SLACK } == true
        }
        manual.expect("and it is reported kept") { status(keeper) == ManualKeepStatus.Kept }
    }

    // 12 (178C2)
    @OptIn(ExperimentalTestApi::class)
    @Test fun aWheelAfterProgrammaticMovementIsTheReadersAndItsPlaceIsKept() {
        val slot = workspace("race.12")
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        animateTo(0)
        assertEquals("prerequisite: the app's own movement kept nothing", ManualKeepStatus.Idle, status(keeper))
        page().performMouseInput { moveTo(center); scroll(WHEEL) }
        ui.waitForIdle()
        assertTrue("prerequisite: the wheel really moved the page", scrollOwner().scroll.value > 0)
        manual.expect("the wheel's place is kept") { status(keeper) == ManualKeepStatus.Kept }
        assertTrue("and it is no longer the programmatic start",
            checkNotNull(storedIn(slot)) { "prerequisite: a current durable place" }.reading != scanning)
    }

    private companion object {
        const val WHEEL = 3f
        const val PROGRAMMATIC = 600
        const val ACCESSIBILITY = 400f
    }
}
