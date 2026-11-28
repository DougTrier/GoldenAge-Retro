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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Baseline 179C1 route and geometry fixtures on the actual shell and store. The offered action is reached by the
 * shell's own keyboard route (the first keyboard entry lands on the page's primary action, concept R001), proven
 * focused by its own semantics before anything is pressed, and pressed with a real D-pad centre key; where it leads is
 * read from what is drawn and from the store. The empty and all-hidden pages keep the original H04 reserve, checked
 * with H04's own numbers.
 */
internal class LibraryRouteFixtures(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
) {
    private val touch = ThemeResolver.bundled().resolve(emptyMap()).theme.metric(MetricRole.ACTION)
    private fun px(dp: Float) = dp * ui.density.density

    /**
     * The twice-size 360 profile on MainActivity's own tree, where [LibraryChromeHarness.show] (which draws its own
     * tree) is not used: the same width and font-scale bounds as the harness's own profile check.
     */
    fun assertActualTwiceSize360() {
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width / density
        assertTrue("prerequisite: profile F2_360 on the activity's own tree; measured $width dp, font $scale",
            width in LibraryChromeHarness.NARROWEST_DP..LibraryChromeHarness.PHONE_DP &&
                scale >= LibraryChromeHarness.TWICE)
    }

    /** A real short window where the header's active unit, rather than spare page space, governs its cap. */
    fun assertActualShortTwiceSize360() {
        assertActualTwiceSize360()
        var height = 0f
        ui.activityRule.scenario.onActivity {
            val bounds = it.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
            height = bounds.height() / it.resources.displayMetrics.density
        }
        assertTrue("prerequisite: profile F2_360x560 on the activity's window; measured $height dp",
            height in 550f..570f)
    }

    /**
     * H04's own expectations (LibraryChromeHeightTest 04, unchanged there), applied in this page's real state: the
     * cards keep at least a touch target and both gaps between the regions, and while the chrome overflows they take
     * only that reserve, within H04's slack; both regions are revealed and hold something.
     */
    fun assertReserveH04(state: String) {
        val top = chrome.topViewport()
        val footer = chrome.footerViewport()
        val between = chrome.top(footer) - chrome.bottom(top)
        assertTrue("$state: the cards keep at least a touch target and both gaps: $between px",
            between >= px(touch) + px(H04_GAP_DP) * 2 - EDGE_PX)
        if (chrome.scroll(top).second > 0f || chrome.scroll(footer).second > 0f) {
            assertTrue("$state: while the chrome overflows the cards take only the reserve: $between px",
                between <= px(touch) + px(H04_GAP_DP) * 2 + px(H04_SLACK_DP))
        }
        chrome.assertRevealed(top, "$state: the top viewport")
        chrome.assertRevealed(footer, "$state: the footer viewport")
        assertTrue("$state: each viewport holds something", top.size.height > 0 && footer.size.height > 0)
    }

    /** The offered action [label], as its one clickable node. */
    fun offered(label: String): SemanticsNode =
        ui.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()

    private fun focused(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Focused) == true

    /**
     * Takes the window to keyboard use by the harness's own route (one real D-pad key, out of touch mode); the shell
     * then steers that first entry to the page's primary action. Asserts that exact action now holds focus and that
     * nothing was dispatched by reaching it. The caller restores touch mode in `finally`.
     */
    fun assertFocusedByTheRoute(label: String) {
        chrome.keyboardMode()
        chrome.expect("the first keyboard entry lands on '$label', the page's primary action") {
            // Read without requiring the node (baseline 181): an action that acted on focus and left the page answers
            // "not focused", so this named expectation, not a missing-node error, is what fails.
            ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().singleOrNull()
                ?.let(::focused) == true
        }
        chrome.assertNothingDispatched("after D-pad focus reached '$label'")
    }

    /** Presses the focused action [label] with a real D-pad centre key, as a controller does. */
    fun pressFocused(label: String) {
        assertTrue("prerequisite: '$label' still holds focus before the press", focused(offered(label)))
        chrome.key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    /** The press opened the real game-folders page: Library left once, its search gone, the folders page drawn. */
    fun assertFoldersShown() {
        chrome.expect("the press leaves Library once") { chrome.departures.get() == 1 }
        chrome.expect("the game-folders page is shown") { chrome.drawn(FOLDERS_TITLE) }
        assertFalse("Library's search is no longer shown", chrome.drawn(LibraryChromeHarness.SEARCH))
        assertTrue("no Home settings after the folders opened", chrome.homes.get() == 0)
        assertTrue("the activity is still in front after the folders opened", chrome.resumed())
    }

    /**
     * The press selected the Hidden scope: the platform button names Hidden, the footer's total is the store's hidden
     * count, and the store's first Hidden game (one bounded page) is drawn among the cards; Library was never left.
     */
    fun assertHiddenShown() {
        chrome.expect("the platform button names Hidden") { chrome.drawn(HIDDEN_BUTTON) }
        val hidden = runBlocking { LibraryShelf.open(chrome.context).hidden() }
        chrome.expect("the footer counts the store's $hidden hidden games") { chrome.footerCountNode(hidden) != null }
        val first = firstHidden()
        assertTrue("prerequisite: the first Hidden game has a title", first?.title != null)
        chrome.expect("the store's first Hidden game '${first?.title}' is among the cards") {
            // A card draws the file name without its extension (GameTitles); the stored title is never drawn.
            ui.onAllNodes(hasText(GameTitles.split(checkNotNull(first?.title)).first) and
                hasAnyAncestor(hasTestTag(BROWSER_GRID)),
                useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Library was never left", chrome.departures.get() == 0)
    }

    private fun firstHidden(): LibraryGamePreview? = runBlocking {
        val catalog = LibraryBrowseCatalog.open(chrome.context)
        try {
            (catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN) as? LibraryBrowseView.Page)?.games?.firstOrNull()
        } finally {
            catalog.close()
        }
    }

    companion object {
        /** LibraryChromeHeightTest's own GAP_DP and SLACK_DP (private there), the same numbers. */
        const val H04_GAP_DP = 3f
        const val H04_SLACK_DP = 4f
        const val FOLDERS_TITLE = "Your game folders"
        const val HIDDEN_BUTTON = "▾  Hidden"
    }
}
