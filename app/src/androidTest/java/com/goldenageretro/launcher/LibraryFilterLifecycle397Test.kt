/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 545: owner397 replacements for the two LibraryFilterLifecycleTest (302) cases that no current test already
 * proves at their strength; its other four cases map to TemporaryFilterCurrentLifecycleTest (closure 425), as the
 * baseline's table records. The shipped MainActivity tree and the device's own library, read only: each case starts a
 * new activity without saved state, and nothing scans, writes a game or launches. The original class stays as it is.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterLifecycle397Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val page = LibraryFilter397Harness(ui, chrome)
    private val words = "zzbaseline545lifecycle"

    @After fun restore() {
        page.release()
    }

    /**
     * Replaces coldActivityHasNoPresentationFilter. Its oracle, no Show all, meant nothing narrowed the list: no words,
     * no view, no letter. Owner397 shows each where it is chosen, so each is observed there: an empty field with no
     * Clear, All platforms visibly chosen, the letters row closed, and, opened, the letters starting on their first key,
     * which LetterRow does only when no letter is in force.
     */
    @Test fun coldActivityShowsAllPlatformsAndNoWordsOrLetter() {
        page.keepAwake()
        page.ready()
        assertEquals("a cold activity starts with no typed words", "", page.text())
        assertEquals("no Clear on the empty field", 0, page.clears())
        assertEquals("owner397 removed the extra Show all control", 0, page.showAlls())
        page.chosen(page.allLabel)
        assertFalse("the letters row is closed", chrome.lettersShown())
        val stored = chrome.storeState()
        chrome.keyboardMode()
        page.assertNoLetterInForce("a cold activity")
        assertEquals("looking leaves the field empty", "", page.text())
        page.chosen(page.allLabel)
        assertEquals("looking changes no game, favorite or hidden count", stored, chrome.storeState())
    }

    /**
     * Replaces showAllClearsSearchAndRemovesActiveChip: an ordinary press of the field's Clear (owner397's own reset for
     * words) clears the typed words and retires itself, and, as owner397 requires, leaves the chosen view as it was.
     * Favorites is the view here because it is always offered, also with no favorite, so no library content is needed.
     */
    @Test fun clearPressClearsTheWordsAndRetiresItselfLeavingTheView() {
        page.keepAwake()
        page.ready()
        val stored = chrome.storeState()
        page.choose(page.favoritesLabel)
        page.chosen(page.favoritesLabel)
        page.typed(words)
        chrome.pressClear()
        page.cleared("Clear clears the typed words and retires itself")
        assertEquals("owner397 removed the extra Show all control", 0, page.showAlls())
        page.chosen(page.favoritesLabel)
        assertEquals("choosing a view and clearing words change no game, favorite or hidden count", stored, chrome.storeState())
    }
}
