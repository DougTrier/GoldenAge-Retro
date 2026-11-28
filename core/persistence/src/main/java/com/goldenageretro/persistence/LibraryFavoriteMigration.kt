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
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Entity(tableName = "library_favorite_job", foreignKeys = [
    ForeignKey(entity = LibraryCaptureJobRow::class, parentColumns = ["operationId"], childColumns = ["captureId"],
        onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = UndoOperation::class, parentColumns = ["operationId"], childColumns = ["undoOwnerId"],
        onDelete = ForeignKey.SET_NULL)], indices = [Index("captureId"), Index("undoOwnerId")])
internal data class LibraryFavoriteJobRow(@PrimaryKey val jobId: String, val captureId: String, val snapshotId: String,
    val generation: String, val startIdentity: String, val revision: Long, val state: String, val expectedCount: Long,
    val processedCount: Long, val addedCount: Long, val alreadyCount: Long, val missingCount: Long, val conflictCount: Long,
    val undoProcessedCount: Long, val undoneCount: Long, val undoMissingCount: Long, val undoConflictCount: Long,
    val afterGameId: String?, val undoAfterGameId: String?, val executionId: String?, val undoOperationId: String?,
    val undoOwnerId: String?, val createdAtMillis: Long, val reservedBytes: Long)

@Entity(tableName = "library_favorite_outcome", primaryKeys = ["jobId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryFavoriteJobRow::class, parentColumns = ["jobId"], childColumns = ["jobId"],
        onDelete = ForeignKey.RESTRICT)])
internal data class LibraryFavoriteOutcomeRow(val jobId: String, val gameId: ByteArray, val payload: ByteArray)

@Entity(tableName = "library_favorite_receipt", foreignKeys = [
    ForeignKey(entity = LibraryFavoriteJobRow::class, parentColumns = ["jobId"], childColumns = ["jobId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index("jobId")])
internal data class LibraryFavoriteReceiptRow(@PrimaryKey val operationId: String, val jobId: String,
    val requestIdentity: String, val resultRevision: Long, val storeRevision: Long)

/** Only the copied-generation migration route; no old entity or durable choice is rewritten. */
internal object SchemaSixtyOneToSixtyTwo : Migration(61, 62) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_favorite_job (jobId TEXT NOT NULL,captureId TEXT NOT NULL," +
            "snapshotId TEXT NOT NULL,generation TEXT NOT NULL,startIdentity TEXT NOT NULL,revision INTEGER NOT NULL," +
            "state TEXT NOT NULL,expectedCount INTEGER NOT NULL,processedCount INTEGER NOT NULL,addedCount INTEGER NOT NULL," +
            "alreadyCount INTEGER NOT NULL,missingCount INTEGER NOT NULL,conflictCount INTEGER NOT NULL," +
            "undoProcessedCount INTEGER NOT NULL,undoneCount INTEGER NOT NULL,undoMissingCount INTEGER NOT NULL," +
            "undoConflictCount INTEGER NOT NULL,afterGameId TEXT,undoAfterGameId TEXT,executionId TEXT,undoOperationId TEXT," +
            "undoOwnerId TEXT,createdAtMillis INTEGER NOT NULL,reservedBytes INTEGER NOT NULL,PRIMARY KEY(jobId)," +
            "FOREIGN KEY(captureId) REFERENCES library_capture_job(operationId) ON UPDATE NO ACTION ON DELETE RESTRICT," +
            "FOREIGN KEY(undoOwnerId) REFERENCES undo_operation(operationId) ON UPDATE NO ACTION ON DELETE SET NULL)")
        connection.execSQL("CREATE INDEX index_library_favorite_job_captureId ON library_favorite_job(captureId)")
        connection.execSQL("CREATE INDEX index_library_favorite_job_undoOwnerId ON library_favorite_job(undoOwnerId)")
        connection.execSQL("CREATE TABLE library_favorite_outcome (jobId TEXT NOT NULL,gameId BLOB NOT NULL,payload BLOB NOT NULL," +
            "PRIMARY KEY(jobId,gameId),FOREIGN KEY(jobId) REFERENCES library_favorite_job(jobId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE library_favorite_receipt (operationId TEXT NOT NULL,jobId TEXT NOT NULL," +
            "requestIdentity TEXT NOT NULL,resultRevision INTEGER NOT NULL,storeRevision INTEGER NOT NULL," +
            "PRIMARY KEY(operationId),FOREIGN KEY(jobId) REFERENCES library_favorite_job(jobId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_favorite_receipt_jobId ON library_favorite_receipt(jobId)")
    }
}
