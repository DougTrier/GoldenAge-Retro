/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction

@Entity(tableName = "store_meta")
internal data class StoreMeta(
    @PrimaryKey val id: Int = 1,
    val generation: String,
    val revision: Long,
    val epoch: Long,
    val retiredThrough: Long,
    val receiptCount: Long,
    val receiptBytes: Long,
)

@Entity(tableName = "user_field", primaryKeys = ["fieldKey", "scope"])
internal data class UserField(
    val fieldKey: String,
    val scope: String,
    val type: String,
    val value: String?,
    val revision: Long,
)

@Entity(tableName = "operation_receipt")
internal data class OperationReceipt(
    @PrimaryKey val operationId: String,
    val digest: String,
    val epoch: Long,
    val revision: Long,
    val encodedBytes: Long,
)

@Entity(tableName = "undo_operation")
internal data class UndoOperation(
    @PrimaryKey val operationId: String,
    val commitRevision: Long,
    val createdAtMillis: Long,
    val encodedBytes: Long,
    val protectedRecovery: Boolean,
)

@Entity(
    tableName = "undo_field",
    primaryKeys = ["operationId", "fieldKey", "scope"],
    foreignKeys = [ForeignKey(entity = UndoOperation::class, parentColumns = ["operationId"],
        childColumns = ["operationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["operationId"])],
)
internal data class UndoField(
    val operationId: String,
    val fieldKey: String,
    val scope: String,
    val type: String,
    val beforeValue: String?,
    val beforeRevision: Long,
    val afterRevision: Long,
)

@Entity(tableName = "managed_asset", indices = [Index(value = ["sha256"], unique = true)])
internal data class ManagedAsset(@PrimaryKey val assetId: String, val sha256: String, val bytes: Long)

@Entity(tableName = "asset_import", foreignKeys = [ForeignKey(entity = ManagedAsset::class,
    parentColumns = ["assetId"], childColumns = ["assetId"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["assetId"]), Index(value = ["phase", "operationId"])])
internal data class AssetImportRow(@PrimaryKey val operationId: String, val generation: String,
    val maxBytes: Long, val phase: String, val sha256: String?, val bytes: Long?, val assetId: String?,
    @ColumnInfo(defaultValue = "1") val epoch: Long)

@Entity(tableName = "asset_reference", primaryKeys = ["ownerKind", "ownerId", "slot"],
    foreignKeys = [ForeignKey(entity = ManagedAsset::class, parentColumns = ["assetId"],
        childColumns = ["assetId"], onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["assetId"])])
internal data class AssetReference(val ownerKind: String, val ownerId: String, val slot: String, val assetId: String)

@Entity(tableName = "preset")
internal data class PresetRow(@PrimaryKey val presetId: String, val name: String, val revision: Long,
    val currentSnapshot: String, val previousSnapshot: String?)

@Entity(tableName = "preset_snapshot", foreignKeys = [ForeignKey(entity = PresetRow::class,
    parentColumns = ["presetId"], childColumns = ["presetId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["presetId"])])
internal data class PresetSnapshotRow(@PrimaryKey val snapshotId: String, val presetId: String,
    val capturedRevision: Long)

@Entity(tableName = "preset_field", primaryKeys = ["snapshotId", "fieldKey"],
    foreignKeys = [ForeignKey(entity = PresetSnapshotRow::class, parentColumns = ["snapshotId"],
        childColumns = ["snapshotId"], onDelete = ForeignKey.CASCADE)], indices = [Index(value = ["snapshotId"])])
internal data class PresetFieldRow(val snapshotId: String, val fieldKey: String, val type: String,
    val value: String?, val sourceRevision: Long)

@Entity(tableName = "editor_draft")
internal data class EditorDraftRow(@PrimaryKey val draftId: String, val workspaceId: String,
    val kind: String, val revision: Long)

@Entity(tableName = "editor_draft_field", primaryKeys = ["draftId", "fieldKey"],
    foreignKeys = [ForeignKey(entity = EditorDraftRow::class, parentColumns = ["draftId"],
        childColumns = ["draftId"], onDelete = ForeignKey.CASCADE)], indices = [Index(value = ["draftId"])])
internal data class EditorDraftFieldRow(val draftId: String, val fieldKey: String, val type: String,
    val baseRevision: Long, val raw: String?, val problem: String?, val value: String?)

@Entity(tableName = "navigation_meta")
internal data class NavigationMeta(@PrimaryKey val id: Int = 1, val revision: Long, val epoch: Long,
    val retiredThrough: Long, val receiptCount: Long, val receiptBytes: Long)

@Entity(tableName = "navigation_checkpoint", primaryKeys = ["workspaceId", "surface", "kind"])
internal data class NavigationCheckpointRow(val workspaceId: String, val surface: String, val kind: String,
    val revision: Long, val payload: ByteArray)

@Entity(tableName = "navigation_receipt")
internal data class NavigationReceiptRow(@PrimaryKey val operationId: String, val digest: String,
    val epoch: Long, val revision: Long, val encodedBytes: Long)

@Entity(tableName = "provider_meta")
internal data class ProviderMeta(@PrimaryKey val id: Int = 1, val revision: Long, val epoch: Long,
    val retiredThrough: Long, val receiptCount: Long, val receiptBytes: Long)

@Entity(tableName = "provider_connection")
internal data class ProviderConnectionRow(@PrimaryKey val providerId: String, val revision: Long,
    val configuration: ByteArray, val vaultId: String?, val secretGeneration: String?, val secretRevision: Long?,
    val referenceStoreGeneration: String?, val referenceOperation: String?, val referenceRevision: Long?,
    val referenceExpectedRevision: Long?)

@Entity(tableName = "provider_receipt")
internal data class ProviderReceiptRow(@PrimaryKey val operationId: String, val digest: String,
    val epoch: Long, val revision: Long, val encodedBytes: Long)

/** Immutable registry identity; display names and aliases are introduced with their owning read models. */
@Entity(tableName = "platform")
internal data class PlatformRow(@PrimaryKey val platformId: String, val registryVersion: Int)

/** App-private root identity and opaque SAF grant reference; it is never a filesystem path. */
@Entity(tableName = "library_root", indices = [Index(value = ["desiredPlatformId"])])
internal data class LibraryRootRow(@PrimaryKey val rootId: String, val desiredPlatformId: String?,
    val grantUri: String?, val availability: String, val availabilityRevision: Long,
    val androidProfile: String? = null, val providerAuthority: String? = null, val treeDocumentId: String? = null)

/** Stable game identity; canonical redirects preserve old navigation/history references. */
@Entity(tableName = "game_identity", indices = [Index(value = ["canonicalGameId"])])
internal data class GameIdentityRow(@PrimaryKey val gameId: String, val kind: String, val canonicalGameId: String?,
    val linkRevision: Long, val tombstoned: Boolean)

@Entity(tableName = "local_library_identity", primaryKeys = ["androidProfile", "providerAuthority", "entryDocumentId"], foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ReconciliationOutcomeRow::class, parentColumns = ["candidateGameId"], childColumns = ["firstCandidateGameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["gameId"], unique = true), Index(value = ["firstCandidateGameId"])])
internal data class LocalLibraryIdentityRow(val androidProfile: String, val providerAuthority: String, val entryDocumentId: String,
    val gameId: String, val firstCandidateGameId: String, val bindingRevision: Long)

/** Alternative immutable generic birth; cross-table guards preserve one binding per source and game. */
@Entity(tableName = "local_library_source_identity", primaryKeys = ["androidProfile", "providerAuthority", "entryDocumentId"], foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["gameId"], unique = true)])
internal data class LocalLibrarySourceIdentityRow(val androidProfile: String, val providerAuthority: String, val entryDocumentId: String,
    val gameId: String, val origin: ByteArray, val originDigest: String, val bindingRevision: Long)

@Entity(tableName = "content_set", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["gameId"]), Index(value = ["rootId"])])
internal data class ContentSetRow(@PrimaryKey val setId: String, val gameId: String, val rootId: String,
    val relationshipVersion: Int)

/** Opaque member identity and bounded relative reference; no Android document or filesystem operation is authorized here. */
@Entity(tableName = "content_member", primaryKeys = ["setId", "ordinal"], foreignKeys = [
    ForeignKey(entity = ContentSetRow::class, parentColumns = ["setId"], childColumns = ["setId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["documentIdentity"])])
internal data class ContentMemberRow(val setId: String, val ordinal: Int, val role: String,
    val documentIdentity: String, val relativeLocator: String?, val evidenceHash: String?)

/** Immutable track evidence references one retained content member; it has no classification authority. */
@Entity(tableName = "content_track", primaryKeys = ["setId", "ordinal"], foreignKeys = [
    ForeignKey(entity = ContentSetRow::class, parentColumns = ["setId"], childColumns = ["setId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ContentMemberRow::class, parentColumns = ["setId", "ordinal"], childColumns = ["setId", "memberOrdinal"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["setId", "memberOrdinal"])])
internal data class ContentTrackRow(val setId: String, val ordinal: Int, val memberOrdinal: Int,
    val trackNumber: Int, val mode: String, val indexFrames: Long, val evidenceHash: String)

/** Staged scan state is separate from published content and is never deletion authority by itself. */
@Entity(tableName = "scan_generation", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["rootId", "state"])])
internal data class ScanGenerationRow(@PrimaryKey val generationId: String, val rootId: String,
    val rootAvailabilityRevision: Long, val state: String, val attempt: Int, val rootGrantUri: String? = null,
    val rootAndroidProfile: String? = null, val rootProviderAuthority: String? = null,
    val rootTreeDocumentId: String? = null, val cleanupRevision: Long = 0, val cleanupCursor: String? = null)

/** Paged durable frontier: provider cursors and ordering are intentionally not persisted. */
@Entity(tableName = "scan_frontier", primaryKeys = ["generationId", "documentId"], foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId", "state"])])
internal data class ScanFrontierRow(val generationId: String, val documentId: String,
    val parentDocumentId: String?, val depth: Int, val state: String, val leaseToken: String? = null)

/** Unpublished document metadata evidence; no parser or content-set relationship is inferred here. */
@Entity(tableName = "scan_observation", primaryKeys = ["generationId", "documentId"], foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId", "parentDocumentId"]), Index(value = ["documentId", "generationId"]),
    Index(value = ["generationId", "parentDocumentId", "referenceNameKey", "documentId"]),
    Index(value = ["generationId", "referenceKeyVersion"])])
internal data class ScanObservationRow(val generationId: String, val documentId: String,
    val parentDocumentId: String?, val mimeType: String?, val displayName: String?, val sizeBytes: Long?,
    val lastModifiedMillis: Long?, val flags: Long?,
    val referenceNameKey: String? = null,
    @ColumnInfo(defaultValue = "''") val referenceKeyVersion: String = "")

/** Immutable descriptor-shaped observation evidence; it has no selection or parser authority. */
@Entity(tableName = "scan_descriptor_observation", primaryKeys = ["generationId", "documentId"], foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ScanDescriptorObservationRow(val generationId: String, val documentId: String,
    val evidenceDigest: String, val grammar: String)

/** Legacy overflow records remain unavailable; fresh generations retain all bounded scan pages. */
@Entity(tableName = "scan_descriptor_observation_state", foreignKeys = [
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ScanDescriptorObservationStateRow(@PrimaryKey val generationId: String, val state: String)

/** Durable retry checkpoint only; it never represents a live query, cursor, signal or permit. */
@Entity(tableName = "scan_admission_meta")
internal data class ScanAdmissionMetaRow(@PrimaryKey val id: Int = 1, val nextSequence: Long)

@Entity(tableName = "scan_admission_checkpoint", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"], unique = true), Index(value = ["phase", "sequence"])])
internal data class ScanAdmissionCheckpointRow(@PrimaryKey val rootId: String, val generationId: String,
    val sequence: Long, val checkpointRevision: Long, val attemptsStarted: Int, val retryDelayMillis: Long,
    val phase: String, val terminalReason: String?)

/** One root-scoped pointer to complete scan evidence; it is not content publication. */
@Entity(tableName = "scan_publication_receipt", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"], unique = true)])
internal data class ScanPublicationReceiptRow(@PrimaryKey val rootId: String, val generationId: String,
    val rootAvailabilityRevision: Long, val receiptRevision: Long)

/** Retained opaque root-scope proof. Stale rows are provenance only and never current owner authority. */
@Entity(tableName = "root_scope_relation", primaryKeys = ["firstRootId", "secondRootId"],
    indices = [Index(value = ["secondRootId"])])
internal data class RootScopeRelationRow(val firstRootId: String, val secondRootId: String,
    val firstAvailabilityRevision: Long, val secondAvailabilityRevision: Long,
    val firstAndroidProfile: String?, val secondAndroidProfile: String?,
    val firstProviderAuthority: String?, val secondProviderAuthority: String?,
    val firstTreeDocumentId: String?, val secondTreeDocumentId: String?,
    val relation: String, val proofKind: String, val proofRevision: Long)

/** Root-scoped reconciliation provenance only; it is not a content or publication record. */
@Entity(tableName = "root_reconciliation_provenance", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"])])
internal data class RootReconciliationProvenanceRow(@PrimaryKey val rootId: String, val generationId: String,
    val rootAvailabilityRevision: Long, val receiptRevision: Long, val planDigest: String, val provenanceRevision: Long)

/** Derived source change fence; unavailable metadata cannot authorize a new library publication. */
@Entity(tableName = "projection_evidence_epoch")
internal data class ProjectionEvidenceEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** Monotonic selected-root registry revision; updated only by atomic root mutation triggers. */
@Entity(tableName = "library_root_registry")
internal data class LibraryRootRegistryRow(@PrimaryKey val id: Int, val revision: Long)

/** Durable membership progress only; the active slot conveys no live provider authorization. */
@Entity(tableName = "scan_action", indices = [Index(value = ["activeSlot"], unique = true)])
internal data class ScanActionRow(@PrimaryKey val actionId: String, val registryRevision: Long,
    val phase: String, val afterRootId: String?, val actionRevision: Long, val activeSlot: Int?)

/** Captured root identity plus reserved exact generation/receipt progress, never a provider handle. */
@Entity(tableName = "scan_action_root", primaryKeys = ["actionId", "rootId"], foreignKeys = [
    ForeignKey(entity = ScanActionRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["rootId"]), Index(value = ["actionId", "phase", "rootId"])])
internal data class ScanActionRootRow(val actionId: String, val rootId: String, val availabilityRevision: Long,
    val availability: String, val phase: String, val requestedGenerationId: String?, val receiptRevision: Long?)

/** Derived preparation progress; saved state grants no live provider or publication authority. */
@Entity(tableName = "library_preparation", foreignKeys = [
    ForeignKey(entity = ScanActionRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "currentRootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["currentGenerationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["attemptId"], unique = true), Index(value = ["actionId", "currentRootId"]), Index(value = ["currentGenerationId"])])
internal data class LibraryPreparationRow(@PrimaryKey val actionId: String, val attemptId: String, val ownerGeneration: String,
    val registryRevision: Long, val actionRevision: Long, val nextScanSequence: Long, val evidenceRevision: Long,
    val preparationRevision: Long, val phase: String, val afterRootId: String?, val currentRootId: String?,
    val currentGenerationId: String?, val currentRootAvailabilityRevision: Long?, val currentReceiptRevision: Long?,
    val afterDocumentId: String?, val capturedRootCount: Long, val completedRootCount: Long, val observationCount: Long,
    val boundCount: Long, val directoryCount: Long, val unresolvedCount: Long)

/** Exact prepared source observation, not a classified or published game card. */
@Entity(tableName = "library_preparation_item", primaryKeys = ["actionId", "rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = LibraryPreparationRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "ownerRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"]), Index(value = ["gameId"]), Index(value = ["actionId", "ownerRootId"]),
    Index(value = ["actionId", "attemptId", "rootId", "documentId"])])
internal data class LibraryPreparationItemRow(val actionId: String, val rootId: String, val documentId: String, val attemptId: String,
    val generationId: String, val kind: String, val rootAvailabilityRevision: Long, val receiptRevision: Long,
    val reason: String?, val gameId: String?, val ownerRootId: String?)

/** Once-per-attempt verifier history; positive ownership still needs the current actual root proof. */
@Entity(tableName = "library_preparation_proof", primaryKeys = ["actionId", "firstRootId", "secondRootId"], foreignKeys = [
    ForeignKey(entity = LibraryPreparationRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "firstRootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "secondRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["actionId", "secondRootId"]), Index(value = ["actionId", "attemptId", "firstRootId", "secondRootId"])])
internal data class LibraryPreparationProofRow(val actionId: String, val firstRootId: String, val secondRootId: String,
    val attemptId: String, val relation: String, val proofKind: String, val firstAvailabilityRevision: Long,
    val secondAvailabilityRevision: Long, val proofRevision: Long?)

/** Reserved or uncertain verification; never a completed result or permission to call a provider. */
@Entity(tableName = "library_preparation_proof_claim", primaryKeys = ["actionId", "firstRootId", "secondRootId"], foreignKeys = [
    ForeignKey(entity = LibraryPreparationRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "firstRootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "secondRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["claimId"], unique = true), Index(value = ["actionId", "attemptId"], unique = true),
    Index(value = ["actionId", "secondRootId"])])
internal data class LibraryPreparationProofClaimRow(val actionId: String, val firstRootId: String, val secondRootId: String,
    val attemptId: String, val claimId: String)

/** Exact receipt-bound cursor; saved progress grants no live provider permission. */
@Entity(tableName = "descriptor_batch_root", primaryKeys = ["actionId", "rootId"], foreignKeys = [
    ForeignKey(entity = ScanActionRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"])])
internal data class DescriptorBatchRootRow(val actionId: String, val rootId: String, val generationId: String,
    val rootAvailabilityRevision: Long, val receiptRevision: Long, val afterDocumentId: String?,
    val phase: String, val batchRevision: Long)

/** Immutable item observation/result facts; later transaction owners validate finite field combinations. */
@Entity(tableName = "descriptor_batch_item", primaryKeys = ["actionId", "rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = DescriptorBatchRootRow::class, parentColumns = ["actionId", "rootId"], childColumns = ["actionId", "rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["candidateGameId"]), Index(value = ["actionId", "resultKind", "rootId", "documentId"])])
internal data class DescriptorBatchItemRow(val actionId: String, val rootId: String, val documentId: String,
    val observationDigest: String, val grammar: String, val resultKind: String, val reason: String?,
    val candidateGameId: String?, val outcomeFingerprint: String?, val itemRevision: Long)

/** Independent current plan evidence; one descriptor never replaces a sibling descriptor's scope. */
@Entity(tableName = "descriptor_reconciliation_provenance", primaryKeys = ["rootId", "descriptorDocumentId"], foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["generationId"])])
internal data class DescriptorReconciliationProvenanceRow(val rootId: String, val descriptorDocumentId: String,
    val generationId: String, val rootAvailabilityRevision: Long, val receiptRevision: Long,
    val planDigest: String, val provenanceRevision: Long)

/** Retained non-projection reconciliation outcome; current usability is revalidated separately. */
@Entity(tableName = "reconciliation_outcome", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["rootId", "outcomeRevision"]), Index(value = ["generationId", "candidateGameId"])])
internal data class ReconciliationOutcomeRow(@PrimaryKey val candidateGameId: String, val rootId: String,
    val generationId: String, val rootAvailabilityRevision: Long, val receiptRevision: Long,
    val provenanceRevision: Long, val planDigest: String, val assemblyFingerprint: String,
    val outcomeKind: String, val outcomeRevision: Long, val provenanceDescriptorDocumentId: String? = null,
    @ColumnInfo(defaultValue = "1") val evidenceVersion: Long = 1)

/** Reserved observed evidence; no stronger authority exists without its future validated writer. */
@Entity(tableName = "reconciliation_observed_scope", primaryKeys = ["candidateGameId"], foreignKeys = [
    ForeignKey(entity = ReconciliationOutcomeRow::class, parentColumns = ["candidateGameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanActionRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["actionId"])])
internal data class ReconciliationObservedScopeRow(
    val candidateGameId: String,
    val actionId: String,
    val actionRevision: Long,
    val registryRevision: Long,
    val nextScanSequence: Long,
    val entryDescriptorDocumentId: String,
    val relationshipCount: Int,
    val rootCount: Int,
    val descriptorCount: Int,
    val proofCount: Int
)

@Entity(tableName = "reconciliation_observed_root", primaryKeys = ["candidateGameId", "rootId"], foreignKeys = [
    ForeignKey(entity = ReconciliationObservedScopeRow::class, parentColumns = ["candidateGameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["rootId"]), Index(value = ["generationId"])])
internal data class ReconciliationObservedRootRow(
    val candidateGameId: String,
    val rootId: String,
    val generationId: String,
    val rootAvailabilityRevision: Long,
    val receiptRevision: Long,
    val androidProfile: String,
    val providerAuthority: String,
    val treeDocumentId: String
)

@Entity(tableName = "reconciliation_observed_descriptor", primaryKeys = ["candidateGameId", "rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = ReconciliationObservedRootRow::class, parentColumns = ["candidateGameId", "rootId"], childColumns = ["candidateGameId", "rootId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ReconciliationObservedDescriptorRow(
    val candidateGameId: String,
    val rootId: String,
    val documentId: String,
    val observationDigest: String,
    val grammar: String,
    val descriptorEvidenceHash: String,
    val relationshipFingerprint: String
)

@Entity(tableName = "reconciliation_observed_proof", primaryKeys = ["candidateGameId", "firstRootId", "secondRootId"], foreignKeys = [
    ForeignKey(entity = ReconciliationObservedRootRow::class, parentColumns = ["candidateGameId", "rootId"], childColumns = ["candidateGameId", "firstRootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ReconciliationObservedRootRow::class, parentColumns = ["candidateGameId", "rootId"], childColumns = ["candidateGameId", "secondRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["candidateGameId", "secondRootId"])])
internal data class ReconciliationObservedProofRow(
    val candidateGameId: String,
    val firstRootId: String,
    val secondRootId: String,
    val relation: String,
    val proofKind: String,
    val proofRevision: Long,
    val firstAvailabilityRevision: Long,
    val secondAvailabilityRevision: Long
)

/** Immutable classification evidence only; it does not assign a platform or project a library row. */
@Entity(tableName = "classification_proposal", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["candidateGameId", "outcomeRevision", "proposalRevision"]), Index(value = ["outcomeKind", "proposalRevision"]), Index(value = ["mappingId", "expectedMappingRevision"])])
internal data class ClassificationProposalRow(@PrimaryKey val proposalId: String, val candidateGameId: String,
    val outcomeRevision: Long, val outcomeFingerprint: String, val sourceKind: String, val sourceVersion: String,
    val evidenceDigest: String, val variantScope: String?, val mappingScope: String, val expectedMappingRevision: Long?,
    val outcomeKind: String, val selectedPlatformId: String?, val proposalRevision: Long, val mappingId: String?)

@Entity(tableName = "classification_proposal_candidate", primaryKeys = ["proposalId", "ordinal"], foreignKeys = [
    ForeignKey(entity = ClassificationProposalRow::class, parentColumns = ["proposalId"], childColumns = ["proposalId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ClassificationProposalCandidateRow(val proposalId: String, val ordinal: Int, val platformId: String)

/** Immutable manual scope evidence; the revision history carries the active-or-cleared platform choice. */
@Entity(tableName = "manual_mapping", foreignKeys = [
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["sourceRootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ContentSetRow::class, parentColumns = ["setId"], childColumns = ["contentSetId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["sourceRootId", "scopeKind", "scopeTargetDigest"], unique = true), Index(value = ["contentSetId"])])
internal data class ManualMappingRow(@PrimaryKey val mappingId: String, val sourceRootId: String, val scopeKind: String,
    val scopeTargetDigest: String, val contentSetId: String?, val ancestorDocumentId: String?, val origin: String,
    /** Lower-case extension for a folder-and-extension choice (schema 47, IMPLEMENTATION-BASELINE-23); null otherwise. */
    val extension: String? = null)

@Entity(tableName = "manual_mapping_revision", primaryKeys = ["mappingId", "mappingRevision"], foreignKeys = [
    ForeignKey(entity = ManualMappingRow::class, parentColumns = ["mappingId"], childColumns = ["mappingId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["mappingId", "mappingRevision"]), Index(value = ["operationId"], unique = true)])
internal data class ManualMappingRevisionRow(val mappingId: String, val mappingRevision: Long, val operationId: String,
    val operationDigest: String, val selectedPlatformId: String?, val cleared: Boolean)

/** Two-sided immutable diagnostic evidence; it never selects or assigns a platform. */
@Entity(tableName = "classification_conflict", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ManualMappingRow::class, parentColumns = ["mappingId"], childColumns = ["mappingId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["candidateGameId", "outcomeRevision", "conflictRevision"]), Index(value = ["reason", "conflictRevision"]), Index(value = ["mappingId"])])
internal data class ClassificationConflictRow(@PrimaryKey val conflictId: String, val candidateGameId: String,
    val outcomeRevision: Long, val outcomeFingerprint: String, val reason: String, val mappingId: String?,
    val mappingScope: String?, val mappingRevision: Long?, val firstSourceKind: String, val firstSourceVersion: String,
    val firstEvidenceDigest: String, val secondSourceKind: String, val secondSourceVersion: String,
    val secondEvidenceDigest: String, val conflictRevision: Long)

@Entity(tableName = "classification_conflict_candidate", primaryKeys = ["conflictId", "side", "ordinal"], foreignKeys = [
    ForeignKey(entity = ClassificationConflictRow::class, parentColumns = ["conflictId"], childColumns = ["conflictId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ClassificationConflictCandidateRow(val conflictId: String, val side: String, val ordinal: Int, val platformId: String)

@Dao
internal interface LibraryIdentityDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addPlatform(row: PlatformRow)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addRoot(row: LibraryRootRow)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addGame(row: GameIdentityRow)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addSet(row: ContentSetRow)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addMember(row: ContentMemberRow)

    @Query("SELECT * FROM game_identity WHERE gameId = :gameId") suspend fun game(gameId: String): GameIdentityRow?
    @Query("UPDATE library_root SET availability = :availability, availabilityRevision = :revision WHERE rootId = :rootId AND availabilityRevision < :revision")
    suspend fun updateRootAvailability(rootId: String, availability: String, revision: Long): Int

    /** A suspended probe cannot overwrite a root that changed after its initial observation. */
    @Transaction
    suspend fun refreshRootAvailability(expected: LibraryRootRow, availability: String, revision: Long): Int {
        if (root(expected.rootId) != expected) return 0
        return updateRootAvailability(expected.rootId, availability, revision)
    }
    @Query("UPDATE library_root SET grantUri = :grantUri, availability = 'available', availabilityRevision = :revision WHERE rootId = :rootId AND grantUri IS NULL AND availabilityRevision < :revision")
    suspend fun bindRootGrant(rootId: String, grantUri: String, revision: Long): Int
    @Query("UPDATE library_root SET androidProfile = :androidProfile, providerAuthority = :providerAuthority, treeDocumentId = :treeDocumentId WHERE rootId = :rootId AND grantUri = :grantUri AND availability = 'available' AND availabilityRevision = :revision AND androidProfile IS NULL AND providerAuthority IS NULL AND treeDocumentId IS NULL")
    suspend fun bindRootIdentity(rootId: String, grantUri: String, revision: Long, androidProfile: String,
        providerAuthority: String, treeDocumentId: String): Int
    @Query("UPDATE library_root SET grantUri = :replacementUri, availability = 'available', availabilityRevision = :revision WHERE rootId = :rootId AND grantUri = :expectedUri AND availabilityRevision < :revision AND androidProfile = :androidProfile AND providerAuthority = :providerAuthority AND treeDocumentId = :treeDocumentId")
    suspend fun rebindValidatedRootGrant(rootId: String, expectedUri: String, replacementUri: String, revision: Long,
        androidProfile: String, providerAuthority: String, treeDocumentId: String): Int
    @Query("SELECT * FROM library_root WHERE rootId = :rootId") suspend fun root(rootId: String): LibraryRootRow?
    @Query("SELECT * FROM content_member WHERE setId = :setId ORDER BY ordinal") suspend fun members(setId: String): List<ContentMemberRow>
}

@Database(
    entities = [StoreMeta::class, UserField::class, OperationReceipt::class, UndoOperation::class, UndoField::class,
        ManagedAsset::class, AssetImportRow::class, AssetReference::class,
        PresetRow::class, PresetSnapshotRow::class, PresetFieldRow::class, EditorDraftRow::class, EditorDraftFieldRow::class,
        NavigationMeta::class, NavigationCheckpointRow::class, NavigationReceiptRow::class,
        ProviderMeta::class, ProviderConnectionRow::class, ProviderReceiptRow::class,
        PlatformRow::class, LibraryRootRow::class, GameIdentityRow::class, LocalLibraryIdentityRow::class, LocalLibrarySourceIdentityRow::class, ContentSetRow::class, ContentMemberRow::class, ContentTrackRow::class,
        ScanGenerationRow::class, ScanFrontierRow::class, ScanObservationRow::class,
        ScanDescriptorObservationRow::class, ScanDescriptorObservationStateRow::class,
        ScanAdmissionMetaRow::class, ScanAdmissionCheckpointRow::class, ScanPublicationReceiptRow::class,
        LibraryRootRegistryRow::class, ProjectionEvidenceEpochRow::class, ScanActionRow::class, ScanActionRootRow::class,
        DescriptorBatchRootRow::class, DescriptorBatchItemRow::class,
        LibraryPreparationRow::class, LibraryPreparationItemRow::class, LibraryPreparationProofRow::class, LibraryPreparationProofClaimRow::class,
        LibraryBrowseEpochRow::class, LibraryBrowseBuildRow::class, LibraryBrowseEntryRow::class, LibraryBrowseHeadRow::class,
        LibraryBrowseChoiceCountRow::class, SourceFormatEvidenceRow::class, DisplayArrangementRow::class, ScanRootLabelRow::class, MappingDisputeAckRow::class, PublicationBasisRow::class,
        LibraryRootIncludeRow::class, LibraryRootCoverRow::class, ScanGenerationIncludeRow::class, ScanActionFreshRow::class, ScanRateRow::class,
        LibraryClearRow::class, LibraryClearGameStateRow::class, LibraryClearMappingRow::class,
        LibraryGameStateRow::class, LibraryGameStateEpochRow::class, LibraryGameStateReceiptRow::class, LibraryGameStateUndoRow::class,
        LibraryProjectionSelectionRow::class, LibraryProjectionSelectedCoverageRow::class,
        LibraryProjectionEpochRow::class, LibraryProjectionBuildRow::class, LibraryProjectionRootRow::class, LibraryProjectionInputRow::class, LibraryProjectionEntryRow::class, LibraryProjectionCoverageRow::class, LibraryProjectionCountRow::class, LibraryProjectionHeadRow::class, LibraryProjectionEntryEvidenceRow::class,
        RootScopeRelationRow::class, RootReconciliationProvenanceRow::class, DescriptorReconciliationProvenanceRow::class, ReconciliationOutcomeRow::class,
        ReconciliationObservedScopeRow::class, ReconciliationObservedRootRow::class, ReconciliationObservedDescriptorRow::class, ReconciliationObservedProofRow::class,
        ClassificationProposalRow::class, ClassificationProposalCandidateRow::class,
        ManualMappingRow::class, ManualMappingRevisionRow::class,
        ClassificationConflictRow::class, ClassificationConflictCandidateRow::class, LaunchRecordRow::class, GameEmulatorChoiceRow::class,
        SystemEmulatorChoiceRow::class, LaunchChoiceReceiptRow::class, ControllerLayoutRow::class,
        UserGameGenreRow::class, UserGameGenreMemberRow::class, UserGameGenreReceiptRow::class,
        SourceGenreMetaRow::class, SourceGenreAuthorityRow::class, SourceGameGenreRow::class, SourceGameGenreMemberRow::class,
        LibraryMembershipEpochRow::class, LibraryFolderChoiceEpochRow::class, GameProviderInstanceRow::class,
        GameProviderTargetRow::class, GameProviderPreferenceRow::class, GameProviderReceiptRow::class,
        LibrarySelectionContextRow::class, LibrarySelectionTargetRow::class, LibrarySelectionReceiptRow::class,
        LibraryCaptureJobRow::class, LibraryCaptureTargetRow::class, ScrapeRunJobRow::class, ScrapeRunItemRow::class,
        LibraryFavoriteJobRow::class, LibraryFavoriteOutcomeRow::class, LibraryFavoriteReceiptRow::class,
        LibraryCollectionRow::class, LibraryCollectionMemberRow::class, LibraryCollectionEpochRow::class,
        LibraryCollectionReceiptRow::class, GameLibraryBirthRow::class, GameProviderLibraryBindingRow::class,
    UnifiedLibraryEpochRow::class, UnifiedLibraryBuildRow::class, UnifiedLibraryEntryRow::class,
    UnifiedLibraryKindRow::class, UnifiedLibraryHeadRow::class,
    HistorySessionRow::class, HistoryMarkRow::class, HistoryMetaRow::class,
    GameScreenOrderRow::class, GameScreenOrderReceiptRow::class, GameContentHashRow::class, GameAliasRow::class,
    GameLibraryArrivalRow::class, LibraryAliasEpochRow::class,
    ScanPlatformPartitionRow::class, ScanPartitionGameRow::class, ScanPartitionDescriptorEdgeRow::class],
    version = 74,
    exportSchema = true,
)
internal abstract class StoreDatabase : RoomDatabase() {
    private var connectionOwner: OwnedSqliteDriver? = null

    /** Factory-only attachment before the lazy Room instance escapes or opens any connections. */
    internal fun ownConnections(driver: OwnedSqliteDriver) {
        check(connectionOwner == null)
        connectionOwner = driver
    }

    internal abstract fun libraryIdentity(): LibraryIdentityDao

    /** Callers drain their writer/queue first; also close connections never admitted to Room's pool. */
    override fun close() {
        try { super.close() } finally { connectionOwner?.close() }
    }
}
