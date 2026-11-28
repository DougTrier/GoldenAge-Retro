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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bounds on bulk Favorite jobs at their documented limits (IMP-07.06; IMPLEMENTATION-BASELINE-266's "Reserve
 * 256 KiB bounded metadata allowance ... plus the complete target allowance", "A job cap of 50", "Retained job/capture
 * limits refuse further work rather than silently prune it"; written by baseline 512). The 16 MiB ordinary Undo pool is
 * reached exactly, to the byte, with the smallest real library that can reach it at fewer than fifty jobs (640 scanned
 * games), and the fifty-job count with three. A refused Start records nothing and prunes nothing; Cancel alone frees
 * nothing; only an explicit Retire makes room. A 640-target run and its Undo then process every target once. The
 * 100,000-game scale is a planned device measurement (LibraryBulkScaleMeasurementTest), not run here.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkCapacityTest {
    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    private fun counts(processed: Long, added: Long, undoProcessed: Long = 0, undone: Long = 0) =
        LibraryFavoriteCounts(processed, added, 0, 0, 0, undoProcessed, undone, 0, 0)

    /** Every retained job, both inventory pages, in the store's UUID order. */
    private suspend fun allJobs(b: LibraryBulkFixture): List<LibraryFavoriteSnapshot> {
        val first = b.favorites.jobs() as LibraryFavoriteJobsRead.Ready
        val rest = first.next?.let { (b.favorites.jobs(it) as LibraryFavoriteJobsRead.Ready).jobs }.orEmpty()
        return first.jobs + rest
    }

    /** The bytes every retained job reserves, and the bytes the ordinary Undo pool holds, as SQL stores them. */
    private suspend fun reserved(b: LibraryBulkFixture): Pair<Long, Long> = b.store.assetTransaction {
        val jobs = usePrepared("SELECT COALESCE(SUM(reservedBytes),0) FROM library_favorite_job") { check(it.step()); it.getLong(0) }
        val pool = usePrepared("SELECT COALESCE(SUM(encodedBytes),0) FROM undo_operation") { check(it.step()); it.getLong(0) }
        jobs to pool
    }

    /** One explicit control through a fresh command, counting the store writes it begins; returns the result and the count. */
    private suspend fun timed(b: LibraryBulkFixture, expected: LibraryFavoriteSnapshot,
        action: LibraryFavoriteAction): Pair<LibraryFavoriteSnapshot, String> {
        val writes = AtomicInteger()
        TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.BeforeBegin) writes.incrementAndGet() }
        val runtime = Runtime.getRuntime()
        val started = SystemClock.elapsedRealtimeNanos()
        val snapshot = try { b.run(expected, action) } finally { TransactionProbe.onStep = { _, _ -> } }
        val elapsed = SystemClock.elapsedRealtimeNanos() - started
        return snapshot to "action=$action targets=${expected.expectedCount} elapsedNanos=$elapsed " +
            "storeWrites=${writes.get()} javaHeapUsedBytes=${runtime.totalMemory() - runtime.freeMemory()}"
    }

    /**
     * INV-09, INV-90, INV-118: forty-eight jobs over a 640-target capture and one over an empty capture reserve the 16 MiB
     * ordinary Undo pool exactly (256 KiB per job plus 128 bytes per target) and are all admitted, the last to the byte;
     * the next Start is refused Capacity and records nothing; no job or reservation is pruned and Cancel alone frees
     * nothing; after an explicit Retire the same Start is admitted. A 640-target run then adds every target once and its
     * Undo takes every one back, the counts adding up to the sealed total, while every other job stays as it was.
     */
    @Test fun theUndoPoolBoundsFavoriteJobsToTheByteAndRefusesWithoutPruning() = runBlocking {
        withBulkLibrary(639) { b ->
            val targets = 640L
            val job = HEADER_BYTES + TARGET_BYTES * targets
            // INV-431: the jobs' share is the pool less one header's headroom for ordinary Undo.
            assertEquals("prerequisite: the plan fills the jobs' share exactly", POOL_BYTES - HEADROOM, 48 * job)
            val full = b.sealed(b.allMatches())
            assertEquals(targets, full.capturedCount)
            val empty = b.sealed(LibraryCaptureCommand(UUID.randomUUID(), b.selections.read(b.context), b.query,
                LibraryCaptureMode.Selected, b.displayed(), 0))
            val jobs = (1..48).map { b.start(full) }
            assertTrue("every job holds its Undo reservation", jobs.all { it.undoAvailable && it.state == LibraryFavoriteState.Paused })
            assertEquals("the jobs' share is reserved to the byte, by the jobs and in the journal",
                (POOL_BYTES - HEADROOM) to (POOL_BYTES - HEADROOM), reserved(b))

            val next = LibraryFavoriteStart(UUID.randomUUID(), empty.generation, empty.epoch, empty)
            assertEquals("the next Start is refused", LibraryFavoriteResult.Capacity, b.favorites.start(next))
            assertEquals("and recorded nothing", LibraryFavoriteResult.NotRecorded, b.favorites.resolve(next))
            assertEquals("nothing was pruned to make room", jobs.sortedBy { it.jobId.toString() }, allJobs(b))
            assertEquals((POOL_BYTES - HEADROOM) to (POOL_BYTES - HEADROOM), reserved(b))
            assertEquals(0L, b.favoriteCount())

            val cancelled = b.run(jobs[0], LibraryFavoriteAction.Cancel)
            assertEquals(LibraryFavoriteState.Cancelled, cancelled.state)
            assertEquals("Cancel alone frees nothing", LibraryFavoriteResult.Capacity, b.favorites.start(next))
            assertEquals(LibraryFavoriteResult.Retired(cancelled.jobId),
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), cancelled, LibraryFavoriteAction.Retire)))
            val admitted = b.favorites.start(next)
            assertTrue("after an explicit Retire the same Start is admitted: $admitted",
                admitted is LibraryFavoriteResult.Recorded &&
                    admitted.snapshot.state == LibraryFavoriteState.Paused && admitted.snapshot.undoAvailable)
            val after = POOL_BYTES - HEADROOM - job + HEADER_BYTES
            assertEquals(after to after, reserved(b))

            val (done, runLine) = timed(b, jobs[1], LibraryFavoriteAction.Resume)
            assertEquals(LibraryFavoriteState.Complete, done.state)
            assertEquals("every target added once; the counts add up to the sealed total", counts(targets, targets), done.counts)
            assertEquals(targets, b.rowsOf("library_favorite_outcome", "jobId", done.jobId))
            assertEquals(targets, b.favoriteCount())
            val (undone, undoLine) = timed(b, done, LibraryFavoriteAction.Undo)
            assertEquals(LibraryFavoriteState.Undone, undone.state)
            assertEquals("every addition taken back once", counts(targets, targets, targets, targets), undone.counts)
            assertEquals(0L, b.favoriteCount())
            assertEquals("every other job is as it was", jobs.drop(2).sortedBy { it.jobId.toString() },
                allJobs(b).filter { it.jobId in jobs.drop(2).map { other -> other.jobId } })
            bulk512Emit("stage=pool_run $runLine")
            bulk512Emit("stage=pool_undo $undoLine")
        }
    }

    /**
     * INV-09, INV-90, INV-118: fifty jobs are the bound even when their bytes fit: the fifty-first Start is refused
     * Capacity and records nothing, no job or reservation is pruned, Cancel alone frees nothing, and after an explicit
     * Retire the same Start is admitted. Afterwards one diagnostic line reports what an ordinary user Favorite does
     * beside fifty reserved jobs (baseline 512, suspected defect D2); it is observed, not asserted.
     */
    @Test fun fiftyFavoriteJobsAreTheBoundAndTheNextIsRefusedWithoutPruning() = runBlocking {
        withBulkLibrary(2) { b ->
            val capture = b.sealed(b.allMatches())
            assertEquals(3L, capture.capturedCount)
            // INV-431: forty-nine bulk jobs, one Undo slot left for ordinary edits.
            val jobs = (1..49).map { b.start(capture) }
            val bytes = 49 * (HEADER_BYTES + TARGET_BYTES * 3)
            assertTrue("prerequisite: the bytes fit, so the count is the bound", bytes < POOL_BYTES)
            assertEquals(bytes to bytes, reserved(b))

            val next = LibraryFavoriteStart(UUID.randomUUID(), capture.generation, capture.epoch, capture)
            assertEquals("the fiftieth Start is refused", LibraryFavoriteResult.Capacity, b.favorites.start(next))
            assertEquals("and recorded nothing", LibraryFavoriteResult.NotRecorded, b.favorites.resolve(next))
            assertEquals("nothing was pruned to make room", jobs.sortedBy { it.jobId.toString() }, allJobs(b))
            assertEquals(bytes to bytes, reserved(b))

            val cancelled = b.run(jobs[0], LibraryFavoriteAction.Cancel)
            assertEquals("Cancel alone frees nothing", LibraryFavoriteResult.Capacity, b.favorites.start(next))
            assertEquals(LibraryFavoriteResult.Retired(cancelled.jobId),
                b.favorites.execute(LibraryFavoriteCommand(UUID.randomUUID(), cancelled, LibraryFavoriteAction.Retire)))
            val admitted = b.favorites.start(next)
            assertTrue("after an explicit Retire the same Start is admitted: $admitted",
                admitted is LibraryFavoriteResult.Recorded && admitted.snapshot.state == LibraryFavoriteState.Paused)
            assertEquals(49, allJobs(b).size)
            assertEquals(0L, b.favoriteCount())

            // Diagnostic, not asserted: an ordinary Favorite through the user's own shelf write, beside fifty reservations.
            val game = b.games().first()
            val now = b.state(game.gameId)
            val write = runCatching {
                b.shelf.favorite(game.copy(favorite = now.favorite, favoriteRevision = now.favoriteRevision), true)
            }
            bulk512Emit("diagnostic=ordinary_favorite_beside_full_bulk_jobs shelfWrite=" +
                write.getOrElse { "threw=${it.javaClass.simpleName}" } + " favoriteAfter=${b.state(game.gameId).favorite}")
            // INV-431: the ordinary Favorite beside a full set of bulk jobs is saved.
            assertEquals(ShelfWrite.Saved, write.getOrNull())
            assertEquals(true, b.state(game.gameId).favorite)
        }
    }

    private companion object {
        /** LibraryFavoriteRows' per-job metadata allowance (baseline 266: 256 KiB). */
        const val HEADER_BYTES = 256L * 1024
        /** LibraryFavoriteOutcome.ENCODED_ROW_BYTES as baseline 266 states it: 128 encoded bytes per target. */
        const val TARGET_BYTES = 128L
        /** UndoJournal's ordinary pool (baseline 266: 16 MiB). */
        const val POOL_BYTES = 16L * 1024 * 1024
        /** INV-431: the pool share bulk jobs leave for ordinary Undo, one job header. */
        const val HEADROOM = HEADER_BYTES
    }
}
