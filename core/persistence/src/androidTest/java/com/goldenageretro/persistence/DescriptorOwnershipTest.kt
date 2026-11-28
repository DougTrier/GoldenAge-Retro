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
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Resource oracles count only canonical synthetic roots, with a real open-fd positive control. */
@RunWith(AndroidJUnit4::class)
class DescriptorOwnershipTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-descriptor-${UUID.randomUUID()}.db"
    private val namespace = "descriptor-test-${UUID.randomUUID()}"
    private val assetRoot = File(context.noBackupFilesDir, namespace)
    private val databaseRoot get() = DatabaseGenerations.directory(context, name)
    private lateinit var files: DurableFiles
    private lateinit var store: DurableStore
    private val bytes = ByteArray(150_003) { (it % 251).toByte() }

    @Before fun setup() = runBlocking {
        files = DurableFiles.open(context, namespace)
        store = DurableStore.open(context, name)
        assertEquals(emptyList<String>(), descriptors())
        val control = File(assetRoot, "descriptor-control").also { it.writeText("owned") }
        val fd = Os.open(control.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        try { assertEquals(listOf(control.canonicalPath), descriptors()) } finally { Os.close(fd) }
        assertEquals(emptyList<String>(), descriptors())
        assertTrue(control.delete())
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store.close()
        val remaining = descriptors()
        try {
            deleteTestDatabase(context, name)
            check(assetRoot.parentFile!!.canonicalFile == context.noBackupFilesDir.canonicalFile)
            check(assetRoot.name.startsWith("descriptor-test-"))
            Files.walk(assetRoot.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
            }
        } finally {
            assertEquals("Owned handles must close before fixture deletion", emptyList<String>(), remaining)
        }
    }

    private fun descriptors(): List<String> {
        val prefixes = listOf(assetRoot.canonicalPath, databaseRoot.canonicalPath).map { "$it/" }
        return requireNotNull(File("/proc/self/fd").listFiles()).mapNotNull { entry ->
            val target = try { Os.readlink(entry.path) } catch (_: android.system.ErrnoException) { return@mapNotNull null }
            target.takeIf { value -> prefixes.any(value::startsWith) }
        }.sorted()
    }

    private suspend inline fun <reified T : Throwable> fails(block: () -> Unit) {
        try { block(); fail("Expected ${T::class.java.simpleName}") } catch (error: Throwable) {
            if (error !is T) throw error
        }
    }

    @Test fun rejectedCurrentRoomIdentityClosesConnectionsAndPreservesState() = runBlocking {
        val database = rejectableDatabase()
        val before = database.readBytes()
        val selector = File(databaseRoot, "active.record").readBytes()
        repeat(3) {
            store = DurableStore.open(context, name)
            fails<IllegalStateException> { store.snapshot() }
            store.close()
            assertEquals("Rejected current open leaked handles", emptyList<String>(), descriptors())
            assertArrayEquals(before, database.readBytes())
            assertArrayEquals(selector, File(databaseRoot, "active.record").readBytes())
        }
    }

    @Test fun rejectedStagedRoomIdentityClosesConnectionsAndPreservesState() = runBlocking {
        val database = rejectableDatabase()
        val before = database.readBytes()
        val selector = File(databaseRoot, "active.record").readBytes()
        repeat(3) {
            fails<IllegalStateException> { DatabaseGenerations.validateStage(context, database) }
            assertEquals("Rejected stage open leaked handles", emptyList<String>(), descriptors())
            assertArrayEquals(before, database.readBytes())
            assertArrayEquals(selector, File(databaseRoot, "active.record").readBytes())
        }
    }

    @Test fun copiedMigrationFailureClosesConnectionsAndRetainsEveryGeneration() = runBlocking {
        store.snapshot()
        store.close()
        val active = DatabaseGenerations.readManifest(File(databaseRoot, "active.record")).active
        val source = DatabaseGenerations.database(databaseRoot, active)
        // Deliberately inconsistent version: the copied 9-to-10 migration must reject the existing column.
        BundledSQLiteDriver().open(source.canonicalPath).use { it.execSQL("PRAGMA user_version=9") }
        val before = source.readBytes()
        val selector = File(databaseRoot, "active.record").readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, 9)
        store = DurableStore.open(context, name)
        fails<android.database.SQLException> { store.snapshot() }
        store.close()
        assertEquals("Failed copied migration leaked handles", emptyList<String>(), descriptors())
        assertArrayEquals(before, source.readBytes())
        assertArrayEquals(selector, File(databaseRoot, "active.record").readBytes())
        val retained = databaseRoot.listFiles()!!.filter { it.name.startsWith("g-") }
        assertEquals(3, retained.size)
        for (root in retained) {
            val database = File(root, "database.db")
            assertEquals(9, DatabaseGenerations.version(database))
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(database, 9))
        }
    }

    private suspend fun rejectableDatabase(): File {
        store.snapshot()
        store.close()
        assertEquals(emptyList<String>(), descriptors())
        val active = DatabaseGenerations.readManifest(File(databaseRoot, "active.record")).active
        val database = DatabaseGenerations.database(databaseRoot, active)
        BundledSQLiteDriver().open(database.canonicalPath).use {
            it.execSQL("UPDATE room_master_table SET identity_hash='synthetic-wrong-identity' WHERE id=42")
        }
        return database
    }

    @Test fun repeatedAssetPublicationAndJournalReadsCloseHandles() = runBlocking {
        repeat(5) {
            val operation = UUID.randomUUID()
            val stage = files.stage(operation, ByteArrayInputStream(bytes), bytes.size.toLong())
            assertEquals(stage, files.inspectSealedStage(operation))
            val published = files.publish(stage, retainStage = true)
            assertEquals(published, files.verifyPublished(published.content))
            assertArrayEquals(bytes, File(assetRoot, "objects/${published.content.sha256}/original.blob").readBytes())
            files.writeJournal(operation, bytes.copyOf(32))
            assertArrayEquals(bytes.copyOf(32), files.readJournal(operation))
            files.discardStage(operation)
        }
    }

    @Test fun failedAndOversizedStreamsCloseHandlesWithoutPublication() = runBlocking {
        val operation = UUID.randomUUID()
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("synthetic read failure")
        }
        fails<IOException> { files.stage(operation, broken, 128) }
        assertTrue(File(assetRoot, "staging/$operation.part").exists())
        files.discardStage(operation)
        fails<FileLimitExceeded> { files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), 64) }
        assertEquals(0, File(assetRoot, "objects").list()!!.size)
    }

    @Test fun cancelledStreamClosesHandleAndReleasesAdmission() = runBlocking {
        val operation = UUID.randomUUID()
        val cancelled = async {
            val taskContext = coroutineContext
            files.stage(operation, object : InputStream() {
                override fun read(): Int { taskContext.cancel(); return 1 }
            }, 100_000)
        }
        fails<CancellationException> { cancelled.await() }
        assertEquals(0, File(assetRoot, "objects").list()!!.size)
        files.discardStage(operation)
        val resumed = files.stage(UUID.randomUUID(), ByteArrayInputStream(byteArrayOf(3)), 1)
        assertEquals(1L, resumed.content.bytes)
    }

    @Test fun protectedCopyFailureClosesBothHandlesAndRetainsOriginal() = runBlocking {
        val stage = files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong())
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetDuringProtectedPublicationCopy) throw IOException("copy interrupted") }
        fails<IOException> { files.publish(stage, retainStage = true) }
        UpgradeProbe.onStep = {}
        assertArrayEquals(bytes, File(assetRoot, "staging/${stage.operationId}.part").readBytes())
        assertEquals(0, File(assetRoot, "objects").list()!!.size)
        val published = files.publish(stage, retainStage = true)
        assertEquals(published, files.verifyPublished(published.content))
    }

    @Test fun metadataReadsAndBoundRefusalsCloseHandlesAndPreserveBytes() = runBlocking {
        val record = File(assetRoot, "metadata").also { it.writeBytes(bytes.copyOf(32)) }
        repeat(5) {
            assertArrayEquals(bytes.copyOf(32), DatabaseRecovery.boundedRead(record, 32))
            RecoveryMetadata.identity(record, 32)
            fails<DatabaseRecoveryRequired> { DatabaseRecovery.boundedRead(record, 16) }
            fails<IllegalStateException> { RecoveryMetadata.identity(record, 16) }
        }
        assertArrayEquals(bytes.copyOf(32), record.readBytes())
    }

    @Test fun generationRecoveryClosesManifestHeaderAndReceiptHandles() = runBlocking {
        val before = store.snapshot()
        val active = DatabaseGenerations.readManifest(File(databaseRoot, "active.record")).active
        val candidate = store.inspectRecovery().candidates.single { it.physicalGeneration == active }
        store.recover(candidate, UUID.randomUUID())
        val after = store.snapshot()
        assertEquals(before.fields, after.fields)
        assertEquals(before.revision, after.revision)
        assertNotEquals(before.generation, after.generation)
        assertTrue(DatabaseGenerations.database(databaseRoot, active).exists())
    }

    private suspend fun abandonedRetirement(): RetirementRequest {
        store.inspectRecovery()
        val id = UUID.randomUUID()
        val target = File(databaseRoot, "g-$id").also { assertTrue(it.mkdir()) }
        File(target, "database.db").writeBytes(bytes.copyOf(256))
        return RetirementRequest(UUID.randomUUID(), store.inspectRetirement().choices.single { it.generation == id })
    }

    @Test fun retirementClosesJournalHandlesAndPreservesActiveGeneration() = runBlocking {
        val before = store.snapshot()
        val request = abandonedRetirement()
        val result = store.retireGeneration(request)
        assertEquals(result, store.retireGeneration(request))
        assertFalse(File(databaseRoot, "g-${request.choice.generation}").exists())
        store.cancelRecoveryInspection()
        assertEquals(before, store.snapshot())
    }

    @Test fun retirementStopClosesArchiveHandlesAndPreservesRemainingSource() = runBlocking {
        val before = store.snapshot()
        val request = abandonedRetirement()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementPrepared) throw IOException("pause retirement") }
        fails<IOException> { store.retireGeneration(request) }
        UpgradeProbe.onStep = {}
        val stop = RetirementStopRequest(UUID.randomUUID(), requireNotNull(store.inspectRetirementStop().choice))
        val stopped = store.stopRetirement(stop)
        assertEquals(stopped, store.stopRetirement(stop))
        assertArrayEquals(bytes.copyOf(256), File(databaseRoot, "g-${request.choice.generation}/database.db").readBytes())
        store.cancelRecoveryInspection()
        assertEquals(before, store.snapshot())
    }

    @Test fun compoundMaintenanceClosesArchiveHandlesAndRetainsSource() = runBlocking {
        val before = store.snapshot()
        store.inspectRecovery()
        val selector = File(databaseRoot, "active.record")
        val active = DatabaseGenerations.readManifest(selector).active
        selector.writeText("damaged selector")
        File(databaseRoot, "retirement.record").writeText("damaged retirement")
        val choice = store.inspectMaintenanceRecovery().choices.single { it.source.physicalGeneration == active }
        store.recoverMaintenance(MaintenanceRecoveryRequest(UUID.randomUUID(), choice))
        val after = store.snapshot()
        assertEquals(before.fields, after.fields)
        assertEquals(before.revision, after.revision)
        assertNotEquals(before.generation, after.generation)
        assertTrue(DatabaseGenerations.database(databaseRoot, active).exists())
    }
}
