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

/** Changes to selected roots fence paged membership snapshots without loading the whole registry. */
internal object RootRegistryEpoch : RoomDatabase.Callback() {
    private val definitions: List<String> = listOf(
        trigger("insert", "INSERT", ""),
        trigger("update", "UPDATE", " WHEN " + listOf("rootId", "desiredPlatformId", "grantUri", "availability", "availabilityRevision", "androidProfile", "providerAuthority", "treeDocumentId").joinToString(" OR ") { "OLD.$it IS NOT NEW.$it" }),
        trigger("delete", "DELETE", ""),
    )

    override fun onCreate(connection: SQLiteConnection) { install(connection) }
    override fun onOpen(connection: SQLiteConnection) { verify(connection) }

    fun install(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO library_root_registry(id,revision) VALUES (1,0)")
        definitions.forEach(connection::execSQL)
    }

    private fun verify(connection: SQLiteConnection) {
        val actual = connection.prepare("SELECT sql FROM $TRIGGER_TABLE ORDER BY name").use {
            buildList { while (it.step()) add(it.getText(0)) }
        }
        check(actual.toSet() == definitions.toSet() && actual.size == 3) { "Root registry trigger evidence is missing or changed" }
        connection.prepare("SELECT revision FROM library_root_registry WHERE id=1 AND typeof(revision)='integer' AND revision>=0 AND (SELECT COUNT(*) FROM library_root_registry)=1").use {
            check(it.step()) { "Root registry revision is missing or invalid" }
        }
    }

    suspend fun current(db: PooledConnection): Long? {
        val actual = db.usePrepared("SELECT sql FROM $TRIGGER_TABLE ORDER BY name") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
        if (actual.toSet() != definitions.toSet() || actual.size != 3) return null
        return db.usePrepared("SELECT revision FROM library_root_registry WHERE id=1 AND typeof(revision)='integer' AND revision>=0 AND (SELECT COUNT(*) FROM library_root_registry)=1") {
            if (it.step()) it.getLong(0) else null
        }
    }

    private fun trigger(suffix: String, operation: String, condition: String): String =
        "CREATE TRIGGER library_root_registry_$suffix AFTER $operation ON library_root$condition BEGIN " +
            "SELECT CASE WHEN (SELECT COUNT(*) FROM library_root_registry)!=1 OR NOT EXISTS (SELECT 1 FROM library_root_registry WHERE id=1 AND typeof(revision)='integer' AND revision>=0 AND revision<9223372036854775807) THEN RAISE(ABORT,'root registry revision unavailable') END; " +
            "UPDATE library_root_registry SET revision=revision+1 WHERE id=1; END"

    const val TRIGGER_TABLE = "sqlite_master WHERE type='trigger' AND name IN ('library_root_registry_insert','library_root_registry_update','library_root_registry_delete')"
}
