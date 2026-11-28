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
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Entity(tableName = "library_scrape_item", primaryKeys = ["jobId", "gameId"], foreignKeys = [
    ForeignKey(entity = ScrapeRunJobRow::class, parentColumns = ["jobId"], childColumns = ["jobId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["attemptId"], unique = true),
    Index(value = ["jobId", "ordinal"], unique = true), Index(value = ["finishOperationId"], unique = true)])
internal data class ScrapeRunItemRow(val jobId: String, val gameId: ByteArray, val attemptId: ByteArray,
    val ordinal: Long, val identityLinkRevision: Long, val claimRevision: Long, val disposition: Int,
    val requests: Long, val finishOperationId: ByteArray?)

/** Copied-generation additive migration; existing job payloads, reservations and choices remain exact. */
internal object SchemaSeventyTwoToSeventyThree : Migration(SCRAPE_ITEM_FROM, SCRAPE_ITEM_TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_scrape_item (jobId TEXT NOT NULL,gameId BLOB NOT NULL," +
            "attemptId BLOB NOT NULL,ordinal INTEGER NOT NULL,identityLinkRevision INTEGER NOT NULL," +
            "claimRevision INTEGER NOT NULL,disposition INTEGER NOT NULL,requests INTEGER NOT NULL," +
            "finishOperationId BLOB,PRIMARY KEY(jobId,gameId),FOREIGN KEY(jobId) " +
            "REFERENCES library_scrape_job(jobId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_scrape_item_attemptId ON library_scrape_item(attemptId)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_scrape_item_jobId_ordinal " +
            "ON library_scrape_item(jobId,ordinal)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_scrape_item_finishOperationId " +
            "ON library_scrape_item(finishOperationId)")
    }
}

private const val SCRAPE_ITEM_FROM = 72
internal const val SCRAPE_ITEM_TO = 73
