/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** A schema 55 store never opened by schema 56 code: its active, optional owned superseded generation and values. */
internal class Legacy55(val active: UUID, val superseded: UUID?, val logical: UUID, val fingerprint: String)

/**
 * One cut at the [hit]th time [step] is reached (baseline 196): a same-process thrown IOException, never a power-loss
 * or process-death claim. At the cut, before the throw, it captures the retirement journal, its temporary and the
 * manifest. With [interrupt] false, [action] changes state at the step and nothing is thrown (an independent writer).
 */
internal class CleanupCut(private val root: File, private val step: UpgradeStep, private val hit: Int = 1,
    private val interrupt: Boolean = true, private val action: () -> Unit = {}) {
    val seen = CopyOnWriteArrayList<UpgradeStep>()

    @Volatile var at = -1
        private set

    @Volatile var journal: ByteArray? = null
        private set

    @Volatile var temporary: ByteArray? = null
        private set

    @Volatile var manifest: DatabaseGenerations.Manifest? = null
        private set

    fun install() {
        UpgradeProbe.onStep = this::reached
    }

    /** The cut happened, and [first] was reached only after it: inside the cleanup before the reserve check. */
    fun cutBefore(first: UpgradeStep) = at >= 0 && seen.indexOf(first) > at

    /** The cut happened, and [first] was reached before it: inside the cleanup after the manifest. */
    fun cutAfter(first: UpgradeStep) = at >= 0 && seen.indexOf(first) in 0 until at

    private fun reached(current: UpgradeStep) {
        seen += current
        if (current != step || at >= 0 || seen.count { it == step } != hit) return
        at = seen.size - 1
        journal = present(File(root, "retirement.record"))
        temporary = present(File(root, "retirement.record.tmp"))
        manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        action()
        if (interrupt) throw IOException("automatic cleanup cut at $step")
    }

    private fun present(file: File) = if (DatabaseGenerations.exists(file)) file.readBytes() else null
}

/**
 * An owned disposable store for automatic cleanup inside a real schema 55 to 56 upgrade (baseline 196). Only its own
 * synthetic namespace is touched; [close] restores the probe and deletes it, keeping any primary failure.
 */
internal class AutomaticCleanupFixture(private val context: Context, private val name: String) {
    private var opened: DurableStore? = null
    val root: File get() = DatabaseGenerations.directory(context, name)
    val store: DurableStore get() = requireNotNull(opened) { "prerequisite: the store was started" }

    fun folder(id: UUID) = File(root, "g-$id")

    /**
     * A schema 55 store from the exported 55 schema with manifest (A, -). With [superseded], one owned superseded
     * generation X: a VACUUM copy of A plus a second named file, so a partial unlink leaves a byte oracle behind.
     */
    fun legacy(superseded: Boolean): Legacy55 {
        DatabaseGenerations.makeDirectory(root)
        val active = UUID.randomUUID()
        val logical = UUID.randomUUID()
        val file = DatabaseGenerations.newDatabase(root, active)
        cleanupSchema55(context, file, logical)
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(active, null))
        val other = if (!superseded) null else UUID.randomUUID().also { id ->
            DatabaseGenerations.vacuum(file, DatabaseGenerations.newDatabase(root, id))
            File(folder(id), "prior-selector.record").writeBytes(File(root, "active.record").readBytes())
        }
        assertEquals("prerequisite: the source is schema 55", 55, DatabaseGenerations.version(file))
        return Legacy55(active, other, logical, DatabaseGenerations.fingerprint(file, 55))
    }

    /** The first schema 56 startup with [cut] installed, after a named assertion that it opened at all (no lockout). */
    suspend fun startup(cut: CleanupCut? = null): StoreSnapshot {
        cut?.install()
        val result = try {
            runCatching { DurableStore.open(context, name).also { opened = it }.snapshot() }
        } finally {
            UpgradeProbe.onStep = {}
        }
        assertTrue("the startup opens, never locked out (${result.exceptionOrNull()})", result.isSuccess)
        return result.getOrThrow()
    }

    /** A same-process close and reopen into recovery inspection; never a process-death claim. */
    suspend fun reopen(): RecoveryInventory {
        store.close()
        opened = DurableStore.open(context, name)
        return store.inspectRecovery()
    }

    /** The startup's logical store is usable again after explicit recovery ends. */
    suspend fun assertUsable(legacy: Legacy55) {
        store.cancelRecoveryInspection()
        assertEquals("the store is usable with its logical generation", legacy.logical, store.snapshot().generation)
    }

    /** The upgrade kept every schema 55 value, with no silent new or empty generation in its place. */
    fun assertMigrated(legacy: Legacy55, snapshot: StoreSnapshot) {
        assertEquals("the logical store survives the upgrade", legacy.logical, snapshot.generation)
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        assertNotEquals("the published active is the migrated candidate", legacy.active, manifest.active)
        assertEquals("the active generation carries every schema 55 value", legacy.fingerprint,
            DatabaseGenerations.fingerprint(DatabaseGenerations.activeFile(context, name), 55))
        val previous = DatabaseGenerations.previousFile(context, name)
        assertNotNull("the upgrade kept its rollback snapshot", previous)
        assertEquals("the rollback snapshot carries every schema 55 value", legacy.fingerprint,
            DatabaseGenerations.fingerprint(requireNotNull(previous), 55))
    }

    /** The unfinished retirement, still reported as the journal's exact operation and target. */
    suspend fun pending(journal: ByteArray): RetirementRequest {
        val pending = store.inspectRetirement().pending
        assertNotNull("the unfinished retirement is still reported pending", pending)
        val request = requireNotNull(pending)
        assertEquals("it is the journal's exact operation", cleanupJournal(journal, "operation"),
            request.operationId.toString())
        assertEquals("and the journal's exact target", cleanupJournal(journal, "generation"),
            request.choice.generation.toString())
        return request
    }

    /** The exact explicit stop of the unfinished retirement, through its current inspection. */
    suspend fun stop(): RetirementStopRequest {
        val choice = store.inspectRetirementStop().choice
        assertNotNull("the unfinished retirement offers the explicit stop", choice)
        val request = RetirementStopRequest(UUID.randomUUID(), requireNotNull(choice))
        assertEquals("the explicit stop completes", RetirementStopped(request.operationId),
            store.stopRetirement(request))
        return request
    }

    /** The generations explicit retirement now offers; idle (nothing pending) is asserted first. */
    suspend fun idleChoices(): Set<UUID> {
        val inventory = store.inspectRetirement()
        assertNull("nothing is pending", inventory.pending)
        return inventory.choices.map { it.generation }.toSet()
    }

    suspend fun close() {
        UpgradeProbe.onStep = {}
        try {
            opened?.close()
        } finally {
            deleteTestDatabase(context, name)
        }
    }
}

/** Every regular file directly in [directory] by name, as SHA-256; empty when the directory is absent. */
internal fun cleanupDigests(directory: File): Map<String, String> = directory.listFiles().orEmpty()
    .filter { it.isFile }.associate { it.name to cleanupSha(it.readBytes()) }

internal fun cleanupSha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/** One field of a retirement journal's sealed JSON line. */
internal fun cleanupJournal(bytes: ByteArray, key: String): String =
    JSONObject(String(bytes).substringBefore('\n')).get(key).toString()

/** The files a retirement journal recorded for verified unlink, by name, as their recorded SHA-256. */
internal fun cleanupJournalDigests(bytes: ByteArray): Map<String, String> =
    JSONObject(String(bytes).substringBefore('\n')).getJSONArray("files").let { files ->
        (0 until files.length()).associate { index ->
            files.getJSONArray(index).let { file -> file.getString(0) to file.getString(7) }
        }
    }

/** Every file in [before] is still present and byte-identical in [after]. */
internal fun assertCleanupKept(label: String, before: Map<String, String>, after: Map<String, String>) {
    for ((file, digest) in before) assertEquals("$label: $file", digest, after[file])
}

/** Recovery inspection holds every candidate as metadata-pending (an unfinished temporary journal or stop). */
internal fun assertCleanupMetadataPending(inventory: RecoveryInventory) {
    assertTrue("every candidate is metadata-pending (${inventory.candidates})", inventory.candidates.isNotEmpty() &&
        inventory.candidates.all { it.readability == RecoveryReadability.MetadataPending })
}

/** Recovery inspection shows the unfinished retirement's present [target] as retiring, never as a selectable store. */
internal fun assertCleanupRetiring(inventory: RecoveryInventory, target: UUID) {
    assertEquals("the unfinished target is retiring (${inventory.candidates})", listOf(RecoveryReadability.Retiring),
        inventory.candidates.filter { it.physicalGeneration == target }.map { it.readability })
}

/**
 * The one refusal oracle (baseline 196): [block] must refuse with an [IllegalStateException], and its exact message is
 * returned for an equality assertion. Any other exception is not caught here and fails the test as an error.
 */
internal suspend fun cleanupRefusal(block: suspend () -> Unit): String {
    val refused = try {
        block()
        null
    } catch (error: IllegalStateException) {
        error
    }
    assertNotNull("a named refusal, never success", refused)
    return requireNotNull(refused).message.orEmpty()
}

/** A schema 55 store file from the exported 55 schema (identity included), with one durable receipt. */
private fun cleanupSchema55(context: Context, file: File, generation: UUID) =
    BundledSQLiteDriver().open(file.path).use { db ->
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
