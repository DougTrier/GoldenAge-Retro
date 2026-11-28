/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UndoJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() { name = "persistence-test-undo-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }
    private suspend fun edit(vararg values: Pair<SettingKey, Boolean?>): EditCommand {
        val state = store.snapshot()
        val command = EditCommand(state.generation, state.epoch, UUID.randomUUID(), values.first().first.owner,
            values.map { FieldEdit(it.first, state.fields.getValue(it.first).revision, it.second) })
        assertTrue(store.edit(command) is EditResult.Durable)
        return command
    }
    private suspend fun undo(target: EditCommand, action: EditAction = EditAction.Undo): EditCommand {
        val state = store.snapshot()
        return EditCommand(state.generation, state.epoch, UUID.randomUUID(), target.owner, emptyList(), action, target.operationId)
    }
    private suspend fun raw(sql: String) {
        store.close() // Fixture injection must not race Room's invalidation writer.
        try {
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { it.execSQL(sql) }
        } finally { store = DurableStore.open(context, name) }
    }
    private fun scalar(sql: String): Long = BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { db ->
        db.prepare(sql).use { check(it.step()); it.getLong(0) }
    }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name) }

    @Test fun compoundUndoPreservesUnrelatedEditsAndReopensWithNewTombstoneRevisions() = runBlocking {
        val original = edit(SettingKey.ReducedMotion to false, SettingKey.UiSound to true)
        edit(SettingKey.ManualFollow to false)
        val command = undo(original)
        assertEquals(EditResult.Durable(command.operationId, 3), store.edit(command))
        reopen()
        val state = store.snapshot()
        assertEquals(FieldState(null, 3), state.fields[SettingKey.ReducedMotion])
        assertEquals(FieldState(null, 3), state.fields[SettingKey.UiSound])
        assertEquals(FieldState(false, 2), state.fields[SettingKey.ManualFollow])
        assertEquals(2, store.undoHistory().size)
        assertFalse(store.undoHistory().any { it.operationId == original.operationId })
        assertEquals(EditResult.Conflict(SettingKey.ReducedMotion, 3), store.edit(original.copy(operationId = UUID.randomUUID())))
    }

    @Test fun resetUndoAndUndoOfUndoDistinguishFalseFromUnset() = runBlocking {
        edit(SettingKey.ManualFollow to false)
        val reset = edit(SettingKey.ManualFollow to null)
        val restore = undo(reset)
        assertTrue(store.edit(restore) is EditResult.Durable)
        assertEquals(FieldState(false, 3), store.snapshot().fields[SettingKey.ManualFollow])
        val undoRestore = undo(restore)
        assertTrue(store.edit(undoRestore) is EditResult.Durable)
        assertEquals(FieldState(null, 4), store.snapshot().fields[SettingKey.ManualFollow])
        reopen()
        assertEquals(FieldState(null, 4), store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun oneConflictingFieldRejectsWholeUndoAndProtectsItsInverse() = runBlocking {
        val original = edit(SettingKey.ReducedMotion to true, SettingKey.UiSound to false)
        edit(SettingKey.UiSound to true)
        val before = store.snapshot()
        val command = undo(original)
        assertEquals(EditResult.Conflict(SettingKey.UiSound, 2), store.edit(command))
        assertEquals(before, store.snapshot())
        val retained = store.undoHistory().single { it.operationId == original.operationId }
        assertTrue(retained.protectedRecovery)
        assertEquals(setOf(SettingKey.UiSound), retained.conflicts)
        raw("UPDATE undo_operation SET createdAtMillis = 0 WHERE protectedRecovery = 1")
        repeat(55) { edit(SettingKey.ManualFollow to (it % 2 == 0)) }
        assertTrue(store.undoHistory().any { it.operationId == original.operationId && it.protectedRecovery })
        assertEquals(51, store.undoHistory().size)
    }

    @Test fun duplicateUndoAfterLaterEditReturnsOriginalReceiptWithoutChangingValues() = runBlocking {
        val original = edit(SettingKey.ManualFollow to false)
        val command = undo(original)
        val result = store.edit(command)
        edit(SettingKey.ManualFollow to true)
        val before = store.snapshot()
        reopen()
        assertEquals(result, store.edit(command))
        assertEquals(before, store.snapshot())
        assertEquals(EditResult.OperationIdReused, store.edit(command.copy(action = EditAction.DiscardUndo)))
        assertEquals(EditResult.UndoUnavailable, store.edit(undo(original)))
    }

    @Test fun ownerGenerationEpochAndPayloadMisuseCannotApplyAnInverse() = runBlocking {
        val original = edit(SettingKey.ManualFollow to false)
        val command = undo(original)
        val before = store.snapshot()
        assertEquals(EditResult.InvalidCommand, store.edit(command.copy(owner = "settings")))
        assertEquals(EditResult.WrongGeneration, store.edit(command.copy(generation = UUID.randomUUID())))
        assertEquals(EditResult.OutcomeExpired, store.edit(command.copy(epoch = before.epoch + 1)))
        assertEquals(EditResult.InvalidCommand, store.edit(command.copy(changes = original.changes)))
        assertEquals(EditResult.InvalidCommand, store.edit(command.copy(targetOperationId = command.operationId)))
        assertEquals(before, store.snapshot())
    }

    @Test fun inverseInsertionFailureRollsBackFieldsRevisionAndReceipt() = runBlocking {
        val before = store.snapshot()
        raw("CREATE TRIGGER reject_inverse BEFORE INSERT ON undo_field WHEN NEW.fieldKey = 'accessibility.uiSound' BEGIN SELECT RAISE(ABORT, 'injected inverse failure'); END")
        val command = EditCommand(before.generation, before.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, true), FieldEdit(SettingKey.UiSound, 0, false)))
        assertEquals(EditResult.OutcomeUnknown, store.edit(command))
        assertEquals(before, store.snapshot())
        assertTrue(store.undoHistory().isEmpty())
        assertEquals(0, scalar("SELECT COUNT(*) FROM operation_receipt"))
        raw("DROP TRIGGER reject_inverse")
        assertTrue(store.edit(command) is EditResult.Durable)
        assertEquals(1, store.undoHistory().size)
    }

    @Test fun failureWhileUndoingPreservesOriginalInverseAndSameIdCanRetry() = runBlocking {
        val original = edit(SettingKey.ReducedMotion to false, SettingKey.UiSound to true)
        val command = undo(original)
        val before = store.snapshot()
        raw("CREATE TRIGGER reject_restore BEFORE UPDATE ON user_field WHEN NEW.fieldKey = 'accessibility.uiSound' BEGIN SELECT RAISE(ABORT, 'injected restore failure'); END")
        assertEquals(EditResult.OutcomeUnknown, store.edit(command))
        assertEquals(before, store.snapshot())
        assertEquals(original.operationId, store.undoHistory().single().operationId)
        raw("DROP TRIGGER reject_restore")
        assertTrue(store.edit(command) is EditResult.Durable)
    }

    @Test fun countAndAgeRetentionExpireOnlyOrdinaryInverseRows() = runBlocking {
        val first = edit(SettingKey.ManualFollow to false)
        repeat(50) { edit(SettingKey.ManualFollow to (it % 2 == 0)) }
        assertEquals(50, store.undoHistory().size)
        assertEquals(50, scalar("SELECT COUNT(*) FROM undo_field"))
        assertEquals(EditResult.UndoUnavailable, store.edit(undo(first)))
        val before = store.snapshot()
        raw("UPDATE undo_operation SET createdAtMillis = 0")
        assertTrue(store.undoHistory().isEmpty())
        assertEquals(0, scalar("SELECT COUNT(*) FROM undo_field"))
        assertEquals(before, store.snapshot())
    }

    @Test fun byteBudgetPrunesOldestAndNeverChangesCurrentFields() = runBlocking {
        edit(SettingKey.ManualFollow to true)
        val newest = edit(SettingKey.ManualFollow to false)
        val before = store.snapshot()
        // Exercise byte admission boundary using stored accounting; not a large-payload benchmark.
        raw("UPDATE undo_operation SET encodedBytes = ${UndoJournal.MAX_BYTES}")
        assertEquals(newest.operationId, store.undoHistory().single().operationId)
        assertEquals(before, store.snapshot())
    }

    @Test fun protectedReserveFullRejectsNewProtectionButAllowsOrdinaryEditsAndExplicitDiscard() = runBlocking {
        val protected = edit(SettingKey.ManualFollow to false)
        edit(SettingKey.ManualFollow to true)
        assertTrue(store.edit(undo(protected)) is EditResult.Conflict)
        raw("UPDATE undo_operation SET encodedBytes = ${UndoJournal.MAX_BYTES} WHERE protectedRecovery = 1")
        val another = edit(SettingKey.ReducedMotion to true)
        edit(SettingKey.ReducedMotion to false)
        val before = store.snapshot()
        assertEquals(EditResult.RecoveryCapacity, store.edit(undo(another)))
        assertEquals(before, store.snapshot())
        assertFalse(store.undoHistory().single { it.operationId == another.operationId }.protectedRecovery)
        edit(SettingKey.UiSound to true)
        val fields = store.snapshot().fields
        val discard = undo(protected, EditAction.DiscardUndo)
        val result = store.edit(discard)
        assertTrue(result is EditResult.Durable)
        assertEquals(fields, store.snapshot().fields)
        assertEquals(result, store.edit(discard))
        assertFalse(store.undoHistory().any { it.operationId == protected.operationId })
    }

    @Test fun undoUsesTheSameQueueAndCannotBypassAcceptedWrites() = runBlocking {
        val original = edit(SettingKey.ManualFollow to false)
        val state = store.snapshot()
        val queue = store.edits()
        val later = EditPlan(state.generation, state.epoch, UUID.randomUUID(), UUID.randomUUID(), "manual",
            listOf(PlannedField(SettingKey.ManualFollow, RevisionCondition.At(1), true)))
        val first = queue.submit(later) as EditAdmission.Accepted
        val inverse = EditPlan(state.generation, state.epoch, UUID.randomUUID(), UUID.randomUUID(), "manual",
            emptyList(), EditAction.Undo, original.operationId)
        val second = queue.submit(inverse) as EditAdmission.Accepted
        assertTrue(first.ticket.await().result is EditResult.Durable)
        assertEquals(EditResult.Conflict(SettingKey.ManualFollow, 2), second.ticket.await().result)
        assertEquals(FieldState(true, 2), store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun fiftyProtectedConflictsRemainBoundedAndDoNotBlockOrdinaryEdits() = runBlocking {
        repeat(50) {
            val original = edit(SettingKey.ManualFollow to false)
            edit(SettingKey.ManualFollow to true)
            assertTrue(store.edit(undo(original)) is EditResult.Conflict)
        }
        assertEquals(50, store.undoHistory().count { it.protectedRecovery })
        val extra = edit(SettingKey.ManualFollow to false)
        edit(SettingKey.ManualFollow to true)
        assertEquals(EditResult.RecoveryCapacity, store.edit(undo(extra)))
        repeat(55) { edit(SettingKey.UiSound to (it % 2 == 0)) }
        assertEquals(100, store.undoHistory().size)
        assertEquals(50, store.undoHistory().count { it.protectedRecovery })
    }

    @Test fun futureDatedHistoryStillHasCountBoundsAndOrdinaryHistoryCannotBeDiscardedAsConflict() = runBlocking {
        val first = edit(SettingKey.ManualFollow to false)
        raw("UPDATE undo_operation SET createdAtMillis = ${System.currentTimeMillis() + UndoJournal.MAX_AGE}")
        val before = store.snapshot()
        assertEquals(EditResult.UndoUnavailable, store.edit(undo(first, EditAction.DiscardUndo)))
        assertEquals(before, store.snapshot())
        assertEquals(first.operationId, store.undoHistory().single().operationId)
        repeat(50) { edit(SettingKey.ManualFollow to (it % 2 == 0)) }
        assertEquals(50, store.undoHistory().size)
        assertFalse(store.undoHistory().any { it.operationId == first.operationId })
    }

    /**
     * INV-322 (IMPLEMENTATION-BASELINE-530): Undo is stamped on its steady clock and never below the newest entry kept. An
     * entry made while the device's clock read a day ahead (since set back) is followed by one stamped no earlier, so the
     * history never runs backwards and a later correction cannot make the newer entry look older than it is.
     */
    @Test fun newUndoIsNeverStampedBeforeTheNewestKeptEntry() = runBlocking {
        edit(SettingKey.ManualFollow to false)
        val ahead = System.currentTimeMillis() + 86_400_000L
        raw("UPDATE undo_operation SET createdAtMillis = $ahead")
        val next = edit(SettingKey.ManualFollow to true)
        val stamped = store.undoHistory().single { it.operationId == next.operationId }.createdAtMillis
        assertTrue("stamped $stamped, not before $ahead", stamped >= ahead)
        assertEquals("both kept", 2, store.undoHistory().size)
    }
}
