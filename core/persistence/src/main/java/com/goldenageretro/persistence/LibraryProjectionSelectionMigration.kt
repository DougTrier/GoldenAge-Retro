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

/** Retain every format1 snapshot and both clocks; new selection storage starts empty without backfill. */
internal object SchemaThirtyEightToThirtyNine : Migration(38, 39) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE library_projection_build ADD COLUMN projectionVersion INTEGER NOT NULL DEFAULT 1")
        connection.execSQL("CREATE TABLE library_projection_selection (buildId TEXT NOT NULL, gameId TEXT NOT NULL, originBuildId TEXT NOT NULL, mode TEXT NOT NULL, reason TEXT, unavailable INTEGER NOT NULL, pending INTEGER NOT NULL, afterNeighborId TEXT, PRIMARY KEY(buildId,gameId), FOREIGN KEY(buildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(originBuildId,gameId) REFERENCES library_projection_entry(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_selection_originBuildId_gameId ON library_projection_selection(originBuildId,gameId)")
        connection.execSQL("CREATE INDEX index_library_projection_selection_buildId_pending_gameId ON library_projection_selection(buildId,pending,gameId)")
        connection.execSQL("CREATE TABLE library_projection_selected_coverage (buildId TEXT NOT NULL, parentGameId TEXT NOT NULL, ordinal INTEGER NOT NULL, originBuildId TEXT NOT NULL, targetGameId TEXT, PRIMARY KEY(buildId,parentGameId,ordinal), FOREIGN KEY(buildId,parentGameId) REFERENCES library_projection_selection(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(buildId,targetGameId) REFERENCES library_projection_selection(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(originBuildId,parentGameId,ordinal) REFERENCES library_projection_coverage(buildId,parentGameId,ordinal) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_selected_coverage_buildId_targetGameId_parentGameId_ordinal ON library_projection_selected_coverage(buildId,targetGameId,parentGameId,ordinal)")
        connection.execSQL("CREATE INDEX index_library_projection_selected_coverage_originBuildId_parentGameId_ordinal ON library_projection_selected_coverage(originBuildId,parentGameId,ordinal)")
        LibraryProjectionEpoch.installSelectionTriggers(connection)
    }
}
