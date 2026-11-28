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

/** The guarded folder-choice clock's one row (baseline 252). */
@Entity(tableName="library_folder_choice_epoch")
internal data class LibraryFolderChoiceEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** What the folder-choice clock reads as now (baseline 252). */
internal sealed interface FolderChoiceClock {
    /** A trusted revision that can still advance. */
    data class Valid(val revision: Long) : FolderChoiceClock
    /** Trusted but at its last value: folder choices can no longer change, and no authority is issued. */
    data object Exhausted : FolderChoiceClock
    /** Missing, altered, extra or malformed: never trusted, never repaired here. */
    data object Unavailable : FolderChoiceClock
}

/**
 * Committed folder-choice clock (baseline 252): every insert, update or delete of library_root_include advances it,
 * including direct SQL. Scan staging never does. The source mutation and exact successor share one transaction,
 * so rollback retains both. Install only on fresh creation or staged migration; never repair on normal open.
 */
internal object LibraryFolderChoiceEpoch : RoomDatabase.Callback() {
    private const val TABLE="library_folder_choice_epoch"
    /** The last schema without this folder-choice clock. */
    internal const val FROM=57
    /** The first schema with it. */
    internal const val TO=58
    /** The last value: readable, never passed; one below it is the last that may advance. */
    internal const val LAST=9223372036854775806L
    private val tables=listOf("library_root_include")
    private val events=listOf("insert","update","delete")
    /** The exact trigger definitions; tests restore a guard from these, never a hand copy. */
    internal val definitions=buildSet {
        for(table in tables) for(event in listOf("INSERT","UPDATE","DELETE")) {
            add("CREATE TRIGGER library_folder_choice_clock_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
                "SELECT CASE WHEN (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))!=1 OR NOT EXISTS " +
                "(SELECT 1 FROM $TABLE WHERE typeof(id)='integer' AND id=1 AND typeof(revision)='integer' " +
                "AND revision>=0 AND revision<$LAST) THEN RAISE(ABORT,'folder_choice clock unavailable') END; " +
                "UPDATE $TABLE SET revision=revision+1 WHERE id=1; END")
        }
        add("CREATE TRIGGER library_folder_choice_clock_guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' OR NEW.revision!=0 " +
            "OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'folder_choice clock cannot be replaced'); END")
        add("CREATE TRIGGER library_folder_choice_clock_guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' " +
            "AND typeof(OLD.revision)='integer' AND OLD.revision>=0 AND OLD.revision<$LAST " +
            "AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'folder_choice clock requires exact successor'); END")
        add("CREATE TRIGGER library_folder_choice_clock_guard_delete BEFORE DELETE ON $TABLE " +
            "BEGIN SELECT RAISE(ABORT,'folder_choice clock cannot be deleted'); END")
    }
    /**
     * The schema 58 fingerprint's trigger selection (252): exactly the clock's own trigger names, so a fingerprint
     * reads at most that many bounded rows; an extra or altered trigger is refused by [current], not hashed here.
     */
    internal val VERSION_58_TRIGGER_TABLE="sqlite_master WHERE type='trigger' AND name IN (" +
        (tables.flatMap { table -> events.map { "library_folder_choice_clock_${table}_$it" } } +
            events.map { "library_folder_choice_clock_guard_$it" })
            .joinToString(",") { "'$it'" } + ")"
    internal const val TRIGGER_TABLE="sqlite_master WHERE type='trigger' AND " +
        "(name GLOB 'library_folder_choice_clock_*' OR tbl_name='library_folder_choice_epoch')"
    private val definitionQuery="SELECT 'main',CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END " +
        "FROM $TRIGGER_TABLE UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB 'library_folder_choice_clock_*' OR tbl_name='$TABLE') LIMIT ${definitions.size+1}"
    private const val COUNTER_QUERY=
        "SELECT id,revision,typeof(id),typeof(revision) FROM library_folder_choice_epoch ORDER BY id LIMIT 2"

    /** The table, exactly as Room creates it from [LibraryFolderChoiceEpochRow]. */
    internal const val CREATE="CREATE TABLE library_folder_choice_epoch " +
        "(id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Fresh database or the staged 57→58 migration only; normal open never repairs folder-choice authority. */
    fun install(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        definitions.forEach(connection::execSQL)
    }

    suspend fun current(db: PooledConnection): FolderChoiceClock {
        val trusted=db.usePrepared(definitionQuery) { validDefinitions(it) }
        val revision=if(trusted) db.usePrepared(COUNTER_QUERY,::counter) else null
        return when(revision) {
            null -> FolderChoiceClock.Unavailable
            LAST -> FolderChoiceClock.Exhausted
            else -> FolderChoiceClock.Valid(revision)
        }
    }

    private fun validDefinitions(statement: SQLiteStatement): Boolean {
        val found=hashSetOf<String>()
        var valid=true
        while(valid && statement.step()) {
            val sql=if(statement.getText(0)!="main" || statement.isNull(1)) null else statement.getText(1)
            valid=sql!=null && sql in definitions && found.add(sql)
        }
        return valid && found.size==definitions.size
    }

    private fun counter(statement: SQLiteStatement): Long? {
        val present=statement.step() && statement.getLong(0)==1L
        val typed=present && statement.getText(2)=="integer" && statement.getText(3)=="integer"
        val revision=if(typed) statement.getLong(1) else -1L
        return revision.takeIf { typed && it in 0..LAST && !statement.step() }
    }
}

/** Adds the folder-choice clock (baseline 252). Additive only; runs only in a staged generation, never in place. */
internal object SchemaFiftySevenToFiftyEight : Migration(LibraryFolderChoiceEpoch.FROM,LibraryFolderChoiceEpoch.TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(LibraryFolderChoiceEpoch.CREATE)
        LibraryFolderChoiceEpoch.install(connection)
    }
}
