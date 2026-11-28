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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DurableStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking {
        store.close()
        // Only this test's randomly named database in the disposable instrumentation package.
        check(name.startsWith("persistence-test-"))
        deleteTestDatabase(context, name)
        Unit
    }

    private fun command(snapshot: StoreSnapshot, vararg changes: FieldEdit) = EditCommand(
        snapshot.generation, snapshot.epoch, UUID.randomUUID(), changes.first().key.owner, changes.toList(),
    )

    private suspend fun reopen() {
        store.close()
        store = DurableStore.open(context, name)
    }

    private fun raw(sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare(sql).use { it.step() }
        }
    }

    @Test fun fullWalPolicyAndFalseValueSurviveFileReopen() = runBlocking {
        val initial = store.snapshot()
        assertEquals(2L, initial.writerPolicy.synchronous)
        assertEquals(1L, initial.writerPolicy.foreignKeys)
        assertEquals("wal", initial.writerPolicy.journal)
        assertTrue(initial.writerPolicy.sqliteVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
        println("Qualified writer: ${initial.writerPolicy}")
        val edit = command(initial, FieldEdit(SettingKey.ManualFollow, 0, false))
        assertEquals(EditResult.Durable(edit.operationId, 1), store.edit(edit))
        reopen()
        val reopened = store.snapshot()
        assertEquals(initial.generation, reopened.generation)
        assertEquals(FieldState(false, 1), reopened.fields[SettingKey.ManualFollow])
        assertEquals(2L, reopened.writerPolicy.synchronous)
    }

    @Test fun lostReplyReplayReturnsOriginalReceiptWithoutRevertingNewerChoice() = runBlocking {
        val first = command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 0, false))
        store.edit(first) // Simulated lost reply: no caller acknowledgment is retained.
        reopen()
        val next = command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 1, true))
        assertEquals(EditResult.Durable(next.operationId, 2), store.edit(next))
        assertEquals(EditResult.Durable(first.operationId, 1), store.edit(first))
        assertEquals(FieldState(true, 2), store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun reusedOperationIdentityWithChangedContentIsRejected() = runBlocking {
        val first = command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 0, false))
        assertTrue(store.edit(first) is EditResult.Durable)
        assertEquals(EditResult.OperationIdReused, store.edit(first.copy(changes = listOf(FieldEdit(SettingKey.ManualFollow, 0, true)))))
        assertEquals(1L, store.snapshot().revision)
    }

    @Test fun staleCompoundPatchHasNoPartialEffectsAndIndependentFieldCanMerge() = runBlocking {
        val initial = store.snapshot()
        val first = command(initial, FieldEdit(SettingKey.ReducedMotion, 0, true))
        assertTrue(store.edit(first) is EditResult.Durable)
        val stale = command(initial, FieldEdit(SettingKey.UiSound, 0, false), FieldEdit(SettingKey.ReducedMotion, 0, false))
        assertEquals(EditResult.Conflict(SettingKey.ReducedMotion, 1), store.edit(stale))
        assertEquals(FieldState(null, 0), store.snapshot().fields[SettingKey.UiSound])
        val independent = command(initial, FieldEdit(SettingKey.UiSound, 0, false))
        assertEquals(EditResult.Durable(independent.operationId, 2), store.edit(independent))
    }

    @Test fun resetRetainsRevisionTombstoneAndRejectsOldAbsentRevision() = runBlocking {
        val initial = store.snapshot()
        assertTrue(store.edit(command(initial, FieldEdit(SettingKey.ManualFollow, 0, false))) is EditResult.Durable)
        assertTrue(store.edit(command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 1, null))) is EditResult.Durable)
        reopen()
        assertEquals(FieldState(null, 2), store.snapshot().fields[SettingKey.ManualFollow])
        assertEquals(EditResult.Conflict(SettingKey.ManualFollow, 2), store.edit(command(initial, FieldEdit(SettingKey.ManualFollow, 0, true))))
    }

    @Test fun wrongGenerationEpochOwnerAndDuplicateFieldCannotWrite() = runBlocking {
        val initial = store.snapshot()
        val edit = command(initial, FieldEdit(SettingKey.ManualFollow, 0, false))
        assertEquals(EditResult.WrongGeneration, store.edit(edit.copy(generation = UUID.randomUUID())))
        assertEquals(EditResult.OutcomeExpired, store.edit(edit.copy(epoch = 2)))
        assertEquals(EditResult.InvalidCommand, store.edit(edit.copy(owner = "scanner")))
        assertEquals(EditResult.InvalidCommand, store.edit(edit.copy(changes = edit.changes + edit.changes)))
        assertEquals(0L, store.snapshot().revision)
    }

    @Test fun canonicalOrderMakesCompoundRetryIdempotent() = runBlocking {
        val edit = command(store.snapshot(), FieldEdit(SettingKey.UiSound, 0, false), FieldEdit(SettingKey.ReducedMotion, 0, true))
        assertEquals(edit.canonicalDigest(), edit.copy(changes = edit.changes.reversed()).canonicalDigest())
        assertEquals(EditResult.Durable(edit.operationId, 1), store.edit(edit))
        assertEquals(EditResult.Durable(edit.operationId, 1), store.edit(edit.copy(changes = edit.changes.reversed())))
        assertEquals(1L, store.snapshot().revision)
    }

    @Test fun statementFailureRollsBackEarlierFieldAndReceiptThenSameOperationCanResolve() = runBlocking {
        val initial = store.snapshot()
        store.close()
        raw("CREATE TRIGGER reject_sound BEFORE INSERT ON user_field WHEN NEW.fieldKey = 'accessibility.uiSound' BEGIN SELECT RAISE(ABORT, 'test rejection'); END")
        store = DurableStore.open(context, name)
        val edit = command(initial, FieldEdit(SettingKey.ReducedMotion, 0, true), FieldEdit(SettingKey.UiSound, 0, false))
        assertEquals(EditResult.OutcomeUnknown, store.edit(edit))
        assertEquals(0L, store.snapshot().revision)
        assertEquals(FieldState(null, 0), store.snapshot().fields[SettingKey.ReducedMotion])
        store.close()
        raw("DROP TRIGGER reject_sound")
        store = DurableStore.open(context, name)
        assertEquals(EditResult.Durable(edit.operationId, 1), store.edit(edit))
    }

    @Test fun retiredReceiptsCannotPermitStaleReplay() = runBlocking {
        val initial = store.snapshot()
        val old = command(initial, FieldEdit(SettingKey.ManualFollow, 0, true))
        assertTrue(store.edit(old) is EditResult.Durable)
        store.close()
        // Deterministic retention-boundary fixture; avoids 50,000 slow setup writes per test.
        raw("UPDATE store_meta SET receiptCount = 50000 WHERE id = 1")
        store = DurableStore.open(context, name)
        val pending = command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 1, false))
        assertEquals(EditResult.OutcomeExpired, store.edit(pending))
        assertEquals(2L, store.snapshot().epoch)
        assertEquals(EditResult.OutcomeExpired, store.edit(old))
        assertEquals(FieldState(true, 1), store.snapshot().fields[SettingKey.ManualFollow])
    }

    @Test fun newerSchemaFailsWithoutDeletingExistingDatabase() = runBlocking {
        val edit = command(store.snapshot(), FieldEdit(SettingKey.ManualFollow, 0, false))
        assertTrue(store.edit(edit) is EditResult.Durable)
        store.close()
        raw("PRAGMA user_version = ${DatabaseGenerations.VERSION + 1}")
        store = DurableStore.open(context, name)
        assertEquals(EditResult.OutcomeUnknown, store.edit(edit))
        store.close()
        raw("PRAGMA user_version = ${DatabaseGenerations.VERSION}") // Repair only the deliberately altered test fixture.
        store = DurableStore.open(context, name)
        assertEquals(FieldState(false, 1), store.snapshot().fields[SettingKey.ManualFollow])
    }
}
