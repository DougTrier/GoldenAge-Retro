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
import androidx.room.Transactor
import androidx.room.execSQL
import androidx.sqlite.SQLiteStatement
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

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

    /**
     * Runs a single atomic bulk scan transaction with `PRAGMA synchronous = NORMAL`, restoring
     * `PRAGMA synchronous = FULL`, verifying pragma state, and enforcing a full WAL durability barrier.
     */
    suspend fun <T> runBulkScan(
        writer: Transactor,
        block: suspend PooledConnection.(StoreMeta) -> T,
    ): T {
        check(!writer.inTransaction())
        writer.execSQL("PRAGMA foreign_keys = ON")
        writer.execSQL("PRAGMA busy_timeout = 250")
        writer.execSQL("PRAGMA wal_autocheckpoint = 1000")
        val walMode = writer.usePrepared("PRAGMA journal_mode") {
            it.step() && it.getText(0).equals("wal", ignoreCase = true)
        }
        val fkOn = writer.usePrepared("PRAGMA foreign_keys") { it.step() && it.getLong(0) == 1L }
        check(walMode) { "Bulk scan requires WAL journal mode" }
        check(fkOn) { "Bulk scan requires foreign_keys = ON" }
        writer.execSQL("PRAGMA synchronous = NORMAL")
        try {
            val result = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                initializeMeta(this)
                block(this, readMeta(this))
            }
            writer.execSQL("PRAGMA synchronous = FULL")
            val fullSync = writer.usePrepared("PRAGMA synchronous") { it.step() && it.getLong(0) == 2L }
            check(fullSync) { "Failed to restore PRAGMA synchronous = FULL after bulk scan" }
            val passiveUnfinished = writer.usePrepared("PRAGMA wal_checkpoint(PASSIVE)") { st ->
                !st.step() || st.getLong(0) != 0L || st.getLong(1) < 0L || st.getLong(1) > st.getLong(2)
            }
            if (passiveUnfinished) {
                val fullUnfinished = writer.usePrepared("PRAGMA wal_checkpoint(FULL)") { st ->
                    !st.step() || st.getLong(0) != 0L || st.getLong(1) < 0L || st.getLong(1) > st.getLong(2)
                }
                if (fullUnfinished) {
                    // An active reader held a WAL read-mark past busy_timeout. Committing a no-op write under
                    // PRAGMA synchronous = FULL forces SQLite to fsync the WAL descriptor before returning.
                    writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                        execSQL("UPDATE store_meta SET revision = revision WHERE id = 1")
                    }
                }
            }
            return result
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                try {
                    writer.execSQL("PRAGMA synchronous = FULL")
                } catch (_: Throwable) {
                    // Best-effort pragma restore on transaction failure.
                }
            }
            throw t
        }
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
