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

// T-case coverage (baseline 649): T93 (INV-93), T94 (INV-94).
@RunWith(AndroidJUnit4::class)
class PresetsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    @Before fun setup() = runBlocking {
        name = "persistence-test-presets-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); store.snapshot(); Unit
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }
    private suspend fun create(label: String = "My setup", keys: List<SettingKey> = listOf(SettingKey.ManualFollow)): PresetCommand {
        val s = store.snapshot(); val id = UUID.randomUUID()
        return PresetCommand(s.generation, s.epoch, id, id, PresetAction.Create, 0, label,
            keys.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) })
    }
    private suspend fun change(id: UUID, action: PresetAction, label: String? = null,
        keys: List<SettingKey> = emptyList()): PresetCommand {
        val s = store.snapshot(); val p = requireNotNull(store.namedPreset(id))
        return PresetCommand(s.generation, s.epoch, UUID.randomUUID(), id, action, p.revision, label,
            keys.map { PresetFieldExpectation(it, s.fields.getValue(it).revision) })
    }
    private suspend fun edit(key: SettingKey, value: FieldValue) {
        val s = store.snapshot()
        assertTrue(store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(), key.owner,
            listOf(FieldEdit(key, s.fields.getValue(key).revision, value)))) is EditResult.Durable)
    }
    private suspend fun raw(block: (SQLiteConnection) -> Unit) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
            it.execSQL("PRAGMA foreign_keys = ON"); block(it)
        } } finally { store = DurableStore.open(context, name) }
    }
    private suspend fun count(table: String): Long {
        var value = -1L
        raw { db -> db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); value = it.getLong(0) } }
        return value
    }
    private suspend fun named(command: PresetCommand): NamedPreset {
        assertTrue(store.changePreset(command) is PresetResult.Durable)
        return requireNotNull(store.namedPreset(command.presetId))
    }
    private suspend fun artwork(seed: Int): Pair<UUID, File> {
        val s = store.snapshot(); val request = AssetImportRequest(s.generation, UUID.randomUUID(), 64, s.epoch)
        val imports = store.assets(); imports.stage(request, ByteArrayInputStream(ByteArray(64) { seed.toByte() }))
        val registered = imports.register(request); val id = requireNotNull(registered.assetId)
        assertTrue(store.edit(EditCommand(s.generation, s.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, s.fields.getValue(SettingKey.Wallpaper).revision, FieldValue.Asset(id), request.operationId)))) is EditResult.Durable)
        val root = DatabaseGenerations.directory(context, name)
        return id to File(context.noBackupFilesDir, "assets-${root.name.removePrefix("database-")}/objects/${registered.content!!.sha256}/original.blob")
    }

    @Test fun namingCapturesOnlyDurableSelectedFieldsWithoutChangingWorkingState() = runBlocking {
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(false))
        val before = store.snapshot()
        val command = create(keys = listOf(SettingKey.ManualFollow, SettingKey.ReducedMotion, SettingKey.Wallpaper))
        val preset = named(command)
        assertEquals(before.fields.filterKeys { key -> command.fields.any { it.key == key } }, preset.current.fields)
        assertEquals(before.revision, preset.current.capturedRevision)
        assertEquals(before.fields, store.snapshot().fields)
        assertEquals(1, store.undoHistory().size) // Naming is not a field edit.
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(true))
        assertEquals(preset, store.namedPreset(preset.id))
        store.close(); store = DurableStore.open(context, name)
        assertEquals(preset, store.namedPreset(preset.id))
    }

    @Test fun updatesRetainExactlyCurrentAndPreviousImmutableScopes() = runBlocking {
        val original = named(create())
        edit(SettingKey.ManualFollow, FieldValue.BooleanValue(false))
        val second = named(change(original.id, PresetAction.Update, keys = listOf(SettingKey.ManualFollow)))
        assertEquals(original.current, second.previous)
        val third = named(change(original.id, PresetAction.Update, keys = listOf(SettingKey.UiSound)))
        assertEquals(second.current, third.previous); assertEquals(setOf(SettingKey.UiSound), third.current.fields.keys)
        assertEquals(2L, count("preset_snapshot")); assertEquals(2L, count("preset_field"))
        assertEquals(FieldValue.BooleanValue(false), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
    }

    @Test fun duplicateNamesAndUnicodeAreLabelsWhileInvalidBoundsReject() = runBlocking {
        val title = "Español 日本語 中文 🎮"
        val first = named(create(title)); val second = named(create(title))
        assertNotEquals(first.id, second.id); assertEquals(title, second.name)
        assertEquals("🎮".repeat(80), named(create("🎮".repeat(80))).name)
        for (invalid in listOf("", "  ", "x\ny", "a".repeat(81), "\uD800")) {
            assertEquals(PresetResult.Invalid, store.changePreset(create(invalid)))
        }
        assertEquals(3, store.namedPresets().size)
    }

    @Test fun staleSelectedFieldsAndPresetRevisionsCannotCaptureOrOverwrite() = runBlocking {
        val stale = create(); edit(SettingKey.ManualFollow, FieldValue.BooleanValue(false))
        assertTrue(store.changePreset(stale) is PresetResult.CurrentChanged); assertNull(store.namedPreset(stale.presetId))
        val preset = named(create()); val rename = change(preset.id, PresetAction.Rename, "old preview")
        named(change(preset.id, PresetAction.Rename, "new name"))
        assertTrue(store.changePreset(rename) is PresetResult.Conflict)
        assertEquals("new name", store.namedPreset(preset.id)!!.name)
        val unaffected = create(); edit(SettingKey.UiSound, FieldValue.BooleanValue(false))
        assertTrue(store.changePreset(unaffected) is PresetResult.Durable)
    }

    @Test fun knownRetriesAfterRenameAndDeleteNeverRecreateOrRenameAgain() = runBlocking {
        val command = create(); val created = store.changePreset(command)
        val rename = change(command.presetId, PresetAction.Rename, "renamed"); val renamed = store.changePreset(rename)
        assertEquals(created, store.changePreset(command)); assertEquals("renamed", store.namedPreset(command.presetId)!!.name)
        val deletion = change(command.presetId, PresetAction.Delete); val deleted = store.changePreset(deletion)
        val state = store.snapshot()
        assertEquals(created, store.changePreset(command)); assertEquals(renamed, store.changePreset(rename))
        assertEquals(deleted, store.changePreset(deletion)); assertNull(store.namedPreset(command.presetId))
        assertEquals(state, store.snapshot())
        assertEquals(PresetResult.OperationIdReused, store.changePreset(command.copy(name = "reuse")))
    }

    @Test fun namedAssetOwnersRetainBothSnapshotsAndDeleteOnlyTheirOwnReferences() = runBlocking {
        val a = artwork(1); val main = named(create(keys = listOf(SettingKey.Wallpaper)))
        val independent = named(create(keys = listOf(SettingKey.Wallpaper)))
        val b = artwork(2)
        named(change(main.id, PresetAction.Update, keys = listOf(SettingKey.Wallpaper)))
        assertEquals(2L, store.assets().protection(a.first).references[AssetOwnerKind.Named])
        assertEquals(1L, store.assets().protection(b.first).references[AssetOwnerKind.Named])
        edit(SettingKey.Wallpaper, FieldValue.Unset)
        named(change(main.id, PresetAction.Update, keys = listOf(SettingKey.Wallpaper)))
        assertEquals(1L, store.assets().protection(a.first).references[AssetOwnerKind.Named])
        assertTrue(store.changePreset(change(main.id, PresetAction.Delete)) is PresetResult.Durable)
        assertEquals(1L, store.assets().protection(a.first).references[AssetOwnerKind.Named])
        assertNull(store.assets().protection(b.first).references[AssetOwnerKind.Named])
        assertEquals(independent, store.namedPreset(independent.id))
        assertArrayEquals(ByteArray(64) { 1 }, a.second.readBytes()); assertArrayEquals(ByteArray(64) { 2 }, b.second.readBytes())
    }

    @Test fun actualReceiptFailureRollsBackSnapshotPointerAndAssetRelease() = runBlocking {
        val a = artwork(3); val first = named(create(keys = listOf(SettingKey.Wallpaper)))
        val preset = named(change(first.id, PresetAction.Update, keys = listOf(SettingKey.UiSound)))
        val command = change(preset.id, PresetAction.Update, keys = listOf(SettingKey.ManualFollow))
        val state = store.snapshot()
        raw { it.execSQL("CREATE TRIGGER reject_preset BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'receipt failure'); END") }
        assertEquals(PresetResult.OutcomeUnknown, store.changePreset(command))
        assertEquals(preset, store.namedPreset(preset.id)); assertEquals(state, store.snapshot())
        assertEquals(1L, store.assets().protection(a.first).references[AssetOwnerKind.Named])
        raw { it.execSQL("DROP TRIGGER reject_preset") }
        assertTrue(store.changePreset(command) is PresetResult.Durable)
    }

    @Test fun epochRetirementAndWrongGenerationCannotReviveOldIntent() = runBlocking {
        val command = create()
        assertEquals(PresetResult.WrongGeneration, store.changePreset(command.copy(generation = UUID.randomUUID())))
        raw { it.execSQL("UPDATE store_meta SET receiptCount = 50000 WHERE id = 1") }
        assertEquals(PresetResult.OutcomeExpired, store.changePreset(command))
        assertEquals(command.epoch + 1, store.snapshot().epoch)
        assertEquals(PresetResult.OutcomeExpired, store.changePreset(command)); assertNull(store.namedPreset(command.presetId))
        assertTrue(store.changePreset(create()) is PresetResult.Durable)
    }

    @Test fun keysetPagesAreBoundedAndDoNotCollapseDuplicateNames() = runBlocking {
        val ids = (0 until 13).map { named(create("same name")).id }.sortedBy(UUID::toString)
        val seen = mutableListOf<UUID>(); var after: UUID? = null
        while (true) {
            val page = store.namedPresets(after, 4)
            if (page.isEmpty()) break
            assertTrue(page.size <= 4); seen += page.map { it.id }; after = page.last().id
        }
        assertEquals(ids, seen)
    }

    @Test fun capacityRefusesNewPresetWithoutEvictingAnyNamedWork() = runBlocking {
        raw { db ->
            db.execSQL("BEGIN IMMEDIATE")
            repeat(1000) {
                val id = UUID.randomUUID().toString()
                db.prepare("INSERT INTO preset VALUES (?, 'kept', 1, ?, NULL)").use { it.bindText(1, id); it.bindText(2, id); it.step() }
                db.prepare("INSERT INTO preset_snapshot VALUES (?, ?, 0)").use { it.bindText(1, id); it.bindText(2, id); it.step() }
                db.prepare("INSERT INTO preset_field VALUES (?, 'manual.preference.follow', 'boolean', NULL, 0)").use { it.bindText(1, id); it.step() }
            }
            db.execSQL("UPDATE store_meta SET revision = 1 WHERE id = 1"); db.execSQL("COMMIT")
        }
        val state = store.snapshot(); assertEquals(PresetResult.Capacity, store.changePreset(create()))
        assertEquals(1000L, count("preset")); assertEquals(state, store.snapshot())
        val first = store.namedPresets(limit = 1).single()
        assertTrue(store.changePreset(change(first.id, PresetAction.Delete)) is PresetResult.Durable)
        assertTrue(store.changePreset(create()) is PresetResult.Durable); assertEquals(1000L, count("preset"))
    }

    @Test fun recoveryPreservesNamedSnapshotsButOldCommandsCannotMutateNewGeneration() = runBlocking {
        val a = artwork(4); val command = create(keys = listOf(SettingKey.Wallpaper)); val preset = named(command)
        val source = store.inspectRecovery().candidates.single()
        store.recover(source, UUID.randomUUID())
        assertEquals(preset, store.namedPreset(preset.id))
        assertEquals(1L, store.assets().protection(a.first).references[AssetOwnerKind.Named])
        assertEquals(PresetResult.WrongGeneration, store.changePreset(command))
        assertArrayEquals(ByteArray(64) { 4 }, a.second.readBytes())
    }

    @Test fun corruptedPointerCannotDeleteAnotherPresetsSnapshot() = runBlocking {
        val first = named(create()); val second = named(create())
        val delete = change(first.id, PresetAction.Delete)
        raw { it.execSQL("UPDATE preset SET currentSnapshot = '${second.current.id}' WHERE presetId = '${first.id}'") }
        assertEquals(PresetResult.OutcomeUnknown, store.changePreset(delete))
        assertEquals(second, store.namedPreset(second.id)); assertEquals(2L, count("preset_snapshot"))
    }

    @Test fun writerAdmissionIsBoundedAndRecoveryModeRejectsMutation() = runBlocking {
        val command = create(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val holder = async(Dispatchers.IO) { store.assetTransaction { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
        try { assertTrue(entered.await(5, TimeUnit.SECONDS)); assertEquals(PresetResult.Busy, store.changePreset(command)) }
        finally { release.countDown(); holder.await() }
        store.inspectRecovery(); assertEquals(PresetResult.RecoveryRequired, store.changePreset(command))
        store.cancelRecoveryInspection(); assertTrue(store.changePreset(command) is PresetResult.Durable)
    }

    @Test fun canonicalScopeOrderingAndInvalidCommandShapesCannotChangeIntent() = runBlocking {
        val command = create(keys = listOf(SettingKey.ManualFollow, SettingKey.UiSound))
        val result = store.changePreset(command)
        assertEquals(result, store.changePreset(command.copy(fields = command.fields.reversed())))
        val fresh = create()
        assertEquals(PresetResult.Invalid, store.changePreset(fresh.copy(fields = fresh.fields + fresh.fields)))
        assertEquals(PresetResult.Invalid, store.changePreset(fresh.copy(fields = listOf(PresetFieldExpectation(SettingKey.ManualFollow, -1)))))
        assertEquals(PresetResult.Invalid, store.changePreset(fresh.copy(presetId = UUID.randomUUID())))
        assertEquals(PresetResult.OperationIdReused, store.changePreset(command.copy(fields = listOf(command.fields.first()))))
        assertEquals(1, store.namedPresets().size)
    }

    @Test fun impossibleSourceRevisionCannotProduceAnAcknowledgedUnreadableSnapshot() = runBlocking {
        raw { it.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '0', 999)") }
        val command = create()
        assertEquals(PresetResult.OutcomeUnknown, store.changePreset(command))
        assertTrue(store.namedPresets().isEmpty()); assertEquals(999L, store.snapshot().fields.getValue(SettingKey.ManualFollow).revision)
    }
}
