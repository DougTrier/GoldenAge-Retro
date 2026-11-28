/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Opaque process-local reservation. It authorizes neither a grant nor a provider operation. */
internal class ScanScheduledPermit internal constructor(val rootId: String, val generationId: UUID,
    internal val token: UUID)
internal enum class ScanScheduleRequestResult { AllocationRefused, Queued, AlreadyQueued, TerminalRetained, RootBusy, AtCapacity, GenerationUnavailable, StoreChanged }
internal sealed interface ScanScheduleStartResult {
    data object Started : ScanScheduleStartResult
    data object AlreadyStarted : ScanScheduleStartResult
    data class StageRefused(val result: ScanStageBeginResult) : ScanScheduleStartResult
    data class AdmissionRefused(val result: ScanAdmissionRequestResult) : ScanScheduleStartResult
    data object OrphanFenced : ScanScheduleStartResult
    data object StoreChanged : ScanScheduleStartResult
}
internal enum class ScanScheduleAcquireResult { Acquired, Empty, Waiting, ChargeRefused, StoreChanged }
internal data class ScanScheduleAcquire(val result: ScanScheduleAcquireResult, val permit: ScanScheduledPermit?)
internal enum class ScanScheduleRetryResult { Requeued, Exhausted, Refused, InvalidPermit, StoreChanged }
internal enum class ScanScheduleStopResult { CancelledQueued, CancellingActive, Missing, Refused, StoreChanged }
internal enum class ScanScheduleContinueResult { Retained, Cancelling, InvalidPermit }
internal enum class ScanScheduleFinishResult { Completed, Incomplete, Refused, InvalidPermit, StoreChanged }

/**
 * The single app-owned bridge for one DurableStore lifetime. Durable checkpoints, not resident
 * state, own FIFO sequence, attempt count and retry delay. No provider call occurs in this class.
 */
internal class ScanAdmissionScheduler(private val admissions: ScanAdmissionCheckpoints,
    private val clockMillis: () -> Long, private val retryPolicy: ScanRetryPolicy = ScanRetryPolicy(),
    private val maxPermits: Int = 4) {
    private data class Pending(val checkpoint: ScanAdmissionCheckpoint, val eligibleAt: Long)
    private data class Active(val permit: ScanScheduledPermit, val checkpoint: ScanAdmissionCheckpoint,
        var cancelling: Boolean)
    private val mutex = Mutex()
    private val pending = mutableMapOf<UUID, Pending>()
    private val active = mutableMapOf<UUID, Active>()

    internal val ownerGeneration: UUID get() = admissions.ownerGeneration

    init { require(maxPermits in 1..4) }

    suspend fun request(generationId: UUID): ScanScheduleRequestResult = mutex.withLock {
        when (val result = admissions.request(generationId)) {
            is ScanAdmissionRequestResult.Queued -> {
                pending[generationId] = Pending(result.checkpoint, deadline(result.checkpoint.retryDelayMillis))
                ScanScheduleRequestResult.Queued
            }
            ScanAdmissionRequestResult.AllocationRefused -> ScanScheduleRequestResult.AllocationRefused
            ScanAdmissionRequestResult.AlreadyQueued -> ScanScheduleRequestResult.AlreadyQueued
            ScanAdmissionRequestResult.TerminalRetained -> ScanScheduleRequestResult.TerminalRetained
            ScanAdmissionRequestResult.RootBusy -> ScanScheduleRequestResult.RootBusy
            ScanAdmissionRequestResult.AtCapacity -> ScanScheduleRequestResult.AtCapacity
            ScanAdmissionRequestResult.GenerationUnavailable -> ScanScheduleRequestResult.GenerationUnavailable
            ScanAdmissionRequestResult.StoreChanged -> ScanScheduleRequestResult.StoreChanged
        }
    }

    /**
     * Atomically begins exact staging and creates its durable request before adding resident state.
     * It never acquires a permit or starts a provider operation.
     */
    internal suspend fun start(staging: ScanStaging,
        request: ScanGenerationRequest): ScanScheduleStartResult = mutex.withLock {
        if (staging.ownerGeneration != ownerGeneration) return@withLock ScanScheduleStartResult.StoreChanged
        when (val result = staging.beginAndRequest(request, admissions)) {
            is ScanStartTransactionResult.Queued -> {
                pending[request.generationId] = Pending(result.checkpoint, deadline(result.checkpoint.retryDelayMillis))
                ScanScheduleStartResult.Started
            }
            is ScanStartTransactionResult.Existing -> {
                if (result.checkpoint.phase == ScanAdmissionCheckpoints.QUEUED &&
                    request.generationId !in active) {
                    pending.putIfAbsent(request.generationId,
                        Pending(result.checkpoint, deadline(result.checkpoint.retryDelayMillis)))
                }
                ScanScheduleStartResult.AlreadyStarted
            }
            is ScanStartTransactionResult.StageRefused -> ScanScheduleStartResult.StageRefused(result.result)
            is ScanStartTransactionResult.AdmissionRefused -> ScanScheduleStartResult.AdmissionRefused(result.result)
            ScanStartTransactionResult.OrphanFenced -> ScanScheduleStartResult.OrphanFenced
            ScanStartTransactionResult.StoreChanged -> ScanScheduleStartResult.StoreChanged
        }
    }

    /** Reconstructs bounded durable FIFO; every charged row is first recovered at the durable tail. */
    suspend fun recover(): ScanAdmissionSnapshotResult = mutex.withLock {
        var snapshot = admissions.nonterminal()
        if (snapshot !is ScanAdmissionSnapshotResult.Available) return@withLock snapshot
        // A live adapter retains its charged permit until its provider query has actually
        // quiesced. Recover only repairs charged rows without that in-process owner; otherwise a
        // recreated foreground controller could overwrite cancellation ownership mid-cleanup.
        for (checkpoint in snapshot.checkpoints) if (checkpoint.phase == ScanAdmissionCheckpoints.CHARGED &&
            checkpoint.generationId !in active) {
            admissions.recoverCharged(checkpoint.generationId, checkpoint.revision)
        }
        snapshot = admissions.nonterminal()
        if (snapshot !is ScanAdmissionSnapshotResult.Available) return@withLock snapshot
        val retained = snapshot.checkpoints.associateBy { it.generationId }
        pending.keys.retainAll(retained.keys - active.keys)
        for (checkpoint in snapshot.checkpoints) if (checkpoint.phase == ScanAdmissionCheckpoints.QUEUED && checkpoint.generationId !in active) {
            pending[checkpoint.generationId] = pending[checkpoint.generationId]?.takeIf { it.checkpoint.revision == checkpoint.revision }
                ?: Pending(checkpoint, deadline(checkpoint.retryDelayMillis))
        }
        snapshot
    }

    /** Reserves a local slot, then charges the same durable checkpoint before any future dispatch. */
    suspend fun acquire(): ScanScheduleAcquire = mutex.withLock {
        if (active.size >= maxPermits) return@withLock ScanScheduleAcquire(ScanScheduleAcquireResult.Waiting, null)
        val now = now()
        val candidate = pending.values.filter { it.eligibleAt <= now }.minByOrNull { it.checkpoint.sequence }
            ?: return@withLock ScanScheduleAcquire(if (pending.isEmpty()) ScanScheduleAcquireResult.Empty else ScanScheduleAcquireResult.Waiting, null)
        val checkpoint = candidate.checkpoint
        val delay = retryPolicy.nextDelayMillis(checkpoint.attemptsStarted + 1) ?: 0
        when (val charged = admissions.charge(checkpoint.generationId, checkpoint.revision, delay)) {
            is ScanAdmissionMutationResult.Updated -> {
                pending.remove(checkpoint.generationId)
                val permit = ScanScheduledPermit(checkpoint.rootId, checkpoint.generationId, UUID.randomUUID())
                active[checkpoint.generationId] = Active(permit, charged.checkpoint, false)
                ScanScheduleAcquire(ScanScheduleAcquireResult.Acquired, permit)
            }
            ScanAdmissionMutationResult.StoreChanged -> ScanScheduleAcquire(ScanScheduleAcquireResult.StoreChanged, null)
            else -> {
                pending.remove(checkpoint.generationId)
                ScanScheduleAcquire(ScanScheduleAcquireResult.ChargeRefused, null)
            }
        }
    }

    /** Call only after the provider owner has quiesced; durable retry moves to FIFO tail first. */
    suspend fun retryAfterQuiescence(permit: ScanScheduledPermit): ScanScheduleRetryResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.cancelling) return@withLock cancelActive(current)
        retryActive(current)
    }

    /** A completed directory keeps its charged permit/checkpoint for a later frontier claim. */
    suspend fun continueAfterDirectory(permit: ScanScheduledPermit): ScanScheduleContinueResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleContinueResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleContinueResult.InvalidPermit
        if (current.cancelling) ScanScheduleContinueResult.Cancelling else ScanScheduleContinueResult.Retained
    }

    /**
     * A noncomplete directory cannot re-enter durable scheduling until staging cleanup settles.
     * The permit remains active during each bounded cleanup transaction and no provider work runs here.
     */
    suspend fun retryAfterCleanup(permit: ScanScheduledPermit,
        cleanupStep: suspend () -> ScanRequeueResult): ScanScheduleRetryResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.cancelling) return@withLock cancelActive(current)
        repeat(MAX_CLEANUP_STEPS) {
            when (cleanupStep()) {
                ScanRequeueResult.CleanupStarted, ScanRequeueResult.Cleaning -> Unit
                ScanRequeueResult.Requeued -> return@withLock retryActive(current)
                ScanRequeueResult.StoreChanged -> return@withLock ScanScheduleRetryResult.StoreChanged
                else -> return@withLock cancelActive(current)
            }
        }
        error("Bounded scan cleanup did not settle")
    }

    /** Queue cancellation is durable immediately; active cancellation retains its slot until quiescence. */
    suspend fun stop(generationId: UUID): ScanScheduleStopResult = mutex.withLock {
        val activeAttempt = active[generationId]
        if (activeAttempt != null) { activeAttempt.cancelling = true; return@withLock ScanScheduleStopResult.CancellingActive }
        val queued = pending[generationId] ?: return@withLock ScanScheduleStopResult.Missing
        when (admissions.cancel(generationId, queued.checkpoint.revision)) {
            is ScanAdmissionMutationResult.Updated -> { pending.remove(generationId); ScanScheduleStopResult.CancelledQueued }
            ScanAdmissionMutationResult.StoreChanged -> ScanScheduleStopResult.StoreChanged
            else -> { pending.remove(generationId); ScanScheduleStopResult.Refused }
        }
    }

    suspend fun cancelAfterQuiescence(permit: ScanScheduledPermit): ScanScheduleRetryResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleRetryResult.InvalidPermit
        current.cancelling = true
        cancelActive(current)
    }

    /**
     * Revalidates a root-finisher's permit after its external grant lookup, then holds ownership
     * through fence and cancellation so a retry cannot replace the attempt between those writes.
     * [fenceStep] is provider-free staging work only; the caller has already reached quiescence.
     */
    suspend fun cancelAfterFencing(permit: ScanScheduledPermit,
        fenceStep: suspend () -> ScanFenceResult): ScanScheduleRetryResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleRetryResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleRetryResult.InvalidPermit
        if (fenceStep() == ScanFenceResult.StoreChanged) return@withLock ScanScheduleRetryResult.StoreChanged
        current.cancelling = true
        cancelActive(current)
    }

    /** Explicit root-only seal; Empty/one directory success must never call this implicitly. */
    suspend fun finishAfterRootComplete(permit: ScanScheduledPermit): ScanScheduleFinishResult = mutex.withLock {
        val current = active[permit.generationId] ?: return@withLock ScanScheduleFinishResult.InvalidPermit
        if (current.permit !== permit) return@withLock ScanScheduleFinishResult.InvalidPermit
        if (current.cancelling) return@withLock ScanScheduleFinishResult.Refused
        when (admissions.completeFrontier(permit.generationId, current.checkpoint.revision)) {
            is ScanAdmissionMutationResult.Updated -> {
                active.remove(permit.generationId); ScanScheduleFinishResult.Completed
            }
            ScanAdmissionMutationResult.Incomplete -> ScanScheduleFinishResult.Incomplete
            ScanAdmissionMutationResult.StoreChanged -> ScanScheduleFinishResult.StoreChanged
            else -> ScanScheduleFinishResult.Refused
        }
    }

    private suspend fun retryActive(current: Active): ScanScheduleRetryResult = when (
        val result = admissions.retry(current.permit.generationId, current.checkpoint.revision, current.checkpoint.retryDelayMillis)
    ) {
        is ScanAdmissionMutationResult.Updated -> {
            active.remove(current.permit.generationId)
            pending[current.permit.generationId] = Pending(result.checkpoint, deadline(result.checkpoint.retryDelayMillis))
            ScanScheduleRetryResult.Requeued
        }
        ScanAdmissionMutationResult.Exhausted -> { active.remove(current.permit.generationId); ScanScheduleRetryResult.Exhausted }
        ScanAdmissionMutationResult.StoreChanged -> ScanScheduleRetryResult.StoreChanged
        else -> { active.remove(current.permit.generationId); ScanScheduleRetryResult.Refused }
    }

    private suspend fun cancelActive(current: Active): ScanScheduleRetryResult = when (
        admissions.cancel(current.permit.generationId, current.checkpoint.revision)
    ) {
        is ScanAdmissionMutationResult.Updated -> { active.remove(current.permit.generationId); ScanScheduleRetryResult.Refused }
        ScanAdmissionMutationResult.StoreChanged -> ScanScheduleRetryResult.StoreChanged
        else -> { active.remove(current.permit.generationId); ScanScheduleRetryResult.Refused }
    }

    private fun deadline(delayMillis: Long): Long = Math.addExact(now(), delayMillis)
    private fun now(): Long = clockMillis().also { require(it >= 0) }
    private companion object { const val MAX_CLEANUP_STEPS = 2_048 }
}
