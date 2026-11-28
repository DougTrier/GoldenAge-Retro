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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One caller-driven bridge result; a continuation is the exact charged permit, never a new lease. */
internal sealed interface ScanEntryDispatchResult {
    data class Admission(val result: ScanScheduleAcquireResult) : ScanEntryDispatchResult
    /** Optional work refused capacity before the adapter ran; this permit is not directory-completion evidence. */
    data class BackgroundBusy(val continuation: ScanScheduledPermit) : ScanEntryDispatchResult
    data class Directory(
        val result: ScanDirectoryAdapterResult,
        val continuation: ScanScheduledPermit? = null,
        val entryLabel: String? = null,
    ) : ScanEntryDispatchResult
    data class CompletedRoot(val receipt: ScanPublicationReceipt) : ScanEntryDispatchResult
    data class ReceiptRefused(val result: ScanPublicationAdmissionResult) : ScanEntryDispatchResult
    data class Root(
        val result: ScanRootFinishResult,
        val continuation: ScanScheduledPermit? = null,
    ) : ScanEntryDispatchResult
}

/**
 * A caller-driven entry bridge for an existing durable scan request. It owns no loop, query,
 * grant, deadline, staging write or content publication. The caller schedules later calls explicitly.
 */
internal class ScanEntryCoordinator private constructor(
    private val scheduler: ScanAdmissionScheduler,
    private val adapter: ScanDirectoryAdapter,
    private val rootFinishGate: ScanRootFinishGate,
    private val receipts: ScanPublicationReceipts,
    private val beforeReceipt: suspend () -> Unit,
) {
    init {
        require(scheduler.ownerGeneration == adapter.ownerGeneration)
        require(scheduler.ownerGeneration == rootFinishGate.ownerGeneration)
        require(scheduler.ownerGeneration == receipts.ownerGeneration)
    }

    internal val ownerGeneration: java.util.UUID get() = scheduler.ownerGeneration

    /** Acquires at most one already-requested durable permit; it never creates an admission. */
    suspend fun dispatchNext(): ScanEntryDispatchResult {
        val acquired = scheduler.acquire()
        val permit = acquired.permit ?: return ScanEntryDispatchResult.Admission(acquired.result)
        check(acquired.result == ScanScheduleAcquireResult.Acquired)
        return dispatch(permit)
    }

    /** Resumes exactly one retained permit for one directory attempt; it never loops traversal. */
    suspend fun dispatch(permit: ScanScheduledPermit): ScanEntryDispatchResult {
        var entryLabel: String? = null
        val result = try {
            LibraryBackgroundWork.run { adapter.run(permit) { entryLabel = it } }
        } catch (_: LibraryBackgroundBusyException) {
            return ScanEntryDispatchResult.BackgroundBusy(permit)
        }
        // The adapter rechecks this exact permit and storage access after any budget wait.
        return when (result) {
            ScanDirectoryAdapterResult.DirectoryComplete,
            ScanDirectoryAdapterResult.FrontierAtCapacity -> ScanEntryDispatchResult.Directory(result, permit)
            ScanDirectoryAdapterResult.FrontierEmpty -> finish(permit)
            else -> ScanEntryDispatchResult.Directory(result, entryLabel = entryLabel)
        }
    }

    /** Delegates cancellation so the adapter can signal its exact in-flight query, if any. */
    suspend fun stop(generationId: UUID): ScanScheduleStopResult = adapter.stop(generationId)

    private suspend fun finish(permit: ScanScheduledPermit): ScanEntryDispatchResult {
        val result = rootFinishGate.finish(permit)
        if (result != ScanRootFinishResult.Completed) return ScanEntryDispatchResult.Root(
            result,
            if (result == ScanRootFinishResult.Incomplete) permit else null,
        )
        currentCoroutineContext().ensureActive()
        beforeReceipt()
        currentCoroutineContext().ensureActive()
        val prior = receipts.receipt(permit.rootId)
        val admitted = receipts.admit(permit.generationId, prior?.generationId)
        // The store protects acknowledged writes. Cancellation can preserve a receipt but cannot
        // release it to a stopped foreground owner or authorize another provider operation.
        currentCoroutineContext().ensureActive()
        return when (admitted) {
            is ScanPublicationAdmissionResult.Admitted -> ScanEntryDispatchResult.CompletedRoot(admitted.receipt)
            is ScanPublicationAdmissionResult.AlreadyAdmitted -> ScanEntryDispatchResult.CompletedRoot(admitted.receipt)
            else -> ScanEntryDispatchResult.ReceiptRefused(admitted)
        }
    }

    internal companion object {
        /** Uses the one scheduler cached by this [DurableStore] generation. */
        suspend fun open(store: DurableStore, grants: PersistedSafGrants,
            reader: SafChildReader, beforeReceipt: suspend () -> Unit = {}): ScanEntryCoordinator {
            val staging = store.scans()
            val scheduler = store.scanScheduler()
            return ScanEntryCoordinator(
                scheduler,
                ScanDirectoryAdapter(staging, scheduler, grants, reader),
                ScanRootFinishGate(staging, scheduler, grants),
                store.scanPublicationReceipts(), beforeReceipt,
            )
        }
    }
}
