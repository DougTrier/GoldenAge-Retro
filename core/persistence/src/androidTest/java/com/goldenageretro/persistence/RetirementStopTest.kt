/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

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
class RetirementStopTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var root: File
    private lateinit var target: File
    private lateinit var original: File
    private lateinit var before: StoreSnapshot
    private lateinit var retiring: RetirementRequest
    private val bytes = ByteArray(64) { it.toByte() }
    private val journal: File get() = File(root, "retirement.record")
    private val archive: File get() = File(root, "retirement-stop.record")

    @Before fun setup() = runBlocking {
        name = "persistence-test-stop-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        root = DatabaseGenerations.directory(context, name)
        val initial = store.snapshot()
        val imports = store.assets()
        val request = AssetImportRequest(initial.generation, UUID.randomUUID(), 64, initial.epoch)
        imports.stage(request, ByteArrayInputStream(bytes))
        val state = imports.register(request)
        original = File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${requireNotNull(state.content).sha256}/original.blob")
        assertTrue(store.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(state.assetId)), request.operationId)))) is EditResult.Durable)
        before = store.snapshot()
        store.inspectRecovery()
        val id = UUID.randomUUID()
        target = File(root, "g-$id").also { assertTrue(it.mkdir()) }
        File(target, "database.db").writeBytes(ByteArray(256))
        File(target, "database.db-wal").writeBytes(ByteArray(32))
        retiring = RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == id })
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementPrepared) throw IOException("pause retirement") }
        fails { store.retireGeneration(retiring) }
        UpgradeProbe.onStep = {}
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
    private suspend fun choice() = RetirementStopRequest(UUID.randomUUID(), requireNotNull(store.inspectRetirementStop().choice))
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); store.inspectRecovery() }
    private fun archived(): ByteArray = Base64.decode(JSONObject(archive.readLines().first()).getString("original"), Base64.NO_WRAP)
    private fun remaining() = target.listFiles()!!.associate { it.name to it.readBytes().toList() }

    @Test fun stopBeforeDeletionArchivesExactJournalAndPreservesEveryRemainingFile() = runBlocking {
        val old = journal.readBytes(); val files = remaining(); val request = choice()
        val result = store.stopRetirement(request)
        assertEquals(RetirementStopped(request.operationId), result)
        assertFalse(journal.exists()); assertArrayEquals(old, archived()); assertEquals(files, remaining())
        assertEquals(result, store.stopRetirement(request))
        fails { store.retireGeneration(retiring) }
        store.cancelRecoveryInspection(); assertEquals(before, store.snapshot())
        val selected = before.fields.getValue(SettingKey.Wallpaper).value as FieldValue.Asset
        assertEquals(1L, store.assets().protection(selected.id).references[AssetOwnerKind.Current])
    }

    @Test fun partialCleanupWithChangedRemainingFileCanStopWithoutRestoringOrDeletingBytes() = runBlocking {
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementFileRemoved) throw IOException("partial") }
        fails { store.retireGeneration(retiring) }
        UpgradeProbe.onStep = {}
        val remaining = target.listFiles()!!.single().also { it.appendText("changed") }
        val kept = remaining.readBytes()
        fails { store.retireGeneration(retiring) }
        store.stopRetirement(choice())
        assertArrayEquals(kept, remaining.readBytes()); assertEquals(1, target.list()!!.size)
        fails { store.retireGeneration(retiring) }
        store.cancelRecoveryInspection(); assertEquals(before, store.snapshot())
    }

    @Test fun malformedMaximumSizeJournalHasAnExplicitBoundedStopPath() = runBlocking {
        val damaged = ByteArray(8192) { (it % 251).toByte() }
        journal.writeBytes(damaged)
        assertTrue(store.inspectRecovery().candidates.all { it.readability == RecoveryReadability.MetadataPending })
        store.stopRetirement(choice())
        assertArrayEquals(damaged, archived()); assertTrue(archive.length() <= 16384)
        assertFalse(journal.exists()); assertEquals(2, target.list()!!.size)
        val chosen = store.inspectRecovery().candidates.single { it.readability == RecoveryReadability.Readable }
        store.recover(chosen, UUID.randomUUID())
        assertEquals(before.fields, store.snapshot().fields)
    }

    @Test fun everyDurableStopBoundaryRetriesAfterReopenWithoutTouchingRemnants() = runBlocking {
        val files = remaining()
        for (cut in listOf(UpgradeStep.StopPrepared, UpgradeStep.StopFenced, UpgradeStep.StopJournalRemoved, UpgradeStep.StopCompleted)) {
            journal.writeText("bounded damaged journal for $cut")
            val old = journal.readBytes(); val request = choice()
            UpgradeProbe.onStep = { if (it == cut) throw IOException("stop cut") }
            fails { store.stopRetirement(request) }
            UpgradeProbe.onStep = {}; reopen()
            val result = store.stopRetirement(request)
            assertEquals(result, store.stopRetirement(request))
            assertArrayEquals(old, archived()); assertEquals(files, remaining())
        }
        store.cancelRecoveryInspection(); assertEquals(before, store.snapshot())
    }

    @Test fun firstAndFinalStopArchiveTemporariesAreExplicitlyReconciled() = runBlocking {
        for (write in 1..2) {
            journal.writeText("journal $write")
            val request = choice()
            var count = 0
            UpgradeProbe.onStep = { if (it == UpgradeStep.StopArchiveSynced && ++count == write) throw IOException("archive cut") }
            fails { store.stopRetirement(request) }
            UpgradeProbe.onStep = {}; reopen()
            assertTrue(store.inspectRecovery().candidates.all { it.readability == RecoveryReadability.MetadataPending })
            val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.RetirementStop }
            store.discardRecoveryMetadata(pending)
            store.stopRetirement(request)
            assertEquals("journal $write", String(archived()))
        }
        assertEquals(2, target.list()!!.size)
    }

    @Test fun selectorTemporaryMustBeReconciledBeforeTheMatchedJournalCanBeRemoved() = runBlocking {
        val request = choice(); val old = journal.readBytes()
        UpgradeProbe.onStep = { if (it == UpgradeStep.ManifestTemporarySynced) throw IOException("selector cut") }
        fails { store.stopRetirement(request) }
        assertArrayEquals(old, journal.readBytes())
        UpgradeProbe.onStep = {}; reopen()
        store.discardRecoveryMetadata(store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Selector })
        store.stopRetirement(request)
        assertFalse(journal.exists()); assertArrayEquals(old, archived())
    }

    @Test fun staleSourceSelectorNamespaceAndFenceIdentityCannotBeginStop() = runBlocking {
        var request = choice()
        fails { store.stopRetirement(request.copy(choice = request.choice.copy(namespace = "other"))) }
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        fails { store.stopRetirement(request.copy(operationId = requireNotNull(manifest.fence))) }
        journal.appendText("changed")
        fails { store.stopRetirement(request) }
        request = choice()
        DatabaseGenerations.writeManifest(root, manifest.copy(fence = UUID.randomUUID()))
        fails { store.stopRetirement(request) }
        assertTrue(journal.exists()); assertFalse(archive.exists()); assertEquals(2, target.list()!!.size)
    }

    @Test fun symlinkOversizeAndInvalidActiveSelectorArePreserved() = runBlocking {
        journal.writeBytes(ByteArray(8193))
        fails { store.inspectRetirementStop() }; assertEquals(8193L, journal.length())
        assertTrue(journal.delete())
        val source = File(root, "kept-fixture").also { it.writeText("keep") }
        android.system.Os.symlink(source.path, journal.path)
        fails { store.inspectRetirementStop() }; assertEquals("keep", source.readText()); assertTrue(journal.delete())
        journal.writeText("partial")
        File(root, "active.record").writeText("damaged selector")
        fails { store.inspectRetirementStop() }
        assertEquals("partial", journal.readText()); assertFalse(archive.exists())
    }

    @Test fun pendingStopBlocksCompetingMaintenanceButPreservesLaterOrdinaryEdits() = runBlocking {
        val request = choice()
        UpgradeProbe.onStep = { if (it == UpgradeStep.StopPrepared) throw IOException("prepared stop") }
        fails { store.stopRetirement(request) }
        UpgradeProbe.onStep = {}
        assertEquals(request, store.inspectRetirementStop().pending)
        fails { store.stopRetirement(request.copy(operationId = UUID.randomUUID())) }
        fails { store.retireGeneration(retiring) }
        assertTrue(store.inspectRecovery().candidates.all { it.readability == RecoveryReadability.MetadataPending })
        store.cancelRecoveryInspection()
        val now = store.snapshot()
        assertTrue(store.edit(EditCommand(now.generation, now.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.UiSound, 0, false)))) is EditResult.Durable)
        val kept = store.snapshot(); store.inspectRecovery()
        store.stopRetirement(request); store.cancelRecoveryInspection()
        assertEquals(kept, store.snapshot())
    }

    @Test fun lostStopReplyCannotRemoveALaterRetirementAndExplicitReplacementExpiresOldOutcome() = runBlocking {
        val first = choice(); store.stopRetirement(first)
        val next = RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == retiring.choice.generation })
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementPrepared) throw IOException("new retirement") }
        fails { store.retireGeneration(next) }
        UpgradeProbe.onStep = {}
        val pending = journal.readBytes()
        assertEquals(RetirementStopped(first.operationId), store.stopRetirement(first))
        assertArrayEquals(pending, journal.readBytes())
        fails { store.stopRetirement(first.copy(choice = first.choice.copy(selector = "0".repeat(64)))) }
        val second = choice()
        assertTrue(second.choice.previousArchive.startsWith("present:"))
        store.stopRetirement(second)
        assertArrayEquals(pending, archived())
        val kept = archive.readBytes()
        fails { store.stopRetirement(first) }
        assertArrayEquals(kept, archive.readBytes()); assertEquals(2, target.list()!!.size)
    }

    @Test fun sourceChangedAtFinalFenceBoundaryIsNotRemoved() = runBlocking {
        val request = choice()
        UpgradeProbe.onStep = { if (it == UpgradeStep.StopFenced) journal.writeText("newer journal") }
        fails { store.stopRetirement(request) }
        UpgradeProbe.onStep = {}
        assertEquals("newer journal", journal.readText())
        assertEquals(request, store.inspectRetirementStop().pending)
        assertEquals(2, target.list()!!.size)
    }

    @Test fun stopRequiresRecoveryModeAndDoesNotDeleteAnUncommittedRetirementTemporary() = runBlocking {
        val request = choice()
        val temporary = File(root, "retirement.record.tmp").also { it.writeText("incomplete") }
        store.cancelRecoveryInspection()
        fails { store.inspectRetirementStop() }; fails { store.stopRetirement(request) }
        store.inspectRecovery(); store.stopRetirement(request)
        assertEquals("incomplete", temporary.readText())
        val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Retirement }
        store.discardRecoveryMetadata(pending)
        val current = store.inspectRecovery().candidates.single { it.readability == RecoveryReadability.Readable }
        store.recover(current, UUID.randomUUID())
        assertEquals(before.fields, store.snapshot().fields)
    }

    @Test fun completedRetirementIsNotOfferedAsUnfinishedWork() = runBlocking {
        store.retireGeneration(retiring)
        assertNull(store.inspectRetirementStop().choice)
        assertNull(store.inspectRetirementStop().pending)
        assertTrue(journal.exists()); assertFalse(archive.exists())
    }

    @Test fun inspectionConnectionsRejectWritesAndNeverCreateAMissingDatabase() = runBlocking {
        val active = DatabaseGenerations.activeFile(context, name)
        DatabaseGenerations.readOnly(active).use { db ->
            fails { db.prepare("DELETE FROM user_field").use { it.step() } }
        }
        val missing = File(root, "missing.db")
        fails { DatabaseGenerations.readOnly(missing).close() }
        assertFalse(missing.exists())
        store.cancelRecoveryInspection(); assertEquals(before, store.snapshot())
    }
}
