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

/** Invoked only after independent command authorization inside the qualified FULL transaction. */
internal object FieldTransactions {
    suspend fun read(db: PooledConnection, key: SettingKey): FieldState = db.usePrepared(
        "SELECT type, value, revision FROM user_field WHERE fieldKey = ? AND scope = 'global'",
    ) {
        it.bindText(1, key.wire)
        if (!it.step()) FieldState(null, 0) else {
            check(it.getText(0) == key.type)
            val value = key.decode(if (it.isNull(1)) null else it.getText(1))
            FieldState(value, it.getLong(2))
        }
    }

    suspend fun commit(db: PooledConnection, meta: StoreMeta, operationId: UUID, digest: String,
        changes: List<FieldEdit>, now: Long, target: RetainedUndo? = null): EditResult {
        check(changes.size <= 64 && changes.map { it.key }.distinct().size == changes.size)
        check(changes.all { it.key.accepts(it.value) && it.expectedRevision >= 0 })
        AssetOwnership.validate(db, meta.generation, changes)?.let { return it }
        val previous = mutableMapOf<SettingKey, FieldState>()
        for (change in changes) {
            val current = read(db, change.key)
            check(current.revision in 0..meta.revision)
            previous[change.key] = current
            if (current.revision != change.expectedRevision) {
                if (target != null && !UndoJournal.protect(db, target)) return EditResult.RecoveryCapacity
                return EditResult.Conflict(change.key, current.revision)
            }
        }
        check(meta.revision < Long.MAX_VALUE)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        val revision = meta.revision + 1
        for (change in changes) {
            db.usePrepared("INSERT INTO user_field(fieldKey, scope, type, value, revision) VALUES (?, 'global', ?, ?, ?) ON CONFLICT(fieldKey, scope) DO UPDATE SET type = excluded.type, value = excluded.value, revision = excluded.revision") {
                it.bindText(1, change.key.wire); it.bindText(2, change.key.type)
                change.value.encoded()?.let { value -> it.bindText(3, value) } ?: it.bindNull(3)
                it.bindLong(4, revision); it.step()
            }
            AssetOwnership.current(db, change)
            TransactionProbe.reached(TransactionStep.AfterFieldWrite)
        }
        AssetOwnership.handoff(db, changes)
        if (target != null) UndoJournal.delete(db, target.id)
        if (changes.isNotEmpty()) UndoJournal.record(db, operationId, revision, now,
            changes.map { InverseField(it.key, previous.getValue(it.key), revision) })
        OperationReceipts.record(db, operationId, digest, meta.epoch, revision)
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        return EditResult.Durable(operationId, revision)
    }
}
