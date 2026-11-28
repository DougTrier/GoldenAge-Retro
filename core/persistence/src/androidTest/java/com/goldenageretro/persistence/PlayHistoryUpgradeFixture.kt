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
import java.util.UUID
import org.json.JSONObject

/**
 * Unique disposable historical66 fixture from its frozen Room asset, never current67 relabeled as66 (baseline 497).
 * It holds a dispatched and a returned launch, so the migration can be shown to infer no history from them.
 */
internal class PlayHistoryUpgradeFixture(private val context: Context) {
    val name = "migration-test-play-history-${UUID.randomUUID()}.db"
    val source: File = context.getDatabasePath(name)
    private val generation = "00000000-0000-0000-0000-000000000051"
    val game = "00000000-0000-0000-0000-000000000052"

    fun seed() {
        check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/66.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA journal_mode=WAL")
            db.execSQL("PRAGMA synchronous=FULL")
            db.execSQL("PRAGMA foreign_keys=ON")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            // Exactly the existing pre67 guards used by the ordinary generation owner; history tables do not exist.
            RootRegistryEpoch.install(db)
            ProjectionEvidenceEpoch.install(db, 44)
            LocalLibraryBindingGuards.install(db)
            LibraryProjectionEpoch.install(db, 39)
            LibraryBrowseEpoch.install(db)
            LibraryGameStateEpoch.install(db)
            LibraryMembershipEpoch.install(db)
            LibraryFolderChoiceEpoch.install(db)
            LibraryCollectionEpoch.install(db)
            ProviderLibraryGuards.install(db)
            UnifiedLibraryEpoch.install(db)
            db.execSQL("INSERT INTO store_meta VALUES(1,'$generation',7,1,0,1,124)")
            db.execSQL("INSERT INTO user_field VALUES('manual.preference.follow','global','boolean','0',2)")
            db.execSQL("INSERT INTO operation_receipt VALUES('00000000-0000-0000-0000-000000000053'," +
                "'preserved-historical-receipt',1,2,124)")
            db.execSQL("INSERT INTO game_identity VALUES('$game','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO library_game_state VALUES('$game',1,0,1,7,8,9)")
            db.execSQL("INSERT INTO game_emulator_choice VALUES('$game','retained-route',4,NULL,0)")
            db.execSQL("INSERT INTO launch_record VALUES('00000000-0000-0000-0000-000000000054','$game','psp'," +
                "'org.ppsspp.ppsspp','1.18.1','view-content','returned',NULL,'library',NULL,1000,1,61000)")
            db.execSQL("INSERT INTO launch_record VALUES('00000000-0000-0000-0000-000000000055','$game','psp'," +
                "'org.ppsspp.ppsspp','1.18.1','view-content','dispatched',NULL,'library',NULL,90000,2,NULL)")
            db.execSQL("PRAGMA user_version=66")
            db.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L && it.getLong(2) == 0L)
            }
        }
    }

    fun clean() { deleteTestDatabase(context, name) }
}
