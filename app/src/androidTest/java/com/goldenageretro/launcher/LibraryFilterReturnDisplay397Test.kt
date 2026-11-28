/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 545: owner397 replacements for the typed-words LibraryFilterReturnDisplayTest cases (302 RETURN, 317): an
 * actual external foreground activity, an actual Home and return of the existing task, the Manual tab and back, and,
 * on a Root-authorized disposable emulator only, an actual narrow-wide-narrow display-size change. Where the 302 cases
 * read the filter line naming the words, these read the words in the field itself, revealed whole on screen, with the
 * field's one Clear. The shipped MainActivity tree and the device's own library, read only; no replacement content,
 * constructed bundle or recreated task. Nothing scans, hides, favorites or launches; the display case alone changes the
 * display size and always restores the exact prior state. The platform, Details and focus cases are in
 * LibraryFilterFixtureReturn397Test.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterReturnDisplay397Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val page = LibraryFilter397Harness(ui, chrome)
    private val words = "zzbaseline545return"

    @After fun restore() {
        page.release()
    }

    /** The words are still in the field and in view: what narrows the list is shown where it was chosen. */
    private fun wordsInView() {
        page.kept(words)
        chrome.assertRevealed(chrome.field(), "the field holding the words")
        page.chosen(page.allLabel)
    }

    @Test fun typedWordsSurviveAnExternalSettingsActivityAndBack() {
        page.keepAwake()
        page.typed(words)
        val before = page.identity()
        page.leaveForSettingsAndComeBack()
        assertEquals("Back returned to the same activity in the same task", before, page.identity())
        wordsInView()
    }

    @Test fun homeThenTheExistingTaskForwardKeepsTheTypedWords() {
        page.keepAwake()
        page.typed(words)
        val before = page.identity()
        page.homeThenTheExistingTask()
        assertEquals("the same activity in the same task, never a new or recreated one", before, page.identity())
        wordsInView()
    }

    /**
     * Replaces typedFilterSurvivesNarrowWideNarrowOnAnAuthorizedEmulator: the words survive an actual narrow-wide-narrow
     * display change, and Clear, the words' own reset since owner397, still clears them afterwards.
     */
    @Test fun typedWordsSurviveNarrowWideNarrowAndClearStillClearsThem() {
        val display = LibraryFilter397Display(ui, chrome, page, DISPLAY_AUTHORITY)
        display.withOverride { narrow, wide ->
            page.keepAwake()
            display.resize(narrow, wide = false)
            page.typed(words)
            val first = display.width()
            display.resize(wide, wide = true)
            val widened = display.width()
            assertTrue("the display grew wider: $first -> $widened", widened.first > first.first && widened.second > first.second)
            wordsInView()
            display.resize(narrow, wide = false)
            assertEquals("narrow again, as it began", first, display.width())
            wordsInView()
            val shown = chrome.reveal(ui.onNode(page.clear).fetchSemanticsNode())
            chrome.press({ shown }, "Clear")
            page.cleared("Clear still clears the words after the display change")
        }
    }

    /**
     * Replaces typedFilterSurvivesTheManualTabAndTheLibraryTabBack (317) at its whole strength: the Manual positively
     * shown in the same resumed, window-focused activity while the Library field has left; the Library tab back; the
     * same activity and task, current tabs and foreground; the exact words with their Clear; no durable count or launch
     * record changed.
     */
    @Test fun typedWordsSurviveTheManualTabAndTheLibraryTabBack() {
        page.keepAwake()
        page.typed(words)
        val before = page.identity()
        val stored = chrome.storeState()
        val launched = page.latestLaunch()
        val manualField = hasContentDescription(chrome.context.getString(R.string.manual_search_name))
        page.pressTab(R.string.manual)
        chrome.expect("the Manual is shown and its tab is current while the Library field has left") {
            page.composed {
                ui.onAllNodes(manualField, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                    ui.onAllNodes(page.field, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                    page.tabSelected(R.string.manual) && !page.tabSelected(R.string.library)
            }
        }
        assertEquals("the Manual is in the same activity and task", before, page.identity())
        chrome.expect("Goldenage stays resumed in front with window focus on the Manual") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && page.windowFocused() }
        }
        page.pressTab(R.string.library)
        page.settle("after returning from the Manual")
        chrome.expect("the Library tab is current again and the Manual has left") {
            page.tabSelected(R.string.library) && !page.tabSelected(R.string.manual) &&
                ui.onAllNodes(manualField, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        assertEquals("the same activity in the same task after the Manual", before, page.identity())
        chrome.expect("Goldenage is resumed in front with window focus on the restored Library") {
            page.foreground() == page.ours && page.composed { chrome.resumed() && page.windowFocused() }
        }
        wordsInView()
        assertEquals("no durable game, favorite or hidden count changed", stored, chrome.storeState())
        assertEquals("no launch was recorded or changed", launched, page.latestLaunch())
    }

    private companion object {
        /** Root's exact `-e goldenageDisplayOverride` value for this class (302 RETURN). */
        const val DISPLAY_AUTHORITY = "avd"
    }
}
