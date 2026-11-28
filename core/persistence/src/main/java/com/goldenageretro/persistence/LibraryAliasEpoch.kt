/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL

/** Independent proof freshness; alias/hash changes never reinterpret Favorite/Hide revisions or Undo. */
@Entity(tableName = "library_alias_epoch")
internal data class LibraryAliasEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** One guarded successor clock for confirmed source relations and their full-content evidence (baseline862). */
internal object LibraryAliasEpoch : RoomDatabase.Callback() {
    const val TO = 71
    private const val TABLE = "library_alias_epoch"
    private const val PREFIX = "library_alias_clock_"
    private val definitions = buildSet {
        for (source in listOf("game_alias", "game_content_hash")) {
            for (event in listOf("INSERT", "UPDATE", "DELETE")) add(
                "CREATE TRIGGER $PREFIX${source}_${event.lowercase()} AFTER $event ON $source BEGIN " +
                    "SELECT CASE WHEN (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))!=1 OR NOT EXISTS " +
                    "(SELECT 1 FROM $TABLE WHERE typeof(id)='integer' AND id=1 AND typeof(revision)='integer' " +
                    "AND revision>=0 AND revision<9223372036854775807) " +
                    "THEN RAISE(ABORT,'alias proof clock unavailable') END; " +
                    "UPDATE $TABLE SET revision=revision+1 WHERE id=1; END")
        }
        add("CREATE TRIGGER ${PREFIX}guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' " +
            "OR NEW.revision!=0 OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'alias proof clock cannot be replaced'); END")
        add("CREATE TRIGGER ${PREFIX}guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' " +
            "AND typeof(OLD.revision)='integer' AND OLD.revision>=0 AND OLD.revision<9223372036854775807 " +
            "AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'alias proof clock requires exact successor'); END")
        add("CREATE TRIGGER ${PREFIX}guard_delete BEFORE DELETE ON $TABLE " +
            "BEGIN SELECT RAISE(ABORT,'alias proof clock cannot be deleted'); END")
    }
    internal const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND " +
        "(name GLOB 'library_alias_clock_*' OR tbl_name='library_alias_epoch')"
    private val definitionQuery = "SELECT 'main',CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END " +
        "FROM $TRIGGER_TABLE UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB '$PREFIX*' OR tbl_name='$TABLE') LIMIT ${definitions.size + 1}"
    private const val COUNTER = "SELECT id,revision,typeof(id),typeof(revision) FROM $TABLE ORDER BY id LIMIT 2"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Fresh71 or the copied70→71 generation only; never repair a current store on open. */
    fun install(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        definitions.forEach(connection::execSQL)
    }

    suspend fun current(db: PooledConnection): Long? {
        if (!db.usePrepared(definitionQuery, ::validDefinitions)) return null
        return db.usePrepared(COUNTER, ::counter)
    }

    private fun validDefinitions(row: SQLiteStatement): Boolean {
        val found = HashSet<String>()
        while (row.step()) {
            if (row.getText(0) != "main" || row.isNull(1)) return false
            val sql = row.getText(1)
            if (sql !in definitions || !found.add(sql)) return false
        }
        return found.size == definitions.size
    }

    private fun counter(row: SQLiteStatement): Long? {
        if (!row.step() || row.getText(2) != "integer" || row.getText(3) != "integer" || row.getLong(0) != 1L)
            return null
        val revision = row.getLong(1)
        return if (row.step() || revision !in 0 until Long.MAX_VALUE) null else revision
    }
}

/** Additive clock only; all original source, choice, receipt, history and arrival rows remain exact. */
internal object SchemaSeventyToSeventyOne : Migration(70, LibraryAliasEpoch.TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS `library_alias_epoch` " +
            "(`id` INTEGER NOT NULL, `revision` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        LibraryAliasEpoch.install(connection)
    }
}
