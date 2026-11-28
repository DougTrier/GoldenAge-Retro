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

/** Used only on a preserved/staged copy by DatabaseGenerations, never on the active source. */
internal object SchemaOneToTwo : Migration(1, 2) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS undo_operation (operationId TEXT NOT NULL, commitRevision INTEGER NOT NULL, createdAtMillis INTEGER NOT NULL, encodedBytes INTEGER NOT NULL, protectedRecovery INTEGER NOT NULL, PRIMARY KEY(operationId))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS undo_field (operationId TEXT NOT NULL, fieldKey TEXT NOT NULL, scope TEXT NOT NULL, type TEXT NOT NULL, beforeValue TEXT, beforeRevision INTEGER NOT NULL, afterRevision INTEGER NOT NULL, PRIMARY KEY(operationId, fieldKey, scope), FOREIGN KEY(operationId) REFERENCES undo_operation(operationId) ON UPDATE NO ACTION ON DELETE CASCADE)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_undo_field_operationId ON undo_field(operationId)")
    }
}

internal object SchemaTwoToThree : Migration(2, 3) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS managed_asset (assetId TEXT NOT NULL, sha256 TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(assetId))")
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_managed_asset_sha256 ON managed_asset(sha256)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS asset_import (operationId TEXT NOT NULL, generation TEXT NOT NULL, maxBytes INTEGER NOT NULL, phase TEXT NOT NULL, sha256 TEXT, bytes INTEGER, assetId TEXT, PRIMARY KEY(operationId), FOREIGN KEY(assetId) REFERENCES managed_asset(assetId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_asset_import_assetId ON asset_import(assetId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS asset_reference (ownerKind TEXT NOT NULL, ownerId TEXT NOT NULL, slot TEXT NOT NULL, assetId TEXT NOT NULL, PRIMARY KEY(ownerKind, ownerId, slot), FOREIGN KEY(assetId) REFERENCES managed_asset(assetId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_asset_reference_assetId ON asset_reference(assetId)")
    }
}

internal object SchemaThreeToFour : Migration(3, 4) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE asset_import ADD COLUMN epoch INTEGER NOT NULL DEFAULT 1")
        connection.execSQL("UPDATE asset_import SET epoch = COALESCE((SELECT epoch FROM store_meta WHERE id = 1), 1)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_asset_import_phase_operationId ON asset_import(phase, operationId)")
    }
}

/** Version the Discarding/Discarded value protocol so older binaries refuse it. */
internal object SchemaFourToFive : Migration(4, 5) {
    override fun migrate(connection: SQLiteConnection) = Unit
}

internal object SchemaFiveToSix : Migration(5, 6) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS preset (presetId TEXT NOT NULL, name TEXT NOT NULL, revision INTEGER NOT NULL, currentSnapshot TEXT NOT NULL, previousSnapshot TEXT, PRIMARY KEY(presetId))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS preset_snapshot (snapshotId TEXT NOT NULL, presetId TEXT NOT NULL, capturedRevision INTEGER NOT NULL, PRIMARY KEY(snapshotId), FOREIGN KEY(presetId) REFERENCES preset(presetId) ON UPDATE NO ACTION ON DELETE CASCADE)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_preset_snapshot_presetId ON preset_snapshot(presetId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS preset_field (snapshotId TEXT NOT NULL, fieldKey TEXT NOT NULL, type TEXT NOT NULL, value TEXT, sourceRevision INTEGER NOT NULL, PRIMARY KEY(snapshotId, fieldKey), FOREIGN KEY(snapshotId) REFERENCES preset_snapshot(snapshotId) ON UPDATE NO ACTION ON DELETE CASCADE)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_preset_field_snapshotId ON preset_field(snapshotId)")
    }
}

internal object SchemaSixToSeven : Migration(6, 7) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS editor_draft (draftId TEXT NOT NULL, workspaceId TEXT NOT NULL, kind TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(draftId))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS editor_draft_field (draftId TEXT NOT NULL, fieldKey TEXT NOT NULL, type TEXT NOT NULL, baseRevision INTEGER NOT NULL, raw TEXT, problem TEXT, value TEXT, PRIMARY KEY(draftId, fieldKey), FOREIGN KEY(draftId) REFERENCES editor_draft(draftId) ON UPDATE NO ACTION ON DELETE CASCADE)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_editor_draft_field_draftId ON editor_draft_field(draftId)")
    }
}

internal object SchemaSevenToEight : Migration(7, 8) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS navigation_meta (id INTEGER NOT NULL, revision INTEGER NOT NULL, epoch INTEGER NOT NULL, retiredThrough INTEGER NOT NULL, receiptCount INTEGER NOT NULL, receiptBytes INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS navigation_checkpoint (workspaceId TEXT NOT NULL, surface TEXT NOT NULL, kind TEXT NOT NULL, revision INTEGER NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(workspaceId, surface, kind))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS navigation_receipt (operationId TEXT NOT NULL, digest TEXT NOT NULL, epoch INTEGER NOT NULL, revision INTEGER NOT NULL, encodedBytes INTEGER NOT NULL, PRIMARY KEY(operationId))")
    }
}

internal object SchemaEightToNine : Migration(8, 9) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS provider_meta (id INTEGER NOT NULL, revision INTEGER NOT NULL, epoch INTEGER NOT NULL, retiredThrough INTEGER NOT NULL, receiptCount INTEGER NOT NULL, receiptBytes INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS provider_connection (providerId TEXT NOT NULL, revision INTEGER NOT NULL, configuration BLOB NOT NULL, vaultId TEXT, secretGeneration TEXT, secretRevision INTEGER, referenceStoreGeneration TEXT, referenceOperation TEXT, referenceRevision INTEGER, PRIMARY KEY(providerId))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS provider_receipt (operationId TEXT NOT NULL, digest TEXT NOT NULL, epoch INTEGER NOT NULL, revision INTEGER NOT NULL, encodedBytes INTEGER NOT NULL, PRIMARY KEY(operationId))")
    }
}

/** Preserve legacy proof verbatim; missing CAS expectation never becomes activation authority. */
internal object SchemaNineToTen : Migration(9, 10) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE provider_connection ADD COLUMN referenceExpectedRevision INTEGER")
    }
}

/** Offline identity substrate only; discovery grants, document locators and projections have later owners. */
internal object SchemaTenToEleven : Migration(10, 11) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS platform (platformId TEXT NOT NULL, registryVersion INTEGER NOT NULL, PRIMARY KEY(platformId))")
        connection.execSQL("CREATE TABLE IF NOT EXISTS library_root (rootId TEXT NOT NULL, desiredPlatformId TEXT, PRIMARY KEY(rootId))")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_library_root_desiredPlatformId ON library_root(desiredPlatformId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS game_identity (gameId TEXT NOT NULL, kind TEXT NOT NULL, canonicalGameId TEXT, linkRevision INTEGER NOT NULL, tombstoned INTEGER NOT NULL, PRIMARY KEY(gameId))")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_game_identity_canonicalGameId ON game_identity(canonicalGameId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS content_set (setId TEXT NOT NULL, gameId TEXT NOT NULL, rootId TEXT NOT NULL, relationshipVersion INTEGER NOT NULL, PRIMARY KEY(setId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_content_set_gameId ON content_set(gameId)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_content_set_rootId ON content_set(rootId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS content_member (setId TEXT NOT NULL, ordinal INTEGER NOT NULL, role TEXT NOT NULL, documentIdentity TEXT NOT NULL, relativeLocator TEXT, evidenceHash TEXT, PRIMARY KEY(setId, ordinal), FOREIGN KEY(setId) REFERENCES content_set(setId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_content_member_documentIdentity ON content_member(documentIdentity)")
    }
}

/** Retain roots when grant access changes; no state denotes deletion or an empty scan. */
internal object SchemaElevenToTwelve : Migration(11, 12) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE library_root ADD COLUMN grantUri TEXT")
        connection.execSQL("ALTER TABLE library_root ADD COLUMN availability TEXT NOT NULL DEFAULT 'unavailable'")
        connection.execSQL("ALTER TABLE library_root ADD COLUMN availabilityRevision INTEGER NOT NULL DEFAULT 0")
    }
}

/** Scanner staging is migration-owned and cannot imply a published/empty library. */
internal object SchemaTwelveToThirteen : Migration(12, 13) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE library_root ADD COLUMN androidProfile TEXT")
        connection.execSQL("ALTER TABLE library_root ADD COLUMN providerAuthority TEXT")
        connection.execSQL("ALTER TABLE library_root ADD COLUMN treeDocumentId TEXT")
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_generation (generationId TEXT NOT NULL, rootId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, state TEXT NOT NULL, attempt INTEGER NOT NULL, PRIMARY KEY(generationId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_scan_generation_rootId_state ON scan_generation(rootId, state)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_frontier (generationId TEXT NOT NULL, documentId TEXT NOT NULL, parentDocumentId TEXT, depth INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(generationId, documentId), FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_scan_frontier_generationId_state ON scan_frontier(generationId, state)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_observation (generationId TEXT NOT NULL, documentId TEXT NOT NULL, parentDocumentId TEXT, mimeType TEXT, displayName TEXT, sizeBytes INTEGER, lastModifiedMillis INTEGER, flags INTEGER, PRIMARY KEY(generationId, documentId), FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_scan_observation_generationId_parentDocumentId ON scan_observation(generationId, parentDocumentId)")
    }
}

/** Leases fence stale directory callbacks; captured roots make old staging non-resumable rather than retargetable. */
internal object SchemaThirteenToFourteen : Migration(13, 14) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN rootGrantUri TEXT")
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN rootAndroidProfile TEXT")
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN rootProviderAuthority TEXT")
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN rootTreeDocumentId TEXT")
        connection.execSQL("ALTER TABLE scan_frontier ADD COLUMN leaseToken TEXT")
    }
}

/** A retry checkpoint records no live provider authority and starts empty on upgrade. */
internal object SchemaFourteenToFifteen : Migration(14, 15) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_admission_meta (id INTEGER NOT NULL, nextSequence INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("INSERT OR IGNORE INTO scan_admission_meta(id, nextSequence) VALUES (1, 1)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_admission_checkpoint (rootId TEXT NOT NULL, generationId TEXT NOT NULL, sequence INTEGER NOT NULL, checkpointRevision INTEGER NOT NULL, attemptsStarted INTEGER NOT NULL, retryDelayMillis INTEGER NOT NULL, phase TEXT NOT NULL, terminalReason TEXT, PRIMARY KEY(rootId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_scan_admission_checkpoint_generationId ON scan_admission_checkpoint(generationId)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_scan_admission_checkpoint_phase_sequence ON scan_admission_checkpoint(phase, sequence)")
    }
}

/** Cleanup is resumable/fenced; old rows remain staging until an explicit recovery begins. */
internal object SchemaFifteenToSixteen : Migration(15, 16) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN cleanupRevision INTEGER NOT NULL DEFAULT 0")
        connection.execSQL("ALTER TABLE scan_generation ADD COLUMN cleanupCursor TEXT")
    }
}

/** A root receipt points only at already-complete staging evidence; it carries no content projection. */
internal object SchemaSixteenToSeventeen : Migration(16, 17) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_publication_receipt (rootId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, PRIMARY KEY(rootId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_scan_publication_receipt_generationId ON scan_publication_receipt(generationId)")
    }
}

/** Root relationship proofs retain opaque identity/revision provenance and never represent content ownership alone. */
internal object SchemaSeventeenToEighteen : Migration(17, 18) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS root_scope_relation (firstRootId TEXT NOT NULL, secondRootId TEXT NOT NULL, firstAvailabilityRevision INTEGER NOT NULL, secondAvailabilityRevision INTEGER NOT NULL, firstAndroidProfile TEXT, secondAndroidProfile TEXT, firstProviderAuthority TEXT, secondProviderAuthority TEXT, firstTreeDocumentId TEXT, secondTreeDocumentId TEXT, relation TEXT NOT NULL, proofKind TEXT NOT NULL, proofRevision INTEGER NOT NULL, PRIMARY KEY(firstRootId, secondRootId))")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_root_scope_relation_secondRootId ON root_scope_relation(secondRootId)")
    }
}

/** Provenance admits no content projection and preserves each root's exact evidence revision. */
internal object SchemaEighteenToNineteen : Migration(18, 19) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS root_reconciliation_provenance (rootId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, planDigest TEXT NOT NULL, provenanceRevision INTEGER NOT NULL, PRIMARY KEY(rootId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_root_reconciliation_provenance_generationId ON root_reconciliation_provenance(generationId)")
    }
}

/** Bounded current-receipt document discovery uses this index; it does not project content. */
internal object SchemaNineteenToTwenty : Migration(19, 20) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_scan_observation_documentId_generationId ON scan_observation(documentId, generationId)")
    }
}

/** Retains exact reconciliation evidence only; it cannot project a library result. */
internal object SchemaTwentyToTwentyOne : Migration(20, 21) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS reconciliation_outcome (candidateGameId TEXT NOT NULL, rootId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, provenanceRevision INTEGER NOT NULL, planDigest TEXT NOT NULL, assemblyFingerprint TEXT NOT NULL, outcomeKind TEXT NOT NULL, outcomeRevision INTEGER NOT NULL, PRIMARY KEY(candidateGameId), FOREIGN KEY(candidateGameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_reconciliation_outcome_rootId_outcomeRevision ON reconciliation_outcome(rootId, outcomeRevision)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_reconciliation_outcome_generationId_candidateGameId ON reconciliation_outcome(generationId, candidateGameId)")
    }
}

/** Retains bounded classification evidence history only; it has no assignment or projection authority. */
internal object SchemaTwentyOneToTwentyTwo : Migration(21, 22) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS classification_proposal (proposalId TEXT NOT NULL, candidateGameId TEXT NOT NULL, outcomeRevision INTEGER NOT NULL, outcomeFingerprint TEXT NOT NULL, sourceKind TEXT NOT NULL, sourceVersion TEXT NOT NULL, evidenceDigest TEXT NOT NULL, variantScope TEXT, mappingScope TEXT NOT NULL, expectedMappingRevision INTEGER, outcomeKind TEXT NOT NULL, selectedPlatformId TEXT, proposalRevision INTEGER NOT NULL, PRIMARY KEY(proposalId), FOREIGN KEY(candidateGameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_proposal_candidateGameId_outcomeRevision_proposalRevision ON classification_proposal(candidateGameId, outcomeRevision, proposalRevision)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_proposal_outcomeKind_proposalRevision ON classification_proposal(outcomeKind, proposalRevision)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS classification_proposal_candidate (proposalId TEXT NOT NULL, ordinal INTEGER NOT NULL, platformId TEXT NOT NULL, PRIMARY KEY(proposalId, ordinal), FOREIGN KEY(proposalId) REFERENCES classification_proposal(proposalId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}

/** Retains manual mapping scope and append-only revision evidence only; it has no assignment authority. */
internal object SchemaTwentyTwoToTwentyThree : Migration(22, 23) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS manual_mapping (mappingId TEXT NOT NULL, sourceRootId TEXT NOT NULL, scopeKind TEXT NOT NULL, scopeTargetDigest TEXT NOT NULL, contentSetId TEXT, ancestorDocumentId TEXT, origin TEXT NOT NULL, PRIMARY KEY(mappingId), FOREIGN KEY(sourceRootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(contentSetId) REFERENCES content_set(setId) ON UPDATE NO ACTION ON DELETE RESTRICT, CHECK ((scopeKind='ContentSet' AND contentSetId IS NOT NULL AND ancestorDocumentId IS NULL) OR (scopeKind='Ancestor' AND contentSetId IS NULL AND ancestorDocumentId IS NOT NULL) OR (scopeKind='Root' AND contentSetId IS NULL AND ancestorDocumentId IS NULL)), CHECK(origin='User'))")
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_manual_mapping_sourceRootId_scopeKind_scopeTargetDigest ON manual_mapping(sourceRootId, scopeKind, scopeTargetDigest)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_manual_mapping_contentSetId ON manual_mapping(contentSetId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS manual_mapping_revision (mappingId TEXT NOT NULL, mappingRevision INTEGER NOT NULL, operationId TEXT NOT NULL, operationDigest TEXT NOT NULL, selectedPlatformId TEXT, cleared INTEGER NOT NULL, PRIMARY KEY(mappingId, mappingRevision), FOREIGN KEY(mappingId) REFERENCES manual_mapping(mappingId) ON UPDATE NO ACTION ON DELETE RESTRICT, CHECK ((cleared=0 AND selectedPlatformId IS NOT NULL) OR (cleared=1 AND selectedPlatformId IS NULL)))")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_manual_mapping_revision_mappingId_mappingRevision ON manual_mapping_revision(mappingId, mappingRevision)")
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_manual_mapping_revision_operationId ON manual_mapping_revision(operationId)")
    }
}

/** Adds the immutable mapping identity needed to revalidate explicit mapping evidence. */
internal object SchemaTwentyThreeToTwentyFour : Migration(23, 24) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE classification_proposal ADD COLUMN mappingId TEXT")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_proposal_mappingId_expectedMappingRevision ON classification_proposal(mappingId, expectedMappingRevision)")
    }
}

/** Retains two-sided conflict diagnostics only; it cannot select a platform or mutate mapping state. */
internal object SchemaTwentyFourToTwentyFive : Migration(24, 25) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS classification_conflict (conflictId TEXT NOT NULL, candidateGameId TEXT NOT NULL, outcomeRevision INTEGER NOT NULL, outcomeFingerprint TEXT NOT NULL, reason TEXT NOT NULL, mappingId TEXT, mappingScope TEXT, mappingRevision INTEGER, firstSourceKind TEXT NOT NULL, firstSourceVersion TEXT NOT NULL, firstEvidenceDigest TEXT NOT NULL, secondSourceKind TEXT NOT NULL, secondSourceVersion TEXT NOT NULL, secondEvidenceDigest TEXT NOT NULL, conflictRevision INTEGER NOT NULL, PRIMARY KEY(conflictId), FOREIGN KEY(candidateGameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(mappingId) REFERENCES manual_mapping(mappingId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_conflict_candidateGameId_outcomeRevision_conflictRevision ON classification_conflict(candidateGameId, outcomeRevision, conflictRevision)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_conflict_reason_conflictRevision ON classification_conflict(reason, conflictRevision)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_classification_conflict_mappingId ON classification_conflict(mappingId)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS classification_conflict_candidate (conflictId TEXT NOT NULL, side TEXT NOT NULL, ordinal INTEGER NOT NULL, platformId TEXT NOT NULL, PRIMARY KEY(conflictId, side, ordinal), FOREIGN KEY(conflictId) REFERENCES classification_conflict(conflictId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}

/** Adds immutable relationship-track evidence only; existing relationship rows remain unchanged. */
internal object SchemaTwentyFiveToTwentySix : Migration(25, 26) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS content_track (setId TEXT NOT NULL, ordinal INTEGER NOT NULL, memberOrdinal INTEGER NOT NULL, trackNumber INTEGER NOT NULL, mode TEXT NOT NULL, indexFrames INTEGER NOT NULL, evidenceHash TEXT NOT NULL, PRIMARY KEY(setId, ordinal), FOREIGN KEY(setId) REFERENCES content_set(setId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(setId, memberOrdinal) REFERENCES content_member(setId, ordinal) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS index_content_track_setId_memberOrdinal ON content_track(setId, memberOrdinal)")
    }
}

/** Retains scan evidence only; legacy overflow state remains readable but cannot nominate a descriptor. */
internal object SchemaTwentySixToTwentySeven : Migration(26, 27) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_descriptor_observation (generationId TEXT NOT NULL, documentId TEXT NOT NULL, evidenceDigest TEXT NOT NULL, grammar TEXT NOT NULL, PRIMARY KEY(generationId, documentId), FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE IF NOT EXISTS scan_descriptor_observation_state (generationId TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY(generationId), FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT, CHECK(state IN ('available', 'overflowed')))")
    }
}

/** Backfills only derived comparison keys on the preserved migration copy, with bounded resident pages. */
internal class SchemaTwentySevenToTwentyEight(private val checkpoint: () -> Unit = {}) : Migration(27, 28) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE scan_observation ADD COLUMN referenceNameKey TEXT")
        connection.execSQL("ALTER TABLE scan_observation ADD COLUMN referenceKeyVersion TEXT NOT NULL DEFAULT ''")
        var afterRowId: Long? = null
        while (true) {
            checkpoint()
            val predicate = if (afterRowId == null) "" else " WHERE rowid>?"
            val page = connection.prepare("SELECT rowid, displayName FROM scan_observation$predicate ORDER BY rowid LIMIT 200").use {
                afterRowId?.let { rowId -> it.bindLong(1, rowId) }
                buildList { while (it.step()) add(it.getLong(0) to if (it.isNull(1)) null else it.getText(1)) }
            }
            if (page.isEmpty()) break
            connection.prepare("UPDATE scan_observation SET referenceNameKey=?, referenceKeyVersion=? WHERE rowid=?").use { update ->
                for ((rowId, name) in page) {
                    val key = ReferenceNameKeys.key(name)
                    if (key == null) update.bindNull(1) else update.bindText(1, key)
                    update.bindText(2, ReferenceNameKeys.version)
                    update.bindLong(3, rowId)
                    update.step()
                    update.reset()
                }
            }
            afterRowId = page.last().first
        }
        checkpoint()
        connection.execSQL("CREATE INDEX index_scan_observation_generationId_parentDocumentId_referenceNameKey_documentId ON scan_observation(generationId, parentDocumentId, referenceNameKey, documentId)")
        connection.execSQL("CREATE INDEX index_scan_observation_generationId_referenceKeyVersion ON scan_observation(generationId, referenceKeyVersion)")
    }
}


/** Additive plan scopes preserve legacy root provenance and every existing immutable outcome. */
internal object SchemaTwentyEightToTwentyNine : Migration(28, 29) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE descriptor_reconciliation_provenance (rootId TEXT NOT NULL, descriptorDocumentId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, planDigest TEXT NOT NULL, provenanceRevision INTEGER NOT NULL, PRIMARY KEY(rootId, descriptorDocumentId), FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_descriptor_reconciliation_provenance_generationId ON descriptor_reconciliation_provenance(generationId)")
        connection.execSQL("ALTER TABLE reconciliation_outcome ADD COLUMN provenanceDescriptorDocumentId TEXT")
    }
}


/** Introduces empty action journals and an epoch fence without changing existing root/source rows. */
internal object SchemaTwentyNineToThirty : Migration(29, 30) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_root_registry (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        connection.execSQL("CREATE TABLE scan_action (actionId TEXT NOT NULL, registryRevision INTEGER NOT NULL, phase TEXT NOT NULL, afterRootId TEXT, actionRevision INTEGER NOT NULL, activeSlot INTEGER, PRIMARY KEY(actionId))")
        connection.execSQL("CREATE UNIQUE INDEX index_scan_action_activeSlot ON scan_action(activeSlot)")
        connection.execSQL("CREATE TABLE scan_action_root (actionId TEXT NOT NULL, rootId TEXT NOT NULL, availabilityRevision INTEGER NOT NULL, availability TEXT NOT NULL, phase TEXT NOT NULL, requestedGenerationId TEXT, receiptRevision INTEGER, PRIMARY KEY(actionId,rootId), FOREIGN KEY(actionId) REFERENCES scan_action(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_scan_action_root_rootId ON scan_action_root(rootId)")
        connection.execSQL("CREATE INDEX index_scan_action_root_actionId_phase_rootId ON scan_action_root(actionId,phase,rootId)")
        RootRegistryEpoch.install(connection)
    }
}

/** Starts descriptor progress empty; never reconstructs results from old source/candidate rows. */
internal object SchemaThirtyToThirtyOne : Migration(30, 31) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE descriptor_batch_root (actionId TEXT NOT NULL, rootId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, afterDocumentId TEXT, phase TEXT NOT NULL, batchRevision INTEGER NOT NULL, PRIMARY KEY(actionId,rootId), FOREIGN KEY(actionId,rootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_descriptor_batch_root_generationId ON descriptor_batch_root(generationId)")
        connection.execSQL("CREATE TABLE descriptor_batch_item (actionId TEXT NOT NULL, rootId TEXT NOT NULL, documentId TEXT NOT NULL, observationDigest TEXT NOT NULL, grammar TEXT NOT NULL, resultKind TEXT NOT NULL, reason TEXT, candidateGameId TEXT, outcomeFingerprint TEXT, itemRevision INTEGER NOT NULL, PRIMARY KEY(actionId,rootId,documentId), FOREIGN KEY(actionId,rootId) REFERENCES descriptor_batch_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(candidateGameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_descriptor_batch_item_candidateGameId ON descriptor_batch_item(candidateGameId)")
        connection.execSQL("CREATE INDEX index_descriptor_batch_item_actionId_resultKind_rootId_documentId ON descriptor_batch_item(actionId,resultKind,rootId,documentId)")
    }
}

/** Preserve legacy outcomes explicitly; stronger observed dependencies start empty. */
internal object SchemaThirtyOneToThirtyTwo : Migration(31, 32) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE reconciliation_outcome ADD COLUMN evidenceVersion INTEGER NOT NULL DEFAULT 1")
        connection.execSQL("CREATE TABLE reconciliation_observed_scope (candidateGameId TEXT NOT NULL, actionId TEXT NOT NULL, actionRevision INTEGER NOT NULL, registryRevision INTEGER NOT NULL, nextScanSequence INTEGER NOT NULL, entryDescriptorDocumentId TEXT NOT NULL, relationshipCount INTEGER NOT NULL, rootCount INTEGER NOT NULL, descriptorCount INTEGER NOT NULL, proofCount INTEGER NOT NULL, PRIMARY KEY(candidateGameId), FOREIGN KEY(candidateGameId) REFERENCES reconciliation_outcome(candidateGameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId) REFERENCES scan_action(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_reconciliation_observed_scope_actionId ON reconciliation_observed_scope(actionId)")
        connection.execSQL("CREATE TABLE reconciliation_observed_root (candidateGameId TEXT NOT NULL, rootId TEXT NOT NULL, generationId TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, androidProfile TEXT NOT NULL, providerAuthority TEXT NOT NULL, treeDocumentId TEXT NOT NULL, PRIMARY KEY(candidateGameId,rootId), FOREIGN KEY(candidateGameId) REFERENCES reconciliation_observed_scope(candidateGameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_reconciliation_observed_root_rootId ON reconciliation_observed_root(rootId)")
        connection.execSQL("CREATE INDEX index_reconciliation_observed_root_generationId ON reconciliation_observed_root(generationId)")
        connection.execSQL("CREATE TABLE reconciliation_observed_descriptor (candidateGameId TEXT NOT NULL, rootId TEXT NOT NULL, documentId TEXT NOT NULL, observationDigest TEXT NOT NULL, grammar TEXT NOT NULL, descriptorEvidenceHash TEXT NOT NULL, relationshipFingerprint TEXT NOT NULL, PRIMARY KEY(candidateGameId,rootId,documentId), FOREIGN KEY(candidateGameId,rootId) REFERENCES reconciliation_observed_root(candidateGameId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE TABLE reconciliation_observed_proof (candidateGameId TEXT NOT NULL, firstRootId TEXT NOT NULL, secondRootId TEXT NOT NULL, relation TEXT NOT NULL, proofKind TEXT NOT NULL, proofRevision INTEGER NOT NULL, firstAvailabilityRevision INTEGER NOT NULL, secondAvailabilityRevision INTEGER NOT NULL, PRIMARY KEY(candidateGameId,firstRootId,secondRootId), FOREIGN KEY(candidateGameId,firstRootId) REFERENCES reconciliation_observed_root(candidateGameId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(candidateGameId,secondRootId) REFERENCES reconciliation_observed_root(candidateGameId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_reconciliation_observed_proof_candidateGameId_secondRootId ON reconciliation_observed_proof(candidateGameId,secondRootId)")
    }
}

/** Logical identities start unbound; historical candidates and user choices are preserved verbatim. */
internal object SchemaThirtyTwoToThirtyThree : Migration(32, 33) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE local_library_identity (androidProfile TEXT NOT NULL, providerAuthority TEXT NOT NULL, entryDocumentId TEXT NOT NULL, gameId TEXT NOT NULL, firstCandidateGameId TEXT NOT NULL, bindingRevision INTEGER NOT NULL, PRIMARY KEY(androidProfile,providerAuthority,entryDocumentId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(firstCandidateGameId) REFERENCES reconciliation_outcome(candidateGameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX index_local_library_identity_gameId ON local_library_identity(gameId)")
        connection.execSQL("CREATE INDEX index_local_library_identity_firstCandidateGameId ON local_library_identity(firstCandidateGameId)")
    }
}

internal object SchemaThirtyThreeToThirtyFour : Migration(33, 34) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE projection_evidence_epoch (id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))")
        ProjectionEvidenceEpoch.install(connection,34)
    }
}

/** Empty additive source births; old bindings, counter and trigger definitions are preserved exactly. */
internal object SchemaThirtyFourToThirtyFive : Migration(34, 35) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE local_library_source_identity (androidProfile TEXT NOT NULL, providerAuthority TEXT NOT NULL, entryDocumentId TEXT NOT NULL, gameId TEXT NOT NULL, origin BLOB NOT NULL, originDigest TEXT NOT NULL, bindingRevision INTEGER NOT NULL, PRIMARY KEY(androidProfile,providerAuthority,entryDocumentId), FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX index_local_library_source_identity_gameId ON local_library_source_identity(gameId)")
        ProjectionEvidenceEpoch.installVersion35Triggers(connection)
        LocalLibraryBindingGuards.install(connection)
    }
}


/** Empty derived preparation state; existing source/history and evidence-clock value are unchanged. */
internal object SchemaThirtyFiveToThirtySix : Migration(35, 36) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_preparation (actionId TEXT NOT NULL, attemptId TEXT NOT NULL, ownerGeneration TEXT NOT NULL, registryRevision INTEGER NOT NULL, actionRevision INTEGER NOT NULL, nextScanSequence INTEGER NOT NULL, evidenceRevision INTEGER NOT NULL, preparationRevision INTEGER NOT NULL, phase TEXT NOT NULL, afterRootId TEXT, currentRootId TEXT, currentGenerationId TEXT, currentRootAvailabilityRevision INTEGER, currentReceiptRevision INTEGER, afterDocumentId TEXT, capturedRootCount INTEGER NOT NULL, completedRootCount INTEGER NOT NULL, observationCount INTEGER NOT NULL, boundCount INTEGER NOT NULL, directoryCount INTEGER NOT NULL, unresolvedCount INTEGER NOT NULL, PRIMARY KEY(actionId), FOREIGN KEY(actionId) REFERENCES scan_action(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,currentRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(currentGenerationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_preparation_attemptId ON library_preparation(attemptId)")
        connection.execSQL("CREATE INDEX index_library_preparation_actionId_currentRootId ON library_preparation(actionId,currentRootId)")
        connection.execSQL("CREATE INDEX index_library_preparation_currentGenerationId ON library_preparation(currentGenerationId)")
        connection.execSQL("CREATE TABLE library_preparation_item (actionId TEXT NOT NULL, rootId TEXT NOT NULL, documentId TEXT NOT NULL, attemptId TEXT NOT NULL, generationId TEXT NOT NULL, kind TEXT NOT NULL, rootAvailabilityRevision INTEGER NOT NULL, receiptRevision INTEGER NOT NULL, reason TEXT, gameId TEXT, ownerRootId TEXT, PRIMARY KEY(actionId,rootId,documentId), FOREIGN KEY(actionId) REFERENCES library_preparation(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,rootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(generationId) REFERENCES scan_generation(generationId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(gameId) REFERENCES game_identity(gameId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,ownerRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_preparation_item_generationId ON library_preparation_item(generationId)")
        connection.execSQL("CREATE INDEX index_library_preparation_item_gameId ON library_preparation_item(gameId)")
        connection.execSQL("CREATE INDEX index_library_preparation_item_actionId_ownerRootId ON library_preparation_item(actionId,ownerRootId)")
        connection.execSQL("CREATE INDEX index_library_preparation_item_actionId_attemptId_rootId_documentId ON library_preparation_item(actionId,attemptId,rootId,documentId)")
        connection.execSQL("CREATE TABLE library_preparation_proof (actionId TEXT NOT NULL, firstRootId TEXT NOT NULL, secondRootId TEXT NOT NULL, attemptId TEXT NOT NULL, relation TEXT NOT NULL, proofKind TEXT NOT NULL, firstAvailabilityRevision INTEGER NOT NULL, secondAvailabilityRevision INTEGER NOT NULL, proofRevision INTEGER, PRIMARY KEY(actionId,firstRootId,secondRootId), FOREIGN KEY(actionId) REFERENCES library_preparation(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,firstRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,secondRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE INDEX index_library_preparation_proof_actionId_secondRootId ON library_preparation_proof(actionId,secondRootId)")
        connection.execSQL("CREATE INDEX index_library_preparation_proof_actionId_attemptId_firstRootId_secondRootId ON library_preparation_proof(actionId,attemptId,firstRootId,secondRootId)")
        ProjectionEvidenceEpoch.installVersion36Triggers(connection)
    }
}

/** Pending verification only; preserves all completed facts and the existing evidence-clock value. */
internal object SchemaThirtySixToThirtySeven : Migration(36, 37) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_preparation_proof_claim (actionId TEXT NOT NULL, firstRootId TEXT NOT NULL, secondRootId TEXT NOT NULL, attemptId TEXT NOT NULL, claimId TEXT NOT NULL, PRIMARY KEY(actionId,firstRootId,secondRootId), FOREIGN KEY(actionId) REFERENCES library_preparation(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,firstRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT, FOREIGN KEY(actionId,secondRootId) REFERENCES scan_action_root(actionId,rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_preparation_proof_claim_claimId ON library_preparation_proof_claim(claimId)")
        connection.execSQL("CREATE UNIQUE INDEX index_library_preparation_proof_claim_actionId_attemptId ON library_preparation_proof_claim(actionId,attemptId)")
        connection.execSQL("CREATE INDEX index_library_preparation_proof_claim_actionId_secondRootId ON library_preparation_proof_claim(actionId,secondRootId)")
        ProjectionEvidenceEpoch.installVersion37Triggers(connection)
    }
}
