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

internal data class UndoEntry(
    val operationId: UUID,
    val revision: Long,
    val createdAtMillis: Long,
    val protectedRecovery: Boolean,
    val fields: Set<SettingKey>,
    val conflicts: Set<SettingKey>,
)

internal data class InverseField(val key: SettingKey, val before: FieldState, val afterRevision: Long)
internal data class RetainedUndo(val id: UUID, val revision: Long, val time: Long, val bytes: Long, val protected: Boolean)

/** Only called inside the qualified writer transaction; no independent writer or cleanup loop. */
internal object UndoJournal {
    const val MAX_BYTES = 16L * 1024 * 1024
    const val MAX_AGE = 14L * 24 * 60 * 60 * 1000

    /** The one clock Undo history is stamped and aged on in this process (baseline 530; INV-322). */
    private val clock by lazy { SteadyMillis(System::currentTimeMillis, android.os.SystemClock::elapsedRealtime) }

    /**
     * Now, for a write or read that stamps, ages or prunes Undo history (INV-322): on [SteadyMillis], so a clock set forward
     * while Goldenage runs never removes Undo early, and never below the newest entry already kept (the journal's own
     * high-water mark), so a clock set back never stamps new history older than what it follows.
     */
    suspend fun now(db: PooledConnection): Long = clock.now(newest(db))

    private suspend fun newest(db: PooledConnection): Long = db.usePrepared(
        "SELECT max(createdAtMillis) FROM undo_operation WHERE typeof(createdAtMillis)='integer'",
    ) { sql -> if (sql.step() && !sql.isNull(0)) sql.getLong(0) else 0L }

    suspend fun records(db: PooledConnection): List<RetainedUndo> = db.usePrepared(
        "SELECT CASE WHEN typeof(operationId)='text' AND length(CAST(operationId AS BLOB))=36 " +
            "THEN operationId ELSE NULL END," +
            "CASE WHEN typeof(commitRevision)='integer' THEN commitRevision ELSE NULL END," +
            "CASE WHEN typeof(createdAtMillis)='integer' THEN createdAtMillis ELSE NULL END," +
            "CASE WHEN typeof(encodedBytes)='integer' THEN encodedBytes ELSE NULL END," +
            "CASE WHEN typeof(protectedRecovery)='integer' THEN protectedRecovery ELSE NULL END " +
            "FROM undo_operation ORDER BY commitRevision DESC, operationId LIMIT 102",
    ) { sql ->
        buildList {
            while (sql.step()) {
                check(size < 101) { "Undo history exceeds its bounded capacity" }
                check(sql.getColumnType(0)==3 && (1..4).all { sql.getColumnType(it)==1 })
                val identity = sql.getText(0)
                val id = UUID.fromString(identity).also { check(it.toString()==identity) }
                val record = RetainedUndo(id, sql.getLong(1), sql.getLong(2), sql.getLong(3), sql.getLong(4) == 1L)
                check(record.revision > 0 && record.time >= 0 && record.bytes in 1..MAX_BYTES && sql.getLong(4) in 0L..1L)
                add(record)
            }
        }
    }

    suspend fun prune(db: PooledConnection, now: Long) {
        check(now >= 0)
        val retained = records(db)
        val pinned = retained.filter { !it.protected && LibraryFavoriteRows.pinned(db,it.id) }
        var count = pinned.size
        var bytes = pinned.fold(0L) { total,record -> Math.addExact(total,record.bytes) }
        check(count<=50 && bytes<=MAX_BYTES) { "Active Undo reservations exceed ordinary capacity" }
        var capacityReached = false
        val cutoff = (now - MAX_AGE).coerceAtLeast(0)
        val newestOrdinary = retained.firstOrNull { !it.protected && it !in pinned && it.time>cutoff }
        for (record in retained) {
            if (record.protected) continue
            if (record in pinned) continue // Expiry cannot delete unfinished recovery or silently fund another job.
            if (record.time <= cutoff) { delete(db, record.id); continue }
            if (count >= 50 || record.bytes > MAX_BYTES - bytes) capacityReached = true
            if (capacityReached) {
                check(record!=newestOrdinary) { "New Undo cannot fit beside active reservations" }
                delete(db, record.id)
            } else { count++; bytes += record.bytes }
        }
    }

    /** Purpose-specific parents must never be interpreted as settings inverse fields. */
    suspend fun settingsRecords(db: PooledConnection): List<RetainedUndo> = records(db).filter { row ->
        db.usePrepared("SELECT 1 FROM undo_field WHERE operationId=? LIMIT 1") {
            it.bindText(1,row.id.toString()); it.step()
        }
    }

    suspend fun fields(db: PooledConnection, id: UUID): List<InverseField> = db.usePrepared(
        "SELECT fieldKey, scope, type, beforeValue, beforeRevision, afterRevision FROM undo_field WHERE operationId = ? ORDER BY fieldKey LIMIT 65",
    ) { sql ->
        sql.bindText(1, id.toString())
        buildList {
            while (sql.step()) {
                check(size < 64)
                val key = SettingKey.entries.single { it.wire == sql.getText(0) }
                check(sql.getText(1) == "global" && sql.getText(2) == key.type)
                val value = key.decode(if (sql.isNull(3)) null else sql.getText(3))
                val before = sql.getLong(4)
                val after = sql.getLong(5)
                check(before >= 0 && after > before && (before != 0L || value == FieldValue.Unset))
                add(InverseField(key, FieldState(value, before), after))
            }
        }.also { check(it.isNotEmpty()) }
    }

    suspend fun record(db: PooledConnection, id: UUID, revision: Long, now: Long, fields: List<InverseField>) {
        check(fields.size in 1..64 && fields.map { it.key }.distinct().size == fields.size)
        // UTF-8 payload accounting: ID + three Longs + protection byte; per field
        // length-prefixed key/scope/type/value and two revision Longs. SQLite overhead is separate.
        val bytes = 36L + 3 * 8 + 1 + fields.sumOf {
            4L * 4 + it.key.wire.toByteArray().size + 6 + it.key.type.toByteArray().size +
                (it.before.value.encoded()?.toByteArray()?.size ?: 0) + 2 * 8
        }
        check(bytes <= MAX_BYTES)
        db.usePrepared("INSERT INTO undo_operation VALUES (?, ?, ?, ?, 0)") {
            it.bindText(1, id.toString()); it.bindLong(2, revision); it.bindLong(3, now); it.bindLong(4, bytes); it.step()
        }
        for (field in fields) db.usePrepared("INSERT INTO undo_field VALUES (?, ?, 'global', ?, ?, ?, ?)") {
            it.bindText(1, id.toString()); it.bindText(2, field.key.wire); it.bindText(3, field.key.type)
            field.before.value.encoded()?.let { value -> it.bindText(4, value) } ?: it.bindNull(4)
            it.bindLong(5, field.before.revision); it.bindLong(6, field.afterRevision); it.step()
        }
        for (field in fields) AssetOwnership.undo(db, id, field.key, field.before.value)
        prune(db, now)
    }

    suspend fun protect(db: PooledConnection, target: RetainedUndo): Boolean {
        if (target.protected) return true
        val protected = records(db).filter { it.protected }
        val bytes = protected.fold(0L) { total, record -> Math.addExact(total, record.bytes) }
        if (protected.size >= 50 || target.bytes > MAX_BYTES - bytes) return false
        db.usePrepared("UPDATE undo_operation SET protectedRecovery = 1 WHERE operationId = ?") {
            it.bindText(1, target.id.toString()); it.step()
        }
        return true
    }

    suspend fun delete(db: PooledConnection, id: UUID) {
        AssetOwnership.removeUndo(db, id)
        db.usePrepared("DELETE FROM undo_operation WHERE operationId = ?") { it.bindText(1, id.toString()); it.step() }
    }
}
