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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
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
 * The provenance boundary the Manual's own-reveal cases rely on (baselines 190 and 190 C1; INV-20/21/91/96/129/330/
 * 332), on the actual shell, Manual page, keeper and store, each case on its own slot, from the remembered scanning
 * place. A test's programmatic preparation of the page ([ManualPagePreparation]) is nobody's movement and writes no
 * place; after the very same preparation a real finger drag is the reader's from its first consumed delta and is kept
 * as the place, so the accounting is live, not switched off; the test driver's own `performScrollTo` is the reader's
 * scrolling by design (pinned foundation 1.12.1 dispatches a semantics scroll as user input), which is why the
 * harness's typing route had replaced the remembered place before any reveal; and a real write of the very same place
 * through the actual keeper, made inside a preparation, is caught by the preparation's own named no-write check,
 * though the stored place and the keeper's status end exactly as before.
 */
@RunWith(AndroidJUnit4::class)
class ManualPagePreparationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val input = ManualRevealInput(ui) { manual.reading }
    private val scanning = ManualAnchor("manual.scanning", 0)

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID): ManualPlace? = (manual.stored(slot) as? ManualRestored.Place)?.place

    private fun page(): SemanticsNode =
        checkNotNull(manual.viewportOf(manual.field())) { "prerequisite: the Manual page scrolls" }

    /** One case's page: its slot, its actual keeper and its preparation. */
    private class Shown(val slot: UUID, val keeper: ManualPlaceKeeper, val prepare: ManualPagePreparation)

    /** The page shown at the remembered scanning place on its own slot and keeper. */
    private fun shownAtScanning(name: String): Shown {
        val slot = workspace(name)
        val keeper = manual.keeper(slot)
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        assertEquals("prerequisite: the scanning place is stored", scanning, storedIn(slot)?.reading)
        return Shown(slot, keeper, ManualPagePreparation(ui, input, keeper) { storedIn(slot) })
    }

    private fun fieldToTop(): Int = (manual.top(manual.field()) - manual.top(page())).toInt()

    // 01
    @Test fun aPreparationOfTheActualPageIsNobodysMovementAndWritesNoPlace() {
        val shown = shownAtScanning("prepare190.01")
        val before = input.frame()
        shown.prepare.move(fieldToTop(), "the field's top at the page's top")
        val after = input.frame()
        assertTrue("the preparation moved the page", after.value != before.value)
        assertEquals("the preparation is never the reader's movement", before.moves, after.moves)
        assertEquals("the preparation is never the app's own reveal", before.own, after.own, 0f)
        ui.waitForIdle()
        assertEquals("the remembered place is still the scanning topic after the preparation", scanning,
            storedIn(shown.slot)?.reading)
    }

    // 02
    @Test fun aGenuineReaderDragAfterThePreparationIsCountedAndKept() {
        val shown = shownAtScanning("prepare190.02")
        shown.prepare.move(fieldToTop(), "the field's top at the page's top")
        val before = input.frame()
        input.drag(page())
        ui.waitForIdle()
        val after = input.frame()
        assertTrue("a genuine reader drag after the preparation is counted (${before.moves} to ${after.moves})",
            after.moves > before.moves && after.reader != before.reader)
        manual.expect("the reader's own place from that drag is kept") { storedIn(shown.slot)?.reading != scanning }
    }

    // 03
    @Test fun theTestDriversScrollToIsTheReadersScrollingByDesign() {
        val shown = shownAtScanning("prepare190.03")
        val before = input.frame()
        ui.onNode(hasContentDescription(ManualSearchHarness.FIELD)).performScrollTo()
        ui.waitForIdle()
        val after = input.frame()
        assertTrue("the driver's scroll-to reaches the page as the reader's scrolling (${before.moves} to " +
            "${after.moves})", after.moves > before.moves)
        manual.expect("that scrolling is kept as the reader's place") { storedIn(shown.slot)?.reading != scanning }
    }

    // 04 (190 C1)
    @Test fun aRealSamePlaceWriteThroughTheKeeperIsDetectedAtTheProvenanceCheck() {
        val shown = shownAtScanning("prepare190.04")
        val place = checkNotNull(storedIn(shown.slot)) { "prerequisite: a stored place" }
        // Root190C5: both compared boundaries must be Kept at the same place; Idle to Kept masks the old check.
        ui.runOnIdle { shown.keeper.keep(place, FACTS, false) }
        manual.expect("prerequisite: the baseline same place is already Kept under an operation") {
            val state = shown.keeper.keep.value
            state.status == ManualKeepStatus.Kept && state.latest != null && storedIn(shown.slot) == place
        }
        var operation: UUID? = null
        ui.runOnIdle { operation = shown.keeper.keep.value.latest }
        val caught = runCatching {
            shown.prepare.move(fieldToTop(), "the field's top at the page's top, writing the same place") {
                shown.keeper.keep(place, FACTS, false)
            }
        }.exceptionOrNull()
        manual.expect("prerequisite: the same place was written again, kept under a new operation") {
            val state = shown.keeper.keep.value
            state.status == ManualKeepStatus.Kept && state.latest != null && state.latest != operation &&
                storedIn(shown.slot) == place
        }
        assertTrue("a real same-place write through the actual keeper is detected at the preparation's provenance " +
            "assertion ($caught)", caught is AssertionError &&
            caught.message.orEmpty().contains(ManualPagePreparation.WROTE))
    }
}
