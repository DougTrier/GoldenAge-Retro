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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-store fixtures for [LibraryCollectionEditor] (baseline 287, C1/C2/C3/C4; INV-08/89–96/332):
 * - Independent NAME/ORDER/ACTIVE field revisions and dependency chains.
 * - Late completion updating durable base without altering newer desired intents.
 * - Invalid bounded drafts retained durably as raw drafts without renaming durable collection.
 * - No active StateFlow collector required for persistence.
 * - Close refuses new calls while accepted queue work completes durably.
 * - Canceled admission leaves editor state completely unchanged.
 * - Real lost reply injected via TransactionProbe enables exact retry and reconciliation.
 * - Refresh reads metadata without acknowledging unconfirmed commands.
 * - Failed predecessor prevents execution and refuses child retry/reconciliation without inferred commands.
 * - Stale earlier callback after refresh does not reduce observed durable revision.
 * - Refresh rejects same-generation wrong collection UUID.
 * - Publication headroom reserves in-flight callback emissions with monotonic numbering.
 * - Inactive collection refuses edits and explicit restore reenables them.
 * - Bounds validations for reposition and oversized name drafts.
 *
 * Uses real disposable databases on the store-owned foreground scheduler and SQLite tables.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionEditorTest {

    @After
    fun colEditorResetProbe() {
        TransactionProbe.onStep = { _, _ -> }
        TransactionProbe.onFailure = {}
    }

    private fun withColEditorStore(block: suspend CoroutineScope.(DurableStore) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "persistence-test-col-editor-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, dbName)
        try {
            block(store)
        } finally {
            store.close()
            deleteTestDatabase(context, dbName)
        }
    }

    private suspend fun colEditorCreate(
        store: DurableStore,
        name: String = "Arcade Favorites",
        position: Long = 0L,
        id: UUID = UUID.randomUUID(),
        atMillis: Long = 10_000L
    ): Pair<UUID, LibraryCollectionView> {
        val collections = LibraryCollections.forTesting(store)
        val snap = store.snapshot()
        val command = CollectionCommand(
            generation = snap.generation,
            epoch = snap.epoch,
            operationId = UUID.randomUUID(),
            collectionId = id,
            action = CollectionAction.CREATE,
            expectedRevision = 0L,
            committedAtMillis = atMillis,
            name = name,
            position = position
        )
        val result = collections.execute(command)
        assertTrue("Create must succeed, got $result", result is CollectionWrite.Durable)
        val read = collections.get(id)
        assertTrue("Read must be Ready, got $read", read is CollectionOneRead.Ready)
        return id to (read as CollectionOneRead.Ready).view
    }

    private suspend fun colEditorOpen(
        store: DurableStore,
        initial: LibraryCollectionView,
        editorId: UUID = UUID.randomUUID(),
        now: () -> Long = { 20_000L }
    ): LibraryCollectionEditor {
        val queue = store.collectionEdits()
        return LibraryCollectionEditor(queue, initial, editorId, now)
    }

    private fun colEditorSetPublication(editor: LibraryCollectionEditor, value: Long) {
        val field = LibraryCollectionEditor::class.java.getDeclaredField("publication")
        field.isAccessible = true
        field.setLong(editor, value)
    }

    private suspend fun LibraryCollectionEditor.awaitNameStatus(
        status: CollectionEditorStatus,
        timeoutMs: Long = 5_000L
    ): CollectionNameView = withTimeout(timeoutMs) {
        state.map { it.name }.first { it.status == status }
    }

    private suspend fun LibraryCollectionEditor.awaitPositionStatus(
        status: CollectionEditorStatus,
        timeoutMs: Long = 5_000L
    ): CollectionPositionView = withTimeout(timeoutMs) {
        state.map { it.position }.first { it.status == status }
    }

    private suspend fun LibraryCollectionEditor.awaitActiveStatus(
        status: CollectionEditorStatus,
        timeoutMs: Long = 5_000L
    ): CollectionActiveView = withTimeout(timeoutMs) {
        state.map { it.active }.first { it.status == status }
    }

    @Test
    fun threeFieldsMaintainIndependentRevisionsAndDependencyChains() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Shmups", 1L)
        val editor = colEditorOpen(store, initial)

        // Initial assertions
        assertEquals("Shmups", editor.state.value.name.desired)
        assertEquals("Shmups", editor.state.value.name.durableName)
        assertEquals(1L, editor.state.value.name.nameRevision)
        assertEquals(1L, editor.state.value.position.desired)
        assertEquals(1L, editor.state.value.position.durable)
        assertEquals(1L, editor.state.value.position.revision)
        assertTrue(editor.state.value.active.desired)
        assertTrue(editor.state.value.active.durable)
        assertEquals(1L, editor.state.value.active.revision)

        // Edit ORDER
        val posEdit = editor.reposition(5L)
        assertEquals(CollectionEditorEdit.Accepted, posEdit)
        val posView = editor.awaitPositionStatus(CollectionEditorStatus.KEPT)
        assertEquals(5L, posView.desired)
        assertEquals(5L, posView.durable)
        assertTrue(posView.revision > 1L)
        // Other fields remain unaffected
        assertEquals("Shmups", editor.state.value.name.desired)
        assertEquals(1L, editor.state.value.name.nameRevision)
        assertEquals(1L, editor.state.value.active.revision)

        // Edit ACTIVE to false
        val actEdit = editor.setActive(false)
        assertEquals(CollectionEditorEdit.Accepted, actEdit)
        val actView = editor.awaitActiveStatus(CollectionEditorStatus.KEPT)
        assertFalse(actView.desired)
        assertFalse(actView.durable)
        assertTrue(actView.revision > 1L)
        // ORDER and NAME unaffected
        assertEquals(5L, editor.state.value.position.durable)
        assertEquals(1L, editor.state.value.name.nameRevision)

        // Restore ACTIVE so that NAME edits are admitted by store
        val restoreEdit = editor.setActive(true)
        assertEquals(CollectionEditorEdit.Accepted, restoreEdit)
        val restoredView = editor.awaitActiveStatus(CollectionEditorStatus.KEPT)
        assertTrue(restoredView.desired)
        assertTrue(restoredView.durable)

        // Edit NAME
        val nameEdit = editor.rename("Danmaku Classics")
        assertEquals(CollectionEditorEdit.Accepted, nameEdit)
        val nameView = editor.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("Danmaku Classics", nameView.desired)
        assertEquals("Danmaku Classics", nameView.durableName)
        assertTrue(nameView.nameRevision > 1L)

        // Verify in real store
        val collections = LibraryCollections.forTesting(store)
        val read = collections.get(id) as CollectionOneRead.Ready
        assertEquals("Danmaku Classics", read.view.name)
        assertEquals(5L, read.view.position)
        assertTrue(read.view.active)
    }

    @Test
    fun lateCompletionUpdatesDurableBaseWithoutOverwritingNewerDesiredIntent() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Initial", 0L)
        val editor = colEditorOpen(store, initial)

        store.holdWriterForTesting()
        try {
            val firstEdit = editor.rename("First Queued")
            assertEquals(CollectionEditorEdit.Accepted, firstEdit)
            assertEquals("First Queued", editor.state.value.name.desired)
            assertEquals(CollectionEditorStatus.PENDING, editor.state.value.name.status)

            val secondEdit = editor.rename("Second Queued")
            assertEquals(CollectionEditorEdit.Accepted, secondEdit)
            assertEquals("Second Queued", editor.state.value.name.desired)
            assertEquals(CollectionEditorStatus.PENDING, editor.state.value.name.status)
        } finally {
            store.releaseWriterForTesting()
        }

        val nameView = editor.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("Second Queued", nameView.desired)
        assertEquals("Second Queued", nameView.durableName)
        assertEquals(CollectionEditorStatus.KEPT, nameView.status)
        assertNull(nameView.failure)

        val read = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        assertEquals("Second Queued", read.name)
    }

    @Test
    fun invalidBoundedDraftIsRetainedAsRawDraftWithoutRenamingDurableCollection() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Valid Title", 2L)
        val editor = colEditorOpen(store, initial)

        // Bounded raw but invalid durable name (whitespace-only)
        val draftEdit = editor.rename("   ")
        assertEquals(CollectionEditorEdit.Accepted, draftEdit)

        val viewAfterDraft = editor.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("   ", viewAfterDraft.desired)
        assertEquals("   ", viewAfterDraft.durableDraft)
        assertEquals("Valid Title", viewAfterDraft.durableName)
        assertTrue(viewAfterDraft.draftRevision > 1L)
        assertEquals(1L, viewAfterDraft.nameRevision)
        assertEquals(CollectionEditorStatus.KEPT, viewAfterDraft.status)
        assertNull(viewAfterDraft.failure)

        // Check raw store
        val readRaw = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        assertEquals("   ", readRaw.draftName)
        assertEquals("Valid Title", readRaw.name)

        // Reopening editor preserves draftName as desired and valid name as durableName
        val editor2 = colEditorOpen(store, readRaw)
        assertEquals("   ", editor2.state.value.name.desired)
        assertEquals("   ", editor2.state.value.name.durableDraft)
        assertEquals("Valid Title", editor2.state.value.name.durableName)

        // Subsequent valid edit uses draftRevision and renames both
        val validEdit = editor2.rename("Valid Replacement")
        assertEquals(CollectionEditorEdit.Accepted, validEdit)
        val viewReplaced = editor2.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("Valid Replacement", viewReplaced.desired)
        assertEquals("Valid Replacement", viewReplaced.durableDraft)
        assertEquals("Valid Replacement", viewReplaced.durableName)
        assertEquals(viewReplaced.draftRevision, viewReplaced.nameRevision)
    }

    @Test
    fun editsCommitDurableWithoutRequiringActiveStateFlowCollector() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "No Collector", 0L)
        val editor = colEditorOpen(store, initial)

        val edit = editor.reposition(99L)
        assertEquals(CollectionEditorEdit.Accepted, edit)
        val view = editor.awaitPositionStatus(CollectionEditorStatus.KEPT)
        assertEquals(99L, view.durable)

        val read = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        assertEquals(99L, read.position)
    }

    @Test
    fun closeRefusesNewCallsButAcceptedQueueWritesCompleteDurably() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Before Close", 0L)
        val editor = colEditorOpen(store, initial)

        store.holdWriterForTesting()
        try {
            val edit = editor.rename("Committed While Closed")
            assertEquals(CollectionEditorEdit.Accepted, edit)
            editor.close()

            assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.rename("Refused"))
            assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.reposition(5L))
            assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.setActive(false))
            assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.CLOSED), editor.retry(CollectionAction.NAME))
            assertEquals(CollectionEditorUnavailable.CLOSED, editor.refresh())
        } finally {
            store.releaseWriterForTesting()
        }

        // Bounded completion polling on real store read replaces activeCount loop
        val collections = LibraryCollections.forTesting(store)
        val deadline = System.currentTimeMillis() + 5000L
        var nameCommitted = false
        while (System.currentTimeMillis() < deadline) {
            val read = collections.get(id)
            if (read is CollectionOneRead.Ready && read.view.name == "Committed While Closed") {
                nameCommitted = true
                break
            }
            kotlinx.coroutines.yield()
        }
        assertTrue("Accepted write must commit durably after close", nameCommitted)
    }

    /**
     * A closed editor answers refresh without reading, so it never waits on the store's writer (INV-413). Found
     * 2026-10-10: refresh read first, its read waited for the writer the test above holds, and the nightly hung;
     * `publicationHeadroomReservesInFlightWorkAndCollectorObservesMonotonicHead` hung the same way on API 37.
     */
    @Test
    fun aClosedEditorRefreshesClosedWithoutWaitingForTheWriter() = withColEditorStore { store ->
        val (_, initial) = colEditorCreate(store, "Closed Refresh", 0L)
        val editor = colEditorOpen(store, initial)
        editor.close()

        store.holdWriterForTesting()
        try {
            // The store's wait is not cancellable, so the bound is on awaiting the answer, not on the call itself.
            val answer = async(Dispatchers.Default) { editor.refresh() }
            assertEquals("a closed editor answers without waiting for the writer", CollectionEditorUnavailable.CLOSED,
                withTimeoutOrNull(5_000L) { answer.await() })
        } finally {
            store.releaseWriterForTesting()
        }
    }

    @Test
    fun canceledAdmissionLeavesEditorStateUnchanged() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Unchanged Title", 0L)
        val initialRealView = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view

        var callerJobToCancel: kotlinx.coroutines.Job? = null
        val editor = colEditorOpen(store, initial, now = {
            callerJobToCancel?.cancel()
            System.currentTimeMillis()
        })
        val initialEditorState = editor.state.value

        // Cancel-at-entry caller case
        val entryJob = launch(start = CoroutineStart.UNDISPATCHED) {
            cancel()
            editor.rename("Should Not Take Entry")
        }
        entryJob.join()
        assertTrue(entryJob.isCancelled)

        // Rename during construction
        val nameJob = launch(start = CoroutineStart.UNDISPATCHED) {
            callerJobToCancel = coroutineContext[kotlinx.coroutines.Job]
            try {
                editor.rename("Should Not Take Name")
            } catch (e: CancellationException) {
                throw e
            }
        }
        nameJob.join()
        assertTrue(nameJob.isCancelled)

        // Reposition during construction
        val orderJob = launch(start = CoroutineStart.UNDISPATCHED) {
            callerJobToCancel = coroutineContext[kotlinx.coroutines.Job]
            try {
                editor.reposition(5L)
            } catch (e: CancellationException) {
                throw e
            }
        }
        orderJob.join()
        assertTrue(orderJob.isCancelled)

        // SetActive during construction
        val activeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            callerJobToCancel = coroutineContext[kotlinx.coroutines.Job]
            try {
                editor.setActive(false)
            } catch (e: CancellationException) {
                throw e
            }
        }
        activeJob.join()
        assertTrue(activeJob.isCancelled)

        // Editor state is completely untouched
        val finalState = editor.state.value
        assertEquals(initialEditorState, finalState)

        assertEquals("Unchanged Title", finalState.name.desired)
        assertEquals("Unchanged Title", finalState.name.durableName)
        assertEquals(CollectionEditorStatus.KEPT, finalState.name.status)
        assertNull(finalState.name.failure)

        assertEquals(0L, finalState.position.desired)
        assertEquals(0L, finalState.position.durable)

        assertTrue(finalState.active.desired)
        assertTrue(finalState.active.durable)

        // No publication advanced. The editor opens at publication 1 (its first run, 2026-10-10, showed 0 was wrong).
        assertEquals(initialEditorState.publication, finalState.publication)

        val read = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        assertEquals(initialRealView, read)
        assertEquals("Unchanged Title", read.name)
        assertEquals(0L, read.position)
        assertTrue(read.active)
    }

    @Test
    fun realLostReplyInjectedThroughProbeEnablesExactRetry() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Before Lost Reply", 0L)
        val editor = colEditorOpen(store, initial)

        // Inject lost reply after commit
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.AfterCommitBeforeReply && armed.compareAndSet(true, false)) {
                error("Lost reply simulation")
            }
        }

        val edit = editor.rename("Lost Reply Name")
        assertEquals(CollectionEditorEdit.Accepted, edit)

        val failedView = editor.awaitNameStatus(CollectionEditorStatus.FAILED)
        assertEquals(CollectionEditorFailure.UNKNOWN, failedView.failure)
        assertEquals("Lost Reply Name", failedView.desired)

        // Reset probe to allow retry to finish
        TransactionProbe.onStep = { _, _ -> }

        // Explicit retry uses exact attempted command
        val retried = editor.retry(CollectionAction.NAME)
        assertEquals(CollectionEditorEdit.Accepted, retried)

        val keptView = editor.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("Lost Reply Name", keptView.desired)
        assertEquals("Lost Reply Name", keptView.durableName)
        assertNull(keptView.failure)

        val read = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
        assertEquals("Lost Reply Name", read.name)
        // Check exactly one revision advance from retry, first didn't commit fully or did commit but retry matched
        assertEquals(2L, read.nameRevision)
    }

    @Test
    fun refreshWithoutReceiptNeverAcknowledgesUnconfirmedCommand() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Pre-Refresh", 0L)
        val editor = colEditorOpen(store, initial)

        // Inject lost reply
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.AfterCommitBeforeReply && armed.compareAndSet(true, false)) {
                error("Lost reply simulation")
            }
        }

        val edit = editor.rename("Unconfirmed Command")
        assertEquals(CollectionEditorEdit.Accepted, edit)
        editor.awaitNameStatus(CollectionEditorStatus.FAILED)

        // Reset probe
        TransactionProbe.onStep = { _, _ -> }

        // Refresh observes the database metadata
        val refreshResult = editor.refresh()
        assertNull(refreshResult)

        // Refresh updated durable base, but the unconfirmed command remains FAILED
        assertEquals("Unconfirmed Command", editor.state.value.name.desired)
        assertEquals(CollectionEditorStatus.FAILED, editor.state.value.name.status)

        // Reconcile finds the exact matching receipt and acknowledges it to KEPT
        val reconcileResult = editor.reconcile(CollectionAction.NAME)
        assertEquals(CollectionEditorEdit.Accepted, reconcileResult)
        assertEquals(CollectionEditorStatus.KEPT, editor.state.value.name.status)
        assertEquals("Unconfirmed Command", editor.state.value.name.durableName)
    }

    @Test
    fun failedPredecessorDoesNotExecuteOrAllowInferredChildRetry() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Chain Test", 0L)
        val editor = colEditorOpen(store, initial)

        // Hold writer, enqueue parent NAME edit and child NAME edit (child depends on parent via After condition)
        store.holdWriterForTesting()
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.AfterCommitBeforeReply && armed.compareAndSet(true, false)) {
                error("Lost reply on parent")
            }
        }

        try {
            val parentEdit = editor.rename("Parent Name")
            assertEquals(CollectionEditorEdit.Accepted, parentEdit)

            val childEdit = editor.rename("Child Name")
            assertEquals(CollectionEditorEdit.Accepted, childEdit)
        } finally {
            store.releaseWriterForTesting()
        }

        // Await child's DEPENDENCY failure because parent threw lost reply exception in queue
        val childFailedView = editor.awaitNameStatus(CollectionEditorStatus.FAILED)
        assertEquals(CollectionEditorFailure.DEPENDENCY, childFailedView.failure)
        assertEquals("Child Name", childFailedView.desired)

        // Reset probe
        TransactionProbe.onStep = { _, _ -> }

        // Both retry(NAME) and reconcile(NAME) refuse with INVALID because After child has no executed command
        assertEquals(
            CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID),
            editor.retry(CollectionAction.NAME)
        )
        assertEquals(
            CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID),
            editor.reconcile(CollectionAction.NAME)
        )

        // Verify DB: parent committed durably (1 advance), but no child row/receipt exists
        val collections = LibraryCollections.forTesting(store)
        val read = (collections.get(id) as CollectionOneRead.Ready).view
        assertEquals("Parent Name", read.name)
        assertNotEquals("Child Name", read.name)
        assertEquals(2L, read.nameRevision)

        // Refresh updates parent durable proof into editor, but does not revive child
        assertNull(editor.refresh())
        assertEquals("Child Name", editor.state.value.name.desired)
        assertEquals(CollectionEditorStatus.FAILED, editor.state.value.name.status)
        assertEquals(CollectionEditorFailure.DEPENDENCY, editor.state.value.name.failure)
        assertEquals("Parent Name", editor.state.value.name.durableName)

        // Retry and reconcile still refuse
        assertEquals(
            CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID),
            editor.retry(CollectionAction.NAME)
        )
        assertEquals(
            CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID),
            editor.reconcile(CollectionAction.NAME)
        )
    }

    @Test
    fun staleCallbackAfterRefreshDoesNotReduceDurableRevision() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Stale Test", 10L)
        val realCollections = LibraryCollections.forTesting(store)
        val realQueue = store.collectionEdits()

        val gate = CompletableDeferred<Unit>()
        var firstCommand: CollectionCommand? = null
        // Wrap queue commit around real collection transaction, delaying callback delivery via gate
        val wrappedQueue = CollectionEditQueue(
            scheduler = realQueue.scheduler,
            commit = { cmd ->
                firstCommand = cmd
                val write = realCollections.execute(cmd)
                gate.await()
                write
            },
            reader = { colId -> realCollections.get(colId) },
            receipts = { cmd -> realCollections.receipt(cmd) }
        )

        val editor = LibraryCollectionEditor(wrappedQueue, initial)

        try {
            // Enqueue reposition(5L); commits in real DB but callback waits on gate
            val edit = editor.reposition(5L)
            assertEquals(CollectionEditorEdit.Accepted, edit)
            assertEquals(5L, editor.state.value.position.desired)
            assertEquals(CollectionEditorStatus.PENDING, editor.state.value.position.status)

            // Await real write commitment in DB
            val deadline = System.currentTimeMillis() + 5000L
            var firstCommitted = false
            while (System.currentTimeMillis() < deadline) {
                val read = realCollections.get(id)
                if (read is CollectionOneRead.Ready && read.view.position == 5L) {
                    firstCommitted = true
                    break
                }
                kotlinx.coroutines.yield()
            }
            assertTrue("First write must commit in DB before gate release", firstCommitted)

            // Perform a later REAL write directly on real collections with higher position (99L) and revision
            val snap = store.snapshot()
            val higherCmd = CollectionCommand(
                generation = snap.generation,
                epoch = snap.epoch,
                operationId = UUID.randomUUID(),
                collectionId = id,
                action = CollectionAction.ORDER,
                expectedRevision = 2L,
                committedAtMillis = 25_000L,
                position = 99L
            )
            val higherResult = realCollections.execute(higherCmd) as CollectionWrite.Durable
            assertEquals(3L, higherResult.revision)

            // Refresh observes the higher revision (99L) into the editor
            assertNull(editor.refresh())
            assertEquals(99L, editor.state.value.position.durable)
            assertEquals(3L, editor.state.value.position.revision)

            val initialPublication = editor.state.value.publication
            // Release the earlier callback
            gate.complete(Unit)

            // Wait for callback to finish using bounded StateFlow predicate
            withTimeout(5000L) {
                editor.state.first { view ->
                    view.publication > initialPublication && view.position.status != CollectionEditorStatus.PENDING
                }
            }

            // Independently assert monotonic durable base and latest intent are preserved
            assertEquals(5L, editor.state.value.position.desired)
            assertEquals(99L, editor.state.value.position.durable)
            assertEquals(3L, editor.state.value.position.revision)
            assertEquals(CollectionEditorStatus.FAILED, editor.state.value.position.status)

            // Record and assert actual first and later receipt revisions
            val firstReceipt = realCollections.receipt(firstCommand!!)
            assertEquals(2L, firstReceipt?.revision)
            val laterReceipt = realCollections.receipt(higherCmd)
            assertEquals(3L, laterReceipt?.revision)
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun refreshRejectsSameGenerationWrongCollection() = withColEditorStore { store ->
        val (idA, initialA) = colEditorCreate(store, "Collection A", 0L)
        val (idB, initialB) = colEditorCreate(store, "Collection B", 1L)
        val realCollections = LibraryCollections.forTesting(store)
        val realQueue = store.collectionEdits()

        // Wrap real queue reader to return an actual different collection view under same generation/epoch
        val wrappedQueue = CollectionEditQueue(
            scheduler = realQueue.scheduler,
            commit = { cmd -> realCollections.execute(cmd) },
            reader = { _ -> realCollections.get(idB) },
            receipts = { cmd -> realCollections.receipt(cmd) }
        )

        val editor = LibraryCollectionEditor(wrappedQueue, initialA)

        // Refresh detects wrong collection ID under same generation/epoch and returns CHANGED
        val result = editor.refresh()
        assertEquals(CollectionEditorUnavailable.CHANGED, result)

        // Assert no mutation occurred to editor state
        assertEquals("Collection A", editor.state.value.name.desired)
        assertEquals("Collection A", editor.state.value.name.durableName)
        assertEquals(initialA.draftRevision, editor.state.value.name.draftRevision)
        assertEquals(initialA.position, editor.state.value.position.desired)
        assertEquals(initialA.position, editor.state.value.position.durable)
        assertEquals(initialA.orderRevision, editor.state.value.position.revision)
        assertEquals(initialA.active, editor.state.value.active.desired)
        assertEquals(initialA.active, editor.state.value.active.durable)
        assertEquals(initialA.activeRevision, editor.state.value.active.revision)
    }

    @Test
    fun publicationHeadroomReservesInFlightWorkAndCollectorObservesMonotonicHead() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Pub Test", 0L)
        val editor = colEditorOpen(store, initial)

        colEditorSetPublication(editor, Long.MAX_VALUE - 4L)

        val observedPublications = mutableListOf<Long>()
        val observedStatuses = mutableListOf<CollectionEditorStatus>()

        val pendingObserved = CompletableDeferred<Unit>()
        val keptObserved = CompletableDeferred<Unit>()

        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            editor.state.collect { view ->
                observedPublications.add(view.publication)
                observedStatuses.add(view.position.status)
                if (view.position.status == CollectionEditorStatus.PENDING) {
                    pendingObserved.complete(Unit)
                }
                if (view.position.status == CollectionEditorStatus.KEPT && view.publication == Long.MAX_VALUE) {
                    keptObserved.complete(Unit)
                }
            }
        }

        try {
            store.holdWriterForTesting()
            try {
                val edit1 = editor.reposition(10L)
                assertEquals(CollectionEditorEdit.Accepted, edit1)
                assertEquals(10L, editor.state.value.position.desired)
                assertEquals(CollectionEditorStatus.PENDING, editor.state.value.position.status)

                val edit2 = editor.reposition(20L)
                assertEquals(CollectionEditorEdit.Accepted, edit2)
                assertEquals(20L, editor.state.value.position.desired)
                assertEquals(CollectionEditorStatus.PENDING, editor.state.value.position.status)

                val postSecondView = editor.state.value

                val edit3 = editor.reposition(30L)
                assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), edit3)
                assertEquals(postSecondView, editor.state.value)

                val refreshResult = editor.refresh()
                assertEquals(CollectionEditorUnavailable.STORAGE, refreshResult)
                assertEquals(postSecondView, editor.state.value)

                val reconcileResult = editor.reconcile(CollectionAction.ORDER)
                assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), reconcileResult)
                assertEquals(postSecondView, editor.state.value)

                val invalidPosResult = editor.reposition(-1L)
                assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), invalidPosResult)
                assertEquals(postSecondView, editor.state.value)

                // Wait until collector observed PENDING before releasing writer
                withTimeout(5000L) {
                    pendingObserved.await()
                }
            } finally {
                store.releaseWriterForTesting()
            }

            // Wait until collector observed final KEPT / Max Publication
            withTimeout(5000L) {
                keptObserved.await()
            }

            // Assertions
            val finalState = editor.state.value
            assertEquals(20L, finalState.position.desired)
            assertEquals(20L, finalState.position.durable)
            assertEquals(CollectionEditorStatus.KEPT, finalState.position.status)
            assertEquals(Long.MAX_VALUE, finalState.publication)

            assertTrue(observedPublications.isNotEmpty())
            for (i in 1 until observedPublications.size) {
                assertTrue(observedPublications[i] > observedPublications[i - 1])
            }

            assertTrue(observedStatuses.contains(CollectionEditorStatus.PENDING))
            assertEquals(CollectionEditorStatus.KEPT, observedStatuses.last())

            // Next explicit input refused with no view mutation
            val finalRefusal = editor.reposition(40L)
            assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.REVISION_EXHAUSTED), finalRefusal)
            val immutableState = editor.state.value
            assertEquals(finalState, immutableState)

            // Add actual real DB orderRevision==3 and position20 for the two admitted writes
            val read = (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view
            assertEquals(3L, read.orderRevision)
            assertEquals(20L, read.position)
        } finally {
            collectorJob.cancel()
            withTimeout(5000L) {
                collectorJob.join()
            }
        }
    }

    @Test
    fun inactiveCollectionRefusesEditsAndExplicitRestoreReenablesThem() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Activity Cycle", 1L)
        val collections = LibraryCollections.forTesting(store)

        // Deactivate collection in store
        val snap = store.snapshot()
        val deactCmd = CollectionCommand(
            generation = snap.generation,
            epoch = snap.epoch,
            operationId = UUID.randomUUID(),
            collectionId = id,
            action = CollectionAction.ACTIVE,
            expectedRevision = initial.activeRevision,
            committedAtMillis = 15_000L,
            active = false
        )
        val deactResult = collections.execute(deactCmd)
        assertTrue(deactResult is CollectionWrite.Durable)

        val inactiveView = (collections.get(id) as CollectionOneRead.Ready).view
        assertFalse(inactiveView.active)

        // Open editor on inactive collection
        val editor = colEditorOpen(store, inactiveView)
        assertFalse(editor.state.value.active.desired)
        assertFalse(editor.state.value.active.durable)

        // Rename is refused by store with Inactive
        editor.rename("Should Refuse")
        val failedView = editor.awaitNameStatus(CollectionEditorStatus.FAILED)
        assertEquals(CollectionEditorFailure.INACTIVE, failedView.failure)

        // Explicit restore via setActive(true)
        val restore = editor.setActive(true)
        assertEquals(CollectionEditorEdit.Accepted, restore)
        editor.awaitActiveStatus(CollectionEditorStatus.KEPT)
        assertTrue(editor.state.value.active.desired)
        assertTrue(editor.state.value.active.durable)

        // Now rename succeeds
        val rename = editor.rename("Active Again")
        assertEquals(CollectionEditorEdit.Accepted, rename)
        val keptView = editor.awaitNameStatus(CollectionEditorStatus.KEPT)
        assertEquals("Active Again", keptView.desired)
        assertEquals("Active Again", keptView.durableName)
        assertEquals(CollectionEditorStatus.KEPT, keptView.status)
        assertNull(keptView.failure)
    }

    @Test
    fun repositionValidatesPositionBounds() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Bounds Test", 0L)
        val editor = colEditorOpen(store, initial)

        // Negative position is refused INVALID
        val negEdit = editor.reposition(-1L)
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID), negEdit)
        assertEquals(-1L, editor.state.value.position.desired)
        assertEquals(CollectionEditorStatus.FAILED, editor.state.value.position.status)
        assertEquals(CollectionEditorFailure.INVALID, editor.state.value.position.failure)

        // Position exceeding MAX_POSITION is refused INVALID
        val overEdit = editor.reposition(Long.MAX_VALUE)
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID), overEdit)
        assertEquals(CollectionEditorStatus.FAILED, editor.state.value.position.status)
        assertEquals(CollectionEditorFailure.INVALID, editor.state.value.position.failure)

        // Valid position succeeds
        val validEdit = editor.reposition(10L)
        assertEquals(CollectionEditorEdit.Accepted, validEdit)
        val keptView = editor.awaitPositionStatus(CollectionEditorStatus.KEPT)
        assertEquals(10L, keptView.desired)
        assertEquals(10L, keptView.durable)
    }

    @Test
    fun oversizedNameDraftRefusedWithoutHoldingUnboundedDesired() = withColEditorStore { store ->
        val (id, initial) = colEditorCreate(store, "Bounded Test", 0L)
        val editor = colEditorOpen(store, initial)

        val oversized = "A".repeat(300) // exceeds 256 code points limit
        val edit = editor.rename(oversized)
        assertEquals(CollectionEditorEdit.Refused(CollectionEditorFailure.INVALID), edit)

        // Crucial C1 fix: desired is NOT updated to the unbounded input!
        assertEquals("Bounded Test", editor.state.value.name.desired)
        assertEquals(CollectionEditorStatus.KEPT, editor.state.value.name.status)
    }
}
