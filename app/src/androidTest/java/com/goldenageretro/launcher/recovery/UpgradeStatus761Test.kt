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
import android.os.SystemClock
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit disposable-app operator fixture; a worker-only hold leaves actual Main drawable. */
@RunWith(AndroidJUnit4::class)
class UpgradeStatus761Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val legacy get() = context.getDatabasePath("goldenage-retro.db")
    private val counter get() = File(context.noBackupFilesDir, StartupGuard.FILE)
    private val witness get() = File(context.filesDir, "upgrade761-witness.json")

    @Test fun actualMainShowsUpgradeAndPreservesLegacy() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val args = InstrumentationRegistry.getArguments()
        assertEquals("operator", args.getString("upgrade761-mode"))
        val session = requireNotNull(args.getString("session"))
        assertEquals(session, UUID.fromString(session).toString())
        val hold = args.getString("hold", "yes")
        assertTrue(hold in setOf("yes", "no"))
        assertFalse(legacy.exists()); assertFalse(counter.exists()); assertFalse(witness.exists())
        assertNull(KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val exported = File(context.filesDir, "schema761-v7.json")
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
        val data = JSONObject().put("session", session).put("pid", Process.myPid())
            .put("legacyHash", hash(legacy)).put("logical", logical.toString()).put("hold", hold)
        val started = AtomicReference<String?>(null)
        val app = context.applicationContext as Application
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity) started.set(activity.componentName.className)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(lifecycle)
        val type = Class.forName("com.goldenageretro.persistence.UpgradeProbe")
        val field = type.declaredFields.single { it.name == "onStep" && Modifier.isStatic(it.modifiers) }
        field.isAccessible = true
        val callback: (Any) -> Unit = { step ->
            if (step.toString() == "AfterSnapshot") {
                assertEquals(MainActivity::class.java.name, started.get())
                data.put("heldAt", SystemClock.elapsedRealtime()).put("mainStarted", started.get())
                save(data)
                if (hold == "yes") awaitFile("upgrade761-release")
                data.put("releasedAt", SystemClock.elapsedRealtime())
            }
        }
        field.set(null, callback)
        try {
            data.put("launchedAt", SystemClock.elapsedRealtime())
            instrumentation.runOnMainSync {
                context.startActivity(Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN; addCategory(Intent.CATEGORY_LAUNCHER)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
            val deadline = SystemClock.elapsedRealtime() + 60000
            while (SystemClock.elapsedRealtime() < deadline &&
                !(counter.isFile && counter.readText() == "0" &&
                    KnownGoodGeneration.recorded(context.noBackupFilesDir) != null)) Thread.sleep(25)
            assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
            val active = requireNotNull(KnownGoodGeneration.active(context))
            assertEquals(active, KnownGoodGeneration.recorded(context.noBackupFilesDir))
            val root = File(context.noBackupFilesDir,
                "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))
            val current = File(File(root, "g-$active"), "database.db")
            verifyFields(current, 69); verifyFields(legacy, 7)
            assertEquals(data.getString("logical"), logical(current))
            assertEquals(data.getString("legacyHash"), hash(legacy))
            assertTrue(data.has("heldAt")); assertTrue(data.has("releasedAt"))
            data.put("verifiedAt", SystemClock.elapsedRealtime()).put("verified", true)
            save(data)
            instrumentation.sendStatus(0, Bundle().apply { putString("stream",
                "UPGRADE_STATUS761 session=$session pid=${Process.myPid()} verified=true\n") })
            awaitFile("upgrade761-done")
        } finally {
            val noOp: (Any) -> Unit = {}
            field.set(null, noOp)
            app.unregisterActivityLifecycleCallbacks(lifecycle)
        }
    }

    private fun awaitFile(name: String) {
        val signal = File(context.filesDir, name)
        val deadline = SystemClock.elapsedRealtime() + 60000
        while (!signal.exists() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
        assertTrue("Host did not acknowledge $name within the bounded hold", signal.isFile)
        regular(signal)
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
