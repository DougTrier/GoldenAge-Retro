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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PresetQueueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var initial: StoreSnapshot
    private val origin = UUID.randomUUID()
    private val key = SettingKey.ManualFollow
    private val auxiliary = mutableListOf<EditQueue>()
    @Before fun setup() = runBlocking {
        name = "persistence-test-preset-queue-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); initial = store.snapshot()
    }
    @After fun cleanup() = runBlocking {
        auxiliary.forEach { it.close() }; store.close(); deleteTestDatabase(context, name)
    }
    private fun <C, R> ticket(admission: CommandAdmission<C, R>): CommandTicket<C, R> = when (admission) {
        is CommandAdmission.Accepted -> admission.ticket
        is CommandAdmission.Rejected -> error("Rejected: ${admission.reason}")
    }
    private fun edit(expected: RevisionCondition = RevisionCondition.At(0),
        selected: SettingKey = key, from: UUID = origin) = EditPlan(initial.generation, initial.epoch,
        UUID.randomUUID(), from, selected.owner, listOf(PlannedField(selected, expected, true)))
    private suspend fun create(): PresetCommand {
        val s = store.snapshot(); val id = UUID.randomUUID()
        return PresetCommand(s.generation, s.epoch, id, id, PresetAction.Create, 0, "My setup",
            listOf(PresetFieldExpectation(key, s.fields.getValue(key).revision)))
    }
    private suspend fun named(): NamedPreset {
        val command = create(); assertTrue(store.changePreset(command) is PresetResult.Durable)
        return requireNotNull(store.namedPreset(command.presetId))
    }
    private suspend fun preview(p: NamedPreset): ApplyPresetCommand {
        val s = store.snapshot()
        return ApplyPresetCommand(s.generation, s.epoch, UUID.randomUUID(), p.id, p.revision, p.current.id,
            p.current.fields.keys.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) })
    }
    private suspend fun inverse(target: UUID): ScopedUndoCommand {
        val s = store.snapshot(); val entry = store.undoHistory().single { it.operationId == target }
        return ScopedUndoCommand(s.generation, s.epoch, UUID.randomUUID(), target, entry.revision, entry.fields.toList())
    }
    private fun queue(
        commit: suspend (EditCommand) -> EditResult = store::edit,
        read: suspend () -> StoreSnapshot = store::snapshot,
        named: suspend (PresetCommand) -> PresetResult = store::changePreset,
        apply: suspend (ApplyPresetCommand) -> EditResult = store::applyPreset,
        undo: suspend (ScopedUndoCommand) -> EditResult = store::scopedUndo,
    ): EditQueue = EditQueue(initial, commit, read, named, apply, undo, store::storeDraft, store::finishDraft).also { auxiliary += it }

    @Test fun allCommandTypesExecuteInOneFifoAndUpdateSharedObservation() = runBlocking {
        withTimeout(10_000) {
            val p = named(); initial = store.snapshot(); val command = preview(p)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = queue(commit = { entered.complete(Unit); release.await(); store.edit(it) })
            try {
                val first = (q.submit(edit(selected = SettingKey.UiSound)) as EditAdmission.Accepted).ticket
                entered.await()
                val applied = ticket(q.submit(command, origin))
                val rename = PresetCommand(initial.generation, initial.epoch, UUID.randomUUID(), p.id,
                    PresetAction.Rename, p.revision, "Renamed")
                val renamed = ticket(q.submit(rename, origin))
                val undo = ScopedUndoCommand(initial.generation, initial.epoch, UUID.randomUUID(), command.operationId,
                    initial.revision + 2, listOf(key))
                val undone = ticket(q.submit(undo, origin))
                val last = (q.submit(edit(RevisionCondition.After(undone))) as EditAdmission.Accepted).ticket
                release.complete(Unit)
                assertEquals(initial.revision + 1, (first.await().result as EditResult.Durable).revision)
                assertEquals(initial.revision + 2, (applied.await().result as EditResult.Durable).revision)
                assertEquals(initial.revision + 3, (renamed.await().result as PresetResult.Durable).revision)
                assertEquals(initial.revision + 4, (undone.await().result as EditResult.Durable).revision)
                assertEquals(initial.revision + 5, (last.await().result as EditResult.Durable).revision)
                assertEquals(store.snapshot(), q.current.value.snapshot); assertFalse(q.current.value.refreshFailed)
                assertEquals(FieldValue.BooleanValue(true), q.current.value.snapshot.fields.getValue(key).value)
                assertEquals("Renamed", store.namedPreset(p.id)!!.name)
            } finally { release.complete(Unit) }
        }
    }

    @Test fun aggregateCapacityCountsAllTypesAndCloseDrainsThem() = runBlocking {
        withTimeout(10_000) {
            val p = named(); initial = store.snapshot(); val apply = preview(p)
            val create = create()
            val undo = ScopedUndoCommand(initial.generation, initial.epoch, UUID.randomUUID(), UUID.randomUUID(), 1, listOf(key))
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = queue(named = { entered.complete(Unit); release.await(); store.changePreset(it) })
            val commands = mutableListOf<CommandTicket<*, *>>()
            val edits = mutableListOf<EditTicket>()
            try {
                commands += ticket(q.submit(create, origin)); entered.await()
                repeat(127) { n -> when (n % 4) {
                    0 -> edits += (q.submit(edit()) as EditAdmission.Accepted).ticket
                    1 -> commands += ticket(q.submit(create.copy(operationId = UUID.randomUUID(),
                        action = PresetAction.Rename, expectedRevision = p.revision, presetId = p.id,
                        name = "Queued rename", fields = emptyList()), origin))
                    2 -> commands += ticket(q.submit(apply.copy(operationId = UUID.randomUUID()), origin))
                    else -> commands += ticket(q.submit(undo.copy(operationId = UUID.randomUUID()), origin))
                } }
                assertEquals(CommandAdmission.Rejected(PresetResult.Busy), q.submit(create, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.Busy), q.submit(apply, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.Busy), q.submit(undo, origin))
                assertEquals(EditAdmission.Rejected(EditResult.Busy), q.submit(edit()))
                assertNull(commands.first().outcome)
                release.complete(Unit); q.close()
                assertTrue(commands.all { it.outcome != null }); assertTrue(edits.all { it.outcome != null })
                assertEquals(128, commands.size + edits.size)
                assertEquals(CommandAdmission.Rejected(PresetResult.Closed), q.submit(create, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.Closed), q.submit(apply, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.Closed), q.submit(undo, origin))
            } finally { release.complete(Unit) }
        }
    }

    @Test fun cancelledWaitersDoNotCancelNamedApplyOrUndo() = runBlocking {
        withTimeout(10_000) {
            val p = named(); initial = store.snapshot(); val command = preview(p)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = queue(apply = { entered.complete(Unit); release.await(); store.applyPreset(it) })
            try {
                val applied = ticket(q.submit(command, origin)); entered.await()
                val create = create(); val captured = ticket(q.submit(create.copy(fields = listOf(
                    PresetFieldExpectation(key, initial.revision + 1))), origin))
                val undo = ScopedUndoCommand(initial.generation, initial.epoch, UUID.randomUUID(), command.operationId,
                    initial.revision + 1, listOf(key))
                val undone = ticket(q.submit(undo, origin))
                val screen = launch { applied.await(); captured.await(); undone.await() }
                screen.cancelAndJoin(); assertNull(applied.outcome)
                release.complete(Unit); q.close()
                assertTrue(applied.await().result is EditResult.Durable)
                assertTrue(captured.await().result is PresetResult.Durable)
                assertTrue(undone.await().result is EditResult.Durable)
                assertNotNull(store.namedPreset(create.presetId))
            } finally { release.complete(Unit) }
        }
    }

    @Test fun cancelledBeforeAdmissionNeverEnqueuesAnyVariant() = runBlocking {
        val p = named(); val apply = preview(p); val create = create()
        val undo = ScopedUndoCommand(initial.generation, initial.epoch, UUID.randomUUID(), UUID.randomUUID(), 1, listOf(key))
        val q = store.edits(); val before = store.snapshot()
        for (submit in listOf<suspend () -> Unit>({ q.submit(create, origin) }, { q.submit(apply, origin) }, { q.submit(undo, origin) })) {
            launch { coroutineContext.cancel(); submit(); fail("Cancelled caller admitted") }.join()
        }
        q.close(); assertEquals(before, store.snapshot()); assertNull(store.namedPreset(create.presetId))
    }

    @Test fun earlierQueuedRenameInvalidatesApplyAndItsDependentEdit() = runBlocking {
        val p = named(); val command = preview(p); val q = store.edits()
        val renamed = ticket(q.submit(PresetCommand(initial.generation, initial.epoch, UUID.randomUUID(), p.id,
            PresetAction.Rename, p.revision, "New name"), origin))
        val applied = ticket(q.submit(command, origin))
        val dependent = (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket
        assertTrue(renamed.await().result is PresetResult.Durable)
        assertTrue(applied.await().result is EditResult.PresetChanged)
        assertEquals(EditResult.PredecessorFailed(command.operationId), dependent.await().result)
        assertEquals(FieldState(null, 0), store.snapshot().fields[key])
    }

    @Test fun fieldDependenciesUseOnlySameQueueOriginEpochGenerationAndWrittenFields() = runBlocking {
        val p = named(); val command = preview(p); val q = store.edits()
        val applied = ticket(q.submit(command, origin)); assertTrue(applied.await().result is EditResult.Durable)
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(applied), from = UUID.randomUUID())))
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(applied), selected = SettingKey.UiSound)))
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(applied)).copy(epoch = initial.epoch + 1)))
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(applied)).copy(generation = UUID.randomUUID())))
        val other = queue()
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), other.submit(edit(RevisionCondition.After(applied))))
        val next = (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket
        assertTrue(next.await().result is EditResult.Durable)
        val stale = (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket
        assertTrue(stale.await().result is EditResult.Conflict)
    }

    @Test fun namingAndProtectedDiscardCannotSupplyFieldRevisionAuthority() = runBlocking {
        val q = store.edits(); val create = create(); val captured = ticket(q.submit(create, origin))
        assertTrue(captured.await().result is PresetResult.Durable)
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(captured))))
        val p = store.namedPreset(create.presetId)!!; val command = preview(p)
        val applied = ticket(q.submit(command, origin)); applied.await()
        val undo = inverse(command.operationId)
        (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket.await()
        assertTrue(ticket(q.submit(undo, origin)).await().result is EditResult.Conflict)
        val discarded = ticket(q.submit(undo.copy(operationId = UUID.randomUUID(), action = EditAction.DiscardUndo), origin))
        assertTrue(discarded.await().result is EditResult.Durable)
        assertEquals(EditAdmission.Rejected(EditResult.InvalidCommand), q.submit(edit(RevisionCondition.After(discarded))))
        assertEquals(FieldValue.BooleanValue(true), store.snapshot().fields.getValue(key).value)
    }

    @Test fun typedReceiptSurvivesReadFailureAndNextCommandRefreshesSharedState() = runBlocking {
        val p = named(); initial = store.snapshot(); val command = preview(p)
        var failRead = true
        val q = queue(read = { if (failRead) error("Injected read failure") else store.snapshot() })
        val applied = ticket(q.submit(command, origin)); val outcome = applied.await()
        assertEquals(command, outcome.command); assertTrue(outcome.result is EditResult.Durable); assertNull(outcome.snapshot)
        assertTrue(q.current.value.refreshFailed); assertEquals(initial, q.current.value.snapshot)
        failRead = false
        val next = (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket
        assertTrue(next.await().result is EditResult.Durable)
        assertFalse(q.current.value.refreshFailed); assertEquals(store.snapshot(), q.current.value.snapshot)
        assertEquals(outcome.result, ticket(q.submit(outcome.command, origin)).await().result)
        assertEquals(FieldValue.BooleanValue(true), q.current.value.snapshot.fields.getValue(key).value)
    }

    @Test fun lostApplyResponseBlocksDependentWriteButSameCommandReconciles() = runBlocking {
        val p = named(); initial = store.snapshot(); val command = preview(p)
        var lose = true
        val q = queue(apply = { val result = store.applyPreset(it); if (lose) { lose = false; error("Lost receipt response") }; result })
        val applied = ticket(q.submit(command, origin))
        val dependent = (q.submit(edit(RevisionCondition.After(applied))) as EditAdmission.Accepted).ticket
        assertEquals(EditResult.OutcomeUnknown, applied.await().result)
        assertEquals(EditResult.PredecessorFailed(command.operationId), dependent.await().result)
        val before = store.snapshot()
        val reconciled = ticket(q.submit(applied.await().command, origin))
        assertTrue(reconciled.await().result is EditResult.Durable); assertEquals(before, store.snapshot())
        assertTrue((q.submit(edit(RevisionCondition.After(reconciled))) as EditAdmission.Accepted).ticket.await().result is EditResult.Durable)
    }

    @Test fun submittedListsAreFrozenAndInvalidShapesNeverReachWriter() = runBlocking {
        withTimeout(10_000) {
            val p = named(); val applied = preview(p); assertTrue(store.applyPreset(applied) is EditResult.Durable)
            initial = store.snapshot()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = queue(commit = { entered.complete(Unit); release.await(); store.edit(it) })
            try {
                (q.submit(edit(selected = SettingKey.UiSound)) as EditAdmission.Accepted).ticket
                entered.await()
                val nameFields = create().fields.toMutableList(); val create = create().copy(fields = nameFields)
                val applyFields = preview(p).fields.toMutableList(); val apply = preview(p).copy(fields = applyFields)
                val undoFields = mutableListOf(key); val undo = inverse(applied.operationId).copy(fields = undoFields)
                val captured = ticket(q.submit(create, origin)); val reapplied = ticket(q.submit(apply, origin))
                val reverted = ticket(q.submit(undo, origin))
                nameFields.clear(); applyFields.clear(); undoFields.clear()
                assertEquals(CommandAdmission.Rejected(PresetResult.Invalid), q.submit(create, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.InvalidCommand), q.submit(apply, origin))
                assertEquals(CommandAdmission.Rejected(EditResult.InvalidCommand), q.submit(undo, origin))
                release.complete(Unit)
                assertTrue(captured.await().result is PresetResult.Durable)
                assertTrue(reapplied.await().result is EditResult.Durable)
                assertTrue(reverted.await().result is EditResult.Conflict)
                assertEquals(setOf(key), store.namedPreset(create.presetId)!!.current.fields.keys)
                assertTrue(store.undoHistory().single { it.operationId == applied.operationId }.protectedRecovery)
            } finally { release.complete(Unit) }
        }
    }

    @Test fun storeCloseDrainsItsNamedApplyAndUndoTickets() = runBlocking {
        val p = named(); val command = preview(p); val q = store.edits()
        val applied = ticket(q.submit(command, origin))
        val undo = ScopedUndoCommand(initial.generation, initial.epoch, UUID.randomUUID(), command.operationId,
            p.revision + 1, listOf(key))
        val undone = ticket(q.submit(undo, origin))
        val create = create().copy(fields = listOf(PresetFieldExpectation(key, p.revision + 2)))
        val captured = ticket(q.submit(create, origin))
        store.close()
        assertTrue(applied.await().result is EditResult.Durable)
        assertTrue(undone.await().result is EditResult.Durable)
        assertTrue(captured.await().result is PresetResult.Durable)
        assertEquals(CommandAdmission.Rejected(PresetResult.Closed), q.submit(create, origin))
        store = DurableStore.open(context, name)
        assertNotNull(store.namedPreset(create.presetId)); assertEquals(FieldValue.Unset, store.snapshot().fields.getValue(key).value)
    }

    @Test fun recoveryInspectionDrainsQueuedCommandsBeforeReturningCandidates() = runBlocking {
        val command = create(); val q = store.edits(); val captured = ticket(q.submit(command, origin))
        val inventory = store.inspectRecovery()
        assertTrue(captured.await().result is PresetResult.Durable)
        assertEquals(CommandAdmission.Rejected(PresetResult.Closed), q.submit(command, origin))
        store.recover(inventory.candidates.single(), UUID.randomUUID())
        assertNotNull(store.namedPreset(command.presetId))
        val next = store.edits()
        assertTrue(ticket(next.submit(command, origin)).await().result is PresetResult.WrongGeneration)
        assertEquals(store.snapshot(), next.current.value.snapshot)
    }
}
