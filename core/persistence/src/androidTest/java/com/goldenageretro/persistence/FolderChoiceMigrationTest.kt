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
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real seeded57 staged upgrade and interruption checks for252, on disposable databases only. */
@RunWith(AndroidJUnit4::class)
class FolderChoiceMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sourceGeneration = "00000000-0000-0000-0000-000000000057"

    private fun seeded57(name: String): File {
        val file = context.getDatabasePath(name)
        requireNotNull(file.parentFile).mkdirs()
        val schema = instrumentation.context.assets.open("com.goldenageretro.persistence.StoreDatabase/57.json")
            .bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(57, schema.getInt("version"))
        BundledSQLiteDriver().open(file.path).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\u0024{TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
                for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql")
                    .replace("\u0024{TABLE_NAME}", table))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO store_meta VALUES(1,'$sourceGeneration',2,1,0,1,124)")
            db.execSQL("INSERT INTO user_field VALUES('manual.preference.follow','global','boolean','0',1)")
            RootRegistryEpoch.install(db)
            ProjectionEvidenceEpoch.install(db,44)
            LocalLibraryBindingGuards.install(db)
            LibraryProjectionEpoch.install(db,39)
            LibraryBrowseEpoch.install(db)
            LibraryGameStateEpoch.install(db)
            LibraryMembershipEpoch.install(db)
            db.execSQL("PRAGMA user_version=57")
            assertTrue(db.prepare("PRAGMA foreign_key_check").use { !it.step() })
        }
        return file
    }

    private fun digest(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun version(file: File): Long = BundledSQLiteDriver().open(file.path).use { db ->
        db.prepare("PRAGMA user_version").use { assertTrue(it.step()); it.getLong(0) }
    }

    private suspend fun fixture(block: suspend (String, DurableStore, File) -> Unit) {
        val name = "migration-test-folder-choice-${UUID.randomUUID()}.db"
        val source = seeded57(name)
        val store = DurableStore.open(context,name)
        try { block(name,store,source) }
        finally { UpgradeProbe.onStep = {}; store.close(); deleteTestDatabase(context,name) }
    }

    @Test fun seeded57StagesToCurrent66AndRetainsEveryHistoricalFingerprintAndOriginalBytes() = runBlocking {
        fixture { name,store,source ->
            val originalHash = digest(source)
            val before = (1..57).associateWith { DatabaseGenerations.fingerprint(source,it) }
            val snapshot = store.snapshot()
            val active = DatabaseGenerations.activeFile(context,name)
            assertNotEquals(source,active)
            assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
            assertEquals(57L,version(source))
            assertEquals(originalHash,digest(source))
            assertEquals(UUID.fromString(sourceGeneration),snapshot.generation)
            assertEquals(FieldState(false,1),snapshot.fields[SettingKey.ManualFollow])
            for ((schema,hash) in before) assertEquals("retained schema$schema semantics",hash,DatabaseGenerations.fingerprint(active,schema))
            assertEquals(FolderChoiceClock.Valid(0L),store.assetTransaction { LibraryFolderChoiceEpoch.current(this) })
            assertTrue(store.assetTransaction { usePrepared("PRAGMA foreign_key_check") { !it.step() } })
        }
    }

    @Test fun interruptedSnapshotAndMigratedCandidateNeverPublishOrAlterSeeded57() = runBlocking {
        for (step in listOf(UpgradeStep.AfterSnapshot,UpgradeStep.AfterMigration,UpgradeStep.BeforeManifest)) fixture { name,store,source ->
            val originalHash = digest(source)
            val originalFingerprint = DatabaseGenerations.fingerprint(source,57)
            UpgradeProbe.onStep = { if (it==step) throw IOException("302 interruption $step") }
            assertTrue("$step must fail the open",runCatching { store.snapshot() }.isFailure)
            assertEquals(57L,version(source))
            assertEquals(originalHash,digest(source))
            assertEquals(originalFingerprint,DatabaseGenerations.fingerprint(source,57))
            assertFalse(File(DatabaseGenerations.directory(context,name),"active.record").exists())
            UpgradeProbe.onStep = {}
            assertTrue("unselected retained candidates require recovery",runCatching { store.snapshot() }.isFailure)
            assertEquals(originalHash,digest(source))
        }
    }

    @Test fun lostReplyAfterManifestReopensTheExactPublishedGenerationWithoutReapplying() = runBlocking {
        fixture { name,store,source ->
            val originalHash = digest(source)
            UpgradeProbe.onStep = { if (it==UpgradeStep.AfterManifest) throw IOException("302 lost publication reply") }
            assertTrue(runCatching { store.snapshot() }.isFailure)
            val active = DatabaseGenerations.activeFile(context,name)
            val retained = requireNotNull(DatabaseGenerations.directory(context,name).list()).toSet()
            UpgradeProbe.onStep = {}
            assertEquals(FieldState(false,1),store.snapshot().fields[SettingKey.ManualFollow])
            assertEquals(active,DatabaseGenerations.activeFile(context,name))
            assertEquals(retained,requireNotNull(DatabaseGenerations.directory(context,name).list()).toSet())
            assertEquals(DatabaseGenerations.VERSION.toLong(), version(active))
            assertEquals(originalHash,digest(source))
        }
    }

    @Test fun folderClockAndTriggerFingerprintChangesAffect58ButNever57OrEarlier() = runBlocking {
        fixture { name,store,_ ->
            store.snapshot()
            val active = DatabaseGenerations.activeFile(context,name)
            store.close()
            val before = (1..58).associateWith { DatabaseGenerations.fingerprint(active,it) }
            BundledSQLiteDriver().open(active.path).use { db ->
                db.execSQL("UPDATE library_folder_choice_epoch SET revision=revision+1 WHERE id=1")
            }
            for (schema in 1..57) assertEquals("schema$schema excludes folder clock",before[schema],DatabaseGenerations.fingerprint(active,schema))
            assertNotEquals(before[58],DatabaseGenerations.fingerprint(active,58))
            val withClock = DatabaseGenerations.fingerprint(active,58)
            BundledSQLiteDriver().open(active.path).use { db ->
                db.execSQL("DROP TRIGGER library_folder_choice_clock_library_root_include_insert")
            }
            assertNotEquals(withClock,DatabaseGenerations.fingerprint(active,58))
            for (schema in 1..57) assertEquals(before[schema],DatabaseGenerations.fingerprint(active,schema))
        }
    }
}
