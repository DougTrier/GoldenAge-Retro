/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.SelectionSnapshots.direct
import com.goldenageretro.persistence.storage.SelectionSnapshots.full
import com.goldenageretro.persistence.storage.SelectionSnapshots.preferred
import com.goldenageretro.persistence.storage.SelectionSnapshots.set
import com.goldenageretro.persistence.storage.SelectionSnapshots.unknown
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Genuine cross-thread cancellation, close and admission races (baseline 239). The checkpoint gate holds an attempt
 * precisely after its actual selection and before its publication decision. Every await and join is bounded only as a
 * failure bound; nothing sleeps or assumes elapsed time; every gate is released and every owned thread joined in
 * finally. Cancellation is intent only: no test claims the computation stopped.
 */
class StorageCopySelectionOwnerRaceTest {
    private class Gated {
        val gate = SelectionGate()
        val checkpoint = SelectionCheckpoint().also { it.gate = gate }
        val owner = StorageCopySelectionOwner(checkpoint)
        val worker = SelectionThread("gated selection") { owner.select(full(), set, preferred) }

        /** Starts the worker; the prerequisite is that it computed and now waits before publication. */
        fun held(): Boolean {
            worker.start()
            return gate.entered.awaitSelection()
        }

        fun release(): Boolean {
            gate.release.countDown()
            return worker.join()
        }
    }

    private fun gated(block: (Gated) -> Unit) {
        val gated = Gated()
        try {
            block(gated)
        } finally {
            gated.release()
        }
    }

    /** Runs [count] threads that start together on one latch, then joins them all; returns their outcomes. */
    private fun together(count: Int, block: (Int) -> Any?): List<Any?> {
        val start = CountDownLatch(1)
        val threads = List(count) { index ->
            SelectionThread("concurrent caller $index") {
                check(start.awaitSelection()) { "start was never released" }
                block(index)
            }
        }
        try {
            threads.forEach { it.start() }
            start.countDown()
            assertTrue("prerequisite: every concurrent caller finished", threads.all { it.join() })
            return threads.map { it.outcome }
        } finally {
            start.countDown()
            threads.forEach { it.join() }
        }
    }

    @Test fun cancelAfterComputationBeforePublicationIsCancelledAndRetainsNothing() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        g.owner.cancel()
        assertTrue("prerequisite: the cancelled attempt unwound", g.release())
        assertEquals("a cancel during the attempt is Cancelled", StorageCopySelectionOwnerResult.Cancelled,
            g.worker.outcome)
        assertEquals("the withheld result was the actual selection", listOf(direct(full())), g.checkpoint.seen)
        assertNull("a cancelled attempt retains nothing", g.owner.retained())
        assertEquals("the owner is reusable after a cancelled attempt",
            StorageCopySelectionOwnerResult.Observed(direct(full())), g.owner.select(full(), set, preferred))
    }

    @Test fun closeAfterComputationBeforePublicationIsClosedAndPermanent() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        g.owner.close()
        assertTrue("prerequisite: the closed attempt unwound", g.release())
        assertEquals("a close during the attempt is reported Closed", StorageCopySelectionOwnerResult.Closed,
            g.worker.outcome)
        assertNull("a closed attempt retains nothing", g.owner.retained())
        assertEquals("a later attempt is refused Closed", StorageCopySelectionOwnerResult.Closed,
            g.owner.select(full(), set, preferred))
        assertEquals("a closed owner computes nothing more", 1, g.checkpoint.calls.get())
    }

    @Test fun aConcurrentBusyCallDoesNotDisturbTheAdmittedAttempt() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        assertEquals("a concurrent call is Busy", StorageCopySelectionOwnerResult.Busy,
            g.owner.select(unknown(), set, preferred))
        assertEquals("Busy computes nothing", 1, g.checkpoint.calls.get())
        assertTrue("prerequisite: the admitted attempt unwound", g.release())
        assertEquals("the admitted attempt still publishes", StorageCopySelectionOwnerResult.Observed(direct(full())),
            g.worker.outcome)
        assertEquals("its observation is retained", direct(full()), g.owner.retained())
    }

    @Test fun aCallBeforeTheCancelledAttemptUnwindsIsBusy() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        g.owner.cancel()
        assertEquals("a call before the cancelled attempt unwinds is Busy", StorageCopySelectionOwnerResult.Busy,
            g.owner.select(full(), set, preferred))
        assertTrue("prerequisite: the cancelled attempt unwound", g.release())
        assertEquals("the cancelled attempt still reports Cancelled", StorageCopySelectionOwnerResult.Cancelled,
            g.worker.outcome)
    }

    @Test fun aFreshAttemptAfterTheOldUnwindIsUnaffectedByItsCancellation() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        g.owner.cancel()
        assertTrue("prerequisite: the cancelled attempt unwound", g.release())
        assertEquals("prerequisite: the old attempt was Cancelled", StorageCopySelectionOwnerResult.Cancelled,
            g.worker.outcome)
        val fresh = g.owner.select(unknown(), set, preferred)
        assertEquals("a fresh attempt does not inherit the old cancellation",
            StorageCopySelectionOwnerResult.Observed(StorageCopySelection.NoMatchingCopy(preferred)), fresh)
        assertEquals("the fresh observation is retained", StorageCopySelection.NoMatchingCopy(preferred),
            g.owner.retained())
    }

    @Test fun repeatedConcurrentCancelAndCloseSettleClosedAndPermanent() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        val outcomes = together(STOPPERS) { index ->
            repeat(REPEATS) { if (index % 2 == 0) g.owner.cancel() else g.owner.close() }
        }
        assertEquals("every concurrent cancel and close returned normally", List(STOPPERS) { Unit }, outcomes)
        assertTrue("prerequisite: the attempt unwound", g.release())
        assertEquals("the attempt reports Closed", StorageCopySelectionOwnerResult.Closed, g.worker.outcome)
        assertEquals("the owner stays closed", StorageCopySelectionOwnerResult.Closed,
            g.owner.select(full(), set, preferred))
        assertEquals("only the admitted attempt computed", 1, g.checkpoint.calls.get())
        assertNull("nothing is retained", g.owner.retained())
    }

    @Test fun severalConcurrentCallersAreAllBusyWhileOneAttemptIsAdmitted() = gated { g ->
        assertTrue("prerequisite: the selection was computed and waits before publication", g.held())
        val outcomes = together(STOPPERS) { g.owner.select(unknown(), set, preferred) }
        assertEquals("every concurrent caller is Busy", List(STOPPERS) { StorageCopySelectionOwnerResult.Busy },
            outcomes)
        assertEquals("no Busy caller computed", 1, g.checkpoint.calls.get())
        assertTrue("prerequisite: the admitted attempt unwound", g.release())
        assertEquals("the admitted attempt still publishes", StorageCopySelectionOwnerResult.Observed(direct(full())),
            g.worker.outcome)
    }

    private companion object {
        const val STOPPERS = 4
        const val REPEATS = 25
    }
}
