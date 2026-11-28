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
import androidx.room.execSQL
import java.util.UUID

internal data class KnownReceipt(val digest: String, val epoch: Long, val revision: Long)

/** Shared by field edits and explicit journal adoption, inside the same qualified transaction. */
internal object OperationReceipts {
    private const val BYTES = 124L
    private const val MAX_EXTRA_BYTES = 16_384L

    private fun bytes(extraBytes: Long): Long {
        require(extraBytes in 0..MAX_EXTRA_BYTES)
        return BYTES + extraBytes
    }

    /** Read-only capacity guard for explicit history retirement; it must not trigger epoch rollover. */
    fun hasCapacity(meta: StoreMeta, extraBytes: Long, copies: Int): Boolean {
        require(copies in 1..2)
        val required = Math.multiplyExact(bytes(extraBytes), copies.toLong())
        return meta.epoch > meta.retiredThrough && meta.receiptCount <= 50_000L - copies &&
            meta.receiptBytes <= 32L * 1024 * 1024 - required
    }
    suspend fun find(db: PooledConnection, id: UUID): KnownReceipt? = db.usePrepared(
        "SELECT digest, epoch, revision FROM operation_receipt WHERE operationId = ?",
    ) {
        it.bindText(1, id.toString())
        if (it.step()) KnownReceipt(it.getText(0), it.getLong(1), it.getLong(2)) else null
    }

    suspend fun admit(db: PooledConnection, meta: StoreMeta, epoch: Long, extraBytes: Long = 0): Boolean {
        val encodedBytes=bytes(extraBytes)
        if (meta.epoch != epoch || epoch <= meta.retiredThrough) return false
        if (meta.receiptCount >= 50_000 || meta.receiptBytes > 32L * 1024 * 1024 - encodedBytes) {
            check(meta.epoch < Long.MAX_VALUE)
            db.execSQL("DELETE FROM library_game_state_receipt")
            db.execSQL("DELETE FROM operation_receipt")
            db.usePrepared("UPDATE store_meta SET epoch = ?, retiredThrough = ?, receiptCount = 0, receiptBytes = 0 WHERE id = 1") {
                it.bindLong(1, meta.epoch + 1); it.bindLong(2, meta.epoch); it.step()
            }
            return false
        }
        return true
    }

    suspend fun record(db: PooledConnection, id: UUID, digest: String, epoch: Long,
        revision: Long, extraBytes: Long = 0) {
        val encodedBytes=bytes(extraBytes)
        db.usePrepared("INSERT INTO operation_receipt(operationId, digest, epoch, revision, encodedBytes) VALUES (?, ?, ?, ?, ?)") {
            it.bindText(1, id.toString()); it.bindText(2, digest); it.bindLong(3, epoch)
            it.bindLong(4, revision); it.bindLong(5, encodedBytes); it.step()
        }
        db.usePrepared("UPDATE store_meta SET revision = ?, receiptCount = receiptCount + 1, receiptBytes = receiptBytes + ? WHERE id = 1") {
            it.bindLong(1, revision); it.bindLong(2, encodedBytes); it.step()
        }
    }
}
