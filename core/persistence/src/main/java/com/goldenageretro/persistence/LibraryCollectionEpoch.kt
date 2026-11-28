/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL

/** Guarded collection clock; source/provider refreshes never own these user tables. */
internal object LibraryCollectionEpoch : RoomDatabase.Callback() {
    private const val TABLE="library_collection_epoch"
    private val definitions=buildSet {
        for (table in listOf("library_collection", "library_collection_member")) {
        for(event in listOf("INSERT","UPDATE","DELETE")) {
            add("CREATE TRIGGER library_collection_clock_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
                "SELECT CASE WHEN (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))!=1 OR NOT EXISTS " +
                "(SELECT 1 FROM $TABLE WHERE typeof(id)='integer' AND id=1 AND typeof(revision)='integer' " +
                "AND revision>=0 AND revision<9223372036854775807) THEN RAISE(ABORT,'collection clock unavailable') END; " +
                "UPDATE $TABLE SET revision=revision+1 WHERE id=1; END")
        }
        }
        add("CREATE TRIGGER library_collection_clock_guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' OR NEW.revision!=0 OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'collection clock cannot be replaced'); END")
        add("CREATE TRIGGER library_collection_clock_guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' AND typeof(OLD.revision)='integer' " +
            "AND OLD.revision>=0 AND OLD.revision<9223372036854775807 AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'collection clock requires exact successor'); END")
        add("CREATE TRIGGER library_collection_clock_guard_delete BEFORE DELETE ON $TABLE " +
            "BEGIN SELECT RAISE(ABORT,'collection clock cannot be deleted'); END")
    }
    internal const val TRIGGER_TABLE="sqlite_master WHERE type='trigger' AND (name GLOB 'library_collection_clock_*' OR tbl_name='library_collection_epoch')"
    private val definitionQuery="SELECT 'main',CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END FROM $TRIGGER_TABLE " +
        "UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB 'library_collection_clock_*' OR tbl_name='$TABLE') LIMIT ${definitions.size+1}"
    private const val COUNTER_QUERY="SELECT id,revision,typeof(id),typeof(revision) FROM library_collection_epoch ORDER BY id LIMIT 2"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Fresh database or62→63 migration only; normal open never repairs user state. */
    fun install(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        definitions.forEach(connection::execSQL)
    }

    suspend fun current(db: PooledConnection): Long? {
        if(!db.usePrepared(definitionQuery) { validDefinitions(it) }) return null
        return db.usePrepared(COUNTER_QUERY,::counter)
    }

    private fun validDefinitions(statement: SQLiteStatement): Boolean {
        val found=hashSetOf<String>()
        while(statement.step()) {
            if(statement.getText(0)!="main" || statement.isNull(1)) return false
            val sql=statement.getText(1)
            if(sql !in definitions || !found.add(sql)) return false
        }
        return found.size==definitions.size
    }

    private fun counter(statement: SQLiteStatement): Long? {
        if(!statement.step() || statement.getText(2)!="integer" || statement.getText(3)!="integer" || statement.getLong(0)!=1L) return null
        val revision=statement.getLong(1)
        return if(statement.step() || revision !in 0 until Long.MAX_VALUE) null else revision
    }
}
