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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The public store-owned CREATE facade and handle (baseline 289; INV-08/89–96/332) on real disposable stores, the
 * store's own collection queue and shared writer: one frozen command per admission, exact original result and
 * receipt, explicit identical retry, refusals before any write, waiter cancellation that never cancels admitted work,
 * and a verified receipt that a late uncertain reply cannot overwrite. Expected revisions are planned from the store
 * revision before each write; nothing is read back to become its own expectation.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionCreateTest {
    @After fun createTestResetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    private fun withCreateStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture -> test(fixture) }
    }

    private fun accepted(admission: CollectionCreateAdmission): LibraryCollectionCreateHandle {
        assertTrue("admitted ($admission)", admission is CollectionCreateAdmission.Accepted)
        return (admission as CollectionCreateAdmission.Accepted).handle
    }

    private fun durable(request: CollectionCommand, revision: Long) = CollectionCreateOutcome.Written(
        CollectionWrite.Durable(request.operationId, revision, CollectionOutcome.APPLIED))

    private suspend fun <T> whileWriterHeld(store: DurableStore, block: suspend () -> T): T {
        store.holdWriterForTesting()
        try { return block() } finally { store.releaseWriterForTesting() }
    }

    /**
     * A CREATE frozen the way the facade freezes one, built before the writer is held: the facade's own snapshot read
     * needs the writer, so held-writer fixtures admit these through the store's real queue instead.
     */
    private suspend fun frozen(store: DurableStore, name: String, position: Long): CollectionCommand {
        val snapshot = store.snapshot()
        return CollectionCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), UUID.randomUUID(),
            CollectionAction.CREATE, 0, System.currentTimeMillis(), name = name, position = position)
    }

    @Test fun aSubmissionFreezesOneExactCreateAndAwaitsItsOwnDurableReceipt() = withCreateStore { fixture ->
        val store = fixture.store
        val id = UUID.randomUUID()
        val operation = UUID.randomUUID()
        val editor = UUID.randomUUID()
        val snapshot = store.snapshot()
        val planned = createTestMeta(store).revision + 1
        val earliest = System.currentTimeMillis()
        val handle = accepted(LibraryCollectionCreate.forTesting(store, "Arcade nights", 3, id, operation, editor))
        val latest = System.currentTimeMillis()
        val request = handle.request
        assertEquals(CollectionCommand(snapshot.generation, snapshot.epoch, operation, id, CollectionAction.CREATE, 0,
            request.committedAtMillis, name = "Arcade nights", position = 3), request)
        assertTrue("one admission timestamp", request.committedAtMillis in earliest..latest)
        val outcome = handle.await()
        assertEquals(durable(request, planned), outcome)
        assertEquals(CollectionCreateState.Finished(outcome), handle.state.value)
        assertEquals(CollectionWrite.Durable(operation, planned, CollectionOutcome.APPLIED), handle.receipt())
        assertEquals(listOf("$id", "Arcade nights", "Arcade nights", "3", "1", "${request.committedAtMillis}"),
            createTestCollectionRaw(store, id))
        assertEquals(planned, createTestMeta(store).revision)
    }

    @Test fun malformedNamesAndPositionsAreRefusedBeforeAnyWrite() = withCreateStore { fixture ->
        val store = fixture.store
        val before = createTestMeta(store).revision
        for ((name, position) in listOf("" to 0L, "   " to 0L, " Padded" to 0L, "Two\nlines" to 0L,
            "x".repeat(257) to 0L, "Fine" to -1L, "Fine" to Long.MAX_VALUE)) {
            assertEquals("$name/$position", CollectionCreateAdmission.Refused(CollectionCreateRefusal.INVALID),
                LibraryCollectionCreate.forTesting(store, name, position))
        }
        assertEquals(before, createTestMeta(store).revision)
        assertEquals(0L, createTestCount(store, "library_collection"))
    }

    @Test fun sameNamesAreSeparateIdentitiesAndAReusedIdentityConflicts() = withCreateStore { fixture ->
        val store = fixture.store
        val start = createTestMeta(store).revision
        val first = accepted(LibraryCollectionCreate.forTesting(store, "Couch", 0))
        assertEquals(durable(first.request, start + 1), first.await())
        val second = accepted(LibraryCollectionCreate.forTesting(store, "Couch", 1))
        assertEquals(durable(second.request, start + 2), second.await())
        assertNotEquals(first.request.collectionId, second.request.collectionId)
        // A new submission is a new operation; it cannot recreate an existing identity.
        val again = accepted(LibraryCollectionCreate.forTesting(store, "Again", 2, first.request.collectionId))
        assertNotEquals(first.request.operationId, again.request.operationId)
        assertEquals(CollectionCreateOutcome.Written(CollectionWrite.Conflict(start + 1)), again.await())
        assertNull(again.receipt())
        assertEquals("Couch", createTestCollectionRaw(store, first.request.collectionId)!![1])
        assertEquals(2L, createTestCount(store, "library_collection"))
    }

    @Test fun theSharedForegroundBoundRefusesTheNextCreateAsBusy() = withCreateStore { fixture ->
        val store = fixture.store
        val start = createTestMeta(store).revision
        val queue = store.collectionEdits()
        val requests = (0 until 129).map { frozen(store, "C$it", it.toLong()) }
        val handles = whileWriterHeld(store) {
            val admitted = requests.take(128).map {
                accepted(LibraryCollectionCreate.admit(queue, it, UUID.randomUUID()))
            }
            assertEquals(CollectionCreateAdmission.Refused(CollectionCreateRefusal.BUSY),
                LibraryCollectionCreate.admit(queue, requests[128], UUID.randomUUID()))
            admitted
        }
        assertNull("the refused create was never written",
            LibraryCollections.forTesting(store).receipt(requests[128]))
        handles.forEachIndexed { index, handle ->
            assertEquals(durable(handle.request, start + 1 + index), handle.await())
        }
        assertEquals(128L, createTestCount(store, "library_collection"))
    }

    @Test fun aCallerCancelledBeforeAdmissionWritesNothing() = withCreateStore { fixture ->
        val store = fixture.store
        val before = createTestMeta(store).revision
        val thrown = supervisorScope {
            val caller = async(Dispatchers.Default) {
                coroutineContext.job.cancel()
                LibraryCollectionCreate.forTesting(store, "Never", 0)
            }
            runCatching { caller.await() }.exceptionOrNull()
        }
        assertTrue("cancellation propagates: $thrown", thrown is CancellationException)
        assertEquals(before, createTestMeta(store).revision)
        assertEquals(0L, createTestCount(store, "library_collection"))
    }

    /** Leaving the screen or abandoning the wait never discards an admitted CREATE (287 MAUI lesson). */
    @Test fun cancellingTheWaiterAfterAdmissionNeverCancelsTheCreate() = withCreateStore { fixture ->
        val store = fixture.store
        val planned = createTestMeta(store).revision + 1
        val queue = store.collectionEdits()
        val request = frozen(store, "Kept", 0)
        val handle = whileWriterHeld(store) {
            coroutineScope {
                val admitted = CompletableDeferred<LibraryCollectionCreateHandle>()
                val waiter = launch(Dispatchers.Default) {
                    val created = accepted(LibraryCollectionCreate.admit(queue, request, UUID.randomUUID()))
                    admitted.complete(created)
                    created.await()
                }
                val created = admitted.await()
                waiter.cancelAndJoin()
                assertEquals("still queued behind the held writer", CollectionCreateState.Pending, created.state.value)
                assertEquals(CollectionCreateAdmission.Refused(CollectionCreateRefusal.INVALID), created.retry())
                created
            }
        }
        assertEquals(durable(handle.request, planned), handle.await())
        assertEquals("Kept", createTestCollectionRaw(store, handle.request.collectionId)!![1])
    }

    @Test fun aLostReplyIsUnknownUntilItsExactReceiptOrIdenticalRetry() = withCreateStore { fixture ->
        val store = fixture.store
        val planned = createTestMeta(store).revision + 1
        createTestFailAt(TransactionStep.AfterCommitBeforeReply, "fixture lost create reply")
        val handle = accepted(LibraryCollectionCreate.forTesting(store, "Uncertain", 4))
        assertEquals(CollectionCreateOutcome.Unknown, handle.await())
        createTestResetProbe()
        val committed = CollectionWrite.Durable(handle.request.operationId, planned, CollectionOutcome.APPLIED)
        // An identical retry is answered from the original receipt without a second write.
        val retried = accepted(handle.retry())
        assertEquals("the identical command", handle.request, retried.request)
        assertEquals(CollectionCreateOutcome.Written(committed), retried.await())
        assertEquals(planned, createTestMeta(store).revision)
        // The original handle stays Unknown until its own receipt is verified, then is Written exactly.
        assertEquals(CollectionCreateState.Finished(CollectionCreateOutcome.Unknown), handle.state.value)
        assertEquals(committed, handle.receipt())
        assertEquals(CollectionCreateState.Finished(CollectionCreateOutcome.Written(committed)), handle.state.value)
        assertEquals(CollectionCreateOutcome.Written(committed), handle.await())
        assertEquals(1L, createTestCount(store, "library_collection"))
    }

    /**
     * A verified receipt settles the handle; the worker's later uncertain reply cannot replace it. The store write is
     * real; only the reply handed back after it commits is withheld and then lost.
     */
    @Test fun aLateUncertainReplyCannotOverwriteAVerifiedReceipt() = withCreateStore { fixture ->
        val store = fixture.store
        val real = LibraryCollections.forTesting(store)
        val committed = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val queue = CollectionEditQueue(store.collectionEdits().scheduler, { request ->
            real.execute(request)
            committed.complete(Unit)
            gate.await()
            throw IllegalStateException("fixture reply lost after commit")
        }, { real.get(it) }, { real.receipt(it) })
        val snapshot = store.snapshot()
        val planned = createTestMeta(store).revision + 1
        val request = CollectionCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), UUID.randomUUID(),
            CollectionAction.CREATE, 0, 9_000, name = "Proven", position = 0)
        val handle = accepted(LibraryCollectionCreate.admit(queue, request, UUID.randomUUID()))
        committed.await()
        assertEquals(CollectionCreateState.Pending, handle.state.value)
        val proven = CollectionWrite.Durable(request.operationId, planned, CollectionOutcome.APPLIED)
        assertEquals(proven, handle.receipt())
        assertEquals(CollectionCreateState.Finished(CollectionCreateOutcome.Written(proven)), handle.state.value)
        gate.complete(Unit)
        withTimeout(30_000) { while (queue.activeCount() != 0) delay(10) }
        assertEquals("the late Unknown did not replace proof",
            CollectionCreateState.Finished(CollectionCreateOutcome.Written(proven)), handle.state.value)
        assertEquals(CollectionCreateOutcome.Written(proven), handle.await())
    }

    /** A reply that does not acknowledge this exact operation is never reported as created. */
    @Test fun aMalformedAcknowledgmentIsNeverCreated() = withCreateStore { fixture ->
        val store = fixture.store
        val real = LibraryCollections.forTesting(store)
        val queue = CollectionEditQueue(store.collectionEdits().scheduler, { request ->
            val reply = real.execute(request)
            if (reply is CollectionWrite.Durable) reply.copy(operationId = UUID.randomUUID()) else reply
        }, { real.get(it) }, { real.receipt(it) })
        val snapshot = store.snapshot()
        val planned = createTestMeta(store).revision + 1
        val request = CollectionCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), UUID.randomUUID(),
            CollectionAction.CREATE, 0, 9_000, name = "Mislabelled", position = 0)
        val handle = accepted(LibraryCollectionCreate.admit(queue, request, UUID.randomUUID()))
        assertEquals(CollectionCreateOutcome.Unknown, handle.await())
        assertEquals("only the true receipt settles it",
            CollectionWrite.Durable(request.operationId, planned, CollectionOutcome.APPLIED), handle.receipt())
        assertEquals(durable(request, planned), handle.await())
    }

    @Test fun aClosedStoreRefusesCreationAsClosed() = withCreateStore { fixture ->
        val store = fixture.store
        store.close()
        assertEquals(CollectionCreateAdmission.Refused(CollectionCreateRefusal.CLOSED),
            LibraryCollectionCreate.forTesting(store, "After close", 0))
    }
}

private suspend fun createTestMeta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

private suspend fun createTestCount(store: DurableStore, table: String): Long = store.assetTransaction {
    usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
}

/** Identity, name, draft, position, active and creation time of one collection row, as SQL holds them, or null. */
private suspend fun createTestCollectionRaw(store: DurableStore, id: UUID): List<String?>? = store.assetTransaction {
    usePrepared("SELECT collectionId,name,draftName,position,active,createdAtMillis FROM library_collection " +
        "WHERE collectionId=?") { s ->
        s.bindText(1, "$id")
        if (!s.step()) null else (0 until 6).map { if (s.isNull(it)) null else s.getText(it) }
    }
}

/** Throws [message] at [step] once, through the store's own transaction probe. */
private fun createTestFailAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
}
