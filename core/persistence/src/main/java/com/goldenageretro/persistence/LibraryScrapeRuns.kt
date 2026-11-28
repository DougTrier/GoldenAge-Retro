/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Uses the process-shared store's admitted transactions; no independent database owner. */
internal fun DurableStore.libraryScrapeRuns(): LibraryScrapeRuns = LibraryScrapeRuns(this)

/** Truthful durable observation/refusal; none of these values is a provider execution capability. */
sealed interface ScrapeRunRead {
    /** An acknowledged explicit metadata removal; downloaded media is retained. */
    data class Forgotten(val jobId: UUID) : ScrapeRunRead
    /** A saved description is always inspection-only, including after process or store restart. */
    data class Recorded(val record: ScrapeRunRecord) : ScrapeRunRead
    /** Replayed claims are inspection-only; only a new admitted intent has created=true. */
    data class Claimed(val record: ScrapeRunRecord, val item: ScrapeRunItem, val created: Boolean) : ScrapeRunRead
    /** One bounded original-target observation, including an uncertain pending intent. */
    data class Item(val record: ScrapeRunRecord, val item: ScrapeRunItem) : ScrapeRunRead
    /** No owned row or matching retained command is recorded. */
    data object NotRecorded : ScrapeRunRead
    /** The expected source, authority or revision no longer matches. */
    data object Changed : ScrapeRunRead
    /** This nonce already identifies a different retained request. */
    data object OperationIdReused : ScrapeRunRead
    /** A storage, reservation or monotonic-clock bound prevents admission. */
    data object Capacity : ScrapeRunRead
    /** Four uncertain/in-flight targets are already retained. */
    data object PendingLimit : ScrapeRunRead
    /** The observed outcome cannot be confirmed; do not invent success or a fresh retry. */
    data class Unknown(val operationId: UUID) : ScrapeRunRead
}

/** Purpose-specific admitted storage. This boundary exposes no provider request or execution permit. */
class LibraryScrapeRuns internal constructor(private val store: DurableStore) {
    /** Re-reads the original sealed scope; never reconstructs it from current query/default choices. */
    suspend fun capture(record: ScrapeRunRecord): LibraryCapturedSnapshot = store.assetTransaction { meta ->
        check(ScrapeRunValues.current(meta, record.plan.identity))
        checkNotNull(LibraryCaptureRows.captured(this, record.plan.identity.captureId)).also {
            check(ScrapeRunRows.matches(it, record.plan))
        }
    }

    /** Re-check the exact retained target authority before admitting any new remote work or a Retry. */
    suspend fun permitsForwardTargets(record: ScrapeRunRecord): Boolean = store.assetTransaction { meta ->
        val id = record.plan.identity
        val current = ScrapeRunRows.read(this, id.jobId)
        ScrapeRunValues.current(meta, id) && current != null && ScrapeRunValues.same(current, record) &&
            ScrapeRunRows.matches(LibraryCaptureRows.captured(this, id.captureId), record.plan) &&
            LibraryCaptureRows.permitsForwardTargets(this, id.captureId)
    }

    /** Current presentation for an exact retained pending intent; null is a genuinely ineligible original. */
    suspend fun preview(record: ScrapeRunRecord, item: ScrapeRunItem): LibraryGamePreview? =
        store.assetTransaction { meta ->
            val id = record.plan.identity
            check(ScrapeRunValues.current(meta, id))
            val current = checkNotNull(ScrapeRunRows.read(this, id.jobId))
            check(current.plan == record.plan && item.pending in current.pending)
            check(ScrapeRunRows.matches(LibraryCaptureRows.captured(this, id.captureId), record.plan))
            val target = checkNotNull(LibraryCaptureRows.target(this, id.captureId, item.pending.gameId))
            check(target.identityLinkRevision == item.identityLinkRevision)
            LibraryCapturedPreviews.one(this, meta, target)
        }

    /** Read-only preflight of the indexed next original; this grants no intent or provider execution. */
    suspend fun nextPreview(record: ScrapeRunRecord): LibraryCapturedPreview? = store.assetTransaction { meta ->
        val id = record.plan.identity
        check(ScrapeRunValues.current(meta, id))
        val current = checkNotNull(ScrapeRunRows.read(this, id.jobId))
        check(ScrapeRunValues.same(current, record))
        check(ScrapeRunRows.matches(LibraryCaptureRows.captured(this, id.captureId), record.plan))
        if (current.claimed == current.plan.total) null else {
            val last = ScrapeRunItemSql.last(this, id.jobId)?.item?.pending?.gameId
            val target = LibraryCaptureRows.batch(this, id.captureId, last, limit = 1).single()
            LibraryCapturedPreview(target, LibraryCapturedPreviews.one(this, meta, target))
        }
    }

    /** Bounded inert history; failure throws, never masquerades as an empty list. */
    suspend fun history(): List<ScrapeRunRecord> = store.assetTransaction { ScrapeRunHistory.list(this) }

    /** Original unfinished candidates only; throws on stale/changed scope and never starts work. */
    suspend fun retryPage(expected: ScrapeRunRecord, cursor: ScrapeRetryCursor? = null): ScrapeRetryPage =
        store.assetTransaction { meta -> ScrapeRetryPages.read(this, meta, expected, cursor) }

    /** Explicit exact terminal metadata removal, preserving all media and original replay receipts. */
    suspend fun forget(operation: UUID, expected: ScrapeRunRecord): ScrapeRunRead = observed(operation) {
        store.callerBoundTransaction { meta -> ScrapeRunHistory.forget(this, meta, operation, expected) }
    }

    /** Read-only resolution of that exact Forget; it never retries a deletion. */
    suspend fun resolveForget(operation: UUID, expected: ScrapeRunRecord): ScrapeRunRead = observed(operation) {
        store.assetTransaction { meta -> ScrapeRunHistory.resolve(this, meta, operation, expected) }
    }

    /** Reads the inert job without changing progress or starting work. */
    suspend fun inspect(jobId: UUID): ScrapeRunRead = observed(jobId) {
        store.assetTransaction { ScrapeRunRows.inspect(this, jobId) }
    }

    /** Creates the exact sealed description, or resolves its replay; does not start a worker. */
    suspend fun start(plan: ScrapeRunPlan): ScrapeRunRead = observed(plan.identity.jobId) {
        // Exact retries can resolve without sampling space or attempting another write.
        val known = store.assetTransaction { meta -> ScrapeRunRows.resolveStart(this, meta, plan) }
        if (known != ScrapeRunRead.NotRecorded) return@observed known
        if (!store.libraryCaptureHeadroom(plan.total)) return@observed ScrapeRunRead.Capacity
        store.callerBoundTransaction { meta -> ScrapeRunRows.start(this, meta, plan) }
    }

    /**
     * Whether a new job of [total] targets fits beside the jobs already kept (their count and reserved bytes), read
     * only; a start refused for room is told apart from one whose targets could not be read (INV-784).
     */
    suspend fun room(total: Long): Boolean = store.assetTransaction { ScrapeRunRows.room(this, total) }

    /** Inspection-only resolution of an uncertain creation. */
    suspend fun resolve(plan: ScrapeRunPlan): ScrapeRunRead = observed(plan.identity.jobId) {
        store.assetTransaction { meta -> ScrapeRunRows.resolveStart(this, meta, plan) }
    }

    /** Cancels an exact revision while preserving already acknowledged and uncertain work. */
    suspend fun cancel(operationId: UUID, expected: ScrapeRunRecord): ScrapeRunRead = observed(operationId) {
        store.callerBoundTransaction { meta -> ScrapeRunRows.cancel(this, meta, operationId, expected) }
    }

    /** Reads a cancellation receipt without retrying a write. */
    suspend fun resolveCancel(operationId: UUID, expected: ScrapeRunRecord): ScrapeRunRead = observed(operationId) {
        store.assetTransaction { meta -> ScrapeRunRows.resolveCancel(this, meta, operationId, expected) }
    }

    /** Checkpoints one original target; caller still needs fresh foreground/request authorization. */
    suspend fun claim(expected: ScrapeRunRecord, attempt: UUID): ScrapeRunRead = observed(attempt) {
        store.callerBoundTransaction { meta -> ScrapeRunItems.claim(this, meta, expected, attempt) }
    }

    /** Reads an intent receipt, always with created=false and no execution grant. */
    suspend fun resolveClaim(expected: ScrapeRunRecord, attempt: UUID): ScrapeRunRead = observed(attempt) {
        store.assetTransaction { meta -> ScrapeRunItems.claim(this, meta, expected, attempt, resolveOnly = true) }
    }

    /** Acknowledges a caller-verified local outcome atomically; never fetches or publishes media. */
    suspend fun finish(command: ScrapeRunCompletion): ScrapeRunRead = observed(command.operationId) {
        store.callerBoundTransaction { meta -> ScrapeRunItems.finish(this, meta, command) }
    }

    /** Reads an outcome receipt without counting another completion. */
    suspend fun resolveFinish(command: ScrapeRunCompletion): ScrapeRunRead = observed(command.operationId) {
        store.assetTransaction { meta -> ScrapeRunItems.finish(this, meta, command, resolveOnly = true) }
    }

    /** Reads one indexed target receipt; pending work remains uncertain. */
    suspend fun item(job: UUID, game: UUID): ScrapeRunRead = observed(job) {
        store.assetTransaction { ScrapeRunItems.inspect(this, job, game) }
    }

    /** Entry point to the already shared ordinary-store owner. */
    companion object {
        /** Same process-shared ordinary store as the Library; opening restores no execution permission. */
        fun open(context: Context): LibraryScrapeRuns =
            LibraryScrapeRuns(DurableStore.open(context.applicationContext, LibraryShelf.STORE_NAME))
    }
}

/** The existing cancellation/uncertainty boundary, shared only by this purpose-specific facade. */
private suspend fun observed(id: UUID, action: suspend () -> ScrapeRunRead): ScrapeRunRead {
    currentCoroutineContext().ensureActive()
    return try { action() } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ScrapeRunRead.Unknown(id) }
}
