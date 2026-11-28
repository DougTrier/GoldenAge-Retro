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
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageFailureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var baseline: StoreSnapshot
    private val failures = CopyOnWriteArrayList<Exception>()
    private var originalPageLimit: Long? = null
    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("ENGINE_FIXTURE_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }
    private fun trace(value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$value\n") })
    }

    @Before fun setup(): Unit = runBlocking {
        name = "persistence-test-storage-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val initial = store.snapshot()
        val first = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        check(store.edit(first) is EditResult.Durable)
        baseline = store.snapshot()
        TransactionProbe.onFailure = { failures += it }
    }
    @After fun cleanup(): Unit = runBlocking {
        TransactionProbe.onFailure = {}; TransactionProbe.onStep = { _, _ -> }
        if (::store.isInitialized) store.close()
    }
    private suspend fun PooledConnection.number(sql: String): Long = usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun capGrowth() {
        store.assetTransaction {
            originalPageLimit = number("PRAGMA max_page_count")
            val pages = number("PRAGMA page_count"); val size = number("PRAGMA page_size")
            check(pages > 0 && pages * size < 4 * 1024 * 1024 && size <= 8192)
            check(number("PRAGMA freelist_count") == 0L)
            check(number("PRAGMA max_page_count = $pages") == pages)
            trace("ENGINE_FIXTURE FULL page_count=$pages page_size=$size cap=${number("PRAGMA max_page_count")}")
        }
    }
    private suspend fun denyWrites() {
        store.assetTransaction { execSQL("PRAGMA query_only = ON"); check(number("PRAGMA query_only") == 1L) }
    }
    private suspend fun reopen() {
        store.close(); store = DurableStore.open(context, name)
        originalPageLimit?.let { cap -> store.assetTransaction { check(number("PRAGMA max_page_count = $cap") == cap) } }
        val policy = store.snapshot().writerPolicy
        assertEquals(2L, policy.synchronous); assertEquals(1L, policy.foreignKeys); assertEquals("wal", policy.journal)
        trace("ENGINE_RECOVERY writer=$policy")
    }
    private fun observed(code: Int) {
        val all = failures.flatMap { listOf(it) + listOfNotNull(it.cause) + it.suppressed.toList() }
        all.forEach { trace("ENGINE_FAILURE ${it.javaClass.name}: ${it.message}") }
        assertTrue("Expected actual SQLite result $code, got $all", all.any {
            it is SQLiteException && Regex("^Error code: $code(?:,|$)").containsMatchIn(it.message.orEmpty())
        })
    }
    private suspend fun receipt(id: UUID) = store.assetTransaction { OperationReceipts.find(this, id) }
    private fun scalar(revision: Long = 1, value: Boolean = true) = EditCommand(baseline.generation, baseline.epoch,
        UUID.randomUUID(), SettingKey.ManualFollow.owner, listOf(FieldEdit(SettingKey.ManualFollow, revision, value)))
    private suspend fun retryPreservesLater(command: EditCommand) {
        assertEquals(EditResult.Durable(command.operationId, 2), store.edit(command))
        assertEquals(FieldState(true, 2), store.snapshot().fields[SettingKey.ManualFollow])
        val later = scalar(2, false); assertEquals(EditResult.Durable(later.operationId, 3), store.edit(later))
        assertEquals(EditResult.Durable(command.operationId, 2), store.edit(command))
        assertEquals(FieldState(false, 3), store.snapshot().fields[SettingKey.ManualFollow])
        assertEquals(3, store.undoHistory().size)
    }

    @Test fun sqliteFullDraftReplacementRollsBackAndExactRetryRetainsLaterDraft(): Unit = runBlocking {
        val id = UUID.randomUUID(); val workspace = UUID.randomUUID()
        val first = StoreDraftCommand(baseline.generation, baseline.epoch, id, id, 0,
            DraftContent(workspace, DraftKind.IncompleteInput, listOf(DraftField(SettingKey.ManualFollow, 1, "kept", DraftProblem.Incomplete))))
        assertEquals(DraftResult.Durable(id, 2), store.storeDraft(first))
        val kept = store.draft(id); val before = store.snapshot(); val undo = store.undoHistory()
        val replacement = first.copy(operationId = UUID.randomUUID(), expectedRevision = 2,
            content = first.content.copy(fields = listOf(first.content.fields.single().copy(raw = "x".repeat(12_000)))))
        capGrowth()
        assertEquals(DraftResult.OutcomeUnknown, store.storeDraft(replacement)); observed(13)
        reopen(); assertEquals(before, store.snapshot()); assertEquals(kept, store.draft(id)); assertEquals(undo, store.undoHistory())
        assertNull(receipt(replacement.operationId))
        assertEquals(DraftResult.Durable(replacement.operationId, 3), store.storeDraft(replacement))
        val later = replacement.copy(operationId = UUID.randomUUID(), expectedRevision = 3, content = first.content)
        assertEquals(DraftResult.Durable(later.operationId, 4), store.storeDraft(later))
        assertEquals(DraftResult.Durable(replacement.operationId, 3), store.storeDraft(replacement))
        assertEquals("kept", store.draft(id)!!.content.fields.single().raw); assertEquals(4L, store.draft(id)!!.revision)
    }

    @Test fun sqliteFullQueuedNavigationRetainsPriorCheckpointAndExactRetryDoesNotRevertNewer(): Unit = runBlocking {
        val slot = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
        val small = PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1, "kept"))
        val status = store.navigationStatus()
        val first = NavigationCommand(status.generation, status.epoch, UUID.randomUUID(), slot, 0,
            NavigationAction.Put, NavigationCodec.encode(small))
        assertTrue(store.checkpoint(first) is NavigationResult.Durable)
        val before = store.navigation(slot); val settings = store.snapshot()
        val queue = store.checkpoints(); val handle = (queue.open(slot, UUID.randomUUID()) as NavigationOpen.Opened).handle
        val large = small.copy(history = List(12) { (small.current as ManualLocation).copy(query = "x".repeat(1024)) })
        val plan = NavigationPlan(status.generation, status.epoch, UUID.randomUUID(), NavigationRevision.At(1), NavigationCodec.encode(large))
        capGrowth()
        val outcome = (queue.submit(handle, plan) as NavigationAdmission.Accepted).ticket.await()
        assertEquals(NavigationResult.OutcomeUnknown, outcome.result); observed(13)
        assertEquals(before, handle.current.value.snapshot)
        reopen(); assertEquals(before, store.navigation(slot)); assertEquals(settings, store.snapshot())
        assertEquals(1, store.undoHistory().size)
        val command = requireNotNull(outcome.command)
        assertEquals(NavigationResult.Durable(command.operationId, 2), store.checkpoint(command))
        val later = command.copy(operationId = UUID.randomUUID(), expectedRevision = 2, payload = first.payload)
        assertEquals(NavigationResult.Durable(later.operationId, 3), store.checkpoint(later))
        assertEquals(NavigationResult.Durable(command.operationId, 2), store.checkpoint(command))
        assertEquals(NavigationDecoded.State(small), store.navigation(slot).decoded)
        assertEquals(3L, store.navigation(slot).revision)
    }

    @Test fun sqliteReadonlyScalarWriteKeepsReceiptAndUndoAbsentUntilExplicitRetry(): Unit = runBlocking {
        val command = scalar(); denyWrites()
        assertEquals(EditResult.OutcomeUnknown, store.edit(command)); observed(8)
        reopen(); assertEquals(baseline, store.snapshot()); assertNull(receipt(command.operationId)); assertEquals(1, store.undoHistory().size)
        retryPreservesLater(command)
    }

    @Test fun sqliteReadonlyPresetCreateCannotAcknowledgeAnAbsentSnapshot(): Unit = runBlocking {
        val id = UUID.randomUUID(); val command = PresetCommand(baseline.generation, baseline.epoch, id, id,
            PresetAction.Create, 0, "Synthetic preset", listOf(PresetFieldExpectation(SettingKey.ManualFollow, 1)))
        denyWrites(); assertEquals(PresetResult.OutcomeUnknown, store.changePreset(command)); observed(8)
        reopen(); assertEquals(baseline, store.snapshot()); assertNull(store.namedPreset(id)); assertNull(receipt(id))
        assertEquals(PresetResult.Durable(id, 2), store.changePreset(command))
        assertEquals(FieldState(false, 1), store.namedPreset(id)!!.current.fields[SettingKey.ManualFollow])
        assertEquals(PresetResult.Durable(id, 2), store.changePreset(command)); assertEquals(2L, store.snapshot().revision)
        assertEquals(1, store.undoHistory().size)
    }

    @Test fun independentSqliteWriterProducesBusyWithoutPartialEditOrAutomaticReplay(): Unit = runBlocking {
        withTimeout(10_000) {
            val command = scalar()
            BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { blocker ->
                // Bound only fixture lock acquisition; the tested application's policy is unchanged.
                blocker.execSQL("PRAGMA busy_timeout = 2000")
                blocker.execSQL("BEGIN IMMEDIATE")
                trace("ENGINE_FIXTURE BUSY externalWriterAcquired=true setupBusyTimeoutMs=2000")
                try { assertEquals(EditResult.OutcomeUnknown, store.edit(command)); observed(5) }
                finally { blocker.execSQL("ROLLBACK") }
            }
            reopen(); assertEquals(baseline, store.snapshot()); assertNull(receipt(command.operationId))
            retryPreservesLater(command)
        }
    }

    @Test fun queuedReadonlyFailureRetainsDesiredCommandAndMarksObservationStale(): Unit = runBlocking {
        withTimeout(10_000) {
            val queue = store.edits()
            val plan = EditPlan(baseline.generation, baseline.epoch, UUID.randomUUID(), UUID.randomUUID(), SettingKey.ManualFollow.owner,
                listOf(PlannedField(SettingKey.ManualFollow, RevisionCondition.At(1), true)))
            denyWrites()
            val outcome = (queue.submit(plan) as EditAdmission.Accepted).ticket.await()
            assertEquals(EditResult.OutcomeUnknown, outcome.result); assertNull(outcome.snapshot); observed(8)
            assertTrue(queue.current.value.refreshFailed); assertEquals(baseline, queue.current.value.snapshot)
            assertEquals(FieldValue.BooleanValue(true), outcome.command!!.changes.single().value)
            reopen(); assertEquals(baseline, store.snapshot()); assertNull(receipt(plan.operationId))
            retryPreservesLater(requireNotNull(outcome.command))
        }
    }
}
