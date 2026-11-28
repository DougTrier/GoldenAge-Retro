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
 * What one [StorageCopySelectionOwner.select] call returned (baseline 239). Only [Observed] carries a selection; a
 * failure of the attempt is thrown with its identity kept, never converted into one of these.
 */
sealed interface StorageCopySelectionOwnerResult {
    /**
     * The unchanged selector's result for a still-current, uncancelled attempt of an open owner, now retained. An
     * observation only: no authority to scan, launch or read files, and no claim of cache presence or network success.
     */
    data class Observed(val selection: StorageCopySelection) : StorageCopySelectionOwnerResult

    /** Another attempt is active; nothing was computed and that attempt and the retained state are untouched. */
    data object Busy : StorageCopySelectionOwnerResult

    /** The owner is permanently closed: refused at admission, or closed before this attempt could publish. */
    data object Closed : StorageCopySelectionOwnerResult

    /** Cancellation was requested before this attempt could publish; nothing was retained. */
    data object Cancelled : StorageCopySelectionOwnerResult
}
