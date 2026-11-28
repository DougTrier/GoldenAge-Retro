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
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var assets: AssetImports
    @Before fun setup() = runBlocking {
        name = "persistence-test-import-recovery-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); assets = store.assets(); UpgradeProbe.onStep = {}
    }
    @After fun cleanup() = runBlocking { UpgradeProbe.onStep = {}; store.close(); deleteTestDatabase(context, name) }
    private suspend fun request(): AssetImportRequest = store.snapshot().let {
        AssetImportRequest(it.generation, UUID.randomUUID(), 64, it.epoch)
    }
    private fun input() = ByteArrayInputStream(ByteArray(64) { it.toByte() })
    private suspend fun registered(): AssetImportState { val request = request(); assets.stage(request, input()); return assets.register(request) }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); assets = store.assets() }
    private suspend fun restore() {
        val candidate = store.inspectRecovery().candidates.single()
        store.recover(candidate, UUID.randomUUID()); assets = store.assets()
    }
    private suspend fun adoption(expected: AssetImportState, purpose: ImportAdoptionPurpose = ImportAdoptionPurpose.Resume) =
        store.snapshot().let { ImportAdoptionRequest(UUID.randomUUID(), it.generation, it.epoch, expected, purpose) }
    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected preserved-data refusal", failed)
    }
    private suspend fun raw(sql: String) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { it.execSQL(sql) } }
        finally { store = DurableStore.open(context, name); assets = store.assets() }
    }
    private fun namespace(): File = File(context.noBackupFilesDir,
        "assets-${DatabaseGenerations.directory(context, name).name.removePrefix("database-")}")
    private fun original(state: AssetImportState) = File(namespace(), "objects/${state.content!!.sha256}/original.blob")

    @Test fun failedReservedStagedAndRegisteredImportsCanBeDiscardedWithoutDeletingOriginals() = runBlocking {
        val bad = request()
        fails { assets.stage(bad, object : ByteArrayInputStream(ByteArray(64)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("input failed")
        }) }
        assertEquals(AssetImportPhase.Discarded, assets.discard(bad).phase)
        assertFalse(File(namespace(), "staging/${bad.operationId}.part").exists())
        val staged = request(); assets.stage(staged, input())
        assertEquals(AssetImportPhase.Discarded, assets.discard(staged).phase)
        val registered = registered()
        val before = store.snapshot()
        val discarded = assets.discard(registered.request)
        assertEquals(AssetImportPhase.Discarded, discarded.phase)
        assertArrayEquals(ByteArray(64) { it.toByte() }, original(registered).readBytes())
        assertEquals(0L, assets.protection(requireNotNull(registered.assetId)).imports)
        assertTrue(assets.inspect().isEmpty())
        assertEquals(before, store.snapshot())
        reopen()
        assertEquals(discarded, assets.discard(registered.request))
    }

    @Test fun discardCutsReconcileMonotonicallyAndCannotResumeOrSelect() = runBlocking {
        for (cut in listOf(UpgradeStep.AssetAfterDiscardDecision, UpgradeStep.AssetAfterStageDiscard, UpgradeStep.AssetAfterDiscardCommit)) {
            val staged = request(); assets.stage(staged, input())
            UpgradeProbe.onStep = { if (it == cut) throw IOException("discard cut") }
            fails { assets.discard(staged) }
            UpgradeProbe.onStep = {}; reopen()
            fails { assets.register(staged) }
            val discarded = assets.discard(staged)
            assertEquals(AssetImportPhase.Discarded, discarded.phase)
            assertFalse(File(namespace(), "staging/${staged.operationId}.part").exists())
            assertEquals(discarded, assets.stage(staged, object : ByteArrayInputStream(byteArrayOf()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = error("Discarded retry cannot read a source")
            }))
            assertEquals(discarded, assets.recoverStaged(staged))
        }
    }

    @Test fun discardingCannotCrossASymlinkedBundleAndFailureRemainsRecoverable() = runBlocking {
        val request = request(); assets.stage(request, input())
        val target = File(namespace(), "fixture-kept").also { assertTrue(it.mkdir()) }
        val kept = File(target, "original.blob").also { it.writeText("keep") }
        val bundle = File(namespace(), "staging/${request.operationId}.bundle")
        android.system.Os.symlink(target.path, bundle.path)
        fails { assets.discard(request) }
        assertEquals(AssetImportPhase.Discarding, assets.inspect().single().phase)
        assertEquals("keep", kept.readText())
        assertTrue(bundle.delete()) // Remove only the injected fixture link.
        assertEquals(AssetImportPhase.Discarded, assets.discard(request).phase)
        assertEquals("keep", kept.readText())
    }

    @Test fun consumedImportRefusesDiscardAndRegisteredDiscardPreservesIndependentCurrentReference() = runBlocking {
        val first = registered()
        val initial = store.snapshot()
        val selected = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(first.assetId)), first.request.operationId)))
        assertTrue(store.edit(selected) is EditResult.Durable)
        val before = store.snapshot()
        fails { assets.discard(first.request) }
        assertEquals(before, store.snapshot())
        assertEquals(1L, assets.protection(requireNotNull(first.assetId)).references[AssetOwnerKind.Current])
        val second = registered() // Same content, separate pending import.
        assets.discard(second.request)
        assertEquals(before, store.snapshot())
        assertArrayEquals(ByteArray(64) { it.toByte() }, original(first).readBytes())
    }

    @Test fun restoredRegisteredImportRequiresExplicitAdoptionAndRetiresItsOldBinding() = runBlocking {
        val old = registered(); restore()
        fails { assets.register(old.request) }
        val choice = adoption(old)
        val fields = store.snapshot().fields
        val rebound = assets.adopt(choice)
        assertEquals(choice.generation, rebound.generation)
        assertEquals(choice.epoch, rebound.epoch)
        assertEquals(old.assetId, assets.register(rebound).assetId)
        assertEquals(fields, store.snapshot().fields)
        fails { assets.discard(old.request) }
        assertEquals(rebound, assets.adopt(choice))
    }

    @Test fun adoptionRejectsStalePreviewWrongDestinationEpochAndReusedActionIdentity() = runBlocking {
        val old = registered(); restore()
        val choice = adoption(old)
        fails { assets.adopt(choice.copy(expected = old.copy(phase = AssetImportPhase.Staged, assetId = null))) }
        fails { assets.adopt(choice.copy(generation = UUID.randomUUID())) }
        fails { assets.adopt(choice.copy(epoch = choice.epoch + 1)) }
        assertEquals(old, assets.inspect().single())
        assets.adopt(choice)
        fails { assets.adopt(choice.copy(purpose = ImportAdoptionPurpose.Discard)) }
    }

    @Test fun lostAdoptionReplyAfterSelectionReturnsOriginalBindingWithoutReplayingHandoff() = runBlocking {
        val old = registered(); restore()
        val choice = adoption(old)
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetAfterAdoptionCommit) throw IOException("lost reply") }
        fails { assets.adopt(choice) }
        UpgradeProbe.onStep = {}; reopen()
        val rebound = assets.inspect().single().request
        val state = store.snapshot()
        val selected = EditCommand(state.generation, state.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(requireNotNull(old.assetId)), rebound.operationId)))
        assertTrue(store.edit(selected) is EditResult.Durable)
        val kept = store.snapshot()
        assertEquals(rebound, assets.adopt(choice))
        assertEquals(kept, store.snapshot())
        assertEquals(AssetImportPhase.Consumed, assets.register(rebound).phase)
    }

    @Test fun missingOriginalBlocksResumeButExplicitDiscardAdoptionCanFinishSafely() = runBlocking {
        val old = registered(); assertTrue(original(old).delete()); restore()
        fails { assets.adopt(adoption(old)) }
        assertEquals(old, assets.inspect().single())
        val rebound = assets.adopt(adoption(old, ImportAdoptionPurpose.Discard))
        assertEquals(AssetImportPhase.Discarding, assets.inspect().single().phase)
        fails { assets.register(rebound) }
        assertEquals(AssetImportPhase.Discarded, assets.discard(rebound).phase)
        assertFalse(original(old).exists())
    }

    @Test fun adoptionReceiptFailureRollsBackGenerationBindingAndSameActionCanRetry() = runBlocking {
        val old = registered(); restore()
        val choice = adoption(old)
        val before = store.snapshot()
        raw("CREATE TRIGGER reject_adoption BEFORE INSERT ON operation_receipt BEGIN SELECT RAISE(ABORT, 'adoption receipt failure'); END")
        fails { assets.adopt(choice) }
        assertEquals(before, store.snapshot())
        assertEquals(old, assets.inspect().single())
        raw("DROP TRIGGER reject_adoption")
        assertEquals(choice.generation, assets.adopt(choice).generation)
    }

    @Test fun adoptionReceiptPressureRetiresEpochWithoutLosingUnfinishedJournal() = runBlocking {
        val old = registered(); restore()
        val choice = adoption(old)
        raw("UPDATE store_meta SET receiptCount = 50000 WHERE id = 1")
        fails { assets.adopt(choice) }
        assertEquals(choice.epoch + 1, store.snapshot().epoch)
        assertEquals(old, assets.inspect().single())
        fails { assets.adopt(choice) }
        val refreshed = choice.copy(operationId = UUID.randomUUID(), epoch = store.snapshot().epoch)
        assertEquals(refreshed.epoch, assets.adopt(refreshed).epoch)
    }

    @Test fun closingStoreDrainsAcceptedFileWorkAndRetiredHandleCannotRecreateDiscardedStage() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val oldHandle = assets
        val request = request()
        val source = object : ByteArrayInputStream(ByteArray(64)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                entered.countDown(); check(release.await(10, TimeUnit.SECONDS)); return super.read(b, off, len)
            }
        }
        val writing = async(Dispatchers.IO) { assets.stage(request, source) }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val closing = async(Dispatchers.IO) { store.close() }
        try { delay(100); assertFalse(closing.isCompleted) } finally { release.countDown() }
        assertEquals(AssetImportPhase.Staged, writing.await().phase)
        closing.await()
        store = DurableStore.open(context, name); assets = store.assets()
        assertEquals(AssetImportPhase.Discarded, assets.discard(request).phase)
        fails { oldHandle.stage(request, input()) }
        assertFalse(File(namespace(), "staging/${request.operationId}.part").exists())
    }
}
