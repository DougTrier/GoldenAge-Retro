/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import androidx.room.execSQL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/** PD-07: real constraint-rejected COMMITs; neither injected exceptions nor I/O-failure claims. */
@RunWith(AndroidJUnit4::class)
class CommitFailureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var baseline: StoreSnapshot

    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("COMMIT_FIXTURE_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }

    @Before fun setup(): Unit = runBlocking {
        name = "persistence-test-commit-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val first = store.snapshot()
        check(store.edit(EditCommand(first.generation, first.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))) is EditResult.Durable)
        baseline = store.snapshot()
    }

    @After fun close(): Unit = runBlocking {
        TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {}
        if (::store.isInitialized) store.close()
    }

    private fun trace(value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$value\n") })
    }

    private fun SQLiteConnection.count(table: String, id: UUID? = null): Long =
        prepare("SELECT COUNT(*) FROM $table" + if (id == null) "" else " WHERE operationId = ?").use {
            if (id != null) it.bindText(1, id.toString())
            check(it.step()); it.getLong(0)
        }

    /** Fixture DDL affects only this unique database; deferred enforcement reaches the real COMMIT. */
    private suspend fun refuseCommit(gateway: String, table: String, id: UUID, attempt: suspend () -> Unit) {
        require(table in setOf("operation_receipt", "navigation_receipt"))
        val undo = store.undoHistory()
        store.assetTransaction {
            execSQL("CREATE TABLE commit_fixture_parent (id INTEGER PRIMARY KEY)")
            execSQL("CREATE TABLE commit_fixture_child (parent INTEGER REFERENCES commit_fixture_parent(id) DEFERRABLE INITIALLY DEFERRED)")
            execSQL("CREATE TRIGGER commit_fixture_reject AFTER INSERT ON $table BEGIN INSERT INTO commit_fixture_child VALUES (1); END")
        }
        val steps = CopyOnWriteArrayList<TransactionStep>()
        val errors = CopyOnWriteArrayList<Exception>()
        TransactionProbe.onStep = { step, policy ->
            steps += step
            if (step == TransactionStep.BeforeBegin) {
                assertNotNull(policy); assertEquals(2L, policy!!.synchronous)
                assertEquals(1L, policy.foreignKeys); assertEquals("wal", policy.journal)
            }
        }
        TransactionProbe.onFailure = { errors += it }
        attempt()
        TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {}
        assertTrue(steps.contains(TransactionStep.AfterReceiptWrite))
        assertTrue(steps.contains(TransactionStep.BeforeCommit))
        assertFalse(steps.contains(TransactionStep.AfterCommitBeforeReply))
        val observed = errors.flatMap { listOf(it) + listOfNotNull(it.cause) + it.suppressed.toList() }
        observed.forEach { trace("COMMIT_REJECTED gateway=$gateway ${it.javaClass.name}: ${it.message}") }
        // The pinned driver may report the primary or extended foreign-key result.
        assertTrue("Expected actual foreign-key COMMIT refusal: $observed", observed.any {
            it is SQLiteException && Regex("^Error code: (19|787),").containsMatchIn(it.message.orEmpty()) &&
                it.message.orEmpty().contains("FOREIGN KEY constraint failed")
        })
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { independent ->
            assertEquals(0L, independent.count(table, id))
            assertEquals(0L, independent.count("commit_fixture_child"))
        }
        store.close(); store = DurableStore.open(context, name)
        assertEquals(baseline, store.snapshot()); assertEquals(undo, store.undoHistory())
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM $table WHERE operationId = ?") {
                it.bindText(1, id.toString()); check(it.step()); assertEquals(0L, it.getLong(0))
            }
            usePrepared("SELECT COUNT(*) FROM commit_fixture_child") {
                check(it.step()); assertEquals(0L, it.getLong(0))
            }
            execSQL("DROP TRIGGER commit_fixture_reject")
            execSQL("DROP TABLE commit_fixture_child")
            execSQL("DROP TABLE commit_fixture_parent")
        }
        trace("COMMIT_ROLLBACK gateway=$gateway receiptStaged=true beforeCommit=true afterCommit=false independentReceiptAbsent=true reopenedPriorState=true writer=${store.snapshot().writerPolicy}")
    }

    @Test fun fieldCommitFailureRetainsPriorValueAndExactRetryPreservesNewerEdit(): Unit = runBlocking {
        val command = EditCommand(baseline.generation, baseline.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 1, true)))
        refuseCommit("field", "operation_receipt", command.operationId) {
            assertEquals(EditResult.OutcomeUnknown, store.edit(command))
        }
        assertEquals(EditResult.Durable(command.operationId, 2), store.edit(command))
        val later = command.copy(operationId = UUID.randomUUID(), changes = listOf(FieldEdit(SettingKey.ManualFollow, 2, false)))
        assertEquals(EditResult.Durable(later.operationId, 3), store.edit(later))
        assertEquals(EditResult.Durable(command.operationId, 2), store.edit(command))
        assertEquals(FieldState(false, 3), store.snapshot().fields[SettingKey.ManualFollow])
        assertEquals(3, store.undoHistory().size)
        trace("COMMIT_RECOVERED gateway=field exactRetry=true newerIntentPreserved=true")
    }

    @Test fun presetCommitFailureRetainsAbsenceAndOldCreateCannotUndoRename(): Unit = runBlocking {
        val id = UUID.randomUUID()
        val command = PresetCommand(baseline.generation, baseline.epoch, id, id, PresetAction.Create, 0,
            "First", listOf(PresetFieldExpectation(SettingKey.ManualFollow, 1)))
        refuseCommit("preset", "operation_receipt", id) {
            assertEquals(PresetResult.OutcomeUnknown, store.changePreset(command))
        }
        assertNull(store.namedPreset(id))
        assertEquals(PresetResult.Durable(id, 2), store.changePreset(command))
        val later = command.copy(operationId = UUID.randomUUID(), action = PresetAction.Rename,
            expectedRevision = 2, name = "Later", fields = emptyList())
        assertEquals(PresetResult.Durable(later.operationId, 3), store.changePreset(later))
        assertEquals(PresetResult.Durable(id, 2), store.changePreset(command))
        assertEquals("Later", store.namedPreset(id)!!.name)
        assertEquals(FieldState(false, 1), store.namedPreset(id)!!.current.fields[SettingKey.ManualFollow])
        assertEquals(3L, store.snapshot().revision); assertEquals(1, store.undoHistory().size)
        trace("COMMIT_RECOVERED gateway=preset exactRetry=true newerIntentPreserved=true")
    }

    @Test fun draftCommitFailureRetainsAbsenceAndReplayPreservesNewerText(): Unit = runBlocking {
        val id = UUID.randomUUID()
        val content = DraftContent(UUID.randomUUID(), DraftKind.IncompleteInput,
            listOf(DraftField(SettingKey.ManualFollow, 1, "first", DraftProblem.Incomplete)))
        val command = StoreDraftCommand(baseline.generation, baseline.epoch, id, id, 0, content)
        refuseCommit("draft", "operation_receipt", id) {
            assertEquals(DraftResult.OutcomeUnknown, store.storeDraft(command))
        }
        assertNull(store.draft(id))
        assertEquals(DraftResult.Durable(id, 2), store.storeDraft(command))
        val later = command.copy(operationId = UUID.randomUUID(), expectedRevision = 2,
            content = content.copy(fields = listOf(content.fields.single().copy(raw = "later"))))
        assertEquals(DraftResult.Durable(later.operationId, 3), store.storeDraft(later))
        assertEquals(DraftResult.Durable(id, 2), store.storeDraft(command))
        assertEquals("later", store.draft(id)!!.content.fields.single().raw)
        assertEquals(3L, store.draft(id)!!.revision); assertEquals(1, store.undoHistory().size)
        trace("COMMIT_RECOVERED gateway=draft exactRetry=true newerIntentPreserved=true")
    }

    @Test fun navigationCommitFailureRetainsAbsenceAndReplayPreservesNewerCheckpoint(): Unit = runBlocking {
        val status = store.navigationStatus()
        val slot = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
        val before = store.navigation(slot)
        val first = PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1, "first"))
        val command = NavigationCommand(status.generation, status.epoch, UUID.randomUUID(), slot, 0,
            NavigationAction.Put, NavigationCodec.encode(first))
        refuseCommit("navigation", "navigation_receipt", command.operationId) {
            assertEquals(NavigationResult.OutcomeUnknown, store.checkpoint(command))
        }
        assertEquals(before, store.navigation(slot))
        assertEquals(NavigationResult.Durable(command.operationId, 1), store.checkpoint(command))
        val next = first.copy(current = (first.current as ManualLocation).copy(query = "later"))
        val later = command.copy(operationId = UUID.randomUUID(), expectedRevision = 1, payload = NavigationCodec.encode(next))
        assertEquals(NavigationResult.Durable(later.operationId, 2), store.checkpoint(later))
        assertEquals(NavigationResult.Durable(command.operationId, 1), store.checkpoint(command))
        assertEquals(NavigationDecoded.State(next), store.navigation(slot).decoded)
        assertEquals(2L, store.navigation(slot).revision); assertEquals(baseline, store.snapshot())
        trace("COMMIT_RECOVERED gateway=navigation exactRetry=true newerIntentPreserved=true")
    }
}
