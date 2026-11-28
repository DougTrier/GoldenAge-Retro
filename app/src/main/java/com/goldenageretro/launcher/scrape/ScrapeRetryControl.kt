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
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One fresh confirmation; its UUID is the new job's existing global start-receipt identity. */
internal data class ScrapeRetryCommand(val operationId: UUID, val expected: ScrapeRunRecord)

/** Explicit metadata preparation only. The normal control must separately use the existing Resume owner. */
internal object ScrapeRetryControl {
    private val admission = Mutex()

    fun remaining(record: ScrapeRunRecord): Long = record.plan.total - record.counts.saved -
        record.counts.notFound - record.counts.skipped

    suspend fun prepare(context: Context, command: ScrapeRetryCommand): ScrapeRunRecord? = try {
        withContext(Dispatchers.IO) { admission.withLock { create(context, command) } }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private suspend fun create(context: Context, command: ScrapeRetryCommand): ScrapeRunRecord? = run {
        val expected = command.expected
        val id = expected.plan.identity
        if (remaining(expected) == 0L || ScrapeJobControl.active(id.jobId) ||
            command.operationId in setOf(id.jobId, id.captureId)) return@run null
        val journal = LibraryScrapeRuns.open(context)
        if (journal.inspect(command.operationId) != ScrapeRunRead.NotRecorded || !journal.permitsForwardTargets(expected))
            return@run null
        val ended = end(journal, command) ?: return@run null
        ScrapeJobControl.pause(id.jobId)
        if (!exact(journal, ended)) return@run null
        val captures = LibraryShelf.open(context).bulkCapture()
        val use = captures.use(journal.capture(ended)) ?: return@run null
        try { child(context, journal, ended, command.operationId) } finally { use.close() }
    }

    private suspend fun child(context: Context, journal: LibraryScrapeRuns, ended: ScrapeRunRecord,
        jobId: UUID): ScrapeRunRecord? = run {
        val capture = ScrapeInputSeal.retry(context, journal, ended) ?: return@run null
        if (!exact(journal, ended)) return@run null
        val captures = LibraryShelf.open(context).bulkCapture()
        val checkpoint = ScrapeCheckpoint.start(context, CapturedScrapeInput(captures, capture),
            ended.plan.options, jobId) ?: return@run null
        val child = try { checkpoint.record } finally { checkpoint.close() }
        if (!exact(journal, ended)) {
            val cancel = UUID.randomUUID()
            val written = journal.cancel(cancel, child)
            if (written is ScrapeRunRead.Unknown) journal.resolveCancel(cancel, child)
            return@run null
        }
        child
    }

    private suspend fun end(journal: LibraryScrapeRuns, command: ScrapeRetryCommand): ScrapeRunRecord? {
        val old = command.expected
        if (old.state in setOf(ScrapeRunState.COMPLETE, ScrapeRunState.CANCELLED)) return old
        val nonce = cancelId(command)
        val result = journal.cancel(nonce, old)
        val known = if (result is ScrapeRunRead.Unknown) journal.resolveCancel(nonce, old) else result
        return (known as? ScrapeRunRead.Recorded)?.record
    }

    private fun cancelId(command: ScrapeRetryCommand): UUID {
        val text = "GAR/scrape-retry-cancel/1/${command.operationId}/" +
            "${command.expected.plan.identity.jobId}/${command.expected.revision}"
        val bytes = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
        return UUID(bytes.long, bytes.long)
    }

    private suspend fun exact(journal: LibraryScrapeRuns, expected: ScrapeRunRecord): Boolean {
        val read = journal.inspect(expected.plan.identity.jobId) as? ScrapeRunRead.Recorded ?: return false
        val actual = read.record
        return actual.plan == expected.plan && actual.revision == expected.revision && actual.state == expected.state &&
            actual.counts == expected.counts && actual.claimed == expected.claimed && actual.pending == expected.pending
    }
}
