/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The production membership clock under bounded transactional batches over a large library (baseline 197; INV-181,
 * INV-267). Every membership row advances it by exactly one; a batch that fails on its own repeated key in the store's
 * writer transaction is rolled back whole, so its rows, clock and authority are unchanged and every acknowledged
 * setting and choice is kept; a checked hide under an authority read before a committed batch is refused before any
 * receipt, inverse or choice. Telemetry is a guarded absolute cost with every trigger in place: no clocked/unclocked
 * comparison, no trigger removed, no causation claimed, no native disk failure, process death or power loss.
 */
@RunWith(AndroidJUnit4::class)
class LargeLibraryMembershipClockScaleTest {
    /** Every durable trace a choice write leaves: meta, receipts, inverses, choices and choice counts (193 m-tests). */
    private suspend fun ledger(store: DurableStore): List<String> = store.assetTransaction {
        listOf("SELECT revision,receiptCount,receiptBytes FROM store_meta", "SELECT COUNT(*) FROM operation_receipt",
            "SELECT COUNT(*) FROM library_game_state_receipt", "SELECT COUNT(*) FROM undo_operation",
            "SELECT COUNT(*) FROM library_game_state_undo",
            "SELECT group_concat(gameId||':'||IFNULL(favorite,'-')||':'||IFNULL(hidden,'-')) FROM library_game_state",
            "SELECT group_concat(hiddenCount) FROM library_browse_choice_count").map { query ->
            usePrepared(query) { s ->
                check(s.step())
                (0 until s.getColumnCount()).joinToString("|") { if (s.isNull(it)) "∅" else s.getText(it) }
            }
        }
    }

    /** The scope authority now, from a complete bounded read with nothing out of view. */
    private suspend fun authority(library: LargeLibrary): LibraryScopeAuthority {
        val read = library.catalog().excludedGames(0)
        assertTrue("prerequisite: nothing is out of view, so the read is complete ($read)",
            read is LibraryBoundedRead.Excluded)
        return (read as LibraryBoundedRead.Excluded).authority
    }

    /** A real cartridge's game id and identity link revision in the shown head. */
    private suspend fun game(library: LargeLibrary, document: String): Pair<UUID, Long> =
        library.store.assetTransaction {
            usePrepared("SELECT e.gameId,i.linkRevision FROM library_browse_head h JOIN library_browse_entry e " +
                "ON e.browseId=h.browseId JOIN game_identity i ON i.gameId=e.gameId " +
                "WHERE h.scopeKind='local_library' AND e.sourceDocumentId=?") {
                it.bindText(1, "root-0-file-$document")
                assertTrue("prerequisite: the head holds $document", it.step())
                UUID.fromString(it.getText(0)) to it.getLong(1)
            }
        }

    private suspend fun hide(store: DurableStore, game: Pair<UUID, Long>, authority: LibraryScopeAuthority) =
        store.snapshot().let { s ->
            CheckedGameStateSet(GameStateSet(s.generation, s.epoch, UUID.randomUUID(), game.first,
                GameStateField.Hidden, game.second, 0, true), authority)
        }

    /** A durable setting edit and a durable favourite choice, made before any batch; returns the favourite game. */
    private suspend fun acknowledged(library: LargeLibrary): UUID {
        val store = library.store
        val start = store.snapshot()
        val setting = EditCommand(start.generation, start.epoch, UUID.randomUUID(), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(true))))
        assertTrue("prerequisite: a durable setting edit", store.edit(setting) is EditResult.Durable)
        val favorite = game(library, FAVORITE)
        val now = store.snapshot()
        val choice = store.setGameState(GameStateSet(now.generation, now.epoch, UUID.randomUUID(), favorite.first,
            GameStateField.Favorite, favorite.second, 0, true))
        assertTrue("prerequisite: a durable favourite choice ($choice)", choice is GameStateWrite.Durable)
        return favorite.first
    }

    /** Boundary 4: exact deltas, whole rollback with everything acknowledged kept, and the stale hide refused. */
    private fun clock(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            val store = library.store
            val favorite = acknowledged(library)
            val fields = store.snapshot().fields
            val template = library.membershipTemplate()
            val before = authority(library)
            val start = library.clock()
            assertTrue("prerequisite: the clock is trusted ($start)", start is MembershipClock.Valid)
            val revision = (start as MembershipClock.Valid).revision
            val ledger = ledger(store)
            val rows = library.batchRows()
            val failure = library.abortedBatch(template, 0 until BATCH)
            assertTrue("the batch failed on its own repeated key ($failure)",
                failure is android.database.SQLException &&
                failure.message.orEmpty().contains("UNIQUE constraint failed: scan_observation"))
            assertEquals("the aborted batch left no row", rows, library.batchRows())
            assertEquals("and no clock step", MembershipClock.Valid(revision), library.clock())
            assertEquals("and the authority read before it is still current", before, authority(library))
            assertEquals("no acknowledged write changed", ledger, ledger(store))
            assertEquals("the acknowledged setting is retained", fields, store.snapshot().fields)
            library.membershipBatch(template, 0 until BATCH)
            assertEquals("a committed batch adds exactly its rows", rows + BATCH, library.batchRows())
            assertEquals("a committed batch advances the clock by exactly its rows",
                MembershipClock.Valid(revision + BATCH), library.clock())
            stale(library, before)
            assertEquals("the acknowledged setting survives every batch", fields, store.snapshot().fields)
            assertTrue("the acknowledged favourite survives every batch", ledger(store)[5].contains("$favorite:1:"))
            LargeLibraryReport(library).emit("boundary=clock batch=$BATCH clockBefore=$revision " +
                "clockAfter=${library.clock()} batchRows=${library.batchRows()} rollback=whole")
        }
    }

    /** The stale hide refused with nothing written, then the current authority admitted. */
    private suspend fun stale(library: LargeLibrary, before: LibraryScopeAuthority) {
        val store = library.store
        val target = game(library, HIDDEN)
        val ledger = ledger(store)
        val command = hide(store, target, before)
        assertEquals("a stale authority is refused", GameStateWrite.ScopeChanged, store.setGameStateChecked(command))
        assertEquals("and writes no receipt, inverse, choice or count", ledger, ledger(store))
        assertNull("no receipt", store.assetTransaction { OperationReceipts.find(this, command.set.operationId) })
        val current = authority(library)
        assertEquals("the current authority is exactly one batch later", before.membershipRevision + BATCH,
            current.membershipRevision)
        val written = store.setGameStateChecked(hide(store, target, current))
        assertTrue("a hide under the current authority is durable ($written)", written is GameStateWrite.Durable)
    }

    /**
     * Boundary 5: fixed bounded membership batches (inserts then deletes) with an exact clock delta each, and the
     * bounded reads before and after games go out of view; first and subsequent samples are reported apart.
     */
    private fun telemetry(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            val report = LargeLibraryReport(library)
            report.environment("built")
            val template = library.membershipTemplate()
            val start = library.clock()
            assertTrue("prerequisite: the clock is trusted ($start)", start is MembershipClock.Valid)
            var expected = (start as MembershipClock.Valid).revision
            for (delete in listOf(false, true)) {
                val nanos = LongArray(BATCHES)
                for (batch in 0 until BATCHES) {
                    val began = SystemClock.elapsedRealtimeNanos()
                    library.membershipBatch(template, batch * BATCH until (batch + 1) * BATCH, delete)
                    nanos[batch] = SystemClock.elapsedRealtimeNanos() - began
                    expected += BATCH
                    assertEquals("every batch advances the clock by exactly its rows", MembershipClock.Valid(expected),
                        library.clock())
                }
                val label = if (delete) "membership_delete_$BATCH" else "membership_insert_$BATCH"
                report.series(LargeSamples(label, nanos[0], nanos.copyOfRange(1, BATCHES).also { it.sort() }))
            }
            assertEquals("every batch row was removed again", 0L, library.batchRows())
            reads(library, report)
            report.environment("measured")
        }
    }

    private suspend fun reads(library: LargeLibrary, report: LargeLibraryReport) {
        val max = LibraryBoundedRead.MAX_IDS
        report.series(largeSamples("in_view_excluded", SAMPLES, { library.catalog().excludedGames(max) }) {
            assertTrue("nothing out of view reads complete and empty ($it)",
                it is LibraryBoundedRead.Excluded && it.ids.isEmpty())
        })
        report.series(largeSamples("in_view_shown", SAMPLES, { library.catalog().shownGames(max, max) }) {
            assertTrue("every head game shown exceeds MAX_IDS and is refused whole ($it)",
                it is LibraryBoundedRead.TooMany && it.set == LibraryBoundedSet.SHOWN)
        })
        library.outOfView()
        report.plan("removed", largePlan(library.store, LibraryBrowseReader.BOUNDED_REMOVED_GAMES))
        report.plan("unticked", largePlan(library.store, LibraryFolderScopeQueries.UNTICKED_GAMES))
        report.series(largeSamples("out_of_view_excluded", SAMPLES, { library.catalog().excludedGames(max) }) {
            assertTrue("the union reads complete ($it)",
                it is LibraryBoundedRead.Excluded && it.ids.size == library.shape.union)
        })
        report.series(largeSamples("out_of_view_shown", SAMPLES, { library.catalog().shownGames(max, max) }) {
            assertTrue("the shown read is complete at 10,000 and refused whole past MAX_IDS ($it)",
                if (library.shape.head - library.shape.union <= max) it is LibraryBoundedRead.Shown
                else it is LibraryBoundedRead.TooMany && it.set == LibraryBoundedSet.SHOWN)
        })
    }

    /** K01: clock, rollback and authority at 10,000. */
    @Test fun k01BatchesAdvanceTheClockExactlyAndAFailedBatchRollsBackWholeAtTenThousand() = clock(TEN_THOUSAND)

    /** K02: clock, rollback and authority at 100,000. */
    @Test fun k02BatchesAdvanceTheClockExactlyAndAFailedBatchRollsBackWholeAtHundredThousand() =
        clock(HUNDRED_THOUSAND)

    /** T01: guarded telemetry at 10,000. */
    @Test fun t01GuardedMembershipAndReadTelemetryAtTenThousand() = telemetry(TEN_THOUSAND)

    /** T02: guarded telemetry at 100,000. */
    @Test fun t02GuardedMembershipAndReadTelemetryAtHundredThousand() = telemetry(HUNDRED_THOUSAND)

    private companion object {
        const val TEN_THOUSAND = 10_000
        const val HUNDRED_THOUSAND = 100_000
        /** Membership rows per writer transaction: inside the 100–500 range. */
        const val BATCH = 250
        const val BATCHES = 8
        const val SAMPLES = 5
        const val FAVORITE = "System 2/Game 2-1.gbc"
        const val HIDDEN = "System 2/Game 2-0.gbc"
    }
}
