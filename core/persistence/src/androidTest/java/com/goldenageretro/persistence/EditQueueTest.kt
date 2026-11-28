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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditQueueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var initial: StoreSnapshot
    private val auxiliary = mutableListOf<EditQueue>()
    private val origin = UUID.randomUUID()

    @Before fun setup() = runBlocking {
        name = "persistence-test-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        initial = store.snapshot()
    }

    @After fun cleanup() = runBlocking {
        auxiliary.forEach { it.close() }
        store.close()
        check(name.startsWith("persistence-test-"))
        deleteTestDatabase(context, name)
        Unit
    }

    private fun plan(
        key: SettingKey = SettingKey.ManualFollow,
        value: Boolean? = true,
        expected: RevisionCondition = RevisionCondition.At(0),
        from: UUID = origin,
    ) = EditPlan(initial.generation, initial.epoch, UUID.randomUUID(), from, key.owner,
        listOf(PlannedField(key, expected, value)))

    private suspend fun accepted(queue: EditQueue, plan: EditPlan): EditTicket =
        (queue.submit(plan) as EditAdmission.Accepted).ticket

    private suspend fun pausedQueue(entered: CompletableDeferred<Unit>, release: CompletableDeferred<Unit>): EditQueue =
        EditQueue(initial, {
            entered.complete(Unit)
            release.await()
            store.edit(it)
        }, store::snapshot, store::changePreset, store::applyPreset, store::scopedUndo, store::storeDraft, store::finishDraft).also { auxiliary += it }

    @Test fun rapidSameSurfaceEditsKeepEveryAcceptedRevisionInOrder() = runBlocking {
        withTimeout(10_000) {
            val queue = store.edits()
            var previous: EditTicket? = null
            val tickets = (1..40).map { n ->
                accepted(queue, plan(value = n % 2 == 0,
                    expected = previous?.let { RevisionCondition.After(it) } ?: RevisionCondition.At(0)))
                    .also { previous = it }
            }
            tickets.forEachIndexed { index, ticket ->
                assertEquals(EditResult.Durable(ticket.operationId, index + 1L), ticket.await().result)
            }
            assertEquals(FieldState(true, 40), queue.current.value.snapshot.fields[SettingKey.ManualFollow])
            assertSame(queue, store.edits())
        }
    }

    @Test fun twoSurfacesConflictWithoutLosingTheRejectedDesiredValue() = runBlocking {
        val queue = store.edits()
        val left = plan(value = false)
        val right = plan(value = true, from = UUID.randomUUID())
        val leftTicket = accepted(queue, left)
        val rightTicket = accepted(queue, right)
        assertTrue(leftTicket.await().result is EditResult.Durable)
        val rightOutcome = rightTicket.await()
        assertEquals(EditResult.Conflict(SettingKey.ManualFollow, 1), rightOutcome.result)
        val display = EditPresentation.from(initial, SettingKey.ManualFollow)
            .pending(right.operationId, true).completed(right.operationId, rightOutcome)
        assertEquals(FieldValue.BooleanValue(true), display.desired)
        assertEquals(FieldState(false, 1), display.durable)
        assertTrue(display.status is WriteStatus.Failed)
        assertFalse(display.effective(defaultValue = true))
    }

    @Test fun independentFieldsMergeAcrossConcurrentSurfaces() = runBlocking {
        val queue = store.edits()
        val left = async { accepted(queue, plan(SettingKey.ReducedMotion)).await() }
        val right = async { accepted(queue, plan(SettingKey.UiSound, false, from = UUID.randomUUID())).await() }
        assertTrue(left.await().result is EditResult.Durable)
        assertTrue(right.await().result is EditResult.Durable)
        val snapshot = queue.current.value.snapshot
        assertEquals(2L, snapshot.revision)
        assertEquals(FieldValue.BooleanValue(true), snapshot.fields.getValue(SettingKey.ReducedMotion).value)
        assertEquals(FieldValue.BooleanValue(false), snapshot.fields.getValue(SettingKey.UiSound).value)
    }

    @Test fun anotherSurfaceInterveningStillConflictsWithChainedIntent() = runBlocking {
        val queue = store.edits()
        val first = accepted(queue, plan())
        assertTrue(first.await().result is EditResult.Durable)
        val other = accepted(queue, plan(value = false, expected = RevisionCondition.At(1), from = UUID.randomUUID()))
        assertTrue(other.await().result is EditResult.Durable)
        val chained = accepted(queue, plan(expected = RevisionCondition.After(first)))
        assertEquals(EditResult.Conflict(SettingKey.ManualFollow, 2), chained.await().result)
    }

    @Test fun queueIsBoundedAndGracefulCloseDrainsAcceptedWork() = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queue = pausedQueue(entered, release)
            try {
                val first = accepted(queue, plan())
                entered.await()
                var previous = first
                repeat(127) { previous = accepted(queue, plan(expected = RevisionCondition.After(previous))) }
                assertEquals(EditAdmission.Rejected(EditResult.Busy), queue.submit(plan()))
                assertNull(first.outcome)
                release.complete(Unit)
                queue.close()
                assertEquals(EditResult.Durable(previous.operationId, 128), previous.await().result)
                assertEquals(EditAdmission.Rejected(EditResult.Closed), queue.submit(plan()))
            } finally { release.complete(Unit) }
        }
    }

    @Test fun cancellingAwaitingScreenDoesNotCancelAcceptedWrite() = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queue = pausedQueue(entered, release)
            try {
                val ticket = accepted(queue, plan(value = false))
                entered.await()
                val screen = launch { ticket.await() }
                screen.cancelAndJoin()
                assertNull(ticket.outcome)
                release.complete(Unit)
                assertEquals(EditResult.Durable(ticket.operationId, 1), ticket.await().result)
                assertEquals(FieldValue.BooleanValue(false), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
            } finally { release.complete(Unit) }
        }
    }

    @Test fun failedPredecessorBlocksDependentIntentWithoutBlindRebase() = runBlocking {
        val queue = store.edits()
        val failed = accepted(queue, plan(expected = RevisionCondition.At(99)))
        val dependent = accepted(queue, plan(expected = RevisionCondition.After(failed)))
        assertTrue(failed.await().result is EditResult.Conflict)
        assertEquals(EditResult.PredecessorFailed(failed.operationId), dependent.await().result)
        assertEquals(0L, store.snapshot().revision)
    }

    @Test fun dependencyCannotCrossOriginQueueOrFieldOwnership() = runBlocking {
        val queue = store.edits()
        val first = accepted(queue, plan())
        assertTrue(first.await().result is EditResult.Durable)
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), queue.submit(plan(expected = RevisionCondition.After(first), from = UUID.randomUUID())))
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), queue.submit(plan(SettingKey.ReducedMotion, expected = RevisionCondition.After(first))))
        val otherQueue = EditQueue(initial, store::edit, store::snapshot, store::changePreset, store::applyPreset, store::scopedUndo, store::storeDraft, store::finishDraft).also { auxiliary += it }
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), otherQueue.submit(plan(expected = RevisionCondition.After(first))))
    }

    @Test fun delayedCompletionCannotOverwriteNewerPendingOrKeptState() = runBlocking {
        val queue = store.edits()
        val first = accepted(queue, plan(value = false))
        val second = accepted(queue, plan(value = true, expected = RevisionCondition.After(first)))
        val firstOutcome = first.await()
        val secondOutcome = second.await()
        val pending = EditPresentation.from(initial, SettingKey.ManualFollow)
            .pending(first.operationId, false).pending(second.operationId, true)
        val delayed = pending.completed(first.operationId, firstOutcome)
        assertEquals(FieldValue.BooleanValue(true), delayed.desired)
        assertEquals(WriteStatus.Pending(second.operationId), delayed.status)
        val kept = delayed.completed(second.operationId, secondOutcome).completed(first.operationId, firstOutcome)
        assertEquals(FieldValue.BooleanValue(true), kept.desired)
        assertEquals(FieldState(true, 2), kept.durable)
        assertEquals(WriteStatus.Kept, kept.status)
    }

    @Test fun effectiveFallbackAndOldOrForeignSnapshotsNeverReplaceIntent() = runBlocking {
        val queue = store.edits()
        val ticket = accepted(queue, plan())
        val outcome = ticket.await()
        val state = EditPresentation.from(initial, SettingKey.ManualFollow)
            .pending(ticket.operationId, true).completed(ticket.operationId, outcome)
        assertFalse(state.effective(defaultValue = false, unavailableFallback = false))
        assertTrue(state.effective(defaultValue = false))
        assertEquals(state, state.observe(initial))
        assertEquals(state, state.observe(initial.copy(generation = UUID.randomUUID())))
        assertEquals(FieldState(true, 1), store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun uncertainCommitRetainsCommandForSameIdentityReconciliation() = runBlocking {
        val queue = EditQueue(initial, { command ->
            store.edit(command)
            EditResult.OutcomeUnknown // Deliberately lose a successful commit response.
        }, store::snapshot, store::changePreset, store::applyPreset, store::scopedUndo, store::storeDraft, store::finishDraft).also { auxiliary += it }
        val ticket = accepted(queue, plan(value = false))
        val outcome = ticket.await()
        assertEquals(EditResult.OutcomeUnknown, outcome.result)
        val failed = EditPresentation.from(initial, SettingKey.ManualFollow)
            .pending(ticket.operationId, false).completed(ticket.operationId, outcome)
        assertTrue(failed.status is WriteStatus.Failed)
        val receipt = store.edit(requireNotNull(outcome.command))
        assertEquals(EditResult.Durable(ticket.operationId, 1), receipt)
        val recovered = failed.pending(ticket.operationId, false)
            .completed(ticket.operationId, outcome.copy(result = receipt, snapshot = store.snapshot()))
        assertEquals(WriteStatus.Kept, recovered.status)
        assertEquals(1L, store.snapshot().revision)
    }

    @Test fun unrelatedReceiptCannotMarkPendingFieldAsKept() = runBlocking {
        val ticket = accepted(store.edits(), plan())
        val outcome = ticket.await()
        val pendingId = UUID.randomUUID()
        val state = EditPresentation.from(initial, SettingKey.UiSound).pending(pendingId, true)
            .completed(pendingId, outcome)
        assertEquals(FieldValue.BooleanValue(true), state.desired)
        assertEquals(WriteStatus.Failed(pendingId, EditResult.InvalidCommand), state.status)
    }

    @Test fun committedReceiptRemainsKeptWhenFollowingSnapshotReadFails() = runBlocking {
        val queue = EditQueue(initial, store::edit, { error("Injected post-commit read failure") }, store::changePreset, store::applyPreset, store::scopedUndo, store::storeDraft, store::finishDraft)
            .also { auxiliary += it }
        val ticket = accepted(queue, plan(value = false))
        val outcome = ticket.await()
        assertNull(outcome.snapshot)
        assertTrue(queue.current.value.refreshFailed)
        assertEquals(initial, queue.current.value.snapshot)
        assertEquals(EditResult.Durable(ticket.operationId, 1), outcome.result)
        val state = EditPresentation.from(initial, SettingKey.ManualFollow)
            .pending(ticket.operationId, false).completed(ticket.operationId, outcome)
        assertEquals(WriteStatus.Kept, state.status)
        assertEquals(FieldState(false, 1), state.durable)
        assertEquals(state.durable, store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun cancelledBeforeAdmissionNeverEnqueuesAWrite() = runBlocking {
        val queue = store.edits()
        val caller = launch {
            coroutineContext.cancel()
            queue.submit(plan())
            fail("Cancelled caller was admitted")
        }
        caller.join()
        assertTrue(caller.isCancelled)
        queue.close()
        assertEquals(0L, store.snapshot().revision)
    }
}
