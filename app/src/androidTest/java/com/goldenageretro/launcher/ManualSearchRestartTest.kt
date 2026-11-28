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
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_TOPICS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TALK
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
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
 * The Manual's place across a real process restart (baseline 178; INV-21/89). Runner contract: run phase one alone,
 * then end the owned package's process (`am force-stop` on the disposable emulator), then run phase two alone in a new
 * instrumentation. Phase one opens an article from a search and records its process id once the place is durably
 * kept; phase two proves it runs in a different process and that the article, words and selection came back without
 * a keyboard. Phase two without phase one's record, or in the same process, is a failed prerequisite, never a pass.
 * Phases three and four (178C1) are a second pair under the same contract: three opens an article from the result
 * list's own remembered place; four proves a new process and that Back returns to that list's row.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchRestartTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val record get() = File(manual.context.filesDir, RECORD)

    // 01
    @Test fun restartPhaseOneKeepsAnOpenArticle() {
        manual.show()
        manual.type("talk")
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.open(title("manual.voice"))
        manual.expect("the article is kept") {
            val kept = (manual.stored() as? ManualRestored.Place)?.place
            kept != null && kept.open == "manual.voice" && kept.query == "talk"
        }
        record.writeText(Process.myPid().toString())
    }

    // 02
    @Test fun restartPhaseTwoRestoresItInANewProcess() {
        assertTrue("prerequisite: phase one ran first and recorded its process", record.exists())
        val before = record.readText().trim().toInt()
        assertNotEquals("prerequisite: this is a new process", before, Process.myPid())
        try {
            manual.show(place = null)
            manual.expect("the article came back") { manual.drawn(BACK_TO_RESULTS) }
            assertEquals("its words came back", "talk", manual.query())
            assertFalse("no keyboard came back", manual.keyboardUp())
            manual.back()
            manual.expect("Back returns to the remembered results") {
                manual.rowTitles() == TALK.map(::title)
            }
        } finally {
            record.delete()
        }
    }

    // 03 (178C1)
    @Test fun restartPhaseThreeKeepsAnArticleOpenedFromTheListsOwnPlace() {
        manual.show(place = ManualPlace(NO_MATCH, results = FOLDERS))
        manual.expect("prerequisite: the list's remembered row is at the top") {
            manual.atTop(title("manual.folders"))
        }
        manual.open(title("manual.folders"))
        manual.expect("the article and the list's place are kept") {
            (manual.stored() as? ManualRestored.Place)?.place.let {
                it != null && it.open == "manual.folders" && it.results == FOLDERS && it.query == NO_MATCH
            }
        }
        listRecord.writeText(Process.myPid().toString())
    }

    // 04 (178C1)
    @Test fun restartPhaseFourReturnsToTheListsOwnPlaceInANewProcess() {
        assertTrue("prerequisite: phase three ran first and recorded its process", listRecord.exists())
        val before = listRecord.readText().trim().toInt()
        assertNotEquals("prerequisite: this is a new process", before, Process.myPid())
        try {
            manual.show(place = null)
            manual.expect("the article came back") { manual.drawn(BACK_TO_TOPICS) }
            assertFalse("no keyboard came back", manual.keyboardUp())
            manual.back()
            manual.expect("Back returns to the list's own row at the top") { manual.atTop(title("manual.folders")) }
            assertEquals("the words came back", NO_MATCH, manual.query())
        } finally {
            listRecord.delete()
        }
    }

    private val listRecord get() = File(manual.context.filesDir, LIST_RECORD)

    private companion object {
        const val RECORD = "manual178-restart.txt"
        const val LIST_RECORD = "manual178c1-restart-list.txt"
        const val NO_MATCH = "wifi transfer"
        val FOLDERS = ManualAnchor("manual.folders", 0)
    }
}
