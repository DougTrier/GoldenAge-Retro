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
import java.security.MessageDigest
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

/** Real app-UID directory permission failures; never alters a shared root or personal file. */
@RunWith(AndroidJUnit4::class)
class AssetFilesystemFailureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val candidate = ByteArray(96 * 1024) { ((it + 17) % 239).toByte() }
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var assets: AssetImports
    private lateinit var baseline: StoreSnapshot
    private lateinit var oldAsset: UUID

    @get:Rule val retainFailedFixtures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("FILESYSTEM_FIXTURE_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }

    @Before fun setup(): Unit = runBlocking {
        name = "persistence-test-fs-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); assets = store.assets()
        val initial = store.snapshot()
        val request = request(original)
        assets.stage(request, ByteArrayInputStream(original))
        oldAsset = requireNotNull(assets.register(request).assetId)
        val select = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(oldAsset), request.operationId)))
        assertEquals(EditResult.Durable(select.operationId, 1), store.edit(select))
        baseline = store.snapshot()
    }
    @After fun close(): Unit = runBlocking { if (::store.isInitialized) store.close() }
    private fun trace(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0,
        Bundle().apply { putString("stream", "$text\n") })
    private fun root() = File(context.noBackupFilesDir, "assets-${DatabaseGenerations.directory(context, name).name.removePrefix("database-")}")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun published(bytes: ByteArray) = File(root(), "objects/${hash(bytes)}/original.blob")
    private fun part(request: AssetImportRequest) = File(root(), "staging/${request.operationId}.part")
    private suspend fun request(bytes: ByteArray) = store.snapshot().let {
        AssetImportRequest(it.generation, UUID.randomUUID(), bytes.size.toLong(), it.epoch)
    }
    private suspend fun reopen() {
        store.close(); store = DurableStore.open(context, name); assets = store.assets()
        val policy = store.snapshot().writerPolicy
        assertEquals(2L, policy.synchronous); assertEquals(1L, policy.foreignKeys); assertEquals("wal", policy.journal)
        trace("FILESYSTEM_REOPEN writer=$policy")
    }
    private suspend fun unchanged() {
        assertEquals(baseline, store.snapshot())
        assertEquals(1, store.undoHistory().size)
        assertArrayEquals(original, published(original).readBytes())
    }
    private suspend fun state(request: AssetImportRequest) = assets.inspect().single { it.request == request }
    private suspend fun catalogCount() = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM managed_asset") { check(it.step()); it.getLong(0) }
    }
    private fun forbiddenSource() = object : ByteArrayInputStream(byteArrayOf()) {
        override fun read(): Int = error("Retry reread source")
        override fun read(b: ByteArray, off: Int, len: Int): Int = error("Retry reread source")
    }

    private suspend fun denied(directoryName: String, operation: String, action: suspend () -> Unit) {
        check(directoryName in setOf("staging", "objects"))
        val directory = File(root(), directoryName)
        check(root().canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
        check(directory.canonicalFile.parentFile == root().canonicalFile)
        val stat = Os.lstat(directory.path)
        check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
        val mode = stat.st_mode and 511; check(mode == 448) // 0700: only our private fixture.
        try {
            Os.chmod(directory.path, 320) // 0500: keep reading/search; deny creation/rename/removal.
            check(Os.lstat(directory.path).st_mode and 511 == 320)
            var denied = false
            try { action() } catch (failure: ErrnoException) {
                assertEquals("Unexpected filesystem error", OsConstants.EACCES, failure.errno)
                denied = true
                trace("FILESYSTEM_DENIED operation=$operation errno=${failure.errno} uid=${Process.myUid()} directory=$directoryName mode=0500 error=${failure.message}")
            }
            assertTrue("Real EACCES required for $operation", denied)
        } finally {
            Os.chmod(directory.path, mode)
            check(Os.lstat(directory.path).st_mode and 511 == mode)
        }
    }

    private suspend fun finishAndPreserveLater(request: AssetImportRequest, bytes: ByteArray) {
        assets.stage(request, forbiddenSource())
        val registered = assets.register(request)
        val asset = requireNotNull(registered.assetId)
        assertEquals(AssetImportPhase.Registered, registered.phase)
        assertArrayEquals(bytes, published(bytes).readBytes())
        unchanged() // Registering an import must not select it.
        val select = EditCommand(baseline.generation, baseline.epoch, UUID.randomUUID(), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 1, FieldValue.Asset(asset), request.operationId)))
        assertEquals(EditResult.Durable(select.operationId, 2), store.edit(select))
        val later = select.copy(operationId = UUID.randomUUID(), changes = listOf(FieldEdit(SettingKey.Wallpaper, 2, FieldValue.Asset(oldAsset))))
        assertEquals(EditResult.Durable(later.operationId, 3), store.edit(later))
        assertEquals(EditResult.Durable(select.operationId, 2), store.edit(select))
        assertEquals(asset, assets.register(request).assetId)
        reopen()
        assertEquals(3L, store.snapshot().revision)
        assertEquals(FieldState(FieldValue.Asset(oldAsset), 3), store.snapshot().fields[SettingKey.Wallpaper])
        assertEquals(3, store.undoHistory().size)
        assertArrayEquals(original, published(original).readBytes())
        trace("FILESYSTEM_RECOVERY exactRetry=true laterSelectionPreserved=true originalsPreserved=true")
    }

    @Test fun deniedStageCreationRetainsReservationAndDoesNotConsumeSource(): Unit = runBlocking {
        val request = request(candidate)
        var reads = 0
        val source = object : ByteArrayInputStream(candidate) {
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; return super.read(b, off, len) }
            override fun read(): Int { reads++; return super.read() }
        }
        denied("staging", "create-stage") { assets.stage(request, source) }
        assertEquals(0, reads); assertFalse(part(request).exists())
        reopen(); unchanged()
        assertEquals(AssetImportPhase.Reserved, state(request).phase); assertEquals(1L, catalogCount())
        assets.stage(request, ByteArrayInputStream(candidate)) // Explicit retry after access is restored.
        finishAndPreserveLater(request, candidate)
    }

    @Test fun deniedPublicationRenameRetainsCompleteBundleAndDoesNotRegister(): Unit = runBlocking {
        val request = request(candidate)
        assets.stage(request, ByteArrayInputStream(candidate))
        denied("objects", "publish-rename") { assets.register(request) }
        assertFalse(published(candidate).exists())
        assertArrayEquals(candidate, File(root(), "staging/${request.operationId}.bundle/original.blob").readBytes())
        reopen(); unchanged()
        assertEquals(AssetImportPhase.Staged, state(request).phase); assertEquals(1L, catalogCount())
        finishAndPreserveLater(request, candidate)
    }

    @Test fun deniedDiscardRetainsPartAndDecisionWithoutRemovingSelectedSameContent(): Unit = runBlocking {
        val request = request(original)
        assets.stage(request, ByteArrayInputStream(original))
        denied("staging", "discard-stage") { assets.discard(request) }
        assertArrayEquals(original, part(request).readBytes())
        reopen(); unchanged()
        assertEquals(AssetImportPhase.Discarding, state(request).phase); assertEquals(1L, catalogCount())
        val discarded = assets.discard(request)
        assertEquals(AssetImportPhase.Discarded, discarded.phase); assertFalse(part(request).exists())
        val later = EditCommand(baseline.generation, baseline.epoch, UUID.randomUUID(), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertEquals(EditResult.Durable(later.operationId, 2), store.edit(later))
        val beforeRetry = store.snapshot()
        assertEquals(discarded, assets.discard(request))
        var refused = false
        try { assets.register(request) } catch (_: IllegalStateException) { refused = true }
        assertTrue(refused)
        reopen(); assertEquals(beforeRetry, store.snapshot()); assertEquals(2, store.undoHistory().size)
        assertArrayEquals(original, published(original).readBytes())
        trace("FILESYSTEM_RECOVERY discardedTerminal=true laterEditPreserved=true originalsPreserved=true")
    }

    @Test fun deniedPostcommitCleanupReconcilesRegisteredDuplicateWithoutNewIdentity(): Unit = runBlocking {
        val request = request(original)
        assets.stage(request, ByteArrayInputStream(original))
        denied("staging", "registered-cleanup") { assets.register(request) }
        assertArrayEquals(original, part(request).readBytes())
        reopen(); unchanged()
        assertEquals(AssetImportPhase.Registered, state(request).phase)
        assertEquals(oldAsset, state(request).assetId); assertEquals(1L, catalogCount())
        val second = request(candidate)
        assets.stage(second, ByteArrayInputStream(candidate))
        val newAsset = requireNotNull(assets.register(second).assetId)
        val later = EditCommand(baseline.generation, baseline.epoch, UUID.randomUUID(), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 1, FieldValue.Asset(newAsset), second.operationId)))
        assertEquals(EditResult.Durable(later.operationId, 2), store.edit(later))
        val beforeRetry = store.snapshot()
        assertEquals(oldAsset, assets.register(request).assetId)
        assertFalse(part(request).exists())
        assertEquals(oldAsset, assets.stage(request, forbiddenSource()).assetId)
        assertEquals(oldAsset, assets.register(request).assetId)
        reopen(); assertEquals(beforeRetry, store.snapshot()); assertEquals(2L, catalogCount())
        assertEquals(2, store.undoHistory().size)
        assertArrayEquals(original, published(original).readBytes()); assertArrayEquals(candidate, published(candidate).readBytes())
        trace("FILESYSTEM_RECOVERY registeredRetained=true duplicateIdentityPreserved=true laterSelectionPreserved=true originalsPreserved=true")
    }
}
