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

/** Add an empty, independently published browse view; schema39 evidence and user bytes stay intact. */
internal object SchemaThirtyNineToForty : Migration(39, 40) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_browse_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE library_browse_build (browseId TEXT NOT NULL, ownerGeneration TEXT NOT NULL, sourceBuildId TEXT NOT NULL, sourceHeadRevision INTEGER NOT NULL, localeTag TEXT NOT NULL, sortVersion TEXT NOT NULL, normalizerVersion INTEGER NOT NULL, phase TEXT NOT NULL, activeSlot INTEGER, afterGameId TEXT, buildRevision INTEGER NOT NULL, outputRevision INTEGER NOT NULL, scannedCount INTEGER NOT NULL, visibleCount INTEGER NOT NULL, unavailableCount INTEGER NOT NULL, unclassifiedCount INTEGER NOT NULL, PRIMARY KEY(browseId), FOREIGN KEY(sourceBuildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_browse_build_sourceBuildId ON library_browse_build(sourceBuildId)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_browse_build_activeSlot ON library_browse_build(activeSlot)")
        connection.execSQL("CREATE TABLE library_browse_entry (browseId TEXT NOT NULL, gameId TEXT NOT NULL, originBuildId TEXT NOT NULL, sourceGenerationId TEXT NOT NULL, sourceDocumentId TEXT NOT NULL, platformId TEXT, classification TEXT NOT NULL, unavailable INTEGER NOT NULL, displayTitle TEXT, titleOrigin TEXT NOT NULL, normalizedTitle TEXT, alphaGroup TEXT, unknownOrder INTEGER NOT NULL, sortKey BLOB, PRIMARY KEY(browseId,gameId), FOREIGN KEY(browseId) REFERENCES library_browse_build(browseId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(originBuildId,gameId) REFERENCES library_projection_entry(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(sourceGenerationId,sourceDocumentId) REFERENCES scan_observation(generationId,documentId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_browse_entry_originBuildId_gameId ON library_browse_entry(originBuildId,gameId)")
        connection.execSQL("CREATE INDEX index_library_browse_entry_sourceGenerationId_sourceDocumentId ON library_browse_entry(sourceGenerationId,sourceDocumentId)")
        connection.execSQL("CREATE INDEX index_library_browse_entry_browseId_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE INDEX index_library_browse_entry_browseId_alphaGroup_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,alphaGroup,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE TABLE library_browse_head (scopeKind TEXT NOT NULL, browseId TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(scopeKind), FOREIGN KEY(browseId) REFERENCES library_browse_build(browseId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_browse_head_browseId ON library_browse_head(browseId)")
        LibraryBrowseEpoch.install(connection)
    }
}

/** Add exact-platform title and letter access paths without rebuilding any published browse rows. */
internal object SchemaFortyToFortyOne : Migration(40, 41) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE INDEX index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ON library_browse_entry(browseId,platformId,unknownOrder,sortKey,gameId,unavailable)")
        connection.execSQL("CREATE INDEX index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId ON library_browse_entry(browseId,platformId,alphaGroup,unknownOrder,sortKey,gameId)")
    }
}
