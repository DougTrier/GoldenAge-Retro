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

/** Cross-table identity exclusivity; lookup/creation still require full birth and current-source validation. */
internal object LocalLibraryBindingGuards : RoomDatabase.Callback() {
    const val MAX_ORIGIN_BYTES = 2 * 1024 * 1024
    private val definitions = buildSet {
        for ((name,table,other) in listOf(Triple("descriptor","local_library_identity","local_library_source_identity"),
            Triple("source","local_library_source_identity","local_library_identity"))) {
            for (event in listOf("INSERT","UPDATE")) add(
                "CREATE TRIGGER local_library_binding_guard_${name}_${event.lowercase()} BEFORE $event ON $table " +
                    "WHEN EXISTS (SELECT 1 FROM $other WHERE androidProfile=NEW.androidProfile AND providerAuthority=NEW.providerAuthority AND entryDocumentId=NEW.entryDocumentId) " +
                    "OR EXISTS (SELECT 1 FROM $other WHERE gameId=NEW.gameId) BEGIN SELECT RAISE(ABORT,'source already has a logical binding'); END")
        }
    }
    const val VERSION_35_TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN ('local_library_binding_guard_descriptor_insert','local_library_binding_guard_descriptor_update','local_library_binding_guard_source_insert','local_library_binding_guard_source_update')"
    private const val QUERY = "SELECT CASE WHEN length(CAST(sql AS BLOB))<=4096 THEN sql ELSE NULL END FROM sqlite_master " +
        "WHERE type='trigger' AND name GLOB 'local_library_binding_guard_*' UNION ALL SELECT NULL FROM sqlite_temp_master " +
        "WHERE type='trigger' AND name GLOB 'local_library_binding_guard_*' LIMIT 5"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }
    fun install(connection: SQLiteConnection) { definitions.forEach(connection::execSQL) }
    suspend fun current(db: PooledConnection) = db.usePrepared(QUERY,::valid)
    internal fun current(db: SQLiteConnection) = db.prepare(QUERY).use(::valid)

    private fun valid(row: SQLiteStatement): Boolean {
        val found=HashSet<String>()
        while(row.step()) {
            if(row.isNull(0)) return false
            val definition=row.getText(0)
            if(definition !in definitions || !found.add(definition)) return false
        }
        return found.size==definitions.size
    }
}
