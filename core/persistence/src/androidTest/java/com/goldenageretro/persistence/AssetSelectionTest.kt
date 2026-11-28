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
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssetSelectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var assets: AssetImports
    @Before fun setup() = runBlocking {
        name = "persistence-test-selection-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); assets = store.assets()
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }
    private suspend fun original(seed: Int): AssetImportState {
        val current = store.snapshot()
        val request = AssetImportRequest(current.generation, UUID.randomUUID(), 32, current.epoch)
        assets.stage(request, ByteArrayInputStream(ByteArray(32) { seed.toByte() }))
        return assets.register(request)
    }
    private suspend fun command(vararg changes: FieldEdit): EditCommand {
        val current = store.snapshot()
        return EditCommand(current.generation, current.epoch, UUID.randomUUID(), "appearance", changes.toList())
    }
    private suspend fun select(asset: AssetImportState, key: SettingKey = SettingKey.Wallpaper): EditCommand {
        val revision = store.snapshot().fields.getValue(key).revision
        val command = command(FieldEdit(key, revision, FieldValue.Asset(requireNotNull(asset.assetId)), asset.request.operationId))
        assertTrue(store.edit(command) is EditResult.Durable)
        return command
    }
    private suspend fun undo(target: EditCommand): EditCommand {
        val current = store.snapshot()
        return EditCommand(current.generation, current.epoch, UUID.randomUUID(), "appearance", emptyList(), EditAction.Undo, target.operationId)
    }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); assets = store.assets() }
    private suspend fun raw(sql: String) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
            it.execSQL("PRAGMA foreign_keys = ON"); it.execSQL(sql)
        } } finally { store = DurableStore.open(context, name); assets = store.assets() }
    }
    private suspend fun assertReferences(asset: AssetImportState, current: Long, undo: Long, imports: Long = 0) {
        val protection = assets.protection(requireNotNull(asset.assetId))
        assertEquals(current, protection.references[AssetOwnerKind.Current] ?: 0)
        assertEquals(undo, protection.references[AssetOwnerKind.Undo] ?: 0)
        assertEquals(imports, protection.imports)
    }

    @Test fun replacementResetAndReopenKeepCurrentAndUndoOwnershipInOneTransaction() = runBlocking {
        val first = original(1); select(first)
        assertReferences(first, 1, 0)
        assertTrue(assets.inspect().isEmpty())
        val second = original(2); select(second)
        assertReferences(first, 0, 1); assertReferences(second, 1, 0)
        val reset = command(FieldEdit(SettingKey.Wallpaper, 2, null))
        assertTrue(store.edit(reset) is EditResult.Durable)
        reopen()
        assertEquals(FieldState(null, 3), store.snapshot().fields[SettingKey.Wallpaper])
        assertReferences(first, 0, 1); assertReferences(second, 0, 1)
        assertEquals(AssetImportPhase.Consumed, assets.register(first.request).phase)
    }

    @Test fun assetUndoAndUndoOfUndoTransferReferencesWithoutReplayingImport() = runBlocking {
        val first = original(1); select(first)
        val second = original(2); val replacement = select(second)
        val restore = undo(replacement)
        assertTrue(store.edit(restore) is EditResult.Durable)
        assertEquals(FieldState(FieldValue.Asset(requireNotNull(first.assetId)), 3), store.snapshot().fields[SettingKey.Wallpaper])
        assertReferences(first, 1, 0); assertReferences(second, 0, 1)
        val redo = undo(restore)
        assertTrue(store.edit(redo) is EditResult.Durable)
        assertReferences(first, 0, 1); assertReferences(second, 1, 0)
        assertTrue(assets.inspect().isEmpty())
        reopen()
        assertEquals(FieldState(FieldValue.Asset(requireNotNull(second.assetId)), 4), store.snapshot().fields[SettingKey.Wallpaper])
    }

    @Test fun compoundConflictCannotPartiallySelectOrConsumeAnotherImport() = runBlocking {
        val first = original(1); select(first)
        val second = original(2)
        val command = command(FieldEdit(SettingKey.ManualCover, 0, FieldValue.Asset(requireNotNull(second.assetId)), second.request.operationId),
            FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(second.assetId))))
        val before = store.snapshot()
        assertEquals(EditResult.Conflict(SettingKey.Wallpaper, 1), store.edit(command))
        assertEquals(before, store.snapshot())
        assertEquals(AssetImportPhase.Registered, assets.register(second.request).phase)
        assertReferences(first, 1, 0); assertReferences(second, 0, 0, 1)
    }

    @Test fun wrongTypeOwnerUnknownAssetAndMismatchedImportAreRejected() = runBlocking {
        val first = original(1); val second = original(2)
        val before = store.snapshot()
        assertEquals(EditResult.InvalidCommand, store.edit(command(FieldEdit(SettingKey.Wallpaper, 0, true))))
        assertEquals(EditResult.InvalidCommand, store.edit(command(FieldEdit(SettingKey.ManualFollow, 0, FieldValue.Asset(requireNotNull(first.assetId))))))
        assertEquals(EditResult.AssetUnavailable, store.edit(command(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(UUID.randomUUID())))))
        assertEquals(EditResult.ImportMismatch, store.edit(command(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(first.assetId)), second.request.operationId))))
        assertEquals(before, store.snapshot())
        assertEquals(2, assets.inspect().size)
    }

    @Test fun lateEditAndImportRetriesCannotReplaceANewerSelection() = runBlocking {
        val first = original(1); val command = select(first)
        val second = original(2); select(second)
        val before = store.snapshot()
        assertEquals(EditResult.Durable(command.operationId, 1), store.edit(command))
        val forbidden = object : ByteArrayInputStream(byteArrayOf()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = error("Consumed request must not read")
        }
        assertEquals(AssetImportPhase.Consumed, assets.stage(first.request, forbidden).phase)
        assertEquals(before, store.snapshot())
        assertEquals(EditResult.ImportMismatch, store.edit(command.copy(operationId = UUID.randomUUID(), changes =
            listOf(FieldEdit(SettingKey.Wallpaper, 2, FieldValue.Asset(requireNotNull(first.assetId)), first.request.operationId)))))
    }

    @Test fun receiptFailureRollsBackValuesReferencesInverseAndJournalHandoff() = runBlocking {
        val first = original(1); select(first)
        val second = original(2)
        val command = command(FieldEdit(SettingKey.Wallpaper, 1, FieldValue.Asset(requireNotNull(second.assetId)), second.request.operationId))
        val before = store.snapshot()
        raw("CREATE TRIGGER reject_receipt BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'fixture receipt failure'); END")
        assertEquals(EditResult.OutcomeUnknown, store.edit(command))
        assertEquals(before, store.snapshot())
        assertReferences(first, 1, 0); assertReferences(second, 0, 0, 1)
        assertEquals(1, store.undoHistory().size)
        raw("DROP TRIGGER reject_receipt")
        assertTrue(store.edit(command) is EditResult.Durable)
        assertReferences(first, 0, 1); assertReferences(second, 1, 0)
    }

    @Test fun ordinaryPruningAndProtectedConflictDiscardReleaseOnlyTheirUndoReferences() = runBlocking {
        val first = original(1); select(first)
        val second = original(2); val replaced = select(second)
        val third = original(3); select(third)
        assertTrue(store.edit(undo(replaced)) is EditResult.Conflict)
        raw("UPDATE undo_operation SET createdAtMillis = 0")
        assertEquals(replaced.operationId, store.undoHistory().single().operationId)
        assertReferences(first, 0, 1); assertReferences(second, 0, 0); assertReferences(third, 1, 0)
        val discard = undo(replaced).copy(action = EditAction.DiscardUndo)
        assertTrue(store.edit(discard) is EditResult.Durable)
        assertReferences(first, 0, 0); assertReferences(third, 1, 0)
        // Unreferenced originals remain preserved; no file-deletion path was introduced.
        assertEquals(AssetImportPhase.Consumed, assets.register(first.request).phase)
    }

    @Test fun typedPresentationFallbackAndQueueKeepDesiredAssetIdentity() = runBlocking {
        val asset = original(1)
        val initial = store.snapshot()
        val id = UUID.randomUUID()
        var presentation = EditPresentation.from(initial, SettingKey.Wallpaper).pending(id, FieldValue.Asset(requireNotNull(asset.assetId)))
        val plan = EditPlan(initial.generation, initial.epoch, id, UUID.randomUUID(), "appearance",
            listOf(PlannedField(SettingKey.Wallpaper, RevisionCondition.At(0), FieldValue.Asset(requireNotNull(asset.assetId)), asset.request.operationId)))
        val admitted = store.edits().submit(plan) as EditAdmission.Accepted
        presentation = presentation.completed(id, admitted.ticket.await())
        assertEquals(WriteStatus.Kept, presentation.status)
        assertEquals(FieldValue.Asset(requireNotNull(asset.assetId)), presentation.desired)
        assertEquals(FieldValue.Unset, presentation.effective(FieldValue.Unset, FieldValue.Unset))
        assertEquals(FieldValue.Asset(requireNotNull(asset.assetId)), presentation.durable.value)
    }

    @Test fun repeatedDeduplicatedHandoffsReleaseBothJournalAndPrivateStagingCapacity() = runBlocking {
        val first = original(9); select(first)
        repeat(8) {
            val duplicate = original(9)
            assertEquals(first.assetId, duplicate.assetId)
            select(duplicate)
            assertTrue(assets.inspect().isEmpty())
        }
        assertReferences(first, 1, 8)
        assertEquals(AssetImportPhase.Consumed, assets.register(first.request).phase)
    }

    @Test fun legacyBooleanCanonicalBytesRemainExactlyCompatible() {
        val expected = listOf("7e2826a0fa92d4e4f09a5b3088c9d27c58be375aa46588110dc9841c2645d3a4",
            "474228a1835bc7fdb4d4abb1816a062278535086b0e87db17f29f8b6ab8c0656",
            "e2d2e1b30298ad19de749ec5f247167e6f29a7abc3039f5ec45ab63110d10cde")
        for ((index, value) in listOf(null, false, true).withIndex()) {
            val command = EditCommand(UUID.fromString("11111111-1111-4111-8111-111111111111"), 7,
                UUID.fromString("22222222-2222-4222-8222-222222222222"), "manual",
                listOf(FieldEdit(SettingKey.ManualFollow, 9, value)))
            assertEquals(expected[index], command.canonicalDigest())
        }
    }

    @Test fun terminalLimitRetiresEpochBeforePruningWithoutDiscardingUnfinishedJobs() = runBlocking {
        val consumed = original(1); select(consumed)
        val unfinished = original(2)
        val old = store.snapshot()
        // Actual50k bounded terminal/unfinished records; synthetic IDs/content, no personal data.
        raw("WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x < 49998) INSERT INTO asset_import(operationId,generation,maxBytes,phase,sha256,bytes,assetId,epoch) SELECT printf('00000000-0000-0000-0000-%012x',x), '${old.generation}',32,CASE WHEN x % 2 = 0 THEN 'Discarded' ELSE 'Consumed' END,'${consumed.content!!.sha256}',32,'${consumed.assetId}',${old.epoch} FROM n")
        val request = AssetImportRequest(old.generation, UUID.randomUUID(), 32, old.epoch)
        var expired = false
        try { assets.stage(request, ByteArrayInputStream(byteArrayOf(1))) } catch (_: ImportEpochExpired) { expired = true }
        assertTrue(expired)
        assertEquals(old.epoch + 1, store.snapshot().epoch)
        assertEquals(old.fields, store.snapshot().fields)
        assertEquals(unfinished, assets.register(unfinished.request))
        val pruned = consumed.request.copy(operationId = UUID.fromString("00000000-0000-0000-0000-000000000001"))
        expired = false
        try { assets.stage(pruned, ByteArrayInputStream(byteArrayOf(2))) } catch (_: ImportEpochExpired) { expired = true }
        assertTrue(expired)
        val fresh = request.copy(epoch = store.snapshot().epoch)
        assertEquals(AssetImportPhase.Staged, assets.stage(fresh, ByteArrayInputStream(byteArrayOf(3))).phase)
    }
}
