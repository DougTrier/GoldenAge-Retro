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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssetImportsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var assets: AssetImports
    private val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
    @Before fun setup() = runBlocking {
        name = "persistence-test-assets-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name); assets = store.assets(); UpgradeProbe.onStep = {}
    }
    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}; store.close(); deleteTestDatabase(context, name)
    }
    private suspend fun request() = store.snapshot().let { AssetImportRequest(it.generation, UUID.randomUUID(), bytes.size.toLong(), it.epoch) }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); assets = store.assets() }
    private suspend fun raw(sql: String) {
        store.close()
        try { BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use {
            it.execSQL("PRAGMA foreign_keys = ON"); it.execSQL(sql)
        } }
        finally { store = DurableStore.open(context, name); assets = store.assets() }
    }
    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected preserved-data import failure", failed)
    }
    private fun originalFile(content: ContentIdentity): File {
        val namespace = "assets-${DatabaseGenerations.directory(context, name).name.removePrefix("database-")}"
        return File(context.noBackupFilesDir, "$namespace/objects/${content.sha256}/original.blob")
    }

    @Test fun verifiedOriginalAndJournalSurviveReopenWithoutSelectingOrChangingSettings() = runBlocking {
        val before = store.snapshot()
        val request = request()
        val staged = assets.stage(request, ByteArrayInputStream(bytes))
        assertEquals(AssetImportPhase.Staged, staged.phase)
        assertNull(staged.assetId)
        val registered = assets.register(request)
        assertEquals(AssetImportPhase.Registered, registered.phase)
        assertNotNull(registered.assetId)
        assertArrayEquals(bytes, originalFile(requireNotNull(registered.content)).readBytes())
        reopen()
        assertEquals(registered, assets.inspect().single())
        assertEquals(registered, assets.register(request))
        assertEquals(before, store.snapshot())
        assertEquals(AssetProtection(1, emptyMap()), assets.protection(requireNotNull(registered.assetId)))
    }

    @Test fun repeatedRequestDoesNotReadANewSourceAndDuplicateContentSharesIdentity() = runBlocking {
        val first = request()
        assets.stage(first, ByteArrayInputStream(bytes))
        val registered = assets.register(first)
        val forbidden = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = error("Retry must not consume another source")
        }
        assertEquals(registered, assets.stage(first, forbidden))
        val second = request()
        assets.stage(second, ByteArrayInputStream(bytes))
        val duplicate = assets.register(second)
        assertEquals(registered.assetId, duplicate.assetId)
        assertEquals(2L, assets.protection(requireNotNull(duplicate.assetId)).imports)
        assertArrayEquals(bytes, originalFile(requireNotNull(registered.content)).readBytes())
    }

    @Test fun changedLimitAndGenerationCannotReuseAReservedOperation() = runBlocking {
        val request = request()
        assets.stage(request, ByteArrayInputStream(bytes))
        fails { assets.stage(request.copy(maxBytes = request.maxBytes + 1), ByteArrayInputStream(bytes)) }
        fails { assets.register(request.copy(generation = UUID.randomUUID())) }
        assertEquals(AssetImportPhase.Staged, assets.inspect().single().phase)
    }

    @Test fun interruptedWritableStreamRemainsReservedAndCannotBeAdoptedOrRegistered() = runBlocking {
        val request = request()
        val source = object : ByteArrayInputStream(bytes) {
            var calls = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (++calls == 2) throw IOException("synthetic stream failure")
                return super.read(b, off, len)
            }
        }
        fails { assets.stage(request, source) }
        reopen()
        assertEquals(AssetImportPhase.Reserved, assets.inspect().single().phase)
        fails { assets.recoverStaged(request) }
        fails { assets.register(request) }
    }

    @Test fun cutAfterSealCanRecoverVerifiedStageWithoutReadingTheSourceAgain() = runBlocking {
        val request = request()
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetAfterStage) throw IOException("cut after seal") }
        fails { assets.stage(request, ByteArrayInputStream(bytes)) }
        UpgradeProbe.onStep = {}
        reopen()
        assertEquals(AssetImportPhase.Reserved, assets.inspect().single().phase)
        assertEquals(AssetImportPhase.Staged, assets.recoverStaged(request).phase)
        assertEquals(AssetImportPhase.Registered, assets.register(request).phase)
    }

    @Test fun cutAfterPublicationReconcilesDestinationWithoutRecreatingOrReplacingIt() = runBlocking {
        val request = request()
        val staged = assets.stage(request, ByteArrayInputStream(bytes))
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetAfterPublication) throw IOException("lost publication reply") }
        fails { assets.register(request) }
        UpgradeProbe.onStep = {}
        assertArrayEquals(bytes, originalFile(requireNotNull(staged.content)).readBytes())
        reopen()
        assertEquals(AssetImportPhase.Staged, assets.inspect().single().phase)
        assertEquals(AssetImportPhase.Registered, assets.register(request).phase)
    }

    @Test fun registrationTriggerFailureRollsBackCatalogAndJournalTogether() = runBlocking {
        val request = request()
        val staged = assets.stage(request, ByteArrayInputStream(bytes))
        raw("CREATE TRIGGER reject_registration BEFORE UPDATE ON asset_import WHEN NEW.phase = 'Registered' BEGIN SELECT RAISE(ABORT, 'injected registration failure'); END")
        fails { assets.register(request) }
        assertEquals(AssetImportPhase.Staged, assets.inspect().single().phase)
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { db ->
            db.prepare("SELECT COUNT(*) FROM managed_asset").use { assertTrue(it.step()); assertEquals(0L, it.getLong(0)) }
        }
        assertArrayEquals(bytes, originalFile(requireNotNull(staged.content)).readBytes())
        raw("DROP TRIGGER reject_registration")
        assertEquals(AssetImportPhase.Registered, assets.register(request).phase)
    }

    @Test fun corruptOrMissingPublishedOriginalPreservesItsDesiredIdentityAndJournal() = runBlocking {
        val request = request()
        assets.stage(request, ByteArrayInputStream(bytes))
        val registered = assets.register(request)
        val file = originalFile(requireNotNull(registered.content))
        android.system.Os.chmod(file.path, 384)
        file.writeBytes(byteArrayOf(1, 2))
        fails { assets.register(request) }
        assertEquals(registered, assets.inspect().single())
        assertTrue(file.delete())
        fails { assets.register(request) }
        assertEquals(registered, assets.inspect().single())
    }

    @Test fun fourPendingImportsConsumeReserveAndAreNeverEvictedToAdmitAFifth() = runBlocking {
        repeat(4) { val request = request(); assets.stage(request, ByteArrayInputStream(bytes)); assets.register(request) }
        val before = assets.inspect()
        fails { assets.stage(request(), ByteArrayInputStream(bytes)) }
        assertEquals(before, assets.inspect())
    }

    @Test fun slowSourceDoesNotHoldTheSettingsWriter() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val request = request()
        val source = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                started.countDown(); check(release.await(5, TimeUnit.SECONDS)); return super.read(b, off, len)
            }
        }
        val import = async(Dispatchers.IO) { assets.stage(request, source) }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val state = store.snapshot()
            val command = EditCommand(state.generation, state.epoch, UUID.randomUUID(), "manual",
                listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
            assertTrue(store.edit(command) is EditResult.Durable)
        } finally { release.countDown() }
        assertEquals(AssetImportPhase.Staged, import.await().phase)
    }

    @Test fun restrictiveReferencesAndImportOwnershipPreventCatalogDeletion() = runBlocking {
        val request = request()
        assets.stage(request, ByteArrayInputStream(bytes))
        val id = requireNotNull(assets.register(request).assetId)
        fails { raw("DELETE FROM managed_asset") }
        // These raw synthetic reference rows qualify schema constraints, not a public owner-write API.
        for (kind in AssetOwnerKind.entries) raw("INSERT INTO asset_reference VALUES ('${kind.name}', '${UUID.randomUUID()}', 'fixture', '$id')")
        assertEquals(AssetOwnerKind.entries.associateWith { 1L }, assets.protection(id).references)
        raw("DELETE FROM asset_import")
        fails { raw("DELETE FROM managed_asset") }
        assertEquals(0L, assets.protection(id).imports)
    }

    @Test fun databaseRecoveryPreservesCatalogAndJournalButRejectsAutomaticOldGenerationResume() = runBlocking {
        val request = request()
        assets.stage(request, ByteArrayInputStream(bytes))
        val registered = assets.register(request)
        val candidate = store.inspectRecovery().candidates.single()
        store.recover(candidate, UUID.randomUUID())
        assets = store.assets()
        assertNotEquals(request.generation, store.snapshot().generation)
        assertEquals(registered, assets.inspect().single())
        assertEquals(1L, assets.protection(requireNotNull(registered.assetId)).imports)
        fails { assets.register(request) }
        assertArrayEquals(bytes, originalFile(requireNotNull(registered.content)).readBytes())
    }
}
