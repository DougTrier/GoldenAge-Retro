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
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The sampler's accepted tickets after its waiter ends (baseline 215; INV-90/91/96/129/131), on a real owned
 * DurableStore and its store-owned navigation lane, with a real held transaction keeping the worker waiting. The store
 * worker owns every accepted ticket: cancelling or failing the sampler's wait never finishes or abandons one, and a
 * caller observes the write through that ticket's own outcome, which completes once and stays the same. No payload is
 * polled; every wait is bounded by the case deadline, which is never credited.
 */
@RunWith(AndroidJUnit4::class)
class SharedWriterSamplerTicketTest {
    private class Injected(message: String) : RuntimeException(message)

    /** A real owned store, its own navigation lane and one handle; the probe is reset after the case. */
    private fun owned(test: suspend (SharedWriter, NavigationQueue, NavigationHandle) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-sampler-ticket-${UUID.randomUUID()}.db"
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
    private suspend fun <T> withScanStandIn(block: suspend (Job) -> T): T = coroutineScope {
        val scan = launch { awaitCancellation() }
        try { block(scan) } finally { scan.cancel() }
    }

    /** [ticket]'s own durable outcome for its own operation, with [query] as its payload. */
    private suspend fun assertOwnDurable(w: SharedWriter, ticket: NavigationTicket, query: String): NavigationOutcome {
        val outcome = ticket.await()
        val result = outcome.result
        assertTrue("the accepted ticket completes durable for its own operation ($result)",
            result is NavigationResult.Durable && result.operationId == ticket.operationId)
        assertEquals("with its own payload", query, w.query(outcome.snapshot))
        return outcome
    }

    /** T01: a cancelled waiter leaves its accepted ticket pending; after release it completes, exactly once. */
    @Test fun t01ACancelledWaiterLeavesItsAcceptedTicketToCompleteExactlyOnce() = owned { w, queue, handle ->
        val scheduler = w.store.edits().scheduler
        val revision = w.store.navigationStatus().revision
        val sampler = SharedWriterSampler(w, queue, handle)
        val ticket = withScanStandIn { scan ->
            coroutineScope {
                w.holding {
                    val sampling = launch { sampler.run(1, scan) }
                    while (!scheduler.load().runningCheckpoint) yield()
                    sampling.cancelAndJoin()
                    val accepted = sampler.accepted
                    assertEquals("the exact accepted ticket was captured before its durable wait", 1, accepted.size)
                    assertTrue("prerequisite: the waiter was cancelled", sampling.isCancelled)
                    assertEquals("the accepted ticket is still pending under the hold", NavigationTicketState.Pending,
                        accepted.single().current.value)
                    accepted.single()
                }
            }
        }
        val outcome = assertOwnDurable(w, ticket, "sample-0")
        assertEquals("the revision advanced exactly once", revision + 1, w.store.navigationStatus().revision)
        assertSame("a second await answers the identical outcome", outcome, ticket.await())
        assertSame("and the ticket's finished state holds that same outcome", outcome, ticket.outcome)
    }

    /** T02: the sampler's owner fails after admission: its failure keeps its identity; the ticket still completes. */
    @Test fun t02AnOwnerFailureAfterAdmissionKeepsItsIdentityAndTheTicketStillCompletes() = owned { w, queue, handle ->
        val scheduler = w.store.edits().scheduler
        val revision = w.store.navigationStatus().revision
        val sampler = SharedWriterSampler(w, queue, handle)
        val failure = Injected("owner-failed-after-admission")
        var sampling: Job? = null
        var cancelledWhileHeld = false
        var stateWhileHeld: NavigationTicketState? = null
        // 215C1: the sampling owner is an inner scope inside the hold, so its failure cancels and joins the sampler
        // while the transaction is still held; what it left is observed there, before the hold is released.
        val thrown = withScanStandIn { scan ->
            w.holding {
                val ownerFailure = runCatching {
                    coroutineScope {
                        sampling = launch { sampler.run(1, scan) }
                        while (!scheduler.load().runningCheckpoint) yield()
                        throw failure
                    }
                }.exceptionOrNull()
                cancelledWhileHeld = sampling?.isCancelled == true
                stateWhileHeld = sampler.accepted.singleOrNull()?.current?.value
                ownerFailure
            }
        }
        assertSame("the owner's failure keeps its identity", failure, thrown)
        assertTrue("the sampler's waiter ended cancelled with its owner", cancelledWhileHeld)
        val ticket = sampler.accepted.singleOrNull()
        assertNotNull("the one accepted ticket was captured before the failure", ticket)
        assertEquals("the captured ticket was still pending while the hold remained", NavigationTicketState.Pending,
            stateWhileHeld)
        assertOwnDurable(w, checkNotNull(ticket), "sample-0")
        assertEquals("the accepted write commits exactly once", revision + 1, w.store.navigationStatus().revision)
        assertEquals("and reads back exactly", "sample-0", w.query(w.store.navigation(handle.slot)))
    }

    /** T03: an ordinary run records each accepted ticket once, and each matches its own sample in order. */
    @Test fun t03EachAcceptedTicketIsRecordedOnceAndMatchesItsSample() = owned { w, queue, handle ->
        val sampler = SharedWriterSampler(w, queue, handle)
        val run = withScanStandIn { scan -> sampler.run(COUNT, scan) }
        val tickets = sampler.accepted
        assertEquals("each accepted ticket is recorded exactly once", COUNT, tickets.size)
        assertEquals("each ticket is its own operation", COUNT, tickets.map { it.operationId }.toSet().size)
        assertEquals("each ticket's durable revision is its own sample's, in order", run.samples.map { it.revision },
            tickets.map { it.durableRevision() })
        assertEquals("each ticket's payload is its own sample's, in order", run.samples.map { it.query },
            tickets.map { w.query(it.outcome?.snapshot) })
    }

    private companion object {
        /** The smallest qualified LargeLibrary shape; never built here. */
        const val SHAPE = 1_000
        const val COUNT = 3
        /** A finite bound so a mutated deadlock ends; it is never credited. */
        const val DEADLINE_MILLIS = 60_000L
    }
}
