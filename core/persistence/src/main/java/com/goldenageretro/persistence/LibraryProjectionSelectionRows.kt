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

/** Flattened chosen evidence and bounded retention work; no source mutation or publication authority from a row alone. */
@Entity(tableName = "library_projection_selection", primaryKeys = ["buildId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionBuildRow::class, parentColumns = ["buildId"], childColumns = ["buildId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionEntryRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["originBuildId", "gameId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["originBuildId", "gameId"]),
    Index(value = ["buildId", "pending", "gameId"]),
])
internal data class LibraryProjectionSelectionRow(
    val buildId: String,
    val gameId: String,
    val originBuildId: String,
    val mode: String,
    val reason: String?,
    val unavailable: Long,
    val pending: Long,
    val afterNeighborId: String?,
)

/** Indexed chosen graph edges pin exact immutable base coverage, independently of later live scan validity. */
@Entity(tableName = "library_projection_selected_coverage", primaryKeys = ["buildId", "parentGameId", "ordinal"], foreignKeys = [
    ForeignKey(entity = LibraryProjectionSelectionRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["buildId", "parentGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionSelectionRow::class, parentColumns = ["buildId", "gameId"], childColumns = ["buildId", "targetGameId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = LibraryProjectionCoverageRow::class, parentColumns = ["buildId", "parentGameId", "ordinal"], childColumns = ["originBuildId", "parentGameId", "ordinal"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["buildId", "targetGameId", "parentGameId", "ordinal"]),
    Index(value = ["originBuildId", "parentGameId", "ordinal"]),
])
internal data class LibraryProjectionSelectedCoverageRow(
    val buildId: String,
    val parentGameId: String,
    val ordinal: Long,
    val originBuildId: String,
    val targetGameId: String?,
)
