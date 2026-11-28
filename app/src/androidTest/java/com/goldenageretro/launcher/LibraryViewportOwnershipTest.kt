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
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Which scrolling viewport owns what (baseline 181; INV-44/51/129, with 179's design r1), stated as the behaviour under
 * test rather than as another case's prerequisite, so a missing scroller turns these named assertions red: the
 * shell's header is its own scrolling viewport with the keyboard open; the no-match, empty and all-hidden paragraphs
 * each lie in a scrolling viewport of their own. Profiles: twice-size 360. Case 02 needs the empty-library profile and
 * case 04 the owned population (NATIVE-PLAN-181), each a prerequisite, never a result.
 */
@RunWith(AndroidJUnit4::class)
class LibraryViewportOwnershipTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)

    private fun assertOwnScroller(text: String, what: String) {
        // The paragraph is produced asynchronously (the 179 line oracle's own wait, baseline 181C1): read only once
        // its exact text is drawn; the assertion below is unchanged.
        chrome.await("the exact paragraph '$text' is drawn before reading") { chrome.drawn(text) }
        val node = chrome.label(text)
        assertTrue("$what lies in a scrolling viewport of its own", chrome.viewportOf(node) != null)
    }

    // 01 (L02's named red)
    @Test fun twiceSize360WithTheKeyboardOpenTheHeaderIsItsOwnScrollingViewport() {
        chrome.show(Profile.F2_360)
        chrome.typeWords(WORDS)
        shell.awaitKeyboard(true)
        assertTrue("the header is its own scrolling viewport", chrome.viewportOf(shell.tab(LIBRARY)) != null)
    }

    // 02 (L07's named red)
    @Test fun twiceSize360TheNoMatchParagraphHasItsOwnScroller() {
        chrome.show(Profile.F2_360)
        chrome.typeWords(NO_MATCH)
        assertOwnScroller("Nothing matches “$NO_MATCH”.", "the no-match paragraph")
    }

    // 03 (L08's named red)
    @Test fun twiceSize360TheEmptyLibraryParagraphHasItsOwnScroller() {
        val (total, _, hidden) = chrome.storeState()
        assertTrue("prerequisite: this runner profile's library is empty ($total shown, $hidden hidden)",
            total == 0L && hidden == 0L)
        chrome.show(Profile.F2_360, scanFixture = true)
        assertOwnScroller(EMPTY, "the empty-library paragraph")
    }

    // 04 (L09's named red; needs the owned population)
    @Test fun twiceSize360TheAllHiddenParagraphHasItsOwnScroller() {
        val owned = OwnedHiddenLibrary(chrome.context)
        try {
            owned.hideAll()
            chrome.show(Profile.F2_360)
            assertOwnScroller(ALL_HIDDEN, "the all-hidden paragraph")
        } finally {
            owned.restore()
        }
    }

    private companion object {
        const val WORDS = "zelda"
        const val LIBRARY = "Library"
        const val NO_MATCH = "qqqzzz wwwxxx"
        const val EMPTY = "No games yet. Add your game folders and scan them to fill your library."
        const val ALL_HIDDEN = "Every game is hidden. Nothing was removed; show them again from Hidden."
    }
}
