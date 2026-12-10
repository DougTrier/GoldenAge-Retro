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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Direct copied-file source-version samples; richer historical owners keep their separate existing oracles. */
@RunWith(AndroidJUnit4::class)
class MissingSchemaMigration760Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    companion object {
        private const val EXPECTED_FOLLOW = false
        private val exports = mapOf(
            10 to "b7551e6e2b39e30f973629c7c0bb3081dea8e756b8fe6b91211c1a880dbe2f61",
            11 to "15570edb2d6af90d7a2c4f0139ae4484f617763ff7f706bf88a6d80447ffb10a",
            16 to "39ffb89882ebfe7d65ef0d1d7ceb0adc7e755668075dc01b5880159f71a53fa7",
            51 to "0d86bd22bfafc37d19c6e809be830aff636e2e1201d4a7537285964e19633bca",
            52 to "82da29cb88e26bdeffcb6a3f7f9de24f6ab36df6da926c14a7aac248d5d08e5c",
            53 to "d7e664d4eea0baa89798b74f761923167086c57321852d733a55f431bcf8a6f1",
            58 to "ab5e27d7c1c48f74da6c20f68c9f227d7bd91023a019897b3056cb13a4c83778",
            59 to "4b6e94edaee7b72420e54b4c46951e0ea9d2401f480a38c0bf7d568b9103661b",
            60 to "c1ba3bc6724ebea4e5706dea226ec2ec7010e7a4b9a56aadda157b8031159297",
            61 to "8897c32c2e46dab5c9759868ca34f849b7eb3b1e87940593b2a43757a3ab3206",
            62 to "7041a3e45d01f862bd11040b6ef2a1aa908f9663c04c5f1d308551827d774712",
            63 to "46cdd3c763e82bfa8a9acfd62a95e3ca327d3b0b8ae324c06076f327fbaddda9",
            64 to "07a0d93d4aaa20413c0e46891ff5d3e7ad016386e9d6626f5932e2c521b5a3ad")
    }

    @Test fun sourceSchema10UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(10) }
    @Test fun sourceSchema11UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(11) }
    @Test fun sourceSchema16UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(16) }
    @Test fun sourceSchema51UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(51) }
    @Test fun sourceSchema52UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(52) }
    @Test fun sourceSchema53UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(53) }
    @Test fun sourceSchema58UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(58) }
    @Test fun sourceSchema59UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(59) }
    @Test fun sourceSchema60UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(60) }
    @Test fun sourceSchema61UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(61) }
    @Test fun sourceSchema62UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(62) }
    @Test fun sourceSchema63UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(63) }
    @Test fun sourceSchema64UpgradesWithoutLosingOldOrLaterIntent() = runBlocking { upgrade(64) }

    private suspend fun upgrade(version: Int) {
        assertEquals("com.goldenageretro.persistence.test", context.packageName)
        val name = "migration-test-gap760-v$version-${UUID.randomUUID()}.db"
        val source = context.getDatabasePath(name)
        assertFalse(source.exists()); assertFalse(DatabaseGenerations.directory(context, name).exists())
        val generation = UUID.randomUUID()
        seed(source, version, generation)
        assertEquals(version.toLong(), schemaVersion(source))
        val bytes = source.readBytes()
        val fingerprint = DatabaseGenerations.fingerprint(source, version)
        var store = DurableStore.open(context, name)
        try {
            val snapshot = store.snapshot()
            assertEquals(generation, snapshot.generation); assertEquals(1L, snapshot.epoch)
            assertEquals(2L, snapshot.revision)
            assertEquals("explicit false must stay distinct from unset", FieldState(EXPECTED_FOLLOW, 1), snapshot.fields[SettingKey.ManualFollow])
            assertEquals(FieldState(null, 2), snapshot.fields[SettingKey.ReducedMotion])
            assertEquals(2L, snapshot.writerPolicy.synchronous); assertEquals(1L, snapshot.writerPolicy.foreignKeys)
            assertEquals("wal", snapshot.writerPolicy.journal)
            val active = DatabaseGenerations.activeFile(context, name)
            assertNotEquals(source.canonicalFile, active.canonicalFile)
            assertEquals(DatabaseGenerations.VERSION.toLong(), schemaVersion(active))
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, version))
            assertArrayEquals(bytes, source.readBytes()); assertEquals(version.toLong(), schemaVersion(source))
            val first = EditCommand(generation, 1, UUID.randomUUID(), SettingKey.ManualFollow.owner,
                listOf(FieldEdit(SettingKey.ManualFollow, 1, true)))
            val later = EditCommand(generation, 1, UUID.randomUUID(), SettingKey.ManualFollow.owner,
                listOf(FieldEdit(SettingKey.ManualFollow, 3, false)))
            assertEquals(EditResult.Durable(first.operationId, 3), store.edit(first))
            assertEquals(EditResult.Durable(later.operationId, 4), store.edit(later))
            store.close(); store = DurableStore.open(context, name)
            assertEquals(EditResult.Durable(first.operationId, 3), store.edit(first))
            val reopened = store.snapshot()
            assertEquals(generation, reopened.generation); assertEquals(1L, reopened.epoch); assertEquals(4L, reopened.revision)
            assertEquals(FieldState(false, 4), reopened.fields[SettingKey.ManualFollow])
            assertEquals(FieldState(null, 2), reopened.fields[SettingKey.ReducedMotion])
            assertEquals(active, DatabaseGenerations.activeFile(context, name))
            assertArrayEquals(bytes, source.readBytes())
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(source, version))
            instrumentation.sendStatus(0, Bundle().apply {
                putString(
                    "stream",
                    "MIGRATION_GAP760 schema=$version current=${DatabaseGenerations.VERSION} " +
                        "sourcePreserved=true laterRevision=4 replayPreserved=true\n",
                )
            })
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private fun seed(file: File, version: Int, generation: UUID) {
        val bytes = context.assets.open("com.goldenageretro.persistence.StoreDatabase/$version.json").use { it.readBytes() }
        assertTrue(bytes.size in 1..512 * 1024)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(exports.getValue(version), sha)
        val schema = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("database")
        assertEquals(version, schema.getInt("version"))
        check(requireNotNull(file.parentFile).mkdirs() || requireNotNull(file.parentFile).isDirectory)
        BundledSQLiteDriver().open(file.path).use { db ->
            db.execSQL("PRAGMA journal_mode=WAL"); db.execSQL("PRAGMA synchronous=FULL"); db.execSQL("PRAGMA foreign_keys=ON")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                fun create(sql: String) = db.execSQL(sql.replace("${'$'}{TABLE_NAME}", entity.getString("tableName")))
                create(entity.getString("createSql"))
                val indexes = entity.optJSONArray("indices")
                if (indexes != null) for (j in 0 until indexes.length()) create(indexes.getJSONObject(j).getString("createSql"))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            guards(db, version)
            db.execSQL("INSERT INTO store_meta VALUES(1,'$generation',2,1,0,0,0)")
            db.execSQL("INSERT INTO user_field VALUES('manual.preference.follow','global','boolean','0',1)")
            db.execSQL("INSERT INTO user_field VALUES('accessibility.reducedMotion','global','boolean',NULL,2)")
            db.execSQL("PRAGMA user_version=$version")
            db.prepare("PRAGMA foreign_key_check").use { assertFalse(it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { row ->
                assertTrue(row.step()); assertEquals(0L, row.getLong(0)); assertEquals(0L, row.getLong(1)); assertEquals(0L, row.getLong(2))
            }
        }
        assertTrue(file.length() in 1..64L * 1024 * 1024)
    }
    private fun guards(db: SQLiteConnection, version: Int) {
        if (version >= 30) RootRegistryEpoch.install(db)
        if (version >= 34) ProjectionEvidenceEpoch.install(db, if (version >= 44) 44 else if (version >= 38) 37 else version)
        if (version >= 35) LocalLibraryBindingGuards.install(db)
        if (version >= 38) LibraryProjectionEpoch.install(db, if (version >= 39) 39 else version)
        if (version >= 40) LibraryBrowseEpoch.install(db)
        if (version >= 42) LibraryGameStateEpoch.install(db)
        if (version >= 55) LibraryMembershipEpoch.install(db)
        if (version >= 58) LibraryFolderChoiceEpoch.install(db)
        if (version >= 63) LibraryCollectionEpoch.install(db)
        if (version >= 64) ProviderLibraryGuards.install(db)
    }
    private fun schemaVersion(file: File): Long = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY).use { db ->
        db.prepare("PRAGMA user_version").use { row -> check(row.step()); row.getLong(0) }
    }
}
