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

/** Rebuildable local choice totals; only a published browse head can make these visible. */
@Entity(tableName = "library_browse_choice_count", primaryKeys = ["browseId", "scopeKind", "scopeId"],
    foreignKeys = [ForeignKey(entity = LibraryBrowseBuildRow::class, parentColumns = ["browseId"],
        childColumns = ["browseId"], onDelete = ForeignKey.RESTRICT)])
internal data class LibraryBrowseChoiceCountRow(
    val browseId: String,
    val scopeKind: String,
    val scopeId: String,
    val choiceEpoch: Long,
    val sourceCount: Long,
    val sourceUnavailable: Long,
    val sourceUnclassified: Long,
    val favoriteCount: Long,
    val favoriteUnavailable: Long,
    val favoriteUnclassified: Long,
    val hiddenCount: Long,
    val hiddenUnavailable: Long,
    val hiddenUnclassified: Long,
    val favoriteHiddenCount: Long,
    val favoriteHiddenUnavailable: Long,
    val favoriteHiddenUnclassified: Long,
)
