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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The original Library typing route and its input prerequisite, observed (baseline 185; INV-19/20/307/329). Compose's
 * test click reaches the Compose view directly, never the window's input stage, so it does not enter touch mode as a
 * person's touch does; in Keyboard input mode the shell steers a page's first focus to its primary action, which can
 * take focus from the field the click focused (CONTRACT-185). 01 and 02 are the exact steps of the two original
 * first-method failures (LibraryShellTest 03, LibraryPlaceholderTest 01) with the typing route observed before and
 * after the original click and reported, before any cleanup, if they fail; their messages and 20-second bounds are the
 * originals'. 03 starts outside touch mode with no key pressed, so no focus has entered the page, and is expected to
 * reproduce the original failure on every API: a diagnostic that binds the mechanism, never credited. 04 starts the
 * same way and then enters touch mode first, as a touch does, and must focus the field and type: the input
 * prerequisite's regression. 03 and 04 read the prior touch mode first and put it back on every path, a failing
 * setup included. Nothing forces focus or the keyboard. 187: 01 and 02 keep the exact semantic click (negative and
 * mechanism evidence); 03 and 04 stay as the historical setter routes (natively, the setter did not change the
 * window's own mode). 05 is the original route with one real touch on the field instead of the semantic click: the
 * touch passes the window's own input stage, which enters touch mode before the field receives it, so the field must
 * focus and type, and the trace must show the touch itself entered touch mode. The prior mode is restored and
 * observed on the window's actual state, by real input when the setter does not suffice. 191: 01 and 02 now follow
 * the canonical typing driver (`LibraryChromeHarness.typeWords`): one real touch, the same wait, message and text
 * input, observed before and after the touch; their 187 label above (keeping the semantic click) is superseded. The
 * one difference from the canonical driver: the 189 layout probe is installed by `typeWords` before its touch, here
 * by the harness's own reveal when it first needs it. 03 and 04 keep the semantic click and its input-mode boundary,
 * explicitly, and are not greened by this change.
 */
@RunWith(AndroidJUnit4::class)
class LibraryTypingRouteDiagnosticTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val trace = LibraryTypingTrace(ui)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mode = LibraryTouchMode(ui)

    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /**
     * The footer's count, the inert place a restoring touch lands on (baseline 187); never a control. It was the
     * footer's static hint until owner 399 (2842c3c6) left the footer only this count (baseline 538).
     */
    private fun neutral(): SemanticsNode {
        chrome.await("the footer's count, where a restoring touch lands") { chrome.resultCountNode() != null }
        return checkNotNull(chrome.resultCountNode()) { "the footer's count is shown" }
    }

    /**
     * The original typing route with one real touch on the field in place of the semantic click (baseline 187): the
     * same wait and message, the same text input; the touch passes the window's own input stage, as a finger does.
     */
    private fun typeWordsByTouchObserved(words: String) {
        trace.observe("before the real touch")
        mode.touch(chrome.field(), "the search field")
        trace.observe("after the real touch, before its wait")
        chrome.await("a touch focuses the field for typing") {
            chrome.field().config.getOrNull(SemanticsProperties.Focused) == true
        }
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
        trace.observe("after typing")
    }

    /**
     * The pre-187 typing route, kept for 03 and 04 only: Compose's semantic click, the original wait and message, the
     * same text input, observed before and after the click. Not the canonical driver since 187 (191).
     */
    private fun typeWordsObserved(words: String) {
        trace.observe("before the original click")
        ui.onNode(hasContentDescription(FIELD)).performClick()
        trace.observe("after the original click, before its wait")
        chrome.await("a touch focuses the field for typing") {
            chrome.field().config.getOrNull(SemanticsProperties.Focused) == true
        }
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
        trace.observe("after typing")
    }

    /** [block], its failure reported with the whole route before anything is put back, then thrown again. */
    private fun observed(method: String, block: () -> Unit) = try {
        block()
    } catch (failure: Throwable) {
        trace.report("the typing route", method, "F2_360", failure)
        throw failure
    }

    /** Out of touch mode with no key pressed, so no focus has entered the page (inside the prior-mode restoration). */
    private fun keyboardInputModeWithoutFocus() {
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
        assertFalse("prerequisite: the window is out of touch mode, no key pressed", inTouchMode())
    }

    /** The input prerequisite: touch mode, as a person's touch enters it before reaching the field. */
    private fun touchModeAsATouchEntersIt() {
        instrumentation.setInTouchMode(true)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    // 01 (LibraryShellTest 03's own steps)
    @Test fun shellEveryTabRouteObserved() = observed("shellEveryTabRouteObserved") {
        trace.observe("start")
        chrome.show(Profile.F2_360)
        typeWordsByTouchObserved(WORDS)
        shell.awaitKeyboard(true)
        val before = shell.fieldIdentity()
        for (name in TABS) chrome.assertRevealed(shell.tab(name), "the $name tab")
        assertEquals("the field and its words are untouched", before, shell.fieldIdentity())
        chrome.assertNothingDispatched("after revealing every tab")
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
    }

    // 02 (LibraryPlaceholderTest 01's own steps)
    @Test fun placeholderNoMatchRouteObserved() = observed("placeholderNoMatchRouteObserved") {
        trace.observe("start")
        chrome.show(Profile.F2_360)
        typeWordsByTouchObserved(NO_MATCH)
        shell.awaitKeyboard(true)
        // The search key ends typing and closes the keyboard (baseline 248); the cards' place, which gives way to the
        // search while the keyboard is open (decision 31A, INV-519), returns for the paragraph.
        ui.onNode(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true).performImeAction()
        shell.awaitKeyboard(false)
        val (lines, _) = shell.assertReadLineByLine(shell.noMatchParagraph(NO_MATCH))
        assertTrue("prerequisite: the paragraph is more than one line at this size ($lines)", lines > 1)
        assertTrue("the keyboard stays closed throughout line reading", !chrome.keyboardUp())
    }

    // 03 (diagnostic: expected to reproduce the original failure; binds the mechanism; never credited)
    @Test fun aSemanticClickInKeyboardInputModeRoute() {
        chrome.show(Profile.F2_360)
        // The prior touch mode is read first; the whole changed-mode setup is inside its restoration (185 R1), now
        // restored and observed on the window's actual mode (187).
        mode.withPrior(::neutral) {
            observed("aSemanticClickInKeyboardInputModeRoute") {
                keyboardInputModeWithoutFocus()
                typeWordsObserved(WORDS)
                shell.awaitKeyboard(true)
            }
        }
    }

    // 04 (the input prerequisite's regression)
    @Test fun aSemanticClickAfterEnteringTouchModeFocusesTheFieldAndTypes() {
        chrome.show(Profile.F2_360)
        mode.withPrior(::neutral) {
            observed("aSemanticClickAfterEnteringTouchModeFocusesTheFieldAndTypes") {
                keyboardInputModeWithoutFocus()
                touchModeAsATouchEntersIt()
                typeWordsObserved(WORDS)
                shell.awaitKeyboard(true)
                assertEquals("the words typed are the field's", WORDS, shell.fieldIdentity().words)
                assertEquals("prerequisite: the original click was made in touch mode, as a touch makes it", true,
                    trace.all().first { it.label == "before the original click" }.touchMode)
            }
        }
    }

    // 05 (187: the input prerequisite by one real touch; no setter during the behaviour)
    @Test fun aRealTouchOnTheFieldEntersTouchModeFocusesItAndTypes() {
        chrome.show(Profile.F2_360)
        mode.withPrior(::neutral) {
            observed("aRealTouchOnTheFieldEntersTouchModeFocusesItAndTypes") {
                typeWordsByTouchObserved(WORDS)
                shell.awaitKeyboard(true)
                assertEquals("the words typed are the field's", WORDS, shell.fieldIdentity().words)
                assertEquals("the real touch itself entered touch mode, at the window's own input stage", true,
                    trace.all().first { it.label == "after the real touch, before its wait" }.touchMode)
            }
        }
    }

    private companion object {
        const val WORDS = "zelda"
        const val NO_MATCH = "qqqzzz wwwxxx"
        val TABS = listOf("BBS", "Library", "Apps", "Manual", "Settings")
    }
}
