/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Library's read account (baselines 191 and 191 C1; INV-03/80/88/89/90/91/92/181). 01 is an observation, never a
 * regression proof: it reads whatever library the device's store holds now, through the app's own catalog and shelf,
 * never written; every outcome is named, and the comparison of its separately read parts is printed, never asserted
 * as one snapshot. 02 to 05 run the account's own paging deterministically on the store's own outcome
 * values: a first non-page outcome is named with no games; a later one makes a named partial read with no whole
 * count; a read over its budget keeps exactly the budget and says so; a whole read within budget is whole.
 */
@RunWith(AndroidJUnit4::class)
class LibraryReadAccountTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun game(n: Int, hidden: Boolean? = false) = LibraryGamePreview(UUID(0, n.toLong()), "snes", "Game $n",
        LibraryTitleSource.UNKNOWN, false, false, hidden, 1, 1, 1, true)

    private fun page(games: List<LibraryGamePreview>, next: UUID?, count: Long = 100) = LibraryBrowseView.Page(
        LibraryBrowseSummary(UUID(1, 1), UUID(1, 2), true, count, 0, 0, false, 1), games, next, true)

    private fun paged(vararg views: LibraryBrowseView, limit: Int = LibraryReadAccount.LIMIT) = runBlocking {
        val rest = views.drop(1).iterator()
        LibraryReadAccount.page({ views.first() }, { rest.next() }, limit)
    }

    // 01 (an observation of the device's store, never a regression proof of H1 or H2)
    @Test fun theDevicesLibraryIsReadAndEveryOutcomeIsNamed() {
        val account = LibraryReadAccount.take(context)
        println("191 read account: $account")
        assertTrue("every outcome the account read is named ($account)", account.entriesOutcome.isNotBlank() &&
            account.paged?.outcome?.isNotBlank() != false && account.outOfView.isNotBlank())
        println("191 observation (separate sessions, not one snapshot): shelf shown ${account.shelfShown}, " +
            "not-hidden scope ${account.paged?.count}, out of view ${account.outOfView}")
    }

    // 02
    @Test fun aFirstNonPageOutcomeIsNamedWithNoGames() {
        val result = paged(LibraryBrowseView.InvalidView)
        assertEquals("a first non-page outcome is named, with no games", Triple("InvalidView", 0, false),
            Triple(result.outcome, result.ids.size, result.whole))
    }

    // 03
    @Test fun aLaterNonPageOutcomeIsANamedPartialReadWithNoWholeCount() {
        val result = paged(page(listOf(game(1), game(2)), UUID(2, 1)), LibraryBrowseView.Changed)
        assertEquals("a later non-page outcome is a named partial read, never whole", "Page then Changed" to false,
            result.outcome to result.whole)
        assertEquals("only what was read before it is kept", 2, result.ids.size)
    }

    // 04
    @Test fun aReadOverItsBudgetKeepsExactlyTheBudgetAndSaysSo() {
        val result = paged(page((1..3).map { game(it) }, UUID(2, 1)), page((4..6).map { game(it) }, null), limit = 4)
        assertEquals("a read over its budget keeps exactly the budget and says so", Triple(4, true, false),
            Triple(result.ids.size, result.over, result.whole))
    }

    // 05
    @Test fun aWholeReadWithinBudgetIsWholeAndCountsOnlyTheNotHidden() {
        val result = paged(page(listOf(game(1), game(2, hidden = true)), UUID(2, 1)), page(listOf(game(3)), null))
        assertEquals("a whole read within budget is whole and counts only the not-hidden games",
            Triple("Page", true, 2), Triple(result.outcome, result.whole, result.ids.size))
    }
}
