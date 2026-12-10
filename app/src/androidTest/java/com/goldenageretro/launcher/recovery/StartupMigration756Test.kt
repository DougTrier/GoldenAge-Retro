/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.persistence.KnownGoodGeneration
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Native preparation/readback around one external normal Main refusal and acknowledged UI Retry. */
@RunWith(AndroidJUnit4::class)
class StartupMigration756Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val legacy get() = context.getDatabasePath("goldenage-retro.db")
    private val root get() = File(context.noBackupFilesDir,
        "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))
    private val counter get() = File(context.noBackupFilesDir, StartupGuard.FILE)
    private val witness get() = File(context.filesDir, "startup756-witness.json")

    @Before fun explicit756OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup756-mode"))
    }

    @Test fun prepareLegacyAndRefuseSnapshot() {
        assertFalse(legacy.exists()); assertFalse(root.exists()); assertFalse(witness.exists())
        assertFalse(counter.exists())
        assertNull(KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val exported = File(context.filesDir, "schema756-v7.json")
        regular(exported)
        assertTrue(exported.length() in 1..512 * 1024)
        assertEquals("c1ccdc1d321199d9cd373e669e7e718b787a74e9ed22e541dcb6c6168832b816", hash(exported))
        val schema = JSONObject(exported.readText()).getJSONObject("database")
        assertEquals(7, schema.getInt("version"))
        val logical = UUID.randomUUID()
        check(requireNotNull(legacy.parentFile).mkdirs() || requireNotNull(legacy.parentFile).isDirectory)
        BundledSQLiteDriver().open(legacy.path).use { db ->
            db.execSQL("PRAGMA journal_mode=WAL")
            db.execSQL("PRAGMA synchronous=FULL")
            db.execSQL("PRAGMA foreign_keys=ON")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                fun create(sql: String) = db.execSQL(sql.replace("${'$'}{TABLE_NAME}", entity.getString("tableName")))
                create(entity.getString("createSql"))
                if (entity.has("indices")) {
                    val indices = entity.getJSONArray("indices")
                    for (j in 0 until indices.length()) create(indices.getJSONObject(j).getString("createSql"))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("PRAGMA user_version=7")
            db.execSQL("INSERT INTO store_meta VALUES (1, '$logical', 2, 1, 0, 0, 0)")
            db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow','global','boolean','0',1)")
            db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion','global','boolean',NULL,2)")
            db.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
        }
        verifyFields(legacy, 7)
        assertTrue(root.mkdir())
        assertEquals(context.noBackupFilesDir.canonicalFile, root.canonicalFile.parentFile)
        val mode = Os.lstat(root.path).st_mode and 511
        assertEquals(448, mode); assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        FileOutputStream(counter).use { it.write("0".toByteArray()); it.fd.sync() }
        val data = JSONObject().put("legacyHash", hash(legacy)).put("logical", logical.toString())
            .put("root", root.name).put("originalMode", mode).put("expectedRefusalMode", 320)
        FileOutputStream(witness).use { it.write(data.toString().toByteArray()); it.fd.sync() }
        Os.chmod(root.path, 320)
        assertEquals(320, Os.lstat(root.path).st_mode and 511)
        val admitted = runBlocking { StartupPreparation.prepare(context) }
        assertTrue("a lazy facade cannot admit an unreadable durable store", admitted is PreparedStartup.Recovery)
        assertEquals(1, StartupGuard(context.noBackupFilesDir).read())
        assertEquals(data.getString("legacyHash"), hash(legacy))
    }

    @Test fun verifyActualRetryMigratedAndPreservedLegacy() {
        val data = JSONObject(witness.readText())
        assertEquals(root.name, data.getString("root"))
        assertEquals(data.getInt("originalMode"), Os.lstat(root.path).st_mode and 511)
        assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
        assertEquals(data.getString("legacyHash"), hash(legacy)); verifyFields(legacy, 7)
        val active = requireNotNull(KnownGoodGeneration.active(context))
        assertEquals(active, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val current = File(File(root, "g-$active"), "database.db")
        assertNotEquals(legacy.canonicalFile, current.canonicalFile)
        verifyFields(current, KnownGoodGeneration.CURRENT_SCHEMA_VERSION)
        BundledSQLiteDriver().open(current.path, SQLITE_OPEN_READONLY).use { db ->
            db.prepare("SELECT generation,epoch FROM store_meta WHERE id=1").use { row ->
                assertTrue(row.step()); assertEquals(data.getString("logical"), row.getText(0))
                assertEquals(1L, row.getLong(1)); assertFalse(row.step())
            }
        }
        data.put("active", active.toString()).put("finalSourceHash", hash(legacy))
        FileOutputStream(witness).use { it.write(data.toString().toByteArray()); it.fd.sync() }
    }

    private fun verifyFields(file: File, version: Int) {
        regular(file)
        BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY).use { db ->
            db.prepare("PRAGMA user_version").use { check(it.step()); assertEquals(version.toLong(), it.getLong(0)) }
            db.prepare("SELECT fieldKey,value,revision FROM user_field WHERE fieldKey IN " +
                "('manual.preference.follow','accessibility.reducedMotion') ORDER BY fieldKey").use { row ->
                assertTrue(row.step()); assertEquals("accessibility.reducedMotion", row.getText(0))
                assertTrue(row.isNull(1)); assertEquals(2L, row.getLong(2))
                assertTrue(row.step()); assertEquals("manual.preference.follow", row.getText(0))
                assertEquals("0", row.getText(1)); assertEquals(1L, row.getLong(2)); assertFalse(row.step())
            }
        }
    }
    private fun regular(file: File) {
        val stat = Os.lstat(file.path)
        assertTrue(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
    }
    private fun hash(file: File): String {
        regular(file); assertTrue(file.length() in 1..64L * 1024 * 1024)
        return Backups.sha256(file.readBytes())
    }
}
