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

/** Original canonical admission date; source changes never create a new birth or replace this date. */
@Entity(tableName = "game_library_birth", foreignKeys = [
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT)])
internal data class GameLibraryBirthRow(@PrimaryKey val gameId: String, val firstSeenMillis: Long,
    val birthRevision: Long)

/** Exact provider game group, independent of title, target component and ROM scan generations. */
@Entity(tableName = "game_provider_library_binding", primaryKeys = ["instanceId", "gameItemId"], foreignKeys = [
    ForeignKey(entity = GameProviderInstanceRow::class, parentColumns = ["instanceId"],
        childColumns = ["instanceId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = GameIdentityRow::class, parentColumns = ["gameId"], childColumns = ["gameId"],
        onDelete = ForeignKey.RESTRICT)], indices = [Index(value = ["gameId"])])
internal data class GameProviderLibraryBindingRow(val instanceId: String, val gameItemId: String,
    val gameId: String, val bindingRevision: Long)
