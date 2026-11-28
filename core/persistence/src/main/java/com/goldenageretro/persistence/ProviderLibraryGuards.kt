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
import androidx.sqlite.execSQL

/** Retained birth/source ownership cannot be rewritten by resync, REPLACE or disappearance. */
internal object ProviderLibraryGuards : RoomDatabase.Callback() {
    const val TO = 64
    private val definitions = buildSet {
        for ((table, keys, columns) in listOf(
            Triple("game_library_birth", listOf("gameId"), listOf("gameId", "firstSeenMillis", "birthRevision")),
            Triple("game_provider_library_binding", listOf("instanceId", "gameItemId"),
                listOf("instanceId", "gameItemId", "gameId", "bindingRevision"))
        )) {
            val keyMatch = keys.joinToString(" AND ") { "$it IS NEW.$it" }
            val changed = columns.joinToString(" OR ") { "NEW.$it IS NOT OLD.$it" }
            add("CREATE TRIGGER provider_library_guard_${table}_insert BEFORE INSERT ON $table " +
                "WHEN EXISTS (SELECT 1 FROM $table WHERE $keyMatch) " +
                "BEGIN SELECT RAISE(ABORT,'provider library ownership already exists'); END")
            add("CREATE TRIGGER provider_library_guard_${table}_update BEFORE UPDATE ON $table " +
                "WHEN $changed BEGIN SELECT RAISE(ABORT,'provider library ownership immutable'); END")
            add("CREATE TRIGGER provider_library_guard_${table}_delete BEFORE DELETE ON $table " +
                "BEGIN SELECT RAISE(ABORT,'provider library ownership retained'); END")
        }
    }
    internal const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND " +
        "(name GLOB 'provider_library_guard_*' OR tbl_name IN ('game_library_birth','game_provider_library_binding'))"
    private val rows = "SELECT 'main' AS origin,CASE WHEN length(CAST(sql AS BLOB))<=4096 " +
        "THEN sql ELSE NULL END AS definition FROM " +
        TRIGGER_TABLE + " UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB 'provider_library_guard_*' OR tbl_name IN ('game_library_birth','game_provider_library_binding')) " +
        "LIMIT ${definitions.size + 1}"
    // Fixed code-owned expectations only; schema/user values never become SQL literals or cached authority.
    private val expected = definitions.joinToString(",") { "'${it.replace("'", "''")}'" }
    private val query = "SELECT CASE WHEN COUNT(*)=${definitions.size} AND " +
        "COUNT(DISTINCT CAST(definition AS TEXT) COLLATE BINARY)=${definitions.size} AND " +
        "MIN(CASE WHEN origin='main' AND CAST(definition AS TEXT) COLLATE BINARY IN ($expected) " +
        "THEN 1 ELSE 0 END)=1 THEN 1 ELSE 0 END FROM ($rows)"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Fresh creation or staged63→64 migration only; a normal open never repairs an altered guard. */
    fun install(connection: SQLiteConnection) { definitions.forEach(connection::execSQL) }

    /** Exact persistent set, no shadow/extra/duplicate/missing definition, bounded before text decoding. */
    suspend fun valid(db: PooledConnection): Boolean = db.usePrepared(query) {
        check(it.step())
        val valid = it.getLong(0) == 1L
        check(!it.step())
        valid
    }
}
