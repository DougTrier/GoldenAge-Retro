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
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Resource refusals during a bulk run (IMP-07.06; IMPLEMENTATION-BASELINE-266's deferred "WAL/deadline/quota refusal"
 * and "admitted uncertain writes never claim rollback", written by baseline 512): a second SQLite writer holding the
 * write lock (SQLITE_BUSY), a WAL past the capture's 64 MiB limit that a long reader keeps from being checkpointed, and
 * the capture's 60 s deadline passing while the store's writer is held. Each refusal is reported as Unknown or recorded
 * as refused, never as done; nothing partial is recorded as complete; and the original command's receipt or record
 * answers an explicit retry without repeating or losing work. Real scanned library games and the store's own probes;
 * every other connection is a real SQLite connection on the same disposable file.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkRefusalTest {
    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    private fun counts(processed: Long, added: Long) = LibraryFavoriteCounts(processed, added, 0, 0, 0, 0, 0, 0, 0)

    /** An unsealed capture is never a usable target set: no live use, no Favorite job, no Favorite written. */
    private suspend fun assertUnusable(b: LibraryBulkFixture, left: LibraryCapturedSnapshot) {
        assertNull("an unsealed capture grants no live use", b.captures.use(left))
        assertEquals("nor a Favorite job", LibraryFavoriteResult.InvalidCommand,
            b.favorites.start(LibraryFavoriteStart(UUID.randomUUID(), left.generation, left.epoch, left)))
        assertEquals(0L, b.favoriteCount())
    }

    /**
     * INV-90, INV-91, INV-118: a second writer holding SQLite's write lock makes a Resume's admission, and later its
     * second batch, fail with SQLITE_BUSY. Each is reported Unknown, never done or failed; the refused admission recorded
     * nothing, and the refused batch recorded nothing beyond the batch before it; the command's receipt says which; an
     * exact retry repeats no batch, and only a new explicit Resume runs the remainder.
     */
    @Test fun aBusyWriterMakesAResumeUnknownAndItsReceiptSaysExactlyWhatWasRecorded() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val capture = b.sealed(b.allMatches())
            val order = b.targets(capture).map { it.gameId }
            val job = b.start(capture)
            val resume = LibraryFavoriteCommand(UUID.randomUUID(), job, LibraryFavoriteAction.Resume)
            Bulk512Writer(b.activePath).use { writer ->
                writer.hold()
                assertEquals("a refused admission is Unknown", LibraryFavoriteResult.Unknown(resume.operationId),
                    b.favorites.execute(resume))
                writer.release()
                assertEquals("and recorded nothing", LibraryFavoriteResult.NotRecorded, b.favorites.resolve(resume))
                assertEquals(job, b.inspect(job.jobId))
                assertEquals(0L, b.favoriteCount())

                // The exact retry is admitted; its first batch commits and its second meets the held writer.
                val armed = AtomicBoolean(false)
                val begins = AtomicInteger()
                TransactionProbe.onStep = { step, _ ->
                    if (step == TransactionStep.BeforeBegin && armed.get() && begins.incrementAndGet() == 2) writer.hold()
                }
                val busy = try { b.favorites.execute(resume) { armed.set(true) } }
                    finally { TransactionProbe.onStep = { _, _ -> } }
                assertTrue("the second batch met the held writer", writer.holding)
                writer.release()
                assertEquals("a batch refused by a busy writer is Unknown, never done",
                    LibraryFavoriteResult.Unknown(resume.operationId), busy)
            }

            val paused = b.inspect(job.jobId)
            val applied = paused.counts.processed
            assertTrue("one batch committed, not all: $paused", applied in 1 until total)
            assertEquals(LibraryFavoriteState.Paused, paused.state)
            assertEquals(counts(applied, applied), paused.counts)
            assertEquals("the cursor is the last committed target", order[(applied - 1).toInt()], paused.afterGameId)
            assertEquals(applied, b.rowsOf("library_favorite_outcome", "jobId", job.jobId))
            assertEquals("exactly the committed batch is Favorite", order.take(applied.toInt()).toSet(), b.favoriteIds())
            val answered = LibraryFavoriteResult.Recorded(paused, superseded = true)
            assertEquals("its receipt says it was admitted and has moved on", answered, b.favorites.resolve(resume))
            assertEquals("an exact retry answers from the receipt; no batch runs twice", answered,
                b.favorites.execute(resume))
            assertEquals(paused, b.inspect(job.jobId))

            val done = b.run(paused, LibraryFavoriteAction.Resume)
            assertEquals(LibraryFavoriteState.Complete, done.state)
            assertEquals("only the remainder ran; the counts add up to the sealed total", counts(total, total), done.counts)
            assertEquals(total, b.rowsOf("library_favorite_outcome", "jobId", job.jobId))
            assertEquals(order.toSet(), b.favoriteIds())
        }
    }

    /**
     * INV-90, INV-117, INV-118: a second writer refusing an Add all capture's second page leaves the capture Incomplete,
     * named Unavailable, holding exactly the page recorded before; it is never sealed, never usable and writes no
     * Favorite; its exact retry reports the same record and captures nothing again; a new operation seals every match.
     */
    @Test fun aBusyWriterBetweenCapturePagesLeavesItIncompleteAndItsRetryReportsTheRecord() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val command = b.allMatches()
            val begins = AtomicInteger()
            val result = Bulk512Writer(b.activePath).use { writer ->
                // Writes 1-2 resolve the operation, 3 admits it, 4 records the first 200-target page; the second page (5)
                // meets the held writer, and the Incomplete record (6) is let through.
                TransactionProbe.onStep = { step, _ ->
                    if (step == TransactionStep.BeforeBegin) when (begins.incrementAndGet()) {
                        5 -> writer.hold()
                        6 -> writer.release()
                        else -> Unit
                    }
                }
                try { b.captures.capture(command) } finally { TransactionProbe.onStep = { _, _ -> } }
            }
            assertEquals("prerequisite: the second page met the writer and the record was let through", 6, begins.get())
            assertTrue(bulk512Describe(result), result is LibraryCaptureResult.Recorded)
            val left = (result as LibraryCaptureResult.Recorded).snapshot
            assertEquals("refused, and recorded as refused", LibraryCaptureState.Incomplete, left.state)
            assertEquals(LibraryCaptureFailure.Unavailable, left.failure)
            assertEquals(total, left.expectedCount)
            assertEquals("exactly the page recorded before the refusal", 200L, left.capturedCount)
            assertEquals(200L, left.visitedCount)
            assertEquals(200L, b.rowsOf("library_capture_target", "operationId", command.operationId))
            assertEquals(result, b.captures.resolve(command))
            assertEquals("its exact retry reports the record and never captures again", result, b.captures.capture(command))
            assertEquals(200L, b.rowsOf("library_capture_target", "operationId", command.operationId))
            assertUnusable(b, left)
            assertEquals("a new operation seals every match", total, b.sealed(b.allMatches()).capturedCount)
        }
    }

    /**
     * INV-09, INV-90, INV-118: while a long reader keeps SQLite from checkpointing, a WAL grown past the capture's 64 MiB
     * limit refuses an Add all capture: it is recorded Incomplete for want of Capacity with no target, never sealed or
     * usable, and its exact retry reports that record; once the last connection closes and SQLite removes the WAL, a new
     * owner's new operation seals every match. After the asserted part, one diagnostic line reports how the WAL file
     * behaves after a full checkpoint (baseline 512, suspected defect D1); it is observed, not asserted.
     */
    @Test fun aCaptureUnderRealWalPressureIsRecordedAsCapacityAndNeverSealed() = runBlocking {
        withBulkLibrary(11) { b ->
            val limit = 64L * 1024 * 1024
            val (command, refused) = Bulk512Reader(b.activePath).use { reader ->
                // 72 MiB written in one transaction while the reader holds its snapshot: no checkpoint can copy it back
                // or restart the WAL. The fixture table exists only within this disposable database, and is dropped.
                b.store.assetTransaction {
                    execSQL("CREATE TABLE wal_fixture_512 (bytes BLOB NOT NULL)")
                    usePrepared("INSERT INTO wal_fixture_512 VALUES (zeroblob(1048576))") { insert ->
                        repeat(72) { insert.step(); insert.reset() }
                    }
                }
                b.store.assetTransaction { execSQL("DROP TABLE wal_fixture_512") }
                assertTrue("prerequisite: the WAL holds more than 64 MiB (${b.wal.length()})", b.wal.length() > limit)

                val all = b.allMatches()
                val answer = b.captures.capture(all)
                assertTrue(bulk512Describe(answer), answer is LibraryCaptureResult.Recorded)
                val left = (answer as LibraryCaptureResult.Recorded).snapshot
                assertEquals("refused, and recorded as refused", LibraryCaptureState.Incomplete, left.state)
                assertEquals("for want of WAL capacity", LibraryCaptureFailure.Capacity, left.failure)
                assertEquals(12L, left.expectedCount)
                assertEquals("nothing partial recorded as captured", 0L, left.capturedCount)
                assertEquals(0L, left.visitedCount)
                assertEquals(0L, b.rowsOf("library_capture_target", "operationId", all.operationId))
                assertEquals(answer, b.captures.resolve(all))
                assertEquals("its exact retry reports the record and never captures again", answer, b.captures.capture(all))
                assertUnusable(b, left)
                reader.release()
                all to answer
            }

            // Diagnostic, not asserted: the reader is gone; a full checkpoint, one ordinary write, then a new capture.
            val observed = runCatching {
                val journalLimit = b.store.assetTransaction {
                    usePrepared("PRAGMA journal_size_limit") { row -> check(row.step()); row.getLong(0) }
                }
                val checkpoint = bulk512Checkpoint(b.activePath)
                val afterCheckpoint = b.wal.length()
                b.select(listOf(b.games().first()))
                val afterWrite = b.wal.length()
                val again = b.captures.capture(b.allMatches())
                "journalSizeLimit=$journalLimit checkpoint=$checkpoint walBytesAfterCheckpoint=$afterCheckpoint " +
                    "walBytesAfterWrite=$afterWrite ${bulk512Describe(again)}"
            }
            bulk512Emit("diagnostic=wal_file_after_full_checkpoint " +
                observed.getOrElse { "observationFailed=${it.javaClass.simpleName}" })

            b.reopened { r ->
                assertTrue("prerequisite: the last close removed the WAL (${r.wal.length()})", r.wal.length() <= limit)
                assertEquals("the refused capture is still its own record", refused, r.captures.resolve(command))
                assertEquals("a new owner's new operation seals every match", 12L, r.sealed(r.allMatches()).capturedCount)
                assertEquals(0L, r.favoriteCount())
            }
        }
    }

    /**
     * INV-90, INV-118: an Add all capture whose second page waits on a held store writer past the capture's 60 s
     * deadline is reported Unknown, never done or failed; its record, resolved read-only by the identical command, is
     * Incomplete for its Deadline with exactly the page recorded before; it is never sealed or usable, and its exact
     * retry reports that record; a new operation seals every match. Takes about 70 s by design.
     */
    @Test fun aCaptureHeldPastItsDeadlineIsUnknownAndResolvesToIncompleteDeadline() = runBlocking {
        withBulkLibrary(260) { b ->
            val total = 261L
            val command = b.allMatches()
            val begins = AtomicInteger()
            val holding = AtomicBoolean(false)
            val held = CompletableDeferred<Unit>()
            val holder = AtomicReference<Job?>(null)
            val result = coroutineScope {
                val scope = this
                // Write 4 records the first 200-target page. A background writer queues behind it (the store's writer
                // lock is first come, first served) and takes the store next, so the second page waits.
                TransactionProbe.onStep = { step, _ ->
                    if (step == TransactionStep.BeforeBegin && begins.incrementAndGet() == 4) {
                        holder.set(scope.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                            b.store.holdWriterForTesting(); holding.set(true); held.complete(Unit)
                        })
                    }
                }
                val started = SystemClock.elapsedRealtime()
                val capture = async(Dispatchers.IO) { b.captures.capture(command) }
                try {
                    withTimeout(HELD_WITHIN_MILLIS) { held.await() }
                    // The capture's own deadline runs from just after `started`; the writer is given back well after it.
                    delay(started + RELEASE_AFTER_MILLIS - SystemClock.elapsedRealtime())
                } finally {
                    holder.get()?.cancelAndJoin()
                    if (holding.getAndSet(false)) b.store.releaseWriterForTesting()
                }
                capture.await()
            }
            assertEquals("past its deadline the capture is Unknown, never done or failed",
                LibraryCaptureResult.Unknown(command.operationId), result)

            val resolved = b.captures.resolve(command)
            assertTrue(bulk512Describe(resolved), resolved is LibraryCaptureResult.Recorded)
            val left = (resolved as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Incomplete, left.state)
            assertEquals("its record names the deadline", LibraryCaptureFailure.Deadline, left.failure)
            assertEquals(total, left.expectedCount)
            assertEquals("exactly the page recorded before the deadline", 200L, left.capturedCount)
            assertEquals(200L, left.visitedCount)
            assertEquals(200L, b.rowsOf("library_capture_target", "operationId", command.operationId))
            assertEquals("its exact retry reports the record and never captures again", resolved,
                b.captures.capture(command))
            assertEquals(200L, b.rowsOf("library_capture_target", "operationId", command.operationId))
            assertUnusable(b, left)
            assertEquals("a new operation seals every match", total, b.sealed(b.allMatches()).capturedCount)
        }
    }

    private companion object {
        /** The first page is written within seconds; this bounds only a broken prerequisite. */
        const val HELD_WITHIN_MILLIS = 30_000L
        /** Five seconds past LibraryBulkCapture's 60 s deadline, so its own timeout has certainly fired. */
        const val RELEASE_AFTER_MILLIS = 65_000L
    }
}
