/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real bounded reads over a large, skewed library (baseline 197) at 10,000 and 100,000 synthetic games, with a
 * genuinely published shown head and a retained older build of the same size class so a full entry scan cannot hide.
 * Membership is checked against the fixture's own expectation (source-document prefixes and generated ids), never the
 * production SQL; timings and plans are scoped observations for root to bind, never a performance PASS. Research:
 * sqlite.org queryplanner-ng §5.1–5.3 (a planner change turned milliseconds into seconds) and profile.html §4
 * (estimates chose a slower join order than measurement) are methodology, not this app's cause or fix.
 */
@RunWith(AndroidJUnit4::class)
class LargeLibraryBoundedReadScaleTest {
    /** [read] as a [T] after a named assertion of its type: a wrong outcome is that red, never a cast. */
    private inline fun <reified T : LibraryBoundedRead> expect(what: String, read: LibraryBoundedRead): T {
        assertTrue("$what ($read)", read is T)
        return read as T
    }

    private fun Set<UUID>.text(): Set<String> = mapTo(HashSet(), UUID::toString)

    /** Boundary 1: root-1 removed; the executed REMOVED read is head-first and returns exactly root-1's games. */
    private fun removed(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            val report = LargeLibraryReport(library)
            assertTrue("prerequisite: root-1 removed", library.folders.remove(library.rootId(1)))
            val expected = library.headIds("root-1-")
            assertEquals("prerequisite: exactly S/20 removed games", scale / 20, expected.size)
            val plan = largePlan(library.store, LibraryBrowseReader.BOUNDED_REMOVED_GAMES)
            report.plan("removed", plan)
            assertLargeHeadFirst(plan)
            assertEquals("the executed REMOVED statement returns exactly the removed games within its cap",
                expected.size.toLong(), largeStatementRows(library.store, LibraryBrowseReader.BOUNDED_REMOVED_GAMES,
                    LibraryBoundedRead.MAX_IDS + 1L))
            val read = expect<LibraryBoundedRead.Excluded>("the removed games are read complete",
                library.catalog().excludedGames(LibraryBoundedRead.MAX_IDS))
            assertEquals("exactly the independently expected removed games", expected, read.ids.text())
            report.series(largeSamples("removed_excluded", SAMPLES, {
                library.catalog().excludedGames(LibraryBoundedRead.MAX_IDS)
            }) { assertEquals("every sample is the same complete set", read, it) })
            report.environment("removed")
        }
    }

    /**
     * Boundary 2: both "System 1" folders unticked and root-1 removed. The out-of-view set is the exact deduplicated
     * union; the shown read is complete at 10,000 and refused whole at 100,000. UNTICKED's plan is reported as it is.
     */
    private fun unticked(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            val report = LargeLibraryReport(library)
            library.outOfView()
            val union = union(library)
            val read = expect<LibraryBoundedRead.Excluded>("the out-of-view games are read complete",
                library.catalog().excludedGames(LibraryBoundedRead.MAX_IDS))
            assertEquals("exactly the independent union, each game once", union, read.ids.text())
            report.plan("unticked", largePlan(library.store, LibraryFolderScopeQueries.UNTICKED_GAMES))
            val shown = library.catalog().shownGames(LibraryBoundedRead.MAX_IDS, LibraryBoundedRead.MAX_IDS)
            if (scale <= LibraryBoundedRead.MAX_IDS) shownComplete(library, union, read, shown)
            else assertEquals("more shown games than the limit are refused whole, never truncated",
                LibraryBoundedRead.TooMany(read.stamp, LibraryBoundedSet.SHOWN, LibraryBoundedRead.MAX_IDS), shown)
            report.series(largeSamples("unticked_excluded", SAMPLES, {
                library.catalog().excludedGames(LibraryBoundedRead.MAX_IDS)
            }) { assertEquals("every sample is the same complete union", read, it) })
            report.series(largeSamples("unticked_shown", SAMPLES, {
                library.catalog().shownGames(LibraryBoundedRead.MAX_IDS, LibraryBoundedRead.MAX_IDS)
            }) { assertEquals("every sample is the same outcome", shown, it) })
            report.environment("unticked")
        }
    }

    /** The independent union, after proving the overlap the read must deduplicate and its statements' row counts. */
    private suspend fun union(library: LargeLibrary): Set<String> {
        val removed = library.headIds("root-1-")
        val untickedRoot0 = library.headIds("root-0-file-System 1/")
        val untickedRoot1 = library.headIds("root-1-file-System 1/")
        val union = removed + untickedRoot0
        assertEquals("prerequisite: exactly S/10 games are out of view", library.shape.union, union.size)
        assertTrue("prerequisite: root-1's System 1 is both removed and unticked", removed.containsAll(untickedRoot1))
        val removedRows = largeStatementRows(library.store, LibraryBrowseReader.BOUNDED_REMOVED_GAMES,
            LibraryBoundedRead.MAX_IDS + 1L)
        val untickedRows = largeStatementRows(library.store, LibraryFolderScopeQueries.UNTICKED_GAMES,
            LibraryBoundedRead.MAX_IDS + 1L)
        assertEquals("the REMOVED statement returns each removed game once", removed.size.toLong(), removedRows)
        assertEquals("the UNTICKED statement returns each unticked game once",
            (untickedRoot0.size + untickedRoot1.size).toLong(), untickedRows)
        assertTrue("prerequisite: the two statements overlap, so deduplication is exercised",
            removedRows + untickedRows > union.size)
        return union
    }

    /** The complete shown read: every head game not out of view, each once, none of the union, same snapshot. */
    private suspend fun shownComplete(library: LargeLibrary, union: Set<String>, excluded: LibraryBoundedRead.Excluded,
        shown: LibraryBoundedRead) {
        val complete = expect<LibraryBoundedRead.Shown>("the shown games are read complete", shown)
        val expected = library.headIds("") - union
        val ids = complete.games.map { it.gameId.toString() }
        assertEquals("each shown game appears once", ids.size, ids.toSet().size)
        assertEquals("the shown games are exactly the head minus the union", expected, ids.toSet())
        assertEquals("filtered by exactly the union read in the same snapshot", excluded.ids, complete.excluded)
        assertEquals("with the excluded read's own authority", excluded.authority, complete.authority)
    }

    /**
     * Boundary 3: at the union U, complete; at U-1 and 0, refused whole; past MAX_IDS, InvalidArgument; an
     * unpreparable statement is Unavailable; a damaged deep id is InvalidView. None is ever an empty or partial set.
     */
    private fun cap(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            library.outOfView()
            val union = library.shape.union
            assertEquals("prerequisite: the fixture's union", union, union(library).size)
            suspend fun read(limit: Int) = library.catalog().excludedGames(limit)
            val complete = expect<LibraryBoundedRead.Excluded>("the union at exactly its limit is read complete",
                read(union))
            assertEquals(union, complete.ids.size)
            assertEquals("one under the union is TooMany, never truncated",
                LibraryBoundedRead.TooMany(complete.stamp, LibraryBoundedSet.EXCLUDED, union - 1), read(union - 1))
            assertEquals("limit 0 is TooMany, never an empty set",
                LibraryBoundedRead.TooMany(complete.stamp, LibraryBoundedSet.EXCLUDED, 0), read(0))
            assertEquals("past MAX_IDS is InvalidArgument", LibraryBoundedRead.InvalidArgument,
                read(LibraryBoundedRead.MAX_IDS + 1))
            shownCap(library, complete)
            failures(library, union)
        }
    }

    /** The shown set at its exact size is complete and one under it is refused (10k); at 100k it exceeds MAX_IDS. */
    private suspend fun shownCap(library: LargeLibrary, excluded: LibraryBoundedRead.Excluded) {
        val shown = library.shape.head - library.shape.union
        val max = LibraryBoundedRead.MAX_IDS
        if (shown <= max) {
            val exact = expect<LibraryBoundedRead.Shown>("the shown set at its exact size is read complete",
                library.catalog().shownGames(shown, max))
            assertEquals(shown, exact.games.size)
            assertEquals("one under the shown set is TooMany, never truncated",
                LibraryBoundedRead.TooMany(excluded.stamp, LibraryBoundedSet.SHOWN, shown - 1),
                library.catalog().shownGames(shown - 1, max))
        } else {
            assertEquals("a shown set past MAX_IDS is TooMany at MAX_IDS",
                LibraryBoundedRead.TooMany(excluded.stamp, LibraryBoundedSet.SHOWN, max),
                library.catalog().shownGames(max, max))
        }
    }

    /** Unavailable for an unpreparable statement, restored, then InvalidView for one damaged deep removed id. */
    private suspend fun failures(library: LargeLibrary, union: Int) {
        library.store.assetTransaction {
            execSQL("ALTER TABLE library_root_include RENAME COLUMN documentId TO folderId")
        }
        assertEquals("a statement the store cannot prepare is Unavailable, never empty", LibraryBoundedRead.Unavailable,
            library.catalog().excludedGames(union))
        library.store.assetTransaction {
            execSQL("ALTER TABLE library_root_include RENAME COLUMN folderId TO documentId")
        }
        assertTrue("prerequisite: the restored store reads complete again",
            library.catalog().excludedGames(union) is LibraryBoundedRead.Excluded)
        largeDamage(library, deepestRemoved(library))
        assertEquals("one damaged id deep in a large read is InvalidView, never skipped or truncated",
            LibraryBoundedRead.InvalidView, library.catalog().excludedGames(union))
    }

    /** The rowid of the removed head entry the head-first read reaches last, by the browse index's own order. */
    private suspend fun deepestRemoved(library: LargeLibrary): Long = library.store.assetTransaction {
        usePrepared("SELECT e.rowid FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
            "WHERE h.scopeKind='local_library' AND substr(e.sourceDocumentId,1,7)='root-1-' " +
            "ORDER BY e.unknownOrder DESC,e.sortKey DESC,e.gameId DESC LIMIT 1") { check(it.step()); it.getLong(0) }
    }

    /** R01: REMOVED at 10,000. */
    @Test fun r01RemovedFolderReadIsHeadFirstAndExactAtTenThousand() = removed(TEN_THOUSAND)

    /** R02: REMOVED at 100,000. */
    @Test fun r02RemovedFolderReadIsHeadFirstAndExactAtHundredThousand() = removed(HUNDRED_THOUSAND)

    /** U01: UNTICKED and shown at 10,000. */
    @Test fun u01UntickedUnionIsDeduplicatedAndTheShownReadCompleteAtTenThousand() = unticked(TEN_THOUSAND)

    /** U02: UNTICKED and shown at 100,000. */
    @Test fun u02UntickedUnionIsDeduplicatedAndTheShownReadRefusedWholeAtHundredThousand() = unticked(HUNDRED_THOUSAND)

    /** C01: caps and named failures at 10,000. */
    @Test fun c01CapsAndNamedFailuresHoldAtTenThousand() = cap(TEN_THOUSAND)

    /** C02: caps at the MAX_IDS edge and named failures at 100,000. */
    @Test fun c02CapsAtTheMaxEdgeAndNamedFailuresHoldAtHundredThousand() = cap(HUNDRED_THOUSAND)

    private companion object {
        const val TEN_THOUSAND = 10_000
        const val HUNDRED_THOUSAND = 100_000
        const val SAMPLES = 5
    }
}
