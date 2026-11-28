/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

/**
 * What one [CacheTransferOwner.transfer] call returned. Admission refusals are typed and open no stream; every failure,
 * including cancellation ([java.util.concurrent.CancellationException]), is thrown with its identity kept.
 */
sealed interface CacheTransferOwnerResult {
    /**
     * The whole set was copied and verified by the unchanged engine, every owned stream closed cleanly, and the attempt
     * was still current, uncancelled and open at publication. Observed staging only: not fsync, readback, durable
     * publication, a receipt or launch readiness (INV-08/90/102/128).
     */
    data class Staged(val staging: CacheTransferVerifiedStaging) : CacheTransferOwnerResult

    /** Another attempt is active; nothing was opened and that attempt was neither cancelled nor cleared. */
    data object Busy : CacheTransferOwnerResult

    /** The owner is permanently closed; nothing was opened. */
    data object Closed : CacheTransferOwnerResult
}
