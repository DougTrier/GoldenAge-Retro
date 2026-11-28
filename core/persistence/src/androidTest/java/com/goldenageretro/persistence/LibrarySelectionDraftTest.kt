/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-17.
/**
 * Select mode's durable draft (IMP-07.06; IMPLEMENTATION-BASELINE-266, deferred cases written by baseline 505): every
 * explicit edit is a revision-checked durable write, a stale screen's edit never overwrites a newer draft, Clear keeps
 * its revision so nothing from before it regains authority, retries answer from their receipts, and Select all copies a
 * sealed capture page by page. Real scanned library games; one disposable store per case.
 */
@RunWith(AndroidJUnit4::class)
class LibrarySelectionDraftTest {
    private fun edit(expected: LibrarySelectionSnapshot, action: LibrarySelectionAction, game: LibraryGamePreview,
        id: UUID = UUID.randomUUID()) = LibrarySelectionCommand(id, expected, action, game.gameId, game.identityLinkRevision)

    /** INV-89, INV-117, INV-118: a selection is a durable write a fresh owner reads back, and it moves no Favorite, Hidden or Library clock. */
    @Test fun aSelectionIsDurableAndAFreshOwnerReadsTheSameDraft() = runBlocking {
        withBulkLibrary(5) { b ->
            val games = b.games().take(3)
            val before = (b.shelf.changeStamp() as LibraryChangeRead.Current).stamp
            val empty = b.selections.read(b.context)
            assertEquals("an absent draft is revision zero", 0L, empty.revision)
            assertEquals(0L, empty.selectedCount)
            val draft = b.select(games)
            assertEquals("each explicit edit is one revision", 3L, draft.revision)
            assertEquals(3L, draft.selectedCount)
            assertTrue("a restored draft is inspection only", draft.inspectionOnly)
            val fresh = b.store.librarySelections()
            assertEquals("a fresh owner reads the committed draft", draft, fresh.read(b.context))
            val page = fresh.page(draft)
            assertNull("three targets fit one page", page.next)
            assertEquals(games.map { it.gameId.toString() }.sorted(), page.games.map { it.gameId.toString() })
            assertTrue("$page", page.games.all { it.identity == LibrarySelectionIdentity.Current })
            val shown = b.games().take(6).map { it.gameId }
            assertEquals(games.map { it.gameId }.toSet(), fresh.visible(draft, shown))
            val after = (b.shelf.changeStamp() as LibraryChangeRead.Current).stamp
            assertEquals("draft bookkeeping moves no Library clock", LibraryChange.Unchanged, after.against(before))
            assertEquals("a draft changes no Favorite or Hidden", 0L, b.f.count("library_game_state", "favorite=1 OR hidden=1"))
        }
    }

    /**
     * INV-90, INV-91: a stale screen's edit is a Conflict that shows the newer draft; Clear keeps a positive revision, so an
     * edit from before it never regains authority, even once a reselect has brought back the same count.
     */
    @Test fun aStaleSelectionEditIsAConflictAndNeverOverwritesTheNewerDraft() = runBlocking {
        withBulkLibrary(5) { b ->
            val (a, c) = b.games().let { it[0] to it[1] }
            val shown = b.selections.read(b.context)
            val first = b.selections.edit(edit(shown, LibrarySelectionAction.Select, a))
            assertTrue("$first", first is LibrarySelectionResult.Durable)
            val newer = (first as LibrarySelectionResult.Durable).snapshot
            val stale = b.selections.edit(edit(shown, LibrarySelectionAction.Select, c))
            assertEquals("the stale edit sees the newer draft", LibrarySelectionResult.Conflict(newer), stale)
            assertEquals(LibrarySelectionResult.Conflict(newer), b.selections.edit(edit(shown, LibrarySelectionAction.Unselect, a)))
            assertEquals(newer, b.selections.read(b.context))
            assertEquals(listOf(a.gameId), b.selections.page(newer).games.map { it.gameId })

            val clear = b.selections.edit(LibrarySelectionCommand(UUID.randomUUID(), newer, LibrarySelectionAction.Clear))
            val cleared = (clear as LibrarySelectionResult.Durable).snapshot
            assertEquals(0L, cleared.selectedCount)
            assertEquals("Clear keeps the revision as a tombstone", newer.revision + 1, cleared.revision)
            assertEquals(cleared, b.selections.read(b.context))
            assertEquals("an edit from before Clear is refused", LibrarySelectionResult.Conflict(cleared),
                b.selections.edit(edit(newer, LibrarySelectionAction.Select, c)))

            val reselected = (b.selections.edit(edit(cleared, LibrarySelectionAction.Select, a)) as LibrarySelectionResult.Durable).snapshot
            assertEquals(newer.selectedCount, reselected.selectedCount)
            assertEquals(cleared.revision + 1, reselected.revision)
            assertEquals("the same count again is still not the old draft", LibrarySelectionResult.Conflict(reselected),
                b.selections.edit(edit(newer, LibrarySelectionAction.Unselect, a)))
            assertEquals(reselected, b.selections.read(b.context))
        }
    }

    /**
     * INV-90, INV-91: the same command answers from its receipt without a second revision, an acknowledged edit followed by
     * a newer one is Superseded, an unsent one is Unknown, and a reused operation ID with another payload is refused.
     */
    @Test fun anExactRetryAnswersFromItsReceiptAndAReusedOperationIsRefused() = runBlocking {
        withBulkLibrary(5) { b ->
            val games = b.games()
            val shown = b.selections.read(b.context)
            val once = edit(shown, LibrarySelectionAction.Select, games[0])
            assertEquals("never sent, never acknowledged", LibrarySelectionResult.Unknown(once.operationId), b.selections.resolve(once))
            val first = b.selections.edit(once)
            assertTrue("$first", first is LibrarySelectionResult.Durable)
            assertEquals("the same answer, no second write", first, b.selections.edit(once))
            assertEquals((first as LibrarySelectionResult.Durable).snapshot, b.selections.read(b.context))
            assertEquals("resolving reads the receipt", first, b.selections.resolve(once))

            val next = (b.selections.edit(edit(first.snapshot, LibrarySelectionAction.Select, games[1])) as LibrarySelectionResult.Durable).snapshot
            assertEquals(LibrarySelectionResult.Superseded(next), b.selections.resolve(once))
            assertEquals("a late retry never writes again", LibrarySelectionResult.Superseded(next), b.selections.edit(once))
            assertEquals(next, b.selections.read(b.context))

            assertEquals(LibrarySelectionResult.OperationIdReused,
                b.selections.edit(edit(next, LibrarySelectionAction.Select, games[2], id = once.operationId)))
            assertEquals("a Select without its game is refused", LibrarySelectionResult.InvalidCommand,
                b.selections.edit(LibrarySelectionCommand(UUID.randomUUID(), next, LibrarySelectionAction.Select)))
            assertEquals("nothing else was written", next, b.selections.read(b.context))
        }
    }

    /**
     * INV-09, INV-117, INV-118: Select all copies one sealed all-match capture into the durable draft, one48-target page
     * per exact command; the draft pages back by stable ID, and an old page or a stale copy refuses rather than adopting
     * the newer draft.
     */
    @Test fun selectAllCopiesTheSealedMatchesPageByPageAndAStalePageRefuses() = runBlocking {
        withBulkLibrary(59) { b ->
            val all = b.games().map { it.gameId }.toSet()
            assertEquals(60, all.size)
            val capture = b.sealed(b.allMatches())
            assertEquals(60L, capture.capturedCount)
            val captured = b.captures.page(capture)
            assertEquals(48, captured.targets.size)
            val rest = requireNotNull(captured.next) { "48 of 60 targets leave a next page" }

            val empty = b.selections.read(b.context)
            val firstCopy = LibrarySelectionCopy(UUID.randomUUID(), empty, capture)
            val one = (b.selections.copy(firstCopy) as LibrarySelectionResult.Durable).snapshot
            assertEquals(48L, one.selectedCount)
            assertEquals(empty.revision + 1, one.revision)
            assertEquals("the same page again is its receipt", LibrarySelectionResult.Durable(one, firstCopy.operationId),
                b.selections.copy(firstCopy))
            val stale = b.selections.copy(LibrarySelectionCopy(UUID.randomUUID(), empty, capture, rest))
            assertEquals("a copy from the old draft is refused", LibrarySelectionResult.Conflict(one), stale)
            val two = (b.selections.copy(LibrarySelectionCopy(UUID.randomUUID(), one, capture, rest)) as LibrarySelectionResult.Durable).snapshot
            assertEquals(60L, two.selectedCount)

            val p1 = b.selections.page(two)
            assertEquals(48, p1.games.size)
            val n = requireNotNull(p1.next)
            val p2 = b.selections.page(two, n)
            assertEquals(12, p2.games.size)
            assertNull(p2.next)
            assertEquals("Select all holds exactly the sealed matches", all, (p1.games + p2.games).map { it.gameId }.toSet())

            val last = p2.games.last()
            val changed = b.selections.edit(LibrarySelectionCommand(UUID.randomUUID(), two, LibrarySelectionAction.Unselect,
                last.gameId, last.identityLinkRevision))
            assertEquals(59L, (changed as LibrarySelectionResult.Durable).snapshot.selectedCount)
            try {
                b.selections.page(two, n)
                fail("an old page continued a changed draft")
            } catch (_: IllegalStateException) { }
            assertEquals("selecting changes no Favorite", 0L, b.f.count("library_game_state", "favorite=1"))
        }
    }

    /**
     * INV-90, INV-118: Select all copies every page of a library larger than two pages, as the Select bar does (one
     * explicit copy per sealed page, each from the draft the last one returned), and ends holding exactly the matches.
     * Found 2026-10-10 on API 37: the bar's Select all stopped after two pages with Retry; the persistence case above
     * copies only two. When a page is not Durable the copy is run again outside the uncertain wrapper to name its cause.
     */
    @Test fun selectAllCopiesEveryPageOfALargerLibrary() = runBlocking {
        withBulkLibrary(199) { b ->
            val all = b.games().map { it.gameId }.toSet()
            assertEquals(200, all.size)
            // One game already ticked, as on the bar before Select all; a middle one, so a later page holds it again.
            val games = b.games()
            var draft = b.select(listOf(games[games.size / 2]))
            assertEquals(1L, draft.selectedCount)
            val capture = b.sealed(b.allMatches())
            draft = b.selections.read(b.context)
            var cursor: LibraryCaptureCursor? = null
            var pages = 0
            do {
                val page = b.captures.page(capture, cursor)
                if (page.targets.isEmpty()) break
                val copy = LibrarySelectionCopy(UUID.randomUUID(), draft, capture, cursor)
                val result = b.selections.copy(copy)
                if (result !is LibrarySelectionResult.Durable) {
                    val cause = runCatching {
                        b.store.callerBoundTransaction { meta -> LibrarySelectionCopyRows.copy(this, meta, copy, copy.digest(), true) }
                    }
                    fail("page ${pages + 1} of Select all answered $result; run directly: $cause")
                }
                draft = (result as LibrarySelectionResult.Durable).snapshot
                pages++
                cursor = page.next
            } while (cursor != null)
            assertEquals("five pages of at most 48", 5, pages)
            assertEquals("Select all holds every match", 200L, draft.selectedCount)
        }
    }

    /**
     * INV-424: Clear empties the selection whatever it holds (none, one or several picks) as one durable revision, never
     * refused as uncertain. Found 2026-10-10 on API 37: Clear of 97 picks answered "Could not confirm this selection
     * change", because only a Clear of exactly one pick passed the store's one-row write check.
     */
    @Test fun clearEmptiesASelectionOfAnySize() = runBlocking {
        withBulkLibrary(5) { b ->
            val games = b.games()
            for (size in listOf(0, 1, 3, games.size)) {
                val draft = b.select(games.take(size))
                assertEquals(size.toLong(), draft.selectedCount)
                val cleared = b.selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Clear,
                    null, null))
                assertTrue("Clear of $size picks: $cleared", cleared is LibrarySelectionResult.Durable)
                val after = (cleared as LibrarySelectionResult.Durable).snapshot
                assertEquals("Clear of $size picks leaves none", 0L, after.selectedCount)
                assertEquals("Clear of $size picks is one revision", draft.revision + 1, after.revision)
            }
        }
    }
}
