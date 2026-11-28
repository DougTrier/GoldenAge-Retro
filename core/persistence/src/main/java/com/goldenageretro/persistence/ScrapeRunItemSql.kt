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
import androidx.sqlite.SQLiteStatement
import java.util.UUID

/** Fixed rows only. Queries finish before any mutation in the caller's existing admitted transaction. */
internal object ScrapeRunItemSql {
    data class Owned(val jobId: UUID, val item: ScrapeRunItem)

    private const val UUID_TEXT_BYTES = 36
    private const val SQLITE_BLOB = 4
    private const val SQLITE_TEXT = 3
    private const val THIRD_PARAMETER = 3
    private const val UPDATE_JOB = 4
    private const val UPDATE_GAME = 5
    private const val UPDATE_ATTEMPT = 6
    private const val DISPOSITION_COLUMN = 6
    private const val REQUESTS_COLUMN = 7
    private const val FINISH_COLUMN = 8
    private const val FINISH_TYPE_COLUMN = 9
    private const val ORDINAL_COLUMN = 3
    private const val LINK_COLUMN = 4
    private const val CLAIM_COLUMN = 5

    private fun blob(name: String): String = "CASE WHEN typeof($name)='blob' " +
        "AND length($name)=${ScrapeItemWire.UUID_BYTES} THEN $name ELSE NULL END"

    private val columns = "CASE WHEN typeof(jobId)='text' AND length(CAST(jobId AS BLOB))=$UUID_TEXT_BYTES " +
        "THEN jobId ELSE NULL END," + listOf(blob("gameId"), blob("attemptId"),
            "ordinal", "identityLinkRevision", "claimRevision", "disposition", "requests",
            blob("finishOperationId"), "typeof(finishOperationId)").joinToString(",")

    suspend fun read(db: PooledConnection, job: UUID, game: UUID): Owned? = one(db,
        "jobId=? AND gameId=?") { it.bindText(1, job.toString()); it.bindBlob(2, ScrapeItemWire.bytes(game)) }

    suspend fun byOperation(db: PooledConnection, operation: UUID): Owned? = one(db,
        "attemptId=? OR finishOperationId=?") {
        it.bindBlob(1, ScrapeItemWire.bytes(operation)); it.bindBlob(2, ScrapeItemWire.bytes(operation))
    }

    suspend fun last(db: PooledConnection, job: UUID): Owned? = one(db, "jobId=?", " ORDER BY gameId DESC LIMIT 1") {
        it.bindText(1, job.toString())
    }

    private suspend fun one(db: PooledConnection, where: String, tail: String = " LIMIT 2",
        bind: (SQLiteStatement) -> Unit): Owned? = db.usePrepared(
        "SELECT $columns FROM library_scrape_item WHERE $where$tail") {
        bind(it)
        val row = if (it.step()) decode(it) else null
        check(!it.step()) // Cross-column nonce collision is corruption, never an arbitrary first match.
        row
    }

    private fun decode(sql: SQLiteStatement): Owned {
        check(sql.getColumnType(0) == SQLITE_TEXT)
        val text = sql.getText(0)
        val job = UUID.fromString(text).also { check(it.toString() == text) }
        fun uuid(index: Int): UUID {
            check(sql.getColumnType(index) == SQLITE_BLOB)
            return ScrapeItemWire.uuid(sql.getBlob(index))
        }
        fun number(index: Int): Long {
            check(sql.getColumnType(index) == 1)
            return sql.getLong(index)
        }
        val finish = if (sql.getText(FINISH_TYPE_COLUMN) == "null") null else uuid(FINISH_COLUMN)
        val pending = ScrapeRunPending(uuid(1), uuid(2), number(ORDINAL_COLUMN))
        val disposition = ScrapeRunDisposition.entries.single { it.wire.toLong() == number(DISPOSITION_COLUMN) }
        return Owned(job, ScrapeRunItem(pending, number(LINK_COLUMN), number(CLAIM_COLUMN), disposition,
            number(REQUESTS_COLUMN), finish))
    }

    suspend fun validate(db: PooledConnection, record: ScrapeRunRecord) {
        val last = last(db, record.plan.identity.jobId)
        check((last == null) == (record.claimed == 0L))
        if (last != null) check(last.item.pending.ordinal == record.claimed - 1)
        for (pending in record.pending) {
            val owned = checkNotNull(read(db, record.plan.identity.jobId, pending.gameId))
            check(owned.item.pending == pending && owned.item.disposition == ScrapeRunDisposition.PENDING)
            check(owned.item.claimRevision < record.revision)
        }
    }

    suspend fun insert(db: PooledConnection, job: UUID, item: ScrapeRunItem) {
        db.usePrepared("INSERT INTO library_scrape_item VALUES (?,?,?,?,?,?,?,0,NULL)") {
            it.bindText(1, job.toString()); it.bindBlob(2, ScrapeItemWire.bytes(item.pending.gameId))
            it.bindBlob(THIRD_PARAMETER, ScrapeItemWire.bytes(item.pending.attemptId))
            it.bindLong(ORDINAL_COLUMN + 1, item.pending.ordinal)
            it.bindLong(LINK_COLUMN + 1, item.identityLinkRevision)
            it.bindLong(CLAIM_COLUMN + 1, item.claimRevision)
            it.bindLong(DISPOSITION_COLUMN + 1, item.disposition.wire.toLong()); it.step()
        }
        check(read(db, job, item.pending.gameId) == Owned(job, item))
    }

    suspend fun finish(db: PooledConnection, job: UUID, next: ScrapeRunItem) {
        db.usePrepared("UPDATE library_scrape_item SET disposition=?,requests=?,finishOperationId=? " +
            "WHERE jobId=? AND gameId=? AND attemptId=? AND disposition=0") {
            it.bindLong(1, next.disposition.wire.toLong()); it.bindLong(2, next.requests)
            it.bindBlob(THIRD_PARAMETER, ScrapeItemWire.bytes(checkNotNull(next.finishOperationId)))
            it.bindText(UPDATE_JOB, job.toString()); it.bindBlob(UPDATE_GAME, ScrapeItemWire.bytes(next.pending.gameId))
            it.bindBlob(UPDATE_ATTEMPT, ScrapeItemWire.bytes(next.pending.attemptId)); it.step()
        }
        check(changed(db) == 1L)
        check(read(db, job, next.pending.gameId) == Owned(job, next))
    }

    suspend fun update(db: PooledConnection, meta: StoreMeta, old: ScrapeRunRecord, next: ScrapeRunRecord) {
        db.usePrepared("UPDATE library_scrape_job SET payload=? WHERE jobId=? AND payload=?") {
            it.bindBlob(1, ScrapeRunCodec.encode(next)); it.bindText(2, old.plan.identity.jobId.toString())
            it.bindBlob(THIRD_PARAMETER, ScrapeRunCodec.encode(old)); it.step()
        }
        check(changed(db) == 1L)
        db.usePrepared("UPDATE store_meta SET revision=? WHERE id=1 AND revision=?") {
            it.bindLong(1, meta.revision + 1); it.bindLong(2, meta.revision); it.step()
        }
        check(changed(db) == 1L)
        check(ScrapeRunValues.same(checkNotNull(ScrapeRunRows.read(db, old.plan.identity.jobId)), next))
    }

    private suspend fun changed(db: PooledConnection): Long = db.usePrepared("SELECT changes()") {
        check(it.step() && it.getColumnType(0) == 1); it.getLong(0)
    }
}
