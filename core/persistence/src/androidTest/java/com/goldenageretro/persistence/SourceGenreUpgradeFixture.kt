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

/** Unique disposable historical65 fixture from its frozen Room asset, never current66 relabeled as65. */
internal class SourceGenreUpgradeFixture(private val context: Context) {
    val name = "migration-test-source-genre-${UUID.randomUUID()}.db"
    val source: File = context.getDatabasePath(name)
    private val generation = "00000000-0000-0000-0000-000000000041"
    private val game = "00000000-0000-0000-0000-000000000042"

    fun seed() {
        check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/65.json")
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
            // Exactly the existing pre66 guards used by the ordinary generation owner; source tables do not exist.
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
            db.execSQL("INSERT INTO operation_receipt VALUES('00000000-0000-0000-0000-000000000043'," +
                "'preserved-historical-receipt',1,2,124)")
            db.execSQL("INSERT INTO game_identity VALUES('$game','local_library',NULL,1,0)")
            db.execSQL("INSERT INTO library_game_state VALUES('$game',1,0,1,7,8,9)")
            db.execSQL("INSERT INTO game_emulator_choice VALUES('$game','retained-route',4,NULL,0)")
            db.execSQL("INSERT INTO user_game_genre VALUES('$game',1,${GenreWords.VERSION},1,5,7000)")
            db.execSQL("INSERT INTO user_game_genre_member VALUES('$game','tennis')")
            db.execSQL("PRAGMA user_version=65")
            db.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L && it.getLong(2) == 0L)
            }
        }
    }

    fun clean() { deleteTestDatabase(context, name) }
}
