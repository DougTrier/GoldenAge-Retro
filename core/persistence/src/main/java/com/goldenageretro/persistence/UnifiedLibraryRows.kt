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

/** Rebuildable unified output clock; never the canonical game or durable user-state authority. */
@Entity(tableName = "unified_library_epoch", primaryKeys = ["id"])
internal data class UnifiedLibraryEpochRow(val id: Int, val revision: Long)

/** Candidate membership and exact source snapshot; only a published head becomes visible. */
@Entity(tableName = "unified_library_build", primaryKeys = ["indexId"],
    indices = [Index(value = ["activeSlot"], unique = true)])
internal data class UnifiedLibraryBuildRow(
    val indexId: String,
    val ownerGeneration: String,
    val sourceEpoch: Long,
    val sourceStoreRevision: Long,
    val sourceBrowseId: String?,
    val sourceBrowseHeadRevision: Long?,
    val sourceBrowseClock: Long,
    val sourceMembershipRevision: Long,
    val localeTag: String,
    val sortVersion: String,
    val normalizerVersion: Long,
    val phase: String,
    val activeSlot: Int?,
    val afterGameId: String?,
    val buildRevision: Long,
    val outputRevision: Long,
    val gameCount: Long,
    val localCount: Long,
    val providerOnlyCount: Long,
    val providerKindCount: Long,
)

/** One canonical release; provider entries have no fabricated ROM locator or availability flag. */
@Entity(tableName = "unified_library_entry", primaryKeys = ["indexId", "gameId"], foreignKeys = [
    ForeignKey(entity = UnifiedLibraryBuildRow::class, parentColumns = ["indexId"],
        childColumns = ["indexId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"],
        childColumns = ["gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"],
        childColumns = ["originBuildId", "gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanObservationRow::class, parentColumns = ["generationId", "documentId"],
        childColumns = ["sourceGenerationId", "sourceDocumentId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["gameId"]), Index(value = ["originBuildId", "gameId"]),
    Index(value = ["sourceGenerationId", "sourceDocumentId"]),
    Index(value = ["indexId", "unknownOrder", "sortKey", "gameId"]),
    Index(value = ["indexId", "alphaGroup", "unknownOrder", "sortKey", "gameId"]),
    Index(value = ["indexId", "platformId", "unknownOrder", "sortKey", "gameId"]),
    Index(value = ["indexId", "platformId", "alphaGroup", "unknownOrder", "sortKey", "gameId"])])
internal data class UnifiedLibraryEntryRow(
    val indexId: String,
    val gameId: String,
    val identityLinkRevision: Long,
    val origin: String,
    val originBuildId: String?,
    val sourceGenerationId: String?,
    val sourceDocumentId: String?,
    val firstSeenMillis: Long?,
    val providerKindCount: Long,
    val platformId: String?,
    val classification: String,
    val unavailable: Long?,
    val displayTitle: String?,
    val titleOrigin: String,
    val normalizedTitle: String?,
    val alphaGroup: String?,
    val unknownOrder: Long,
    val sortKey: ByteArray?,
)

/** Indexed provider filtering under the same canonical row, without target availability inference. */
@Entity(tableName = "unified_library_kind", primaryKeys = ["indexId", "gameId", "kind"], foreignKeys = [
    ForeignKey(entity = UnifiedLibraryEntryRow::class, parentColumns = ["indexId", "gameId"],
        childColumns = ["indexId", "gameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["indexId", "kind", "gameId"])])
internal data class UnifiedLibraryKindRow(val indexId: String, val gameId: String, val kind: String)

/** Atomic pointer; incomplete candidates never replace the prior complete view. */
@Entity(tableName = "unified_library_head", primaryKeys = ["scopeKind"], foreignKeys = [
    ForeignKey(entity = UnifiedLibraryBuildRow::class, parentColumns = ["indexId"],
        childColumns = ["indexId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["indexId"])])
internal data class UnifiedLibraryHeadRow(val scopeKind: String, val indexId: String, val revision: Long)
