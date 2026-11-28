/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Process
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualFeasibility.Height
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Restart phases three and four (ManualSearchRestartTest, unchanged) at a display where their top expectation can be
 * met (baseline 180): 360×640 at normal text, each asserting that the list's row can reach the viewport's top before
 * any "at the top" predicate. Same runner contract: phase five alone, then `am force-stop` of the owned package on the
 * disposable emulator, then phase six alone in a new instrumentation; phase six without phase five's record, or in the
 * same process, is a failed prerequisite.
 */
@RunWith(AndroidJUnit4::class)
class ManualFeasibleRestartTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val feasible = ManualFeasibility(ui, manual)
    private val record get() = File(manual.context.filesDir, RECORD)

    // 05 (phase three at 360×640)
    @Test fun restartPhaseFiveKeepsAnArticleOpenedFromTheListsOwnPlace() {
        manual.show(place = ManualPlace(NO_MATCH, results = FOLDERS))
        feasible.assertProfile(Height.P640)
        manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(NO_MATCH)) }
        feasible.assertTopFeasible(title("manual.folders"))
        manual.expect("prerequisite: the list's remembered row is at the top") {
            manual.atTop(title("manual.folders"))
        }
        manual.open(title("manual.folders"))
        manual.expect("the article and the list's place are kept") {
            (manual.stored() as? ManualRestored.Place)?.place.let {
                it != null && it.open == "manual.folders" && it.results == FOLDERS && it.query == NO_MATCH
            }
        }
        record.writeText(Process.myPid().toString())
    }

    // 06 (phase four at 360×640)
    @Test fun restartPhaseSixReturnsToTheListsOwnPlaceInANewProcess() {
        assertTrue("prerequisite: phase five ran first and recorded its process", record.exists())
        val before = record.readText().trim().toInt()
        assertNotEquals("prerequisite: this is a new process", before, Process.myPid())
        try {
            manual.show(place = null)
            feasible.assertProfile(Height.P640)
            manual.expect("the article came back") { manual.drawn(BACK_TO_TOPICS) }
            assertFalse("no keyboard came back", manual.keyboardUp())
            manual.back()
            manual.expect("prerequisite: the topics to open") { manual.drawn(noResults(NO_MATCH)) }
            feasible.assertTopFeasible(title("manual.folders"))
            manual.expect("Back returns to the list's own row at the top") { manual.atTop(title("manual.folders")) }
            assertEquals("the words came back", NO_MATCH, manual.query())
        } finally {
            record.delete()
        }
    }

    private companion object {
        const val RECORD = "manual180-restart-list-640.txt"
        const val NO_MATCH = "wifi transfer"
        val FOLDERS = ManualAnchor("manual.folders", 0)
    }
}
