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

/** Retained user-owned identity; inactivity never deletes metadata or memberships. */
@Entity(tableName = "library_collection", indices = [Index(value = ["position", "collectionId"])])
internal data class LibraryCollectionRow(@PrimaryKey val collectionId: String, val name: String,
    val draftName: String, val nameRevision: Long, val draftRevision: Long, val revision: Long,
    val position: Long, val orderRevision: Long, val active: Boolean, val activeRevision: Long,
    val createdAtMillis: Long)

/** A retained pair tombstone prevents stale remove/re-add from resetting its edit revision. */
@Entity(tableName = "library_collection_member", primaryKeys = ["collectionId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryCollectionRow::class, parentColumns = ["collectionId"],
        childColumns = ["collectionId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["gameId"]),
        Index(value = ["collectionId", "present", "gameId"])])
internal data class LibraryCollectionMemberRow(val collectionId: String, val gameId: String,
    val identityLinkRevision: Long, val present: Boolean, val revision: Long)

/** Separate verified user-data clock, never a scan/provider-owned field. */
@Entity(tableName = "library_collection_epoch")
internal data class LibraryCollectionEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** Shared receipt retention removes its typed result in the same transaction; no independent stale receipt. */
@Entity(tableName = "library_collection_receipt", foreignKeys = [
    ForeignKey(entity = OperationReceipt::class, parentColumns = ["operationId"],
        childColumns = ["operationId"], onDelete = ForeignKey.CASCADE)], indices = [Index(value = ["collectionId"])])
internal data class LibraryCollectionReceiptRow(@PrimaryKey val operationId: String, val collectionId: String,
    val digest: String, val fieldKind: String, val resultRevision: Long, val outcome: String)
