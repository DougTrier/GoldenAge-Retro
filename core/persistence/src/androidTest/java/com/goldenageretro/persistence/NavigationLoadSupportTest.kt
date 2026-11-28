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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The navigation load measurement's own accounting and ownership, decided without timing (baseline 145;
 * INV-09/90/91): warm-up batches never count as measured progress; the writer's failure is raised as the same
 * Throwable and never masks a measured failure; a writer that does not end keeps its fixture; an idle writer is woken
 * and ends before deletion without importing for its wake-up; an interrupted cleanup keeps the measured failure, the
 * interrupt status and the fixture; a failed ROLLBACK or close never replaces the original failure; and every
 * measured sample's phases are accounted. The writer here is the real PacedWriter thread with owned in-memory
 * sessions, and the cleanup cases use the shared keepingFailure the measurement uses, once with a real in-memory
 * bundled SQLite connection; no SQLite result is simulated.
 */
@RunWith(AndroidJUnit4::class)
class NavigationLoadSupportTest {
    private val failure = IllegalStateException("fixture writer failure")
    private val deletions = AtomicInteger()
    private val delete: () -> Unit = { deletions.incrementAndGet() }

    /** An in-memory writer session: records each batch's first row; fails at batch [failAt]; waits on [hold]. */
    private inner class OwnedSession(private val failAt: Int? = null, private val hold: CountDownLatch? = null) :
        WriterSession {
        val starts = CopyOnWriteArrayList<Int>()
        val closes = AtomicInteger()
        val entered = CountDownLatch(1)

        override fun importBatch(from: Int) {
            entered.countDown()
            hold?.await()
            if (starts.size == failAt) throw failure
            starts += from
        }

        override fun close() { closes.incrementAndGet() }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val started = SystemClock.elapsedRealtime()
        while (!condition()) {
            if (SystemClock.elapsedRealtime() - started > WAIT_MILLIS) fail("timed out waiting for $what")
            Thread.sleep(STEP_MILLIS)
        }
    }

    @Test fun warmUpBatchesAloneNeverProveMeasuredProgress() {
        // Five warm-up permits: batches completed before or inside the window up to the fifth spend those permits.
        assertEquals(0L, ImportWindow(startBatches = 0, endBatches = 5, warmUps = 5, rowsPerBatch = 250)
            .measuredBatches)
        assertEquals(0L, ImportWindow(startBatches = 1, endBatches = 5, warmUps = 5, rowsPerBatch = 250).measuredRows)
        assertEquals(0L, ImportWindow(startBatches = 2, endBatches = 2, warmUps = 5, rowsPerBatch = 250).measuredRows)
        assertEquals("three warm-up batches did complete inside the window", 3L,
            ImportWindow(startBatches = 2, endBatches = 5, warmUps = 5, rowsPerBatch = 250).windowBatches)
    }

    @Test fun onlyBatchesBeyondTheWarmUpPermitsCountAsMeasured() {
        val early = ImportWindow(startBatches = 1, endBatches = 8, warmUps = 5, rowsPerBatch = 250)
        assertEquals(3L, early.measuredBatches)
        assertEquals(750L, early.measuredRows)
        assertEquals(7L, early.windowBatches)
        val settled = ImportWindow(startBatches = 5, endBatches = 6, warmUps = 5, rowsPerBatch = 250)
        assertEquals(1L, settled.measuredBatches)
        assertEquals(250L, settled.measuredRows)
    }

    @Test fun aPacedWriterImportsOneBatchPerPermitAndNoneForItsWakeUp() {
        val session = OwnedSession()
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        withOwnedWriter(writer, JOIN_MILLIS, "owned-session", delete) {
            writer.start()
            repeat(5) { writer.release() }
            assertTrue(writer.awaitBatches(5L, WAIT_MILLIS))
            val start = writer.completedBatches
            repeat(3) { writer.release() }
            assertTrue(writer.awaitBatches(8L, WAIT_MILLIS))
            assertEquals(3L, ImportWindow(start, writer.completedBatches, 5, 250).measuredBatches)
            waitFor("the writer to wait for its next permit") { writer.parked }
        }
        assertEquals("one batch per permit, none for the stop's wake-up", (0 until 8).map { it * 250 }, session.starts)
        assertEquals(8L, writer.completedBatches)
        assertEquals(1, session.closes.get())
        assertEquals(1, deletions.get())
    }

    @Test fun anIdleWriterIsWokenAndEndsBeforeItsDatabaseIsDeleted() {
        val session = OwnedSession()
        // Its permit wait outlasts the join: only the stop's wake-up lets it end in time.
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        withOwnedWriter(writer, JOIN_MILLIS, "owned-session", delete) {
            writer.start()
            waitFor("the writer to wait for its first permit") { writer.parked }
        }
        assertEquals(0L, writer.completedBatches)
        assertTrue(session.starts.isEmpty())
        assertEquals(1, session.closes.get())
        assertEquals(1, deletions.get())
    }

    @Test fun aWriterFailureIsRaisedAsTheSameThrowableAfterCleanup() {
        val session = OwnedSession(failAt = 1)
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        val raised = runCatching {
            withOwnedWriter(writer, JOIN_MILLIS, "owned-session", delete) {
                writer.start()
                repeat(2) { writer.release() }
                waitFor("the writer to fail") { writer.failed != null }
            }
        }.exceptionOrNull()
        assertSame("the writer's own failure, not a later symptom", failure, raised)
        assertEquals(0, failure.suppressed.size)
        assertEquals(listOf(0), session.starts)
        assertEquals("closed after its failure", 1, session.closes.get())
        assertEquals("deleted only after the failed writer ended", 1, deletions.get())
    }

    @Test fun aWriterFailureSeenDuringMeasurementIsRaisedOnce() {
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { OwnedSession(failAt = 0) }
        val raised = runCatching {
            withOwnedWriter(writer, JOIN_MILLIS, "owned-session", delete) {
                writer.start()
                writer.release()
                assertFalse(writer.awaitBatches(1L, WAIT_MILLIS))
                writer.rethrowFailure()
            }
        }.exceptionOrNull()
        assertSame(failure, raised)
        assertEquals("never suppressed onto itself", 0, failure.suppressed.size)
        assertEquals(1, deletions.get())
    }

    @Test fun aMeasuredFailureIsNeverMaskedByTheWritersFailure() {
        val measured = AssertionError("measured bound exceeded")
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { OwnedSession(failAt = 0) }
        val raised = runCatching {
            withOwnedWriter(writer, JOIN_MILLIS, "owned-session", delete) {
                writer.start()
                writer.release()
                waitFor("the writer to fail") { writer.failed != null }
                throw measured
            }
        }.exceptionOrNull()
        assertSame("the measured failure stays the failure", measured, raised)
        assertEquals(1, measured.suppressed.size)
        assertSame("the writer's failure travels with it", failure, measured.suppressed[0])
        assertEquals(1, deletions.get())
    }

    @Test fun aWriterThatDoesNotEndFailsAndKeepsItsFixture() {
        val hold = CountDownLatch(1)
        val session = OwnedSession(hold = hold)
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        try {
            val raised = runCatching {
                withOwnedWriter(writer, STUCK_JOIN_MILLIS, "owned-session-fixture", delete) {
                    writer.start()
                    writer.release()
                    assertTrue(session.entered.await(WAIT_MILLIS, TimeUnit.MILLISECONDS))
                }
            }.exceptionOrNull()
            assertTrue("a stuck writer is a failure: $raised", raised is AssertionError)
            assertTrue("it names the kept fixture: ${raised?.message}",
                raised?.message.orEmpty().contains("owned-session-fixture"))
            assertEquals("never deleted under a live writer", 0, deletions.get())
        } finally {
            hold.countDown()
            assertTrue("the held writer ends once released", writer.stop(JOIN_MILLIS))
        }
        assertEquals(0, deletions.get())
        assertEquals(1, session.closes.get())
    }

    @Test fun anInterruptedCleanupKeepsTheMeasuredFailureAndItsFixture() {
        val hold = CountDownLatch(1)
        val session = OwnedSession(hold = hold)
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        val measured = AssertionError("measured bound exceeded")
        try {
            val raised = runCatching {
                withOwnedWriter(writer, JOIN_MILLIS, "interrupted-fixture", delete) {
                    writer.start()
                    writer.release()
                    assertTrue(session.entered.await(WAIT_MILLIS, TimeUnit.MILLISECONDS))
                    // Interrupted before the cleanup joins: its join throws InterruptedException at once.
                    Thread.currentThread().interrupt()
                    throw measured
                }
            }.exceptionOrNull()
            val interrupted = Thread.interrupted()
            assertSame("the measured failure stays the failure", measured, raised)
            assertTrue("the interrupt status is kept", interrupted)
            assertEquals(2, measured.suppressed.size)
            assertTrue("the unconfirmed end names the kept fixture", measured.suppressed.any {
                it is AssertionError && it.message.orEmpty().contains("interrupted-fixture") })
            assertTrue("the join failure travels with it", measured.suppressed.any { it is InterruptedException })
            assertEquals("never deleted without a confirmed end", 0, deletions.get())
        } finally {
            Thread.interrupted()
            hold.countDown()
            assertTrue("the held writer ends once released", writer.stop(JOIN_MILLIS))
        }
        assertEquals(0, deletions.get())
    }

    @Test fun anInterruptedCleanupAfterAPassingBodyFailsAndKeepsItsFixture() {
        val hold = CountDownLatch(1)
        val session = OwnedSession(hold = hold)
        val writer = PacedWriter(250, pollMillis = LONG_POLL_MILLIS) { session }
        try {
            val raised = runCatching {
                withOwnedWriter(writer, JOIN_MILLIS, "interrupted-fixture", delete) {
                    writer.start()
                    writer.release()
                    assertTrue(session.entered.await(WAIT_MILLIS, TimeUnit.MILLISECONDS))
                    Thread.currentThread().interrupt()
                }
            }.exceptionOrNull()
            val interrupted = Thread.interrupted()
            assertTrue("an unconfirmed end is a failure: $raised", raised is AssertionError)
            assertTrue(raised?.message.orEmpty().contains("interrupted-fixture"))
            assertTrue("the interrupt status is kept", interrupted)
            val suppressed = raised?.suppressed.orEmpty()
            assertEquals(1, suppressed.size)
            assertTrue("the join failure travels with it", suppressed[0] is InterruptedException)
            assertEquals("never deleted without a confirmed end", 0, deletions.get())
        } finally {
            Thread.interrupted()
            hold.countDown()
            assertTrue("the held writer ends once released", writer.stop(JOIN_MILLIS))
        }
    }

    @Test fun aFailedRollbackNeverReplacesTheStatementFailure() {
        BundledSQLiteDriver().open(":memory:").use { db ->
            fun step(sql: String) = db.prepare(sql).use { it.step() }
            val raised = runCatching {
                keepingFailure(cleanup = { step("ROLLBACK") }) {
                    step("BEGIN IMMEDIATE")
                    step("COMMIT")
                    // The statement's own failure; the ROLLBACK then fails too, with no transaction open.
                    step("INSERT INTO navigation_missing VALUES (1)")
                }
            }.exceptionOrNull()
            assertTrue("the statement's failure is raised: $raised",
                raised?.message.orEmpty().contains("navigation_missing"))
            val suppressed = raised?.suppressed.orEmpty()
            assertEquals("the failed ROLLBACK travels with it", 1, suppressed.size)
            assertTrue("${suppressed[0]}", suppressed[0].message.orEmpty().contains("no transaction"))
        }
    }

    @Test fun aCleanupFailureIsSuppressedOntoTheOriginalFailure() {
        val original = IllegalStateException("statement failed")
        val rollback = IllegalStateException("rollback failed")
        val raised = runCatching { keepingFailure(cleanup = { throw rollback }) { throw original } }.exceptionOrNull()
        assertSame(original, raised)
        assertEquals(1, original.suppressed.size)
        assertSame(rollback, original.suppressed[0])
        assertEquals("no cycle back to the original", 0, rollback.suppressed.size)
    }

    @Test fun aCleanupThatRethrowsTheSameFailureIsNeverSuppressedOntoItself() {
        val original = IllegalStateException("close failed with the same instance")
        val raised = runCatching { keepingFailure(cleanup = { throw original }) { throw original } }.exceptionOrNull()
        assertSame(original, raised)
        assertEquals(0, original.suppressed.size)
    }

    @Test fun cleanupRunsOnlyOnFailure() {
        val cleanups = AtomicInteger()
        assertEquals(7, keepingFailure(cleanup = { cleanups.incrementAndGet() }) { 7 })
        assertEquals("nothing is cleaned up after success", 0, cleanups.get())
        val original = IllegalStateException("statement failed")
        val raised = runCatching {
            keepingFailure(cleanup = { cleanups.incrementAndGet() }) { throw original }
        }.exceptionOrNull()
        assertSame(original, raised)
        assertEquals("one cleanup per failure", 1, cleanups.get())
        assertEquals(0, original.suppressed.size)
    }

    @Test fun everyMeasuredSampleAccountsForItsThreePhases() {
        val phases = PhaseTimes(3)
        phases.record(0, 10, 20, 30)
        phases.record(1, 0, 5, 0)
        phases.record(2, 100, 1, 1)
        phases.assertAccounted(longArrayOf(60, 5, 400))
        val summary = phases.summary(longArrayOf(60, 5, 400))
        assertTrue(summary, summary.contains("slowestSample=2 slowestBeginNanos=100 slowestWorkNanos=1"))
        assertTrue(summary, summary.contains("slowestCommitNanos=1 slowestOutsidePhasesNanos=298"))
        assertTrue(summary, summary.contains("commitMaxNanos=30"))
    }

    @Test fun aSampleMissingAPhaseFailsAccounting() {
        val phases = PhaseTimes(3)
        phases.record(0, 1, 1, 1)
        phases.record(2, 1, 1, 1)
        val raised = runCatching { phases.assertAccounted(longArrayOf(10, 10, 10)) }.exceptionOrNull()
        assertTrue("$raised", raised is AssertionError && raised.message.orEmpty().contains("sample 1 lacks a phase"))
    }

    @Test fun phasesLongerThanTheirWholeTimeFailAccounting() {
        val phases = PhaseTimes(1)
        phases.record(0, 10, 10, 10)
        val raised = runCatching { phases.assertAccounted(longArrayOf(29)) }.exceptionOrNull()
        assertTrue("$raised", raised is AssertionError && raised.message.orEmpty().contains("exceed its whole time"))
        val unequal = runCatching { phases.assertAccounted(longArrayOf(30, 30)) }.exceptionOrNull()
        assertTrue("one phase record per measured sample: $unequal", unequal is AssertionError)
    }

    @Test fun phaseRecordsStayWithinTheirSamples() {
        val phases = PhaseTimes(3)
        val raised = runCatching { phases.record(3, 1, 1, 1) }.exceptionOrNull()
        assertTrue("$raised", raised is IllegalArgumentException)
        assertTrue(runCatching { phases.record(-1, 1, 1, 1) }.exceptionOrNull() is IllegalArgumentException)
    }

    private companion object {
        /** Longer than any join below, so an unwoken permit wait cannot end in time. */
        const val LONG_POLL_MILLIS = 60_000L
        const val JOIN_MILLIS = 5_000L
        const val STUCK_JOIN_MILLIS = 300L
        const val WAIT_MILLIS = 10_000L
        const val STEP_MILLIS = 5L
    }
}
