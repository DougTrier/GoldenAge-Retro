/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the scanner owns this Stop flag. Publishers with external page hooks always commit one page at a time. */
internal class UnifiedScanPages(private val stopped: AtomicBoolean) {
    fun checkRunning() {
        if (stopped.get()) throw CancellationException("Scan stopped before the next provider page")
    }

    /** A 48-game source page can have 48 independent local drafts only if none were skipped or shared. */
    fun canStartPair(hasPrevious: Boolean, checkingHistory: Boolean, hasNext: Boolean, localOnly: Int): Boolean =
        hasPrevious && !checkingHistory && hasNext && localOnly == UnifiedLibrarySourceQueries.PAGE_SIZE

    /** Keep both complete validations in sequence. Failure of either leaves the previous durable cursor intact. */
    suspend fun <T> commitPair(
        store: DurableStore,
        first: suspend PooledConnection.(StoreMeta) -> T,
        second: suspend PooledConnection.(StoreMeta, T) -> T,
    ): T {
        val caller = currentCoroutineContext()
        return store.assetTransaction { meta ->
            caller.ensureActive()
            checkRunning()
            val previous = first(meta)
            caller.ensureActive()
            checkRunning()
            second(meta, previous)
        }
    }
}
