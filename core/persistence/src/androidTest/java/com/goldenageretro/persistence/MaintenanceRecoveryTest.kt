/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.system.Os
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MaintenanceRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var root: File
    private lateinit var original: File
    private lateinit var before: StoreSnapshot
    private lateinit var source: UUID
    private val bytes = ByteArray(64) { it.toByte() }
    private val selector get() = File(root, "active.record")
    private val journal get() = File(root, "retirement.record")

    @Before fun setup() = runBlocking {
        name = "persistence-test-compound-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        root = DatabaseGenerations.directory(context, name)
        val initial = store.snapshot()
        val imports = store.assets()
        val request = AssetImportRequest(initial.generation, UUID.randomUUID(), 64, initial.epoch)
        imports.stage(request, ByteArrayInputStream(bytes))
        val registered = imports.register(request)
        original = File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${requireNotNull(registered.content).sha256}/original.blob")
        assertTrue(store.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(registered.assetId)), request.operationId)))) is EditResult.Durable)
        before = store.snapshot()
        store.inspectRecovery()
        source = DatabaseGenerations.readManifest(selector).active
        selector.writeText("damaged selector")
        journal.writeText("damaged retirement")
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}; store.close()
        try { assertArrayEquals(bytes, original.readBytes()) } finally { deleteTestDatabase(context, name) }
    }

    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected preserved-data refusal", failed)
    }
    private suspend fun request(id: UUID = source): MaintenanceRecoveryRequest = MaintenanceRecoveryRequest(UUID.randomUUID(),
        store.inspectMaintenanceRecovery().choices.single { it.source.physicalGeneration == id })
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); store.inspectRecovery() }
    private fun target(request: MaintenanceRecoveryRequest) = DatabaseGenerations.database(root, request.operationId)
    private fun archive(request: MaintenanceRecoveryRequest) = File(target(request).parentFile, "maintenance-archive.record")
    private suspend fun assertRestored() {
        val actual = store.snapshot()
        assertEquals(before.fields, actual.fields); assertEquals(before.revision, actual.revision)
        assertNotEquals(before.generation, actual.generation)
        val asset = (actual.fields.getValue(SettingKey.Wallpaper).value as FieldValue.Asset).id
        assertEquals(1L, store.assets().protection(asset).references[AssetOwnerKind.Current])
        assertEquals(1, store.undoHistory().size)
    }

    @Test fun damagedSelectorAndAllMaximumRawSlotsRestoreWithExactArchives() = runBlocking {
        val raw = linkedMapOf("retirement.record" to ByteArray(8192) { 2 }, "retirement.record.tmp" to ByteArray(8192) { 3 },
            "retirement-stop.record" to ByteArray(16384) { 4 }, "retirement-stop.record.tmp" to ByteArray(16384) { 5 })
        raw.forEach { (name, bytes) -> File(root, name).writeBytes(bytes) }
        assertTrue(store.inspectRecovery().candidates.all { it.readability == RecoveryReadability.MetadataPending })
        fails { store.inspectRetirementStop() }
        val request = request(); store.recoverMaintenance(request)
        assertRestored()
        val saved = JSONObject(archive(request).readLines().first()).getJSONObject("originals")
        raw.forEach { (name, bytes) ->
            assertFalse(File(root, name).exists())
            assertArrayEquals(bytes, Base64.decode(saved.getString(name), Base64.NO_WRAP))
        }
        assertTrue(archive(request).length() <= MaintenanceRecovery.ARCHIVE_LIMIT)
        assertEquals("damaged selector", File(target(request).parentFile, "prior-selector.record").readText())
        assertTrue(DatabaseGenerations.database(root, source).exists())
    }

    @Test fun corruptActiveDatabaseCanUseAnExplicitValidRetainedCopy() = runBlocking {
        val copy = UUID.randomUUID()
        DatabaseGenerations.vacuum(DatabaseGenerations.database(root, source), DatabaseGenerations.newDatabase(root, copy))
        DatabaseGenerations.database(root, source).writeBytes(ByteArray(256))
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(source, null))
        val request = request(copy)
        store.recoverMaintenance(request); assertRestored()
        assertArrayEquals(ByteArray(256), DatabaseGenerations.database(root, source).readBytes())
    }

    @Test fun noValidCopyDoesNotCreateAnEmptyStore() = runBlocking {
        DatabaseGenerations.database(root, source).writeBytes(ByteArray(256))
        assertTrue(store.inspectMaintenanceRecovery().choices.isEmpty())
        assertEquals("damaged selector", selector.readText()); assertEquals("damaged retirement", journal.readText())
        assertEquals(1, root.list()!!.count { it.startsWith("g-") })
    }

    @Test fun changedRecordsNewSlotsSelectorAndSourceRefuseStaleChoices() = runBlocking {
        var request = request(); journal.appendText("new")
        fails { store.recoverMaintenance(request) }; assertFalse(target(request).exists())
        request = request(); File(root, "retirement-stop.record").writeText("new slot")
        fails { store.recoverMaintenance(request) }; assertFalse(target(request).exists())
        request = request(); selector.appendText("new selector")
        fails { store.recoverMaintenance(request) }; assertFalse(target(request).exists())
        request = request(); DatabaseGenerations.database(root, source).writeBytes(ByteArray(256))
        fails { store.recoverMaintenance(request) }; assertFalse(target(request).exists())
    }

    @Test fun unsafeOversizedAndTruncatedInventoriesPreserveAllFiles() = runBlocking {
        journal.writeBytes(ByteArray(8193))
        fails { store.inspectMaintenanceRecovery() }; assertEquals(8193L, journal.length())
        assertTrue(journal.delete()); Os.symlink(original.path, journal.path)
        fails { store.inspectMaintenanceRecovery() }; assertArrayEquals(bytes, original.readBytes())
        assertTrue(journal.delete()); journal.writeText("damage")
        repeat(32) { File(root, "extra-$it").writeText("retain") }
        fails { store.inspectMaintenanceRecovery() }
        assertEquals(32, root.list()!!.count { it.startsWith("extra-") })
    }

    @Test fun normalModeAndTemporarySelectorNeedExplicitRecoveryOwnership() = runBlocking {
        val request = request(); store.cancelRecoveryInspection()
        fails { store.inspectMaintenanceRecovery() }; fails { store.recoverMaintenance(request) }
        store.inspectRecovery(); File(root, "active.pending").writeText("uncommitted")
        fails { store.inspectMaintenanceRecovery() }; fails { store.recoverMaintenance(request) }
        val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Selector }
        store.discardRecoveryMetadata(pending)
        store.recoverMaintenance(request); assertRestored()
    }

    private suspend fun cut(step: UpgradeStep) {
        val request = request()
        UpgradeProbe.onStep = { if (it == step) throw IOException("compound cut $step") }
        fails { store.recoverMaintenance(request) }
        UpgradeProbe.onStep = {}; reopen()
        if (step != UpgradeStep.RecoveryBeforeManifest) {
            assertEquals(request, store.inspectMaintenanceRecovery().pending)
        }
        val result = store.recoverMaintenance(request); assertRestored()
        store.inspectRecovery(); assertEquals(result, store.recoverMaintenance(request))
        assertFalse(journal.exists()); assertTrue(archive(request).exists())
    }
    @Test fun preparedReceiptRetriesBeforePublication() = runBlocking { cut(UpgradeStep.RecoveryBeforeManifest) }
    @Test fun publishedRecoveryIsRediscoveredAfterReopen() = runBlocking { cut(UpgradeStep.RecoveryAfterManifest) }
    @Test fun beforeUnlinkInterruptionResumes() = runBlocking { cut(UpgradeStep.BeforeMaintenanceUnlink) }
    @Test fun afterUnlinkInterruptionResumes() = runBlocking { cut(UpgradeStep.AfterMaintenanceUnlink) }
    @Test fun clearedMetadataStillHasDiscoverablePendingOutcome() = runBlocking { cut(UpgradeStep.MaintenanceCleared) }

    @Test fun incompleteArchivePreservesSourceAndAllowsFreshExplicitRecovery() = runBlocking {
        val request = request()
        UpgradeProbe.onStep = { if (it == UpgradeStep.MaintenanceArchiveSynced) throw IOException("archive temp") }
        fails { store.recoverMaintenance(request) }
        UpgradeProbe.onStep = {}; reopen()
        assertTrue(File(target(request).parentFile, "maintenance-archive.record.tmp").exists())
        assertEquals("damaged retirement", journal.readText()); assertEquals("damaged selector", selector.readText())
        fails { store.recoverMaintenance(request) }
        store.recoverMaintenance(request()); assertRestored()
    }

    @Test fun finalReceiptTemporaryIsExplicitlyReconciledBeforeRetry() = runBlocking {
        val request = request(); var count = 0
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryMetadataTemporarySynced && ++count == 3) throw IOException("last receipt") }
        fails { store.recoverMaintenance(request) }
        UpgradeProbe.onStep = {}; reopen()
        assertEquals(request, store.inspectMaintenanceRecovery().pending)
        val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Receipt }
        store.discardRecoveryMetadata(pending)
        store.recoverMaintenance(request); assertRestored()
    }

    @Test fun completedRetryPreservesNewerEditsAndLaterMaintenance() = runBlocking {
        val request = request(); val result = store.recoverMaintenance(request)
        val state = store.snapshot()
        assertTrue(store.edit(EditCommand(state.generation, state.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, state.fields.getValue(SettingKey.Wallpaper).revision, FieldValue.Unset)))) is EditResult.Durable)
        val newer = store.snapshot(); store.inspectRecovery(); journal.writeText("later maintenance")
        assertEquals(result, store.recoverMaintenance(request))
        assertEquals(newer, store.snapshot()); assertEquals("later maintenance", journal.readText())
    }

    @Test fun changedMetadataAtFinalBoundaryIsNeverDeleted() = runBlocking {
        val request = request()
        UpgradeProbe.onStep = { if (it == UpgradeStep.BeforeMaintenanceUnlink) journal.writeText("changed before unlink") }
        fails { store.recoverMaintenance(request) }; UpgradeProbe.onStep = {}
        assertEquals("changed before unlink", journal.readText())
        assertEquals(request, store.inspectMaintenanceRecovery().pending)
        fails { store.recoverMaintenance(request) }
        store.cancelRecoveryInspection(); assertRestored()
    }

    @Test fun malformedArchiveAfterPublicationPreservesPendingMetadata() = runBlocking {
        val request = request()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryAfterManifest) throw IOException("published") }
        fails { store.recoverMaintenance(request) }; UpgradeProbe.onStep = {}
        archive(request).appendText("damaged")
        fails { store.inspectMaintenanceRecovery() }; fails { store.recoverMaintenance(request) }
        assertEquals("damaged retirement", journal.readText())
        store.cancelRecoveryInspection(); assertRestored()
    }

    @Test fun newMetadataAfterLastUnlinkCannotBeAcknowledgedAsCleared() = runBlocking {
        val request = request()
        UpgradeProbe.onStep = { if (it == UpgradeStep.MaintenanceCleared) journal.writeText("new job") }
        fails { store.recoverMaintenance(request) }; UpgradeProbe.onStep = {}
        assertEquals("new job", journal.readText())
        assertEquals(request, store.inspectMaintenanceRecovery().pending)
        fails { store.recoverMaintenance(request) }
        store.cancelRecoveryInspection(); assertRestored()
    }

    @Test fun staleStopAndRetirementCannotResumeAfterCompoundRecovery() = runBlocking {
        assertTrue(journal.delete())
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(source, null))
        val staleSource = store.inspectRecovery().candidates.single { it.physicalGeneration == source }
        val id = UUID.randomUUID()
        val remnant = DatabaseGenerations.newDatabase(root, id).also { it.writeBytes(ByteArray(256)) }
        val retirement = RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == id })
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementPrepared) throw IOException("retire") }
        fails { store.retireGeneration(retirement) }; UpgradeProbe.onStep = {}
        val stop = RetirementStopRequest(UUID.randomUUID(), requireNotNull(store.inspectRetirementStop().choice))
        UpgradeProbe.onStep = { if (it == UpgradeStep.StopPrepared) throw IOException("stop") }
        fails { store.stopRetirement(stop) }; UpgradeProbe.onStep = {}
        selector.writeText("damaged selector too")
        store.recoverMaintenance(request()); assertRestored()
        store.inspectRecovery()
        fails { store.retireGeneration(retirement) }; fails { store.stopRetirement(stop) }
        fails { store.recover(staleSource, UUID.randomUUID()) }
        assertArrayEquals(ByteArray(256), remnant.readBytes())
    }

    @Test fun requestIdentityRootAndChangedSelectorDuringPublicationRefuse() = runBlocking {
        val request = request()
        fails { store.recoverMaintenance(request.copy(choice = request.choice.copy(root = DirectoryIdentity(-1, -1)))) }
        val preparedRoot = selector.readText()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) selector.writeText("changed at publication") }
        fails { store.recoverMaintenance(request) }; UpgradeProbe.onStep = {}
        assertEquals("changed at publication", selector.readText()); assertEquals("damaged retirement", journal.readText())
        selector.writeText(preparedRoot)
        fails { store.recoverMaintenance(request.copy(choice = request.choice.copy(records = emptyList()))) }
        store.recoverMaintenance(request); assertRestored()
    }
}
