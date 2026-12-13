/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.LibraryBrowsePages.Accepted
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869: the Library grid's pages belong to the browse occurrence they were read for, and to no other. */
class LibraryBrowsePagesTest {
    /** A browse occurrence: two equal-looking ones are still different occurrences. */
    private data class Occurrence(val name: String)

    private val first = Occurrence("All")
    private val second = Occurrence("All")
    private val token = UUID(1, 1)

    private fun game(n: Long) = LibraryGamePreview(UUID(0x2000L, n), "gbc", "Game $n",
        LibraryTitleSource.entries.first(), unavailable = false, favorite = false, hidden = false,
        favoriteRevision = 1, hiddenRevision = 1, identityLinkRevision = 1, editable = true)

    private fun summary(count: Long) = LibraryBrowseSummary(UUID(2, 2), UUID(3, 3), completeScope = true,
        visibleCount = count, unavailableCount = 0, unclassifiedCount = 0, updatePending = false, userStateEpoch = 1)

    private fun page(vararg games: LibraryGamePreview, next: UUID? = null, letterFound: Boolean = true,
        count: Long = 9) =
        LibraryBrowseView.Page(summary(count), games.toList(), next, letterFound)

    private val any: (LibraryBrowseSummary) -> Boolean = { true }

    @Test fun acceptedSummaryBelongsOnlyToItsExactOccurrenceEvenWithTheSameCount() {
        val pages = LibraryBrowsePages<Occurrence>()
        val older = page()
        val newer = older.copy(summary = older.summary.copy(userStateEpoch = 2L))
        pages.begin(first)
        pages.accept(older, first, 1, any)
        assertSame(older.summary, pages.summaryFor(first))
        assertNull(pages.summaryFor(second))
        pages.begin(second)
        assertNull(pages.summaryFor(first))
        assertNull(pages.summaryFor(second))
        assertEquals(Accepted.Added, pages.accept(newer, second, 2, any))
        assertEquals(Accepted.Ignored, pages.accept(older, first, 1, any))
        assertSame(newer.summary, pages.summaryFor(second))
        assertEquals(newer.summary.visibleCount, pages.countFor(second))
        pages.release()
        assertNull(pages.summaryFor(second))
        assertNull(pages.countFor(second))
        assertEquals(Accepted.Ignored, pages.accept(newer, second, 2, any))
        assertNull(pages.summaryFor(second))
    }

    @Test fun rejectedPagesNeverSupplyOrReplaceAnAcceptedSummary() {
        val pages = LibraryBrowsePages<Occurrence>()
        val accepted = page(next = token)
        val other = page(count = 10L)
        pages.begin(first)
        assertEquals(Accepted.LetterMissing, pages.accept(other.copy(letterFound = false), first, 1, any))
        assertNull(pages.summaryFor(first))
        pages.accept(accepted, first, 1, any)
        assertEquals(Accepted.CollectionRefused, pages.accept(other, first, 1) { false })
        assertSame(accepted.summary, pages.summaryFor(first))
        assertEquals(accepted.summary.visibleCount, pages.countFor(first))
    }

    @Test fun onlyTheActiveContinuationCanRetireItsPrefixAndRequestOneFreshSession() {
        val pages = LibraryBrowsePages<Occurrence>()
        val original = page(next = token)
        pages.begin(first)
        pages.accept(original, first, 1, any)
        pages.loading = true
        val changed = LibraryBrowseView.Changed
        assertFalse(pages.retryContinuation(changed, second, token))
        assertFalse(pages.retryContinuation(changed, first, UUID(9, 1)))
        for (answer in listOf(LibraryBrowseView.StoreChanged, LibraryBrowseView.InvalidView,
            LibraryBrowseView.Unavailable, LibraryBrowseView.Closed, LibraryBrowseView.Cancelled,
            LibraryBrowseView.Busy, LibraryBrowseView.NoView, LibraryBrowseView.LocaleChanged, page())) {
            assertFalse(pages.retryContinuation(answer, first, token))
        }
        assertEquals(token, pages.next)
        assertSame(original.summary, pages.summaryFor(first))
        assertTrue(pages.retryContinuation(changed, first, token))
        assertTrue(pages.retriedFor(first))
        assertTrue(pages.loading)
        assertNull(pages.next)
        assertNull(pages.countFor(first))
        assertNull(pages.summaryFor(first))
        pages.begin(first)
        val fresh = original.copy(summary = original.summary.copy(userStateEpoch = 2L))
        pages.accept(fresh, first, 1, any)
        assertFalse(pages.retryContinuation(changed, first, token))
        assertSame(fresh.summary, pages.summaryFor(first))
        pages.release()
        assertFalse(pages.retryContinuation(changed, first, token))
        pages.begin(second)
        pages.accept(page(next = token), second, 2, any)
        assertTrue(pages.retryContinuation(changed, second, token))
    }

    @Test fun aPageIsAddedForTheHeldOccurrenceOnly() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        assertEquals(Accepted.Added, pages.accept(page(game(1), game(2), next = token), first, 4, any))
        assertEquals(listOf(game(1), game(2)), pages.shown(first))
        assertEquals(token, pages.next)
        assertEquals(9L, pages.countFor(first))

        assertEquals("an equal-looking occurrence is another", Accepted.Ignored,
            pages.accept(page(game(3)), second, 4, any))
        assertEquals(2, pages.games.size)
        assertEquals(emptyList<LibraryGamePreview>(), pages.shown(second))
        assertNull(pages.countFor(second))
        assertTrue("another occurrence is loading until its own read begins", pages.loadingFor(second))
    }

    @Test fun beginDropsWhatTheOldOccurrenceRead() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        pages.accept(page(game(1), next = token), first, 1, any)
        pages.failed = true
        pages.begin(second)
        assertEquals(emptyList<LibraryGamePreview>(), pages.games.toList())
        assertNull(pages.next)
        assertFalse(pages.failed)
        assertNull("the old count is gone", pages.countFor(first))
        assertEquals("the old occurrence's late page", Accepted.Ignored, pages.accept(page(game(2)), first, 1, any))
        assertTrue(pages.games.isEmpty())
    }

    @Test fun releaseHoldsNothing() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        pages.accept(page(game(1)), first, 1, any)
        pages.release()
        assertFalse(pages.holds(first))
        assertTrue(pages.shown(first).isEmpty())
        assertEquals(Accepted.Ignored, pages.accept(page(game(2)), first, 1, any))
    }

    @Test fun aMissingLetterAddsNothing() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        assertEquals(Accepted.LetterMissing,
            pages.accept(page(game(1), next = token, letterFound = false), first, 1, any))
        assertTrue(pages.games.isEmpty())
        assertNull(pages.next)
        assertNull(pages.countFor(first))
    }

    @Test fun aPageForAnotherCollectionStopsTheList() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        pages.accept(page(game(1), next = token), first, 1, any)
        assertEquals(Accepted.CollectionRefused, pages.accept(page(game(2), next = token), first, 1) { false })
        assertTrue(pages.failedFor(first))
        assertNull(pages.next)
        assertEquals("nothing from the refused page", listOf(game(1)), pages.games.toList())
    }

    @Test fun noLibraryYetIsEmptyNotFailed() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        assertEquals(Accepted.Ended, pages.accept(LibraryBrowseView.NoView, first, 7, any))
        assertFalse(pages.failedFor(first))
        assertEquals(7, pages.neverBuiltAt)

        pages.begin(second)
        assertEquals(Accepted.Ended, pages.accept(LibraryBrowseView.Unavailable, second, 8, any))
        assertTrue(pages.failedFor(second))
        assertNull("a built library's failure clears it", pages.neverBuiltAt)
    }

    @Test fun aPageClearsNeverBuilt() {
        val pages = LibraryBrowsePages<Occurrence>()
        pages.begin(first)
        pages.accept(LibraryBrowseView.NoView, first, 1, any)
        pages.begin(second)
        pages.accept(page(game(1)), second, 2, any)
        assertNull(pages.neverBuiltAt)
    }
}
