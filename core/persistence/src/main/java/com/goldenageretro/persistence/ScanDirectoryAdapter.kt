/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import android.provider.DocumentsContract.Document
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One directory only; neither outcome is authority to complete or publish a root. */
internal enum class ScanDirectoryAdapterResult {
    DirectoryComplete, FrontierEmpty, FrontierAtCapacity, Retrying, TimedOut, Cancelled, GrantUnavailable,
    Fenced, InvalidPermit, StoreChanged, AlreadyRunning,
}

/**
 * Bounded bridge from one already-charged scheduler permit to one durable directory lease.
 * It does not request/admit permits, recurse, publish, reconcile, parse or replace root state.
 */
internal class ScanDirectoryAdapter(
    private val staging: ScanStaging,
    private val scheduler: ScanAdmissionScheduler,
    private val grants: PersistedSafGrants,
    private val reader: SafChildReader,
    private val monotonicMillis: () -> Long = { SystemClock.elapsedRealtime() },
    private val waitForDeadline: suspend (Long) -> Unit = { delay(it) },
) {
    private enum class AttemptEnd { Stopped, TimedOut }
    private data class Attempt(
        val permit: ScanScheduledPermit,
        val signal: CancellationSignal,
        val writeMutex: Mutex = Mutex(),
        var end: AttemptEnd? = null,
        var deadlineAtMillis: Long? = null,
        /** The picked folder's own name, read only for the root directory; absent is normal (baseline 21). */
        var rootLabel: String? = null,
        val entryFailure: (String) -> Unit = {},
    )
    private sealed interface PreparedAttempt {
        data class Ready(val lease: ScanFrontierLease, val treeUri: Uri) : PreparedAttempt
        data class Finished(val result: ScanDirectoryAdapterResult) : PreparedAttempt
    }
    private sealed interface ClaimedAttempt {
        data class Lease(val lease: ScanFrontierLease) : ClaimedAttempt
        data class Finished(val result: ScanDirectoryAdapterResult) : ClaimedAttempt
    }
    private val attempts = mutableMapOf<UUID, Attempt>()
    private val mutex = Mutex()
    internal val ownerGeneration: UUID get() = staging.ownerGeneration

    /** Runs at most one claimed directory and retains a successful permit for a later frontier claim. */
    suspend fun run(
        permit: ScanScheduledPermit,
        entryFailure: (String) -> Unit = {},
    ): ScanDirectoryAdapterResult = coroutineScope {
        val attempt = Attempt(permit, CancellationSignal(), entryFailure = entryFailure)
        if (!register(attempt)) return@coroutineScope ScanDirectoryAdapterResult.AlreadyRunning
        try {
            when (val prepared = prepare(attempt)) {
                is PreparedAttempt.Finished -> prepared.result
                is PreparedAttempt.Ready -> readAndResolve(attempt, prepared)
            }
        } finally {
            withContext(NonCancellable) { unregister(attempt) }
        }
    }

    /** Claim/root/grant checks precede the only public query; every refusal stays provider-free. */
    private suspend fun prepare(attempt: Attempt): PreparedAttempt {
        retainedResult(attempt)?.let { return PreparedAttempt.Finished(it) }
        val claim = claim(attempt)
        if (claim is ClaimedAttempt.Finished) return PreparedAttempt.Finished(claim.result)
        val lease = (claim as ClaimedAttempt.Lease).lease
        val readable = ScanTrace.time("walk.root_lookup") { staging.readableRoot(attempt.permit.generationId) }
        val root = (readable as? ScanReadableRootResult.Available)?.root
            ?: return PreparedAttempt.Finished(if (readable is ScanReadableRootResult.StoreChanged) {
                ScanDirectoryAdapterResult.StoreChanged
            } else stopAndFence(attempt))
        val treeUri = Uri.parse(root.grantUri)
        if (!ScanTrace.time("walk.persisted_grant") { grants.hasPersistedRead(treeUri) }) {
            return PreparedAttempt.Finished(stopAndFence(attempt, ScanDirectoryAdapterResult.GrantUnavailable))
        }
        return retainedResult(attempt)?.let { PreparedAttempt.Finished(it) }
            ?: PreparedAttempt.Ready(lease, treeUri)
    }

    private suspend fun claim(attempt: Attempt): ClaimedAttempt {
        val claim = ScanTrace.time("walk.claim") { staging.claim(attempt.permit.generationId, 1) }
        return when (claim.result) {
            ScanFrontierClaimResult.Claimed -> ClaimedAttempt.Lease(claim.entries.single())
            // This attempt holds the generation's only permit, so a row still claimed now has no live reader: a process
            // died reading it. It is cleaned and queued again, never left to keep the walk unfinished for ever (found
            // 2026-10-10 after a death at the walk cut; INV-433).
            ScanFrontierClaimResult.Empty -> ClaimedAttempt.Finished(
                if (staging.hasClaimed(attempt.permit.generationId) == true) {
                    requeueAfterQuiescence(attempt, ScanDirectoryAdapterResult.Retrying)
                } else retain(attempt, ScanDirectoryAdapterResult.FrontierEmpty),
            )
            ScanFrontierClaimResult.AtCapacity -> ClaimedAttempt.Finished(
                retain(attempt, ScanDirectoryAdapterResult.FrontierAtCapacity),
            )
            ScanFrontierClaimResult.StoreChanged -> ClaimedAttempt.Finished(ScanDirectoryAdapterResult.StoreChanged)
            else -> ClaimedAttempt.Finished(stopAndFence(attempt))
        }
    }

    private suspend fun retainedResult(attempt: Attempt): ScanDirectoryAdapterResult? = when (
        scheduler.continueAfterDirectory(attempt.permit)
    ) {
        ScanScheduleContinueResult.Retained -> null
        ScanScheduleContinueResult.Cancelling -> stopAndFence(attempt)
        ScanScheduleContinueResult.InvalidPermit -> ScanDirectoryAdapterResult.InvalidPermit
    }

    private suspend fun readAndResolve(attempt: Attempt,
        prepared: PreparedAttempt.Ready): ScanDirectoryAdapterResult {
        var pending: List<ScanObservation>? = null
        return try {
            val outcome = readWithDeadline(
                attempt,
                prepared.treeUri,
                prepared.lease.entry.documentId,
                root = prepared.lease.entry.parentDocumentId == null,
            ) { batch ->
                pending?.let {
                    if (!stage(attempt, prepared.lease, it)) {
                        throw OperationCanceledException("Scan directory ended")
                    }
                }
                pending = batch
            }
            resolveRead(attempt, prepared.lease, pending, outcome)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { stopAndFence(attempt) }
            throw cancelled
        } catch (_: OperationCanceledException) {
            interrupted(attempt, pending, prepared.lease)
        } catch (failure: OwnedEntryFailure) {
            val result = retry(attempt, pending, prepared.lease)
            if (result == ScanDirectoryAdapterResult.Retrying) attempt.entryFailure(failure.entryLabel)
            result
        } catch (_: Exception) {
            retry(attempt, pending, prepared.lease)
        }
    }

    private suspend fun resolveRead(
        attempt: Attempt,
        lease: ScanFrontierLease,
        pending: List<ScanObservation>?,
        outcome: SafChildReadResult,
    ): ScanDirectoryAdapterResult = when (end(attempt)) {
        AttemptEnd.Stopped -> stopAndFence(attempt)
        AttemptEnd.TimedOut -> retryTimedOut(attempt)
        null -> if (outcome == SafChildReadResult.Complete) {
            completeRead(attempt, lease, pending ?: emptyList())
        }
        else retry(attempt, pending, lease)
    }

    private suspend fun completeRead(attempt: Attempt, lease: ScanFrontierLease,
        final: List<ScanObservation>): ScanDirectoryAdapterResult = when (complete(attempt, lease, final)) {
        ScanDirectoryResult.Recorded -> retain(attempt)
        else -> if (end(attempt) == AttemptEnd.TimedOut) {
            retryTimedOut(attempt)
        } else stopAndFence(attempt)
    }

    /** Stop first occupies the scheduler's cancellation state, then signals and fences this callback lane. */
    suspend fun stop(generationId: UUID): ScanScheduleStopResult {
        val result = scheduler.stop(generationId)
        if (result == ScanScheduleStopResult.CancellingActive) {
            val attempt = mutex.withLock { attempts[generationId] }
            attempt?.let { stop(it) }
            staging.fence(generationId)
        } else if (result == ScanScheduleStopResult.CancelledQueued &&
            staging.fence(generationId) == ScanFenceResult.StoreChanged) {
            return ScanScheduleStopResult.StoreChanged
        }
        return result
    }

    private suspend fun retry(
        attempt: Attempt,
        pending: List<ScanObservation>?,
        lease: ScanFrontierLease,
    ): ScanDirectoryAdapterResult {
        when (end(attempt)) {
            AttemptEnd.Stopped -> return stopAndFence(attempt)
            AttemptEnd.TimedOut -> return retryTimedOut(attempt)
            null -> Unit
        }
        try {
            pending?.let {
                if (!stage(attempt, lease, it)) return interrupted(attempt, null, lease)
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { stopAndFence(attempt, ScanDirectoryAdapterResult.Fenced) }
            throw cancelled
        } catch (_: Exception) {
            return stopAndFence(attempt, ScanDirectoryAdapterResult.Fenced)
        }
        when (end(attempt)) {
            AttemptEnd.Stopped -> return stopAndFence(attempt)
            AttemptEnd.TimedOut -> return retryTimedOut(attempt)
            null -> Unit
        }
        return requeueAfterQuiescence(attempt, ScanDirectoryAdapterResult.Retrying)
    }

    /** A timed-out query is partial until the reader returns; it then follows bounded durable retry. */
    private suspend fun retryTimedOut(attempt: Attempt): ScanDirectoryAdapterResult =
        requeueAfterQuiescence(attempt, ScanDirectoryAdapterResult.TimedOut)

    private suspend fun requeueAfterQuiescence(attempt: Attempt,
        result: ScanDirectoryAdapterResult): ScanDirectoryAdapterResult {
        return when (scheduler.retryAfterCleanup(attempt.permit) {
            staging.requeueClaimed(attempt.permit.generationId)
        }) {
            ScanScheduleRetryResult.Requeued -> result
            ScanScheduleRetryResult.StoreChanged -> ScanDirectoryAdapterResult.StoreChanged
            else -> if (staging.fence(attempt.permit.generationId) == ScanFenceResult.StoreChanged) {
                ScanDirectoryAdapterResult.StoreChanged
            } else if (end(attempt) == AttemptEnd.Stopped) {
                ScanDirectoryAdapterResult.Cancelled
            } else result
        }
    }

    /** Serializes timer expiry with staging writes; provider I/O never enters this gate. */
    private suspend fun stage(attempt: Attempt, lease: ScanFrontierLease,
        rows: List<ScanObservation>): Boolean = attempt.writeMutex.withLock {
        if (endLocked(attempt) != null) return@withLock false
        check(ScanTrace.time("walk.stage_rows") { staging.record(attempt.permit.generationId, lease, rows) } ==
            ScanObservationResult.Recorded) {
            "Scan lease no longer accepts rows"
        }
        val children = children(rows)
        ScanTrace.walkBatch("intermediate", rows.size, children.size)
        if (children.isNotEmpty()) check(ScanTrace.time("walk.admit_children") {
            staging.admitChildren(attempt.permit.generationId, lease, children)
        } == ScanChildAdmissionResult.Admitted) { "Scan lease no longer accepts child frontier" }
        true
    }

    private suspend fun complete(attempt: Attempt, lease: ScanFrontierLease,
        rows: List<ScanObservation>): ScanDirectoryResult? = attempt.writeMutex.withLock {
        if (endLocked(attempt) != null) null else ScanTrace.time("walk.complete_directory") {
            val children = children(rows)
            ScanTrace.walkBatch("final", rows.size, children.size)
            staging.completeDirectory(attempt.permit.generationId, lease, rows, children,
                attempt.rootLabel.takeIf { lease.entry.parentDocumentId == null })
        }
    }

    private suspend fun retain(attempt: Attempt,
        result: ScanDirectoryAdapterResult = ScanDirectoryAdapterResult.DirectoryComplete): ScanDirectoryAdapterResult =
        when (scheduler.continueAfterDirectory(attempt.permit)) {
            ScanScheduleContinueResult.Retained -> result
            ScanScheduleContinueResult.Cancelling -> stopAndFence(attempt)
            ScanScheduleContinueResult.InvalidPermit -> ScanDirectoryAdapterResult.InvalidPermit
        }

    private suspend fun stopAndFence(attempt: Attempt,
        result: ScanDirectoryAdapterResult = ScanDirectoryAdapterResult.Cancelled,
    ): ScanDirectoryAdapterResult = withContext(NonCancellable) {
        stop(attempt)
        staging.fence(attempt.permit.generationId)
        when (scheduler.cancelAfterQuiescence(attempt.permit)) {
            ScanScheduleRetryResult.StoreChanged -> ScanDirectoryAdapterResult.StoreChanged
            ScanScheduleRetryResult.InvalidPermit -> ScanDirectoryAdapterResult.InvalidPermit
            else -> result
        }
    }

    private suspend fun register(attempt: Attempt): Boolean = mutex.withLock {
        if (attempts.containsKey(attempt.permit.generationId)) false else {
            attempts[attempt.permit.generationId] = attempt; true
        }
    }
    private suspend fun unregister(attempt: Attempt) = mutex.withLock {
        if (attempts[attempt.permit.generationId] === attempt) attempts.remove(attempt.permit.generationId)
    }

    private suspend fun interrupted(attempt: Attempt, pending: List<ScanObservation>?,
        lease: ScanFrontierLease): ScanDirectoryAdapterResult = when (end(attempt)) {
        AttemptEnd.Stopped -> stopAndFence(attempt)
        AttemptEnd.TimedOut -> retryTimedOut(attempt)
        null -> retry(attempt, pending, lease)
    }

    private suspend fun readWithDeadline(attempt: Attempt, treeUri: Uri, documentId: String, root: Boolean,
        accept: suspend (List<ScanObservation>) -> Unit): SafChildReadResult = coroutineScope {
        val deadlineAt = startDeadline(attempt)
        val watchdog = launch { awaitDeadline(attempt, deadlineAt) }
        try {
            if (root) attempt.rootLabel = ScanTrace.time("walk.root_name") {
                reader.rootName(treeUri, documentId, attempt.signal)
            }
            ScanTrace.time("walk.query") {
                reader.read(treeUri, documentId, attempt.signal, profileWalk = true) { accept(it) }
            }
        } finally {
            withContext(NonCancellable) {
                closeDeadline(attempt, deadlineAt)
                watchdog.cancelAndJoin()
            }
        }
    }

    private suspend fun startDeadline(attempt: Attempt): Long = attempt.writeMutex.withLock {
        check(attempt.deadlineAtMillis == null && attempt.end == null) { "Scan attempt already ended" }
        Math.addExact(now(), ATTEMPT_DEADLINE_MILLIS).also { attempt.deadlineAtMillis = it }
    }

    private suspend fun awaitDeadline(attempt: Attempt, deadlineAt: Long) {
        while (true) {
            val remaining = deadlineAt - now()
            if (remaining <= 0L) break
            waitForDeadline(remaining)
        }
        attempt.writeMutex.withLock {
            if (attempt.deadlineAtMillis == deadlineAt && attempt.end == null) {
                attempt.end = AttemptEnd.TimedOut
                attempt.signal.cancel()
            }
        }
    }

    private suspend fun closeDeadline(attempt: Attempt, deadlineAt: Long) = attempt.writeMutex.withLock {
        if (attempt.deadlineAtMillis == deadlineAt) {
            endLocked(attempt)
            attempt.deadlineAtMillis = null
        }
    }

    private suspend fun end(attempt: Attempt): AttemptEnd? = attempt.writeMutex.withLock { endLocked(attempt) }

    private fun endLocked(attempt: Attempt): AttemptEnd? {
        val deadlineAt = attempt.deadlineAtMillis
        if (deadlineAt != null && now() >= deadlineAt && attempt.end == null) {
            attempt.end = AttemptEnd.TimedOut
            attempt.signal.cancel()
        }
        return attempt.end
    }

    /** An explicit user stop supersedes a timeout retry and remains terminal. */
    private suspend fun stop(attempt: Attempt) = attempt.writeMutex.withLock {
        if (attempt.end != AttemptEnd.Stopped) {
            attempt.end = AttemptEnd.Stopped
            attempt.signal.cancel()
        }
    }

    private fun now(): Long = monotonicMillis().also { require(it >= 0L) }
    private fun children(rows: List<ScanObservation>): List<String> = rows.filter {
        it.mimeType == Document.MIME_TYPE_DIR
    }.map { it.documentId }

    private companion object { const val ATTEMPT_DEADLINE_MILLIS = 30_000L }
}
