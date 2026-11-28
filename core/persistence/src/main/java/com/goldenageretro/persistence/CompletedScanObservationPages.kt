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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Snapshot fence only; consumers still need validated whole-scope progress and ownership. */
internal data class CompletedObservationFence(val storeGeneration: UUID, val action: ScanActionSnapshot,
    val receipt: ScanPublicationReceipt, val root: RootScopeObservation, val scanSequence: Long, val evidenceRevision: Long)

internal data class CompletedScanObservation(val metadata: ScanObservation, val descriptorGrammar: DescriptorEligibilityFormat?)

internal sealed interface CompletedObservationPageResult {
    data class Page(val fence: CompletedObservationFence, val observations: List<CompletedScanObservation>, val nextToken: UUID?) : CompletedObservationPageResult
    data object Changed : CompletedObservationPageResult
    data object Ineligible : CompletedObservationPageResult
    data object Unavailable : CompletedObservationPageResult
    data object Busy : CompletedObservationPageResult
    data object Closed : CompletedObservationPageResult
    data object Cancelled : CompletedObservationPageResult
}

/** Complete-source metadata paging. No provider I/O, classification, durable cursor or publication authority. */
internal class CompletedScanObservationPages private constructor(private val store: DurableStore,
    private val generation: UUID, private val beforePage: suspend () -> Unit) {
    private data class Request(val action: ScanActionSnapshot, val receipt: ScanPublicationReceipt, val after: String? = null)
    private data class Progress(val fence: CompletedObservationFence, val after: String, val token: UUID)
    private val started = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val progress = AtomicReference<Progress?>(null)

    /** Starts at the first file, or strictly after [after] (a document ID) for a caller that pages with fresh reads. */
    suspend fun begin(action: ScanActionSnapshot, receipt: ScanPublicationReceipt, after: String? = null): CompletedObservationPageResult =
        read(Request(action, receipt, after), null)
    suspend fun next(token: UUID): CompletedObservationPageResult = read(null, token)
    fun close() { closed.set(true); progress.set(null) }

    private suspend fun read(request: Request?, token: UUID?): CompletedObservationPageResult {
        if (closed.get()) return CompletedObservationPageResult.Closed
        if (!active.compareAndSet(false, true)) return CompletedObservationPageResult.Busy
        try {
            val prior = if (request != null) {
                if (!started.compareAndSet(false, true)) return CompletedObservationPageResult.Closed
                null
            } else progress.get()?.takeIf { it.token == token } ?: return CompletedObservationPageResult.Changed
            val caller = currentCoroutineContext()
            fun live() { caller.ensureActive(); if (closed.get()) throw CancellationException("Observation intake closed") }
            live(); beforePage(); live()
            val page = store.assetTransaction { meta ->
                live()
                if (meta.generation != generation.toString()) refuse(CompletedObservationPageResult.Changed)
                val input = request ?: Request(requireNotNull(prior).fence.action, prior.fence.receipt)
                DescriptorBatchTransactions.fence(this, input.action, input.receipt)
                val fence = capture(this, input)
                if (prior != null && prior.fence != fence) refuse(CompletedObservationPageResult.Changed)
                val rows = CompletedScanObservationQueries.page(this, input.receipt, prior?.after ?: request?.after)
                live()
                CompletedObservationPageResult.Page(fence, rows.take(PAGE_SIZE), if (rows.size > PAGE_SIZE) UUID.randomUUID() else null)
            }
            live()
            progress.set(page.nextToken?.let { Progress(page.fence, page.observations.last().metadata.documentId, it) })
            if (page.nextToken == null) closed.set(true)
            return page
        } catch (failure: CompletedObservationRejected) {
            close(); return failure.result
        } catch (_: CancellationException) {
            close(); return CompletedObservationPageResult.Cancelled
        } catch (_: DescriptorBatchRejected) {
            close(); return CompletedObservationPageResult.Changed
        } catch (_: ScanSequenceRejected) {
            close(); return CompletedObservationPageResult.Ineligible
        } catch (_: android.database.SQLException) {
            close(); return CompletedObservationPageResult.Unavailable
        } catch (_: java.io.IOException) {
            close(); return CompletedObservationPageResult.Unavailable
        } finally { active.set(false) }
    }

    private suspend fun capture(db: PooledConnection, request: Request): CompletedObservationFence {
        val root = CompletedScanObservationQueries.root(db,request.receipt)
        val sequence = ScanAdmissionSequence.observe(db)
        val epoch = ProjectionEvidenceEpoch.current(db) ?: refuse(CompletedObservationPageResult.Ineligible)
        return CompletedObservationFence(generation,request.action,request.receipt,root,sequence,epoch)
    }

    private fun refuse(result: CompletedObservationPageResult): Nothing = throw CompletedObservationRejected(result)

    companion object {
        const val PAGE_SIZE = 64
        suspend fun forStore(store: DurableStore) = CompletedScanObservationPages(store,store.snapshot().generation,{})
        internal suspend fun forTesting(store: DurableStore, beforePage: suspend () -> Unit) = CompletedScanObservationPages(store,store.snapshot().generation,beforePage)
    }
}
