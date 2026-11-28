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

internal object SchemaSixtyFourToSixtyFive : Migration(64, 65) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE unified_library_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE unified_library_build (indexId TEXT NOT NULL, ownerGeneration TEXT NOT NULL, sourceEpoch INTEGER NOT NULL, sourceStoreRevision INTEGER NOT NULL, sourceBrowseId TEXT, sourceBrowseHeadRevision INTEGER, sourceBrowseClock INTEGER NOT NULL, sourceMembershipRevision INTEGER NOT NULL, localeTag TEXT NOT NULL, sortVersion TEXT NOT NULL, normalizerVersion INTEGER NOT NULL, phase TEXT NOT NULL, activeSlot INTEGER, afterGameId TEXT, buildRevision INTEGER NOT NULL, outputRevision INTEGER NOT NULL, gameCount INTEGER NOT NULL, localCount INTEGER NOT NULL, providerOnlyCount INTEGER NOT NULL, providerKindCount INTEGER NOT NULL, PRIMARY KEY(indexId))")
        connection.execSQL("CREATE UNIQUE INDEX index_unified_library_build_activeSlot ON unified_library_build(activeSlot)")
        connection.execSQL("CREATE TABLE unified_library_entry (indexId TEXT NOT NULL, gameId TEXT NOT NULL, identityLinkRevision INTEGER NOT NULL, origin TEXT NOT NULL, originBuildId TEXT, sourceGenerationId TEXT, sourceDocumentId TEXT, firstSeenMillis INTEGER, providerKindCount INTEGER NOT NULL, platformId TEXT, classification TEXT NOT NULL, unavailable INTEGER, displayTitle TEXT, titleOrigin TEXT NOT NULL, normalizedTitle TEXT, alphaGroup TEXT, unknownOrder INTEGER NOT NULL, sortKey BLOB, PRIMARY KEY(indexId,gameId), FOREIGN KEY(indexId) REFERENCES unified_library_build(indexId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(originBuildId,gameId) REFERENCES library_projection_entry(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(sourceGenerationId,sourceDocumentId) REFERENCES scan_observation(generationId,documentId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_gameId ON unified_library_entry(gameId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_originBuildId_gameId ON unified_library_entry(originBuildId,gameId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_sourceGenerationId_sourceDocumentId ON unified_library_entry(sourceGenerationId,sourceDocumentId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_indexId_unknownOrder_sortKey_gameId ON unified_library_entry(indexId,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_indexId_alphaGroup_unknownOrder_sortKey_gameId ON unified_library_entry(indexId,alphaGroup,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_indexId_platformId_unknownOrder_sortKey_gameId ON unified_library_entry(indexId,platformId,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE INDEX index_unified_library_entry_indexId_platformId_alphaGroup_unknownOrder_sortKey_gameId ON unified_library_entry(indexId,platformId,alphaGroup,unknownOrder,sortKey,gameId)")
        connection.execSQL("CREATE TABLE unified_library_kind (indexId TEXT NOT NULL, gameId TEXT NOT NULL, kind TEXT NOT NULL, PRIMARY KEY(indexId,gameId,kind), FOREIGN KEY(indexId,gameId) REFERENCES unified_library_entry(indexId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_unified_library_kind_indexId_kind_gameId ON unified_library_kind(indexId,kind,gameId)")
        connection.execSQL("CREATE TABLE unified_library_head (scopeKind TEXT NOT NULL, indexId TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(scopeKind), FOREIGN KEY(indexId) REFERENCES unified_library_build(indexId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_unified_library_head_indexId ON unified_library_head(indexId)")
        UnifiedLibraryEpoch.install(connection)
    }
}
