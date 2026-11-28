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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationQueueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var queue: NavigationQueue
    private lateinit var handle: NavigationHandle
    private val origin = UUID.randomUUID()
    private val slot = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
    private val auxiliaries = mutableListOf<WriterScheduler>()
    @Before fun setup() = runBlocking {
        name = "persistence-test-navqueue-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); queue = store.checkpoints()
        handle = opened(queue.open(slot, origin)); Unit
    }
    @After fun cleanup() = runBlocking { auxiliaries.forEach { it.close() }; store.close(); deleteTestDatabase(context, name) }
    private fun opened(value: NavigationOpen) = (value as NavigationOpen.Opened).handle
    private fun accepted(value: NavigationAdmission) = (value as NavigationAdmission.Accepted).ticket
    private fun payload(query: String) = NavigationCodec.encode(PaneNavigation(ManualLocation(NavigationToken("intro.home"), 1, query)))
    private fun plan(h: NavigationHandle = handle, query: String = "latest", previous: NavigationTicket? = null,
        cadence: CheckpointCadence = CheckpointCadence.Immediate): NavigationPlan {
        val read = h.current.value.snapshot
        return NavigationPlan(read.status.generation, read.status.epoch, UUID.randomUUID(),
            previous?.let { NavigationRevision.After(it) } ?: NavigationRevision.At(read.revision ?: 0), payload(query), cadence = cadence)
    }
    private fun query(read: NavigationRead) = ((read.decoded as NavigationDecoded.State).value as PaneNavigation).current.let { (it as ManualLocation).query }
    private suspend fun <T> hold(scheduler: WriterScheduler, block: suspend () -> T): T {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val done = CompletableDeferred<Unit>()
        check(scheduler.submit(object : WriterWork {
            override suspend fun execute() { entered.complete(Unit); release.await() }
            override fun complete() { done.complete(Unit) }
            override fun failed(error: Exception) { done.completeExceptionally(error) }
        }) == null)
        entered.await()
        return try { block() } finally { release.complete(Unit); done.await() }
    }
    private suspend fun durable(t: NavigationTicket): NavigationOutcome = t.await().also { assertTrue("${it.result}", it.result is NavigationResult.Durable) }

    @Test fun pendingSupersessionCollapsesToOriginalBaseWithoutPersistingIntermediateUpdates(): Unit = runBlocking {
        withTimeout(10_000) {
            val settings = store.snapshot(); val tickets = mutableListOf<NavigationTicket>()
            hold(store.edits().scheduler) {
                repeat(80) { n ->
                    val t = accepted(queue.submit(handle, plan(query = "position$n", previous = tickets.lastOrNull(), cadence = CheckpointCadence.Continuous)))
                    if (tickets.isNotEmpty()) assertEquals(NavigationResult.Coalesced(t.operationId), tickets.last().await().result)
                    tickets += t
                }
                assertEquals(NavigationTicketState.Pending, tickets.last().current.value)
                assertEquals(1, store.edits().scheduler.load().pendingCheckpoints)
            }
            val last = durable(tickets.last()); assertEquals(0L, last.command!!.expectedRevision)
            assertEquals(1L, last.snapshot!!.revision); assertEquals("position79", query(last.snapshot))
            assertEquals(settings, store.snapshot()); assertTrue(tickets.dropLast(1).all { it.outcome!!.command == null })
            assertEquals("position79", query(handle.current.value.snapshot)); assertSame(queue, store.checkpoints())
        }
    }

    @Test fun runningPredecessorIsCommittedBeforeItsCoalescedSuccessor(): Unit = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val scheduler = WriterScheduler().also { auxiliaries += it }; var commits = 0
            val q = NavigationQueue(scheduler, { c -> if (++commits == 1) { entered.complete(Unit); release.await() }; store.checkpoint(c) }, store::navigation)
            val h = opened(q.open(slot, origin))
            try {
                val first = accepted(q.submit(h, plan(h, "first"))); entered.await()
                val second = accepted(q.submit(h, plan(h, "second", first)))
                val third = accepted(q.submit(h, plan(h, "third", second)))
                assertFalse(first.current.value is NavigationTicketState.Finished)
                assertEquals(NavigationResult.Coalesced(third.operationId), second.await().result)
                release.complete(Unit); durable(first); val last = durable(third)
                assertEquals(1L, last.command!!.expectedRevision); assertEquals(2L, last.snapshot!!.revision)
                assertEquals("third", query(last.snapshot)); assertEquals(2, commits)
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun unrelatedOrDuplicatePendingRequestsAreRejectedWithoutReplacingDesiredState(): Unit = runBlocking {
        withTimeout(10_000) {
            val p = plan(query = "original")
            val t = hold(store.edits().scheduler) {
                val t = accepted(queue.submit(handle, p))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(handle, p))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.CannotReplace), queue.submit(handle, plan(query = "unrelated")))
                assertEquals(NavigationTicketState.Pending, t.current.value)
                t
            }
            durable(t); assertEquals("original", query(store.navigation(slot)))
        }
    }

    @Test fun dependenciesCannotCrossHandlesEpochGenerationOrRetiredRegistrations(): Unit = runBlocking {
        val t = accepted(queue.submit(handle, plan())); durable(t)
        val other = opened(queue.open(slot.copy(surface = NavigationSurface.Secondary), UUID.randomUUID()))
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(other, plan(other, previous = t)))
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(handle, plan(previous = t).copy(epoch = t.epoch + 1)))
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(handle, plan(previous = t).copy(generation = UUID.randomUUID())))
        assertNull(queue.release(handle)); val fresh = opened(queue.open(slot, origin))
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(fresh, plan(fresh, previous = t)))
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(handle, plan()))
        val scheduler = WriterScheduler().also { auxiliaries += it }; val foreign = NavigationQueue(scheduler, store::checkpoint, store::navigation)
        assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), foreign.submit(fresh, plan(fresh)))
        assertEquals(NavigationResult.Invalid, foreign.release(fresh))
    }

    @Test fun failedPredecessorKeepsSuccessorDesiredPayloadWithoutRebase(): Unit = runBlocking {
        durable(accepted(queue.submit(handle, plan(query = "kept"))))
        val stale = accepted(queue.submit(handle, plan(query = "stale").copy(expected = NavigationRevision.At(0))))
        assertTrue(stale.await().result is NavigationResult.Conflict)
        val wanted = plan(query = "desired", previous = stale)
        val next = accepted(queue.submit(handle, wanted)); val outcome = next.await()
        assertEquals(NavigationResult.PredecessorFailed(stale.operationId), outcome.result); assertNull(outcome.command)
        assertArrayEquals(wanted.payload!!.bytes(), next.desired!!.bytes()); assertEquals("kept", query(store.navigation(slot)))
    }

    @Test fun unknownCommitRetainsExactCommandAndExplicitRetryDoesNotOverwriteLaterState(): Unit = runBlocking {
        val scheduler = WriterScheduler().also { auxiliaries += it }; var lost = true; var commits = 0
        val q = NavigationQueue(scheduler, { c -> commits++; val result = store.checkpoint(c)
            if (lost) { lost = false; throw IOException("lost reply fixture") }; result }, store::navigation)
        val h = opened(q.open(slot, origin)); val first = accepted(q.submit(h, plan(h, "first")))
        val uncertain = first.await(); assertEquals(NavigationResult.OutcomeUnknown, uncertain.result); assertNotNull(uncertain.command)
        val dependent = accepted(q.submit(h, plan(h, "not allowed", first)))
        assertEquals(NavigationResult.PredecessorFailed(first.operationId), dependent.await().result); assertEquals(1, commits)
        val newer = uncertain.command!!.copy(operationId = UUID.randomUUID(), expectedRevision = 1, payload = payload("newer"))
        assertTrue(store.checkpoint(newer) is NavigationResult.Durable)
        val retried = accepted(q.retry(h, uncertain.command)); val resolved = durable(retried)
        assertEquals(uncertain.command.digest(), resolved.command!!.digest())
        assertEquals(1L, (resolved.result as NavigationResult.Durable).revision); assertEquals(2L, resolved.snapshot!!.revision)
        assertEquals("newer", query(resolved.snapshot)); assertEquals("newer", query(h.current.value.snapshot))
        val after = accepted(q.submit(h, plan(h, "unsafe rebase", retried)))
        assertEquals(NavigationResult.Conflict(2), after.await().result); assertEquals("newer", query(store.navigation(slot)))
    }

    @Test fun exactRetryCannotBeSupersededOrReplaceAnotherPendingRequest(): Unit = runBlocking {
        withTimeout(10_000) {
            val first = accepted(queue.submit(handle, plan())); val command = durable(first).command!!
            val replay = hold(store.edits().scheduler) {
                val retry = accepted(queue.retry(handle, command))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.CannotReplace), queue.submit(handle, plan(previous = retry)))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.retry(handle, command))
                retry
            }
            durable(replay)
            val pending = hold(store.edits().scheduler) {
                val next = accepted(queue.submit(handle, plan(query = "pending")))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.CannotReplace), queue.retry(handle, command))
                next
            }
            durable(pending)
        }
    }

    @Test fun forgetIsNeverCoalescedAndCannotSupplyARevisionForResurrection(): Unit = runBlocking {
        withTimeout(10_000) {
            val first = accepted(queue.submit(handle, plan())); durable(first)
            val deletion = plan(previous = first).copy(action = NavigationAction.Forget, payload = null, cadence = CheckpointCadence.Continuous)
            val removed = hold(store.edits().scheduler) {
                val t = accepted(queue.submit(handle, deletion))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), queue.submit(handle, plan(previous = t)))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.CannotReplace), queue.submit(handle, plan()))
                t
            }
            durable(removed); assertNull(store.navigation(slot).revision)
            assertEquals(first.epoch + 1, handle.current.value.snapshot.status.epoch)
            durable(accepted(queue.submit(handle, plan(query = "new intent"))))
            assertEquals("new intent", query(store.navigation(slot)))
        }
    }

    @Test fun failedObservationRefreshDoesNotTurnKnownCommitIntoUnknownOrEraseLastRead(): Unit = runBlocking {
        val scheduler = WriterScheduler().also { auxiliaries += it }; var failRead = false
        val q = NavigationQueue(scheduler, store::checkpoint, { if (failRead) throw IOException("read fixture") else store.navigation(it) })
        val h = opened(q.open(slot, origin)); val initial = h.current.value.snapshot; failRead = true
        val first = accepted(q.submit(h, plan(h))); val committed = durable(first)
        assertNull(committed.snapshot); assertEquals(initial, h.current.value.snapshot); assertTrue(h.current.value.refreshFailed)
        failRead = false
        durable(accepted(q.submit(h, plan(h, "next", first))))
        assertFalse(h.current.value.refreshFailed); assertEquals("next", query(h.current.value.snapshot))
    }

    @Test fun openFailureOrCancellationReleasesRuntimeRegistrationAndSlotLimitIsHonest(): Unit = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler().also { auxiliaries += it }
            val bad = NavigationQueue(scheduler, store::checkpoint, { throw IOException("read fixture") })
            assertEquals(NavigationOpen.Rejected(NavigationResult.OutcomeUnknown), bad.open(slot, origin))
            assertEquals(0, scheduler.load().registeredSlots)
            val entered = CompletableDeferred<Unit>()
            val cancelled = NavigationQueue(scheduler, store::checkpoint, { entered.complete(Unit); awaitCancellation() })
            val opening = launch { cancelled.open(slot, origin) }; entered.await(); opening.cancelAndJoin()
            assertEquals(0, scheduler.load().registeredSlots)
            repeat(15) { opened(queue.open(slot.copy(workspaceId = UUID.randomUUID()), origin)) }
            assertEquals(NavigationOpen.Rejected(NavigationResult.Busy), queue.open(slot.copy(workspaceId = UUID.randomUUID()), origin))
            assertNull(queue.release(handle)); opened(queue.open(slot, origin))
        }
    }

    @Test fun admittedNavigationWaitsForHeldWriterWhileDirectEntryIsBusy(): Unit = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val hold = launch { store.assetTransaction { entered.complete(Unit); release.await() } }
            try {
                entered.await(); val p = plan()
                val direct = NavigationCommand(p.generation, p.epoch, p.operationId, slot, 0, NavigationAction.Put, p.payload)
                assertEquals(NavigationResult.Busy, store.checkpoint(direct))
                val t = accepted(queue.submit(handle, p)); val waiter = launch { t.await() }; waiter.cancelAndJoin()
                assertEquals(NavigationTicketState.Pending, t.current.value)
                release.complete(Unit); hold.join(); durable(t)
                assertEquals("latest", query(store.navigation(slot)))
            } finally { release.complete(Unit); hold.join() }
        }
    }

    @Test fun continuousRealCheckpointsPersistDuringInputAndRetainFinalDesiredPosition(): Unit = runBlocking {
        withTimeout(10_000) {
            val tickets = mutableListOf<NavigationTicket>(); val before = store.snapshot()
            val producer = launch {
                repeat(32) { n ->
                    tickets += accepted(queue.submit(handle, plan(query = "position$n", previous = tickets.lastOrNull(), cadence = CheckpointCadence.Continuous)))
                    delay(50)
                }
            }
            try {
                withTimeout(1300) { handle.current.first { it.snapshot.revision != null } }
                assertTrue(producer.isActive); producer.join(); durable(tickets.last())
                val outcomes = tickets.map { it.await() }
                assertTrue(outcomes.all { it.result is NavigationResult.Durable || it.result is NavigationResult.Coalesced })
                assertTrue(outcomes.count { it.result is NavigationResult.Durable } >= 2)
                assertEquals("position31", query(store.navigation(slot))); assertEquals(before, store.snapshot())
            } finally { producer.cancelAndJoin() }
        }
    }

    @Test fun storeCloseAndRecoveryInspectionDrainNavigationAndInvalidateOldOwner(): Unit = runBlocking {
        withTimeout(10_000) {
            val first = accepted(queue.submit(handle, plan(cadence = CheckpointCadence.Continuous)))
            store.inspectRecovery(); durable(first)
            assertEquals(NavigationAdmission.Rejected(NavigationResult.Closed), queue.submit(handle, plan()))
            store.cancelRecoveryInspection(); val fresh = store.checkpoints()
            assertNotSame(queue, fresh)
            val h = opened(fresh.open(slot, origin)); assertEquals("latest", query(h.current.value.snapshot))
            val last = accepted(fresh.submit(h, plan(h, "after recovery", cadence = CheckpointCadence.Continuous)))
            store.close(); durable(last)
            assertEquals(NavigationAdmission.Rejected(NavigationResult.Closed), fresh.submit(h, plan(h)))
            store = DurableStore.open(context, name); assertEquals("after recovery", query(store.navigation(slot)))
        }
    }
}
