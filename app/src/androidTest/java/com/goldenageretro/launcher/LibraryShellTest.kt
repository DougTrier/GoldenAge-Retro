/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shell's header and page as two bounded viewports (baseline 179; DESIGN-READY r1; INV-19/20/23/44/51/127/129/
 * 307) on the actual shell, store and keyboard. With large text and the real keyboard open, the header is its own
 * scrolling viewport at least one tab tall, apart from the page, and the page's top viewport holds the whole Clear;
 * every tab is revealed whole there by its viewport's own scroll; after typing, with the field proven to hold focus,
 * the D-pad reaches every tab from the page (focus leaving the text field may let Android hide its keyboard, which is
 * not asserted either way: a recorded prerequisite gap), and nothing acts until a press. The keyboard's opening and
 * closing keep the one field and its words (the same node). A rotation (179C1) is on MainActivity's own tree and is
 * proven real (a different activity, in landscape configuration and geometry) before one field and its restored
 * words are claimed. At normal text the header is unchanged, one row and not scrolled. The keyboard is never closed by
 * this suite except by the user's own Back in cases 04 and 05. Case 04 qualifies navigation after editing; keeping the
 * IME open while D-pad focus leaves the field remains an unqualified prerequisite.
 */
@RunWith(AndroidJUnit4::class)
class LibraryShellTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val diagnosis: org.junit.rules.TestRule = ImeDiagnosticRule(ui, FIELD)
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val route = LibraryRouteFixtures(ui, chrome)

    private fun headerViewport(): SemanticsNode =
        checkNotNull(chrome.viewportOf(shell.tab(LIBRARY_TAB))) { "prerequisite: the header lies in its own viewport" }

    /** The shell in [profile] with words typed as a person types them, and Android's keyboard shown. */
    private fun typedWithKeyboard(profile: Profile) {
        chrome.show(profile)
        chrome.typeWords(WORDS)
        shell.awaitKeyboard(true)
    }

    private fun assertSeparateViewports() {
        val header = headerViewport()
        val top = chrome.topViewport()
        assertTrue("the header is its own viewport, apart from the page's", header.id != top.id)
        assertTrue("the header viewport is at least one tab tall",
            header.size.height >= shell.tab(LIBRARY_TAB).size.height - EDGE_PX)
        assertTrue("the page lies below the header", chrome.top(top) >= chrome.bottom(header) - EDGE_PX)
        chrome.assertRevealed(chrome.clearButton(), "Clear")
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
    }

    private fun focusedTab(): String? = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        .fetchSemanticsNodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    // 01
    @Test fun twiceSize360WithTheKeyboardOpenHeaderAndPageAreSeparateBoundedViewports() {
        typedWithKeyboard(Profile.F2_360)
        assertSeparateViewports()
        NativeCapture.frame("twiceSize360WithTheKeyboardOpenHeaderAndPageAreSeparateBoundedViewports", "F2_360",
            "ime-header")
    }

    // 02
    @Test fun twiceSize320WithTheKeyboardOpenHeaderAndPageAreSeparateBoundedViewports() {
        typedWithKeyboard(Profile.F2_320)
        assertSeparateViewports()
        NativeCapture.frame("twiceSize320WithTheKeyboardOpenHeaderAndPageAreSeparateBoundedViewports", "F2_320",
            "ime-header")
    }

    // 03
    @Test fun everyTabIsRevealedWholeWithTheKeyboardOpenAndNothingActs() {
        typedWithKeyboard(Profile.F2_360)
        val before = shell.fieldIdentity()
        for (name in TABS) chrome.assertRevealed(shell.tab(name), "the $name tab")
        assertEquals("the field and its words are untouched", before, shell.fieldIdentity())
        chrome.assertNothingDispatched("after revealing every tab")
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
    }

    // 04
    @Test fun afterTypingTheDPadReachesEveryTabFromThePageWithoutActing() {
        typedWithKeyboard(Profile.F2_360)
        assertFieldHoldsFocus("after typing")
        try {
            chrome.keyboardMode()
            assertFieldHoldsFocus("after leaving touch mode")
            chrome.key(KeyEvent.KEYCODE_BACK)
            shell.awaitKeyboard(false)
            assertEquals("dismissing the keyboard keeps the words", WORDS, shell.fieldIdentity().words)
            var presses = 0
            while (focusedTab() == null && presses < MAX_PRESSES) {
                chrome.key(KeyEvent.KEYCODE_DPAD_UP)
                presses++
            }
            assertTrue("the D-pad reaches the header from the page", focusedTab() != null)
            val reached = mutableListOf<String>()
            TABS.forEach { target ->
                reachTab(target)
                val name = checkNotNull(focusedTab())
                reached += name
                chrome.assertRevealed(shell.tab(name), "the focused $name tab")
            }
            assertEquals("every tab is reached, left to right", TABS, reached)
            chrome.assertNothingDispatched("after moving across every tab")
            assertEquals("the words are untouched", WORDS, shell.fieldIdentity().words)
        } finally {
            chrome.restoreTouchMode()
        }
    }

    /** Reaches a tab with real spatial D-pad moves, including the header's wrapped rows; never requests focus. */
    private fun reachTab(name: String) {
        var presses = 0
        while (focusedTab() != name && presses < MAX_PRESSES) {
            val current = shell.tab(checkNotNull(focusedTab()))
            val target = shell.tab(name)
            val direction = when {
                chrome.top(target) < chrome.top(current) - EDGE_PX -> KeyEvent.KEYCODE_DPAD_UP
                chrome.top(target) > chrome.top(current) + EDGE_PX -> KeyEvent.KEYCODE_DPAD_DOWN
                chrome.left(target) < chrome.left(current) -> KeyEvent.KEYCODE_DPAD_LEFT
                else -> KeyEvent.KEYCODE_DPAD_RIGHT
            }
            chrome.key(direction)
            presses++
        }
        assertEquals("the real D-pad reaches '$name' through the wrapped header", name, focusedTab())
    }

    // 05
    @Test fun openingAndClosingTheKeyboardKeepsOneFieldWithItsWords() {
        typedWithKeyboard(Profile.F2_360)
        val open = shell.fieldIdentity()
        assertEquals("prerequisite: one field holds the typed words", FieldExpect(1, WORDS), FieldExpect(open))
        chrome.key(KeyEvent.KEYCODE_BACK)
        shell.awaitKeyboard(false)
        assertEquals("the same field, its words and only one, after the keyboard closed", open, shell.fieldIdentity())
    }

    // 06
    @Test fun rotatingKeepsOneFieldWithItsWords() {
        // MainActivity's own tree, never a replacement one: its saved state is what a rotation must keep (179C1).
        chrome.await("the activity's own Library search is shown") { chrome.drawn(LibraryChromeHarness.SEARCH) }
        route.assertActualTwiceSize360()
        chrome.typeWords(WORDS)
        var before = 0
        var original = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        ui.activityRule.scenario.onActivity {
            before = System.identityHashCode(it)
            original = it.requestedOrientation
        }
        try {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            chrome.await("a new activity in landscape replaced the old one") { recreatedInLandscape(before) }
            chrome.await("the new activity's root is wider than tall") { rootIsLandscape() }
            chrome.await("the Library's field is back in the new activity") {
                ui.onAllNodes(hasContentDescription(FIELD), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            val turned = shell.fieldIdentity()
            assertEquals("one field, with the words restored (the activity is recreated: no node identity claimed)",
                FieldExpect(1, WORDS), FieldExpect(turned))
        } finally {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = original }
        }
    }

    private fun recreatedInLandscape(before: Int): Boolean {
        var now = before
        var orientation = Configuration.ORIENTATION_UNDEFINED
        ui.activityRule.scenario.onActivity {
            now = System.identityHashCode(it)
            orientation = it.resources.configuration.orientation
        }
        return now != before && orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun rootIsLandscape(): Boolean =
        ui.onMainRoot().fetchSemanticsNode().size.let { it.width > it.height }

    /** The search field itself holds application focus and the window has focus: proven, never presumed. */
    private fun assertFieldHoldsFocus(moment: String) {
        assertTrue("prerequisite: the search field holds focus $moment",
            chrome.field().config.getOrNull(SemanticsProperties.Focused) == true)
        assertTrue("prerequisite: the activity's window has focus $moment",
            ui.runOnUiThread { ui.activity.hasWindowFocus() })
    }

    // 07
    @Test fun aRealSwipeMovesTheKeyboardOpenTopViewportBothWays() {
        typedWithKeyboard(Profile.F2_360)
        val field = shell.fieldIdentity().id
        val top = chrome.topViewport()
        val (start, range) = chrome.scroll(top)
        assertTrue("prerequisite: the top viewport can scroll (range $range)", range > 0f)
        if (start > 0f) {
            ui.onNode(chrome.byId(top.id), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -start) }
            ui.waitForIdle()
        }
        val low = chrome.scroll(chrome.topViewport()).first
        assertTrue("prerequisite: the top viewport can move up from $low (range $range)", low < range)
        chrome.swipe(chrome.topViewport(), up = true)
        val forward = chrome.scroll(chrome.topViewport()).first
        assertTrue("a real upward swipe moves the top viewport forward ($low to $forward)", forward > low)
        chrome.swipe(chrome.topViewport(), up = false)
        val back = chrome.scroll(chrome.topViewport()).first
        assertTrue("a real downward swipe moves it back ($forward to $back)", back < forward)
        assertEquals("the same field all along", field, shell.fieldIdentity().id)
    }

    private fun assertUnchangedRow() {
        val (_, range) = chrome.scroll(headerViewport())
        assertEquals("the header is not scrolled: it keeps its natural height", 0f, range)
        val tops = TABS.map { chrome.top(shell.tab(it)) }
        assertTrue("all five tabs share one row ($tops)", tops.max() - tops.min() <= EDGE_PX)
    }

    // 08
    @Test fun atNormalSizeOnAPhoneTheHeaderStaysItsUnchangedRow() {
        chrome.show(Profile.P360)
        assertUnchangedRow()
        NativeCapture.frame("atNormalSizeOnAPhoneTheHeaderStaysItsUnchangedRow", "P360", "default-normal")
    }

    // 09
    @Test fun atNormalSizeWideTheHeaderStaysItsUnchangedRow() {
        chrome.show(Profile.W960)
        assertUnchangedRow()
        NativeCapture.frame("atNormalSizeWideTheHeaderStaysItsUnchangedRow", "W960", "default-wide")
    }

    /** What the field must hold: how many fields and their words. */
    private data class FieldExpect(val fields: Int, val words: String) {
        constructor(identity: LibraryShellFixtures.FieldIdentity) : this(identity.fields, identity.words)
    }

    private companion object {
        const val WORDS = "zelda"
        const val LIBRARY_TAB = "Library"
        val TABS = listOf("BBS", "Library", "Apps", "Manual", "Settings")
        const val MAX_PRESSES = 8
    }
}
