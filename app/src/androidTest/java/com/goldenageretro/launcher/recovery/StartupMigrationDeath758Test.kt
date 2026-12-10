/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.persistence.KnownGoodGeneration
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Modifier
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Two external operator phases; only actual Main initiates migration and verification. */
@RunWith(AndroidJUnit4::class)
class StartupMigrationDeath758Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val legacy get() = context.getDatabasePath("goldenage-retro.db")
    private val root get() = File(context.noBackupFilesDir,
        "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))
    private val counter get() = File(context.noBackupFilesDir, StartupGuard.FILE)
    private val witness get() = File(context.filesDir, "startup758-witness.json")
    private lateinit var session: String
    private lateinit var cut: String
    private val cuts = listOf("AfterSnapshot", "AfterMigration", "BeforeManifest", "ManifestTemporarySynced",
        "AfterManifest", "AfterVerifiedFrame")

    @Before fun explicit758OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val args = InstrumentationRegistry.getArguments()
        assertEquals("operator", args.getString("startup758-mode"))
        session = requireNotNull(args.getString("session"))
        assertEquals(session, UUID.fromString(session).toString())
        cut = requireNotNull(args.getString("cut"))
        assertTrue(cut in cuts)
    }

    @Test fun interruptActualMainDuringMigration() {
        assertFalse(legacy.exists()); assertFalse(root.exists()); assertFalse(witness.exists())
        assertFalse(counter.exists()); assertNull(KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val exported = File(context.filesDir, "schema758-v7.json")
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
        val data = JSONObject().put("session", session).put("cut", cut).put("logical", logical.toString())
            .put("legacyHash", hash(legacy)).put("pid", Process.myPid()).put("reached", false)
        save(data)
        val started = AtomicReference<String?>(null)
        val app = context.applicationContext as Application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity) started.set(activity.componentName.className)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        fun terminate() {
            assertEquals(MainActivity::class.java.name, started.get())
            assertEquals(data.getString("legacyHash"), hash(legacy))
            assertEquals(if (cut == "AfterVerifiedFrame") 0 else 1, StartupGuard(context.noBackupFilesDir).read())
            val dirs = generations()
            assertEquals(if (cut == "AfterSnapshot") 1 else 2, dirs.size)
            val published = cut in setOf("AfterManifest", "AfterVerifiedFrame")
            assertEquals(published, File(root, "active.record").exists())
            data.put("reached", true).put("mainStarted", started.get())
                .put("count", StartupGuard(context.noBackupFilesDir).read())
                .put("generations", JSONArray(dirs)).put("published", published)
            save(data)
            instrumentation.sendStatus(0, Bundle().apply { putString("stream",
                "MAIN_MIGRATION_CUT758 session=$session cut=$cut pid=${Process.myPid()} started=${started.get()}\n") })
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        // Debug-only backing field: no exported control and no change to the release no-op probe.
        val type = Class.forName("com.goldenageretro.persistence.UpgradeProbe")
        val field = type.declaredFields.single { it.name == "onStep" && Modifier.isStatic(it.modifiers) }
        field.isAccessible = true
        val callback: (Any) -> Unit = { step -> if (step.toString() == cut) terminate() }
        field.set(null, callback)
        instrumentation.runOnMainSync {
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN; addCategory(Intent.CATEGORY_LAUNCHER); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
        if (cut == "AfterVerifiedFrame") {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (System.nanoTime() < deadline) {
                if (counter.isFile && counter.readText() == "0" && KnownGoodGeneration.recorded(context.noBackupFilesDir) != null) terminate()
                Thread.sleep(25)
            }
        } else CountDownLatch(1).await(60, TimeUnit.SECONDS)
        error("Actual Main did not reach the requested interruption; retain fixture")
    }

    @Test fun verifyColdRestartPreservesLegacy() {
        val data = JSONObject(witness.readText())
        assertTrue(data.getBoolean("reached")); assertEquals(session, data.getString("session"))
        assertEquals(cut, data.getString("cut")); assertEquals(MainActivity::class.java.name, data.getString("mainStarted"))
        assertEquals(data.getString("legacyHash"), hash(legacy)); verifyFields(legacy, 7)
        assertEquals(data.getString("logical"), logical(legacy))
        val expected = data.getJSONArray("generations").let { list -> (0 until list.length()).map(list::getString) }
        assertEquals(expected, generations())
        val published = data.getBoolean("published")
        assertEquals(if (published) 0 else 2, StartupGuard(context.noBackupFilesDir).read())
        val versions = generations().map { directory ->
            val db = File(File(root, directory), "database.db")
            val version = BundledSQLiteDriver().open(db.path, SQLITE_OPEN_READONLY).use { connection ->
                connection.prepare("PRAGMA user_version").use { row -> check(row.step()); row.getLong(0).toInt() }
            }
            verifyFields(db, version); assertEquals(data.getString("logical"), logical(db)); version
        }.sorted()
        assertEquals(
            if (cut == "AfterSnapshot") listOf(7) else listOf(7, KnownGoodGeneration.CURRENT_SCHEMA_VERSION),
            versions,
        )
        assertEquals(published, File(root, "active.record").exists())
        if (published) {
            val active = requireNotNull(KnownGoodGeneration.active(context))
            assertEquals(active, KnownGoodGeneration.recorded(context.noBackupFilesDir))
            verifyFields(File(File(root, "g-$active"), "database.db"), KnownGoodGeneration.CURRENT_SCHEMA_VERSION)
        } else assertNull(KnownGoodGeneration.recorded(context.noBackupFilesDir))
        data.put("verified", true).put("readbackPid", Process.myPid())
        save(data)
    }

    private fun generations(): List<String> {
        assertEquals(context.noBackupFilesDir.canonicalFile, root.canonicalFile.parentFile)
        return requireNotNull(root.listFiles()).filter { it.name.startsWith("g-") }.map { file ->
            assertTrue(file.isDirectory); assertEquals(file.name.removePrefix("g-"), UUID.fromString(file.name.removePrefix("g-")).toString())
            file.name
        }.sorted()
    }
    private fun logical(file: File): String = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY).use { db ->
        db.prepare("SELECT generation,epoch,revision FROM store_meta WHERE id=1").use { row ->
            assertTrue(row.step()); assertEquals(1L, row.getLong(1)); assertEquals(2L, row.getLong(2)); row.getText(0)
        }
    }
    private fun save(data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(witness).use { it.write(bytes); it.fd.sync() }
        check(context.filesDir.isDirectory)
        val fd = Os.open(context.filesDir.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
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
