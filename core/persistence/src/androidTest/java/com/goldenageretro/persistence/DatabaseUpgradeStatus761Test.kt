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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real migration boundaries and observational ownership; no new storage/probe control. */
@RunWith(AndroidJUnit4::class)
class DatabaseUpgradeStatus761Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private val generation = UUID.randomUUID()
    @Before fun setup() { name = "migration-test-status761-${UUID.randomUUID()}.db"; UpgradeProbe.onStep = {} }
    @After fun cleanup() { UpgradeProbe.onStep = {}; deleteTestDatabase(context, name) }

    @Test fun actualUpgradeReportsOrderedPhasesAndSurvivesObserverRecreation() = runBlocking {
        legacy().close()
        val source = context.getDatabasePath(name); val bytes = source.readBytes()
        val original = DatabaseGenerations.fingerprint(source, 7)
        val first = DatabaseUpgradeStatus.watch(context, name)
        var recreated: DatabaseUpgradeStatus.Subscription? = null
        val seen = mutableListOf<DatabaseUpgradeStatus.Phase?>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            first.phase.collect { seen.add(it) }
        }
        UpgradeProbe.onStep = { step ->
            when (step) {
                UpgradeStep.AfterSnapshot -> {
                    assertEquals(DatabaseUpgradeStatus.Phase.Copying, first.phase.value)
                    first.close(); first.close()
                    recreated = DatabaseUpgradeStatus.watch(context, name)
                    assertEquals(DatabaseUpgradeStatus.Phase.Copying, requireNotNull(recreated).phase.value)
                }
                UpgradeStep.AfterMigration -> assertEquals(DatabaseUpgradeStatus.Phase.Verifying, requireNotNull(recreated).phase.value)
                UpgradeStep.AfterManifest -> assertEquals(DatabaseUpgradeStatus.Phase.Finishing, requireNotNull(recreated).phase.value)
                else -> Unit
            }
        }
        try {
            val active = DatabaseGenerations.prepare(context, name)
            assertNotEquals(source, active); assertArrayEquals(bytes, source.readBytes())
            assertEquals(original, DatabaseGenerations.fingerprint(active, 7))
            assertEquals(listOf(null, DatabaseUpgradeStatus.Phase.Checking, DatabaseUpgradeStatus.Phase.Copying,
                DatabaseUpgradeStatus.Phase.Updating, DatabaseUpgradeStatus.Phase.Verifying,
                DatabaseUpgradeStatus.Phase.Finishing, null), seen)
            assertNull(requireNotNull(recreated).phase.value)
        } finally { collector.cancel(); first.close(); recreated?.close() }
    }

    @Test fun migrationFailureClearsStatusAndRetainsSource() = runBlocking {
        legacy().close(); val source = context.getDatabasePath(name); val bytes = source.readBytes()
        DatabaseUpgradeStatus.watch(context, name).use { watch ->
            UpgradeProbe.onStep = { if (it == UpgradeStep.AfterMigration) {
                assertEquals(DatabaseUpgradeStatus.Phase.Verifying, watch.phase.value)
                throw IOException("status761 injected migration interruption")
            } }
            try { DatabaseGenerations.prepare(context, name); fail("Injected interruption must escape") }
            catch (expected: IOException) { assertEquals("status761 injected migration interruption", expected.message) }
            assertNull(watch.phase.value); assertArrayEquals(bytes, source.readBytes())
        }
    }

    @Test fun cancellationClearsStatusWithoutPublishing() = runBlocking {
        legacy().close(); val source = context.getDatabasePath(name); val bytes = source.readBytes()
        DatabaseUpgradeStatus.watch(context, name).use { watch ->
            UpgradeProbe.onStep = { if (it == UpgradeStep.AfterSnapshot) throw CancellationException("status761 cancellation") }
            try { DatabaseGenerations.prepare(context, name); fail("Cancellation must escape") }
            catch (expected: CancellationException) { assertEquals("status761 cancellation", expected.message) }
            assertNull(watch.phase.value); assertArrayEquals(bytes, source.readBytes())
            val root = File(context.noBackupFilesDir, "database-" + java.security.MessageDigest.getInstance("SHA-256")
                .digest(name.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32))
            assertFalse(File(root, "active.record").exists())
        }
    }

    @Test fun freshAndCurrentSchemaNeverReportAnUpgrade() = runBlocking {
        DatabaseUpgradeStatus.watch(context, name).use { watch ->
            val seen = mutableListOf<DatabaseUpgradeStatus.Phase?>()
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { watch.phase.collect { seen.add(it) } }
            try {
                val fresh = DatabaseGenerations.prepare(context, name)
                assertEquals(fresh, DatabaseGenerations.prepare(context, name))
                assertEquals(listOf<DatabaseUpgradeStatus.Phase?>(null), seen)
            } finally { collector.cancel() }
        }
    }

    @Test fun namespacesStaleOperationsAndClosedObserversCannotLeakOrClearNewWork() {
        val field = DatabaseUpgradeStatus::class.java.getDeclaredField("entries").apply { isAccessible = true }
        fun retained() = (field.get(DatabaseUpgradeStatus) as Map<*, *>).size
        val before = retained()
        val first = DatabaseUpgradeStatus.watch(context, name)
        val other = DatabaseUpgradeStatus.watch(context, "$name-other")
        val stale = DatabaseUpgradeStatus.begin(context, name)
        val current = DatabaseUpgradeStatus.begin(context, name)
        try {
            current.phase(DatabaseUpgradeStatus.Phase.Updating)
            stale.close(); stale.phase(DatabaseUpgradeStatus.Phase.Finishing)
            assertEquals(DatabaseUpgradeStatus.Phase.Updating, first.phase.value); assertNull(other.phase.value)
            first.close(); first.close()
            DatabaseUpgradeStatus.watch(context, name).use { recreated ->
                assertEquals(DatabaseUpgradeStatus.Phase.Updating, recreated.phase.value)
                current.close(); assertNull(recreated.phase.value)
            }
        } finally { stale.close(); current.close(); first.close(); other.close() }
        assertEquals(before, retained())
    }

    private fun legacy(schemaVersion: Int = 7): SQLiteConnection {
        val file = context.getDatabasePath(name)
        requireNotNull(file.parentFile).mkdirs()
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/$schemaVersion.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val db = BundledSQLiteDriver().open(file.path)
        db.execSQL("PRAGMA journal_mode = WAL")
        db.execSQL("PRAGMA synchronous = FULL")
        val tables = schema.getJSONArray("entities")
        for (index in 0 until tables.length()) {
            val table = tables.getJSONObject(index)
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            val indices = table.optJSONArray("indices") ?: org.json.JSONArray()
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql")
                    .replace("\${TABLE_NAME}", table.getString("tableName")))
            }
        }
        val queries = schema.getJSONArray("setupQueries")
        for (index in 0 until queries.length()) db.execSQL(queries.getString(index))
        db.execSQL("PRAGMA user_version = $schemaVersion")
        db.prepare("INSERT INTO store_meta VALUES (1, ?, 2, 1, 0, 0, 0)").use {
            it.bindText(1, generation.toString()); it.step()
        }
        db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '0', 1)")
        db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion', 'global', 'boolean', NULL, 2)")
        return db
    }

}
