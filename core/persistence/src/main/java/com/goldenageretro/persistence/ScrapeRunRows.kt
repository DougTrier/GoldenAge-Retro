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
import java.security.MessageDigest
import java.util.UUID

/** Every call is inside the existing store transaction; no second writer or external I/O. */
internal object ScrapeRunRows {
    private const val MAX_JOBS = 50
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val PAYLOAD_PARAMETER = 3
    private const val RESERVATION_PARAMETER = 4
    private const val EXPECTED_PAYLOAD_PARAMETER = 3
    private const val SQLITE_TEXT = 3
    private const val SQLITE_BLOB = 4

    suspend fun inspect(db: PooledConnection, id: UUID): ScrapeRunRead =
        read(db, id)?.let { ScrapeRunRead.Recorded(it) } ?: ScrapeRunRead.NotRecorded

    suspend fun resolveStart(db: PooledConnection, meta: StoreMeta, plan: ScrapeRunPlan): ScrapeRunRead {
        if (!ScrapeRunValues.current(meta, plan.identity)) return ScrapeRunRead.Changed
        val known = OperationReceipts.find(db, plan.identity.jobId)
        return if (known != null && known.digest != ScrapeRunValues.startDigest(plan)) ScrapeRunRead.OperationIdReused
        else {
            if (known != null) check(known.epoch == meta.epoch && known.revision in 1..meta.revision)
            val record = read(db, plan.identity.jobId)
            when {
                record == null -> {
                    check(known == null) // A receipt without its row is uncertainty, never permission to recreate.
                    ScrapeRunRead.NotRecorded
                }
                record.plan == plan -> ScrapeRunRead.Recorded(record)
                else -> ScrapeRunRead.OperationIdReused
            }
        }
    }

    suspend fun start(db: PooledConnection, meta: StoreMeta, plan: ScrapeRunPlan): ScrapeRunRead {
        val known = resolveStart(db, meta, plan)
        if (known != ScrapeRunRead.NotRecorded) return known
        val id = plan.identity
        return when {
            id.jobId == id.captureId || ScrapeRunItemSql.byOperation(db, id.jobId) != null ->
                ScrapeRunRead.OperationIdReused
            !matches(LibraryCaptureRows.captured(db, id.captureId), plan) ||
                !LibraryCaptureRows.permitsForwardTargets(db, id.captureId) -> ScrapeRunRead.Changed
            !capacity(db, plan.total) || !receiptCapacity(meta) -> ScrapeRunRead.Capacity
            else -> insert(db, meta, plan)
        }
    }

    internal fun matches(capture: LibraryCapturedSnapshot?, plan: ScrapeRunPlan): Boolean {
        if (capture == null) return false
        val id = plan.identity
        val identity = capture.generation == id.generation && capture.epoch == id.epoch &&
            capture.snapshotId == id.snapshotId
        val ready = capture.state == LibraryCaptureState.Ready && capture.failure == null
        val count = capture.expectedCount == plan.total && capture.capturedCount == plan.total
        return identity && ready && count
    }

    private suspend fun insert(db: PooledConnection, meta: StoreMeta, plan: ScrapeRunPlan): ScrapeRunRead {
        val record = ScrapeRunValues.initial(plan)
        db.usePrepared("INSERT INTO library_scrape_job VALUES (?,?,?,?)") {
            it.bindText(1, plan.identity.jobId.toString()); it.bindText(2, plan.identity.captureId.toString())
            it.bindBlob(PAYLOAD_PARAMETER, ScrapeRunCodec.encode(record))
            it.bindLong(RESERVATION_PARAMETER, ScrapeRunValues.reservation(plan.total)); it.step()
        }
        OperationReceipts.record(db, plan.identity.jobId, ScrapeRunValues.startDigest(plan),
            meta.epoch, meta.revision + 1)
        return inspect(db, plan.identity.jobId).also {
            check(ScrapeRunValues.same((it as ScrapeRunRead.Recorded).record, record))
        }
    }

    suspend fun resolveCancel(db: PooledConnection, meta: StoreMeta, operation: UUID,
        expected: ScrapeRunRecord): ScrapeRunRead {
        if (!ScrapeRunValues.current(meta, expected.plan.identity)) return ScrapeRunRead.Changed
        return if (operation == expected.plan.identity.jobId || ScrapeRunItemSql.byOperation(db, operation) != null)
            ScrapeRunRead.OperationIdReused else {
            val receipt = OperationReceipts.find(db, operation)
            when {
                receipt == null -> ScrapeRunRead.NotRecorded
                receipt.digest != ScrapeRunValues.cancelDigest(expected) || receipt.epoch != meta.epoch ->
                    ScrapeRunRead.OperationIdReused
                else -> {
                    check(receipt.revision in 1..meta.revision)
                    inspect(db, expected.plan.identity.jobId).also { check(it is ScrapeRunRead.Recorded) }
                }
            }
        }
    }

    suspend fun cancel(db: PooledConnection, meta: StoreMeta, operation: UUID,
        expected: ScrapeRunRecord): ScrapeRunRead {
        val known = resolveCancel(db, meta, operation, expected)
        if (known != ScrapeRunRead.NotRecorded) return known
        val old = read(db, expected.plan.identity.jobId)
        return when {
            old == null -> ScrapeRunRead.NotRecorded
            !ScrapeRunValues.same(old, expected) || old.revision == Long.MAX_VALUE -> ScrapeRunRead.Changed
            old.state == ScrapeRunState.COMPLETE || old.state == ScrapeRunState.CANCELLED -> ScrapeRunRead.Changed
            !receiptCapacity(meta) -> ScrapeRunRead.Capacity
            else -> writeCancel(db, meta, operation, old, expected)
        }
    }

    private suspend fun writeCancel(db: PooledConnection, meta: StoreMeta, operation: UUID,
        old: ScrapeRunRecord, expected: ScrapeRunRecord): ScrapeRunRead {
        val next = ScrapeRunRecord(old.plan, old.revision + 1, ScrapeRunState.CANCELLED,
            old.counts, old.claimed, old.pending)
        db.usePrepared("UPDATE library_scrape_job SET payload=? WHERE jobId=? AND payload=?") {
            it.bindBlob(1, ScrapeRunCodec.encode(next)); it.bindText(2, old.plan.identity.jobId.toString())
            it.bindBlob(EXPECTED_PAYLOAD_PARAMETER, ScrapeRunCodec.encode(old)); it.step()
        }
        check(ScrapeRunValues.same(checkNotNull(read(db, old.plan.identity.jobId)), next))
        OperationReceipts.record(db, operation, ScrapeRunValues.cancelDigest(expected), meta.epoch, meta.revision + 1)
        return ScrapeRunRead.Recorded(next)
    }

    private fun receiptCapacity(meta: StoreMeta): Boolean =
        OperationReceipts.hasCapacity(meta, 0, 1) && meta.revision < Long.MAX_VALUE

    internal suspend fun room(db: PooledConnection, total: Long): Boolean = capacity(db, total)

    private suspend fun capacity(db: PooledConnection, total: Long): Boolean =
        db.usePrepared("SELECT COUNT(*),COALESCE(SUM(reservedBytes),0) FROM library_scrape_job") {
            check(it.step() && it.getColumnType(0) == 1 && it.getColumnType(1) == 1)
            val count = it.getLong(0); val bytes = it.getLong(1)
            check(count in 0..MAX_JOBS && bytes in 0..MAX_BYTES)
            count < MAX_JOBS && ScrapeRunValues.reservation(total) <= MAX_BYTES - bytes
        }

    internal suspend fun read(db: PooledConnection, id: UUID): ScrapeRunRecord? = db.usePrepared(
        "SELECT CASE WHEN typeof(captureId)='text' AND length(CAST(captureId AS BLOB))=36 " +
            "THEN captureId ELSE NULL END," +
            "CASE WHEN typeof(payload)='blob' AND length(payload) BETWEEN ${ScrapeRunCodec.HEADER_BYTES} " +
            "AND ${ScrapeRunCodec.MAX_BYTES} THEN payload ELSE NULL END,reservedBytes " +
            "FROM library_scrape_job WHERE jobId=?") {
        it.bindText(1, id.toString())
        if (!it.step()) return@usePrepared null
        check(it.getColumnType(0) == SQLITE_TEXT && it.getColumnType(1) == SQLITE_BLOB && it.getColumnType(2) == 1)
        val capture = it.getText(0)
        val record = checkNotNull(ScrapeRunCodec.decode(it.getBlob(1)))
        check(record.plan.identity.jobId == id && record.plan.identity.captureId.toString() == capture &&
            ScrapeRunValues.reservation(record.plan.total) == it.getLong(2))
        check(!it.step())
        record
    }.also { record -> if (record != null) ScrapeRunItemSql.validate(db, record) }
}

/** Bounded request descriptions, never a stored execution capability. */
internal object ScrapeRunValues {
    private const val HEADER_BYTES = 1024L
    private const val TARGET_BYTES = 128L
    private const val START_PREFIX = "scrape-start-v1:"
    private const val CANCEL_PREFIX = "scrape-cancel-v1:"
    private const val BYTE_MASK = 255

    fun initial(plan: ScrapeRunPlan) = ScrapeRunRecord(plan, 1,
        if (plan.total == 0L) ScrapeRunState.COMPLETE else ScrapeRunState.PAUSED,
        ScrapeRunCounts(0, 0, 0, 0, 0), 0, emptyList())

    fun current(meta: StoreMeta, id: ScrapeRunIdentity): Boolean =
        meta.generation == id.generation.toString() && meta.epoch == id.epoch && meta.epoch > meta.retiredThrough

    fun same(a: ScrapeRunRecord, b: ScrapeRunRecord): Boolean =
        ScrapeRunCodec.encode(a).contentEquals(ScrapeRunCodec.encode(b))

    private fun digest(prefix: String, record: ScrapeRunRecord): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(prefix.toByteArray(Charsets.UTF_8))
        return hash.digest(ScrapeRunCodec.encode(record)).joinToString("") {
            "%02x".format(it.toInt() and BYTE_MASK)
        }
    }

    fun startDigest(plan: ScrapeRunPlan): String = digest(START_PREFIX, initial(plan))
    fun cancelDigest(record: ScrapeRunRecord): String = digest(CANCEL_PREFIX, record)
    fun forgetDigest(record: ScrapeRunRecord): String = digest("scrape-forget-v1:", record)
    fun reservation(total: Long): Long = Math.addExact(HEADER_BYTES, Math.multiplyExact(total, TARGET_BYTES))
}
