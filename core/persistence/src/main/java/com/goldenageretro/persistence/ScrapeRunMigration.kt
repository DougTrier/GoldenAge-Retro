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

@Entity(tableName = "library_scrape_job", foreignKeys = [
    ForeignKey(entity = LibraryCaptureJobRow::class, parentColumns = ["operationId"], childColumns = ["captureId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index("captureId")])
internal data class ScrapeRunJobRow(@PrimaryKey val jobId: String, val captureId: String,
    val payload: ByteArray, val reservedBytes: Long)

/** Additive only, through the existing copied-generation owner; never migrate the source in place. */
internal object SchemaSeventyOneToSeventyTwo : Migration(SCRAPE_RUN_FROM, SCRAPE_RUN_TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_scrape_job (jobId TEXT NOT NULL,captureId TEXT NOT NULL," +
            "payload BLOB NOT NULL,reservedBytes INTEGER NOT NULL,PRIMARY KEY(jobId)," +
            "FOREIGN KEY(captureId) REFERENCES library_capture_job(operationId) " +
            "ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_scrape_job_captureId ON library_scrape_job(captureId)")
    }
}

private const val SCRAPE_RUN_FROM = 71
private const val SCRAPE_RUN_TO = 72

/** Appends this schema's durable owner after every pre72 fingerprint entry. */
internal fun scrapeRuns(queries: MutableMap<String, Pair<List<String>, String>>, sourceVersion: Int) {
    if (sourceVersion >= SCRAPE_RUN_TO) {
        queries["library_scrape_job"] = listOf("jobId", "captureId", "payload", "reservedBytes") to "jobId"
    }
    if (sourceVersion >= SCRAPE_ITEM_TO) {
        queries["library_scrape_item"] = listOf("jobId", "gameId", "attemptId", "ordinal", "identityLinkRevision",
            "claimRevision", "disposition", "requests", "finishOperationId") to "jobId,gameId"
    }
}
