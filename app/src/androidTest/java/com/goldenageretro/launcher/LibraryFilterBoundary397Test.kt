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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 545: owner397 replacements for the LibraryFilterBoundaryTest (302, 307) cases no current test already proves.
 * The shipped MainActivity tree: a real requested-orientation change, and the Hidden, Favorites, All platforms and
 * letter controls reached by bounded exploration of the real focus graph with D-pad keys, never a semantic focus
 * request. Its scope-chip cases have no owner397 counterpart (the baseline lists them for Doug); its typed-words and
 * Clear cases map to TemporaryFilterCurrentBoundaryTest (closure 427). Nothing here scans, hides, unhides, favorites,
 * launches or changes a system setting; the requested orientation, touch mode and keep-awake flag are restored. The
 * letter case reads the device's own library, or, with Root's `owned_fixture` authority on the owned API 37 emulator,
 * the generated fixture library it then releases.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilterBoundary397Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val page = LibraryFilter397Harness(ui, chrome)
    private val words = "zzbaseline545boundary"
    private var priorOrientation: Int? = null
    private var releaseLibrary: (() -> Unit)? = null

    @After fun restore() {
        try {
            priorOrientation?.let { prior -> ui.activityRule.scenario.onActivity { it.requestedOrientation = prior } }
            ui.waitForIdle()
            page.release()
        } finally {
            releaseLibrary?.invoke()
        }
    }

    /**
     * The residue of aNonGameScopeSurvivesLandscapeAndShowAllRetiresItWithTheWords once owner397 removed scopes: after a
     * real portrait-to-landscape change, the reset control for the words (now Clear) is reached by its own viewport's
     * scroll and clears them, and words typed afterwards are narrowed by nothing else (All platforms is still chosen).
     */
    @Test fun clearRevealedAfterLandscapeClearsTheWordsAndNewWordsAreNarrowedByNothingElse() {
        page.keepAwake()
        orient(landscape = false)
        page.typed(words)
        orient(landscape = true)
        page.kept(words)
        page.chosen(page.allLabel)
        // A short landscape page holds the top chrome in its own scrolling viewport (176 C2): an injected press lands at
        // the node's centre, so Clear is first revealed by that viewport's own scroll, as a person scrolls to it.
        val shown = chrome.reveal(ui.onNode(page.clear).fetchSemanticsNode())
        chrome.press({ shown }, "Clear")
        page.cleared("Clear, after the turn, clears the words")
        chrome.reveal(chrome.field())
        chrome.typeWords(words)
        chrome.await("the new words and their Clear are shown") { page.text() == words && page.clears() == 1 }
        assertEquals("owner397 removed the extra Show all control", 0, page.showAlls())
        page.chosen(page.allLabel)
    }

    /**
     * Replaces dpadTraversalOpensHiddenRecoveryAndShowAllReturnsToAllWithoutUnhiding: in landscape, Hidden is reached and
     * chosen by D-pad and Centre (in the wide sidebar, or the compact pull-down opened the same way), is visibly the
     * chosen view, and All platforms, reached the same way, returns to every game, changing no game, favorite or hidden
     * count.
     */
    @Test fun dpadTraversalChoosesHiddenAndAllPlatformsReturnsWithoutUnhiding() {
        page.keepAwake()
        // Hidden is offered only while a game is hidden (decision 21, October 13): one is hidden for this case first.
        val hidden = chrome.hideOne()
        try { hiddenThenAll() } finally { chrome.unhide(hidden) }
    }

    private fun hiddenThenAll() {
        orient(landscape = true)
        page.ready()
        chrome.await("Hidden is offered once a game is hidden") { chrome.drawn(page.hiddenLabel) }
        val store = chrome.storeState()
        page.chosen(page.allLabel)
        // Keys first, while the activity's own window has focus; a pull-down opened afterwards owns input itself.
        chrome.keyboardMode()
        chooseByDpad(page.hiddenLabel)
        page.chosen(page.hiddenLabel)
        chooseByDpad(page.allLabel)
        page.chosen(page.allLabel)
        assertEquals("choosing and leaving Hidden changes no game, favorite or hidden count", store, chrome.storeState())
    }

    /**
     * Replaces favoritesHasAnActiveFilterAndDpadShowAllPreservesDurableChoices: Favorites reached and chosen by D-pad is
     * visibly the chosen view; All platforms, reached the same way, returns to unfiltered search with an empty field, in
     * the same activity and task, with no durable change and no external foreground activation.
     */
    @Test fun dpadFavoritesThenAllPlatformsPreservesDurableChoices() {
        page.keepAwake()
        page.ready()
        val stored = chrome.storeState()
        val original = page.identity()
        chrome.keyboardMode()
        chooseByDpad(page.favoritesLabel)
        page.chosen(page.favoritesLabel)
        chooseByDpad(page.allLabel)
        page.chosen(page.allLabel)
        assertEquals("All platforms leaves the search empty", "", page.text())
        assertEquals("no Clear on the empty field", 0, page.clears())
        assertEquals("navigation changes no durable game/favorite/hidden counts", stored, chrome.storeState())
        assertEquals("no replacement activity or task", original, page.identity())
        assertTrue("no external foreground activation", page.windowFocused() && chrome.resumed())
    }

    /**
     * Replaces alphabetHasAnActiveFilterAndDpadShowAllRetiresTheLetter: a successful letter seek by D-pad leaves that
     * letter visibly in force in the letters row; the magnifier (owner397's return to the search) retires it, not only
     * hides it (397's INV-210 correction), so reopened letters start on their first key; no durable change, the same
     * activity and task, and no external foreground activation.
     */
    @Test fun dpadLetterSeekThenBackToSearchRetiresTheLetter() {
        page.keepAwake()
        page.ready()
        library()
        page.ready()
        val stored = chrome.storeState()
        val original = page.identity()
        val letter = page.letterWithGames()
        chrome.keyboardMode()
        page.seekByDpad(letter)
        page.traverseTo(page.backToSearch, "Back to search")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        chrome.expect("the search row is back with no words") { !chrome.lettersShown() && page.text().isEmpty() }
        page.assertNoLetterInForce("after Back to search from $letter")
        assertEquals("letter navigation changes no durable game/favorite/hidden counts", stored, chrome.storeState())
        assertEquals("no replacement activity or task", original, page.identity())
        assertTrue("no external foreground activation", page.windowFocused() && chrome.resumed())
    }

    /** The library this case reads: Root's generated fixture when Root passed its authority, else the device's own. */
    private fun library() {
        val fixture = LibraryFilter397Fixture(ui, chrome, FIXTURE_AUTHORITY)
        releaseLibrary = fixture::release
        fixture.prepare()
    }

    /**
     * Chooses the row named [name] by real D-pad keys and Centre: in the compact layout the Platforms pull-down is first
     * reached and opened the same way, and its own window then owns input until the choice closes it.
     */
    private fun chooseByDpad(name: String) {
        if (page.compact()) {
            page.traverseTo(page.dropdown, "the Platforms pull-down")
            chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chrome.await("the Platforms pull-down shows the '$name' row") {
                page.composed { runCatching { ui.onAllNodes(page.rowMatcher(name)).fetchSemanticsNodes().size == 1 }.getOrDefault(false) }
            }
            // Its modal window, not the activity's, now receives the keys: the activity correctly lost window focus.
            chrome.await("the pull-down's own window owns input") { !page.windowFocused() }
        }
        val row = page.rowMatcher(name)
        assertEquals("one '$name' row is in reach", 1, ui.onAllNodes(row).fetchSemanticsNodes().size)
        page.traverseTo(row, "the '$name' row")
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
        // Back on the page: its window has input again before the keys go on.
        chrome.await("the activity's window has input again") { page.windowFocused() }
        page.settle("after choosing '$name' by D-pad")
    }

    /** Requests the orientation on the live activity and waits for the window to take that shape (as the 302 case did). */
    private fun orient(landscape: Boolean) {
        ui.activityRule.scenario.onActivity {
            if (priorOrientation == null) priorOrientation = it.requestedOrientation
            it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val shape = if (landscape) "landscape" else "portrait"
        // Reading Compose semantics during recreation can wait on a departing root's frame callback: the current native
        // window is observed first; the Compose shape assertion below remains binding.
        chrome.await("the current native window is resumed, focused and $shape", millis = LibraryFilter397Harness.READY_MS) {
            var shaped = false
            ui.activityRule.scenario.onActivity {
                val decor = it.window.decorView
                val orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                shaped = it.lifecycle.currentState == Lifecycle.State.RESUMED && it.hasWindowFocus() &&
                    decor.isAttachedToWindow && decor.width > 0 && decor.height > 0 &&
                    it.resources.configuration.orientation == orientation &&
                    if (landscape) decor.width > decor.height else decor.height > decor.width
            }
            shaped
        }
        chrome.awaitLayoutSettled("after the native $shape window, before Compose semantics")
        chrome.await("the window is $shape") {
            page.composed {
                val root = ui.onMainRoot().fetchSemanticsNode().size
                if (landscape) root.width > root.height else root.height > root.width
            }
        }
        page.settle("after the $shape change")
    }

    private companion object {
        /** Root's exact `-e owned_fixture` value for this class (baseline 545). */
        const val FIXTURE_AUTHORITY = "baseline545-api37"
    }
}
