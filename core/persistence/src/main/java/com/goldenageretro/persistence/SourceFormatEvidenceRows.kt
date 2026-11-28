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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * What a pinned format reader proved about one source document's bytes, bound to the exact
 * observation it read. Derived and rebuildable: never user state, never an assignment.
 * See docs/critical/PLATFORM-EVIDENCE.md Part B.
 */
@Entity(tableName = "source_format_evidence", primaryKeys = ["rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
])
internal data class SourceFormatEvidenceRow(val rootId: String, val documentId: String, val observationDigest: String,
    val ruleId: String, val readerId: String, val readerVersion: String, val status: String, val platformIds: String,
    val evidenceRevision: Long)

/** Empty derived evidence; no existing row, identity, mapping or choice is touched. */
internal object SchemaFortyThreeToFortyFour : Migration(43, 44) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE source_format_evidence (rootId TEXT NOT NULL, documentId TEXT NOT NULL, observationDigest TEXT NOT NULL, ruleId TEXT NOT NULL, readerId TEXT NOT NULL, readerVersion TEXT NOT NULL, status TEXT NOT NULL, platformIds TEXT NOT NULL, evidenceRevision INTEGER NOT NULL, PRIMARY KEY(rootId, documentId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        ProjectionEvidenceEpoch.installVersion44Triggers(connection)
    }
}
