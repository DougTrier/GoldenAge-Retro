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

/** Admitted per-game descriptions and receipts only; no restored execution capability or external I/O. */
internal object ScrapeRunItems {
    suspend fun claim(db: PooledConnection, meta: StoreMeta, expected: ScrapeRunRecord,
        attempt: UUID, resolveOnly: Boolean = false): ScrapeRunRead {
        if (!ScrapeRunValues.current(meta, expected.plan.identity)) return ScrapeRunRead.Changed
        val old = ScrapeRunRows.read(db, expected.plan.identity.jobId)
        val owned = ScrapeRunItemSql.byOperation(db, attempt)
        return when {
            old == null -> ScrapeRunRead.NotRecorded
            owned != null -> replayClaim(old, expected, attempt, owned)
            OperationReceipts.find(db, attempt) != null || attempt == expected.plan.identity.captureId ||
                attempt == expected.plan.identity.jobId ->
                ScrapeRunRead.OperationIdReused
            resolveOnly -> ScrapeRunRead.NotRecorded
            else -> freshClaim(db, meta, old, expected, attempt)
        }
    }

    private suspend fun freshClaim(db: PooledConnection, meta: StoreMeta, old: ScrapeRunRecord,
        expected: ScrapeRunRecord, attempt: UUID): ScrapeRunRead =
        when {
            !ScrapeRunValues.same(old, expected) -> ScrapeRunRead.Changed
            old.state == ScrapeRunState.CANCELLED || old.state == ScrapeRunState.COMPLETE -> ScrapeRunRead.Changed
            old.pending.size == ScrapeRunRecord.MAX_PENDING -> ScrapeRunRead.PendingLimit
            old.claimed == old.plan.total -> ScrapeRunRead.Recorded(old)
            old.revision == Long.MAX_VALUE || meta.revision == Long.MAX_VALUE -> ScrapeRunRead.Capacity
            else -> admit(db, meta, old, attempt)
        }

    private fun replayClaim(old: ScrapeRunRecord, expected: ScrapeRunRecord, attempt: UUID,
        owned: ScrapeRunItemSql.Owned): ScrapeRunRead {
        val item = owned.item
        val sameOwner = owned.jobId == old.plan.identity.jobId && item.pending.attemptId == attempt
        val sameRequest = old.plan == expected.plan && item.claimRevision == expected.revision
        return if (sameOwner && sameRequest) ScrapeRunRead.Claimed(old, item, created = false)
            else ScrapeRunRead.OperationIdReused
    }

    private suspend fun admit(db: PooledConnection, meta: StoreMeta, old: ScrapeRunRecord,
        attempt: UUID): ScrapeRunRead {
        val id = old.plan.identity
        if (!ScrapeRunRows.matches(LibraryCaptureRows.captured(db, id.captureId), old.plan) ||
            !LibraryCaptureRows.permitsForwardTargets(db, id.captureId))
            return ScrapeRunRead.Changed
        val last = ScrapeRunItemSql.last(db, id.jobId)?.item?.pending?.gameId
        val target = checkNotNull(LibraryCaptureRows.batch(db, id.captureId, last, limit = 1).singleOrNull())
        val pending = ScrapeRunPending(target.gameId, attempt, old.claimed)
        val item = ScrapeRunItem(pending, target.identityLinkRevision, old.revision,
            ScrapeRunDisposition.PENDING, 0, null)
        val next = ScrapeRunRecord(old.plan, old.revision + 1, ScrapeRunState.INTERRUPTED,
            old.counts, old.claimed + 1, old.pending + pending)
        ScrapeRunItemSql.insert(db, id.jobId, item)
        ScrapeRunItemSql.update(db, meta, old, next)
        return ScrapeRunRead.Claimed(next, item, created = true)
    }

    suspend fun finish(db: PooledConnection, meta: StoreMeta, command: ScrapeRunCompletion,
        resolveOnly: Boolean = false): ScrapeRunRead {
        if (!ScrapeRunValues.current(meta, command.identity)) return ScrapeRunRead.Changed
        val old = ScrapeRunRows.read(db, command.identity.jobId)
        val known = ScrapeRunItemSql.byOperation(db, command.operationId)
        return when {
            old == null -> ScrapeRunRead.NotRecorded
            old.plan.identity != command.identity -> ScrapeRunRead.Changed
            known != null -> replayFinish(old, command, known)
            OperationReceipts.find(db, command.operationId) != null -> ScrapeRunRead.OperationIdReused
            resolveOnly -> ScrapeRunRead.NotRecorded
            old.revision == Long.MAX_VALUE || meta.revision == Long.MAX_VALUE -> ScrapeRunRead.Capacity
            else -> complete(db, meta, old, command)
        }
    }

    private fun replayFinish(old: ScrapeRunRecord, command: ScrapeRunCompletion,
        known: ScrapeRunItemSql.Owned): ScrapeRunRead {
        val item = known.item
        val sameOwner = known.jobId == command.identity.jobId && item.pending == command.pending
        val sameReceipt = item.finishOperationId == command.operationId && item.disposition == command.disposition &&
            item.requests == command.requests
        return if (sameOwner && sameReceipt) ScrapeRunRead.Recorded(old) else ScrapeRunRead.OperationIdReused
    }

    private suspend fun complete(db: PooledConnection, meta: StoreMeta, old: ScrapeRunRecord,
        command: ScrapeRunCompletion): ScrapeRunRead {
        val owned = ScrapeRunItemSql.read(db, command.identity.jobId, command.pending.gameId)
        val item = owned?.item
        val pending = old.pending.singleOrNull { it == command.pending }
        return when {
            item == null || item.pending != command.pending -> ScrapeRunRead.Changed
            item.disposition != ScrapeRunDisposition.PENDING -> ScrapeRunRead.OperationIdReused
            pending == null -> ScrapeRunRead.Changed
            else -> persist(db, meta, old, item, command)
        }
    }

    private suspend fun persist(db: PooledConnection, meta: StoreMeta, old: ScrapeRunRecord,
        item: ScrapeRunItem, command: ScrapeRunCompletion): ScrapeRunRead {
        val counts = ScrapeRunItemCounts.add(old.counts, command) ?: return ScrapeRunRead.Changed
        val pending = old.pending.filterNot { it == command.pending }
        val state = when {
            old.state == ScrapeRunState.CANCELLED -> ScrapeRunState.CANCELLED
            counts.processed == old.plan.total -> ScrapeRunState.COMPLETE
            pending.isNotEmpty() -> ScrapeRunState.INTERRUPTED
            else -> ScrapeRunState.PAUSED
        }
        val next = ScrapeRunRecord(old.plan, old.revision + 1, state, counts, old.claimed, pending)
        ScrapeRunItemSql.finish(db, old.plan.identity.jobId, item.copy(disposition = command.disposition,
            requests = command.requests, finishOperationId = command.operationId))
        ScrapeRunItemSql.update(db, meta, old, next)
        return ScrapeRunRead.Recorded(next)
    }

    suspend fun inspect(db: PooledConnection, job: UUID, game: UUID): ScrapeRunRead {
        val record = ScrapeRunRows.read(db, job)
        val owned = ScrapeRunItemSql.read(db, job, game)
        return if (record == null || owned == null) ScrapeRunRead.NotRecorded
            else ScrapeRunRead.Item(record, owned.item)
    }
}

/** Checked acknowledged counters; an overflow refuses the whole admission before a row is changed. */
private object ScrapeRunItemCounts {
    fun add(old: ScrapeRunCounts, completion: ScrapeRunCompletion): ScrapeRunCounts? = try {
        fun increment(kind: ScrapeRunDisposition, value: Long): Long =
            Math.addExact(value, if (completion.disposition == kind) 1 else 0)
        ScrapeRunCounts(increment(ScrapeRunDisposition.SAVED, old.saved),
            increment(ScrapeRunDisposition.NOT_FOUND, old.notFound),
            increment(ScrapeRunDisposition.SKIPPED, old.skipped), increment(ScrapeRunDisposition.FAILED, old.failed),
            Math.addExact(old.requests, completion.requests))
    } catch (_: ArithmeticException) { null }
}
