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

/** Integrity clock for rebuildable browse output; it never owns source or user state. */
@Entity(tableName = "library_browse_epoch", primaryKeys = ["id"])
internal data class LibraryBrowseEpochRow(val id: Int, val revision: Long)

/** One candidate view of an exact immutable published library build and locale/version tuple. */
@Entity(tableName = "library_browse_build", primaryKeys = ["browseId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"],
        childColumns = ["sourceBuildId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["sourceBuildId"]), Index(value = ["activeSlot"], unique = true)])
internal data class LibraryBrowseBuildRow(
    val browseId: String,
    val ownerGeneration: String,
    val sourceBuildId: String,
    val sourceHeadRevision: Long,
    val localeTag: String,
    val sortVersion: String,
    val normalizerVersion: Long,
    val phase: String,
    val activeSlot: Int?,
    val afterGameId: String?,
    val buildRevision: Long,
    val outputRevision: Long,
    val scannedCount: Long,
    val visibleCount: Long,
    val unavailableCount: Long,
    val unclassifiedCount: Long,
)

/** One visible stable game, referencing exact historical source and base entry evidence. */
@Entity(tableName = "library_browse_entry", primaryKeys = ["browseId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryBrowseBuildRow::class, parentColumns = ["browseId"],
        childColumns = ["browseId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"],
        childColumns = ["originBuildId", "gameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = ScanObservationRow::class, parentColumns = ["generationId", "documentId"],
        childColumns = ["sourceGenerationId", "sourceDocumentId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["originBuildId", "gameId"]),
    Index(value = ["sourceGenerationId", "sourceDocumentId"]),
    Index(value = ["browseId", "unknownOrder", "sortKey", "gameId"]),
    Index(value = ["browseId", "alphaGroup", "unknownOrder", "sortKey", "gameId"]),
    Index(value = ["browseId", "platformId", "unknownOrder", "sortKey", "gameId", "unavailable"]),
    Index(value = ["browseId", "platformId", "alphaGroup", "unknownOrder", "sortKey", "gameId"])])
internal data class LibraryBrowseEntryRow(
    val browseId: String,
    val gameId: String,
    val originBuildId: String,
    val sourceGenerationId: String,
    val sourceDocumentId: String,
    val platformId: String?,
    val classification: String,
    val unavailable: Long,
    val displayTitle: String?,
    val titleOrigin: String,
    val normalizedTitle: String?,
    val alphaGroup: String?,
    val unknownOrder: Long,
    val sortKey: ByteArray?,
)

/** Only this pointer makes a complete browse generation visible. */
@Entity(tableName = "library_browse_head", primaryKeys = ["scopeKind"], foreignKeys = [
    ForeignKey(entity = LibraryBrowseBuildRow::class, parentColumns = ["browseId"],
        childColumns = ["browseId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["browseId"])])
internal data class LibraryBrowseHeadRow(val scopeKind: String, val browseId: String, val revision: Long)
