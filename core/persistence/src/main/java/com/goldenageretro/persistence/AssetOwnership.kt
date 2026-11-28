/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.UUID

/** Invoked only by the shared field/Undo transaction. No arbitrary external owner mutation API. */
internal object AssetOwnership {
    suspend fun validate(db: PooledConnection, generation: String, changes: List<FieldEdit>): EditResult? {
        for (change in changes) {
            val value = change.value as? FieldValue.Asset ?: continue
            val exists = db.usePrepared("SELECT 1 FROM managed_asset WHERE assetId = ?") {
                it.bindText(1, value.id.toString()); it.step()
            }
            if (!exists) return EditResult.AssetUnavailable
            val imported = change.importOperationId ?: continue
            val valid = db.usePrepared("SELECT generation, phase, assetId FROM asset_import WHERE operationId = ?") {
                it.bindText(1, imported.toString())
                it.step() && it.getText(0) == generation && it.getText(1) == "Registered" &&
                    !it.isNull(2) && it.getText(2) == value.id.toString()
            }
            if (!valid) return EditResult.ImportMismatch
        }
        return null
    }

    suspend fun current(db: PooledConnection, change: FieldEdit) {
        if (change.key.type != "asset") return
        db.usePrepared("DELETE FROM asset_reference WHERE ownerKind = 'Current' AND ownerId = 'global' AND slot = ?") {
            it.bindText(1, change.key.wire); it.step()
        }
        (change.value as? FieldValue.Asset)?.let { reference(db, "Current", "global", change.key, it.id) }
    }

    suspend fun undo(db: PooledConnection, id: UUID, key: SettingKey, value: FieldValue) {
        (value as? FieldValue.Asset)?.let { reference(db, "Undo", id.toString(), key, it.id) }
    }

    suspend fun removeUndo(db: PooledConnection, id: UUID) {
        db.usePrepared("DELETE FROM asset_reference WHERE ownerKind = 'Undo' AND ownerId = ?") {
            it.bindText(1, id.toString()); it.step()
        }
    }

    suspend fun handoff(db: PooledConnection, changes: List<FieldEdit>) {
        for (id in changes.mapNotNull { it.importOperationId }.distinct()) {
            db.usePrepared("UPDATE asset_import SET phase = 'Consumed' WHERE operationId = ? AND phase = 'Registered'") {
                it.bindText(1, id.toString()); it.step()
            }
        }
    }

    private suspend fun reference(db: PooledConnection, kind: String, owner: String, key: SettingKey, id: UUID) {
        db.usePrepared("INSERT INTO asset_reference(ownerKind, ownerId, slot, assetId) VALUES (?, ?, ?, ?)") {
            it.bindText(1, kind); it.bindText(2, owner); it.bindText(3, key.wire); it.bindText(4, id.toString()); it.step()
        }
    }
}
