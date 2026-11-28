/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface LibraryDescriptorWork {
    suspend fun run(action: ScanActionSnapshot): LibraryScanStatus
    fun close()
}

/** Bounded completed-root paging under the controller's existing shared foreground gate. */
internal class DescriptorActionBatch private constructor(private val progress: ScanActionProgress,
    private val newBatch: suspend () -> DescriptorRootBatch) : LibraryDescriptorWork {
    companion object {
        suspend fun forStore(store: DurableStore, binding: DescriptorReaderForegroundBinding, verifier: RootScopeProofVerifier) =
            DescriptorActionBatch(ScanActionProgress.forStore(store)) { DescriptorRootBatch.forStore(store, binding, verifier) }
    }
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private val batch = AtomicReference<DescriptorRootBatch?>(null)
    override fun close() { closed.set(true); job.get()?.cancel(); batch.get()?.close() }

    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus {
        if (closed.get()) return LibraryScanStatus.Stopped
        if (!started.compareAndSet(false, true)) return LibraryScanStatus.Busy
        val lifetime = Job(currentCoroutineContext()[Job])
        job.set(lifetime)
        if (closed.get()) lifetime.cancel()
        return try { withContext(lifetime) { process(action) } }
        catch (_: CancellationException) { LibraryScanStatus.Stopped }
        finally { batch.getAndSet(null)?.close(); lifetime.cancel(); job.compareAndSet(lifetime, null) }
    }

    private suspend fun process(action: ScanActionSnapshot): LibraryScanStatus {
        if (action.phase !in setOf("ready","partial")) return LibraryScanStatus.NotStarted
        val caller = currentCoroutineContext()
        var after: String? = null
        do {
            caller.ensureActive()
            val page = progress.page(action.actionId, action.revision, "completed", after)
            if (page !is ScanActionProgressResult.Page || page.action != action) return refused(page)
            for (member in page.members) {
                caller.ensureActive()
                val generation = member.requestedGenerationId ?: return LibraryScanStatus.Failed
                val revision = member.receiptRevision ?: return LibraryScanStatus.Failed
                val receipt = ScanPublicationReceipt(member.rootId, generation, member.availabilityRevision, revision)
                val current = newBatch()
                batch.set(current)
                if (closed.get()) current.close()
                val result = try { caller.ensureActive(); current.run(action, receipt) }
                    finally { batch.compareAndSet(current, null); current.close() }
                caller.ensureActive()
                if (result !is DescriptorRootBatchResult.Completed) return when (result) {
                    DescriptorRootBatchResult.Cancelled, DescriptorRootBatchResult.Closed -> LibraryScanStatus.Stopped
                    else -> LibraryScanStatus.Failed
                }
                if (result.batch.action != action || result.batch.receipt != receipt || result.batch.phase != "exhausted") return LibraryScanStatus.Failed
            }
            val next = page.nextRootId
            if (next != null && (page.members.isEmpty() || next != page.members.last().rootId || (after != null && next <= after))) return LibraryScanStatus.Failed
            after = next
        } while (after != null)
        caller.ensureActive()
        val final = progress.barrier(action.actionId, action.revision)
        caller.ensureActive()
        return if (final is ScanActionProgressResult.Barrier && final.action == action && final.completeScope == (action.phase == "ready"))
            LibraryScanStatus.DescriptorChecksFinished else refused(final)
    }

    private fun refused(result: ScanActionProgressResult): LibraryScanStatus = when (result) {
        ScanActionProgressResult.StoreChanged, ScanActionProgressResult.RegistryChanged -> LibraryScanStatus.StoreChanged
        ScanActionProgressResult.Cancelled, is ScanActionProgressResult.Changed -> LibraryScanStatus.Stopped
        else -> LibraryScanStatus.Failed
    }
}
