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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lifetime of the exact sampler the 200/201 measurement uses (baseline 202, B201-1), on a real owned DurableStore and
 * its store-owned navigation lane: the probe it found is restored exactly after success, failure and cancellation; a
 * failure keeps its own identity; an accepted final write stays owned by the queue and commits exactly once. Limits:
 * the LargeLibrary wrapper is constructed but not built (navigation needs no library), and the sampler's scan input is
 * a test-owned structured child Job used only for isActive; no real scan runs here (the measurement keeps its own).
 * Research: Kotlin NonCancellable documentation (launching under it severs ownership); generic, not this app's cause.
 */
@RunWith(AndroidJUnit4::class)
class SharedWriterSamplerLifetimeTest {
    private class Injected(message: String) : RuntimeException(message)

    private val sentinel: (TransactionStep, WriterPolicy?) -> Unit = { _, _ -> }

    /** A real owned store, its own navigation lane and one handle; the probe is the sentinel on entry, reset after. */
    private fun owned(test: suspend (SharedWriter, NavigationQueue, NavigationHandle) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-sampler-lifetime-${UUID.randomUUID()}.db"
        TransactionProbe.onStep = sentinel
        try {
            withOwnedResource({ DurableStore.open(context, name) }, { it.close() },
                { deleteTestDatabase(context, name) }) { store ->
                val writer = SharedWriter(LargeLibrary(LibraryScanFixture(store, name), LargeLibraryShape(SHAPE)))
                val queue = store.checkpoints()
                val handle = writer.open(queue, writer.slot())
                withTimeout(DEADLINE_MILLIS) { test(writer, queue, handle) }
            }
        } finally {
            TransactionProbe.onStep = { _, _ -> }
        }
    }

    /** [block] with a test-owned structured stand-in for the scan job, cancelled in finally. */
    private suspend fun <T> withScanStandIn(block: suspend (kotlinx.coroutines.Job) -> T): T = coroutineScope {
        val scan = launch { awaitCancellation() }
        try { block(scan) } finally { scan.cancel() }
    }

    /** L01: success restores the probe found on entry exactly, after installing its own; the window is strict. */
    @Test fun l01ASuccessfulRunRestoresThePreviousProbeExactly() = owned { w, queue, handle ->
        var installed: Any? = null
        val run = withScanStandIn { scan ->
            SharedWriterSampler(w, queue, handle) { installed = TransactionProbe.onStep; 0L }.run(COUNT, scan)
        }
        assertSame("the previous probe is restored exactly", sentinel, TransactionProbe.onStep)
        assertTrue("the sampler's own probe was installed during the run", installed != null && installed !== sentinel)
        assertTrue("the window's captures lie strictly inside the samples", run.window.bracketed)
        assertEquals("every sample is kept", COUNT, run.samples.size)
        assertEquals("the last sample reads back exactly", run.samples.last().query,
            w.query(w.store.navigation(handle.slot)))
    }

    /** L02: a failure after the final durable keeps its identity and restores the probe; the final write is kept. */
    @Test fun l02AFailureAfterTheFinalDurableKeepsItsIdentityAndThePriorProbe() = owned { w, queue, handle ->
        val failure = Injected("after-capture")
        var calls = 0
        val thrown = runCatching {
            withScanStandIn { scan ->
                SharedWriterSampler(w, queue, handle) { if (++calls == 2) throw failure else 0L }.run(COUNT, scan)
            }
        }.exceptionOrNull()
        assertSame("a failed run restores the previous probe", sentinel, TransactionProbe.onStep)
        assertSame("the counter's own failure is rethrown", failure, thrown)
        assertEquals("the final write is durable and reads back exactly", "sample-${COUNT - 1}",
            w.query(w.store.navigation(handle.slot)))
    }

    /** L03: a failure before any submit keeps its identity, restores the probe and accepts or writes nothing. */
    @Test fun l03AFailureBeforeAnySubmitAcceptsNothing() = owned { w, queue, handle ->
        val failure = Injected("before-capture")
        val revision = w.store.navigationStatus().revision
        val thrown = runCatching {
            withScanStandIn { scan -> SharedWriterSampler(w, queue, handle) { throw failure }.run(COUNT, scan) }
        }.exceptionOrNull()
        assertSame("the counter's own failure is rethrown", failure, thrown)
        assertSame("a failed run restores the previous probe", sentinel, TransactionProbe.onStep)
        assertEquals("nothing was accepted or written", revision, w.store.navigationStatus().revision)
        assertEquals("no pending checkpoint remains", 0, w.store.edits().scheduler.load().pendingCheckpoints)
    }

    /** L04: cancellation while the first ticket runs behind a held transaction restores the probe; it still commits. */
    @Test fun l04CancellationMidRunRestoresTheProbeAndKeepsTheAcceptedTicket() = owned { w, queue, handle ->
        val scheduler = w.store.edits().scheduler
        val sampler = SharedWriterSampler(w, queue, handle)
        val ticket = withScanStandIn { scan ->
            coroutineScope {
                w.holding {
                    val sampling = launch { sampler.run(COUNT, scan) }
                    while (!scheduler.load().runningCheckpoint) yield()
                    sampling.cancelAndJoin()
                    assertTrue("prerequisite: the sampler was cancelled", sampling.isCancelled)
                    assertSame("a cancelled run restores the previous probe", sentinel, TransactionProbe.onStep)
                    heldAcceptedTicket(sampler)
                }
            }
        }
        // 215: the store worker owns the accepted ticket; neither join finished it, so await its own outcome.
        assertDurableForItself(w, ticket)
        assertEquals("the accepted ticket is still durable after release", "sample-0",
            w.query(w.store.navigation(handle.slot)))
    }

    /** L05: a one-sample run cancelled while its final ticket is held: the queue commits that write exactly once. */
    @Test fun l05TheAcceptedFinalWriteCommitsExactlyOnceAfterCancellation() = owned { w, queue, handle ->
        val scheduler = w.store.edits().scheduler
        val revision = w.store.navigationStatus().revision
        var caught: CancellationException? = null
        val sampler = SharedWriterSampler(w, queue, handle)
        val ticket = withScanStandIn { scan ->
            coroutineScope {
                w.holding {
                    val sampling = launch {
                        try {
                            sampler.run(1, scan)
                        } catch (cancelled: CancellationException) {
                            caught = cancelled
                            throw cancelled
                        }
                    }
                    while (!scheduler.load().runningCheckpoint) yield()
                    sampling.cancelAndJoin()
                    heldAcceptedTicket(sampler)
                }
            }
        }
        // 215: the store worker owns the accepted ticket; neither join finished it, so await its own outcome.
        assertDurableForItself(w, ticket)
        assertNotNull("the cancellation stays the sampler's primary outcome", caught)
        assertEquals("the accepted final write commits exactly once", revision + 1,
            w.store.navigationStatus().revision)
        assertEquals("with its exact payload", "sample-0", w.query(w.store.navigation(handle.slot)))
        assertSame("the previous probe is restored", sentinel, TransactionProbe.onStep)
    }

    /**
     * Inside the hold, after the waiter was cancelled and joined (baseline 215): the one ticket [sampler] had accepted,
     * still pending, because only the store worker finishes it and the held transaction keeps the worker waiting.
     */
    private fun heldAcceptedTicket(sampler: SharedWriterSampler): NavigationTicket {
        val accepted = sampler.accepted
        assertEquals("the exact accepted ticket was captured before its durable wait", 1, accepted.size)
        assertNull("the cancelled waiter finished while its accepted ticket is still pending",
            accepted.single().outcome)
        return accepted.single()
    }

    /** [ticket]'s own outcome, awaited after the hold is released: Durable for its own operation, nothing else. */
    private suspend fun assertDurableForItself(w: SharedWriter, ticket: NavigationTicket) {
        val result = ticket.await().result
        assertTrue("the accepted ticket itself completes durable for its own operation ($result)",
            result is NavigationResult.Durable && result.operationId == ticket.operationId)
        assertEquals("the durable outcome carries the ticket's own payload", "sample-0",
            w.query(ticket.await().snapshot))
    }

    private companion object {
        /** The smallest qualified LargeLibrary shape; never built here. */
        const val SHAPE = 1_000
        const val COUNT = 3
        /** A finite bound so a mutated deadlock ends; it is never credited. */
        const val DEADLINE_MILLIS = 60_000L
    }
}
