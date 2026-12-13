/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import kotlinx.coroutines.CancellationException

/**
 * Brings the unified index up to date outside a scan (the prerequisite of step 3 in docs/plans/UNIFIED-LIBRARY-UI.md):
 * provider games admitted since the last scan join it now instead of at the next scan. It publishes once and never
 * restarts a publication left part-way, since restarts belong to an explicit scan (as `LibraryPublicationWork` keeps
 * them); such a case is left for the next scan.
 */
object UnifiedLibraryRefresh {
    enum class Outcome { PUBLISHED, LEFT_FOR_SCAN, NOT_PUBLISHED }

    /** An inconclusive inventory check falls back to the normal publisher, including its restart rules. */
    suspend fun currentForInventory(context: Context, leftOut: UnifiedLibraryLeftOut): Boolean = try {
        UnifiedLibraryPublications.open(context, leftOut = leftOut).currentForInventory()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    suspend fun now(context: Context, leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE): Outcome =
        outcome(UnifiedLibraryPublications.open(context, leftOut = leftOut).publish())

    internal fun outcome(result: UnifiedLibraryPublication): Outcome = when (result) {
        is UnifiedLibraryPublication.Published -> Outcome.PUBLISHED
        is UnifiedLibraryPublication.RestartRequired -> Outcome.LEFT_FOR_SCAN
        else -> Outcome.NOT_PUBLISHED
    }
}
