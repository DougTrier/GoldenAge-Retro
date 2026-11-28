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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** Owns only a uniquely named disposable database assembled from the frozen schema56 asset. */
internal class GameProviderUpgradeFixture(val context: Context) {
    val name = "migration-test-provider-upgrade-${UUID.randomUUID()}.db"
    val source: File = context.getDatabasePath(name)
    val game = "00000000-0000-0000-0000-000000000031"
    val operation = "00000000-0000-0000-0000-000000000032"

    /** Every old table/index plus its real guards; no current Room schema relabeled as historical. */
    fun seed() {
        check(requireNotNull(source.parentFile).mkdirs() || requireNotNull(source.parentFile).isDirectory)
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/56.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        BundledSQLiteDriver().open(source.path).use { db ->
            db.execSQL("PRAGMA journal_mode=WAL")
            db.execSQL("PRAGMA synchronous=FULL")
            db.execSQL("PRAGMA foreign_keys=ON")
            createEntities(db, schema)
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
            installGuards(db)
            seedOwners(db)
            db.execSQL("PRAGMA user_version=56")
            db.prepare("PRAGMA foreign_key_check").use { check(!it.step()) }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L && it.getLong(2) == 0L)
            }
        }
    }

    private fun createEntities(db: SQLiteConnection, schema: JSONObject) {
        val entities = schema.getJSONArray("entities")
        for (index in 0 until entities.length()) {
            val entity = entities.getJSONObject(index)
            val table = entity.getString("tableName")
            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
            if (!entity.has("indices")) continue
            val indices = entity.getJSONArray("indices")
            for (position in 0 until indices.length()) {
                db.execSQL(indices.getJSONObject(position).getString("createSql").replace("\${TABLE_NAME}", table))
            }
        }
    }

    private fun installGuards(db: SQLiteConnection) {
        RootRegistryEpoch.install(db)
        ProjectionEvidenceEpoch.install(db, 44)
        LocalLibraryBindingGuards.install(db)
        LibraryProjectionEpoch.install(db, 39)
        LibraryBrowseEpoch.install(db)
        LibraryGameStateEpoch.install(db)
        LibraryMembershipEpoch.install(db)
    }

    private fun seedOwners(db: SQLiteConnection) {
        db.execSQL("INSERT INTO store_meta VALUES (1,'00000000-0000-0000-0000-000000000033',2,1,0,1,124)")
        db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow','global','boolean','0',1)")
        db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion','global','boolean',NULL,2)")
        db.execSQL("INSERT INTO operation_receipt VALUES ('$operation','preserved-operation-digest',1,1,124)")
        db.execSQL("INSERT INTO platform VALUES ('gameboy',1)")
        db.execSQL("INSERT INTO library_root VALUES ('root-a','gameboy',NULL,'offline',3,NULL,NULL,NULL)")
        db.execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
        db.execSQL("INSERT INTO library_game_state VALUES ('$game',1,0,1,7,8,9)")
        db.execSQL("INSERT INTO game_emulator_choice VALUES ('$game','retained-route',4)")
    }

    fun clean() { deleteTestDatabase(context, name) }
}

/** SHA-256 from Android's built-in provider, without reading the entire database into memory. */
internal fun providerUpgradeSha(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            digest.update(buffer, 0, size)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Structural comparison, not SQL whitespace or creation-order comparison. */
internal fun providerUpgradeRows(file: File, query: String): List<List<String?>> =
    DatabaseGenerations.readOnly(file).use { db ->
        db.prepare(query).use { statement ->
            buildList {
                while (statement.step()) add((0 until statement.getColumnCount()).map {
                    if (statement.isNull(it)) null else statement.getText(it)
                })
            }
        }
    }
