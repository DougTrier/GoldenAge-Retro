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
import androidx.room.PooledConnection
import androidx.room.PrimaryKey

/**
 * A scan the user started with **Start fresh scan** (IMPLEMENTATION-BASELINE-35): it takes no fast path, carries no
 * earlier result and reads every header again. Kept with the action so the choice survives process death.
 */
@Entity(tableName = "scan_action_fresh", foreignKeys = [
    ForeignKey(entity = ScanActionRow::class, parentColumns = ["actionId"], childColumns = ["actionId"], onDelete = ForeignKey.RESTRICT),
])
internal data class ScanActionFreshRow(@PrimaryKey val actionId: String)

internal object ScanActionFresh {
    const val CREATE = "CREATE TABLE scan_action_fresh (actionId TEXT NOT NULL, PRIMARY KEY(actionId), " +
        "FOREIGN KEY(actionId) REFERENCES scan_action(actionId) ON UPDATE NO ACTION ON DELETE RESTRICT)"

    /** Idempotent; the action must exist. */
    suspend fun mark(db: PooledConnection, actionId: String) {
        db.usePrepared("INSERT OR IGNORE INTO scan_action_fresh(actionId) VALUES (?)") { it.bindText(1, actionId); it.step() }
    }
}
