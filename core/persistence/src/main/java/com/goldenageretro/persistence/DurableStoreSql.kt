/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.util.Log
import androidx.room.PooledConnection
import androidx.room.Transactor
import androidx.room.execSQL
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Low-level SQLite writer qualification, metadata initialization, bulk scan pragma fencing, and undo-history
 * readers extracted from [DurableStore].
 */
internal object DurableStoreSql {

    suspend fun qualifyWriter(writer: Transactor): WriterPolicy {
        check(!writer.inTransaction())
        writer.execSQL("PRAGMA synchronous = FULL")
        writer.execSQL("PRAGMA foreign_keys = ON")
        writer.execSQL("PRAGMA busy_timeout = 250")
        writer.execSQL("PRAGMA wal_autocheckpoint = 1000")
        val synchronous = writer.usePrepared("PRAGMA synchronous") { check(it.step()); it.getLong(0) }
        val foreignKeys = writer.usePrepared("PRAGMA foreign_keys") { check(it.step()); it.getLong(0) }
        val journal = writer.usePrepared("PRAGMA journal_mode") { check(it.step()); it.getText(0) }
        val version = writer.usePrepared("SELECT sqlite_version()") { check(it.step()); it.getText(0) }
        check(synchronous == 2L && foreignKeys == 1L && journal == "wal")
        return WriterPolicy(synchronous, foreignKeys, journal, version)
    }

    suspend fun initializeMeta(connection: PooledConnection) {
        execute(
            connection,
            "INSERT OR IGNORE INTO store_meta(id, generation, revision, epoch, retiredThrough, receiptCount, " +
                "receiptBytes) VALUES (1, ?, 0, 1, 0, 0, 0)",
        ) {
            bindText(1, UUID.randomUUID().toString())
        }
    }

    suspend fun readMeta(connection: PooledConnection): StoreMeta =
        connection.usePrepared(
            "SELECT generation, revision, epoch, retiredThrough, receiptCount, receiptBytes " +
                "FROM store_meta WHERE id = 1",
        ) {
            check(it.step())
            StoreMeta(1, it.getText(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5))
        }

    suspend fun execute(connection: PooledConnection, sql: String, bind: SQLiteStatement.() -> Unit) {
        connection.usePrepared(sql) { it.bind(); it.step() }
    }

    /** Time the entire admission, excluding queued time and logging. Never log library or device information. */
    suspend fun <T> withBulkAdmission(admission: Mutex, block: suspend () -> T): T {
        var heldNanos = 0L
        var completed = false
        try {
            return admission.withLock {
                val start = System.nanoTime()
                try {
                    block().also { completed = true }
                } finally {
                    heldNanos = System.nanoTime() - start
                }
            }
        } finally {
            try {
                Log.i("GoldenageScan", "warp=writer writerHoldNs=$heldNanos completed=$completed")
            } catch (_: RuntimeException) {
                // Diagnostics must never change the result of a committed scan.
            }
        }
    }

    /** One FULL WAL commit. A pinned reader may defer checkpoint progress without delaying durability. */
    suspend fun <T> runBulkScan(
        writer: Transactor,
        caller: CoroutineContext,
        largeInitialScan: Boolean,
        block: suspend PooledConnection.(StoreMeta) -> T,
    ): T {
        qualifyWriter(writer)
        if (!largeInitialScan) return publishAndCheckpoint(writer, caller, block)
        // Allow up to 16 MiB of SQLite's on-demand page cache on just this connection. Preserve
        // explicit page-count settings and larger caches. Keep spill and checkpoint policy intact.
        val original = writer.usePrepared("PRAGMA main.cache_size") { check(it.step()); it.getLong(0) }
        if (original !in -16_383L..-1L) return publishAndCheckpoint(writer, caller, block)
        return try {
            writer.execSQL("PRAGMA main.cache_size = -16384")
            publishAndCheckpoint(writer, caller, block)
        } finally {
            writer.execSQL("PRAGMA main.cache_size = $original")
        }
    }

    private suspend fun <T> publishAndCheckpoint(
        writer: Transactor,
        caller: CoroutineContext,
        block: suspend PooledConnection.(StoreMeta) -> T,
    ): T {
        caller.ensureActive()
        val result = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            initializeMeta(this)
            block(this, readMeta(this))
        }
        check(writer.usePrepared("PRAGMA synchronous") { it.step() && it.getLong(0) == 2L }) {
            "Bulk scan requires PRAGMA synchronous = FULL after publication"
        }
        // Preserve the post-commit PASSIVE checkpoint. Never wait for readers or manufacture a no-op WAL write.
        try {
            writer.usePrepared("PRAGMA wal_checkpoint(PASSIVE)") { it.step() }
        } catch (_: SQLiteException) {
            // FULL already synchronized this commit. Let automatic checkpointing retry the remaining work.
        }
        return result
    }

    suspend fun readUndoHistory(connection: PooledConnection): List<UndoEntry> {
        UndoJournal.prune(connection, UndoJournal.now(connection))
        return UndoJournal.settingsRecords(connection).map { record ->
            val fields = UndoJournal.fields(connection, record.id)
            check(fields.all { it.afterRevision == record.revision })
            val conflicts = mutableSetOf<SettingKey>()
            for (inverse in fields) {
                if (FieldTransactions.read(connection, inverse.key).revision != inverse.afterRevision) {
                    conflicts += inverse.key
                }
            }
            UndoEntry(
                record.id, record.revision, record.time, record.protected,
                fields.map { it.key }.toSet(), conflicts,
            )
        }
    }
}
