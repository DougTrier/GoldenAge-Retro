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
import androidx.sqlite.SQLiteStatement
import java.security.MessageDigest
import java.util.UUID

internal enum class NavigationAction { Put, Forget }
internal data class NavigationCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val slot: NavigationSlot, val expectedRevision: Long, val action: NavigationAction,
    val payload: NavigationPayload? = null) {
    fun digest(): String {
        require(epoch > 0 && expectedRevision >= 0)
        when (action) {
            NavigationAction.Put -> {
                require(payload != null && payload.size in 8..NavigationCodec.MAX_BYTES)
                val decoded = NavigationCodec.decode(payload.bytes())
                require(decoded is NavigationDecoded.State && decoded.value.kind == slot.kind)
            }
            NavigationAction.Forget -> require(payload == null && expectedRevision > 0)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        // Fixed grammar and line boundaries; data bytes follow all metadata.
        digest.update("navigation1\n$generation\n$epoch\n$operationId\n${slot.workspaceId}\n${slot.surface.name}\n${slot.kind.name}\n$expectedRevision\n${action.name}\n".toByteArray(Charsets.UTF_8))
        payload?.let { digest.update(it.bytes()) }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal sealed interface NavigationResult {
    data class Durable(val operationId: UUID, val revision: Long) : NavigationResult
    data class Conflict(val actualRevision: Long) : NavigationResult
    data class Coalesced(val replacementOperationId: UUID) : NavigationResult
    data class PredecessorFailed(val operationId: UUID) : NavigationResult
    data object WrongGeneration : NavigationResult
    data object OutcomeExpired : NavigationResult
    data object OperationIdReused : NavigationResult
    data object Invalid : NavigationResult
    data object Capacity : NavigationResult
    data object Busy : NavigationResult
    data object CannotReplace : NavigationResult
    data object Closed : NavigationResult
    data object RecoveryRequired : NavigationResult
    data object OutcomeUnknown : NavigationResult
}

internal data class NavigationStatus(val generation: UUID, val revision: Long, val epoch: Long)
internal data class NavigationSummary(val slot: NavigationSlot, val revision: Long)
// revision/decoded are both absent only when the slot does not exist. A failed decode is retained intent.
internal data class NavigationRead(val status: NavigationStatus, val revision: Long?, val decoded: NavigationDecoded?)

/** Only called within the store's qualified FULL writer transaction. This lane owns no user fields. */
internal object NavigationCheckpoints {
    const val MAX_SLOTS = 128
    private const val RECEIPT_BYTES = 124L
    private const val WHERE_SLOT = "workspaceId = ? AND surface = ? AND kind = ?"

    suspend fun metadata(db: PooledConnection): NavigationMeta {
        val existing = db.usePrepared("SELECT revision, epoch, retiredThrough, receiptCount, receiptBytes FROM navigation_meta WHERE id = 1") {
            if (it.step()) NavigationMeta(revision = it.getLong(0), epoch = it.getLong(1), retiredThrough = it.getLong(2),
                receiptCount = it.getLong(3), receiptBytes = it.getLong(4)) else null
        }
        if (existing != null) {
            check(existing.revision >= 0 && existing.epoch > 0 && existing.retiredThrough in 0 until existing.epoch)
            check(existing.receiptCount in 0..50_000 && existing.receiptBytes in 0..(32L * 1024 * 1024))
            return existing
        }
        db.usePrepared("SELECT (SELECT COUNT(*) FROM navigation_checkpoint) + (SELECT COUNT(*) FROM navigation_receipt)") {
            check(it.step() && it.getLong(0) == 0L)
        }
        db.execSQL("INSERT INTO navigation_meta VALUES(1, 0, 1, 0, 0, 0)")
        return NavigationMeta(revision = 0, epoch = 1, retiredThrough = 0, receiptCount = 0, receiptBytes = 0)
    }

    suspend fun status(db: PooledConnection, store: StoreMeta): NavigationStatus = metadata(db).status(store)
    private fun NavigationMeta.status(store: StoreMeta) = NavigationStatus(UUID.fromString(store.generation), revision, epoch)
    private fun SQLiteStatement.slot(slot: NavigationSlot, start: Int = 1) {
        bindText(start, slot.workspaceId.toString()); bindText(start + 1, slot.surface.name); bindText(start + 2, slot.kind.name)
    }

    suspend fun read(db: PooledConnection, store: StoreMeta, slot: NavigationSlot): NavigationRead {
        val meta = metadata(db)
        return db.usePrepared("SELECT revision, typeof(payload), length(CAST(payload AS BLOB)), substr(CAST(payload AS BLOB),1,32769) FROM navigation_checkpoint WHERE $WHERE_SLOT") {
            it.slot(slot)
            if (!it.step()) NavigationRead(meta.status(store), null, null)
            else {
                val revision = it.getLong(0); check(revision in 1..meta.revision)
                val decoded = if (it.getText(1) != "blob" || it.getLong(2) !in 8..NavigationCodec.MAX_BYTES) NavigationDecoded.Invalid
                    else NavigationCodec.decode(it.getBlob(3)).let { value ->
                        if (value is NavigationDecoded.State && value.value.kind != slot.kind) NavigationDecoded.Invalid else value
                    }
                NavigationRead(meta.status(store), revision, decoded)
            }
        }
    }

    suspend fun list(db: PooledConnection, workspace: UUID?, after: NavigationSlot?, limit: Int): List<NavigationSummary> {
        require(limit in 1..32 && (workspace == null || after == null || after.workspaceId == workspace))
        val meta = metadata(db)
        val clauses = buildList {
            if (workspace != null) add("workspaceId = ?")
            if (after != null) add("(workspaceId, surface, kind) > (?, ?, ?)")
        }
        val where = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
        return db.usePrepared("SELECT substr(workspaceId,1,37), substr(surface,1,16), substr(kind,1,16), revision FROM navigation_checkpoint$where ORDER BY workspaceId, surface, kind LIMIT ?") {
            var index = 1
            if (workspace != null) it.bindText(index++, workspace.toString())
            if (after != null) { it.slot(after, index); index += 3 }
            it.bindLong(index, limit.toLong())
            buildList {
                while (it.step()) {
                    val id = UUID.fromString(it.getText(0)); check(id.toString() == it.getText(0))
                    val slot = NavigationSlot(id, NavigationSurface.valueOf(it.getText(1)), CheckpointKind.valueOf(it.getText(2)))
                    val revision = it.getLong(3); check(revision in 1..meta.revision)
                    add(NavigationSummary(slot, revision))
                }
            }
        }
    }

    suspend fun mutate(db: PooledConnection, store: StoreMeta, command: NavigationCommand, digest: String): NavigationResult {
        if (command.generation.toString() != store.generation) return NavigationResult.WrongGeneration
        val meta = metadata(db)
        val known = db.usePrepared("SELECT digest, epoch, revision FROM navigation_receipt WHERE operationId = ?") {
            it.bindText(1, command.operationId.toString())
            if (it.step()) KnownReceipt(it.getText(0), it.getLong(1), it.getLong(2)) else null
        }
        if (known != null) {
            check(known.epoch in 1..meta.epoch && known.revision in 1..meta.revision)
            return if (known.digest == digest && known.epoch == command.epoch)
                NavigationResult.Durable(command.operationId, known.revision) else NavigationResult.OperationIdReused
        }
        if (command.epoch != meta.epoch || command.epoch <= meta.retiredThrough) return NavigationResult.OutcomeExpired
        if (meta.receiptCount >= 50_000 || meta.receiptBytes + RECEIPT_BYTES > 32L * 1024 * 1024) {
            if (meta.epoch == Long.MAX_VALUE) return NavigationResult.Capacity
            rotate(db, meta)
            db.execSQL("DELETE FROM navigation_receipt")
            db.execSQL("UPDATE navigation_meta SET receiptCount = 0, receiptBytes = 0 WHERE id = 1")
            return NavigationResult.OutcomeExpired
        }
        val current = db.usePrepared("SELECT revision FROM navigation_checkpoint WHERE $WHERE_SLOT") {
            it.slot(command.slot); if (it.step()) it.getLong(0).also { r -> check(r in 1..meta.revision) } else 0
        }
        if (current != command.expectedRevision) return NavigationResult.Conflict(current)
        if (meta.revision == Long.MAX_VALUE || (command.action == NavigationAction.Forget && meta.epoch == Long.MAX_VALUE)) return NavigationResult.Capacity
        if (current == 0L) {
            val count = db.usePrepared("SELECT COUNT(*) FROM navigation_checkpoint") { check(it.step()); it.getLong(0) }
            if (count >= MAX_SLOTS) return NavigationResult.Capacity
        }
        val revision = meta.revision + 1
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        when (command.action) {
            NavigationAction.Put -> db.usePrepared("INSERT INTO navigation_checkpoint(workspaceId, surface, kind, revision, payload) VALUES(?, ?, ?, ?, ?) ON CONFLICT(workspaceId, surface, kind) DO UPDATE SET revision = excluded.revision, payload = excluded.payload") {
                it.slot(command.slot); it.bindLong(4, revision); it.bindBlob(5, requireNotNull(command.payload).bytes()); it.step()
            }
            NavigationAction.Forget -> {
                rotate(db, meta) // Retire absent-slot requests before reclaiming the slot; no unbounded tombstones.
                db.usePrepared("DELETE FROM navigation_checkpoint WHERE $WHERE_SLOT") { it.slot(command.slot); it.step() }
            }
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        db.usePrepared("INSERT INTO navigation_receipt VALUES(?, ?, ?, ?, ?)") {
            it.bindText(1, command.operationId.toString()); it.bindText(2, digest); it.bindLong(3, command.epoch)
            it.bindLong(4, revision); it.bindLong(5, RECEIPT_BYTES); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        db.usePrepared("UPDATE navigation_meta SET revision = ?, receiptCount = receiptCount + 1, receiptBytes = receiptBytes + ? WHERE id = 1") {
            it.bindLong(1, revision); it.bindLong(2, RECEIPT_BYTES); it.step()
        }
        return NavigationResult.Durable(command.operationId, revision)
    }

    private suspend fun rotate(db: PooledConnection, meta: NavigationMeta) {
        db.usePrepared("UPDATE navigation_meta SET epoch = ?, retiredThrough = ? WHERE id = 1") {
            it.bindLong(1, meta.epoch + 1); it.bindLong(2, meta.epoch); it.step()
        }
    }
}
