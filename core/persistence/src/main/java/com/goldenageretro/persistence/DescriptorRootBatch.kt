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

internal interface DescriptorBatchAttempt {
    suspend fun admit(token: DescriptorBatchToken): ObservedDescriptorForegroundResult
    fun close()
}

internal sealed interface DescriptorRootBatchResult {
    /** Invocation-local item counts, not logical game totals or a library publication signal. */
    data class Completed(val batch: DescriptorBatchSnapshot, val admitted: Long, val unresolved: Long) : DescriptorRootBatchResult
    data class ProgressRefused(val reason: DescriptorBatchResult) : DescriptorRootBatchResult
    data class AttemptStopped(val reason: ObservedDescriptorForegroundResult) : DescriptorRootBatchResult
    data object Busy : DescriptorRootBatchResult
    data object Closed : DescriptorRootBatchResult
    data object Cancelled : DescriptorRootBatchResult
}

/** One explicitly invoked root under the foreground controller's resource gate; durable cursor owns progress. */
internal class DescriptorRootBatch private constructor(private val progress: DescriptorBatchProgress,
    private val newAttempt: suspend () -> DescriptorBatchAttempt) {
    companion object {
        suspend fun forStore(store: DurableStore, binding: DescriptorReaderForegroundBinding, verifier: RootScopeProofVerifier) =
            DescriptorRootBatch(DescriptorBatchProgress.forStore(store)) { ObservedDescriptorForegroundAdmission.forStore(store, binding, verifier) }
        internal suspend fun forTesting(store: DurableStore, newAttempt: suspend () -> DescriptorBatchAttempt) =
            DescriptorRootBatch(DescriptorBatchProgress.forStore(store), newAttempt)
    }
    private val active = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private val item = AtomicReference<DescriptorBatchAttempt?>(null)
    fun close() { closed.set(true); job.get()?.cancel(); item.get()?.close() }

    suspend fun run(action: ScanActionSnapshot, receipt: ScanPublicationReceipt): DescriptorRootBatchResult {
        if (closed.get()) return DescriptorRootBatchResult.Closed
        if (!active.compareAndSet(false, true)) return DescriptorRootBatchResult.Busy
        if (!started.compareAndSet(false, true)) { active.set(false); return DescriptorRootBatchResult.Closed }
        val lifetime = Job(currentCoroutineContext()[Job])
        job.set(lifetime)
        if (closed.get()) lifetime.cancel()
        return try { withContext(lifetime) { process(action, receipt) } }
            catch (_: CancellationException) { DescriptorRootBatchResult.Cancelled }
            finally { item.getAndSet(null)?.close(); lifetime.cancel(); job.compareAndSet(lifetime, null); active.set(false) }
    }

    private suspend fun process(action: ScanActionSnapshot, receipt: ScanPublicationReceipt): DescriptorRootBatchResult {
        val caller = currentCoroutineContext(); caller.ensureActive()
        if (action.phase !in setOf("ready","partial")) return DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.Ineligible)
        val start = progress.start(action, receipt)
        caller.ensureActive()
        var batch = (start as? DescriptorBatchResult.Found)?.batch ?: return DescriptorRootBatchResult.ProgressRefused(start)
        var admitted = 0L; var unresolved = 0L
        while (true) {
            caller.ensureActive()
            when (val next = progress.next(batch)) {
                is DescriptorBatchResult.End -> {
                    caller.ensureActive()
                    val end = progress.exhaust(next.batch)
                    caller.ensureActive()
                    if (end !is DescriptorBatchResult.Found || end.batch.phase != "exhausted") return DescriptorRootBatchResult.ProgressRefused(end)
                    return DescriptorRootBatchResult.Completed(end.batch, admitted, unresolved)
                }
                is DescriptorBatchResult.Next -> {
                    caller.ensureActive()
                    if (admitted == Long.MAX_VALUE || unresolved == Long.MAX_VALUE) return DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.CapacityRefused)
                    val token = next.token
                    val attempt = newAttempt()
                    item.set(attempt)
                    val outcome = try { caller.ensureActive(); attempt.admit(token) }
                        finally { item.compareAndSet(attempt, null); attempt.close() }
                    caller.ensureActive()
                    val expectedUnresolved: DescriptorUnresolvedReason?
                    val result: DescriptorBatchResult
                    when (outcome) {
                        is ObservedDescriptorForegroundResult.Unresolved -> {
                            expectedUnresolved = outcome.reason
                            result = progress.unresolved(token, outcome.reason)
                        }
                        is ObservedDescriptorForegroundResult.Finished -> {
                            expectedUnresolved = null
                            result = (outcome.result as? ObservedDescriptorBatchResult.Progress)?.value
                                ?: return DescriptorRootBatchResult.AttemptStopped(outcome)
                        }
                        else -> return DescriptorRootBatchResult.AttemptStopped(outcome)
                    }
                    caller.ensureActive()
                    val saved: DescriptorBatchSnapshot
                    val stored: DescriptorBatchItem
                    when (result) {
                        is DescriptorBatchResult.Recorded -> { saved = result.batch; stored = result.item }
                        is DescriptorBatchResult.AlreadyRecorded -> { saved = result.batch; stored = result.item }
                        else -> return DescriptorRootBatchResult.ProgressRefused(result)
                    }
                    if (saved == token.batch || saved.action != action || saved.receipt != receipt ||
                        stored.documentId != token.documentId || stored.observationDigest != token.observationDigest || stored.grammar != token.grammar ||
                        (expectedUnresolved == null && stored !is DescriptorBatchItem.Admitted) ||
                        (expectedUnresolved != null && (stored !is DescriptorBatchItem.Unresolved || stored.reason != expectedUnresolved))) {
                        return DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.Changed)
                    }
                    batch = saved
                    if (expectedUnresolved == null) admitted++ else unresolved++
                }
                else -> return DescriptorRootBatchResult.ProgressRefused(next)
            }
        }
    }
}
