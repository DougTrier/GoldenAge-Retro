/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The all-hidden page's Open Hidden route, read by what the cards actually draw (baseline 184; INV-49/51/181/267/321):
 * on the synthetic owned population (the seeded phase; its first game is "Game 0.gbc"), every game is hidden through
 * the store's own journalled writes (OwnedHiddenLibrary), the shell's keyboard route lands on Open Hidden and a real
 * D-pad centre opens Hidden; the platform button names Hidden and the first Hidden game is drawn among the cards by
 * its shown name, "Game 0" (a card shows the file name without its extension). LibraryPlaceholderTest 04 looks for the
 * stored title "Game 0.gbc" there, which no card draws: that oracle is corrected only as a proposal. A failure is
 * reported (LibraryFailureProbe) before the hidden games are shown again; nothing else is written.
 */
@RunWith(AndroidJUnit4::class)
class LibraryHiddenRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val route = LibraryRouteFixtures(ui, chrome)

    private fun firstHidden(): LibraryGamePreview? = runBlocking {
        val catalog = LibraryBrowseCatalog.open(chrome.context)
        try {
            (catalog.firstFiltered(LibraryBrowseScope.LOCAL_HIDDEN) as? LibraryBrowseView.Page)?.games?.firstOrNull()
        } finally {
            catalog.close()
        }
    }

    // 01
    @Test fun theHiddenRouteDrawsTheFirstHiddenGameByItsShownName() {
        val owned = OwnedHiddenLibrary(chrome.context)
        try {
            owned.hideAll()
            chrome.show(Profile.F2_360)
            try {
                route.assertFocusedByTheRoute(OPEN_HIDDEN)
                route.pressFocused(OPEN_HIDDEN)
                chrome.expect("the platform button names Hidden") { chrome.drawn(LibraryRouteFixtures.HIDDEN_BUTTON) }
                // Whatever library this device holds, not only the nightly's synthetic one ("Game 0.gbc" shown as
                // "Game 0"): the populated emulator's first Hidden game was "2020 Super Baseball (USA).smc" (QA-01.08).
                val stored = checkNotNull(firstHidden()?.title) { "prerequisite: a first Hidden game with a stored title" }
                val shown = GameTitles.release(stored).title
                assertTrue("prerequisite: '$stored' is shown by a name of its own, '$shown', not its file name",
                    shown.isNotEmpty() && shown != stored && stored.startsWith(shown))
                chrome.expect("the first Hidden game is drawn among the cards as '$shown', its file name without the " +
                    "extension and tags") {
                    ui.onAllNodes(hasText(shown) and hasAnyAncestor(hasTestTag(BROWSER_GRID)), useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals("Library was never left", 0, chrome.departures.get())
            } catch (failure: Throwable) {
                LibraryFailureProbe.report("the Hidden route", METHOD, "F2_360", ui, chrome, failure)
                throw failure
            } finally {
                chrome.restoreTouchMode()
            }
        } finally {
            owned.restore()
        }
    }

    private companion object {
        const val OPEN_HIDDEN = "Open Hidden"
        const val METHOD = "theHiddenRouteDrawsTheFirstHiddenGameByItsShownName"
    }
}
