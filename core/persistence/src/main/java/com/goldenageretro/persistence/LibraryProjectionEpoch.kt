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

/** Output integrity clock. It never replaces the independent source-evidence or published-head fence. */
internal object LibraryProjectionEpoch : RoomDatabase.Callback() {
    private const val TABLE = "library_projection_epoch"
    // Frozen schema38 output inventory; future additions require separately versioned fingerprints.
    private val version38Tables = listOf("library_projection_build", "library_projection_root", "library_projection_input",
        "library_projection_entry", "library_projection_coverage", "library_projection_count", "library_projection_head")
    private val selectionTables = listOf("library_projection_selection", "library_projection_selected_coverage")
    private val tables = version38Tables + selectionTables
    private val definitions = buildSet {
        for (table in tables) for (event in listOf("INSERT", "UPDATE", "DELETE")) {
            add("CREATE TRIGGER library_projection_clock_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
                "SELECT CASE WHEN (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))!=1 OR NOT EXISTS " +
                "(SELECT 1 FROM $TABLE WHERE typeof(id)='integer' AND id=1 AND typeof(revision)='integer' " +
                "AND revision>=0 AND revision<9223372036854775807) THEN RAISE(ABORT,'publication clock unavailable') END; " +
                "UPDATE $TABLE SET revision=revision+1 WHERE id=1; END")
        }
        add("CREATE TRIGGER library_projection_clock_guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' OR NEW.revision!=0 OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'publication clock cannot be replaced'); END")
        add("CREATE TRIGGER library_projection_clock_guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' AND typeof(OLD.revision)='integer' " +
            "AND OLD.revision>=0 AND OLD.revision<9223372036854775807 AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'publication clock requires exact successor'); END")
        add("CREATE TRIGGER library_projection_clock_guard_delete BEFORE DELETE ON $TABLE " +
            "BEGIN SELECT RAISE(ABORT,'publication clock cannot be deleted'); END")
    }
    private val selectionDefinitions = definitions.filterTo(linkedSetOf()) { sql -> selectionTables.any { " ON $it BEGIN " in sql } }
    private val names = version38Tables.flatMap { table -> listOf("insert", "update", "delete").map { "library_projection_clock_${table}_$it" } } +
        listOf("library_projection_clock_guard_insert", "library_projection_clock_guard_update", "library_projection_clock_guard_delete")
    val VERSION_38_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN (${names.joinToString { "'$it'" }})"
    private val selectionNames = selectionTables.flatMap { table -> listOf("insert", "update", "delete").map { "library_projection_clock_${table}_$it" } }
    val VERSION_39_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN (${selectionNames.joinToString { "'$it'" }})"
    private const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND (name GLOB 'library_projection_clock_*' OR tbl_name='library_projection_epoch')"
    private val definitionQuery = "SELECT 'main',CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END FROM $TRIGGER_TABLE " +
        "UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB 'library_projection_clock_*' OR tbl_name='$TABLE') LIMIT ${definitions.size + 1}"
    private const val COUNTER_QUERY = "SELECT id,revision,typeof(id),typeof(revision) FROM library_projection_epoch ORDER BY id LIMIT 2"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** New database/additive migration only. Ordinary open/read never repairs retained state. */
    fun install(connection: SQLiteConnection, version: Int = 39) {
        require(version in 38..39)
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        (if(version==38) definitions-selectionDefinitions else definitions).forEach(connection::execSQL)
    }

    /** Additive38->39 migration only: preserve both clock values and all original trigger bytes. */
    fun installSelectionTriggers(connection: SQLiteConnection) {
        check(selectionDefinitions.size==6)
        selectionDefinitions.forEach(connection::execSQL)
    }

    suspend fun current(db: PooledConnection): Long? {
        if (!db.usePrepared(definitionQuery) { validDefinitions(it,definitions) }) return null
        return db.usePrepared(COUNTER_QUERY, ::counter)
    }

    internal fun current(connection: SQLiteConnection, version: Int = 39): Long? {
        require(version in 38..39)
        val expected=if(version==38) definitions-selectionDefinitions else definitions
        if (!connection.prepare(definitionQuery).use { validDefinitions(it,expected) }) return null
        return connection.prepare(COUNTER_QUERY).use(::counter)
    }

    private fun validDefinitions(statement: SQLiteStatement, expected: Set<String>): Boolean {
        val found = hashSetOf<String>()
        while (statement.step()) {
            if (statement.getText(0) != "main" || statement.isNull(1)) return false
            val sql = statement.getText(1)
            if (sql !in expected || !found.add(sql)) return false
        }
        return found.size == expected.size
    }

    private fun counter(statement: SQLiteStatement): Long? {
        if (!statement.step() || statement.getText(2) != "integer" || statement.getText(3) != "integer" || statement.getLong(0) != 1L) return null
        val revision = statement.getLong(1)
        return if (statement.step() || revision !in 0 until Long.MAX_VALUE) null else revision
    }
}
