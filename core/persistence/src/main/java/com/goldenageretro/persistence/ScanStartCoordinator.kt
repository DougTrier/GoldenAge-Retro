/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * Starts one durable scan generation atomically. This boundary has no permit, provider, scanner
 * loop, retry, root-finish, reconciliation or publication authority.
 */
internal class ScanStartCoordinator private constructor(
    private val staging: ScanStaging,
    private val scheduler: ScanAdmissionScheduler,
) {
    init { require(staging.ownerGeneration == scheduler.ownerGeneration) }

    internal val ownerGeneration: java.util.UUID get() = scheduler.ownerGeneration

    suspend fun start(request: ScanGenerationRequest): ScanScheduleStartResult =
        scheduler.start(staging, request)

    internal companion object {
        /** Uses the one staging owner and scheduler cached by this [DurableStore] generation. */
        suspend fun open(store: DurableStore): ScanStartCoordinator = ScanStartCoordinator(
            store.scans(),
            store.scanScheduler(),
        )
    }
}
