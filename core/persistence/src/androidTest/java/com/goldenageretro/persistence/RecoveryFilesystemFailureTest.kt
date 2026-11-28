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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecoveryFilesystemFailureTest {
    private enum class Fault { Allocate, SelectorCreate, SelectorRename, ReceiptCreate, ReceiptRename }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val bytes = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val workspace = UUID.randomUUID()
    private val preset = UUID.randomUUID()
    private val draft = UUID.randomUUID()
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var baseline: StoreSnapshot
    private lateinit var source: File
    private lateinit var originalFile: File
    private lateinit var asset: UUID
    private lateinit var originalCommand: EditCommand

    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("RECOVERY_FS_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }
    private fun trace(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0,
        Bundle().apply { putString("stream", "$text\n") })
    private fun root() = DatabaseGenerations.directory(context, name)
    private fun selector() = File(root(), "active.record")
    private fun slot(second: Boolean) = NavigationSlot(workspace,
        if (second) NavigationSurface.Secondary else NavigationSurface.Primary, CheckpointKind.Manual)
    private fun pane(second: Boolean) = PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1, if (second) "right" else "left"))
    private fun generations() = root().list()!!.filter { it.startsWith("g-") }.toSet()

    @Before fun setup(): Unit = runBlocking {
        name = "persistence-test-recovery-fs-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val first = store.snapshot(); val imports = store.assets()
        val request = AssetImportRequest(first.generation, UUID.randomUUID(), bytes.size.toLong(), first.epoch)
        imports.stage(request, ByteArrayInputStream(bytes))
        val registered = imports.register(request); asset = requireNotNull(registered.assetId)
        originalFile = File(context.noBackupFilesDir,
            "assets-${root().name.removePrefix("database-")}/objects/${registered.content!!.sha256}/original.blob")
        originalCommand = EditCommand(first.generation, first.epoch, UUID.randomUUID(), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(asset), request.operationId)))
        assertEquals(EditResult.Durable(originalCommand.operationId, 1), store.edit(originalCommand))
        val manual = EditCommand(first.generation, first.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertEquals(EditResult.Durable(manual.operationId, 2), store.edit(manual))
        val unset = EditCommand(first.generation, first.epoch, UUID.randomUUID(), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, null)))
        assertEquals(EditResult.Durable(unset.operationId, 3), store.edit(unset))
        assertEquals(PresetResult.Durable(preset, 4), store.changePreset(PresetCommand(first.generation, first.epoch,
            preset, preset, PresetAction.Create, 0, "Recovery fixture", listOf(
                PresetFieldExpectation(SettingKey.ManualFollow, 2), PresetFieldExpectation(SettingKey.ReducedMotion, 3)))))
        assertEquals(DraftResult.Durable(draft, 5), store.storeDraft(StoreDraftCommand(first.generation, first.epoch,
            draft, draft, 0, DraftContent(workspace, DraftKind.IncompleteInput,
                listOf(DraftField(SettingKey.ManualFollow, 2, "unfinished", DraftProblem.Incomplete))))))
        for (second in listOf(false, true)) {
            val id = UUID.randomUUID()
            assertEquals(NavigationResult.Durable(id, if (second) 2 else 1), store.checkpoint(NavigationCommand(
                first.generation, 1, id, slot(second), 0, NavigationAction.Put, NavigationCodec.encode(pane(second)))))
        }
        baseline = store.snapshot(); source = DatabaseGenerations.activeFile(context, name)
        semantic(0, false)
    }
    @After fun close(): Unit = runBlocking { UpgradeProbe.onStep = {}; if (::store.isInitialized) store.close() }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name) }
    private suspend fun semantic(rotations: Int, later: Boolean) {
        val snapshot = store.snapshot()
        assertEquals(if (later) 6L else 5L, snapshot.revision)
        assertEquals(1L + rotations, snapshot.epoch)
        if (rotations == 0) assertEquals(baselineOrInitialGeneration(), snapshot.generation)
        else assertNotEquals(baseline.generation, snapshot.generation)
        assertEquals(FieldState(FieldValue.Asset(asset), 1), snapshot.fields[SettingKey.Wallpaper])
        assertEquals(FieldState(later, if (later) 6 else 2), snapshot.fields[SettingKey.ManualFollow])
        assertEquals(FieldState(null, 3), snapshot.fields[SettingKey.ReducedMotion])
        for ((key, value) in snapshot.fields) if (key !in setOf(SettingKey.Wallpaper, SettingKey.ManualFollow, SettingKey.ReducedMotion)) {
            assertEquals(FieldState(null, 0), value)
        }
        val named = requireNotNull(store.namedPreset(preset))
        assertEquals("Recovery fixture", named.name); assertEquals(4L, named.revision); assertNull(named.previous)
        assertEquals(3L, named.current.capturedRevision)
        assertEquals(mapOf(SettingKey.ManualFollow to FieldState(false, 2), SettingKey.ReducedMotion to FieldState(null, 3)), named.current.fields)
        val input = requireNotNull(store.draft(draft))
        assertEquals(5L, input.revision); assertTrue(input.inspectionOnly)
        assertEquals(DraftContent(workspace, DraftKind.IncompleteInput,
            listOf(DraftField(SettingKey.ManualFollow, 2, "unfinished", DraftProblem.Incomplete))), input.content)
        assertEquals(if (later) setOf(SettingKey.ManualFollow) else emptySet<SettingKey>(), input.conflicts)
        for (second in listOf(false, true)) {
            val read = store.navigation(slot(second))
            assertEquals(snapshot.generation, read.status.generation); assertEquals(1L + rotations, read.status.epoch)
            assertEquals(2L, read.status.revision); assertEquals(if (second) 2L else 1L, read.revision)
            assertEquals(NavigationDecoded.State(pane(second)), read.decoded)
        }
        assertEquals(if (later) 4 else 3, store.undoHistory().size)
        val counts = store.assetTransaction {
            funCount("operation_receipt") to funCount("navigation_receipt")
        }
        assertEquals(if (rotations == 0) 5L else if (rotations == 1 && later) 1L else 0L, counts.first)
        assertEquals(if (rotations == 0) 2L else 0L, counts.second)
        val policy = snapshot.writerPolicy
        assertEquals(2L, policy.synchronous); assertEquals(1L, policy.foreignKeys); assertEquals("wal", policy.journal)
        assertArrayEquals(bytes, originalFile.readBytes())
    }
    private fun baselineOrInitialGeneration() = if (::baseline.isInitialized) baseline.generation else originalCommand.generation
    private suspend fun androidx.room.PooledConnection.funCount(table: String): Long = usePrepared("SELECT COUNT(*) FROM $table") {
        check(it.step()); it.getLong(0)
    }
    private suspend fun laterEdit() {
        val now = store.snapshot()
        val command = EditCommand(now.generation, now.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 2, true)))
        assertEquals(EditResult.Durable(command.operationId, 6), store.edit(command))
    }

    private suspend fun scenario(fault: Fault) {
        val chosen = store.inspectRecovery().candidates.single()
        val operation = UUID.randomUUID(); val target = DatabaseGenerations.database(root(), operation)
        val receiptFile = File(target.parentFile, "recovery.record")
        val pointer = selector().readBytes(); val originalGenerations = generations()
        var restricted: File? = null; var originalMode = 0
        var published = false
        fun restrict(directory: File) {
            check(restricted == null)
            check(directory.canonicalFile == root().canonicalFile || directory.canonicalFile == target.parentFile!!.canonicalFile)
            check(root().canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
            val stat = Os.lstat(directory.path)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
            originalMode = stat.st_mode and 511; check(originalMode == 448)
            restricted = directory
            Os.chmod(directory.path, 320); check(Os.lstat(directory.path).st_mode and 511 == 320)
        }
        UpgradeProbe.onStep = { step ->
            if (step == UpgradeStep.RecoveryAfterManifest) published = true
            when {
                fault == Fault.SelectorCreate && step == UpgradeStep.RecoveryBeforeManifest -> restrict(root())
                fault == Fault.SelectorRename && step == UpgradeStep.ManifestTemporarySynced -> restrict(root())
                fault == Fault.ReceiptCreate && step == UpgradeStep.RecoveryAfterManifest -> restrict(requireNotNull(target.parentFile))
                fault == Fault.ReceiptRename && published && step == UpgradeStep.RecoveryMetadataTemporarySynced -> restrict(requireNotNull(target.parentFile))
            }
        }
        try {
            if (fault == Fault.Allocate) restrict(root())
            var denied = false
            try { store.recover(chosen, operation) } catch (failure: ErrnoException) {
                assertEquals(OsConstants.EACCES, failure.errno); denied = true
                trace("RECOVERY_FS_DENIED fault=$fault errno=${failure.errno} published=$published uid=${Process.myUid()} error=${failure.message}")
            }
            assertTrue("Real filesystem EACCES required", denied); assertNotNull(restricted)
        } finally {
            UpgradeProbe.onStep = {}
            restricted?.let { Os.chmod(it.path, originalMode); check(Os.lstat(it.path).st_mode and 511 == originalMode) }
        }
        assertEquals(EditResult.RecoveryRequired, store.edit(originalCommand))
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
        assertArrayEquals(bytes, originalFile.readBytes())
        if (fault == Fault.Allocate) {
            assertEquals(originalGenerations, generations()); assertFalse(target.parentFile!!.exists())
        } else {
            assertEquals(3, generations().size)
            val receipt = DatabaseRecovery.readReceipt(receiptFile)
            assertFalse(receipt.applied); assertEquals(5L, receipt.revision)
            assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(), receipt.previous), DatabaseGenerations.VERSION))
        }
        if (!published) { assertArrayEquals(pointer, selector().readBytes()); assertEquals(source, DatabaseGenerations.activeFile(context, name)) }
        else assertEquals(target, DatabaseGenerations.activeFile(context, name))
        reopen(); semantic(if (published) 1 else 0, false)
        if (published) { laterEdit(); semantic(1, true) }
        store.inspectRecovery()
        if (fault in setOf(Fault.SelectorRename, Fault.ReceiptRename)) {
            val slot = if (published) MetadataSlot(MetadataKind.Receipt, operation) else MetadataSlot(MetadataKind.Selector)
            val temporary = File(if (published) target.parentFile else root(), slot.kind.temporary)
            val pendingBytes = temporary.readBytes(); val committedPointer = selector().readBytes(); val retained = generations()
            var refused = false
            try { store.recover(chosen, operation) } catch (failure: ErrnoException) {
                assertEquals(OsConstants.EEXIST, failure.errno); refused = true
            }
            assertTrue(refused); assertArrayEquals(pendingBytes, temporary.readBytes())
            assertArrayEquals(committedPointer, selector().readBytes()); assertEquals(retained, generations())
            val inventory = store.inspectRecoveryMetadata()
            assertFalse(inventory.truncated); assertTrue(inventory.unsafe.isEmpty()); assertTrue(inventory.unsafeGenerations.isEmpty())
            val proposal = inventory.pending.single(); assertEquals(slot, proposal.slot)
            val committed = if (published) receiptFile.readBytes() else committedPointer
            assertEquals(MetadataDiscardResult.Removed, store.discardRecoveryMetadata(proposal))
            assertEquals(MetadataDiscardResult.AlreadyAbsent, store.discardRecoveryMetadata(proposal))
            assertArrayEquals(committed, if (published) receiptFile.readBytes() else selector().readBytes())
            assertEquals(retained, generations())
            trace("RECOVERY_FS_METADATA fault=$fault explicitDiscard=true idempotent=true generationsPreserved=true")
        }
        val firstResult = store.recover(chosen, operation)
        assertEquals(5L, firstResult.revision); assertTrue(DatabaseRecovery.readReceipt(receiptFile).applied)
        assertEquals(operation, DatabaseGenerations.readManifest(selector()).active); assertEquals(3, generations().size)
        semantic(1, published)
        if (!published) { laterEdit(); semantic(1, true) }
        assertEquals(EditResult.WrongGeneration, store.edit(originalCommand))
        val secondChoice = store.inspectRecovery().candidates.single { it.physicalGeneration == operation }
        val secondId = UUID.randomUUID(); store.recover(secondChoice, secondId)
        semantic(2, true)
        val newest = store.snapshot(); val newestPointer = selector().readBytes(); val retained = generations()
        store.inspectRecovery(); assertEquals(firstResult, store.recover(chosen, operation))
        assertEquals(newest, store.snapshot()); assertArrayEquals(newestPointer, selector().readBytes()); assertEquals(retained, generations())
        reopen(); semantic(2, true)
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
        trace("RECOVERY_FS_VERIFIED fault=$fault sourcePreserved=true laterEditPreserved=true newerGenerationPreserved=true writer=${store.snapshot().writerPolicy}")
    }

    @Test fun deniedGenerationAllocation() = runBlocking { scenario(Fault.Allocate) }
    @Test fun deniedSelectorCreation() = runBlocking { scenario(Fault.SelectorCreate) }
    @Test fun deniedSelectorRename() = runBlocking { scenario(Fault.SelectorRename) }
    @Test fun deniedAppliedReceiptCreation() = runBlocking { scenario(Fault.ReceiptCreate) }
    @Test fun deniedAppliedReceiptRename() = runBlocking { scenario(Fault.ReceiptRename) }
}
