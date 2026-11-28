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

/**
 * The user's "Keep <my choice>" answer to one header disagreement (IMPLEMENTATION-BASELINE-25, INV-133). It holds only
 * while the exact mapping revision and the exact header evidence it answered are still current; any change flags the
 * file again. The mapping itself is never changed by this record.
 */
@Entity(tableName = "mapping_dispute_ack", primaryKeys = ["rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
])
internal data class MappingDisputeAckRow(val rootId: String, val documentId: String, val mappingId: String,
    val mappingRevision: Long, val observationDigest: String, val readerId: String, val readerVersion: String)

internal object SchemaFortySevenToFortyEight : Migration(47, 48) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE mapping_dispute_ack (rootId TEXT NOT NULL, documentId TEXT NOT NULL, mappingId TEXT NOT NULL, " +
            "mappingRevision INTEGER NOT NULL, observationDigest TEXT NOT NULL, readerId TEXT NOT NULL, readerVersion TEXT NOT NULL, " +
            "PRIMARY KEY(rootId, documentId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}

internal object MappingDisputeAcks {
    /** True only when an acknowledgement matches this exact mapping revision and this exact held evidence. */
    suspend fun holds(db: PooledConnection, rootId: String, documentId: String, mapping: ManualMappingRecord,
        evidence: SourceFormatEvidence): Boolean = read(db, rootId, documentId) == row(rootId, documentId, mapping, evidence)

    fun row(rootId: String, documentId: String, mapping: ManualMappingRecord, evidence: SourceFormatEvidence) =
        MappingDisputeAckRow(rootId, documentId, mapping.mappingId.toString(), mapping.revision, evidence.observationDigest,
            evidence.readerId, evidence.readerVersion)

    suspend fun read(db: PooledConnection, rootId: String, documentId: String): MappingDisputeAckRow? =
        db.usePrepared("SELECT mappingId,mappingRevision,observationDigest,readerId,readerVersion,typeof(mappingRevision) " +
            "FROM mapping_dispute_ack WHERE rootId=? AND documentId=?") {
            it.bindText(1, rootId); it.bindText(2, documentId)
            if (!it.step() || it.getText(5) != "integer") null
            else MappingDisputeAckRow(rootId, documentId, it.getText(0), it.getLong(1), it.getText(2), it.getText(3), it.getText(4))
        }

    /** Replaces any earlier answer for this file; the caller has read the evidence and mapping it answers. */
    suspend fun record(db: PooledConnection, ack: MappingDisputeAckRow) {
        db.usePrepared("INSERT INTO mapping_dispute_ack(rootId,documentId,mappingId,mappingRevision,observationDigest,readerId,readerVersion) " +
            "VALUES (?,?,?,?,?,?,?) ON CONFLICT(rootId,documentId) DO UPDATE SET mappingId=excluded.mappingId, " +
            "mappingRevision=excluded.mappingRevision, observationDigest=excluded.observationDigest, readerId=excluded.readerId, " +
            "readerVersion=excluded.readerVersion") {
            it.bindText(1, ack.rootId); it.bindText(2, ack.documentId); it.bindText(3, ack.mappingId); it.bindLong(4, ack.mappingRevision)
            it.bindText(5, ack.observationDigest); it.bindText(6, ack.readerId); it.bindText(7, ack.readerVersion); it.step()
        }
    }

    /** Undo: removes the answer only if it is still exactly the one recorded; a newer answer is left alone. */
    suspend fun removeIfExactly(db: PooledConnection, ack: MappingDisputeAckRow): Boolean {
        if (read(db, ack.rootId, ack.documentId) != ack) return false
        db.usePrepared("DELETE FROM mapping_dispute_ack WHERE rootId=? AND documentId=?") {
            it.bindText(1, ack.rootId); it.bindText(2, ack.documentId); it.step()
        }
        return true
    }
}
