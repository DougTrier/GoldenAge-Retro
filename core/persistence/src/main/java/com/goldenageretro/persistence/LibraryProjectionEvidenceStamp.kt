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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.goldenageretro.persistence.LibraryProjectionQueries.refuse

/**
 * The header evidence a published entry was derived from (IMPLEMENTATION-BASELINE-48). A later build may reuse the
 * entry only when the file's current evidence has the same stamp: an unchanged listing can still gain or change
 * evidence (a header that failed to read before, or a reader update), and the store's evidence clock moves on every
 * scan, so it cannot say which file changed. Written for flat files only; disc sets and playlists are always derived.
 */
@Entity(tableName = "library_projection_entry_evidence", primaryKeys = ["buildId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["buildId", "gameId"],
        onDelete = ForeignKey.RESTRICT),
])
internal data class LibraryProjectionEntryEvidenceRow(val buildId: String, val gameId: String, val stamp: String)

internal object SchemaFiftyToFiftyOne : Migration(50, 51) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(LibraryProjectionEvidenceStamp.CREATE)
    }
}

internal object LibraryProjectionEvidenceStamp {
    const val CREATE = "CREATE TABLE library_projection_entry_evidence (buildId TEXT NOT NULL, gameId TEXT NOT NULL, stamp TEXT NOT NULL, " +
        "PRIMARY KEY(buildId, gameId), FOREIGN KEY(buildId, gameId) REFERENCES library_projection_entry(buildId, gameId) " +
        "ON UPDATE NO ACTION ON DELETE RESTRICT)"

    /** No evidence is held for the file: no reader for its name, or nothing recorded yet. */
    const val NONE = "none"

    /** Every field that can change what the evidence proves, length-prefixed so no two different evidences share a stamp. */
    fun of(evidence: SourceFormatEvidence?): String = if (evidence == null) NONE else listOf(evidence.ruleId, evidence.readerId,
        evidence.readerVersion, evidence.status.name, evidence.platformIds.joinToString("|"), evidence.observationDigest)
        .joinToString("") { "${it.length}:$it" }

    suspend fun read(db: PooledConnection, build: String, game: String): String? =
        db.usePrepared("SELECT stamp, typeof(stamp) FROM library_projection_entry_evidence WHERE buildId=? AND gameId=?") {
            it.bindText(1, build); it.bindText(2, game)
            if (!it.step()) null else if (it.getText(1) != "text") refuse() else it.getText(0)
        }

    suspend fun insert(db: PooledConnection, row: LibraryProjectionEntryEvidenceRow) {
        if (row.stamp.isEmpty() || row.stamp.length > 4096) refuse()
        LibraryProjectionQueries.execute(db, "INSERT INTO library_projection_entry_evidence(buildId,gameId,stamp) VALUES (?,?,?)",
            listOf(row.buildId, row.gameId, row.stamp))
        exact(db, row)
    }

    suspend fun exact(db: PooledConnection, row: LibraryProjectionEntryEvidenceRow) {
        if (read(db, row.buildId, row.gameId) != row.stamp) refuse(LibraryProjectionResult.ConstraintRefused)
    }
}
