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

/**
 * Caller-owned scan-session facade. It retains no live continuation and never schedules a loop.
 * The caller separately chooses when to start, recover, dispatch once, resume a continuation, or
 * stop. Provider, deadline, quiescence, root-finish and durable queue ownership stay below it.
 */
internal class ScanSessionCoordinator private constructor(
    private val scheduler: ScanAdmissionScheduler,
    private val startCoordinator: ScanStartCoordinator,
    private val entryCoordinator: ScanEntryCoordinator,
) {
    init {
        require(scheduler.ownerGeneration == startCoordinator.ownerGeneration)
        require(scheduler.ownerGeneration == entryCoordinator.ownerGeneration)
    }

    /** Durable start only; this call cannot acquire a permit or invoke a reader. */
    suspend fun start(request: ScanGenerationRequest): ScanScheduleStartResult =
        startCoordinator.start(request)

    /** Rebuilds only the existing durable scheduler queue; the caller decides any later dispatch. */
    suspend fun recover(): ScanAdmissionSnapshotResult = scheduler.recover()

    /** One caller-selected entry attempt; no follow-up dispatch is scheduled by this facade. */
    suspend fun dispatchNext(): ScanEntryDispatchResult = entryCoordinator.dispatchNext()

    /** One caller-selected continuation attempt; the permit remains opaque and caller-held. */
    suspend fun dispatch(permit: ScanScheduledPermit): ScanEntryDispatchResult =
        entryCoordinator.dispatch(permit)

    /** Delegates Stop to the adapter owner that can signal an exact in-flight reader. */
    suspend fun stop(generationId: UUID): ScanScheduleStopResult = entryCoordinator.stop(generationId)

    internal companion object {
        /** Opens only matching coordinators from the current [DurableStore] generation. */
        suspend fun open(store: DurableStore, grants: PersistedSafGrants,
            reader: SafChildReader): ScanSessionCoordinator {
            val scheduler = store.scanScheduler()
            return ScanSessionCoordinator(
                scheduler,
                ScanStartCoordinator.open(store),
                ScanEntryCoordinator.open(store, grants, reader),
            )
        }
    }
}
