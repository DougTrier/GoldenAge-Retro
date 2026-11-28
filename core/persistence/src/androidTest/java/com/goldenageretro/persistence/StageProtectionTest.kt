/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StageProtectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var assets: AssetImports
    private lateinit var request: AssetImportRequest
    private val bytes = ByteArray(64) { it.toByte() }
    private val root get() = DatabaseGenerations.directory(context, name)
    private val namespace get() = File(context.noBackupFilesDir, "assets-${root.name.removePrefix("database-")}")
    private val part get() = File(namespace, "staging/${request.operationId}.part")

    @Before fun setup() = runBlocking {
        name = "persistence-test-stage-pins-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); assets = store.assets()
        val snapshot = store.snapshot()
        request = AssetImportRequest(snapshot.generation, UUID.randomUUID(), 64, snapshot.epoch)
    }
    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
    }
    @After fun cleanup() = runBlocking { UpgradeProbe.onStep = {}; if (::store.isInitialized) store.close() }
    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected refusal", failed)
    }
    private suspend fun retained(): UUID {
        store.inspectRecovery()
        val id = UUID.randomUUID()
        DatabaseGenerations.vacuum(DatabaseGenerations.activeFile(context, name), DatabaseGenerations.newDatabase(root, id))
        store.cancelRecoveryInspection(); assets = store.assets()
        return id
    }
    private suspend fun reserved() {
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetAfterStage) throw IOException("sealed before journal") }
        fails { assets.stage(request, ByteArrayInputStream(bytes)) }; UpgradeProbe.onStep = {}
        assertEquals(AssetImportPhase.Reserved, assets.inspect().single { it.request.operationId == request.operationId }.phase)
    }
    private suspend fun restoreAndRegister(id: UUID) {
        val source = store.inspectRecovery().candidates.single { it.physicalGeneration == id }
        store.recover(source, UUID.randomUUID()); assets = store.assets()
        val old = assets.inspect().single { it.request.operationId == request.operationId }; val current = store.snapshot()
        val rebound = assets.adopt(ImportAdoptionRequest(UUID.randomUUID(), current.generation, current.epoch, old, ImportAdoptionPurpose.Resume))
        assets.recoverStaged(rebound)
        val registered = assets.register(rebound)
        assertArrayEquals(bytes, File(namespace, "objects/${registered.content!!.sha256}/original.blob").readBytes())
    }

    @Test fun cancellingCurrentImportPreservesStageNeededByRetainedCopy() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); val copy = retained()
        assets.discard(request)
        assertTrue("Retained staged import needs its complete bytes", part.exists())
        assertArrayEquals(bytes, part.readBytes()); restoreAndRegister(copy)
    }

    @Test fun cancellingPreservesSealedStageForRetainedReservedJournal() = runBlocking {
        reserved(); val copy = retained()
        assets.discard(request)
        assertTrue("Reserved recovery cannot infer a published hash", part.exists())
        assertArrayEquals(bytes, part.readBytes()); restoreAndRegister(copy)
    }

    @Test fun publishingPreservesStageForRetainedReservedJournal() = runBlocking {
        reserved(); val copy = retained()
        assets.recoverStaged(request); assets.register(request)
        assertTrue("Publication cannot consume another generation's reserved stage", part.exists())
        assertArrayEquals(bytes, part.readBytes()); restoreAndRegister(copy)
    }

    @Test fun explicitCleanupReleasesBytesOnlyAfterTheRetainedOwnerIsRetired() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); val copy = retained()
        assertTrue(assets.stagingProtection(request.operationId).generations.contains(copy.toString()))
        fails { assets.reconcileStaging(request) }
        assets.discard(request)
        assertEquals(StageCleanupResult.RetainedForRecovery, assets.reconcileStaging(request))
        store.inspectRecovery()
        store.retireGeneration(RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == copy }))
        store.cancelRecoveryInspection(); assets = store.assets()
        assertEquals(StageCleanupResult.RemovedOrAbsent, assets.reconcileStaging(request))
        assertFalse(part.exists())
        assertEquals(StageCleanupResult.RemovedOrAbsent, assets.reconcileStaging(request))
    }

    @Test fun corruptRetainedDatabaseProtectsStageUntilExplicitGenerationRetirement() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); val copy = retained()
        DatabaseGenerations.database(root, copy).writeBytes(ByteArray(256))
        assertTrue(assets.stagingProtection(request.operationId).uncertain)
        assets.discard(request)
        assertEquals(StageCleanupResult.RetainedUncertain, assets.reconcileStaging(request))
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun unsupportedRetainedSchemaAndUnsafeDirectoryNeverEstablishAbsence() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); val copy = retained()
        BundledSQLiteDriver().open(DatabaseGenerations.database(root, copy).path).use { it.execSQL("PRAGMA user_version = 999") }
        assertTrue(assets.stagingProtection(request.operationId).uncertain)
        val linked = File(root, "g-${UUID.randomUUID()}")
        android.system.Os.symlink(namespace.path, linked.path)
        assertTrue(assets.stagingProtection(request.operationId).uncertain)
        assets.discard(request); assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun fixedLegacyCopyProtectsItsUnfinishedImport() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); store.inspectRecovery()
        val legacy = context.getDatabasePath(name)
        assertTrue(legacy.parentFile!!.isDirectory || legacy.parentFile!!.mkdirs())
        DatabaseGenerations.vacuum(DatabaseGenerations.activeFile(context, name), legacy)
        store.cancelRecoveryInspection(); assets = store.assets()
        assertTrue(assets.stagingProtection(request.operationId).generations.contains("legacy"))
        assets.discard(request); assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun truncatedInventoryConservativelyRetainsUnclaimedBytes() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes))
        repeat(32) { File(root, "extra-$it").writeText("retain") }
        assets.discard(request)
        assertEquals(StageCleanupResult.RetainedUncertain, assets.reconcileStaging(request))
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun fourProtectedStagesStayBoundedWhilePublicationCanMakeOneReservedCopy() = runBlocking {
        val requests = (0 until 4).map { request.copy(operationId = if (it == 0) request.operationId else UUID.randomUUID()) }
        for (r in requests) assets.stage(r, ByteArrayInputStream(bytes))
        retained()
        assets.register(request)
        assertEquals(4, File(namespace, "staging").list()!!.size)
        for (r in requests) assets.discard(r)
        val fifth = request.copy(operationId = UUID.randomUUID())
        fails { assets.stage(fifth, ByteArrayInputStream(bytes)) }
        assertEquals(4, File(namespace, "staging").list()!!.size)
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun interruptedProtectedPublicationRebuildsOnlyItsWritableDuplicate() = runBlocking {
        reserved(); val copy = retained(); assets.recoverStaged(request)
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetBeforeProtectedPublicationSeal) throw IOException("copy cut") }
        fails { assets.register(request) }; UpgradeProbe.onStep = {}
        val duplicate = File(namespace, "staging/${request.operationId}.bundle/original.blob")
        assertTrue(duplicate.exists()); assertArrayEquals(bytes, part.readBytes())
        store.close(); store = DurableStore.open(context, name); assets = store.assets()
        assets.register(request)
        assertFalse(duplicate.exists()); assertArrayEquals(bytes, part.readBytes()); restoreAndRegister(copy)
    }

    @Test fun partialProtectedDuplicateRetriesFromVerifiedSealedOriginal() = runBlocking {
        val large = ByteArray(96 * 1024) { (it % 239).toByte() }
        request = request.copy(maxBytes = large.size.toLong())
        assets.stage(request, ByteArrayInputStream(large)); val copy = retained()
        val snapshot = DatabaseGenerations.database(root, copy)
        val fingerprint = DatabaseGenerations.fingerprint(snapshot, DatabaseGenerations.VERSION)
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetDuringProtectedPublicationCopy) throw IOException("partial duplicate") }
        fails { assets.register(request) }; UpgradeProbe.onStep = {}
        val duplicate = File(namespace, "staging/${request.operationId}.bundle/original.blob")
        assertArrayEquals(large.copyOf(64 * 1024), duplicate.readBytes())
        assertArrayEquals(large, part.readBytes())
        val before = store.snapshot()
        store.close(); store = DurableStore.open(context, name); assets = store.assets()
        val registered = assets.register(request)
        assertEquals(AssetImportPhase.Registered, registered.phase)
        assertFalse(duplicate.exists()); assertArrayEquals(large, part.readBytes())
        assertArrayEquals(large, File(namespace, "objects/${registered.content!!.sha256}/original.blob").readBytes())
        assertEquals(before, store.snapshot()); assertEquals(fingerprint, DatabaseGenerations.fingerprint(snapshot, DatabaseGenerations.VERSION))
        assertEquals(StageCleanupResult.RetainedForRecovery, assets.reconcileStaging(request))
        assertEquals(registered, assets.register(request))
    }

    @Test fun partialDuplicateRetriesAfterItsOnlyRetainedOwnerIsRetired() = runBlocking {
        val large = ByteArray(96 * 1024) { (it % 239).toByte() }
        request = request.copy(maxBytes = large.size.toLong())
        assets.stage(request, ByteArrayInputStream(large)); val copy = retained()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetDuringProtectedPublicationCopy) throw IOException("partial duplicate") }
        fails { assets.register(request) }; UpgradeProbe.onStep = {}
        val duplicate = File(namespace, "staging/${request.operationId}.bundle/original.blob")
        assertArrayEquals(large.copyOf(64 * 1024), duplicate.readBytes())
        assertArrayEquals(large, part.readBytes())
        store.inspectRecovery()
        store.retireGeneration(RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == copy }))
        store.cancelRecoveryInspection(); assets = store.assets()
        assertFalse(assets.stagingProtection(request.operationId).required)
        val before = store.snapshot()
        store.close(); store = DurableStore.open(context, name); assets = store.assets()
        val registered = assets.register(request)
        assertEquals(AssetImportPhase.Registered, registered.phase)
        assertArrayEquals(large, File(namespace, "objects/${registered.content!!.sha256}/original.blob").readBytes())
        assertEquals(before, store.snapshot())
        assertFalse(part.exists()); assertFalse(duplicate.exists())
        assertEquals(StageCleanupResult.RemovedOrAbsent, assets.reconcileStaging(request))
        assertEquals(registered, assets.register(request))
    }

    @Test fun sealedMismatchAfterRetiringOwnerPreservesBothFiles() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); val copy = retained()
        val bundle = File(namespace, "staging/${request.operationId}.bundle").also { assertTrue(it.mkdir()) }
        val wrong = ByteArray(64) { 7 }
        val duplicate = File(bundle, "original.blob").also { it.writeBytes(wrong); android.system.Os.chmod(it.path, 256) }
        store.inspectRecovery()
        store.retireGeneration(RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == copy }))
        store.cancelRecoveryInspection(); assets = store.assets()
        assertFalse(assets.stagingProtection(request.operationId).required)
        val before = store.snapshot()
        fails { assets.register(request) }
        assertEquals(before, store.snapshot())
        assertArrayEquals(bytes, part.readBytes()); assertArrayEquals(wrong, duplicate.readBytes())
        assertEquals(AssetImportPhase.Staged, assets.inspect().single().phase)
    }

    @Test fun protectedPublicationDoesNotHoldSettingsWriterAndRecoveryDrainsIt() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); retained()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetBeforeProtectedPublicationSeal) {
            entered.countDown(); check(release.await(10, TimeUnit.SECONDS))
        } }
        val publication = async(Dispatchers.IO) { assets.register(request) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val state = store.snapshot()
            assertTrue(store.edit(EditCommand(state.generation, state.epoch, UUID.randomUUID(), "settings",
                listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(true))))) is EditResult.Durable)
            val inspection = async(Dispatchers.IO) { store.inspectRecovery() }
            delay(50); assertFalse(inspection.isCompleted)
            release.countDown(); publication.await(); inspection.await()
            store.cancelRecoveryInspection(); assets = store.assets()
            assertEquals(FieldValue.BooleanValue(true), store.snapshot().fields.getValue(SettingKey.ReducedMotion).value)
            assertArrayEquals(bytes, part.readBytes())
        } finally { release.countDown(); UpgradeProbe.onStep = {} }
    }

    @Test fun abandonedDuplicatePreventsAnotherPublicationCopyUntilReconciled() = runBlocking {
        val other = request.copy(operationId = UUID.randomUUID())
        assets.stage(request, ByteArrayInputStream(bytes))
        assets.stage(other, ByteArrayInputStream(ByteArray(64) { 9 })); retained()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetBeforeProtectedPublicationSeal) throw IOException("first duplicate") }
        fails { assets.register(request) }; UpgradeProbe.onStep = {}
        fails { assets.register(other) }
        assertEquals(1, File(namespace, "staging").list()!!.count { it.endsWith(".bundle") })
        assertFalse(File(namespace, "staging/${other.operationId}.bundle").exists())
        assets.register(request); assets.register(other)
        assertArrayEquals(bytes, part.readBytes())
        assertEquals(2, File(namespace, "staging").list()!!.size)
    }

    @Test fun sealedMismatchedDuplicateCannotBeRebuiltOrDeleteProtectedPart() = runBlocking {
        assets.stage(request, ByteArrayInputStream(bytes)); retained()
        val bundle = File(namespace, "staging/${request.operationId}.bundle").also { assertTrue(it.mkdir()) }
        val duplicate = File(bundle, "original.blob").also { it.writeBytes(ByteArray(64) { 7 }); android.system.Os.chmod(it.path, 256) }
        fails { assets.register(request) }
        assertArrayEquals(bytes, part.readBytes()); assertArrayEquals(ByteArray(64) { 7 }, duplicate.readBytes())
    }

    @Test fun deduplicatedPublicationStillKeepsReservedRecoveryStage() = runBlocking {
        val other = request.copy(operationId = UUID.randomUUID())
        assets.stage(other, ByteArrayInputStream(bytes)); assets.register(other)
        reserved(); val copy = retained()
        assets.recoverStaged(request); assets.register(request)
        assertArrayEquals(bytes, part.readBytes()); restoreAndRegister(copy)
    }

    @Test fun cancellingInterruptedPublicationFreesOnlyTheRedundantCopy() = runBlocking {
        val other = request.copy(operationId = UUID.randomUUID())
        assets.stage(request, ByteArrayInputStream(bytes))
        assets.stage(other, ByteArrayInputStream(ByteArray(64) { 9 })); retained()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetBeforeProtectedPublicationSeal) throw IOException("duplicate") }
        fails { assets.register(request) }; UpgradeProbe.onStep = {}
        assertEquals(AssetImportPhase.Discarded, assets.discard(request).phase)
        assertFalse(File(namespace, "staging/${request.operationId}.bundle").exists())
        assertArrayEquals(bytes, part.readBytes())
        assertEquals(StageCleanupResult.RetainedForRecovery, assets.reconcileStaging(request))
        assets.register(other)
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun publicationDuplicateMustFitInsideTheExistingAggregateByteBudget() = runBlocking {
        val files = DurableFiles.open(context, namespace.name)
        val staging = File(namespace, "staging")
        val fixtures = (0 until 4).map {
            File(staging, "${UUID.randomUUID()}.part").also { file ->
                RandomAccessFile(file, "rw").use { it.setLength(128L * 1024 * 1024) }
            }
        }
        files.checkPublicationBudget(0)
        fails { files.checkPublicationBudget(1) }
        assertTrue(fixtures.all { it.length() == 128L * 1024 * 1024 })
        assertTrue(fixtures.last().delete())
        files.checkPublicationBudget(128L * 1024 * 1024)
    }
}
