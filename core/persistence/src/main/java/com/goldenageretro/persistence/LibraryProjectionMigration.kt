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

/** Empty derived output storage; no old row, source-clock value or fingerprint scope changes. */
internal object SchemaThirtySevenToThirtyEight : Migration(37, 38) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_projection_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE library_projection_build (buildId TEXT NOT NULL, ownerGeneration TEXT NOT NULL, actionId TEXT NOT NULL, preparationAttemptId TEXT NOT NULL, actionRevision INTEGER NOT NULL, registryRevision INTEGER NOT NULL, nextScanSequence INTEGER NOT NULL, sourceEvidenceRevision INTEGER NOT NULL, preparationRevision INTEGER NOT NULL, priorBuildId TEXT, priorHeadRevision INTEGER NOT NULL, buildRevision INTEGER NOT NULL, outputRevision INTEGER NOT NULL, phase TEXT NOT NULL, activeSlot INTEGER, afterRootId TEXT, afterDocumentId TEXT, afterGameId TEXT, currentGameId TEXT, afterOrdinal INTEGER, rootCount INTEGER NOT NULL, inputCount INTEGER NOT NULL, entryCount INTEGER NOT NULL, coverageCount INTEGER NOT NULL, reviewCount INTEGER NOT NULL, processedCount INTEGER NOT NULL, completeScope INTEGER NOT NULL, PRIMARY KEY(buildId), FOREIGN KEY(actionId) REFERENCES scan_action(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(priorBuildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_build_actionId ON library_projection_build(actionId)")
        connection.execSQL("CREATE INDEX index_library_projection_build_priorBuildId ON library_projection_build(priorBuildId)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_projection_build_activeSlot ON library_projection_build(activeSlot)")
        connection.execSQL("CREATE TABLE library_projection_root (buildId TEXT NOT NULL, rootId TEXT NOT NULL, generationId TEXT, availabilityRevision INTEGER NOT NULL, receiptRevision INTEGER, availability TEXT NOT NULL, disposition TEXT NOT NULL, PRIMARY KEY(buildId,rootId), FOREIGN KEY(buildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_root_rootId ON library_projection_root(rootId)")
        connection.execSQL("CREATE INDEX index_library_projection_root_generationId ON library_projection_root(generationId)")
        connection.execSQL("CREATE TABLE library_projection_input (buildId TEXT NOT NULL, rootId TEXT NOT NULL, documentId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, kind TEXT NOT NULL, reason TEXT, gameId TEXT, ownerRootId TEXT, PRIMARY KEY(buildId,rootId,documentId), FOREIGN KEY(buildId,rootId) REFERENCES library_projection_root(buildId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId,documentId) REFERENCES scan_observation(generationId,documentId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(buildId,ownerRootId) REFERENCES library_projection_root(buildId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_input_generationId_documentId ON library_projection_input(generationId,documentId)")
        connection.execSQL("CREATE INDEX index_library_projection_input_gameId ON library_projection_input(gameId)")
        connection.execSQL("CREATE INDEX index_library_projection_input_buildId_ownerRootId ON library_projection_input(buildId,ownerRootId)")
        connection.execSQL("CREATE TABLE library_projection_entry (buildId TEXT NOT NULL, gameId TEXT NOT NULL, rootId TEXT NOT NULL, documentId TEXT NOT NULL, generationId TEXT NOT NULL, candidateGameId TEXT, disposition TEXT NOT NULL, classification TEXT NOT NULL, platformId TEXT, mappingId TEXT, mappingRevision INTEGER, unavailable INTEGER NOT NULL, reason TEXT, PRIMARY KEY(buildId,gameId), FOREIGN KEY(buildId,rootId,documentId) REFERENCES library_projection_input(buildId,rootId,documentId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(candidateGameId) REFERENCES reconciliation_outcome(candidateGameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(platformId) REFERENCES platform(platformId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_buildId_rootId_documentId ON library_projection_entry(buildId,rootId,documentId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_gameId ON library_projection_entry(gameId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_candidateGameId ON library_projection_entry(candidateGameId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_generationId ON library_projection_entry(generationId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_platformId ON library_projection_entry(platformId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_buildId_disposition_gameId ON library_projection_entry(buildId,disposition,gameId)")
        connection.execSQL("CREATE INDEX index_library_projection_entry_buildId_platformId_gameId ON library_projection_entry(buildId,platformId,gameId)")
        connection.execSQL("CREATE TABLE library_projection_coverage (buildId TEXT NOT NULL, parentGameId TEXT NOT NULL, ordinal INTEGER NOT NULL, documentId TEXT NOT NULL, targetGameId TEXT, childCandidateGameId TEXT, role TEXT NOT NULL, qualified INTEGER NOT NULL, PRIMARY KEY(buildId,parentGameId,ordinal), FOREIGN KEY(buildId,parentGameId) REFERENCES library_projection_entry(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(buildId,targetGameId) REFERENCES library_projection_entry(buildId,gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(childCandidateGameId) REFERENCES reconciliation_outcome(candidateGameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_coverage_buildId_targetGameId_qualified_parentGameId ON library_projection_coverage(buildId,targetGameId,qualified,parentGameId)")
        connection.execSQL("CREATE INDEX index_library_projection_coverage_childCandidateGameId ON library_projection_coverage(childCandidateGameId)")
        connection.execSQL("CREATE TABLE library_projection_count (buildId TEXT NOT NULL, scopeKind TEXT NOT NULL, scopeId TEXT NOT NULL, entryCount INTEGER NOT NULL, unavailableCount INTEGER NOT NULL, unclassifiedCount INTEGER NOT NULL, reviewObservationCount INTEGER NOT NULL, PRIMARY KEY(buildId,scopeKind,scopeId), FOREIGN KEY(buildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE library_projection_head (sourceKind TEXT NOT NULL, buildId TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(sourceKind), FOREIGN KEY(buildId) REFERENCES library_projection_build(buildId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_projection_head_buildId ON library_projection_head(buildId)")
        LibraryProjectionEpoch.install(connection,38)
    }
}
