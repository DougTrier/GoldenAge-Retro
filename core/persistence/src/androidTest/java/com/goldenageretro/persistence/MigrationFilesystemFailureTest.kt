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
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MigrationFilesystemFailureTest {
    private enum class Fault { SnapshotAllocation, CandidateAllocation, SelectorCreation, MarkerCreation }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val generation = UUID.randomUUID()
    private val preset = UUID.randomUUID()
    private val namedSnapshot = UUID.randomUUID()
    private val draft = UUID.randomUUID()
    private val workspace = UUID.randomUUID()
    private val asset = UUID.randomUUID()
    private val original = EditCommand(generation, 1, UUID.randomUUID(), SettingKey.ManualFollow.owner,
        listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var source: File
    private lateinit var originalBytes: ByteArray
    private lateinit var fingerprint: String
    private fun root() = DatabaseGenerations.directory(context, name)
    private fun generations() = root().list()!!.filter { it.startsWith("g-") }.toSet()
    private fun trace(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0,
        Bundle().apply { putString("stream", "$text\n") })
    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("MIGRATION_FS_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }
    @Before fun setup() {
        name = "migration-test-fs-${UUID.randomUUID()}.db"
        source = context.getDatabasePath(name)
        requireNotNull(source.parentFile).mkdirs()
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/7.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA journal_mode = WAL")
            db.execSQL("PRAGMA synchronous = FULL")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val table = entities.getJSONObject(i)
                fun create(sql: String) = db.execSQL(sql.replace("\${TABLE_NAME}", table.getString("tableName")))
                create(table.getString("createSql"))
                val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indices.length()) create(indices.getJSONObject(j).getString("createSql"))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("PRAGMA user_version = 7")
            db.execSQL("INSERT INTO store_meta VALUES (1, '$generation', 5, 1, 0, 1, 124)")
            db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '0', 1)")
            db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion', 'global', 'boolean', NULL, 2)")
            db.execSQL("INSERT INTO operation_receipt VALUES ('${original.operationId}', '${original.canonicalDigest()}', 1, 1, 124)")
            db.execSQL("INSERT INTO undo_operation VALUES ('${original.operationId}', 1, ${System.currentTimeMillis()}, 256, 0)")
            db.execSQL("INSERT INTO undo_field VALUES ('${original.operationId}', 'manual.preference.follow', 'global', 'boolean', NULL, 0, 1)")
            db.execSQL("INSERT INTO managed_asset VALUES ('$asset', '${"e".repeat(64)}', 32)")
            db.execSQL("INSERT INTO user_field VALUES ('appearance.wallpaper', 'global', 'asset', '$asset', 3)")
            db.execSQL("INSERT INTO preset VALUES ('$preset', 'Retained setup', 4, '$namedSnapshot', NULL)")
            db.execSQL("INSERT INTO preset_snapshot VALUES ('$namedSnapshot', '$preset', 3)")
            db.execSQL("INSERT INTO preset_field VALUES ('$namedSnapshot', 'appearance.wallpaper', 'asset', '$asset', 3)")
            db.execSQL("INSERT INTO editor_draft VALUES ('$draft', '$workspace', 'AppearancePreview', 5)")
            db.execSQL("INSERT INTO editor_draft_field VALUES ('$draft', 'appearance.wallpaper', 'asset', 3, NULL, NULL, '$asset')")
            for ((owner, id) in listOf("Current" to "global", "Named" to namedSnapshot.toString(), "Draft" to draft.toString()))
                db.execSQL("INSERT INTO asset_reference VALUES ('$owner', '$id', 'appearance.wallpaper', '$asset')")
            db.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
        }
        originalBytes = source.readBytes()
        fingerprint = DatabaseGenerations.fingerprint(source, 7)
        DatabaseGenerations.makeDirectory(root())
        store = DurableStore.open(context, name)
    }
    @After fun close(): Unit = runBlocking { UpgradeProbe.onStep = {}; if (::store.isInitialized) store.close() }
    private fun sourcePreserved() {
        assertEquals(7, DatabaseGenerations.version(source))
        assertArrayEquals(originalBytes, source.readBytes())
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, 7))
    }
    private suspend fun semantics(rotated: Boolean, later: Boolean) {
        val current = store.snapshot()
        if (rotated) assertNotEquals(generation, current.generation) else assertEquals(generation, current.generation)
        assertEquals(if (rotated) 2L else 1L, current.epoch)
        assertEquals(if (later) 6L else 5L, current.revision)
        assertEquals(FieldState(later, if (later) 6 else 1), current.fields[SettingKey.ManualFollow])
        assertEquals(FieldState(null, 2), current.fields[SettingKey.ReducedMotion])
        assertEquals(FieldState(FieldValue.Asset(asset), 3), current.fields[SettingKey.Wallpaper])
        for ((key, value) in current.fields) if (key !in setOf(SettingKey.ManualFollow, SettingKey.ReducedMotion, SettingKey.Wallpaper))
            assertEquals(FieldState(null, 0), value)
        val named = requireNotNull(store.namedPreset(preset))
        assertEquals("Retained setup", named.name); assertEquals(4L, named.revision); assertNull(named.previous)
        assertEquals(3L, named.current.capturedRevision)
        assertEquals(mapOf(SettingKey.Wallpaper to FieldState(FieldValue.Asset(asset), 3)), named.current.fields)
        val saved = requireNotNull(store.draft(draft))
        assertEquals(5L, saved.revision); assertTrue(saved.inspectionOnly); assertTrue(saved.conflicts.isEmpty())
        assertEquals(workspace, saved.content.workspaceId)
        assertEquals(DraftKind.AppearancePreview, saved.content.kind)
        assertEquals(asset, (saved.content.fields.single().preview as FieldValue.Asset).id)
        assertEquals(3L, saved.content.fields.single().baseRevision)
        for (owner in listOf(AssetOwnerKind.Current, AssetOwnerKind.Named, AssetOwnerKind.Draft))
            assertEquals(1L, store.assets().protection(asset).references[owner])
        assertEquals(if (later) 2 else 1, store.undoHistory().size)
        assertTrue(store.undoHistory().any { it.operationId == original.operationId })
        assertTrue(store.navigationSlots().isEmpty())
        // Schema7 has no navigation authority to rotate; its first metadata row starts at epoch1.
        assertEquals(NavigationStatus(current.generation, 0, 1), store.navigationStatus())
        assertEquals(2L, current.writerPolicy.synchronous); assertEquals(1L, current.writerPolicy.foreignKeys)
        assertEquals("wal", current.writerPolicy.journal)
        sourcePreserved()
    }
    private suspend fun scenario(fault: Fault) {
        val mode = Os.lstat(root().path).st_mode and 511
        check(mode == 448 && Os.lstat(root().path).st_uid == Process.myUid())
        check(root().canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
        var restricted = false
        fun restrict() { check(!restricted); Os.chmod(root().path, 320); restricted = true }
        UpgradeProbe.onStep = { step ->
            when {
                fault == Fault.CandidateAllocation && step == UpgradeStep.AfterSnapshot -> restrict()
                fault == Fault.SelectorCreation && step == UpgradeStep.BeforeManifest -> restrict()
                fault == Fault.MarkerCreation && step == UpgradeStep.ManifestTemporarySynced -> restrict()
            }
        }
        try {
            if (fault == Fault.SnapshotAllocation) restrict()
            var denied = false
            try { store.snapshot() } catch (error: ErrnoException) {
                assertEquals(OsConstants.EACCES, error.errno); denied = true
                trace("MIGRATION_FS_DENIED fault=$fault errno=${error.errno} uid=${Process.myUid()} error=${error.message}")
            }
            assertTrue("Actual EACCES required", denied); assertTrue(restricted)
        } finally {
            UpgradeProbe.onStep = {}; Os.chmod(root().path, mode)
            check(Os.lstat(root().path).st_mode and 511 == mode)
        }
        sourcePreserved()
        assertFalse(File(root(), "active.record").exists()); assertFalse(File(root(), "published.marker").exists())
        assertEquals(when (fault) { Fault.SnapshotAllocation -> 0; Fault.CandidateAllocation -> 1; else -> 2 }, generations().size)
        val rotated = fault != Fault.SnapshotAllocation
        var selected: RecoveryCandidate? = null
        var recovered: RecoveryApplied? = null
        val operation = UUID.randomUUID()
        if (rotated) {
            store.close(); store = DurableStore.open(context, name)
            val retained = generations()
            var refused = false
            try { store.snapshot() } catch (_: DatabaseRecoveryRequired) { refused = true }
            assertTrue("Never guess an orphan generation", refused); assertEquals(retained, generations())
            store.inspectRecovery()
            if (fault == Fault.MarkerCreation) {
                val inventory = store.inspectRecoveryMetadata()
                assertFalse(inventory.truncated); assertTrue(inventory.unsafe.isEmpty()); assertTrue(inventory.unsafeGenerations.isEmpty())
                val proposal = inventory.pending.single(); assertEquals(MetadataSlot(MetadataKind.Selector), proposal.slot)
                assertEquals(MetadataDiscardResult.Removed, store.discardRecoveryMetadata(proposal))
                assertEquals(MetadataDiscardResult.AlreadyAbsent, store.discardRecoveryMetadata(proposal))
                assertEquals(retained, generations()); sourcePreserved()
            }
            selected = store.inspectRecovery().candidates.single { it.physicalGeneration == null }
            assertEquals(RecoveryReadability.Readable, selected.readability)
            assertEquals(fingerprint, selected.fingerprint)
            recovered = store.recover(selected, operation)
            assertEquals(5L, recovered.revision)
            assertEquals(EditResult.WrongGeneration, store.edit(original))
        } else {
            semantics(false, false)
            assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(DatabaseGenerations.activeFile(context, name), 7))
        }
        semantics(rotated, false)
        val current = store.snapshot()
        val later = EditCommand(current.generation, current.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 1, true)))
        assertEquals(EditResult.Durable(later.operationId, 6), store.edit(later))
        if (selected != null) { store.inspectRecovery(); assertEquals(recovered, store.recover(selected, operation)) }
        else assertEquals(EditResult.Durable(original.operationId, 1), store.edit(original))
        semantics(rotated, true)
        val active = DatabaseGenerations.activeFile(context, name); val retained = generations()
        store.close(); store = DurableStore.open(context, name)
        semantics(rotated, true)
        assertEquals(active, DatabaseGenerations.activeFile(context, name)); assertEquals(retained, generations())
        trace("MIGRATION_FS_VERIFIED fault=$fault sourcePreserved=true explicitRecovery=$rotated laterEditPreserved=true writer=${store.snapshot().writerPolicy}")
    }
    @Test fun deniedSnapshotAllocation() = runBlocking { scenario(Fault.SnapshotAllocation) }
    @Test fun deniedCandidateAllocation() = runBlocking { scenario(Fault.CandidateAllocation) }
    @Test fun deniedSelectorCreation() = runBlocking { scenario(Fault.SelectorCreation) }
    @Test fun deniedPublicationMarkerCreation() = runBlocking { scenario(Fault.MarkerCreation) }
}


