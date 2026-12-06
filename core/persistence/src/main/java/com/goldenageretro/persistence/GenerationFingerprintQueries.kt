/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Collections

/** One fingerprinted table: its ordered columns and its ORDER BY text. */
internal typealias FingerprintQuery = Pair<List<String>, String>

/** The tables a fingerprint reads, keyed by table, in the order they are read. */
private typealias FingerprintInventory = LinkedHashMap<String, FingerprintQuery>

/**
 * The tables, ordered columns and ORDER BY text that DatabaseGenerations.fingerprint reads for each source schema
 * version (baseline 136; INV-36–41/89/90/166). Every version keeps exactly the historical inventory, in its historical
 * insertion order: a table added later is appended, and a table whose definition changed keeps its first position.
 * Versions at or below 1 read the base inventory and versions 55 and up the schema 55 inventory, as before; schema 56
 * and up append the membership clock and its trigger definitions (baseline 193 C1); schema57 adds
 * only the four provider tables (baseline226); schema58 appends the folder-choice clock and guards (252).
 * Schema59 includes the extended game preference and appends system preferences and launch-choice receipts (264).
 * Schema60 appends inspection-only selection contexts, targets and bounded operation receipts.
 * Schema61 appends inspection-only capture jobs and their immutable target rows.
 * Earlier inventories keep their original ordering.
 * Pure: no I/O, Android or reflection; each answer is a fresh, unmodifiable snapshot.
 */
internal object GenerationFingerprintQueries {
    /** The ordered inventory for [sourceVersion]. */
    fun forVersion(sourceVersion: Int): Map<String, FingerprintQuery> {
        val queries = FingerprintInventory()
        settings(queries, sourceVersion)
        library(queries, sourceVersion)
        scans(queries, sourceVersion)
        reconciliation(queries, sourceVersion)
        registry(queries, sourceVersion)
        preparation(queries, sourceVersion)
        projection(queries, sourceVersion)
        choices(queries, sourceVersion)
        latest(queries, sourceVersion)
        GameProviderFingerprint.appendTo(queries, sourceVersion)
        if (sourceVersion >= LibraryFolderChoiceEpoch.TO) {
            // Append only at 58: every historical inventory and its insertion order stay unchanged.
            queries["library_folder_choice_epoch"] = listOf("id", "revision") to "id"
            queries[LibraryFolderChoiceEpoch.VERSION_58_TRIGGER_TABLE] = listOf("name", "sql") to "name"
        }
        if (sourceVersion >= 59) {
            // Replace the columns at their original table position; never change an earlier schema's inventory.
            queries["game_emulator_choice"] = listOf("gameId", "routeId", "revision", "routeFingerprint",
                "askEveryTime") to "gameId"
            queries["system_emulator_choice"] = listOf("platformId", "routeId", "revision", "routeFingerprint",
                "askEveryTime") to "platformId"
            queries["launch_choice_receipt"] = listOf("operationId", "digest", "gameRevision", "systemRevision",
                "sequence") to "operationId"
        }
        if (sourceVersion >= 60) {
            queries["library_selection_context"] = listOf("contextId", "specification", "revision", "encodedBytes") to "contextId"
            queries["library_selection_target"] = listOf("contextId", "gameId", "identityLinkRevision") to "contextId,gameId"
            queries["library_selection_receipt"] = listOf("operationId", "contextId", "digest", "resultRevision",
                "sequence") to "operationId"
        }
        if (sourceVersion >= 61) {
            queries["library_capture_job"] = listOf("operationId", "snapshotId", "generation", "epoch", "contextId",
                "specification", "requestIdentity", "digest", "state", "expectedCount", "reservedBytes", "capturedCount",
                "visitedCount", "afterGameId", "createdAtMillis", "failure") to "operationId"
            queries["library_capture_target"] = listOf("operationId", "gameId", "identityLinkRevision",
                "eligibleAtCapture", "favoriteAtCapture", "favoriteRevision") to "operationId,gameId"
        }
        if (sourceVersion >= 62) {
            queries["library_favorite_job"] = listOf("jobId","captureId","snapshotId","generation","startIdentity",
                "revision","state","expectedCount","processedCount","addedCount","alreadyCount","missingCount","conflictCount",
                "undoProcessedCount","undoneCount","undoMissingCount","undoConflictCount","afterGameId","undoAfterGameId",
                "executionId","undoOperationId","undoOwnerId","createdAtMillis","reservedBytes") to "jobId"
            queries["library_favorite_outcome"] = listOf("jobId","gameId","payload") to "jobId,gameId"
            queries["library_favorite_receipt"] = listOf("operationId","jobId","requestIdentity","resultRevision","storeRevision") to "operationId"
        }
        if (sourceVersion >= 63) {
            // Collection metadata and retained membership are independent user state (baseline286).
            queries["library_collection"] = listOf("collectionId", "name", "draftName", "nameRevision",
                "draftRevision", "revision", "position", "orderRevision", "active", "activeRevision",
                "createdAtMillis") to "collectionId"
            queries["library_collection_member"] = listOf("collectionId", "gameId", "identityLinkRevision",
                "present", "revision") to "collectionId,gameId"
            queries["library_collection_epoch"] = listOf("id", "revision") to "id"
            queries["library_collection_receipt"] = listOf("operationId", "collectionId", "digest", "fieldKind",
                "resultRevision", "outcome") to "operationId"
            queries[LibraryCollectionEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
        }
        if (sourceVersion >= ProviderLibraryGuards.TO) {
            queries["game_library_birth"] = listOf("gameId", "firstSeenMillis", "birthRevision") to "gameId"
            queries["game_provider_library_binding"] = listOf("instanceId", "gameItemId", "gameId",
                "bindingRevision") to "instanceId,gameItemId"
            queries[ProviderLibraryGuards.TRIGGER_TABLE] = listOf("name", "sql") to "name"
        }
        if (sourceVersion >= 65) {
            // Append only at65: recovery retains every earlier inventory and its ordering.
            queries["unified_library_epoch"] = listOf("id", "revision") to "id"
            queries["unified_library_build"] = listOf("indexId", "ownerGeneration", "sourceEpoch",
                "sourceStoreRevision", "sourceBrowseId", "sourceBrowseHeadRevision", "sourceBrowseClock",
                "sourceMembershipRevision", "localeTag", "sortVersion", "normalizerVersion", "phase",
                "activeSlot", "afterGameId", "buildRevision", "outputRevision", "gameCount", "localCount",
                "providerOnlyCount", "providerKindCount") to "indexId"
            queries["unified_library_entry"] = listOf("indexId", "gameId", "identityLinkRevision", "origin",
                "originBuildId", "sourceGenerationId", "sourceDocumentId", "firstSeenMillis", "providerKindCount",
                "platformId", "classification", "unavailable", "displayTitle", "titleOrigin", "normalizedTitle",
                "alphaGroup", "unknownOrder", "sortKey") to "indexId,gameId"
            queries["unified_library_kind"] = listOf("indexId", "gameId", "kind") to "indexId,gameId,kind"
            queries["unified_library_head"] = listOf("scopeKind", "indexId", "revision") to "scopeKind"
            queries[UnifiedLibraryEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
        }
        if (sourceVersion >= SourceGenreMigration.TO) {
            // Append only at66: all older inventories, positions and definitions stay byte-for-byte equivalent.
            queries["source_genre_meta"] = listOf("id", "revision") to "id"
            queries["source_genre_authority"] = listOf("providerId", "sourceId", "enabled", "epoch",
                "changedRevision", "everConfigured") to "providerId"
            queries["source_game_genre"] = listOf("providerId", "gameId", "sourceEpoch", "genreRevision",
                "identityLinkRevision", "catalogVersion", "mappingVersion", "observedAtMillis") to "providerId,gameId"
            queries["source_game_genre_member"] = listOf("providerId", "gameId", "sourceGenreId", "genreId") to
                "providerId,gameId,sourceGenreId"
        }
        if (sourceVersion >= PlayHistoryMigration.TO) {
            // Append only at67 (baseline497): play history is user state that migration and recovery must keep.
            queries["history_session"] = listOf("sessionId", "gameId", "platformId", "title", "emulatorPackage", "state",
                "sequence", "startWallMillis", "startBoot", "startElapsedMillis", "startUptimeMillis", "startProcess",
                "startInteractive", "endWallMillis", "endBoot", "endElapsedMillis", "endUptimeMillis", "endProcess",
                "endInteractive", "ending", "quality", "activeMillis", "uncertainMillis", "marksLost") to "sessionId"
            queries["history_mark"] = listOf("sessionId", "ordinal", "kind", "boot", "elapsedMillis", "uptimeMillis",
                "wallMillis", "process", "interactive") to "sessionId,ordinal"
            queries["history_meta"] = listOf("id", "recording", "revision") to "id"
        }
        if (sourceVersion >= GameScreenOrderMigration.TO) {
            // Append only at68 (baseline558): a game's screen order and its receipts are user state to keep.
            queries["game_screen_order"] = listOf("gameId", "swapped", "revision") to "gameId"
            queries["game_screen_order_receipt"] = listOf("operationId", "digest", "revision", "sequence") to
                "operationId"
        }
        if (sourceVersion >= GameContentHashMigration.TO) {
            // Append only at69 (baseline620): content hashes are evidence a later merge relies on, kept with the store.
            queries["game_content_hash"] = listOf("rootId", "documentId", "sizeBytes", "lastModifiedMillis", "sha256") to
                "rootId,documentId"
            // A copy the person chose to show once, or to show again: their decision, kept like any choice.
            queries["game_alias"] = listOf("copyGameId", "keptGameId", "split") to "copyGameId"
        }
        arrivals(queries, sourceVersion)
        if (sourceVersion >= LibraryAliasEpoch.TO) {
            // Append at71 only: every schema1–70 fingerprint inventory remains exact.
            queries["library_alias_epoch"] = listOf("id", "revision") to "id"
            queries[LibraryAliasEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
        }
        scrapeRuns(queries, sourceVersion)
        partitionedScans(queries, sourceVersion)
        val snapshot = LinkedHashMap<String, FingerprintQuery>(queries.size)
        for ((table, definition) in queries) {
            snapshot[table] = Collections.unmodifiableList(ArrayList(definition.first)) to definition.second
        }
        return Collections.unmodifiableMap(snapshot)
    }
}

/** Settings, undo, assets, presets, drafts, navigation and provider tables of schemas 1 to 10. */
private fun settings(queries: FingerprintInventory, sourceVersion: Int) {
    queries["store_meta"] = listOf("id", "generation", "revision", "epoch", "retiredThrough", "receiptCount",
        "receiptBytes") to "id"
    queries["user_field"] = listOf("fieldKey", "scope", "type", "value", "revision") to "fieldKey, scope"
    queries["operation_receipt"] = listOf("operationId", "digest", "epoch", "revision", "encodedBytes") to "operationId"
    if (includes(sourceVersion, schema = 2)) {
        queries["undo_operation"] = listOf("operationId", "commitRevision", "createdAtMillis", "encodedBytes",
            "protectedRecovery") to "operationId"
        queries["undo_field"] = listOf("operationId", "fieldKey", "scope", "type", "beforeValue", "beforeRevision",
            "afterRevision") to "operationId, fieldKey, scope"
    }
    if (includes(sourceVersion, schema = 3)) {
        queries["managed_asset"] = listOf("assetId", "sha256", "bytes") to "assetId"
        queries["asset_import"] = listOf("operationId", "generation", "maxBytes", "phase", "sha256", "bytes",
            "assetId") to "operationId"
        if (includes(sourceVersion, schema = 4)) {
            queries["asset_import"] = queries.getValue("asset_import").let { (columns, order) ->
                (columns + "epoch") to order
            }
        }
        queries["asset_reference"] = listOf("ownerKind", "ownerId", "slot", "assetId") to "ownerKind, ownerId, slot"
    }
    if (includes(sourceVersion, schema = 6)) {
        queries["preset"] = listOf("presetId", "name", "revision", "currentSnapshot", "previousSnapshot") to "presetId"
        queries["preset_snapshot"] = listOf("snapshotId", "presetId", "capturedRevision") to "snapshotId"
        queries["preset_field"] = listOf("snapshotId", "fieldKey", "type", "value",
            "sourceRevision") to "snapshotId, fieldKey"
    }
    if (includes(sourceVersion, schema = 7)) {
        queries["editor_draft"] = listOf("draftId", "workspaceId", "kind", "revision") to "draftId"
        queries["editor_draft_field"] = listOf("draftId", "fieldKey", "type", "baseRevision", "raw", "problem",
            "value") to "draftId, fieldKey"
    }
    if (includes(sourceVersion, schema = 8)) {
        queries["navigation_meta"] = listOf("id", "revision", "epoch", "retiredThrough", "receiptCount",
            "receiptBytes") to "id"
        queries["navigation_checkpoint"] = listOf("workspaceId", "surface", "kind", "revision",
            "payload") to "workspaceId, surface, kind"
        queries["navigation_receipt"] = listOf("operationId", "digest", "epoch", "revision",
            "encodedBytes") to "operationId"
    }
    if (includes(sourceVersion, schema = 9)) {
        queries["provider_meta"] = listOf("id", "revision", "epoch", "retiredThrough", "receiptCount",
            "receiptBytes") to "id"
        queries["provider_connection"] = listOf("providerId", "revision", "configuration", "vaultId",
            "secretGeneration",
            "secretRevision", "referenceStoreGeneration", "referenceOperation", "referenceRevision") to "providerId"
        queries["provider_receipt"] = listOf("operationId", "digest", "epoch", "revision",
            "encodedBytes") to "operationId"
    }
    if (includes(sourceVersion, schema = 10)) {
        val prior = queries.getValue("provider_connection")
        queries["provider_connection"] = (prior.first + "referenceExpectedRevision") to prior.second
    }
}

/** Library roots, identities, content and scan generations of schemas 11 to 14. */
private fun library(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 11)) {
        queries["platform"] = listOf("platformId", "registryVersion") to "platformId"
        queries["library_root"] = listOf("rootId", "desiredPlatformId") to "rootId"
        queries["game_identity"] = listOf("gameId", "kind", "canonicalGameId", "linkRevision", "tombstoned") to "gameId"
        queries["content_set"] = listOf("setId", "gameId", "rootId", "relationshipVersion") to "setId"
        queries["content_member"] = listOf("setId", "ordinal", "role", "documentIdentity", "relativeLocator",
            "evidenceHash") to "setId, ordinal"
    }
    if (includes(sourceVersion, schema = 12)) {
        queries["library_root"] = listOf("rootId", "desiredPlatformId", "grantUri", "availability",
            "availabilityRevision") to "rootId"
    }
    if (includes(sourceVersion, schema = 13)) {
        queries["library_root"] = listOf("rootId", "desiredPlatformId", "grantUri", "availability",
            "availabilityRevision",
            "androidProfile", "providerAuthority", "treeDocumentId") to "rootId"
        queries["scan_generation"] = listOf("generationId", "rootId", "rootAvailabilityRevision", "state",
            "attempt") to "generationId"
        queries["scan_frontier"] = listOf("generationId", "documentId", "parentDocumentId", "depth",
            "state") to "generationId, documentId"
        queries["scan_observation"] = listOf("generationId", "documentId", "parentDocumentId", "mimeType",
            "displayName",
            "sizeBytes", "lastModifiedMillis", "flags") to "generationId, documentId"
    }
    if (includes(sourceVersion, schema = 14)) {
        val generation = queries.getValue("scan_generation")
        queries["scan_generation"] = (generation.first + listOf("rootGrantUri", "rootAndroidProfile",
            "rootProviderAuthority", "rootTreeDocumentId")) to generation.second
        val frontier = queries.getValue("scan_frontier")
        queries["scan_frontier"] = (frontier.first + "leaseToken") to frontier.second
    }
}

/** Scan admission, publication receipts, root relations and provenance of schemas 15 to 19. */
private fun scans(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 15)) {
        queries["scan_admission_meta"] = listOf("id", "nextSequence") to "id"
        queries["scan_admission_checkpoint"] = listOf("rootId", "generationId", "sequence", "checkpointRevision",
            "attemptsStarted", "retryDelayMillis", "phase", "terminalReason") to "rootId"
    }
    if (includes(sourceVersion, schema = 16)) {
        val generation = queries.getValue("scan_generation")
        queries["scan_generation"] = (generation.first + listOf("cleanupRevision",
            "cleanupCursor")) to generation.second
    }
    if (includes(sourceVersion, schema = 17)) {
        queries["scan_publication_receipt"] = listOf("rootId", "generationId", "rootAvailabilityRevision",
            "receiptRevision") to "rootId"
    }
    if (includes(sourceVersion, schema = 18)) {
        queries["root_scope_relation"] = listOf("firstRootId", "secondRootId", "firstAvailabilityRevision",
            "secondAvailabilityRevision",
            "firstAndroidProfile", "secondAndroidProfile", "firstProviderAuthority", "secondProviderAuthority",
            "firstTreeDocumentId", "secondTreeDocumentId", "relation", "proofKind",
                "proofRevision") to "firstRootId, secondRootId"
    }
    if (includes(sourceVersion, schema = 19)) {
        queries["root_reconciliation_provenance"] = listOf("rootId", "generationId", "rootAvailabilityRevision",
            "receiptRevision", "planDigest", "provenanceRevision") to "rootId"
    }
}

/**
 * Reconciliation and classification of schemas 21 to 29; the schema 29 provenance table is inserted before the schema
 * 21 outcome, as it always was.
 */
private fun reconciliation(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 29)) {
        queries["descriptor_reconciliation_provenance"] = listOf("rootId", "descriptorDocumentId", "generationId",
            "rootAvailabilityRevision", "receiptRevision", "planDigest",
            "provenanceRevision") to "rootId, descriptorDocumentId"
    }
    if (includes(sourceVersion, schema = 21)) {
        queries["reconciliation_outcome"] = listOf("candidateGameId", "rootId", "generationId",
            "rootAvailabilityRevision", "receiptRevision", "provenanceRevision", "planDigest",
            "assemblyFingerprint", "outcomeKind",
            "outcomeRevision")
            .let {
                if (includes(sourceVersion, schema = 29)) it + "provenanceDescriptorDocumentId" else it
            } to "candidateGameId"
    }
    if (includes(sourceVersion, schema = 22)) {
        queries["classification_proposal"] = listOf("proposalId", "candidateGameId", "outcomeRevision",
            "outcomeFingerprint", "sourceKind", "sourceVersion", "evidenceDigest", "variantScope", "mappingScope",
            "expectedMappingRevision", "outcomeKind", "selectedPlatformId", "proposalRevision") to "proposalId"
        queries["classification_proposal_candidate"] = listOf("proposalId", "ordinal",
            "platformId") to "proposalId, ordinal"
    }
    if (includes(sourceVersion, schema = 23)) {
        queries["manual_mapping"] = listOf("mappingId", "sourceRootId", "scopeKind", "scopeTargetDigest",
            "contentSetId", "ancestorDocumentId", "origin") to "mappingId"
        queries["manual_mapping_revision"] = listOf("mappingId", "mappingRevision", "operationId",
            "operationDigest", "selectedPlatformId", "cleared") to "mappingId, mappingRevision"
    }
    if (includes(sourceVersion, schema = 24)) {
        queries["classification_proposal"] = listOf("proposalId", "candidateGameId", "outcomeRevision",
            "outcomeFingerprint", "sourceKind", "sourceVersion", "evidenceDigest", "variantScope", "mappingScope",
            "expectedMappingRevision", "outcomeKind", "selectedPlatformId", "proposalRevision",
            "mappingId") to "proposalId"
    }
    if (includes(sourceVersion, schema = 25)) {
        queries["classification_conflict"] = listOf("conflictId", "candidateGameId", "outcomeRevision",
            "outcomeFingerprint", "reason", "mappingId", "mappingScope", "mappingRevision", "firstSourceKind",
            "firstSourceVersion", "firstEvidenceDigest", "secondSourceKind", "secondSourceVersion",
            "secondEvidenceDigest", "conflictRevision") to "conflictId"
        queries["classification_conflict_candidate"] = listOf("conflictId", "side", "ordinal",
            "platformId") to "conflictId, side, ordinal"
    }
    if (includes(sourceVersion, schema = 26)) {
        queries["content_track"] = listOf("setId", "ordinal", "memberOrdinal", "trackNumber", "mode", "indexFrames",
            "evidenceHash") to "setId, ordinal"
    }
    if (includes(sourceVersion, schema = 27)) {
        queries["scan_descriptor_observation"] = listOf("generationId", "documentId", "evidenceDigest",
            "grammar") to "generationId, documentId"
        queries["scan_descriptor_observation_state"] = listOf("generationId", "state") to "generationId"
    }
    if (includes(sourceVersion, schema = 28)) {
        val observation = queries.getValue("scan_observation")
        queries["scan_observation"] = (observation.first + listOf("referenceNameKey",
            "referenceKeyVersion")) to observation.second
    }
}

/** The root registry, descriptor batches, observed scopes and local identities of schemas 30 to 33. */
private fun registry(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 30)) {
        queries["library_root_registry"] = listOf("id", "revision") to "id"
        queries["scan_action"] = listOf("actionId", "registryRevision", "phase", "afterRootId", "actionRevision",
            "activeSlot") to "actionId"
        queries["scan_action_root"] = listOf("actionId", "rootId", "availabilityRevision", "availability", "phase",
            "requestedGenerationId", "receiptRevision") to "actionId,rootId"
        queries[RootRegistryEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 31)) {
        queries["descriptor_batch_root"] = listOf("actionId", "rootId", "generationId", "rootAvailabilityRevision",
            "receiptRevision", "afterDocumentId", "phase", "batchRevision") to "actionId,rootId"
        queries["descriptor_batch_item"] = listOf("actionId", "rootId", "documentId", "observationDigest",
            "grammar", "resultKind", "reason", "candidateGameId", "outcomeFingerprint",
            "itemRevision") to "actionId,rootId,documentId"
    }
    if (includes(sourceVersion, schema = 32)) {
        val outcome = queries.getValue("reconciliation_outcome")
        queries["reconciliation_outcome"] = (outcome.first + "evidenceVersion") to outcome.second
        queries["reconciliation_observed_scope"] = listOf("candidateGameId", "actionId", "actionRevision",
            "registryRevision", "nextScanSequence", "entryDescriptorDocumentId", "relationshipCount", "rootCount",
            "descriptorCount", "proofCount") to "candidateGameId"
        queries["reconciliation_observed_root"] = listOf("candidateGameId", "rootId", "generationId",
            "rootAvailabilityRevision", "receiptRevision", "androidProfile", "providerAuthority",
            "treeDocumentId") to "candidateGameId,rootId"
        queries["reconciliation_observed_descriptor"] = listOf("candidateGameId", "rootId", "documentId",
            "observationDigest", "grammar", "descriptorEvidenceHash",
            "relationshipFingerprint") to "candidateGameId,rootId,documentId"
        queries["reconciliation_observed_proof"] = listOf("candidateGameId", "firstRootId", "secondRootId",
            "relation", "proofKind", "proofRevision", "firstAvailabilityRevision",
            "secondAvailabilityRevision") to "candidateGameId,firstRootId,secondRootId"
    }
    if (includes(sourceVersion, schema = 33)) {
        queries["local_library_identity"] = listOf("androidProfile", "providerAuthority", "entryDocumentId",
            "gameId", "firstCandidateGameId", "bindingRevision") to "androidProfile,providerAuthority,entryDocumentId"
    }
}

/** Projection evidence, source identities and library preparation of schemas 34 to 37. */
private fun preparation(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 34)) {
        queries["projection_evidence_epoch"] = listOf("id", "revision") to "id"
        queries[ProjectionEvidenceEpoch.VERSION_34_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 35)) {
        queries["local_library_source_identity"] = listOf("androidProfile", "providerAuthority", "entryDocumentId",
            "gameId", "origin", "originDigest", "bindingRevision") to "androidProfile,providerAuthority,entryDocumentId"
        queries[ProjectionEvidenceEpoch.VERSION_35_TRIGGER_TABLE] = listOf("name", "sql") to "name"
        queries[LocalLibraryBindingGuards.VERSION_35_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 36)) {
        queries["library_preparation"] = listOf("actionId", "attemptId", "ownerGeneration", "registryRevision",
            "actionRevision", "nextScanSequence", "evidenceRevision", "preparationRevision", "phase", "afterRootId",
            "currentRootId", "currentGenerationId", "currentRootAvailabilityRevision", "currentReceiptRevision",
            "afterDocumentId", "capturedRootCount", "completedRootCount", "observationCount", "boundCount",
            "directoryCount", "unresolvedCount") to "actionId"
        queries["library_preparation_item"] = listOf("actionId", "rootId", "documentId", "attemptId",
            "generationId", "kind", "rootAvailabilityRevision", "receiptRevision", "reason", "gameId",
            "ownerRootId") to "actionId,rootId,documentId"
        queries["library_preparation_proof"] = listOf("actionId", "firstRootId", "secondRootId", "attemptId",
            "relation", "proofKind", "firstAvailabilityRevision", "secondAvailabilityRevision",
            "proofRevision") to "actionId,firstRootId,secondRootId"
        queries[ProjectionEvidenceEpoch.VERSION_36_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 37)) {
        queries["library_preparation_proof_claim"] = listOf("actionId", "firstRootId", "secondRootId", "attemptId",
            "claimId") to "actionId,firstRootId,secondRootId"
        queries[ProjectionEvidenceEpoch.VERSION_37_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
}

/** Library projection and browse of schemas 38 to 41. */
private fun projection(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 38)) {
        queries["library_projection_epoch"] = listOf("id", "revision") to "id"
        queries["library_projection_build"] = listOf("buildId", "ownerGeneration", "actionId",
            "preparationAttemptId", "actionRevision", "registryRevision", "nextScanSequence",
            "sourceEvidenceRevision", "preparationRevision", "priorBuildId", "priorHeadRevision", "buildRevision",
            "outputRevision", "phase", "activeSlot", "afterRootId", "afterDocumentId", "afterGameId",
            "currentGameId", "afterOrdinal", "rootCount", "inputCount", "entryCount", "coverageCount",
            "reviewCount", "processedCount", "completeScope") to "buildId"
        queries["library_projection_root"] = listOf("buildId", "rootId", "generationId", "availabilityRevision",
            "receiptRevision", "availability", "disposition") to "buildId,rootId"
        queries["library_projection_input"] = listOf("buildId", "rootId", "documentId", "generationId",
            "rootAvailabilityRevision", "receiptRevision", "kind", "reason", "gameId",
            "ownerRootId") to "buildId,rootId,documentId"
        queries["library_projection_entry"] = listOf("buildId", "gameId", "rootId", "documentId", "generationId",
            "candidateGameId", "disposition", "classification", "platformId", "mappingId", "mappingRevision",
            "unavailable", "reason") to "buildId,gameId"
        queries["library_projection_coverage"] = listOf("buildId", "parentGameId", "ordinal", "documentId",
            "targetGameId", "childCandidateGameId", "role", "qualified") to "buildId,parentGameId,ordinal"
        queries["library_projection_count"] = listOf("buildId", "scopeKind", "scopeId", "entryCount",
            "unavailableCount", "unclassifiedCount", "reviewObservationCount") to "buildId,scopeKind,scopeId"
        queries["library_projection_head"] = listOf("sourceKind", "buildId", "revision") to "sourceKind"
        queries[LibraryProjectionEpoch.VERSION_38_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 39)) {
        val oldBuild = requireNotNull(queries["library_projection_build"])
        queries["library_projection_build"] = (oldBuild.first + "projectionVersion") to oldBuild.second
        queries["library_projection_selection"] = listOf("buildId", "gameId", "originBuildId", "mode", "reason",
            "unavailable", "pending", "afterNeighborId") to "buildId,gameId"
        queries["library_projection_selected_coverage"] = listOf("buildId", "parentGameId", "ordinal",
            "originBuildId", "targetGameId") to "buildId,parentGameId,ordinal"
        queries[LibraryProjectionEpoch.VERSION_39_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 40)) {
        queries["library_browse_epoch"] = listOf("id", "revision") to "id"
        queries["library_browse_build"] = listOf("browseId", "ownerGeneration", "sourceBuildId",
            "sourceHeadRevision", "localeTag", "sortVersion", "normalizerVersion", "phase", "activeSlot",
            "afterGameId", "buildRevision", "outputRevision", "scannedCount", "visibleCount", "unavailableCount",
            "unclassifiedCount") to "browseId"
        queries["library_browse_entry"] = listOf("browseId", "gameId", "originBuildId", "sourceGenerationId",
            "sourceDocumentId", "platformId", "classification", "unavailable", "displayTitle", "titleOrigin",
            "normalizedTitle", "alphaGroup", "unknownOrder", "sortKey") to "browseId,gameId"
        queries["library_browse_head"] = listOf("scopeKind", "browseId", "revision") to "scopeKind"
        queries[LibraryBrowseEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 41)) {
        queries["sqlite_master WHERE type='index' AND name IN (" +
            "'index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable'," +
            "'index_library_browse_entry_browseId_platformId_alphaGroup_unknownOrder_sortKey_gameId')"] =
            listOf("name", "sql") to "name"
    }
}

/** Game state, choice counts, evidence, arrangements, mappings and clears of schemas 42 to 50. */
private fun choices(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 42)) {
        queries["library_game_state"] = listOf("gameId", "favorite", "hidden", "identityLinkRevision",
            "favoriteRevision", "hiddenRevision", "stateRevision") to "gameId"
        queries["library_game_state_epoch"] = listOf("id", "revision") to "id"
        queries["library_game_state_receipt"] = listOf("operationId", "gameId", "digest", "fieldKind",
            "identityLinkRevision", "expectedFieldRevision", "resultFieldRevision", "resultStateRevision",
            "committedAtMillis", "encodedBytes") to "operationId"
        queries["library_game_state_undo"] = listOf("operationId", "gameId", "fieldKind", "beforeValue",
            "beforeFieldRevision", "afterFieldRevision", "identityLinkRevision") to "operationId"
        queries[LibraryGameStateEpoch.TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 43)) {
        queries["library_browse_choice_count"] = listOf("browseId", "scopeKind", "scopeId", "choiceEpoch",
            "sourceCount", "sourceUnavailable", "sourceUnclassified", "favoriteCount", "favoriteUnavailable",
            "favoriteUnclassified", "hiddenCount", "hiddenUnavailable", "hiddenUnclassified", "favoriteHiddenCount",
            "favoriteHiddenUnavailable", "favoriteHiddenUnclassified") to "browseId,scopeKind,scopeId"
    }
    if (includes(sourceVersion, schema = 44)) {
        queries["source_format_evidence"] = listOf("rootId", "documentId", "observationDigest", "ruleId",
            "readerId", "readerVersion", "status", "platformIds", "evidenceRevision") to "rootId,documentId"
        queries[ProjectionEvidenceEpoch.VERSION_44_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
    if (includes(sourceVersion, schema = 45)) {
        queries["display_arrangement"] = listOf("configurationDigest", "encoded", "previousEncoded", "revision",
            "operationId", "operationDigest") to "configurationDigest"
    }
    if (includes(sourceVersion, schema = 46)) {
        queries["scan_root_label"] = listOf("generationId", "displayName") to "generationId"
    }
    if (includes(sourceVersion, schema = 47)) {
        queries["manual_mapping"] = listOf("mappingId", "sourceRootId", "scopeKind", "scopeTargetDigest",
            "contentSetId", "ancestorDocumentId", "origin", "extension") to "mappingId"
    }
    if (includes(sourceVersion, schema = 48)) {
        queries["mapping_dispute_ack"] = listOf("rootId", "documentId", "mappingId", "mappingRevision",
            "observationDigest", "readerId", "readerVersion") to "rootId,documentId"
    }
    if (includes(sourceVersion, schema = 49)) {
        queries["library_publication_basis"] = listOf("buildId", "basisDigest", "basisVersion") to "buildId"
    }
    if (includes(sourceVersion, schema = 50)) {
        queries["library_root_include"] = listOf("rootId", "documentId", "displayName") to "rootId,documentId"
        queries["library_root_cover"] = listOf("rootId", "parentRootId") to "rootId"
        queries["scan_generation_include"] = listOf("generationId", "documentId") to "generationId,documentId"
        queries["scan_action_fresh"] = listOf("actionId") to "actionId"
        queries["scan_rate"] = listOf("stage", "items", "millis", "recordedRevision") to "stage"
        queries["library_clear"] = listOf("clearId", "projectionBuildId", "projectionRevision", "browseId",
            "browseRevision", "actionWatermark", "forgot", "undone") to "clearId"
        queries["library_clear_game_state"] = listOf("clearId", "gameId", "favorite", "hidden") to "clearId,gameId"
        queries["library_clear_mapping"] = listOf("clearId", "mappingId", "previousPlatformId",
            "clearedRevision") to "clearId,mappingId"
    }
}

/** Evidence stamps, launches, emulator choices, controllers, user genres and membership of schemas 51 to 56. */
private fun latest(queries: FingerprintInventory, sourceVersion: Int) {
    if (includes(sourceVersion, schema = 51)) {
        queries["library_projection_entry_evidence"] = listOf("buildId", "gameId", "stamp") to "buildId,gameId"
    }
    if (includes(sourceVersion, schema = 52)) {
        queries["launch_record"] = (listOf("launchId", "gameId", "platformId", "emulatorPackage", "emulatorVersion",
            "route", "state", "failure", "returnSurface", "returnQuery", "createdMillis", "sequence") +
            if (includes(sourceVersion, schema = 53)) listOf("returnedMillis") else emptyList()) to "launchId"
    }
    if (includes(sourceVersion, schema = 53)) {
        queries["game_emulator_choice"] = listOf("gameId", "routeId", "revision") to "gameId"
    }
    if (includes(sourceVersion, schema = 54)) {
        queries["controller_layout"] = listOf("controllerDigest", "yKeyCode", "revision") to "controllerDigest"
    }
    if (sourceVersion >= UserGameGenreMigration.TO) {
        // The user's own genre choices and their typed receipts (baseline 124): never omitted by a migration.
        queries["user_game_genre"] = listOf("gameId", "present", "catalogVersion", "identityLinkRevision",
            "genreRevision", "committedAtMillis") to "gameId"
        queries["user_game_genre_member"] = listOf("gameId", "genreId") to "gameId,genreId"
        queries["user_game_genre_receipt"] = listOf("operationId", "gameId", "digest", "identityLinkRevision",
            "expectedGenreRevision", "catalogVersion", "present", "resultGenreRevision", "committedAtMillis",
            "encodedBytes") to "operationId"
    }
    if (includes(sourceVersion, schema = LibraryMembershipEpoch.TO)) {
        // The membership clock and its exact trigger definitions (baseline 193 C1): additive at 56 only.
        queries["library_membership_epoch"] = listOf("id", "revision") to "id"
        queries[LibraryMembershipEpoch.VERSION_56_TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
}

/** True when [sourceVersion] includes the tables and columns first fingerprinted at [schema]. */
private fun includes(sourceVersion: Int, schema: Int): Boolean = sourceVersion >= schema

/** Version70 only: immutable arrivals and their exact persistent guard definitions. */
private fun arrivals(queries: FingerprintInventory, sourceVersion: Int) {
    if (sourceVersion >= GameLibraryArrivalGuards.TO) {
        queries["game_library_arrival"] = listOf("gameId", "firstArrivalEpoch") to "gameId"
        queries[GameLibraryArrivalGuards.TRIGGER_TABLE] = listOf("name", "sql") to "name"
    }
}
