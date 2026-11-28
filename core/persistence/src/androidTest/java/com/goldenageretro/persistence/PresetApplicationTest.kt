/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T94 (INV-94).
@RunWith(AndroidJUnit4::class)
class PresetApplicationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private val keys = listOf(SettingKey.ManualFollow, SettingKey.ReducedMotion)
    @Before fun setup() = runBlocking {
        name = "persistence-test-preset-apply-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    private suspend fun edit(key: SettingKey, value: FieldValue) {
        val s = store.snapshot()
        assertTrue(store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(), key.owner,
            listOf(FieldEdit(key, s.fields.getValue(key).revision, value)))) is EditResult.Durable)
    }
    private suspend fun named(selected: List<SettingKey> = keys): NamedPreset {
        val s = store.snapshot(); val id = UUID.randomUUID()
        assertTrue(store.changePreset(PresetCommand(s.generation, s.epoch, id, id, PresetAction.Create, 0,
            "My setup", selected.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) })) is PresetResult.Durable)
        return requireNotNull(store.namedPreset(id))
    }
    private suspend fun change(preset: NamedPreset, action: PresetAction) {
        val s = store.snapshot()
        assertTrue(store.changePreset(PresetCommand(s.generation, s.epoch, UUID.randomUUID(), preset.id,
            action, preset.revision, if (action == PresetAction.Rename) "Renamed" else null,
            if (action == PresetAction.Update) keys.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) }
                else emptyList())) is PresetResult.Durable)
    }
    private suspend fun preview(preset: NamedPreset): ApplyPresetCommand {
        val s = store.snapshot()
        return ApplyPresetCommand(s.generation, s.epoch, UUID.randomUUID(), preset.id, preset.revision,
            preset.current.id, preset.current.fields.keys.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) })
    }
    private suspend fun undo(target: UUID): ScopedUndoCommand {
        val s = store.snapshot(); val row = store.undoHistory().single { it.operationId == target }
        return ScopedUndoCommand(s.generation, s.epoch, UUID.randomUUID(), target, row.revision, row.fields.toList())
    }
    private suspend fun raw(block: (SQLiteConnection) -> Unit) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
            it.execSQL("PRAGMA foreign_keys = ON"); block(it)
        } } finally { store = DurableStore.open(context, name) }
    }
    private suspend fun artwork(seed: Int): Pair<UUID, File> {
        val s = store.snapshot(); val request = AssetImportRequest(s.generation, UUID.randomUUID(), 64, s.epoch)
        val imports = store.assets(); imports.stage(request, ByteArrayInputStream(ByteArray(64) { seed.toByte() }))
        val registered = imports.register(request); val id = requireNotNull(registered.assetId)
        assertTrue(store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, s.fields.getValue(SettingKey.Wallpaper).revision,
                FieldValue.Asset(id), request.operationId)))) is EditResult.Durable)
        val root = DatabaseGenerations.directory(context, name)
        return id to File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${registered.content!!.sha256}/original.blob")
    }
    private suspend fun refs(kind: String, owner: String): Map<String, String> {
        var result = emptyMap<String, String>()
        raw { db -> db.prepare("SELECT slot, assetId FROM asset_reference WHERE ownerKind = ? AND ownerId = ?").use {
            it.bindText(1, kind); it.bindText(2, owner)
            result = buildMap { while (it.step()) put(it.getText(0), it.getText(1)) }
        } }
        return result
    }

    @Test fun crossOwnerApplyUndoAndRedoPreserveUnrelatedFieldsAndSnapshot() = runBlocking {
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(false))
        val p = named()
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        edit(SettingKey.ReducedMotion, FieldValue.BooleanValue(true))
        val command = preview(p)
        edit(SettingKey.UiSound, FieldValue.BooleanValue(false)) // Independent later edit is allowed.
        val before = store.snapshot()
        val applied = store.applyPreset(command) as EditResult.Durable
        val after = store.snapshot()
        assertEquals(before.revision + 1, applied.revision)
        for (key in keys) assertEquals(FieldState(p.current.fields.getValue(key).value, applied.revision), after.fields[key])
        assertEquals(before.fields[SettingKey.UiSound], after.fields[SettingKey.UiSound])
        assertEquals(p, store.namedPreset(p.id))
        val inverse = undo(command.operationId)
        val undone = store.scopedUndo(inverse) as EditResult.Durable
        for (key in keys) assertEquals(FieldState(before.fields.getValue(key).value, undone.revision), store.snapshot().fields[key])
        val redo = undo(inverse.operationId)
        assertTrue(store.scopedUndo(redo) is EditResult.Durable)
        store.close(); store = DurableStore.open(context, name)
        for (key in keys) assertEquals(p.current.fields.getValue(key).value, store.snapshot().fields.getValue(key).value)
        assertEquals(before.fields[SettingKey.UiSound], store.snapshot().fields[SettingKey.UiSound])
    }

    @Test fun renameUpdateDeleteAndWrongSnapshotInvalidateUncommittedPreview() = runBlocking {
        for (action in listOf(PresetAction.Rename, PresetAction.Update, PresetAction.Delete)) {
            val p = named(); val command = preview(p)
            change(p, action)
            val before = store.snapshot()
            assertTrue(store.applyPreset(command) is EditResult.PresetChanged)
            assertEquals(before, store.snapshot())
            if (action == PresetAction.Update) {
                val updated = store.namedPreset(p.id)!!
                assertEquals(p.current, updated.previous)
                assertTrue(store.applyPreset(command.copy(presetRevision = updated.revision)) is EditResult.PresetChanged)
            }
        }
        val p = named(); val command = preview(p)
        assertTrue(store.applyPreset(command.copy(snapshotId = UUID.randomUUID())) is EditResult.PresetChanged)
    }

    @Test fun exactFieldScopeAndCommandShapeAreRequired() = runBlocking {
        val command = preview(named()); val before = store.snapshot()
        for (bad in listOf(command.copy(fields = emptyList()), command.copy(fields = command.fields.take(1)),
            command.copy(fields = command.fields + command.fields.first()),
            command.copy(fields = command.fields + PresetFieldExpectation(SettingKey.UiSound, 0)),
            command.copy(fields = command.fields.map { it.copy(revision = -1) }), command.copy(epoch = 0),
            command.copy(presetRevision = 0), command.copy(operationId = command.snapshotId))) {
            assertEquals(EditResult.InvalidCommand, store.applyPreset(bad)); assertEquals(before, store.snapshot())
        }
        assertEquals(command.digest(), command.copy(fields = command.fields.reversed()).digest())
        assertTrue(store.applyPreset(command) is EditResult.Durable)
    }

    @Test fun laterFieldConflictNeverPartiallyAppliesAndUndoProtectsWholeInverse() = runBlocking {
        val p = named(); val stale = preview(p)
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        val before = store.snapshot(); val history = store.undoHistory()
        assertTrue(store.applyPreset(stale) is EditResult.Conflict)
        assertEquals(before, store.snapshot()); assertEquals(history, store.undoHistory())
        val fresh = preview(p); assertTrue(store.applyPreset(fresh) is EditResult.Durable)
        val inverse = undo(fresh.operationId)
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(false))
        val later = store.snapshot()
        assertTrue(store.scopedUndo(inverse) is EditResult.Conflict)
        assertEquals(later, store.snapshot())
        val protected = store.undoHistory().single { it.operationId == fresh.operationId }
        assertTrue(protected.protectedRecovery); assertEquals(setOf(SettingKey.ManualFollow), protected.conflicts)
        assertTrue(store.scopedUndo(inverse) is EditResult.Conflict)
    }

    @Test fun scopedUndoCannotWidenScopeOrDiscardOrdinaryHistory() = runBlocking {
        val command = preview(named()); assertTrue(store.applyPreset(command) is EditResult.Durable)
        val inverse = undo(command.operationId); val before = store.snapshot()
        for (bad in listOf(inverse.copy(fields = keys.take(1)), inverse.copy(fields = keys + SettingKey.UiSound),
            inverse.copy(fields = keys + keys.first()), inverse.copy(targetRevision = inverse.targetRevision + 1),
            inverse.copy(fields = emptyList()), inverse.copy(action = EditAction.SetFields))) {
            assertEquals(EditResult.InvalidCommand, store.scopedUndo(bad)); assertEquals(before, store.snapshot())
        }
        assertEquals(inverse.digest(), inverse.copy(fields = inverse.fields.reversed()).digest())
        assertEquals(EditResult.UndoUnavailable, store.scopedUndo(inverse.copy(action = EditAction.DiscardUndo)))
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        assertTrue(store.scopedUndo(inverse) is EditResult.Conflict)
        val fields = store.snapshot().fields
        val discard = inverse.copy(operationId = UUID.randomUUID(), action = EditAction.DiscardUndo)
        val result = store.scopedUndo(discard)
        assertTrue(result is EditResult.Durable); assertEquals(result, store.scopedUndo(discard))
        assertEquals(fields, store.snapshot().fields)
        assertFalse(store.undoHistory().any { it.operationId == command.operationId || it.operationId == discard.operationId })
        assertEquals(EditResult.UndoUnavailable, store.scopedUndo(inverse))
    }

    @Test fun ordinarySingleOwnerCommandCannotUndoMultiOwnerApplication() = runBlocking {
        val command = preview(named()); assertTrue(store.applyPreset(command) is EditResult.Durable)
        val s = store.snapshot()
        assertEquals(EditResult.InvalidCommand, store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(),
            "manual", emptyList(), EditAction.Undo, command.operationId)))
        assertEquals(s, store.snapshot()); assertTrue(store.scopedUndo(undo(command.operationId)) is EditResult.Durable)
    }

    @Test fun knownApplyAndUndoRetryAfterNewerEditsAndPresetDeletionNeverReplay() = runBlocking {
        val p = named(); val command = preview(p); val applied = store.applyPreset(command)
        val inverse = undo(command.operationId); val undone = store.scopedUndo(inverse)
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true)); change(p, PresetAction.Delete)
        val before = store.snapshot(); val history = store.undoHistory()
        assertEquals(applied, store.applyPreset(command.copy(fields = command.fields.reversed())))
        assertEquals(undone, store.scopedUndo(inverse))
        assertEquals(before, store.snapshot()); assertEquals(history, store.undoHistory())
        assertEquals(EditResult.OperationIdReused, store.applyPreset(command.copy(presetRevision = p.revision + 1)))
        assertEquals(EditResult.OperationIdReused, store.scopedUndo(inverse.copy(targetRevision = inverse.targetRevision + 1)))
        assertEquals(EditResult.InvalidCommand, store.scopedUndo(inverse.copy(operationId = command.operationId)))
        assertEquals(EditResult.OperationIdReused, store.scopedUndo(inverse.copy(operationId = command.operationId,
            targetOperationId = UUID.randomUUID())))
    }

    @Test fun artworkApplyUndoAndPresetDeleteKeepIndependentOwnersAndOriginals() = runBlocking {
        val a = artwork(7); val p = named(keys + SettingKey.Wallpaper)
        val b = artwork(9); val command = preview(p)
        assertTrue(store.applyPreset(command) is EditResult.Durable)
        val slot = SettingKey.Wallpaper.wire
        assertEquals(mapOf(slot to a.first.toString()), refs("Current", "global"))
        assertEquals(mapOf(slot to a.first.toString()), refs("Named", p.current.id.toString()))
        assertEquals(mapOf(slot to b.first.toString()), refs("Undo", command.operationId.toString()))
        change(p, PresetAction.Delete)
        val inverse = undo(command.operationId); assertTrue(store.scopedUndo(inverse) is EditResult.Durable)
        assertEquals(mapOf(slot to b.first.toString()), refs("Current", "global"))
        assertEquals(mapOf(slot to a.first.toString()), refs("Undo", inverse.operationId.toString()))
        assertTrue(refs("Named", p.current.id.toString()).isEmpty())
        assertArrayEquals(ByteArray(64) { 7 }, a.second.readBytes()); assertArrayEquals(ByteArray(64) { 9 }, b.second.readBytes())
    }

    @Test fun sqlReceiptFailureRollsBackApplyAndUndoIncludingAssetOwnership() = runBlocking {
        val a = artwork(3); val p = named(keys + SettingKey.Wallpaper); val b = artwork(4)
        val command = preview(p); val before = store.snapshot(); val history = store.undoHistory()
        raw { it.execSQL("CREATE TRIGGER reject_apply BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'fixture receipt failure'); END") }
        assertEquals(EditResult.OutcomeUnknown, store.applyPreset(command))
        assertEquals(before, store.snapshot()); assertEquals(history, store.undoHistory())
        assertEquals(mapOf(SettingKey.Wallpaper.wire to b.first.toString()), refs("Current", "global"))
        assertTrue(refs("Undo", command.operationId.toString()).isEmpty())
        raw { it.execSQL("DROP TRIGGER reject_apply") }
        assertTrue(store.applyPreset(command) is EditResult.Durable)
        val inverse = undo(command.operationId); val applied = store.snapshot(); val appliedHistory = store.undoHistory()
        raw { it.execSQL("CREATE TRIGGER reject_undo BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'fixture receipt failure'); END") }
        assertEquals(EditResult.OutcomeUnknown, store.scopedUndo(inverse))
        assertEquals(applied, store.snapshot()); assertEquals(appliedHistory, store.undoHistory())
        assertEquals(mapOf(SettingKey.Wallpaper.wire to a.first.toString()), refs("Current", "global"))
        assertEquals(mapOf(SettingKey.Wallpaper.wire to b.first.toString()), refs("Undo", command.operationId.toString()))
        assertTrue(refs("Undo", inverse.operationId.toString()).isEmpty())
        raw { it.execSQL("DROP TRIGGER reject_undo") }
        assertTrue(store.scopedUndo(inverse) is EditResult.Durable)
    }

    @Test fun missingManagedAssetRefusesBeforeAnyFieldWrite() = runBlocking {
        val p = named(keys + SettingKey.Wallpaper); val command = preview(p)
        raw { it.prepare("UPDATE preset_field SET value = ? WHERE snapshotId = ? AND fieldKey = ?").use { sql ->
            sql.bindText(1, UUID.randomUUID().toString()); sql.bindText(2, p.current.id.toString())
            sql.bindText(3, SettingKey.Wallpaper.wire); sql.step()
        } }
        val before = store.snapshot()
        assertEquals(EditResult.AssetUnavailable, store.applyPreset(command)); assertEquals(before, store.snapshot())
    }

    @Test fun wrongGenerationAndRetiredEpochCannotApplyOrUndo() = runBlocking {
        val p = named(); val command = preview(p)
        assertEquals(EditResult.WrongGeneration, store.applyPreset(command.copy(generation = UUID.randomUUID())))
        assertTrue(store.applyPreset(command) is EditResult.Durable)
        val inverse = undo(command.operationId)
        assertEquals(EditResult.WrongGeneration, store.scopedUndo(inverse.copy(generation = UUID.randomUUID())))
        raw { it.execSQL("UPDATE store_meta SET receiptCount = 50000 WHERE id = 1") }
        assertEquals(EditResult.OutcomeExpired, store.scopedUndo(inverse))
        assertEquals(EditResult.OutcomeExpired, store.applyPreset(command)) // Retired receipt cannot replay.
        val current = store.snapshot()
        assertTrue(store.scopedUndo(inverse.copy(epoch = current.epoch, operationId = UUID.randomUUID())) is EditResult.Durable)
    }

    @Test fun busyRecoveryAndClosedReturnWithoutQueueingNewWork() = runBlocking {
        val command = preview(named()); assertTrue(store.applyPreset(command) is EditResult.Durable)
        val fresh = command.copy(operationId = UUID.randomUUID()); val inverse = undo(command.operationId)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val blocking = async(Dispatchers.IO) { store.assetTransaction { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) } }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            assertEquals(EditResult.Busy, store.applyPreset(fresh)); assertEquals(EditResult.Busy, store.scopedUndo(inverse))
        } finally { release.countDown(); blocking.await() }
        store.inspectRecovery()
        assertEquals(EditResult.RecoveryRequired, store.applyPreset(fresh)); assertEquals(EditResult.RecoveryRequired, store.scopedUndo(inverse))
        store.cancelRecoveryInspection(); store.close()
        assertEquals(EditResult.Closed, store.applyPreset(fresh)); assertEquals(EditResult.Closed, store.scopedUndo(inverse))
    }

    @Test fun recoveryPreservesAppliedFieldsAndScopedInverseButRejectsOldGeneration() = runBlocking {
        val p = named()
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        edit(SettingKey.ReducedMotion, FieldValue.BooleanValue(false))
        val before = store.snapshot().fields
        val command = preview(p); assertTrue(store.applyPreset(command) is EditResult.Durable)
        val inverse = undo(command.operationId); val applied = store.snapshot().fields
        val history = store.undoHistory()
        val source = store.inspectRecovery().candidates.single()
        store.recover(source, UUID.randomUUID())
        assertEquals(applied, store.snapshot().fields); assertEquals(history, store.undoHistory())
        assertEquals(p, store.namedPreset(p.id))
        assertEquals(EditResult.WrongGeneration, store.applyPreset(command))
        assertEquals(EditResult.WrongGeneration, store.scopedUndo(inverse))
        val current = store.snapshot()
        assertTrue(store.scopedUndo(inverse.copy(generation = current.generation, epoch = current.epoch,
            operationId = UUID.randomUUID())) is EditResult.Durable)
        for (key in keys) assertEquals(before.getValue(key).value, store.snapshot().fields.getValue(key).value)
    }

    @Test fun impossibleCurrentRevisionCannotBecomeAnAcknowledgedInverse() = runBlocking {
        val p = named()
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        val command = preview(p)
        raw { it.execSQL("UPDATE user_field SET revision = 999999 WHERE fieldKey = 'manual.preference.follow'") }
        val before = store.snapshot(); val history = store.undoHistory()
        assertEquals(EditResult.OutcomeUnknown, store.applyPreset(command.copy(fields = command.fields.map {
            if (it.key == SettingKey.ManualFollow) it.copy(revision = 999999) else it
        })))
        assertEquals(before, store.snapshot()); assertEquals(history, store.undoHistory())
    }
}
