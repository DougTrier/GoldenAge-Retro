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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real store-owned navigation lane and foreground queue on one shared writer, over a qualified real
 * large-library head, beside real held transactions and real background scans (baseline 200). Unlike
 * NavigationQueueTest's small store and fake callbacks, every ticket here commits through DurableStore.checkpoint on
 * the store's own admission and writer while real library state, scans or foreground edits share it. Research:
 * sqlite.org WAL and checkpoint documentation (one writer; a configured timeout is not a progress guarantee); generic,
 * not this app's cause.
 */
@RunWith(AndroidJUnit4::class)
class SharedWriterIntegrationTest {
    private fun shared(test: suspend (SharedWriter) -> Unit) = owned { w, _ -> test(w) }

    /** [shared] with the namespace's owner set, for the close/reopen routes (baseline 206, D202-reopened-owner). */
    private fun owned(test: suspend (SharedWriter, OwnerSet<DurableStore>) -> Unit) = runBlocking {
        withLargeLibraryOwners(SCALE) { library, owners ->
            withTimeout(DEADLINE_MILLIS) { test(SharedWriter(library), owners) }
        }
    }

    /** I01: a held real transaction keeps the ticket pending; after release it is durable at exactly meta+1. */
    @Test fun i01AHeldRealTransactionKeepsTheTicketPendingThenExactlyDurable() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val settings = w.store.snapshot()
        val before = w.store.navigationStatus().revision
        val plan = w.plan(handle, "held")
        val ticket = w.holding {
            assertTrue("the real transaction holds the shared writer", w.store.writerHeldForTesting)
            val t = w.accepted(queue.submit(handle, plan))
            assertEquals("the ticket stays pending while the real transaction is held", NavigationTicketState.Pending,
                t.current.value)
            assertNull("the observation is unchanged while held", handle.current.value.snapshot.revision)
            t
        }
        val durable = w.durable(ticket)
        assertEquals("durable at exactly the next meta revision",
            NavigationResult.Durable(plan.operationId, before + 1), durable)
        val read = w.store.navigation(slot)
        assertEquals(before + 1, read.revision)
        assertEquals("held", w.query(read))
        assertEquals("no setting changed", settings, w.store.snapshot())
    }

    /** I02: two slots are owned independently; a second open is Busy; release and reopen sees the durable state. */
    @Test fun i02SlotsAreOwnedIndependentlyAndReadBackExactly() = shared { w ->
        val queue = w.store.checkpoints()
        val workspace = UUID.randomUUID()
        val primary = w.slot(NavigationSurface.Primary, workspace)
        val secondary = w.slot(NavigationSurface.Secondary, workspace)
        val one = w.open(queue, primary)
        val two = w.open(queue, secondary)
        w.durable(w.accepted(queue.submit(one, w.plan(one, "one"))))
        w.durable(w.accepted(queue.submit(two, w.plan(two, "two"))))
        val next = w.store.navigationStatus().revision + 1
        val plan = w.plan(one, "one-again")
        assertEquals("the second checkpoint on a slot is durable at the next revision",
            NavigationResult.Durable(plan.operationId, next), w.accepted(queue.submit(one, plan)).await().result)
        assertEquals("each slot reads back its own exact payload", listOf("one-again", "two"),
            listOf(w.query(w.store.navigation(primary)), w.query(w.store.navigation(secondary))))
        assertEquals("a second owner of a slot is refused", NavigationOpen.Rejected(NavigationResult.Busy),
            queue.open(primary, UUID.randomUUID()))
        assertNull("an idle slot releases", queue.release(one))
        assertEquals("the reopened slot sees the durable state", "one-again",
            w.query(w.open(queue, primary).current.value.snapshot))
    }

    /** I03: a foreground edit and a checkpoint wait behind one held transaction and both become durable exactly. */
    @Test fun i03AForegroundEditCoexistsWithNavigationOnTheSharedWriter() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val edits = w.store.edits()
        val start = w.store.snapshot()
        val sound = start.fields.getValue(SettingKey.UiSound).revision
        val edit = EditPlan(start.generation, start.epoch, UUID.randomUUID(), UUID.randomUUID(),
            SettingKey.UiSound.owner, listOf(PlannedField(SettingKey.UiSound, RevisionCondition.At(sound), false)))
        val (navigation, foreground) = w.holding {
            val t = w.accepted(queue.submit(handle, w.plan(handle, "beside-edit")))
            val admitted = edits.submit(edit)
            assertTrue("prerequisite: the edit is accepted ($admitted)", admitted is EditAdmission.Accepted)
            val e = (admitted as EditAdmission.Accepted).ticket
            assertEquals("the checkpoint is pending while held", NavigationTicketState.Pending, t.current.value)
            assertNull("the edit is pending while held", e.outcome)
            t to e
        }
        w.durable(navigation)
        val edited = foreground.await().result
        assertTrue("the edit is durable on the same writer ($edited)", edited is EditResult.Durable)
        assertEquals("the setting reads back exactly", FieldValue.BooleanValue(false),
            w.store.snapshot().fields.getValue(SettingKey.UiSound).value)
        assertEquals("the navigation reads back exactly", "beside-edit", w.query(w.store.navigation(slot)))
    }

    /** I04: only an explicit pending predecessor coalesces; a dependent on a running ticket is never coalesced. */
    @Test fun i04OnlyAnExplicitPendingPredecessorCoalesces() = shared { w ->
        val queue = w.store.checkpoints()
        val first = w.open(queue, w.slot())
        val second = w.open(queue, w.slot())
        val tickets = w.holding {
            val running = w.accepted(queue.submit(second, w.plan(second, "running")))
            val a = w.accepted(queue.submit(first, w.plan(first, "a", cadence = CheckpointCadence.Continuous)))
            val b = w.accepted(queue.submit(first, w.plan(first, "b", a, CheckpointCadence.Continuous)))
            val c = w.accepted(queue.submit(second, w.plan(second, "c", running)))
            assertEquals("the explicit pending predecessor is coalesced", NavigationResult.Coalesced(b.operationId),
                a.await().result)
            listOf(running, b, c)
        }
        val (running, b, c) = tickets
        w.durable(running)
        w.durable(b)
        assertEquals("the successor commits from the predecessor's own base", 0L,
            requireNotNull(b.await().command).expectedRevision)
        assertTrue("a dependent of a running ticket is never coalesced", c.await().result is NavigationResult.Durable)
        assertEquals("b", w.query(w.store.navigation(first.slot)))
        assertEquals("c", w.query(w.store.navigation(second.slot)))
    }

    /** I05: a failed predecessor publishes no stale dependent: no command, unchanged readback and observation. */
    @Test fun i05AFailedPredecessorPublishesNoStaleDependent() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        w.durable(w.accepted(queue.submit(handle, w.plan(handle, "kept"))))
        val stale = w.accepted(queue.submit(handle, w.plan(handle, "stale").copy(expected = NavigationRevision.At(0))))
        assertTrue("prerequisite: the stale predecessor conflicts", stale.await().result is NavigationResult.Conflict)
        val dependent = w.accepted(queue.submit(handle, w.plan(handle, "dependent", stale)))
        val outcome = dependent.await()
        assertEquals("its dependent fails by name", NavigationResult.PredecessorFailed(stale.operationId),
            outcome.result)
        assertNull("with no command", outcome.command)
        assertEquals("nothing stale was published", "kept", w.query(w.store.navigation(slot)))
        assertEquals("the observation keeps the prior payload", "kept", w.query(handle.current.value.snapshot))
    }

    /** I06: a cancelled requester admits nothing; a cancelled waiter does not cancel its accepted ticket. */
    @Test fun i06CancellationNeverAdmitsOrAbandonsATicket() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val scheduler = w.store.edits().scheduler
        var refused: CancellationException? = null
        coroutineScope {
            launch {
                currentCoroutineContext().job.cancel()
                try { queue.submit(handle, w.plan(handle, "never")) } catch (e: CancellationException) { refused = e }
            }
        }
        assertNotNull("a cancelled requester is refused before admission", refused)
        assertEquals("and admits nothing", 0, scheduler.load().pendingCheckpoints)
        val ticket = w.holding {
            val t = w.accepted(queue.submit(handle, w.plan(handle, "kept")))
            coroutineScope {
                // 201 (B200-3): the waiter runs undispatched up to its first suspension, inside await on the pending
                // ticket, so the cancellation below reaches a waiter that has entered await.
                val entered = CompletableDeferred<Unit>()
                val waiter = launch(start = CoroutineStart.UNDISPATCHED) { entered.complete(Unit); t.await() }
                assertTrue("the waiter entered await before cancellation", entered.isCompleted && waiter.isActive)
                waiter.cancelAndJoin()
            }
            assertEquals("a cancelled waiter leaves the ticket pending", NavigationTicketState.Pending, t.current.value)
            t
        }
        w.durable(ticket)
        assertEquals("kept", w.query(w.store.navigation(slot)))
    }

    /** I07: close drains accepted work held behind a real transaction, refuses new work, and reopen reads it back. */
    @Test fun i07CloseDrainsAcceptedWorkHeldBehindARealTransaction() = owned { w, owners ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        coroutineScope {
            val ticket = w.holding {
                val t = w.accepted(queue.submit(handle, w.plan(handle, "drained")))
                val closer = launch { owners.close(w.store) }
                while (!queue.closing) yield()
                assertEquals("new work is refused while closing",
                    NavigationAdmission.Rejected(NavigationResult.Closed), queue.submit(handle, w.plan(handle, "late")))
                assertEquals("accepted work stays pending while held", NavigationTicketState.Pending, t.current.value)
                assertTrue("close waits for the accepted work", closer.isActive)
                t to closer
            }
            w.durable(ticket.first)
            ticket.second.join()
        }
        val reopened = owners.reopenOwner(w.store) {
            DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, w.library.f.name)
        }
        try {
            assertEquals("the drained checkpoint survives reopen", "drained", w.query(reopened.navigation(slot)))
        } finally { owners.close(reopened) }
    }

    /** I08: after close and reopen, the same command's retry returns the same durable receipt. */
    @Test fun i08AReopenedStoreReturnsTheSameDurableReceipt() = owned { w, owners ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val ticket = w.accepted(queue.submit(handle, w.plan(handle, "identity")))
        val durable = w.durable(ticket)
        val command = requireNotNull(ticket.outcome?.command)
        val reopened = owners.reopenOwner(w.store) {
            DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, w.library.f.name)
        }
        try {
            val again = reopened.checkpoints()
            val owner = w.open(again, slot)
            val retried = w.accepted(again.retry(owner, command))
            assertEquals("the same command keeps its durable receipt across reopen", durable, w.durable(retried))
            assertArrayEquals("with the exact payload", command.payload?.bytes(),
                w.payload(requireNotNull(w.query(reopened.navigation(slot)))).bytes())
        } finally { owners.close(reopened) }
    }

    /** I09: a failure inside the real transaction rolls back: outcome unknown, nothing changed, retry durable. */
    @Test fun i09AFailedRealTransactionRollsBackAndPreservesTheSource() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val head = w.library.headCount()
        val settings = w.store.snapshot()
        val ticket = w.failingAt(TransactionStep.AfterRecordWrite) {
            val t = w.accepted(queue.submit(handle, w.plan(handle, "rolled-back")))
            t.await()
            t
        }
        val outcome = requireNotNull(ticket.outcome)
        assertEquals("the injected failure leaves the outcome unknown", NavigationResult.OutcomeUnknown, outcome.result)
        assertNotNull("with its exact command kept", outcome.command)
        assertNull("the slot was rolled back", w.store.navigation(slot).revision)
        assertEquals("the library head is preserved", head, w.library.headCount())
        assertEquals("the settings are preserved", settings, w.store.snapshot())
        w.durable(w.accepted(queue.retry(handle, requireNotNull(outcome.command))))
        assertEquals("rolled-back", w.query(w.store.navigation(slot)))
    }

    /** I10: tickets submitted while a real background scan runs are durable and exact; the scan publishes. */
    @Test fun i10NavigationBesideARealBackgroundScanIsDurableAndExact() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val before = w.progress()
        var overlapped = 0
        var last = ""
        val run = coroutineScope {
            val scan = async { w.scan(ADDED) }
            var index = 0
            while (scan.isActive && index < MAX_TICKETS) {
                last = "during-${index++}"
                w.durable(w.accepted(queue.submit(handle, w.plan(handle, last))))
                if (scan.isActive) overlapped++
            }
            scan.await()
        }
        assertTrue("prerequisite: a ticket overlapped the real scan ($overlapped)", overlapped > 0)
        assertEquals("the background scan published the added cartridges", ADDED.toLong(), w.addedInHead())
        assertTrue("the scan published (${run.status})", run.status is LibraryScanStatus.Published)
        assertTrue("the browse published (${run.browse})", run.browse is LibraryBrowseResult.Published)
        val after = w.progress()
        assertTrue("the scan made real progress ($before -> $after)",
            after.generations > before.generations && after.headRevision > before.headRevision)
        assertEquals("the last ticket reads back exactly", last, w.query(w.store.navigation(slot)))
    }

    /** I11: eight owned slots each read back exactly while a real scan runs, at distinct meta revisions. */
    @Test fun i11ManySlotsStayExactDuringARealScan() = shared { w ->
        val queue = w.store.checkpoints()
        val handles = (0 until SLOTS).map { w.open(queue, w.slot()) }
        val revisions = coroutineScope {
            val scan = async { w.scan(ADDED) }
            val tickets = handles.mapIndexed { index, h -> w.accepted(queue.submit(h, w.plan(h, "slot-$index"))) }
            val durable = tickets.map { w.durable(it).revision }
            assertTrue("the scan published", scan.await().status is LibraryScanStatus.Published)
            durable
        }
        assertEquals("every slot commits at its own meta revision", SLOTS, revisions.toSet().size)
        handles.forEachIndexed { index, h ->
            assertEquals("slot $index reads back exactly", "slot-$index", w.query(w.store.navigation(h.slot)))
        }
    }

    /** I12: continuous chained checkpoints during a real scan coalesce or commit, ending at the final position. */
    @Test fun i12ContinuousCheckpointsDuringARealScanEndAtTheFinalPosition() = shared { w ->
        val queue = w.store.checkpoints()
        val slot = w.slot()
        val handle = w.open(queue, slot)
        val tickets = mutableListOf<NavigationTicket>()
        coroutineScope {
            val scan = async { w.scan(ADDED) }
            repeat(CHAIN) { index ->
                tickets += w.accepted(queue.submit(handle,
                    w.plan(handle, "position-$index", tickets.lastOrNull(), CheckpointCadence.Continuous)))
            }
            w.durable(tickets.last())
            assertTrue("the scan published", scan.await().status is LibraryScanStatus.Published)
        }
        val outcomes = tickets.map { it.await().result }
        assertTrue("every outcome is durable or explicitly coalesced ($outcomes)",
            outcomes.all { it is NavigationResult.Durable || it is NavigationResult.Coalesced })
        assertEquals("the final position is durable", "position-${CHAIN - 1}", w.query(w.store.navigation(slot)))
    }

    private companion object {
        /** The reviewed large-library fixture at its smallest qualified shape, so twelve methods stay bounded. */
        const val SCALE = 1_000
        const val ADDED = 64
        const val SLOTS = 8
        const val CHAIN = 16
        const val MAX_TICKETS = 64
        /** A finite bound so a mutated deadlock ends; it is never credited as a pass. */
        const val DEADLINE_MILLIS = 120_000L
    }
}
