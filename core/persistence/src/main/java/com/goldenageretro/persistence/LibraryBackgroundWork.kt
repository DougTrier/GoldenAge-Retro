/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/** Optional work has reached its bounded waiting capacity; no work or execution grant was admitted. */
class LibraryBackgroundBusyException : IllegalStateException("Library background work is at capacity")

/** Process-wide execution budget. Foreground edits, cancellation and read-only resolution never use this lane. */
object LibraryBackgroundWork {
    private const val MAX_ACTIVE = 4
    private const val MAX_WAITING = 128
    private val permits = Semaphore(MAX_ACTIVE)
    private val waiting = AtomicInteger()

    private object OwnerKey : CoroutineContext.Key<Owner>
    private class Owner : AbstractCoroutineContextElement(OwnerKey)

    /**
     * Charges one whole suspending operation, not its thread. Call only at the outer work boundary: nested admission
     * is refused before waiting, and independent child jobs must run under an uncharged parent. This grants no durable
     * execution authority. The caller still supplies its existing exact query/command and cancellation fences.
     */
    suspend fun <T> run(action: suspend () -> T): T {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        check(caller[OwnerKey] == null) { "Nested library background admission" }
        reserveWaiting()
        try {
            permits.acquire()
        } finally {
            waiting.decrementAndGet()
        }
        // acquire releases on its own cancellation path. After it returned successfully, only this finally releases.
        return try {
            caller.ensureActive()
            withContext(Owner()) { action() }
        } finally {
            permits.release()
        }
    }

    private fun reserveWaiting() {
        while (true) {
            val count = waiting.get()
            if (count >= MAX_WAITING) throw LibraryBackgroundBusyException()
            if (waiting.compareAndSet(count, count + 1)) return
        }
    }
}
