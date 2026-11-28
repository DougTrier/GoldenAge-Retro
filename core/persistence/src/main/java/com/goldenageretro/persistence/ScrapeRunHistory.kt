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

/** Metadata-only history operations inside the existing admitted store; never provider/media I/O. */
internal object ScrapeRunHistory {
    private const val MAX_JOBS = 50

    suspend fun list(db: PooledConnection): List<ScrapeRunRecord> {
        val ids = db.usePrepared("SELECT jobId FROM library_scrape_job ORDER BY jobId LIMIT 51") { sql ->
            buildList {
                while (sql.step()) {
                    check(sql.getColumnType(0) == 3 && size < MAX_JOBS)
                    val text = sql.getText(0)
                    add(UUID.fromString(text).also { check(it.toString() == text) })
                }
            }
        }
        return ids.map { checkNotNull(ScrapeRunRows.read(db, it)) }
    }

    suspend fun resolve(db: PooledConnection, meta: StoreMeta, operation: UUID,
        expected: ScrapeRunRecord): ScrapeRunRead {
        val current = ScrapeRunValues.current(meta, expected.plan.identity)
        val collision = operation == expected.plan.identity.jobId || ScrapeRunItemSql.byOperation(db, operation) != null
        val receipt = OperationReceipts.find(db, operation)
        return when {
            !current -> ScrapeRunRead.Changed
            collision -> ScrapeRunRead.OperationIdReused
            receipt == null -> ScrapeRunRead.NotRecorded
            receipt.digest != ScrapeRunValues.forgetDigest(expected) || receipt.epoch != meta.epoch ->
                ScrapeRunRead.OperationIdReused
            else -> {
                check(receipt.revision in 1..meta.revision)
                check(ScrapeRunRows.read(db, expected.plan.identity.jobId) == null)
                ScrapeRunRead.Forgotten(expected.plan.identity.jobId)
            }
        }
    }

    suspend fun forget(db: PooledConnection, meta: StoreMeta, operation: UUID,
        expected: ScrapeRunRecord): ScrapeRunRead {
        val known = resolve(db, meta, operation, expected)
        if (known != ScrapeRunRead.NotRecorded) return known
        val old = ScrapeRunRows.read(db, expected.plan.identity.jobId)
        return when {
            old == null -> ScrapeRunRead.NotRecorded
            !ScrapeRunValues.same(old, expected) ||
                old.state !in setOf(ScrapeRunState.COMPLETE, ScrapeRunState.CANCELLED) -> ScrapeRunRead.Changed
            !OperationReceipts.hasCapacity(meta, 0, 1) || meta.revision == Long.MAX_VALUE -> ScrapeRunRead.Capacity
            else -> remove(db, meta, operation, expected, old)
        }
    }

    private suspend fun remove(db: PooledConnection, meta: StoreMeta, operation: UUID,
        expected: ScrapeRunRecord, old: ScrapeRunRecord): ScrapeRunRead {
        val id = old.plan.identity.jobId.toString()
        // Child rows first; RESTRICT remains enforced. All receipts and capture/source/media rows stay.
        db.usePrepared("DELETE FROM library_scrape_item WHERE jobId=?") { it.bindText(1, id); it.step() }
        db.usePrepared("DELETE FROM library_scrape_job WHERE jobId=? AND payload=?") {
            it.bindText(1, id); it.bindBlob(2, ScrapeRunCodec.encode(old)); it.step()
        }
        check(ScrapeRunRows.read(db, old.plan.identity.jobId) == null)
        OperationReceipts.record(db, operation, ScrapeRunValues.forgetDigest(expected), meta.epoch, meta.revision + 1)
        return ScrapeRunRead.Forgotten(old.plan.identity.jobId)
    }
}
