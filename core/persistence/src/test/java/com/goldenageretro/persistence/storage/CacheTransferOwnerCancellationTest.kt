/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.OwnerStreams.Companion.abc
import com.goldenageretro.persistence.storage.OwnerStreams.Companion.oneMember
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Genuine cross-thread cancellation with latches (baseline 235). Every await and join is bounded only as a failure
 * bound; nothing sleeps or assumes elapsed time; every gate is released and every owned thread joined in finally.
 * The close-releasable fake models an adapter whose close releases a blocked read; that is an adapter property, not a
 * guarantee this owner can make for real protocols.
 */
class CacheTransferOwnerCancellationTest {
    @Test fun cancelReleasesABlockedReadThroughACloseReleasableSource() {
        val owner = CacheTransferOwner()
        val streams = abc()
        streams.blockReadNumber = 1
        val worker = OwnerThread("blocked-read transfer") { owner.transfer(oneMember(), streams) }
        try {
            worker.start()
            assertTrue("prerequisite: the transfer is blocked in its first read", streams.readEntered.awaitBounded())
            owner.cancel()
            assertTrue("prerequisite: the cancelled transfer unwound", worker.join())
            assertSame("cancel releases the blocked read through the close-releasable source",
                streams.releasedReadFailure, worker.outcome)
            assertEquals("both streams close exactly once", listOf(1, 1), streams.closeCounts())
            assertNull("a released read retains nothing", owner.retained())
            assertNotNull("the owner is reusable after a released read",
                stagedOf(outcomeOf { owner.transfer(oneMember(), abc()) }))
        } finally {
            streams.releaseAll()
            worker.join()
        }
    }

    @Test fun aSourceReturnedAfterACancelFromAnotherThreadIsClosedOnceAndNeverCopied() {
        val owner = CacheTransferOwner()
        val streams = abc()
        val factory = OwnerGate()
        streams.beforeSourceReturn = { factory.pass() }
        val worker = OwnerThread("late-source transfer") { owner.transfer(oneMember(), streams) }
        try {
            worker.start()
            assertTrue("prerequisite: the factory is opening the source", factory.entered.awaitBounded())
            owner.cancel()
            factory.release.countDown()
            assertTrue("prerequisite: the transfer unwound", worker.join())
            assertTrue("a source returned after cancel cancels the transfer (${worker.outcome})",
                worker.outcome is CancellationException)
            assertEquals("the late source is closed exactly once", 1, streams.sources.single().closes.get())
            assertEquals("the late source is never read", 0, streams.sources.single().reads.get())
            assertEquals("no staging is opened after a late source", 0, streams.stagingOpens.get())
        } finally {
            factory.release.countDown()
            worker.join()
        }
    }

    @Test fun aStagingReturnedAfterACloseFromAnotherThreadIsClosedOnceAndNeverWritten() {
        val owner = CacheTransferOwner()
        val streams = abc()
        val factory = OwnerGate()
        streams.beforeStagingReturn = { factory.pass() }
        val worker = OwnerThread("late-staging transfer") { owner.transfer(oneMember(), streams) }
        try {
            worker.start()
            assertTrue("prerequisite: the factory is opening the staging", factory.entered.awaitBounded())
            owner.close()
            factory.release.countDown()
            assertTrue("prerequisite: the transfer unwound", worker.join())
            assertTrue("a staging returned after close cancels the transfer (${worker.outcome})",
                worker.outcome is CancellationException)
            assertEquals("the late staging is closed exactly once", 1, streams.outputs.single().closes.get())
            assertEquals("the late staging is never written", 0, streams.outputs.single().written.size())
            assertEquals("the source closes exactly once", 1, streams.sources.single().closes.get())
            assertSame(CacheTransferOwnerResult.Closed, outcomeOf { owner.transfer(oneMember(), abc()) })
        } finally {
            factory.release.countDown()
            worker.join()
        }
    }

    /** The engine waits in its final flush until the canceller is blocked inside the output's external close. */
    private class BlockedCancel(val owner: CacheTransferOwner, closeFailure: Throwable?) {
        val streams = abc()
        val gate = OwnerGate()
        private val flushEntered = CountDownLatch(1)
        private val cancelBlocked = CountDownLatch(1)
        val worker = OwnerThread("transfer") { owner.transfer(oneMember(), streams) }
        val canceller = OwnerThread("canceller") { owner.cancel() }

        init {
            streams.outputCloseGate = gate
            streams.outputCloseFailure = closeFailure
            streams.onFlush = {
                flushEntered.countDown()
                check(cancelBlocked.awaitBounded()) { "the cancel never blocked in its close" }
            }
        }

        /** Starts both threads; true once the canceller holds the output's close and the transfer has unwound. */
        fun reachBlockedClose(): Boolean {
            worker.start()
            if (!flushEntered.awaitBounded()) return false
            canceller.start()
            val blocked = gate.entered.awaitBounded()
            cancelBlocked.countDown()
            return blocked && worker.join()
        }

        fun finish() {
            cancelBlocked.countDown()
            streams.releaseAll()
            worker.join()
            canceller.join()
        }
    }

    @Test fun cancelBeforePublicationWinsDespiteABlockedExternalClose() {
        val run = BlockedCancel(CacheTransferOwner(), null)
        try {
            assertTrue("prerequisite: the canceller is blocked in the output close", run.reachBlockedClose())
            assertTrue("prerequisite: the cancel's close is still held", run.canceller.alive)
            assertTrue("cancel before publication wins despite a blocked external close (${run.worker.outcome})",
                run.worker.outcome is CancellationException)
            assertNull("nothing is retained while the cancel's close is blocked", run.owner.retained())
            val next = stagedOf(outcomeOf { run.owner.transfer(oneMember(), abc()) })
            assertNotNull("a new attempt is admitted once the cancelled one unwound", next)
            run.gate.release.countDown()
            assertTrue("prerequisite: the canceller finished", run.canceller.join())
            assertFalse("the cancel's own close completed cleanly (${run.canceller.outcome})",
                run.canceller.outcome is Throwable)
            assertSame("a late cancel completion leaves the new attempt's result", next, run.owner.retained())
            assertEquals("the blocked output closed exactly once", 1, run.streams.outputs.single().closes.get())
        } finally {
            run.finish()
        }
    }

    @Test fun aLateCloseFailureAfterUnwindIsReportedToTheCanceller() {
        val late = IOException("late output close")
        val run = BlockedCancel(CacheTransferOwner(), late)
        try {
            assertTrue("prerequisite: the canceller is blocked in the output close", run.reachBlockedClose())
            val unwound = run.worker.outcome
            assertTrue("prerequisite: the transfer unwound as cancelled ($unwound)", unwound is CancellationException)
            val next = stagedOf(outcomeOf { run.owner.transfer(oneMember(), abc()) })
            assertNotNull("prerequisite: a new attempt was admitted", next)
            run.gate.release.countDown()
            assertTrue("prerequisite: the canceller finished", run.canceller.join())
            assertSame("a late close failure is reported to the canceller", late, run.canceller.outcome)
            assertFalse("it is never added to the unwound transfer",
                (unwound as Throwable).suppressed.any { it === late })
            assertSame("it never reaches another attempt", next, run.owner.retained())
        } finally {
            run.finish()
        }
    }

    @Test fun theEngineAndACancelTogetherCloseEachStreamExactlyOnce() {
        val owner = CacheTransferOwner()
        val streams = abc()
        val gate = OwnerGate()
        streams.outputCloseGate = gate
        val worker = OwnerThread("closing transfer") { owner.transfer(oneMember(), streams) }
        try {
            worker.start()
            assertTrue("prerequisite: the engine is inside its own output close", gate.entered.awaitBounded())
            owner.cancel()
            gate.release.countDown()
            assertTrue("prerequisite: the transfer unwound", worker.join())
            assertTrue("prerequisite: the transfer was cancelled (${worker.outcome})",
                worker.outcome is CancellationException)
            assertEquals("the engine and a cancel together close each stream exactly once", listOf(1, 1),
                streams.closeCounts())
        } finally {
            streams.releaseAll()
            worker.join()
        }
    }
}
