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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Process death between batches (IMP-07.06; IMPLEMENTATION-BASELINE-266's deferred "crash/batch recovery", "restart
 * without a permit" and "process loss before sealing", written by baseline 512): a bulk Favorite run, an Undo and an Add
 * all capture each lose their process between two bounded writes. The store's TransactionProbe takes the caller away at
 * the next write's final pre-BEGIN check, exactly where a dead process stops, and the owner is then closed and a fresh
 * one opens the same disposable database ([reopened]). The fresh owner must find exactly what committed, recorded as
 * paused or incomplete, apply nothing by itself, answer the dead run's own command from its receipt, and run only what an
 * explicit new command asks. Real scanned library games; no sleep decides an order.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkRecoveryTest {
    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    private fun counts(processed: Long, added: Long, already: Long = 0, missing: Long = 0, conflict: Long = 0,
        undoProcessed: Long = 0, undone: Long = 0, undoMissing: Long = 0, undoConflict: Long = 0) =
        LibraryFavoriteCounts(processed, added, already, missing, conflict, undoProcessed, undone, undoMissing, undoConflict)

    /**
     * Executes [command] and takes its caller away at the [nth] write the store begins after admitting it: the moment a
     * process dies after its earlier batches committed and before the next one begins.
     */
    private suspend fun dieAt(b: LibraryBulkFixture, command: LibraryFavoriteCommand, nth: Int) {
        val armed = AtomicBoolean(false)
        val begins = AtomicInteger()
        val stopped = AtomicBoolean(false)
        coroutineScope {
            val run = launch(Dispatchers.IO, CoroutineStart.LAZY) { b.favorites.execute(command) { armed.set(true) } }
            TransactionProbe.onStep = { step, _ ->
                if (step == TransactionStep.BeforeBegin && armed.get() && begins.incrementAndGet() == nth) {
                    stopped.set(true); run.cancel()
                }
            }
            try { run.start(); run.join() } finally { TransactionProbe.onStep = { _, _ -> } }
        }
        assertTrue("the run reached the write it dies before", stopped.get())
    }

    /**
     * INV-89, INV-90, INV-91, INV-118: a Favorite run whose process dies between its first and second batch is found by
     * a fresh owner Paused, with exactly the committed batch recorded (outcome rows, counts, cursor and Favorites) and
     * nothing written by reopening; the dead run's own Resume, resolved or sent again, answers from its receipt and runs
     * nothing; only a new explicit Resume runs, and only the remainder, so the counts add up to the sealed total.
     */
    @Test fun aRunThatDiesBetweenBatchesIsPausedAfterReopenAndOnlyANewResumeRunsTheRest() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val capture = b.sealed(b.allMatches())
            // Batches take the sealed targets in this order, at most 200 at a time, so 261 need at least two.
            val order = b.targets(capture).map { it.gameId }
            assertEquals(total, order.size.toLong())
            val job = b.start(capture)
            val resume = LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume)
            // After admission the first write is the first batch; the process dies before the second.
            dieAt(b, resume, 2)
            val left = b.inspect(job.jobId)
            val revision = b.store.snapshot().revision

            b.reopened { r ->
                val paused = r.inspect(job.jobId)
                assertEquals("reopening writes nothing to the job", left, paused)
                assertEquals("reopening writes nothing at all", revision, r.store.snapshot().revision)
                val applied = paused.counts.processed
                assertTrue("one batch applied, not all: $paused", applied in 1 until total)
                assertEquals(LibraryFavoriteState.Paused, paused.state)
                assertTrue(paused.inspectionOnly)
                assertEquals("the dead run is named as a record, never as a live grant", resume.operationId,
                    paused.executionId)
                assertEquals(counts(applied, applied), paused.counts)
                assertEquals("the cursor is the last committed target", order[(applied - 1).toInt()], paused.afterGameId)
                assertEquals("one outcome per committed target", applied,
                    r.rowsOf("library_favorite_outcome", "jobId", job.jobId))
                assertEquals("exactly the committed batch is Favorite", order.take(applied.toInt()).toSet(),
                    r.favoriteIds())
                assertEquals(LibraryFavoriteJobsRead.Ready(listOf(paused), null), r.favorites.jobs())

                val answered = LibraryFavoriteResult.Recorded(paused, superseded = true)
                assertEquals("the dead run's Resume resolves from its receipt", answered, r.favorites.resolve(resume))
                assertEquals("sent again, it answers from its receipt and runs nothing", answered,
                    r.favorites.execute(resume))
                assertEquals(paused, r.inspect(job.jobId))
                assertEquals(applied, r.favoriteCount())

                val done = r.run(paused, LibraryFavoriteAction.Resume)
                assertEquals(LibraryFavoriteState.Complete, done.state)
                assertNull(done.executionId)
                assertEquals("only the remainder ran; nothing applied twice", counts(total, total), done.counts)
                assertEquals("the counts add up to the sealed total", capture.capturedCount, done.counts.processed)
                assertEquals(total, r.rowsOf("library_favorite_outcome", "jobId", job.jobId))
                assertEquals(order.toSet(), r.favoriteIds())
            }
        }
    }

    /**
     * INV-89, INV-90, INV-91, INV-95, INV-118: an Undo whose process dies between its first and second batch is found by
     * a fresh owner UndoPaused, its protected recovery still available, with exactly the first batch taken back and the
     * rest still Favorite; the dead Undo's own command answers from its receipt and takes nothing more back; only an
     * explicit Resume Undo removes the rest, once each, and consumes the reservation.
     */
    @Test fun anUndoThatDiesBetweenBatchesIsUndoPausedAfterReopenAndOnlyResumeUndoTakesBackTheRest() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val capture = b.sealed(b.allMatches())
            val order = b.targets(capture).map { it.gameId }
            val added = b.run(b.start(capture), LibraryFavoriteAction.Resume)
            assertEquals(counts(total, total), added.counts)
            val undo = LibraryFavoriteCommand(UUID.randomUUID(), added, LibraryFavoriteAction.Undo)
            // After admission: the re-inspection once the add gate is free, then the first Undo batch; it dies before the second.
            dieAt(b, undo, 3)
            val left = b.inspect(added.jobId)
            val revision = b.store.snapshot().revision

            b.reopened { r ->
                val paused = r.inspect(added.jobId)
                assertEquals("reopening writes nothing to the job", left, paused)
                assertEquals("reopening writes nothing at all", revision, r.store.snapshot().revision)
                val undone = paused.counts.undone
                assertTrue("one Undo batch applied, not all: $paused", undone in 1 until total)
                assertEquals(LibraryFavoriteState.UndoPaused, paused.state)
                assertEquals(counts(total, total, undoProcessed = undone, undone = undone), paused.counts)
                assertEquals(undo.operationId, paused.executionId)
                assertEquals(undo.operationId, paused.undoOperationId)
                assertTrue("its protected recovery survives the restart", paused.undoAvailable)
                assertEquals("the Undo cursor is the last target taken back", order[(undone - 1).toInt()],
                    paused.undoAfterGameId)
                assertEquals("exactly the first batch was taken back", order.drop(undone.toInt()).toSet(), r.favoriteIds())
                assertEquals(total, r.rowsOf("library_favorite_outcome", "jobId", added.jobId))

                val answered = LibraryFavoriteResult.Recorded(paused, superseded = true)
                assertEquals("the dead Undo resolves from its receipt", answered, r.favorites.resolve(undo))
                assertEquals("sent again, it answers from its receipt and takes nothing back", answered,
                    r.favorites.execute(undo))
                assertEquals(paused, r.inspect(added.jobId))
                assertEquals(total - undone, r.favoriteCount())

                val finished = r.run(paused, LibraryFavoriteAction.ResumeUndo)
                assertEquals(LibraryFavoriteState.Undone, finished.state)
                assertNull(finished.executionId)
                assertEquals("every addition taken back once", counts(total, total, undoProcessed = total, undone = total),
                    finished.counts)
                assertFalse("a finished Undo consumes its reservation", finished.undoAvailable)
                assertEquals(emptySet<UUID>(), r.favoriteIds())
            }
        }
    }

    /**
     * INV-90, INV-117, INV-118: an Add all capture whose process dies between its first and second page, before it could
     * record itself Incomplete, is found by a fresh owner still Capturing with exactly its first page: never sealed,
     * never usable, never a Favorite job; its exact retry reports that record and captures nothing again; after the
     * restart an explicit Forget removes it and its targets, the original never returns, and a new operation seals every
     * match.
     */
    @Test fun aCaptureThatDiesBetweenPagesStaysCapturingAndOnlyAnExplicitForgetRemovesIt() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val command = b.allMatches()
            val begins = AtomicInteger()
            val stopped = AtomicBoolean(false)
            Bulk512Writer(b.activePath).use { writer ->
                coroutineScope {
                    val capture = launch(Dispatchers.IO, CoroutineStart.LAZY) { b.captures.capture(command) }
                    // Writes 1-2 resolve the operation, 3 admits it, 4 records the first 200-target page. The process dies
                    // before the second page (5), and the Incomplete record it would have written (6) meets a held
                    // writer, so it is never written, as a dead process never writes it.
                    TransactionProbe.onStep = { step, _ ->
                        if (step == TransactionStep.BeforeBegin) when (begins.incrementAndGet()) {
                            5 -> { stopped.set(true); capture.cancel() }
                            6 -> writer.hold()
                            else -> Unit
                        }
                    }
                    try { capture.start(); capture.join() } finally { TransactionProbe.onStep = { _, _ -> } }
                }
                assertTrue("the capture died before its second page", stopped.get())
                assertTrue("its Incomplete record met the held writer", writer.holding)
            }

            b.reopened { r ->
                val found = r.captures.resolve(command)
                assertTrue("$found", found is LibraryCaptureResult.Recorded)
                val left = (found as LibraryCaptureResult.Recorded).snapshot
                assertEquals("never sealed, and never called Ready", LibraryCaptureState.Capturing, left.state)
                assertNull(left.failure)
                assertEquals(total, left.expectedCount)
                assertEquals("exactly its first page was recorded", 200L, left.capturedCount)
                assertEquals(200L, left.visitedCount)
                assertTrue(left.inspectionOnly)
                assertEquals(200L, r.rowsOf("library_capture_target", "operationId", command.operationId))
                assertEquals("its exact retry reports the record and never captures again", found,
                    r.captures.capture(command))
                assertEquals(200L, r.rowsOf("library_capture_target", "operationId", command.operationId))
                assertNull("an unsealed capture grants no live use", r.captures.use(left))
                assertEquals("nor a Favorite job", LibraryFavoriteResult.InvalidCommand,
                    r.favorites.start(LibraryFavoriteStart(UUID.randomUUID(), left.generation, left.epoch, left)))
                assertEquals(0L, r.favoriteCount())

                val history = r.captures.history(r.context) as LibraryCaptureHistoryRead.Ready
                assertEquals("history shows it as it is", listOf(left), history.captures)
                val forget = LibraryCaptureRetireCommand(UUID.randomUUID(), left, history.authority)
                assertEquals("after the restart it can be forgotten explicitly",
                    LibraryCaptureRetireResult.Retired(left.operationId), r.captures.retire(forget))
                assertEquals(0L, r.rowsOf("library_capture_target", "operationId", command.operationId))
                assertEquals("and is never made again", LibraryCaptureResult.Retired(command.operationId),
                    r.captures.capture(command))
                assertEquals("a new operation seals every match", total, r.sealed(r.allMatches()).capturedCount)
                assertEquals(0L, r.favoriteCount())
            }
        }
    }
}
