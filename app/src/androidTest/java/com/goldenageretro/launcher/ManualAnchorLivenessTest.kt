/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FIELD
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The remembered anchor's own wakeup (baseline 180; INV-21/50/89/92/96/131), on the shell's real Manual page. A
 * remembered topic is applied once it is measured with nothing outside the app forcing a draw: no diagnostic
 * pre-draw, no test redraw. While something waits, exactly one owner listens and may ask for a draw; once settled,
 * superseded or left, no owner remains. The original saved-anchor case (Restore 07) stays the primary red-to-green
 * evidence. That a page left waiting never keeps drawing is reviewed in source, not observed here.
 */
@RunWith(AndroidJUnit4::class)
class ManualAnchorLivenessTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val scanning = ManualAnchor("manual.scanning", 0)

    @Before fun noOutsideDraw() = assertFalse("prerequisite: no diagnostic pre-draw is armed for this run",
        InstrumentationRegistry.getArguments().getString("manualPreDrawDiagnostic") == "true")

    @After fun dispose() = manual.dispose()

    private fun owner(): ManualReading = checkNotNull(manual.reading) { "prerequisite: the Manual page is shown" }

    private fun wake(): (() -> Unit)? {
        var installed: (() -> Unit)? = null
        ui.runOnIdle { installed = owner().wake }
        return installed
    }

    private fun showRemembered(name: String) {
        val slot = workspace(name)
        manual.show(place = ManualPlace(reading = scanning), keeper = manual.keeper(slot), workspace = slot)
    }

    // 01
    @Test fun aRememberedAnchorSettlesWithoutAnyOutsideDraw() {
        showRemembered("liveness.01")
        manual.expect("the remembered topic is brought to the top by the page alone") {
            !owner().anchorPending && manual.atTop(title("manual.scanning"))
        }
    }

    // 02
    @Test fun noOwnerRemainsOnceTheAnchorSettled() {
        showRemembered("liveness.02")
        manual.expect("prerequisite: the remembered topic is at the top") {
            !owner().anchorPending && manual.atTop(title("manual.scanning"))
        }
        assertNull("no wakeup remains installed once settled", wake())
    }

    // 03
    @Test fun aWaitingOwnerIsRetiredWhenTheManualIsLeft() {
        manual.show(place = ManualPlace())
        val page = owner()
        ui.runOnIdle { page.requestAnchor { null } }
        ui.waitForIdle()
        assertTrue("prerequisite: an anchor is still waiting", page.anchorPending)
        assertNotNull("while it waits, its owner is installed", wake())
        ui.onNode(hasText(LIBRARY) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        manual.await("the Manual is left") { !manual.drawn(FIELD_HINT) && !fieldShown() }
        var left: (() -> Unit)? = {}
        ui.runOnIdle { left = page.wake }
        assertNull("the left page's owner is retired with it", left)
    }

    // 04
    @Test fun aNewerRequestRetiresTheOlderOwnerAndSettles() {
        manual.show(place = ManualPlace())
        val page = owner()
        ui.runOnIdle { page.requestAnchor { null } }
        ui.waitForIdle()
        val older = wake()
        assertNotNull("prerequisite: the older request's owner is installed", older)
        ui.runOnIdle { page.requestAnchor { 0 } }
        manual.expect("the newer request settles on an idle page") { !page.anchorPending }
        val now = wake()
        assertTrue("the older owner is no longer installed", now !== older)
        assertNull("and no owner remains once settled", now)
    }

    private fun fieldShown() = ui.onAllNodes(androidx.compose.ui.test.hasContentDescription(FIELD),
        useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val LIBRARY = "Library"
        const val FIELD_HINT = ManualSearchHarness.HINT
    }
}
