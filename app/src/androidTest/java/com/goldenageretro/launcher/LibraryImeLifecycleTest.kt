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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-10.
/**
 * The Library's search with the real keyboard through its whole lifecycle (baseline 182; INV-19/20/21/307/329/330/
 * 332), on the actual shell, store and bundled theme, in the profile the runner names (`-e imeProfile`). Every action
 * is real input (RealInput): passive D-pad arrival opens nothing; a real A, D-pad centre, Enter or raw touch opens the
 * keyboard exactly once; the typed words survive Back and the keyboard's own Search key, with focus handed back to the
 * box; recreating the activity, or moving to another page, never reopens it; an explicit fresh request after a close
 * or a handoff opens it exactly once. Recreation cases run on MainActivity's own tree. Case 07 depends on Android
 * delivering the hardware Enter to the field as its Search action (CONDITIONAL). A case failing records its timeline.
 */
@RunWith(AndroidJUnit4::class)
class LibraryImeLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)
    private val surface = LibraryImeSurface(chrome)
    private val ime = ImeLifecycle(surface, input)

    @After fun retire() = input.retire()

    /** The shell, in the runner's profile, with the timeline attached; [block] diagnosed. */
    private fun shown(what: String, block: () -> Unit) {
        input.attach()
        timeline.diagnosed(what, { input.describe(surface.fieldName) }) {
            chrome.show(ImeRunnerProfile.library())
            block()
        }
    }

    /** MainActivity's own tree, never a replacement one, for cases that recreate the activity. */
    private fun actual(what: String, block: () -> Unit) {
        input.attach()
        timeline.diagnosed(what, { input.describe(surface.fieldName) }) {
            ImeRunnerProfile.named()
            chrome.await("the activity's own Library search is shown") { input.fields(surface.fieldName) == 1 }
            block()
        }
    }

    /**
     * A real recreation watched across (182C1): marked before it, the new activity followed from its post-create;
     * then a page shown, whichever it is (which one is the case's assertion, never a prerequisite).
     */
    private fun recreate(): RealInput.Recreation {
        val at = input.recreate()
        chrome.await("the recreated activity shows a page with a search") {
            input.fields(surface.fieldName) + input.fields(ManualSearchHarness.FIELD) > 0
        }
        return at
    }

    /** After a recreation: the Library is still the page shown, with exactly one search field and the same words. */
    private fun assertLibraryKept(words: String) {
        assertEquals("the Library is still the page shown after recreation (no Manual search)", 0,
            input.fields(ManualSearchHarness.FIELD))
        assertEquals("exactly one Library search field after recreation", 1, input.fields(surface.fieldName))
        assertEquals("the typed words survive recreation", words, input.words(surface.fieldName))
        // The 182 prerequisite, kept verbatim; after the page assertions above, so it can never hide them.
        chrome.await("the recreated activity's Library search is shown") { input.fields(surface.fieldName) == 1 }
    }

    private fun manualField(): SemanticsNode =
        ui.onNode(hasContentDescription(ManualSearchHarness.FIELD), useUnmergedTree = true).fetchSemanticsNode()

    private fun manualShown() = input.fields(ManualSearchHarness.FIELD) == 1

    /** A raw touch on the Manual tab, and the Manual's field shown; returns the touch's position. */
    private fun toManual(): Int {
        val keyboard = input.keyboardUp()
        val tab = chrome.reveal(shell.tab(MANUAL))
        assertEquals("revealing the Manual tab preserves keyboard visibility", keyboard, input.keyboardUp())
        val at = input.touch(tab, "the Manual tab")
        chrome.await("the Manual page is shown") { manualShown() }
        return at
    }

    // 01
    @Test fun passiveDPadArrivalOnTheSearchLeavesTheKeyboardClosed() = shown("L01") { ime.passiveArrival() }

    // 02 (MainActivity delivers A as D-pad centre)
    @Test fun aRealButtonAOnTheSearchOpensTheKeyboardOnce() =
        shown("L02") { ime.keyAdmission(KeyEvent.KEYCODE_BUTTON_A, "A") }

    // 03
    @Test fun aRealDPadCentreOnTheSearchOpensTheKeyboardOnce() =
        shown("L03") { ime.keyAdmission(KeyEvent.KEYCODE_DPAD_CENTER, "D-pad centre") }

    // 04
    @Test fun aRealEnterOnTheSearchOpensTheKeyboardOnce() =
        shown("L04") { ime.keyAdmission(KeyEvent.KEYCODE_ENTER, "Enter") }

    // 05
    @Test fun aRawTouchOnTheSearchOpensTheKeyboardOnce() = shown("L05") { ime.touchAdmission() }

    // 06
    @Test fun rawTypedWordsSurviveBackWithFocusHandedToTheBox() = shown("L06") { ime.backKeepsWords(WORDS) }

    // 07 (CONDITIONAL: the hardware Enter reaching the field as its Search action)
    @Test fun rawTypedWordsSurviveTheKeyboardsOwnSearchKey() = shown("L07") {
        ime.touchAdmission()
        ime.typeRaw(WORDS)
        val fields = input.fields(surface.fieldName)
        val at = input.press(KeyEvent.KEYCODE_ENTER, "the keyboard's Search")
        input.assertCloses("the keyboard's Search")
        ime.assertClosedKeepingWords("the keyboard's Search", WORDS, fields, at)
    }

    // 08
    @Test fun recreatingAfterTheKeyboardClosedDoesNotReopenIt() = actual("L08") {
        ime.backKeepsWords(WORDS)
        val at = recreate()
        input.assertStaysClosed("after the activity was recreated", at.from)
        input.assertNoKeyboardInTheNewWindow(at)
        assertLibraryKept(WORDS)
    }

    // 09 (the published failure class: a keyboard dismissed or open before a recreation reopening by itself)
    @Test fun recreatingWithTheKeyboardOpenDoesNotKeepItOpenInTheNewActivity() = actual("L09") {
        ime.touchAdmission()
        ime.typeRaw(WORDS)
        val at = recreate()
        input.assertCloses("recreating the activity")
        input.assertStaysClosed("in the recreated activity", at.from)
        input.assertNoKeyboardInTheNewWindow(at)
        assertLibraryKept(WORDS)
    }

    // 10
    @Test fun movingToAnotherPageAndBackDoesNotReopenTheKeyboard() = shown("L10") {
        ime.backKeepsWords(WORDS)
        input.assertStaysClosed("on the Manual page", toManual())
        val back = input.touch(shell.tab(LIBRARY), "the Library tab")
        chrome.await("the Library search is shown again") { input.fields(surface.fieldName) == 1 }
        input.assertStaysClosed("back on the Library page", back)
    }

    // 11
    @Test fun movingToAnotherPageWithTheKeyboardOpenClosesIt() = shown("L11") {
        ime.touchAdmission()
        ime.typeRaw(WORDS)
        val at = toManual()
        input.assertCloses("moving to the Manual page")
        input.assertStaysClosed("on the Manual page", at)
    }

    // 12
    @Test fun aFreshRequestAfterAPageHandoffOpensTheKeyboardOnce() = shown("L12") {
        ime.backKeepsWords(WORDS)
        toManual()
        val at = input.touch(manualField(), "the Manual's field")
        input.assertOpensOnce("a fresh raw touch on the Manual's field after the handoff", at)
    }

    private companion object {
        const val WORDS = "zelda"
        const val MANUAL = "Manual"
        const val LIBRARY = "Library"
    }
}
