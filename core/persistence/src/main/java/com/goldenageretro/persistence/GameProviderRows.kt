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

/** Source identity/configuration clock; credentials and live discovery authorization have different owners. */
@Entity(tableName = "game_provider_instance")
internal data class GameProviderInstanceRow(
    @PrimaryKey val instanceId: String, val kind: String, val label: String, val configurationRevision: Long,
)

/** Presence observation only. Imports cannot delete targets or change a user's preferred target. */
@Entity(tableName = "game_provider_target", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameProviderInstanceRow::class, parentColumns = ["instanceId"], childColumns = ["instanceId"],
        onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["instanceId", "itemId"], unique = true), Index(value = ["gameId"]),
    Index(value = ["targetId", "gameId"], unique = true)])
internal data class GameProviderTargetRow(
    @PrimaryKey val targetId: String, val gameId: String, val instanceId: String, val itemId: String,
    val observedLabel: String, val locator: ByteArray, val locatorDigest: String,
    val configurationRevision: Long, val observationRevision: Long,
)

/** Null is an explicit durable unset. A missing row has initial revision zero; availability cannot clear it. */
@Entity(tableName = "game_provider_preference", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameProviderTargetRow::class, parentColumns = ["targetId", "gameId"],
        childColumns = ["targetId", "gameId"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["targetId", "gameId"])])
internal data class GameProviderPreferenceRow(
    @PrimaryKey val gameId: String, val targetId: String?, val identityLinkRevision: Long, val choiceRevision: Long,
)

/** Supplemental outcome in the existing bounded receipt epoch; retirement retains catalogs and choices. */
@Entity(tableName = "game_provider_receipt", foreignKeys = [
    ForeignKey(entity = OperationReceipt::class, parentColumns = ["operationId"], childColumns = ["operationId"],
        onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameProviderInstanceRow::class, parentColumns = ["instanceId"], childColumns = ["instanceId"],
        onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameProviderTargetRow::class, parentColumns = ["targetId"], childColumns = ["targetId"],
        onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["gameId"]), Index(value = ["instanceId"]), Index(value = ["targetId"])])
internal data class GameProviderReceiptRow(
    @PrimaryKey val operationId: String, val kind: String, val gameId: String?, val instanceId: String?,
    val targetId: String?, val resultRevision: Long, val committedAtMillis: Long,
)
