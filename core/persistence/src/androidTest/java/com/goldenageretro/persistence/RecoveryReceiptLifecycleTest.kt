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
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Current66 startup and recovery qualification (baseline482), retaining independently constructed exported55
 * sources/requests/receipts. L01-L03 prove actual startup/stale-selection/retained-evidence behavior; L04-L05
 * prove prepared GARREC1 refuses current publication after real reopen, including a genuine55 target staged
 * to66. Historical55/56-era execution is not claimed. L06 retains acknowledged-current outcome/no-republish.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryReceiptLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-receipt-lifecycle-${UUID.randomUUID()}.db"
    private var store: DurableStore? = null

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store?.close()
        deleteTestDatabase(context, name)
    }

    private fun root() = DatabaseGenerations.directory(context, name)
    private fun target(id: UUID) = DatabaseGenerations.database(root(), id)
    private fun receiptFile(id: UUID) = File(requireNotNull(target(id).parentFile), "recovery.record")

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** Receipt bytes written independently of the production encoder: lines, then their digest. */
    private fun literal(vararg body: String): ByteArray {
        val text = body.joinToString("\n", postfix = "\n")
        return (text + sha(text.toByteArray()) + "\n").toByteArray()
    }

    private fun raw(file: File, block: (SQLiteConnection) -> Unit) = BundledSQLiteDriver().open(file.path).use(block)

    /** A schema 55 store file built from the exported 55 schema (identity included), with one durable receipt. */
    private fun schema55(file: File, generation: UUID) = raw(file) { db ->
        db.execSQL("PRAGMA journal_mode = WAL")
        db.execSQL("PRAGMA synchronous = FULL")
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/55.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val tables = schema.getJSONArray("entities")
        for (index in 0 until tables.length()) {
            val table = tables.getJSONObject(index)
            val tableName = table.getString("tableName")
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
            val indices = table.optJSONArray("indices") ?: JSONArray()
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql").replace("\${TABLE_NAME}", tableName))
            }
        }
        val queries = schema.getJSONArray("setupQueries")
        for (index in 0 until queries.length()) db.execSQL(queries.getString(index))
        db.execSQL("PRAGMA user_version = 55")
        db.prepare("INSERT INTO store_meta VALUES (1, ?, 2, 1, 0, 1, 124)").use {
            it.bindText(1, generation.toString()); it.step()
        }
        db.prepare("INSERT INTO operation_receipt VALUES (?, ?, 1, 1, 124)").use {
            it.bindText(1, UUID.randomUUID().toString()); it.bindText(2, "a".repeat(64)); it.step()
        }
        RootRegistryEpoch.install(db)
        ProjectionEvidenceEpoch.install(db, 44)
        LocalLibraryBindingGuards.install(db)
        LibraryProjectionEpoch.install(db, 39)
        LibraryBrowseEpoch.install(db)
        LibraryGameStateEpoch.install(db)
        db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.step()) }
    }

    /** What 55-era recovery left of [operation] from [from]: its snapshot, its rotated target and its receipt. */
    private class Legacy(val selected: RecoveryCandidate, val operation: UUID, val previous: UUID, val logical: UUID,
        val revision: Long)

    /** The 55-era recovery of [selected] as [operation]: snapshot, target, rotation, prior selector and GARREC1. */
    private fun recover55(selected: RecoveryCandidate, operation: UUID, state: String): Legacy {
        val root = root()
        val source = DatabaseGenerations.database(root, requireNotNull(selected.physicalGeneration))
        val previous = UUID.randomUUID()
        val snapshot = DatabaseGenerations.newDatabase(root, previous)
        DatabaseGenerations.vacuum(source, snapshot)
        val candidate = DatabaseGenerations.newDatabase(root, operation)
        DatabaseGenerations.vacuum(snapshot, candidate)
        val logical = UUID.randomUUID()
        var revision = -1L
        raw(candidate) { db ->
            db.prepare("UPDATE store_meta SET generation=?, epoch=epoch+1, retiredThrough=epoch, receiptCount=0, " +
                "receiptBytes=0 WHERE id=1").use { it.bindText(1, logical.toString()); it.step() }
            db.execSQL("DELETE FROM operation_receipt")
            db.execSQL("DELETE FROM navigation_receipt")
            db.execSQL("DELETE FROM provider_receipt")
            revision = db.prepare("SELECT revision FROM store_meta WHERE id=1").use { check(it.step()); it.getLong(0) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.step()) }
        }
        File(requireNotNull(candidate.parentFile), "prior-selector.record")
            .writeBytes(File(root, "active.record").readBytes())
        val request = sha(("${selected.namespace}\n${selected.physicalGeneration}\n${selected.schema}\n" +
            "${selected.fingerprint}\n${selected.selectorToken}\n").toByteArray())
        assertEquals("prerequisite: the historical request formula is the store's own",
            DatabaseRecovery.requestDigest(selected, null), request)
        receiptFile(operation).writeBytes(literal("GARREC1", request, "$logical", "$revision", "$previous",
            DatabaseGenerations.fingerprint(candidate, RecoveryReceipts.LEGACY_SCHEMA), state))
        return Legacy(selected, operation, previous, logical, revision)
    }

    /** A schema 55 generation store, never opened by schema 56 code, and its selected source candidate. */
    private suspend fun legacyStore(): RecoveryCandidate {
        val root = root()
        DatabaseGenerations.makeDirectory(root)
        val active = UUID.randomUUID()
        schema55(DatabaseGenerations.newDatabase(root, active), UUID.randomUUID())
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(active, null))
        val inventory = DatabaseRecovery.inspect(context, name)
        val selected = inventory.candidates.single { it.physicalGeneration == active }
        assertEquals("prerequisite: the source is a readable schema 55 candidate", 55 to RecoveryReadability.Readable,
            selected.schema to selected.readability)
        return selected
    }

    /** The first schema 56 startup: open, read, and the active generation it chose. */
    private suspend fun startup(): Pair<StoreSnapshot, File> {
        val opened = DurableStore.open(context, name).also { store = it }
        return opened.snapshot() to DatabaseGenerations.activeFile(context, name)
    }

    /** A replay of [legacy] after startup, by its refusal message, and that the active generation stayed [active]. */
    private suspend fun refusedAfterStartup(legacy: Legacy, active: File): String? {
        val opened = requireNotNull(store)
        opened.inspectRecovery()
        val refusal = runCatching { opened.recover(legacy.selected, legacy.operation) }.exceptionOrNull()
        assertEquals("nothing is republished", active, DatabaseGenerations.activeFile(context, name))
        return refusal?.let { it.message ?: it.javaClass.simpleName }
    }

    @Test fun l01APendingSchema55RecoveryIsRefusedStaleAfterTheSchema56Startup() = runBlocking {
        val selected = legacyStore()
        val legacy = recover55(selected, UUID.randomUUID(), "prepared")
        val before = folderBytes(legacy.operation, legacy.previous)
        val (snapshot, active) = startup()
        assertEquals("the source's data is migrated intact", selected.logicalGeneration, snapshot.generation)
        assertEquals("replay of the old selection is refused as stale", "Recovery selection is stale",
            refusedAfterStartup(legacy, active))
        // 195 C1: the 194 C1 prediction (retired) is kept verbatim in analysis/history; the current bounded cleanup
        // retains the pending target and its dependency, unchanged, for explicit resolution.
        assertTrue("the pending target is retained", target(legacy.operation).exists())
        assertTrue("its dependency snapshot is retained", target(legacy.previous).exists())
        assertEquals("both are byte-unchanged", before, folderBytes(legacy.operation, legacy.previous))
    }

    /** Every file's bytes in [ids]' generation folders, by name. */
    private fun folderBytes(vararg ids: UUID): Map<String, List<Byte>> = ids.flatMap { id ->
        File(root(), "g-$id").listFiles().orEmpty().map { "g-$id/${it.name}" to it.readBytes().toList() }
    }.toMap()

    @Test fun l02AnActiveButUnmarkedSchema55RecoveryKeepsItsDataButCannotReconcile() = runBlocking {
        val selected = legacyStore()
        val legacy = recover55(selected, UUID.randomUUID(), "prepared")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(legacy.operation, legacy.previous))
        val (snapshot, active) = startup()
        assertEquals("the published recovery's data survives the startup", legacy.logical, snapshot.generation)
        assertEquals("its lost acknowledgment cannot be reconciled; refused as stale (D-194-3)",
            "Recovery selection is stale", refusedAfterStartup(legacy, active))
    }

    @Test fun l03AnAppliedSchema55RecoveryIsNeverRepublishedAfterALaterGenerationAndStartup() = runBlocking {
        val selected = legacyStore()
        val first = recover55(selected, UUID.randomUUID(), "applied")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(first.operation, first.previous))
        val later = DatabaseRecovery.inspect(context, name).candidates.single {
            it.physicalGeneration == first.operation
        }
        val second = recover55(later, UUID.randomUUID(), "applied")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(second.operation, second.previous))
        val (snapshot, active) = startup()
        assertEquals("the latest acknowledged data stays active", second.logical, snapshot.generation)
        assertEquals("the old applied replay is refused, never republished (D-194-4)", "Recovery selection is stale",
            refusedAfterStartup(first, active))
    }

    /** A current store with one durable edit, its source selected, and recovery cut before publication. */
    private suspend fun preparedOnCurrent(): Pair<RecoveryCandidate, UUID> {
        val opened = DurableStore.open(context, name).also { store = it }
        val initial = opened.snapshot()
        val edit = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertTrue("prerequisite: a durable edit", opened.edit(edit) is EditResult.Durable)
        val source = DatabaseGenerations.activeFile(context, name)
        val chosen = opened.inspectRecovery().candidates.single {
            it.physicalGeneration == UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
        }
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) throw IOException("cut") }
        val cut = runCatching { opened.recover(chosen, id) }.exceptionOrNull()
        UpgradeProbe.onStep = {}
        assertEquals("prerequisite: cut before publication", "cut", cut?.message)
        return chosen to id
    }

    /** Rewrites [id]'s receipt as an isolated legacy GARREC1, then closes and reopens the store for real. */
    private suspend fun legacyThenReopen(id: UUID) {
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        receiptFile(id).writeBytes(literal("GARREC1", prior.request, "${prior.logical}", "${prior.revision}",
            "${prior.previous}", DatabaseGenerations.fingerprint(target(id), RecoveryReceipts.LEGACY_SCHEMA),
            "prepared"))
        requireNotNull(store).close()
        val reopened = DurableStore.open(context, name).also { store = it }
        reopened.inspectRecovery()
    }

    private suspend fun refusedLegacyAfterReopen(chosen: RecoveryCandidate, id: UUID) {
        val selector = File(root(), "active.record")
        val selectorBytes = selector.readBytes()
        val receiptBytes = receiptFile(id).readBytes()
        val active = DatabaseGenerations.activeFile(context, name)
        val sourceBytes = active.readBytes()
        val legacy = DatabaseRecovery.readReceipt(receiptFile(id))
        assertEquals(null, legacy.schema)
        assertTrue(!legacy.applied)
        val outcome = runCatching { requireNotNull(store).recover(chosen, id) }
        assertEquals("Legacy recovery receipts need schema 56 code", outcome.exceptionOrNull()?.message)
        assertEquals(active, DatabaseGenerations.activeFile(context, name))
        assertArrayEquals(selectorBytes, selector.readBytes())
        assertArrayEquals(receiptBytes, receiptFile(id).readBytes())
        assertArrayEquals(sourceBytes, active.readBytes())
        assertEquals(legacy, DatabaseRecovery.readReceipt(receiptFile(id)))
        assertTrue(String(receiptFile(id).readBytes()).startsWith("GARREC1\n"))
    }

    @Test fun l04APreparedLegacyReceiptOnACurrentTargetIsRefusedAfterARealReopen() = runBlocking {
        val (chosen, id) = preparedOnCurrent()
        legacyThenReopen(id)
        refusedLegacyAfterReopen(chosen, id)
    }

    @Test fun l05AGenuineSchema55PreparedTargetStagesButCannotPublishAfterARealReopen() = runBlocking {
        val chosen = legacyStore()
        val legacy = recover55(chosen, UUID.randomUUID(), "prepared")
        assertEquals(55, DatabaseGenerations.version(target(legacy.operation)))
        val reopened = DurableStore.open(context, name).also { store = it }
        reopened.inspectRecovery() // No startup snapshot: preserve the original55 selection and selector.
        reopened.close()
        val again = DurableStore.open(context, name).also { store = it }
        again.inspectRecovery()
        refusedLegacyAfterReopen(chosen, legacy.operation)
        assertEquals("staging really reached the current schema before the legacy guard", DatabaseGenerations.VERSION,
            DatabaseGenerations.version(target(legacy.operation)))
    }

    @Test fun l06ACurrentAppliedReceiptIsNeverRepublishedAfterALaterGenerationAndARealReopen() = runBlocking {
        val opened = DurableStore.open(context, name).also { store = it }
        opened.snapshot()
        val source = DatabaseGenerations.activeFile(context, name)
        val first = opened.inspectRecovery().candidates.single {
            it.physicalGeneration == UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
        }
        val firstId = UUID.randomUUID()
        val firstResult = opened.recover(first, firstId)
        val second = opened.inspectRecovery().candidates.single { it.physicalGeneration == firstId }
        opened.recover(second, UUID.randomUUID())
        val newest = opened.snapshot()
        opened.close()
        val reopened = DurableStore.open(context, name).also { store = it }
        assertEquals("prerequisite: the later generation survives the reopen", newest, reopened.snapshot())
        reopened.inspectRecovery()
        assertEquals("a current applied receipt returns its acknowledged outcome after a real reopen", firstResult,
            reopened.recover(first, firstId))
        reopened.cancelRecoveryInspection()
        assertEquals("without republishing over the later generation", newest, reopened.snapshot())
    }
}
