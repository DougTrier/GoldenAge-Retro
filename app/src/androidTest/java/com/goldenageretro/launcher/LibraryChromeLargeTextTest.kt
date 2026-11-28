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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.ALL
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.ALL_NAME
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.BACK_TO_SEARCH
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.CLEAR
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FAVORITES
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.HOLD_Y
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.NARROW_ROW_DP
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
 * The Library's search, platform pull-down and footer at twice-size text (baseline 176; INV-23/44/51/65/307): on a
 * 360 dp and a 320 dp phone every label is read whole on screen, the parts that no longer fit one band stack below,
 * the controls keep their targets, typing stays one scrolling line with a whole Clear, the letters and the pull-down
 * open only when pressed, and focus alone opens no keyboard, voice or page. On a page too short to show all of the
 * enlarged chrome at once (baseline 176 C2), each label and control is first revealed into its own scrolling viewport,
 * then must lie wholly inside it. Profiles: 01–06 F2_360, 07–12 F2_320.
 */
@RunWith(AndroidJUnit4::class)
class LibraryChromeLargeTextTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val touch = ThemeResolver.bundled().resolve(emptyMap()).theme.metric(MetricRole.ACTION)

    private fun px(dp: Float) = dp * ui.density.density

    /** Twice-size search: whole, and its actions below the field, since they cannot share its band whole. */
    private fun assertSearch() {
        chrome.assertSearchWhole()
        assertFalse("the hint and actions do not fit one band at twice size", chrome.searchFitsOneBand())
        chrome.assertSearchStacked()
    }

    /** Twice-size pull-down: name and count whole, the count below the name, the button at least 40 dp. */
    private fun assertPlatform() {
        chrome.assertPlatformWhole()
        assertFalse("the name and count do not fit one band at twice size", chrome.platformFitsOneBand())
        chrome.assertPlatformStacked()
        assertTrue("the pull-down keeps at least its 40 dp",
            chrome.platformButton().size.height >= px(NARROW_ROW_DP) - EDGE_PX)
    }

    /**
     * Twice-size footer: the store's count whole. Owner 399 (2842c3c6) left the narrow footer only its count, so the
     * touch hint that wrapped below it is gone (baseline 538 replaced that check with the contract).
     */
    private fun assertFooter() {
        chrome.assertFooterCount()
        chrome.assertNoRemovedFooter()
    }

    /** [first] and [second] do not overlap: side by side, or one below the other. */
    private fun assertApart(first: SemanticsNode, second: SemanticsNode, what: String) {
        val beside = chrome.right(first) <= chrome.left(second) + EDGE_PX
        val below = chrome.bottom(first) <= chrome.top(second) + EDGE_PX
        assertTrue("$what do not overlap", beside || below)
    }

    /** Typing stays one scrolling line beside or above a whole Clear, and Clear brings the whole hint back. */
    private fun assertTypingAndClear(words: String) {
        chrome.typeWords(words)
        assertEquals("the field holds the typed words in one line", words to 1, chrome.typed())
        chrome.assertWhole(CLEAR)
        chrome.assertRevealed(chrome.clearButton(), "the Clear control")
        assertTrue("Clear is below the field",
            chrome.top(chrome.clearButton()) >= chrome.bottom(chrome.field()) - EDGE_PX)
        assertApart(chrome.clearButton(), chrome.lettersButton(), "Clear and A–Z")
        chrome.pressClear()
        assertEquals("Clear empties the field", "", chrome.typed().first)
        chrome.assertSearchWhole()
    }

    /** A–Z turns the search into the letters; their magnifier brings back the whole search. Nothing leaves. */
    private fun assertLettersAndBack() {
        chrome.pressLetters()
        assertTrue("A–Z turns the search into the letters", chrome.lettersShown() && !chrome.drawn(SEARCH))
        ui.onNode(hasContentDescription(BACK_TO_SEARCH) and hasClickAction()).performClick()
        ui.waitForIdle()
        assertTrue("the magnifier brings the search back", chrome.drawn(SEARCH) && !chrome.lettersShown())
        chrome.assertSearchWhole()
        chrome.assertNothingDispatched("after the letters and back")
    }

    /** The pull-down opens only when pressed, offers the platforms, and closes on All platforms. */
    private fun assertPullDown() {
        assertFalse("no pull-down before a press", chrome.drawn(PLATFORMS))
        chrome.pressPlatform()
        chrome.expect("one press opens the pull-down") { chrome.drawn(PLATFORMS) }
        chrome.label(PLATFORMS)
        assertTrue("the pull-down offers Favorites", chrome.drawn(FAVORITES))
        ui.onNode(hasText(ALL) and hasClickAction()).performClick()
        chrome.expect("the pull-down closes on the choice") { !chrome.drawn(PLATFORMS) }
        chrome.assertWhole(ALL_NAME)
        chrome.assertNothingDispatched("after choosing All platforms")
    }

    // 01
    @Test fun twiceSize360SearchHintAndActionsAreWhole() {
        chrome.show(Profile.F2_360)
        assertSearch()
    }

    // 02
    @Test fun twiceSize360PlatformNameAndCountAreWhole() {
        chrome.show(Profile.F2_360)
        assertPlatform()
    }

    // 03
    @Test fun twiceSize360FooterCountAndHintAreWhole() {
        chrome.show(Profile.F2_360)
        assertFooter()
    }

    // 04
    @Test fun twiceSize360TypedWordsStayOneLineAndClearIsWhole() {
        chrome.show(Profile.F2_360)
        assertTypingAndClear("zelda")
    }

    // 05
    @Test fun twiceSize360LettersSwitchAndBackKeepTheWholeSearch() {
        chrome.show(Profile.F2_360)
        assertLettersAndBack()
    }

    // 06
    @Test fun twiceSize360PullDownOpensOnlyWhenPressed() {
        chrome.show(Profile.F2_360)
        assertPullDown()
    }

    // 07
    @Test fun twiceSize320SearchHintAndActionsAreWhole() {
        chrome.show(Profile.F2_320)
        assertSearch()
        assertApart(chrome.lettersButton(), chrome.talkButton(), "A–Z and Hold Y")
    }

    // 08
    @Test fun twiceSize320PlatformNameAndCountAreWhole() {
        chrome.show(Profile.F2_320)
        assertPlatform()
    }

    // 09
    @Test fun twiceSize320FooterCountAndHintAreWhole() {
        chrome.show(Profile.F2_320)
        assertFooter()
    }

    // 10
    @Test fun twiceSize320EveryChromeControlIsReachable() {
        chrome.show(Profile.F2_320)
        val letters = chrome.lettersButton()
        val talk = chrome.talkButton()
        val platform = chrome.platformButton()
        for ((node, what) in listOf(letters to "A–Z", talk to "Hold Y", platform to "the pull-down")) {
            chrome.assertRevealed(node, what)
        }
        assertTrue("A–Z is at least the theme's touch size",
            letters.size.width >= px(touch) - EDGE_PX && letters.size.height >= px(touch) - EDGE_PX)
        assertTrue("Hold Y holds its whole label", talk.size.height >= chrome.label(HOLD_Y).size.height)
        assertApart(letters, talk, "A–Z and Hold Y")
        assertTrue("the pull-down is below the search's controls",
            chrome.top(platform) >= maxOf(chrome.bottom(letters), chrome.bottom(talk)) - EDGE_PX)
    }

    // 11
    @Test fun twiceSize320FocusAloneOpensNothing() {
        chrome.show(Profile.F2_320)
        val before = chrome.storeState()
        chrome.keyboardMode()
        try {
            chrome.focusSearchBox()
            // Leaving the page is checked first, so a focus that navigates fails here, not on a vanished field.
            chrome.assertNothingDispatched("after focus alone")
            chrome.assertSearchBoxFocused()
            assertFalse("focus alone opens no keyboard (INV-307)", chrome.keyboardUp())
            assertFalse("focus alone starts no listening", chrome.drawn("Listening… let go to search"))
            assertEquals("focus alone types nothing", "", chrome.typed().first)
            assertEquals("focus alone writes nothing to the library", before, chrome.storeState())
            chrome.assertSearchWhole()
        } finally {
            chrome.restoreTouchMode()
        }
    }

    // 12
    @Test fun twiceSize320TypedWordsStayOneLineAndClearIsWhole() {
        chrome.show(Profile.F2_320)
        assertTypingAndClear("the legend of zelda")
    }
}
