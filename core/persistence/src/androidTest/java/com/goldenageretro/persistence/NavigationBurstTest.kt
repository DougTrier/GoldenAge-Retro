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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bursts on the actual store-owned NavigationQueue across slots and the store lifecycle (baseline 204). A real held
 * transaction blocks the worker in the first ticket it takes (the occupier), so every later submission is pending and
 * each expected outcome is planned from the scheduler and queue contract before it is observed: one pending request
 * per registration, explicit After(previous) supersession, refusals by name, predecessor failure, waiter cancellation,
 * close draining, release and reopen. Unlike the closed-loop measurement, nothing awaits a request before the next is
 * submitted. Research: HdrHistogram documentation (coordinated omission in closed-loop tests), Kotlin NonCancellable
 * and SQLite WAL documentation; generic, not this app's cause. No timing is measured or qualified here.
 */
@RunWith(AndroidJUnit4::class)
class NavigationBurstTest {
    /** B01: 8 chained requests on 2 handles: 3 coalesced and 1 pending per handle; the lasts commit exactly. */
    @Test fun b01AnEightRequestBurstOnTwoHandlesKeepsOnePendingPerHandle() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val scheduler = bs.scheduler()
        val (occupier, h1, h2) = bs.handles(queue, 3)
        val m = bs.store.navigationStatus().revision
        val (occ, chains) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occupier"))
            val a = bs.chain(queue, h1, 4, "a")
            val b = bs.chain(queue, h2, 4, "b")
            assertEquals("every planned burst request is submitted", 8, a.size + b.size)
            val tickets = listOf(acceptedBurst(a), acceptedBurst(b))
            tickets.forEach(::assertCoalescedChain)
            assertEquals("one pending request per handle", 2, scheduler.load().pendingCheckpoints)
            assertTrue("the occupier is the running request", scheduler.load().runningCheckpoint)
            o to tickets
        }
        assertEquals("the occupier commits first", NavigationResult.Durable(occ.operationId, m + 1), occ.await().result)
        val lasts = chains.map { w.durable(it.last()) }
        assertEquals("the two survivors commit next", setOf(m + 2, m + 3), lasts.map { it.revision }.toSet())
        chains.forEach { chain ->
            assertEquals("each survivor keeps its chain's first base", 0L,
                chain.last().outcome?.command?.expectedRevision)
        }
        assertEquals("a-3", w.query(bs.store.navigation(h1.slot)))
        assertEquals("b-3", w.query(bs.store.navigation(h2.slot)))
    }

    /** B02: 32 chained requests on 4 handles: 7 coalesced and 1 durable per handle at distinct revisions. */
    @Test fun b02AThirtyTwoRequestBurstOnFourHandlesLosesNoRequest() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val scheduler = bs.scheduler()
        val all = bs.handles(queue, 5)
        val occupier = all.first()
        val handles = all.drop(1)
        val m = bs.store.navigationStatus().revision
        val (occ, chains) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occupier"))
            val admissions = handles.mapIndexed { index, h -> bs.chain(queue, h, 8, "h$index") }
            assertEquals("every planned burst request is submitted", 32, admissions.sumOf { it.size })
            val tickets = admissions.map(::acceptedBurst)
            tickets.forEach(::assertCoalescedChain)
            assertEquals("one pending request per handle", 4, scheduler.load().pendingCheckpoints)
            o to tickets
        }
        w.durable(occ)
        val revisions = chains.map { w.durable(it.last()).revision }
        assertEquals("every survivor commits at its own revision", (m + 2..m + 5).toSet(), revisions.toSet())
        handles.forEachIndexed { index, h ->
            assertEquals("each slot reads back its own last request", "h$index-7", w.query(bs.store.navigation(h.slot)))
        }
    }

    /** B03: an unchained request cannot replace a pending one; a pending retry is never superseded. */
    @Test fun b03NonReplaceableAndRetryBoundariesHoldUnderABurst() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (occupier, h1) = bs.handles(queue, 2)
        val (occ1, p3) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occ1"))
            val p1 = w.accepted(queue.submit(h1, w.plan(h1, "p1")))
            assertEquals("an unchained request behind a pending one cannot replace it",
                NavigationAdmission.Rejected(NavigationResult.CannotReplace), queue.submit(h1, w.plan(h1, "p2")))
            val p3 = w.accepted(queue.submit(h1, w.plan(h1, "p3", p1)))
            assertEquals("an explicit successor coalesces its pending predecessor",
                NavigationResult.Coalesced(p3.operationId), p1.outcome?.result)
            o to p3
        }
        w.durable(occ1)
        val committed = w.durable(p3)
        val command = requireNotNull(p3.outcome?.command)
        val (occ2, retry) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occ2"))
            val r = w.accepted(queue.retry(h1, command))
            assertEquals("a successor cannot supersede a pending retry",
                NavigationAdmission.Rejected(NavigationResult.CannotReplace),
                queue.submit(h1, w.plan(h1, "after-retry", r)))
            assertEquals("nor can an unchained request", NavigationAdmission.Rejected(NavigationResult.CannotReplace),
                queue.submit(h1, w.plan(h1, "plain")))
            o to r
        }
        w.durable(occ2)
        assertEquals("the retry returns the same durable receipt", committed, w.durable(retry))
        assertEquals("p3", w.query(bs.store.navigation(h1.slot)))
    }

    /** B04: a foreign handle's ticket or a Forget ticket is never a predecessor; a same-handle one is. */
    @Test fun b04ForeignAndForgetPredecessorsAreRefusedByName() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (h1, h2) = bs.handles(queue, 2)
        val t1 = w.accepted(queue.submit(h1, w.plan(h1, "one")))
        assertEquals("a foreign handle's ticket is never a predecessor",
            NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(h2, w.plan(h2, "foreign", t1)))
        w.durable(t1)
        val same = queue.submit(h1, w.plan(h1, "same", t1))
        assertTrue("a same-handle predecessor is accepted ($same)", same is NavigationAdmission.Accepted)
        w.durable((same as NavigationAdmission.Accepted).ticket)
        w.durable(w.accepted(queue.submit(h2, w.plan(h2, "two"))))
        val forget = w.accepted(queue.submit(h2,
            w.plan(h2, "forget").copy(action = NavigationAction.Forget, payload = null)))
        assertEquals("a Forget ticket is never a predecessor", NavigationAdmission.Rejected(NavigationResult.Invalid),
            queue.submit(h2, w.plan(h2, "after-forget", forget)))
        w.durable(forget)
        assertEquals("same", w.query(bs.store.navigation(h1.slot)))
        assertNull("the forgotten slot is absent", bs.store.navigation(h2.slot).revision)
    }

    /** B05: waiters that entered await on pending tickets are cancelled; the tickets stay queue-owned and commit. */
    @Test fun b05CancelledEnteredWaitersLeaveTheirTicketsQueueOwned() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (occupier, h1, h2) = bs.handles(queue, 3)
        val (occ, lasts) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occupier"))
            val pending = listOf(acceptedBurst(bs.chain(queue, h1, 2, "a")).last(),
                acceptedBurst(bs.chain(queue, h2, 2, "b")).last())
            coroutineScope {
                val waiters = enteredWaiters(pending)
                assertTrue("every waiter on a pending ticket entered await",
                    waiters.all { (entered, job) -> entered.isCompleted && job.isActive })
                waiters.forEach { it.second.cancelAndJoin() }
            }
            assertTrue("cancelled waiters leave every ticket pending",
                pending.all { it.current.value == NavigationTicketState.Pending })
            o to pending
        }
        w.durable(occ)
        lasts.forEach { w.durable(it) }
        assertEquals("a-1", w.query(bs.store.navigation(h1.slot)))
        assertEquals("b-1", w.query(bs.store.navigation(h2.slot)))
    }

    /** B06: a stale running predecessor conflicts; its pending dependent fails by name; another slot commits. */
    @Test fun b06APredecessorFailureFailsItsDependentsOnly() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (h1, h2) = bs.handles(queue, 2)
        val kept = w.durable(w.accepted(queue.submit(h1, w.plan(h1, "kept"))))
        val (occ, d2, other) = w.holding {
            val o = bs.occupy(queue, h1, bs.stale(h1, "stale"))
            val d1 = w.accepted(queue.submit(h1, w.plan(h1, "d1", o)))
            val d2 = w.accepted(queue.submit(h1, w.plan(h1, "d2", d1)))
            assertEquals("a pending dependent is coalesced by its own successor",
                NavigationResult.Coalesced(d2.operationId), d1.outcome?.result)
            Triple(o, d2, w.accepted(queue.submit(h2, w.plan(h2, "independent"))))
        }
        assertEquals("the stale running predecessor conflicts", NavigationResult.Conflict(kept.revision),
            occ.await().result)
        val dependent = d2.await()
        assertEquals("its dependent fails by name", NavigationResult.PredecessorFailed(occ.operationId),
            dependent.result)
        assertNull("with no command", dependent.command)
        w.durable(other)
        assertEquals("nothing stale was published", "kept", w.query(bs.store.navigation(h1.slot)))
        assertEquals("independent", w.query(bs.store.navigation(h2.slot)))
    }

    /** B07: close drains accepted burst writes held behind a real transaction; reopen reads both exactly. */
    @Test fun b07CloseDrainsAcceptedBurstWrites() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (occupier, h1, h2) = bs.handles(queue, 3)
        coroutineScope {
            val (tickets, closer) = w.holding {
                val o = bs.occupy(queue, occupier, w.plan(occupier, "occupier"))
                val a = acceptedBurst(bs.chain(queue, h1, 3, "a"))
                val b = acceptedBurst(bs.chain(queue, h2, 3, "b"))
                val closer = launch { bs.close(bs.store) }
                bs.awaitClosing(queue)
                assertEquals("new work is refused while closing", NavigationAdmission.Rejected(NavigationResult.Closed),
                    queue.submit(h1, w.plan(h1, "late")))
                assertTrue("close waits for the accepted burst", closer.isActive)
                listOf(listOf(o), a, b) to closer
            }
            tickets.forEach { chain ->
                assertCoalescedChain(chain)
                w.durable(chain.last())
            }
            closer.join()
        }
        val reopened = bs.reopen()
        try {
            assertEquals("a-2", w.query(reopened.navigation(h1.slot)))
            assertEquals("b-2", w.query(reopened.navigation(h2.slot)))
        } finally { bs.close(reopened) }
    }

    /** B08: a handle with pending work cannot be released; a released handle is stale; the slot reopens durable. */
    @Test fun b08ReleaseAndStaleHandlesAreRefusedByName() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val (occupier, h1) = bs.handles(queue, 2)
        val (occ, pending) = w.holding {
            val o = bs.occupy(queue, occupier, w.plan(occupier, "occupier"))
            val t = w.accepted(queue.submit(h1, w.plan(h1, "pending")))
            assertEquals("a handle with pending work cannot be released", NavigationResult.Busy, queue.release(h1))
            o to t
        }
        w.durable(occ)
        w.durable(pending)
        assertNull("an idle handle releases", queue.release(h1))
        assertEquals("a released handle cannot submit", NavigationAdmission.Rejected(NavigationResult.Invalid),
            queue.submit(h1, w.plan(h1, "stale-handle")))
        assertEquals("nor be released twice", NavigationResult.Invalid, queue.release(h1))
        assertEquals("the reopened slot reads the durable payload", "pending",
            w.query(w.open(queue, h1.slot).current.value.snapshot))
    }

    /** B09: four chains commit; after close and reopen a fresh owner reads every slot's exact revision and payload. */
    @Test fun b09ExactDurableReadbackAcrossCloseAndReopen() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val all = bs.handles(queue, 5)
        val handles = all.drop(1)
        val (occ, chains) = w.holding {
            val o = bs.occupy(queue, all.first(), w.plan(all.first(), "occupier"))
            o to handles.mapIndexed { index, h -> acceptedBurst(bs.chain(queue, h, 3, "h$index")) }
        }
        w.durable(occ)
        val durable = chains.map { w.durable(it.last()) }
        val old = bs.store
        val reopened = bs.reopen()
        try {
            assertNotSame("reopen reads through a fresh owner after close", old, reopened)
            handles.forEachIndexed { index, h ->
                val read = reopened.navigation(h.slot)
                assertEquals("slot $index keeps its durable revision", durable[index].revision, read.revision)
                assertEquals("and its payload", "h$index-2", w.query(read))
                assertEquals("and is listed once at that revision", listOf(durable[index].revision),
                    reopened.navigationSlots(h.slot.workspaceId).map { it.revision })
            }
        } finally { bs.close(reopened) }
    }

    /** B10: sixteen registrations each hold one request; a seventeenth open is Busy; all sixteen then commit. */
    @Test fun b10RegistrationBackpressureRefusesTheSeventeenthSlot() = withBurstStore { bs ->
        val w = bs.writer
        val queue = bs.queue()
        val scheduler = bs.scheduler()
        val handles = bs.handles(queue, SLOT_LIMIT)
        val m = bs.store.navigationStatus().revision
        val (occ, tickets) = w.holding {
            val o = bs.occupy(queue, handles.first(), w.plan(handles.first(), "occupier"))
            val rest = handles.drop(1).map { w.accepted(queue.submit(it, w.plan(it, "slot"))) }
            assertEquals("one pending request per registered slot", SLOT_LIMIT - 1,
                scheduler.load().pendingCheckpoints)
            assertEquals("a seventeenth registration is refused", NavigationOpen.Rejected(NavigationResult.Busy),
                queue.open(w.slot(), UUID.randomUUID()))
            o to rest
        }
        val revisions = (listOf(occ) + tickets).map { w.durable(it).revision }
        assertEquals("all sixteen commit at distinct consecutive revisions", (m + 1..m + SLOT_LIMIT).toSet(),
            revisions.toSet())
    }

    private companion object {
        /** The scheduler's documented registration limit. */
        const val SLOT_LIMIT = 16
    }
}
