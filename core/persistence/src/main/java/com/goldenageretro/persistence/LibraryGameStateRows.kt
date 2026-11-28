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
import androidx.room.PrimaryKey

/** User-owned values; null is unset, while false is an explicit choice. */
@Entity(tableName="library_game_state", foreignKeys=[ForeignKey(entity=GameIdentityRow::class,
    parentColumns=["gameId"],childColumns=["gameId"],onDelete=ForeignKey.RESTRICT)])
internal data class LibraryGameStateRow(@PrimaryKey val gameId: String, val favorite: Boolean?,
    val hidden: Boolean?, val identityLinkRevision: Long, val favoriteRevision: Long,
    val hiddenRevision: Long, val stateRevision: Long)

/** An independent mutation clock, separate from source and rebuildable browse output. */
@Entity(tableName="library_game_state_epoch")
internal data class LibraryGameStateEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** Durable single-target operation identity; retention and Undo are owned by the future writer. */
@Entity(tableName="library_game_state_receipt", foreignKeys=[ForeignKey(entity=GameIdentityRow::class,
    parentColumns=["gameId"],childColumns=["gameId"],onDelete=ForeignKey.RESTRICT)],
    indices=[Index(value=["gameId"])])
internal data class LibraryGameStateReceiptRow(@PrimaryKey val operationId: String, val gameId: String,
    val digest: String, val fieldKind: String, val identityLinkRevision: Long,
    val expectedFieldRevision: Long, val resultFieldRevision: Long, val resultStateRevision: Long,
    val committedAtMillis: Long, val encodedBytes: Long)

/** Exact single-field inverse, retained only through the shared bounded Undo journal. */
@Entity(tableName="library_game_state_undo", foreignKeys=[
    ForeignKey(entity=UndoOperation::class,parentColumns=["operationId"],childColumns=["operationId"],onDelete=ForeignKey.CASCADE),
    ForeignKey(entity=GameIdentityRow::class,parentColumns=["gameId"],childColumns=["gameId"],onDelete=ForeignKey.RESTRICT)],
    indices=[Index(value=["gameId"])])
internal data class LibraryGameStateUndoRow(@PrimaryKey val operationId: String, val gameId: String,
    val fieldKind: String, val beforeValue: Boolean?, val beforeFieldRevision: Long,
    val afterFieldRevision: Long, val identityLinkRevision: Long)
