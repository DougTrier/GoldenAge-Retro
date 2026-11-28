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
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The cards' place when there are no cards (baseline 179, corrected in 179C1; DESIGN-READY r1; INV-44/50/51/129/181/
 * 267), on the actual shell and store. A paragraph there is read line by line, each line wholly in view on the visible
 * screen. The empty and all-hidden pages keep H04's reserve. Their one action sits, whole, at the head of the
 * footer's own viewport; the shell's own keyboard route lands on it, proven focused, without acting; a real D-pad
 * press then opens the real game-folders page, or shows the store's Hidden games. The zero-library cases need a runner
 * profile whose library is empty, and the all-hidden case a populated library of at most 500 visible games (each a
 * prerequisite, never a result); that case hides them through the real store under a journal and shows exactly those
 * again after.
 */
@RunWith(AndroidJUnit4::class)
class LibraryPlaceholderTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val diagnosis: org.junit.rules.TestRule = ImeDiagnosticRule(ui, FIELD)
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val route = LibraryRouteFixtures(ui, chrome)

    private fun assertZeroLibrary() {
        val (total, _, hidden) = chrome.storeState()
        assertTrue("prerequisite: this runner profile's library is empty ($total shown, $hidden hidden)",
            total == 0L && hidden == 0L)
    }

    /** The empty page's action: whole, in the footer's own viewport, never in the cards' reserve. */
    private fun assertOfferedWhole(label: String) {
        shell.assertInFooterViewport(route.offered(label), ZERO_SHOWN, "'$label'")
        shell.assertWholeActivation(route.offered(label), "'$label'")
        chrome.assertWhole(label)
    }

    /** The keyboard route lands on [label] without acting, then a real press acts and [arrived] proves where. */
    private fun assertRouteThenPress(label: String, arrived: () -> Unit) {
        try {
            route.assertFocusedByTheRoute(label)
            route.pressFocused(label)
            arrived()
        } finally {
            chrome.restoreTouchMode()
        }
    }

    /**
     * The keyboard's search key, as a person ends typing: it closes the keyboard (baseline 248), and the cards' place
     * returns. While the keyboard is open the cards give way to the search (decision 31A, INV-519), so a paragraph in
     * their place is read after this, not before (October 15, 2026: these cases still expected it with the keyboard
     * up).
     */
    private fun searchKey() {
        ui.onNode(hasContentDescription(FIELD), useUnmergedTree = true).performImeAction()
        shell.awaitKeyboard(false)
    }

    // 01
    @Test fun twiceSize360ANoMatchParagraphIsReadLineByLine() {
        chrome.show(Profile.F2_360)
        chrome.typeWords(NO_MATCH)
        shell.awaitKeyboard(true)
        searchKey()
        val (lines, _) = shell.assertReadLineByLine(shell.noMatchParagraph(NO_MATCH))
        assertTrue("prerequisite: the paragraph is more than one line at this size ($lines)", lines > 1)
        assertTrue("the keyboard stays closed throughout line reading", !chrome.keyboardUp())
    }

    // 02
    @Test fun twiceSize320ANoMatchParagraphIsReadLineByLine() {
        chrome.show(Profile.F2_320)
        chrome.typeWords(NO_MATCH)
        shell.awaitKeyboard(true)
        searchKey()
        val (lines, _) = shell.assertReadLineByLine(shell.noMatchParagraph(NO_MATCH))
        assertTrue("prerequisite: the paragraph is more than one line at this size ($lines)", lines > 1)
        assertTrue("the keyboard stays closed throughout line reading", !chrome.keyboardUp())
    }

    // 03
    @Test fun theZeroLibraryActionIsWholeAndActsOnlyWhenPressed() {
        assertZeroLibrary()
        chrome.show(Profile.F2_360, scanFixture = true)
        route.assertReserveH04("the empty library")
        shell.assertReadLineByLine(EMPTY)
        assertOfferedWhole(ADD)
        NativeCapture.frame("theZeroLibraryActionIsWholeAndActsOnlyWhenPressed", "F2_360", "zero")
        assertRouteThenPress(ADD) { route.assertFoldersShown() }
    }

    // 04
    @Test fun theAllHiddenActionIsWholeAndActsOnlyWhenPressed() {
        val owned = OwnedHiddenLibrary(chrome.context)
        try {
            owned.hideAll()
            chrome.show(Profile.F2_360)
            route.assertReserveH04("every game hidden")
            shell.assertReadLineByLine(ALL_HIDDEN)
            assertOfferedWhole(OPEN_HIDDEN)
            NativeCapture.frame("theAllHiddenActionIsWholeAndActsOnlyWhenPressed", "F2_360", "all-hidden")
            try {
                assertRouteThenPress(OPEN_HIDDEN) {
                    route.assertHiddenShown()
                    NativeCapture.frame("theAllHiddenActionIsWholeAndActsOnlyWhenPressed", "F2_360", "hidden-cards")
                }
            } catch (failure: Throwable) {
                // Baseline 184: the failure boundary, read before `finally` shows the hidden games again.
                LibraryFailureProbe.report("the all-hidden route", "theAllHiddenActionIsWholeAndActsOnlyWhenPressed",
                    "F2_360", ui, chrome, failure)
                throw failure
            }
        } finally {
            owned.restore()
        }
    }

    // 05
    @Test fun twiceSize360ZeroLibraryWithTheKeyboardOpenKeepsTheActionWhole() {
        assertZeroLibrary()
        chrome.show(Profile.F2_360)
        // One real touch on the field (baseline 187), as a person's finger, in place of the semantic click.
        chrome.touchField()
        shell.awaitKeyboard(true)
        assertEquals("prerequisite: no words typed, so the empty page shows", "", shell.fieldIdentity().words)
        assertOfferedWhole(ADD)
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
        NativeCapture.frame("twiceSize360ZeroLibraryWithTheKeyboardOpenKeepsTheActionWhole", "F2_360", "zero-ime")
        // The narrow platform button (one indivisible target) cannot be whole here: an unresolved INV-44/51 boundary,
        // recorded in DESIGN-READY r1 R4, never asserted away.
    }

    // 06
    @Test fun twiceSize320TheZeroLibraryActionIsWholeInTheFooter() {
        assertZeroLibrary()
        chrome.show(Profile.F2_320)
        route.assertReserveH04("the empty library at 320")
        shell.assertReadLineByLine(EMPTY)
        assertOfferedWhole(ADD)
        chrome.assertNothingDispatched("after revealing '$ADD'")
        NativeCapture.frame("twiceSize320TheZeroLibraryActionIsWholeInTheFooter", "F2_320", "zero")
    }

    private companion object {
        const val NO_MATCH = "qqqzzz wwwxxx"
        const val ZERO_SHOWN = "0 of 0 shown"
        const val EMPTY = "No games yet. Add your game folders and scan them to fill your library."
        const val ALL_HIDDEN = "Every game is hidden. Nothing was removed; show them again from Hidden."
        const val ADD = "Add game folders"
        const val OPEN_HIDDEN = "Open Hidden"
    }
}
