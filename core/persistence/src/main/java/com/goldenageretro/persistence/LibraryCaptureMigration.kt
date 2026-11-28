/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** Copied-generation schema61 adds immutable capture records; no previous table or user state is changed. */
internal object SchemaSixtyToSixtyOne : Migration(60, 61) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_capture_job (operationId TEXT NOT NULL,snapshotId TEXT NOT NULL," +
            "generation TEXT NOT NULL,epoch INTEGER NOT NULL,contextId TEXT NOT NULL,specification TEXT NOT NULL," +
            "requestIdentity TEXT NOT NULL,digest TEXT NOT NULL,state TEXT NOT NULL,expectedCount INTEGER NOT NULL," +
            "reservedBytes INTEGER NOT NULL,capturedCount INTEGER NOT NULL,visitedCount INTEGER NOT NULL," +
            "afterGameId TEXT,createdAtMillis INTEGER NOT NULL,failure TEXT,PRIMARY KEY(operationId))")
        connection.execSQL("CREATE UNIQUE INDEX index_library_capture_job_snapshotId ON library_capture_job(snapshotId)")
        connection.execSQL("CREATE TABLE library_capture_target (operationId TEXT NOT NULL,gameId TEXT NOT NULL," +
            "identityLinkRevision INTEGER NOT NULL,eligibleAtCapture INTEGER NOT NULL,favoriteAtCapture INTEGER," +
            "favoriteRevision INTEGER NOT NULL,PRIMARY KEY(operationId,gameId),FOREIGN KEY(operationId) " +
            "REFERENCES library_capture_job(operationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}
