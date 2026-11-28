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
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Automatic cleanup is not explicit abandonment (baseline 195; baseline 13 owner rule kept; research: SQLite "How To
 * Corrupt" §1.3, deleting recovery-required state defeats recovery). The first schema 56 startup keeps an unfinished
 * schema 55 recovery's own target, with its snapshot, while the store holds at most the reserve's generations; the old
 * selection is still refused stale by the unchanged fences, and its files stay for explicit resolution. Two cases are
 * observations with acceptance open, never a claim that one invariant prevails: an applied acknowledgment is gone with
 * its superseded generation and its replay refused, never success (D-195-2); and past the bound the prior cleanup
 * still retires the pending target while the store opens (D-195-1). Realistic schema 55 stores are built as 194 C1's
 * lifecycle fixture (55 schema
 * asset with identity, historical request formula, 55-era outputs, independent GARREC1). Same-process reopen only.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryRetentionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-recovery-retention-${UUID.randomUUID()}.db"
    private var store: DurableStore? = null

    @After fun cleanup() = runBlocking {
        store?.close()
        deleteTestDatabase(context, name)
    }

    private fun root() = DatabaseGenerations.directory(context, name)
    private fun folder(id: UUID) = File(root(), "g-$id")
    private fun receiptFile(id: UUID) = File(folder(id), "recovery.record")

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun literal(vararg body: String): ByteArray {
        val text = body.joinToString("\n", postfix = "\n")
        return (text + sha(text.toByteArray()) + "\n").toByteArray()
    }

    private fun raw(file: File, block: (SQLiteConnection) -> Unit) = BundledSQLiteDriver().open(file.path).use(block)

    /** A schema 55 store file from the exported 55 schema (identity included), with one durable receipt. */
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
                db.execSQL(indices.getJSONObject(position).getString("createSql")
                    .replace("\${TABLE_NAME}", tableName))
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

    private class Legacy(val selected: RecoveryCandidate, val operation: UUID, val previous: UUID, val logical: UUID)

    /** The 55-era recovery of [selected] as a new operation: snapshot, rotated target, prior selector and GARREC1. */
    private fun recover55(selected: RecoveryCandidate, state: String): Legacy {
        val root = root()
        val operation = UUID.randomUUID()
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
        return Legacy(selected, operation, previous, logical)
    }

    /** A schema 55 generation store never opened by schema 56 code; [withPrevious] adds a rollback generation. */
    private suspend fun legacyStore(withPrevious: Boolean = false): RecoveryCandidate {
        val root = root()
        DatabaseGenerations.makeDirectory(root)
        val active = UUID.randomUUID()
        val file = DatabaseGenerations.newDatabase(root, active)
        schema55(file, UUID.randomUUID())
        val previous = if (!withPrevious) null else UUID.randomUUID().also {
            DatabaseGenerations.vacuum(file, DatabaseGenerations.newDatabase(root, it))
        }
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(active, previous))
        val selected = DatabaseRecovery.inspect(context, name).candidates.single { it.physicalGeneration == active }
        assertEquals("prerequisite: the source is a readable schema 55 candidate", 55 to RecoveryReadability.Readable,
            selected.schema to selected.readability)
        return selected
    }

    /** Every file's bytes in [ids]' generation folders, by name. */
    private fun bytes(vararg ids: UUID): Map<String, List<Byte>> = ids.flatMap { id ->
        folder(id).listFiles().orEmpty().map { "g-$id/${it.name}" to it.readBytes().toList() }
    }.toMap()

    /** The first schema 56 startup, after a named assertion that the store opened at all (no lockout). */
    private suspend fun startup(): StoreSnapshot {
        val opened = runCatching { DurableStore.open(context, name).also { store = it }.snapshot() }
        assertTrue("the startup opens, never locked out (${opened.exceptionOrNull()})", opened.isSuccess)
        return opened.getOrThrow()
    }

    /** A replay of [legacy] after startup, by its refusal message; nothing is republished. */
    private suspend fun replay(legacy: Legacy): String? {
        val opened = requireNotNull(store)
        val active = DatabaseGenerations.activeFile(context, name)
        opened.inspectRecovery()
        val refusal = runCatching { opened.recover(legacy.selected, legacy.operation) }
        assertEquals("nothing is republished", active, DatabaseGenerations.activeFile(context, name))
        assertFalse("a replay never returns success here", refusal.isSuccess)
        return refusal.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }

    @Test fun t01APendingSchema55TargetAndItsSnapshotSurviveTheSchema56Startup() = runBlocking {
        val legacy = recover55(legacyStore(), "prepared")
        val before = bytes(legacy.operation, legacy.previous)
        startup()
        assertTrue("the pending target survives startup", folder(legacy.operation).exists())
        assertTrue("its snapshot survives startup", folder(legacy.previous).exists())
        assertEquals("their files are unchanged", before, bytes(legacy.operation, legacy.previous))
        assertEquals("the old selection is still refused by the unchanged fences", "Recovery selection is stale",
            replay(legacy))
    }

    @Test fun t02ARetainedTargetIsAnExplicitCandidateAndCanBeRetiredExplicitly() = runBlocking {
        val legacy = recover55(legacyStore(), "prepared")
        startup()
        val candidates = requireNotNull(store).inspectRecovery().candidates
        assertTrue("the retained target is a readable explicit candidate ($candidates)", candidates.any {
            it.physicalGeneration == legacy.operation && it.readability == RecoveryReadability.Readable
        })
        val choice = GenerationRetirement.inspect(context, name).choices.single { it.generation == legacy.operation }
        GenerationRetirement.apply(context, name, RetirementRequest(UUID.randomUUID(), choice))
        assertFalse("explicit retirement abandons it only when asked", folder(legacy.operation).exists())
    }

    @Test fun t03AnActiveButUnmarkedTargetSurvivesTheStartupAndIsRefusedStale() = runBlocking {
        val legacy = recover55(legacyStore(), "prepared")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(legacy.operation, legacy.previous))
        val snapshot = startup()
        assertEquals("prerequisite: the published recovery's data is active", legacy.logical, snapshot.generation)
        assertTrue("its target, with the lost acknowledgment's evidence, survives startup",
            folder(legacy.operation).exists())
        assertEquals("its replay is refused by the unchanged fences", "Recovery selection is stale", replay(legacy))
    }

    @Test fun t04AnAppliedAcknowledgmentExpiresWithItsSupersededGenerationAndIsNeverSuccess() = runBlocking {
        val first = recover55(legacyStore(), "applied")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(first.operation, first.previous))
        val later = DatabaseRecovery.inspect(context, name).candidates.single {
            it.physicalGeneration == first.operation
        }
        val second = recover55(later, "applied")
        DatabaseGenerations.writeManifest(root(), DatabaseGenerations.Manifest(second.operation, second.previous))
        val snapshot = startup()
        assertEquals("prerequisite: the latest acknowledged data is active", second.logical, snapshot.generation)
        assertFalse("observed: the superseded applied generation is gone (D-195-2, acceptance open)",
            folder(first.operation).exists())
        assertEquals("its replay is refused, never success", "Recovery selection is stale", replay(first))
    }

    @Test fun t05AtCapacityTheBoundWinsSoTheStoreNeverLocksOut() = runBlocking {
        val legacy = recover55(legacyStore(withPrevious = true), "prepared")
        startup()
        assertFalse("observed: past the bound the prior cleanup retires the pending target (D-195-1, acceptance open)",
            folder(legacy.operation).exists())
    }

    @Test fun t06ADamagedSupersededReceiptStopsCleanupButNeverTheStore() = runBlocking {
        val selected = legacyStore()
        val legacy = recover55(selected, "prepared")
        receiptFile(legacy.operation).writeText("bad receipt")
        startup()
        assertTrue("nothing unverified is deleted: the target stays", folder(legacy.operation).exists())
        assertTrue("its snapshot stays", folder(legacy.previous).exists())
        assertTrue("the old source stays", folder(requireNotNull(selected.physicalGeneration)).exists())
    }

    @Test fun t07ExplicitCleanupKeepsThePlainFirstChoice() = runBlocking {
        val legacy = recover55(legacyStore(), "prepared")
        startup()
        assertTrue("prerequisite: the pending target survived startup", folder(legacy.operation).exists())
        requireNotNull(store).close()
        store = null
        DatabaseGenerations.retireSuperseded(context, name)
        assertFalse("explicit cleanup with no bound retires it as before", folder(legacy.operation).exists())
    }
}
