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
import androidx.room.ForeignKey
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The display name the provider gave a scanned tree's root document, recorded per scan generation like every child
 * folder's name (IMPLEMENTATION-BASELINE-21). Scan evidence only: never a root identity, path or UI label.
 */
@Entity(tableName = "scan_root_label", foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ScanRootLabelRow(@PrimaryKey val generationId: String, val displayName: String)

internal object SchemaFortyFiveToFortySix : Migration(45, 46) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE scan_root_label (generationId TEXT NOT NULL, displayName TEXT NOT NULL, PRIMARY KEY(generationId), " +
            "FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}

/** Folder-and-extension choices (IMPLEMENTATION-BASELINE-23): the extension a folder rule applies to. */
internal object SchemaFortySixToFortySeven : Migration(46, 47) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE manual_mapping ADD COLUMN extension TEXT")
    }
}

internal object ScanRootLabels {
    const val MAX_LENGTH: Int = 255

    /** Idempotent: a retried root read records the same generation's name again. */
    suspend fun record(db: PooledConnection, generationId: String, displayName: String) {
        require(displayName.isNotEmpty() && displayName.length <= MAX_LENGTH)
        db.usePrepared("INSERT INTO scan_root_label(generationId,displayName) VALUES (?,?) " +
            "ON CONFLICT(generationId) DO UPDATE SET displayName=excluded.displayName") {
            it.bindText(1, generationId); it.bindText(2, displayName); it.step()
        }
    }

    /** The recorded name, or null when absent; a malformed row reads as absent evidence, never as a name. */
    suspend fun read(db: PooledConnection, generationId: String): String? =
        db.usePrepared("SELECT displayName, typeof(displayName) FROM scan_root_label WHERE generationId=?") {
            it.bindText(1, generationId)
            if (!it.step() || it.getText(1) != "text") null
            else it.getText(0).takeIf { name -> name.isNotEmpty() && name.length <= MAX_LENGTH }
        }
}
