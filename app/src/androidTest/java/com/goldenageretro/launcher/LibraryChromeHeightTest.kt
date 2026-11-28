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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.CLEAR
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.PLATFORMS
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.SEARCH
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Library's chrome on a page too short for it at twice-size text (baseline 176 C2; INV-23/44/51/65/307/321/326):
 * the top chrome and the footer are separate scrolling viewports beside a cards area at least a touch target high.
 * A label out of view is revealed whole by a real touch swipe, and a control by real D-pad focus. Scrolling one region
 * leaves the cards and the other region where they were. A typed query keeps its one field through a scroll that
 * really moves its viewport and through a real keyboard closing, both proved first (baseline 176 C3). Scrolling
 * opens no keyboard, types nothing, starts no talk and never leaves the page.
 * Profiles: 01–03, 07 and 08 F2_320; 04–06 F2_360.
 */
@RunWith(AndroidJUnit4::class)
class LibraryChromeHeightTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val touch = ThemeResolver.bundled().resolve(emptyMap()).theme.metric(MetricRole.ACTION)

    private fun px(dp: Float) = dp * ui.density.density

    /** Swipes [viewport] (read afresh by [which]) up to [SWIPES] times until [done] holds. */
    private fun swipeUntil(which: () -> SemanticsNode, up: Boolean, done: () -> Boolean) {
        var tries = 0
        while (!done() && tries < SWIPES) {
            chrome.swipe(which(), up)
            tries++
        }
    }

    /** Presses [code] up to [KEYS] times until [done] holds. */
    private fun pressUntil(code: Int, done: () -> Boolean) {
        var tries = 0
        while (!done() && tries < KEYS) {
            chrome.key(code)
            tries++
        }
    }

    private fun focused(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Focused) == true

    /** Nothing typed, no keyboard, no talking, no pull-down, no letters, nothing dispatched, the store unchanged. */
    private fun assertPassive(moment: String, store: Triple<Long, Long, Long>) {
        chrome.assertNothingDispatched(moment)
        assertFalse("no keyboard $moment (INV-307)", chrome.keyboardUp())
        assertEquals("nothing typed $moment", "", chrome.typed().first)
        assertFalse("no listening $moment", chrome.drawn("Listening… let go to search"))
        assertFalse("no pull-down $moment", chrome.drawn(PLATFORMS))
        assertTrue("the search, not the letters, $moment", chrome.drawn(SEARCH) && !chrome.lettersShown())
        assertEquals("nothing written to the library $moment", store, chrome.storeState())
    }

    // 01
    @Test fun twiceSize320PlatformCountIsRevealedWholeByATouchSwipe() {
        chrome.show(Profile.F2_320)
        val count = chrome.platformCount(chrome.total())
        assertTrue("at 320×640 font 2 the top chrome is taller than its viewport",
            chrome.scroll(chrome.topViewport()).second > 0f)
        swipeUntil(chrome::topViewport, up = true) { chrome.inside(chrome.label(count), chrome.topViewport()) }
        assertTrue("a touch swipe has scrolled the top chrome", chrome.scroll(chrome.topViewport()).first > 0f)
        val label = chrome.label(count)
        assertTrue("the count lies wholly inside the top viewport", chrome.inside(label, chrome.topViewport()))
        chrome.assertWhole(label, count)
    }

    // 02
    @Test fun twiceSize320DPadFocusRevealsThePullDownWhole() {
        chrome.show(Profile.F2_320)
        chrome.keyboardMode()
        try {
            chrome.focusSearchBox()
            chrome.assertSearchBoxFocused()
            chrome.assertRevealed(chrome.fieldBox(), "prerequisite: the focused search box")
            pressUntil(KeyEvent.KEYCODE_DPAD_DOWN) { focused(chrome.platformButton()) }
            assertTrue("the D-pad reaches the pull-down", focused(chrome.platformButton()))
            assertTrue("focus brought the whole pull-down into the top viewport",
                chrome.inside(chrome.platformButton(), chrome.topViewport()))
            assertFalse("focus opened no pull-down", chrome.drawn(PLATFORMS))
            assertFalse("no keyboard", chrome.keyboardUp())
            chrome.assertNothingDispatched("after moving focus")
        } finally {
            chrome.restoreTouchMode()
        }
    }

    // 03
    @Test fun twiceSize320ScrollingOneRegionLeavesTheCardsAndTheOtherRegionStill() {
        chrome.show(Profile.F2_320)
        val top = chrome.topViewport()
        val footer = chrome.footerViewport()
        val footerScroll = chrome.scroll(footer).first
        chrome.swipe(top, up = true)
        val topAfter = chrome.topViewport()
        val footerAfter = chrome.footerViewport()
        assertTrue("the top chrome scrolled", chrome.scroll(topAfter).first > 0f)
        assertEquals("the top viewport stays put", chrome.top(top), chrome.top(topAfter), EDGE_PX)
        assertEquals("the top viewport keeps its height", chrome.bottom(top), chrome.bottom(topAfter), EDGE_PX)
        assertEquals("the footer viewport stays put", chrome.top(footer), chrome.top(footerAfter), EDGE_PX)
        assertEquals("the footer keeps its own scroll", footerScroll, chrome.scroll(footerAfter).first, EDGE_PX)
        val topScroll = chrome.scroll(topAfter).first
        chrome.swipe(footerAfter, up = true)
        assertEquals("scrolling the footer leaves the top's scroll", topScroll,
            chrome.scroll(chrome.topViewport()).first, EDGE_PX)
        assertEquals("the cards' area between them keeps its height", chrome.top(footer) - chrome.bottom(top),
            chrome.top(chrome.footerViewport()) - chrome.bottom(chrome.topViewport()), EDGE_PX)
    }

    // 04
    @Test fun twiceSize360CardsKeepATouchTargetBetweenTheRegions() {
        chrome.show(Profile.F2_360)
        val top = chrome.topViewport()
        val footer = chrome.footerViewport()
        val between = chrome.top(footer) - chrome.bottom(top)
        assertTrue("the cards keep at least a touch target and both gaps: $between px",
            between >= px(touch) + px(GAP_DP) * 2 - EDGE_PX)
        if (chrome.scroll(top).second > 0f || chrome.scroll(footer).second > 0f) {
            // While the chrome overflows, the space beyond the reserve all goes to the chrome (a fair split with
            // donation), so the cards take the reserve, give or take the intrinsic estimate's slack.
            assertTrue("while the chrome overflows the cards take only the reserve: $between px",
                between <= px(touch) + px(GAP_DP) * 2 + px(SLACK_DP))
        }
        chrome.assertRevealed(top, "the top viewport")
        chrome.assertRevealed(footer, "the footer viewport")
        assertTrue("each viewport holds something", top.size.height > 0 && footer.size.height > 0)
    }

    // 05
    @Test fun twiceSize360TypedWordsKeepTheirOneFieldThroughScrolling() {
        chrome.show(Profile.F2_360)
        chrome.typeWords("zelda")
        chrome.await("a real on-screen keyboard is shown before scrolling") { chrome.keyboardUp() }
        val field = chrome.field().id
        // The case is only meaningful if the typed page's top chrome really scrolls: its range and each swipe's
        // movement are prerequisites (baseline 176 C3), so a swipe that moves nothing is BLOCKED, never a pass.
        val (initial, initialRange) = chrome.scroll(chrome.topViewport())
        if (initialRange > 0f && initial >= initialRange) chrome.swipe(chrome.topViewport(), up = false)
        val (start, range) = chrome.scroll(chrome.topViewport())
        assertTrue("prerequisite: with words typed, the top viewport can scroll ($range px)", range > 0f)
        assertTrue("prerequisite: the upward swipe can move ($start of $range px)", start < range)
        chrome.swipe(chrome.topViewport(), up = true)
        val scrolled = chrome.scroll(chrome.topViewport()).first
        assertTrue("prerequisite: the swipe scrolled the top viewport ($start to $scrolled px)", scrolled > start)
        assertEquals("the same field holds the words while scrolled", field, chrome.field().id)
        chrome.swipe(chrome.topViewport(), up = false)
        val back = chrome.scroll(chrome.topViewport()).first
        assertTrue("prerequisite: the return swipe scrolled back ($scrolled to $back px)", back < scrolled)
        assertEquals("the same field holds the words", field, chrome.field().id)
        assertEquals("the words are kept, in one line", "zelda" to 1, chrome.typed())
        chrome.assertWhole(CLEAR)
        assertEquals("one search field", 1, ui.onAllNodes(hasContentDescription(FIELD)).fetchSemanticsNodes().size)
    }

    // 06
    @Test fun twiceSize360TypedWordsKeepTheirOneFieldWhenTheKeyboardCloses() {
        chrome.show(Profile.F2_360)
        chrome.typeWords("zelda")
        // A real keyboard transition is a prerequisite (baseline 176 C3): visible first, then hidden.
        chrome.await("a real on-screen keyboard is shown after typing") { chrome.keyboardUp() }
        val field = chrome.field().id
        ui.runOnUiThread {
            WindowCompat.getInsetsController(ui.activity.window, ui.activity.window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        ui.waitForIdle()
        chrome.await("the keyboard has closed") { !chrome.keyboardUp() }
        assertEquals("the same field holds the words after the keyboard closed", field, chrome.field().id)
        assertEquals("the words are kept, in one line", "zelda" to 1, chrome.typed())
        chrome.assertRevealed(chrome.field(), "the field")
        chrome.assertWhole(CLEAR)
    }

    // 07
    @Test fun twiceSize320ScrollingTheChromeOpensNothing() {
        chrome.show(Profile.F2_320)
        val store = chrome.storeState()
        chrome.swipe(chrome.topViewport(), up = true)
        chrome.swipe(chrome.topViewport(), up = false)
        assertPassive("after scrolling the top chrome", store)
        chrome.swipe(chrome.footerViewport(), up = true)
        chrome.swipe(chrome.footerViewport(), up = false)
        assertPassive("after scrolling the footer", store)
    }

    // 08
    @Test fun twiceSize320DPadBackToTheSearchRevealsItWithoutTyping() {
        chrome.show(Profile.F2_320)
        swipeUntil(chrome::topViewport, up = true) {
            chrome.scroll(chrome.topViewport()).let { (value, max) -> value >= max }
        }
        assertFalse("prerequisite: the search box is scrolled out of whole view",
            chrome.inside(chrome.fieldBox(), chrome.topViewport()))
        chrome.keyboardMode()
        try {
            val start = chrome.platformButton()
            chrome.assertRevealed(start, "prerequisite: the starting pull-down")
            ui.onNode(SemanticsMatcher("the starting pull-down") { it.id == start.id })
                .performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            assertTrue("prerequisite: traversal starts from the pull-down", focused(chrome.platformButton()))
            pressUntil(KeyEvent.KEYCODE_DPAD_UP) { focused(chrome.fieldBox()) }
            assertTrue("the D-pad reaches the search box", focused(chrome.fieldBox()))
            assertTrue("focus brought the whole search box into the top viewport",
                chrome.inside(chrome.fieldBox(), chrome.topViewport()))
            assertFalse("focus alone opens no keyboard (INV-307)", chrome.keyboardUp())
            assertEquals("focus alone types nothing", "", chrome.typed().first)
            chrome.assertNothingDispatched("after moving focus back")
        } finally {
            chrome.restoreTouchMode()
        }
    }

    private companion object {
        /**
         * The Library's gap between its regions: a quarter of the default theme's 12 dp tight gap since baseline 393
         * (October 7, 2026). The 12 dp this held before failed every nightly at 320 dp (October 15, 2026).
         */
        const val GAP_DP = 3f

        /** How far a region's intrinsic height may exceed its measured one before the cards would gain the rest. */
        const val SLACK_DP = 4f
        const val SWIPES = 6
        const val KEYS = 12
    }
}
