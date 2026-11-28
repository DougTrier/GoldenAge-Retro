/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Derived publication epoch; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_epoch", primaryKeys = ["id"])
internal data class LibraryProjectionEpochRow(
    val id: Int,
    val revision: Long,
)

/** Derived publication build; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_build", primaryKeys = ["buildId"], foreignKeys = [
    ForeignKey(entity = ScanActionRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"], childColumns = ["priorBuildId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["actionId"]),
    Index(value = ["priorBuildId"]),
    Index(value = ["activeSlot"], unique = true),
])
internal data class LibraryProjectionBuildRow(
    val buildId: String,
    val ownerGeneration: String,
    val actionId: String,
    val preparationAttemptId: String,
    val actionRevision: Long,
    val registryRevision: Long,
    val nextScanSequence: Long,
    val sourceEvidenceRevision: Long,
    val preparationRevision: Long,
    val priorBuildId: String?,
    val priorHeadRevision: Long,
    val buildRevision: Long,
    val outputRevision: Long,
    val phase: String,
    val activeSlot: Int?,
    val afterRootId: String?,
    val afterDocumentId: String?,
    val afterGameId: String?,
    val currentGameId: String?,
    val afterOrdinal: Long?,
    val rootCount: Long,
    val inputCount: Long,
    val entryCount: Long,
    val coverageCount: Long,
    val reviewCount: Long,
    val processedCount: Long,
    val completeScope: Long,
    @ColumnInfo(defaultValue = "1") val projectionVersion: Long = 1,
)

/** Derived publication root; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_root", primaryKeys = ["buildId", "rootId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"], childColumns = ["buildId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryRootRow::class, parentColumns = ["rootId"], childColumns = ["rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["rootId"]),
    Index(value = ["generationId"]),
])
internal data class LibraryProjectionRootRow(
    val buildId: String,
    val rootId: String,
    val generationId: String?,
    val availabilityRevision: Long,
    val receiptRevision: Long?,
    val availability: String,
    val disposition: String,
)

/** Derived publication input; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_input", primaryKeys = ["buildId", "rootId", "documentId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionRootRow::class, parentColumns = ["buildId", "rootId"], childColumns = ["buildId", "rootId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanObservationRow::class, parentColumns = ["generationId", "documentId"], childColumns = ["generationId", "documentId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionRootRow::class, parentColumns = ["buildId", "rootId"], childColumns = ["buildId", "ownerRootId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["generationId", "documentId"]),
    Index(value = ["gameId"]),
    Index(value = ["buildId", "ownerRootId"]),
])
internal data class LibraryProjectionInputRow(
    val buildId: String,
    val rootId: String,
    val documentId: String,
    val generationId: String,
    val rootAvailabilityRevision: Long,
    val receiptRevision: Long,
    val kind: String,
    val reason: String?,
    val gameId: String?,
    val ownerRootId: String?,
)

/** Derived publication entry; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_entry", primaryKeys = ["buildId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionInputRow::class, parentColumns = ["buildId", "rootId", "documentId"], childColumns = ["buildId", "rootId", "documentId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ReconciliationOutcomeRow::class, parentColumns = ["candidateGameId"], childColumns = ["candidateGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanGenerationRow::class, parentColumns = ["generationId"], childColumns = ["generationId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = PlatformRow::class, parentColumns = ["platformId"], childColumns = ["platformId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["buildId", "rootId", "documentId"]),
    Index(value = ["gameId"]),
    Index(value = ["candidateGameId"]),
    Index(value = ["generationId"]),
    Index(value = ["platformId"]),
    Index(value = ["buildId", "disposition", "gameId"]),
    Index(value = ["buildId", "platformId", "gameId"]),
])
internal data class LibraryProjectionEntryRow(
    val buildId: String,
    val gameId: String,
    val rootId: String,
    val documentId: String,
    val generationId: String,
    val candidateGameId: String?,
    val disposition: String,
    val classification: String,
    val platformId: String?,
    val mappingId: String?,
    val mappingRevision: Long?,
    val unavailable: Long,
    val reason: String?,
)

/** Derived publication coverage; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_coverage", primaryKeys = ["buildId", "parentGameId", "ordinal"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["buildId", "parentGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["buildId", "targetGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ReconciliationOutcomeRow::class, parentColumns = ["candidateGameId"], childColumns = ["childCandidateGameId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["buildId", "targetGameId", "qualified", "parentGameId"]),
    Index(value = ["childCandidateGameId"]),
])
internal data class LibraryProjectionCoverageRow(
    val buildId: String,
    val parentGameId: String,
    val ordinal: Long,
    val documentId: String,
    val targetGameId: String?,
    val childCandidateGameId: String?,
    val role: String,
    val qualified: Long,
)

/** Derived publication count; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_count", primaryKeys = ["buildId", "scopeKind", "scopeId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"], childColumns = ["buildId"], onDelete = ForeignKey.RESTRICT),
])
internal data class LibraryProjectionCountRow(
    val buildId: String,
    val scopeKind: String,
    val scopeId: String,
    val entryCount: Long,
    val unavailableCount: Long,
    val unclassifiedCount: Long,
    val reviewObservationCount: Long,
)

/** Derived publication head; semantic authority remains with the checked writer. */
@Entity(tableName = "library_projection_head", primaryKeys = ["sourceKind"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"], childColumns = ["buildId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["buildId"]),
])
internal data class LibraryProjectionHeadRow(
    val sourceKind: String,
    val buildId: String,
    val revision: Long,
)

