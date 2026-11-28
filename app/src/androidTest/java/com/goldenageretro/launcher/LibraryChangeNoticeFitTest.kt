/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFolderSelection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Library's notice that a scan may have changed the list while it is narrowed (baseline 556's device fit check;
 * INV-486): on the real Library with Root's owned fixture (closure302-api37, as LibraryFilterMutationTest), typed words
 * narrow the list, a rescan stopped while it stages moves only the membership clock, and the person coming back to the
 * Library reads it, so the notice shows. Its own laid-out text must fit its two lines: no third line, nothing cut off
 * or ellipsized, at this screen's actual width.
 */
@RunWith(AndroidJUnit4::class)
class LibraryChangeNoticeFitTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val chrome = LibraryChromeHarness(ui)
    private val picker = FixturePicker(instrumentation)
    private val field = hasContentDescription(LibraryChromeHarness.FIELD)
    private val words = "zzclosure556notice"
    private var ownsFixture = false

    private fun text(): String = ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
        ?.config?.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun press(id: Int) {
        ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
    }

    private fun removeOwnedRoot() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach {
            assertTrue("remove generated fixture root only", folders.remove(it.id))
        }
    }

    private fun scanFinishedAfter(before: Long) =
        (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value

    @Before fun prepareOwnedFixture() {
        assertEquals("prerequisite: Root's authorized disposable fixture contract", "closure302-api37",
            InstrumentationRegistry.getArguments().getString("owned_fixture"))
        ownsFixture = true
        removeOwnedRoot()
        // The drawn shell first: after an install the start finishes outside Compose's idle check (INV-497).
        ui.waitUntil(20_000) { ui.onAllNodesWithText(context.getString(R.string.settings)).filter(hasClickAction())
            .fetchSemanticsNodes().isNotEmpty() }
        openGameFolders(ui)
        chrome.await("Add folder is ready") {
            ui.onAllNodesWithText(context.getString(R.string.add_folder)).filter(hasClickAction())
                .fetchSemanticsNodes().isNotEmpty()
        }
        picker.chooseFixtureFolder { press(R.string.add_folder) }
        chrome.await("retained fixture can scan") {
            ui.onAllNodesWithText(context.getString(R.string.scan_games)).filter(hasClickAction())
                .fetchSemanticsNodes().isNotEmpty()
        }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(R.string.scan_games)
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(240_000) { scanFinishedAfter(before) }
        press(R.string.library)
        chrome.await("actual Library field") { ui.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
    }

    @After fun releaseOwnedFixture() {
        if (ownsFixture) {
            ui.waitUntil(240_000) { !ScanSession.running.value }
            removeOwnedRoot()
        }
        chrome.restoreTouchMode()
    }

    @Test fun theNarrowedListNoticeFitsItsTwoLines() {
        chrome.typeWords(words)
        chrome.await("the typed words narrow the list") { text() == words }
        chrome.key(KeyEvent.KEYCODE_BACK)
        val notice = context.getString(R.string.browser_changes_uncertain)
        fun seen() = ui.onAllNodes(hasText(notice), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val progress = com.goldenageretro.persistence.ScanProgressReader.open(context)
        val earlier = runBlocking { progress.read() }
        val before = ScanSession.finished.value?.sequence ?: 0L
        ScanSession.start(context, fresh = true)
        ui.waitUntil(30_000) { ScanSession.running.value || scanFinishedAfter(before) }
        val staging = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < staging && !scanFinishedAfter(before)) {
            val now = runBlocking { progress.read() }
            if (now != null && now != earlier && now.filesChecked > 0) break
            SystemClock.sleep(20)
        }
        ScanSession.stop(context)
        ui.waitUntil(240_000) { scanFinishedAfter(before) }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        val shownAfterStop = runCatching { ui.waitUntil(30_000) { seen() } }.isSuccess
        assertTrue("prerequisite: the notice shows after the stopped rescan (scan ${ScanSession.finished.value}; " +
            "field '${text()}')", shownAfterStop)
        val node = ui.onAllNodes(hasText(notice), useUnmergedTree = true).fetchSemanticsNodes().first()
        val layouts = ArrayList<TextLayoutResult>()
        val read = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        assertTrue("prerequisite: the notice's text layout is readable", read == true && layouts.isNotEmpty())
        val layout = layouts.single()
        val shown = "lines ${layout.lineCount}, size ${layout.size}"
        assertTrue("the notice needs no third line ($shown)", layout.lineCount <= 2)
        assertFalse("no line of the notice is ellipsized ($shown)",
            (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertFalse("the notice is not cut off ($shown)", layout.hasVisualOverflow)
    }
}
