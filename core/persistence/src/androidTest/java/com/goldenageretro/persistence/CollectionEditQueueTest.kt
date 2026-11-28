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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The store-owned collection edit queue (baseline 287; INV-08/89–96/332) on the store's real shared writer worker
 * and qualified caller-bound collection transactions: every action's exact command, FIFO admission within the global
 * 128 bound, refusal before admission, exact field dependencies resolved only from an actual matching committed
 * receipt, unknown outcomes reconciled only by the exact receipt, and accepted work that outlives its caller and
 * waiter. Uniquely named disposable stores with synthetic games only; expected UUIDs, revisions and values are
 * planned from the contract, never read back to become the expectation. Writer holds use the store's own test lock.
 */
@RunWith(AndroidJUnit4::class)
class CollectionEditQueueTest {
    @After fun resetQueueProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    private fun withQueue(test: suspend (DurableStore, CollectionEditQueue) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture.store, fixture.store.collectionEdits()) }
    }

    /** A store whose library publishes [roots] synthetic games, each a canonical local-library identity. */
    private fun withQueueGames(roots: Int = 1,
        test: suspend (DurableStore, CollectionEditQueue, List<EditQueueGame>) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.separateAuthorities = roots > 1
            fixture.roots(roots)
            editQueuePublish(fixture)
            val cards = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page).cards
            assertEquals(roots, cards.size)
            test(fixture.store, fixture.store.collectionEdits(),
                cards.map { EditQueueGame(it.gameId, editQueueLink(fixture.store, it.gameId)) })
        }
    }

    private fun cmd(snap: StoreSnapshot, id: UUID, action: CollectionAction, expected: Long, name: String? = null,
        position: Long? = null, active: Boolean? = null, game: EditQueueGame? = null, present: Boolean? = null,
        link: Long? = game?.link, at: Long = 7_000): CollectionCommand =
        CollectionCommand(snap.generation, snap.epoch, UUID.randomUUID(), id, action, expected, at, name, position,
            active, game?.id, if (game == null) null else link, present)

    private fun at(request: CollectionCommand, editor: UUID) =
        CollectionEditPlan(request, editor, CollectionRevisionCondition.At(request.expectedRevision))

    private fun after(request: CollectionCommand, editor: UUID, ticket: CollectionEditTicket) =
        CollectionEditPlan(request, editor, CollectionRevisionCondition.After(ticket))

    private fun written(request: CollectionCommand, revision: Long,
        outcome: CollectionOutcome = CollectionOutcome.APPLIED) = CollectionQueueOutcome(
        CollectionQueueResult.Written(CollectionWrite.Durable(request.operationId, revision, outcome)), request)

    private fun accepted(admission: CollectionQueueAdmission): CollectionEditTicket {
        assertTrue("the edit is accepted ($admission)", admission is CollectionQueueAdmission.Accepted)
        return (admission as CollectionQueueAdmission.Accepted).ticket
    }

    private suspend fun finished(queue: CollectionEditQueue, plan: CollectionEditPlan): CollectionQueueOutcome =
        accepted(queue.submit(plan)).await()

    /** A collection created through the queue, with its planned revision checked. */
    private suspend fun queueCreate(store: DurableStore, queue: CollectionEditQueue, editor: UUID,
        name: String = "Couch co-op", position: Long = 0): Pair<UUID, Long> {
        val id = UUID.randomUUID()
        val planned = editQueueMeta(store).revision + 1
        val create = cmd(store.snapshot(), id, CollectionAction.CREATE, 0, name, position)
        assertEquals(written(create, planned), finished(queue, at(create, editor)))
        return id to planned
    }

    /** Runs [block] while the store's own writer admission is held, so admitted edits wait in the queue. */
    private suspend fun <T> whileWriterHeld(store: DurableStore, block: suspend () -> T): T {
        store.holdWriterForTesting()
        try { return block() } finally { store.releaseWriterForTesting() }
    }

    // Every action.

    @Test fun everyActionCommitsOnceThroughTheStoreWorkerWithItsExactCommand() = withQueueGames { store, queue,
        (game) ->
        val editor = UUID.randomUUID()
        val b = editQueueMeta(store).revision
        val (id, r1) = queueCreate(store, queue, editor, "Arcade nights", position = 2)
        assertEquals(b + 1, r1)
        val snap = store.snapshot()
        val name = cmd(snap, id, CollectionAction.NAME, r1, "Arcade weekends")
        assertEquals(written(name, b + 2), finished(queue, at(name, editor)))
        // A bounded but invalid name is kept as the raw durable draft, never as the durable name.
        val draft = cmd(snap, id, CollectionAction.NAME, b + 2, " half typed")
        assertEquals(written(draft, b + 3, CollectionOutcome.DRAFT_RETAINED), finished(queue, at(draft, editor)))
        val order = cmd(snap, id, CollectionAction.ORDER, r1, position = 7)
        assertEquals(written(order, b + 4), finished(queue, at(order, editor)))
        val off = cmd(snap, id, CollectionAction.ACTIVE, r1, active = false)
        assertEquals(written(off, b + 5), finished(queue, at(off, editor)))
        val on = cmd(snap, id, CollectionAction.ACTIVE, b + 5, active = true)
        assertEquals(written(on, b + 6), finished(queue, at(on, editor)))
        assertEquals(listOf("$id", "Arcade weekends", " half typed", "${b + 2}", "${b + 3}", "${b + 6}", "7",
            "${b + 4}", "1", "${b + 6}", "7000"), editQueueCollectionRaw(store, id))
        val add = cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = true)
        assertEquals(written(add, b + 7), finished(queue, at(add, editor)))
        val remove = cmd(snap, id, CollectionAction.MEMBER, b + 7, game = game, present = false)
        assertEquals(written(remove, b + 8), finished(queue, at(remove, editor)))
        assertEquals(listOf("$id", "${game.id}", "${game.link}", "0", "${b + 8}"),
            editQueueMemberRaw(store, id, game.id))
        for ((request, revision) in listOf(name to b + 2, order to b + 4, off to b + 5, on to b + 6, add to b + 7,
            remove to b + 8)) {
            assertEquals("${request.action}", CollectionWrite.Durable(request.operationId, revision,
                CollectionOutcome.APPLIED), queue.receipt(request))
        }
        assertEquals(CollectionWrite.Durable(draft.operationId, b + 3, CollectionOutcome.DRAFT_RETAINED),
            queue.receipt(draft))
        assertEquals(b + 8, editQueueMeta(store).revision)
        assertEquals(0, queue.activeCount())
    }

    @Test fun aListenerHearsItsOneOutcomeAfterTheQueueReleasesTheTicket() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val order = cmd(store.snapshot(), id, CollectionAction.ORDER, r1, position = 3)
        val heard = mutableListOf<Triple<CollectionEditTicket, CollectionQueueOutcome, Int>>()
        val ticket = accepted(queue.submit(at(order, editor)) { t, o ->
            synchronized(heard) { heard += Triple(t, o, queue.activeCount()) }
        })
        assertSame(order, ticket.request)
        assertEquals(editor, ticket.editorId)
        val outcome = ticket.await()
        assertEquals(written(order, r1 + 1), outcome)
        val once = synchronized(heard) { heard.toList() }
        assertEquals(1, once.size)
        assertSame(ticket, once[0].first)
        assertEquals(outcome, once[0].second)
        assertEquals("the queue holds no finished ticket", 0, once[0].third)
        assertEquals(CollectionTicketState.Finished(outcome), ticket.state.value)
        assertEquals(outcome, ticket.outcome)
        assertEquals(r1 + 1, ticket.durableRevision())
    }

    // Admission.

    @Test fun admittedEditsRunInAdmissionOrderOnTheSharedWorker() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val requests = listOf(cmd(snap, id, CollectionAction.NAME, r1, "First"),
            cmd(snap, id, CollectionAction.ORDER, r1, position = 9),
            cmd(snap, id, CollectionAction.ACTIVE, r1, active = true))
        val order = mutableListOf<UUID>()
        val tickets = whileWriterHeld(store) {
            requests.map { request ->
                accepted(queue.submit(at(request, editor)) { t, _ ->
                    synchronized(order) { order += t.request.operationId }
                })
            }.also {
                assertEquals(3, queue.activeCount())
                assertEquals(3, queue.scheduler.load().foreground)
                it.forEach { t -> assertEquals(CollectionTicketState.Pending, t.state.value) }
            }
        }
        requests.forEachIndexed { index, request ->
            assertEquals(written(request, r1 + 1 + index), tickets[index].await())
        }
        assertEquals(requests.map { it.operationId }, synchronized(order) { order.toList() })
        assertEquals(0, queue.activeCount())
    }

    @Test fun theSharedForegroundBoundRefusesTheNextEditAsBusyWithoutWriting() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val requests = (1..129).map { cmd(snap, id, CollectionAction.ORDER, r1, position = it.toLong()) }
        val admissions = whileWriterHeld(store) {
            requests.map { queue.submit(at(it, editor)) }.also {
                assertEquals(128, queue.activeCount())
                assertEquals(128, queue.scheduler.load().foreground)
            }
        }
        assertEquals(CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Busy), admissions[128])
        val outcomes = admissions.take(128).map { accepted(it).await() }
        assertEquals(written(requests[0], r1 + 1), outcomes[0])
        for (index in 1 until 128) {
            assertEquals(CollectionQueueOutcome(CollectionQueueResult.Written(CollectionWrite.Conflict(r1 + 1)),
                requests[index]), outcomes[index])
        }
        assertNull("the refused edit was never written", queue.receipt(requests[128]))
        assertEquals(listOf("1", "${r1 + 1}"), editQueueCollectionRaw(store, id)!!.subList(6, 8))
        assertEquals(r1 + 1, editQueueMeta(store).revision)
        assertEquals(0, queue.activeCount())
    }

    @Test fun aClosedStoreRefusesEditsAsClosedWithoutWriting() = runBlocking {
        withLibraryScanFixture { fixture ->
            val store = fixture.store
            val queue = store.collectionEdits()
            val editor = UUID.randomUUID()
            val (id, r1) = queueCreate(store, queue, editor)
            val request = cmd(store.snapshot(), id, CollectionAction.ORDER, r1, position = 5)
            val row = editQueueCollectionRaw(store, id)
            store.close()
            assertEquals(CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Closed),
                queue.submit(at(request, editor)))
            assertEquals(CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Closed), queue.retry(request, editor))
            assertEquals(0, queue.activeCount())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reopened = DurableStore.open(context, fixture.name)
            try {
                assertEquals(row, editQueueCollectionRaw(reopened, id))
                assertNull(LibraryCollections.forTesting(reopened).receipt(request))
                assertEquals(r1, editQueueMeta(reopened).revision)
            } finally { reopened.close() }
        }
    }

    @Test fun aCallerCancelledBeforeAdmissionAdmitsAndWritesNothing() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val request = cmd(store.snapshot(), id, CollectionAction.ORDER, r1, position = 4)
        val early = supervisorScope {
            val caller = async(Dispatchers.Default) {
                coroutineContext.job.cancel()
                queue.submit(at(request, editor))
            }
            runCatching { caller.await() }.exceptionOrNull()
        }
        assertTrue("before freezing: $early", early is CancellationException)
        // The editor's direct non-suspending route checks its caller before freezing, ahead of any refusal.
        val gone = Job().apply { cancel() }
        val direct = runCatching { queue.enqueue(at(request, editor), null, gone) }.exceptionOrNull()
        assertTrue("direct enqueue: $direct", direct is CancellationException)
        val again = runCatching { queue.enqueueRetry(request, editor, null, gone) }.exceptionOrNull()
        assertTrue("direct retry: $again", again is CancellationException)
        val malformed = at(cmd(store.snapshot(), id, CollectionAction.ORDER, r1), editor)
        val unfrozen = runCatching { queue.enqueue(malformed, null, gone) }.exceptionOrNull()
        assertTrue("cancelled before freezing, not refused: $unfrozen", unfrozen is CancellationException)
        assertEquals(0, queue.activeCount())
        assertEquals(0, queue.scheduler.load().foreground)
        assertNull(queue.receipt(request))
        assertEquals(listOf("0", "$r1"), editQueueCollectionRaw(store, id)!!.subList(6, 8))
        assertEquals(r1, editQueueMeta(store).revision)
        // Nothing was half admitted: the same command from a live caller still runs once.
        assertEquals(written(request, r1 + 1), finished(queue, at(request, editor)))
    }

    /** MAUI 27585 lesson: leaving the screen or abandoning the wait never discards an accepted edit. */
    @Test fun cancellingTheCallerAndWaiterAfterAdmissionNeverCancelsTheWrite() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val request = cmd(store.snapshot(), id, CollectionAction.NAME, r1, "Kept after leaving")
        val ticket = whileWriterHeld(store) {
            coroutineScope {
                val admitted = CompletableDeferred<CollectionEditTicket>()
                val caller = launch(Dispatchers.Default) {
                    val t = accepted(queue.submit(at(request, editor)))
                    admitted.complete(t)
                    t.await()
                }
                val t = admitted.await()
                caller.cancelAndJoin()
                assertTrue(caller.isCancelled)
                assertEquals("still queued behind the held writer", CollectionTicketState.Pending, t.state.value)
                assertEquals(1, queue.activeCount())
                t
            }
        }
        assertEquals(written(request, r1 + 1), ticket.await())
        assertEquals(listOf("Kept after leaving", "Kept after leaving"),
            editQueueCollectionRaw(store, id)!!.subList(1, 3))
        assertEquals(CollectionWrite.Durable(request.operationId, r1 + 1, CollectionOutcome.APPLIED),
            queue.receipt(request))
        assertEquals(0, queue.activeCount())
    }

    @Test fun malformedShapesAndConditionsAreRefusedBeforeAdmission() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val predecessorRequest = cmd(snap, id, CollectionAction.ORDER, r1, position = 1)
        val predecessor = accepted(queue.submit(at(predecessorRequest, editor)))
        assertEquals(written(predecessorRequest, r1 + 1), predecessor.await())
        val fresh = UUID.randomUUID()
        val invalid = listOf(
            "At another revision" to CollectionEditPlan(cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 3),
                editor, CollectionRevisionCondition.At(r1)),
            "After without the 0 placeholder" to after(cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 3),
                editor, predecessor),
            "CREATE after a ticket" to after(cmd(snap, fresh, CollectionAction.CREATE, 0, "New", 1), editor,
                predecessor),
            "CREATE at a revision" to at(cmd(snap, fresh, CollectionAction.CREATE, 1, "New", 1), editor),
            "ORDER without a position" to at(cmd(snap, id, CollectionAction.ORDER, r1 + 1), editor),
            "ORDER with an ACTIVE field" to at(cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 3,
                active = true), editor),
            "MEMBER without a game" to at(cmd(snap, id, CollectionAction.MEMBER, 0, present = true), editor),
            "NAME lone surrogate" to at(cmd(snap, id, CollectionAction.NAME, r1, "\uDC00 lone"), editor),
            "negative time" to at(cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 3, at = -1), editor),
            "epoch 0" to at(cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 3).copy(epoch = 0), editor),
        )
        for ((label, plan) in invalid) {
            assertEquals(label, CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Invalid), queue.submit(plan))
            assertNull(label, queue.receipt(plan.request))
        }
        // An operation already admitted and pending cannot be admitted a second time.
        val pending = cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 2)
        val first = whileWriterHeld(store) {
            accepted(queue.submit(at(pending, editor))).also {
                assertEquals(CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Invalid),
                    queue.submit(at(pending, editor)))
                assertEquals(CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Invalid),
                    queue.retry(pending, editor))
                assertEquals(1, queue.activeCount())
            }
        }
        assertEquals(written(pending, r1 + 2), first.await())
        assertEquals(r1 + 2, editQueueMeta(store).revision)
        assertEquals(0, queue.activeCount())
    }

    // Dependencies.

    @Test fun aDependencyMustBeThisQueuesSameEditorFieldAndAuthority() = withQueueGames(roots = 2) { store, queue,
        (game, other) ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val orderRequest = cmd(snap, id, CollectionAction.ORDER, r1, position = 1)
        val order = accepted(queue.submit(at(orderRequest, editor)))
        assertEquals(written(orderRequest, r1 + 1), order.await())
        val memberRequest = cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = true)
        val member = accepted(queue.submit(at(memberRequest, editor)))
        assertEquals(written(memberRequest, r1 + 2), member.await())
        // Another queue on the same real store worker and collection facade.
        val real = LibraryCollections.forTesting(store)
        val foreignQueue = CollectionEditQueue(queue.scheduler, { real.execute(it) }, { real.get(it) },
            { real.receipt(it) })
        val foreignRequest = cmd(snap, id, CollectionAction.ORDER, r1 + 1, position = 2)
        val foreign = accepted(foreignQueue.submit(at(foreignRequest, editor)))
        assertEquals(written(foreignRequest, r1 + 3), foreign.await())
        val next = cmd(snap, id, CollectionAction.ORDER, 0, position = 3)
        val refused = listOf(
            "another queue" to after(next, editor, foreign),
            "another editor" to after(next, UUID.randomUUID(), order),
            "another field" to after(cmd(snap, id, CollectionAction.NAME, 0, "Other field"), editor, order),
            "another collection" to after(cmd(snap, UUID.randomUUID(), CollectionAction.ORDER, 0, position = 3),
                editor, order),
            "another generation" to after(next.copy(generation = UUID.randomUUID()), editor, order),
            "another epoch" to after(next.copy(epoch = next.epoch + 1), editor, order),
            "itself" to after(next.copy(operationId = orderRequest.operationId), editor, order),
            "another game" to after(cmd(snap, id, CollectionAction.MEMBER, 0, game = other, present = true), editor,
                member),
            "another link" to after(cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = false,
                link = game.link + 1), editor, member),
        )
        for ((label, plan) in refused) {
            assertEquals(label, CollectionQueueAdmission.Rejected(CollectionQueueRefusal.Dependency),
                queue.submit(plan))
        }
        assertEquals(r1 + 3, editQueueMeta(store).revision)
        assertEquals(0, queue.activeCount())
        assertEquals(0, foreignQueue.activeCount())
        // The matching dependency expects the predecessor's own committed revision, not the current value.
        assertEquals(CollectionQueueOutcome(CollectionQueueResult.Written(CollectionWrite.Conflict(r1 + 3)),
            next.copy(expectedRevision = r1 + 1)), finished(queue, after(next, editor, order)))
        assertEquals("2", editQueueCollectionRaw(store, id)!![6])
    }

    @Test fun eachFieldChainUsesItsPredecessorsActualCommittedRevision() = withQueueGames { store, queue, (game) ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val b = r1 - 1
        val snap = store.snapshot()
        val n1 = cmd(snap, id, CollectionAction.NAME, r1, " draft ")
        val o1 = cmd(snap, id, CollectionAction.ORDER, r1, position = 4)
        val n2 = cmd(snap, id, CollectionAction.NAME, 0, "Weekend")
        val o2 = cmd(snap, id, CollectionAction.ORDER, 0, position = 4)
        val a1 = cmd(snap, id, CollectionAction.ACTIVE, r1, active = false)
        val a2 = cmd(snap, id, CollectionAction.ACTIVE, 0, active = true)
        val m1 = cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = true)
        val m2 = cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = false)
        val m3 = cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = true)
        val tickets = whileWriterHeld(store) {
            val tn1 = accepted(queue.submit(at(n1, editor)))
            val to1 = accepted(queue.submit(at(o1, editor)))
            val tn2 = accepted(queue.submit(after(n2, editor, tn1)))
            val to2 = accepted(queue.submit(after(o2, editor, to1)))
            val ta1 = accepted(queue.submit(at(a1, editor)))
            val ta2 = accepted(queue.submit(after(a2, editor, ta1)))
            val tm1 = accepted(queue.submit(at(m1, editor)))
            val tm2 = accepted(queue.submit(after(m2, editor, tm1)))
            val tm3 = accepted(queue.submit(after(m3, editor, tm2)))
            assertEquals(9, queue.activeCount())
            listOf(tn1, to1, tn2, to2, ta1, ta2, tm1, tm2, tm3)
        }
        // A retained draft qualifies its own next NAME revision; every other field needs APPLIED.
        val expected = listOf(
            written(n1, b + 2, CollectionOutcome.DRAFT_RETAINED),
            written(o1, b + 3),
            written(n2.copy(expectedRevision = b + 2), b + 4),
            written(o2.copy(expectedRevision = b + 3), b + 5),
            written(a1, b + 6),
            written(a2.copy(expectedRevision = b + 6), b + 7),
            written(m1, b + 8),
            written(m2.copy(expectedRevision = b + 8), b + 9),
            written(m3.copy(expectedRevision = b + 9), b + 10),
        )
        assertEquals(expected, tickets.map { it.await() })
        assertEquals("tickets keep their placeholder plan command", listOf(n1, o1, n2, o2, a1, a2, m1, m2, m3),
            tickets.map { it.request })
        assertEquals((2L..10L).map { b + it }, tickets.map { it.durableRevision() })
        val raw = editQueueCollectionRaw(store, id)!!
        assertEquals(listOf("Weekend", "Weekend", "${b + 4}", "${b + 4}", "4", "${b + 5}", "1", "${b + 7}"),
            raw.subList(1, 5) + raw.subList(6, 10))
        assertEquals(listOf("1", "${b + 10}"), editQueueMemberRaw(store, id, game.id)!!.subList(3, 5))
        assertEquals(b + 10, editQueueMeta(store).revision)
    }

    @Test fun aRefusedPredecessorPreventsItsDependentFromBeingWritten() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val moved = cmd(snap, id, CollectionAction.ORDER, r1, position = 1)
        assertEquals(written(moved, r1 + 1), finished(queue, at(moved, editor)))
        val stale = cmd(snap, id, CollectionAction.ORDER, r1, position = 2)
        val staleChild = cmd(snap, id, CollectionAction.ORDER, 0, position = 3)
        val missing = UUID.randomUUID()
        val absent = cmd(snap, missing, CollectionAction.NAME, 1, "Nowhere")
        val absentChild = cmd(snap, missing, CollectionAction.NAME, 0, "Still nowhere")
        val tickets = whileWriterHeld(store) {
            val tStale = accepted(queue.submit(at(stale, editor)))
            val tStaleChild = accepted(queue.submit(after(staleChild, editor, tStale)))
            val tAbsent = accepted(queue.submit(at(absent, editor)))
            val tAbsentChild = accepted(queue.submit(after(absentChild, editor, tAbsent)))
            listOf(tStale, tStaleChild, tAbsent, tAbsentChild)
        }
        assertEquals(listOf(
            CollectionQueueOutcome(CollectionQueueResult.Written(CollectionWrite.Conflict(r1 + 1)), stale),
            CollectionQueueOutcome(CollectionQueueResult.PredecessorFailed(stale.operationId), null),
            CollectionQueueOutcome(CollectionQueueResult.Written(CollectionWrite.NotFound), absent),
            CollectionQueueOutcome(CollectionQueueResult.PredecessorFailed(absent.operationId), null),
        ), tickets.map { it.await() })
        assertEquals(listOf(null, null, null, null), tickets.map { it.durableRevision() })
        for (child in listOf(staleChild, staleChild.copy(expectedRevision = r1 + 1), absentChild)) {
            assertNull("never asked of the store", queue.receipt(child))
        }
        assertEquals("1", editQueueCollectionRaw(store, id)!![6])
        assertNull(editQueueCollectionRaw(store, missing))
        assertEquals(r1 + 1, editQueueMeta(store).revision)
    }

    @Test fun anUnknownPredecessorIsReconciledOnlyByItsExactReceipt() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val parent = cmd(snap, id, CollectionAction.ORDER, r1, position = 6)
        val child = cmd(snap, id, CollectionAction.ORDER, 0, position = 7)
        val (tParent, tChild) = whileWriterHeld(store) {
            val p = accepted(queue.submit(at(parent, editor)))
            val c = accepted(queue.submit(after(child, editor, p)))
            editQueueFailAt(TransactionStep.AfterCommitBeforeReply, "fixture lost collection reply")
            p to c
        }
        assertEquals("the attempted command is kept, never success",
            CollectionQueueOutcome(CollectionQueueResult.Unknown, parent), tParent.await())
        assertNull(tParent.durableRevision())
        assertEquals(CollectionQueueOutcome(CollectionQueueResult.PredecessorFailed(parent.operationId), null),
            tChild.await())
        resetQueueProbe()
        // The store did commit; a later read shows it but never acknowledges it or resumes the child.
        val view = (queue.read(id) as CollectionOneRead.Ready).view
        assertEquals(listOf(6L, r1 + 1), listOf(view.position, view.orderRevision))
        assertNull(queue.receipt(child))
        assertNull(queue.receipt(child.copy(expectedRevision = r1 + 1)))
        val committed = CollectionWrite.Durable(parent.operationId, r1 + 1, CollectionOutcome.APPLIED)
        assertEquals(committed, queue.receipt(parent))
        // An explicit exact retry is answered from that receipt without another write.
        assertEquals(CollectionQueueOutcome(CollectionQueueResult.Written(committed), parent),
            accepted(queue.retry(parent, editor)).await())
        assertEquals(r1 + 1, editQueueMeta(store).revision)
        assertEquals("6", editQueueCollectionRaw(store, id)!![6])
        assertEquals(0, queue.activeCount())
    }

    @Test fun sameValueEditsAreSeparateOperationsNeverCoalesced() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val first = cmd(snap, id, CollectionAction.ORDER, r1, position = 3)
        val second = cmd(snap, id, CollectionAction.ORDER, 0, position = 3)
        val third = cmd(snap, id, CollectionAction.ORDER, 0, position = 3)
        val rival = cmd(snap, id, CollectionAction.ORDER, r1, position = 3)
        val heard = mutableListOf<UUID>()
        val listener: (CollectionEditTicket, CollectionQueueOutcome) -> Unit =
            { t, _ -> synchronized(heard) { heard += t.request.operationId } }
        val tickets = whileWriterHeld(store) {
            val one = accepted(queue.submit(at(first, editor), listener))
            val two = accepted(queue.submit(after(second, editor, one), listener))
            val three = accepted(queue.submit(after(third, editor, two), listener))
            val four = accepted(queue.submit(at(rival, editor), listener))
            listOf(one, two, three, four)
        }
        assertEquals(listOf(written(first, r1 + 1), written(second.copy(expectedRevision = r1 + 1), r1 + 2),
            written(third.copy(expectedRevision = r1 + 2), r1 + 3),
            CollectionQueueOutcome(CollectionQueueResult.Written(CollectionWrite.Conflict(r1 + 3)), rival)),
            tickets.map { it.await() })
        assertEquals(listOf(first, second, third, rival).map { it.operationId }, synchronized(heard) { heard.toList() })
        assertEquals(listOf("3", "${r1 + 3}"), editQueueCollectionRaw(store, id)!!.subList(6, 8))
        assertEquals(r1 + 3, editQueueMeta(store).revision)
    }

    /**
     * A Durable acknowledgment that does not match its own attempted command is Unknown for that exact command, never
     * success or a dependency grant; only its exact receipt reconciles it. The store write is real; only the reply
     * handed back to this queue is altered.
     */
    @Test fun aMalformedAcknowledgmentNeverGrantsADependency() = withQueue { store, queue ->
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val real = LibraryCollections.forTesting(store)
        val labels = listOf("another operation", "no advance", "a retained draft for ORDER")
        fun alter(label: String, request: CollectionCommand, reply: CollectionWrite.Durable): CollectionWrite.Durable =
            when (label) {
                "another operation" -> reply.copy(operationId = UUID.randomUUID())
                "no advance" -> reply.copy(revision = request.expectedRevision)
                else -> reply.copy(outcome = CollectionOutcome.DRAFT_RETAINED)
            }
        var expected = r1
        for ((index, label) in labels.withIndex()) {
            val altering = CollectionEditQueue(queue.scheduler, { request ->
                val reply = real.execute(request)
                if (reply is CollectionWrite.Durable) alter(label, request, reply) else reply
            }, { real.get(it) }, { real.receipt(it) })
            val snap = store.snapshot()
            val parent = cmd(snap, id, CollectionAction.ORDER, expected, position = 10L + index)
            val child = cmd(snap, id, CollectionAction.ORDER, 0, position = 20L + index)
            val tParent = accepted(altering.submit(at(parent, editor)))
            val tChild = accepted(altering.submit(after(child, editor, tParent)))
            val actual = CollectionWrite.Durable(parent.operationId, expected + 1, CollectionOutcome.APPLIED)
            assertEquals(label, CollectionQueueOutcome(CollectionQueueResult.Unknown, parent), tParent.await())
            assertNull(label, tParent.durableRevision())
            assertEquals(label, CollectionQueueOutcome(CollectionQueueResult.PredecessorFailed(parent.operationId),
                null), tChild.await())
            assertEquals(label, actual, real.receipt(parent))
            assertEquals(label, expected + 1, editQueueMeta(store).revision)
            assertEquals(label, "${10 + index}", editQueueCollectionRaw(store, id)!![6])
            expected += 1
        }
    }

    @Test fun queuedCollectionEditsLeaveSourcesAndOtherUserStateUnchanged() = withQueueGames { store, queue,
        (game) ->
        val identities = editQueueRows(store, "SELECT * FROM game_identity ORDER BY gameId")
        val states = editQueueRows(store, "SELECT * FROM library_game_state ORDER BY gameId")
        val fields = store.snapshot().fields
        val editor = UUID.randomUUID()
        val (id, r1) = queueCreate(store, queue, editor)
        val snap = store.snapshot()
        val plans = listOf(at(cmd(snap, id, CollectionAction.MEMBER, 0, game = game, present = true), editor),
            at(cmd(snap, id, CollectionAction.NAME, r1, "two\nlines"), editor),
            at(cmd(snap, id, CollectionAction.ORDER, r1, position = 8), editor),
            at(cmd(snap, id, CollectionAction.ACTIVE, r1, active = false), editor))
        for (plan in plans) {
            assertTrue("${plan.request.action}", (finished(queue, plan).result as CollectionQueueResult.Written)
                .write is CollectionWrite.Durable)
        }
        assertEquals("the retained draft is the exact raw text", "two\nlines", editQueueCollectionRaw(store, id)!![2])
        assertEquals("Couch co-op", editQueueCollectionRaw(store, id)!![1])
        assertEquals(identities, editQueueRows(store, "SELECT * FROM game_identity ORDER BY gameId"))
        assertEquals(states, editQueueRows(store, "SELECT * FROM library_game_state ORDER BY gameId"))
        assertEquals(fields, store.snapshot().fields)
    }
}

/** A published game as this fixture uses it: canonical ID and identity link. */
private data class EditQueueGame(val id: UUID, val link: Long)

private suspend fun editQueueMeta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

private suspend fun editQueueLink(store: DurableStore, game: UUID): Long = store.assetTransaction {
    usePrepared("SELECT linkRevision FROM game_identity WHERE gameId=?") {
        it.bindText(1, game.toString()); check(it.step()); it.getLong(0)
    }
}

/** Every column of [query]'s rows as SQL holds them, as text. */
private suspend fun editQueueRows(store: DurableStore, query: String): List<List<String?>> = store.assetTransaction {
    usePrepared(query) { s ->
        buildList {
            while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
        }
    }
}

/** The collection row in column order, as text, or null. */
private suspend fun editQueueCollectionRaw(store: DurableStore, id: UUID): List<String?>? =
    editQueueRows(store, "SELECT collectionId,name,draftName,nameRevision,draftRevision,revision,position," +
        "orderRevision,active,activeRevision,createdAtMillis FROM library_collection WHERE collectionId='$id'")
        .singleOrNull()

/** The member pair in column order, as text, or null. */
private suspend fun editQueueMemberRaw(store: DurableStore, id: UUID, game: UUID): List<String?>? =
    editQueueRows(store, "SELECT collectionId,gameId,identityLinkRevision,present,revision " +
        "FROM library_collection_member WHERE collectionId='$id' AND gameId='$game'").singleOrNull()

/** Throws [message] at [step] once, through the store's own transaction probe. */
private fun editQueueFailAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
}

private suspend fun editQueuePublish(fixture: LibraryScanFixture) {
    val verifier = RootScopeProofVerifier { _, _ ->
        RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
    }
    assertEquals(LibraryScanStatus.PreparationFinished,
        fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) })
            .scanGames())
    val action = (ScanActionMembership.forStore(fixture.store).active() as ScanActionMembershipResult.Found).action
    val source = LibraryProjectionProgress.forTesting(fixture.store, projectionVersion = 2)
    try {
        var result = source.begin(action.actionId)
        repeat(1000) {
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") return@repeat
            result = source.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("$result", result is LibraryProjectionResult.Found && result.state.phase == "published")
    } finally { source.close() }
    assertTrue(LibraryBrowseProgress.forStore(fixture.store, "en-US").publish() is LibraryBrowseResult.Published)
}
