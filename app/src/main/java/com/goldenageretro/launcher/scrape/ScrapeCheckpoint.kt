/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import com.goldenageretro.persistence.LibraryCaptureUse
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunCompletion
import com.goldenageretro.persistence.ScrapeRunDisposition
import com.goldenageretro.persistence.ScrapeRunIdentity
import com.goldenageretro.persistence.ScrapeRunOptions
import com.goldenageretro.persistence.ScrapeRunPlan
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Purpose-specific app adapter over existing receipts/leases; no scheduler, network call or restored permission. */
internal class ScrapeCheckpoint private constructor(private val journal: LibraryScrapeRuns,
    initial: ScrapeRunRecord, private val use: LibraryCaptureUse) : AutoCloseable {
    private val lock = Mutex()
    private val admission = Mutex()
    @Volatile var record: ScrapeRunRecord = initial
        private set
    @Volatile var pauseRequested: Boolean = false
    val total: Int get() = Math.toIntExact(record.plan.total)

    /** Only a newly acknowledged intent can enter the caller's fresh live request path. */
    suspend fun next(prepare: suspend (com.goldenageretro.persistence.LibraryGamePreview?) -> ScrapeAdmission):
        BatchScrapeInput.Item? = admission.withLock admit@ {
        val candidate = candidate() ?: return@admit null
        // Sibling outcomes can settle while allowance waits; no writer/record lock is held across preflight.
        val decision = prepare(candidate.preview)
        val ticket = (decision as? ScrapeAdmission.Run)?.ticket
        var handedOff = false
        try {
            if (decision == ScrapeAdmission.Pause || pauseRequested) return@admit null
            claim(candidate, decision)?.also { handedOff = true }
        } finally {
            if (!handedOff) ticket?.close()
        }
    }

    private suspend fun candidate(): com.goldenageretro.persistence.LibraryCapturedPreview? = lock.withLock {
        val observed = journal.inspect(record.plan.identity.jobId)
        record = (observed as? ScrapeRunRead.Recorded)?.record ?: throw unavailable()
        if (pauseRequested || record.state in setOf(ScrapeRunState.CANCELLED, ScrapeRunState.COMPLETE)) null
        else journal.nextPreview(record)
    }

    private suspend fun claim(candidate: com.goldenageretro.persistence.LibraryCapturedPreview,
        decision: ScrapeAdmission): BatchScrapeInput.Item? = lock.withLock {
        val observed = journal.inspect(record.plan.identity.jobId)
        record = (observed as? ScrapeRunRead.Recorded)?.record ?: throw unavailable()
        when (val claimed = journal.claim(record, UUID.randomUUID())) {
            is ScrapeRunRead.Claimed -> {
                if (!claimed.created || claimed.item.pending.gameId != candidate.target.gameId) throw unavailable()
                record = claimed.record
                val preview = if (decision == ScrapeAdmission.Skip) null else journal.preview(record, claimed.item)
                BatchScrapeInput.Item(preview, claimed.item, (decision as? ScrapeAdmission.Run)?.ticket)
            }
            is ScrapeRunRead.Recorded -> null
            else -> throw unavailable()
        }
    }

    /** Count a known local outcome once; a lost response resolves this exact command without repeating its write. */
    suspend fun finish(item: BatchScrapeInput.Item, disposition: ScrapeRunDisposition, requests: Long) = lock.withLock {
        val pending = checkNotNull(item.checkpoint).pending
        val command = ScrapeRunCompletion(UUID.randomUUID(), record.plan.identity, pending, disposition, requests)
        val response = journal.finish(command)
        val known = if (response is ScrapeRunRead.Unknown) journal.resolveFinish(command) else response
        record = (known as? ScrapeRunRead.Recorded)?.record ?: throw unavailable()
    }

    /** Explicit durable cancellation retains all already acknowledged and uncertain targets. */
    suspend fun cancel(): Boolean = lock.withLock {
        pauseRequested = true
        val current = journal.inspect(record.plan.identity.jobId) as? ScrapeRunRead.Recorded ?: return@withLock false
        record = current.record
        if (record.state in setOf(ScrapeRunState.CANCELLED, ScrapeRunState.COMPLETE)) return@withLock true
        val operation = UUID.randomUUID()
        val result = journal.cancel(operation, record)
        val known = if (result is ScrapeRunRead.Unknown) journal.resolveCancel(operation, record) else result
        val saved = known as? ScrapeRunRead.Recorded ?: return@withLock false
        record = saved.record
        true
    }

    override fun close() {
        if (active.remove(record.plan.identity.jobId, this)) use.close()
    }

    companion object {
        private val active = ConcurrentHashMap<UUID, ScrapeCheckpoint>()
        /** Called only from an explicit fresh Start, before any provider/account request. */
        suspend fun start(context: Context, input: BatchScrapeInput, options: ScrapeRunOptions,
            jobId: UUID = UUID.randomUUID()): ScrapeCheckpoint? {
            return input.seal(context, options.provider)?.let { capture ->
                val captures = LibraryShelf.open(context).bulkCapture()
                val lease = captures.use(capture) ?: return@let null
                var handedOff = false
                try {
                    val identity = ScrapeRunIdentity(jobId, capture.generation, capture.operationId,
                        capture.snapshotId, capture.epoch)
                    val plan = ScrapeRunPlan(identity, capture.expectedCount, options)
                    val journal = LibraryScrapeRuns.open(context)
                    val created = journal.start(plan)
                    val known = if (created is ScrapeRunRead.Unknown) journal.resolve(plan) else created
                    val record = (known as? ScrapeRunRead.Recorded)?.record ?: return@let null
                    val checkpoint = ScrapeCheckpoint(journal, record, lease)
                    check(active.putIfAbsent(identity.jobId, checkpoint) == null)
                    handedOff = true
                    checkpoint
                } finally {
                    if (!handedOff) lease.close()
                }
            }
        }

        /** Explicit Resume only: unresolved pending attempts refuse execution, rather than duplicate remote work. */
        suspend fun resume(context: Context, jobId: UUID, options: ScrapeRunOptions): ScrapeCheckpoint? {
            val journal = LibraryScrapeRuns.open(context)
            return (journal.inspect(jobId) as? ScrapeRunRead.Recorded)?.record?.let { record ->
                if (record.plan.options != options ||
                    record.pending.isNotEmpty() || record.state != ScrapeRunState.PAUSED ||
                    !journal.permitsForwardTargets(record))
                    return@let null
                val capture = journal.capture(record)
                val lease = LibraryShelf.open(context).bulkCapture().use(capture) ?: return@let null
                val checkpoint = ScrapeCheckpoint(journal, record, lease)
                if (active.putIfAbsent(jobId, checkpoint) != null) { lease.close(); return@let null }
                checkpoint
            }
        }

        private fun unavailable() =
            IOException("Scrape progress could not be confirmed; retained work needs inspection")
    }
}
