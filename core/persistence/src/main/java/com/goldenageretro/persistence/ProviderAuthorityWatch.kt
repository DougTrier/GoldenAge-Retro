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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/** Fixed bounded-admission signal; retry requires a new actual observation after capacity is released. */
class ProviderWatchLimitReached internal constructor() : IllegalStateException("Provider observation capacity reached")

/**
 * Local invalidation observation only, never secret/network authority. A dedicated client job
 * is cancelled before authority-changing writes or store recovery/close. Explicit close or
 * client completion releases registration; no invalidated token becomes current again.
 */
class ProviderAuthorityWatch internal constructor(
    private val owner: ProviderAuthorityWatches,
    internal val provider: UUID,
    private val client: Job,
) : AutoCloseable {
    private enum class State { Current, Invalidated, Closed }
    @Volatile private var state = State.Current
    private var completion: DisposableHandle? = null

    /** This observation has not been invalidated and its dedicated client is still active. */
    val isCurrent: Boolean get() = state == State.Current && client.isActive

    internal fun start() {
        val handler = client.invokeOnCompletion { close() }
        synchronized(this) {
            if (state == State.Closed) handler.dispose() else completion = handler
        }
    }

    internal fun invalidate() {
        synchronized(this) {
            if (state != State.Current) return
            state = State.Invalidated
        }
        client.cancel(CancellationException("Provider authority changed"))
    }

    /** Releases this observation, not the caller's job, database row or any credential. */
    override fun close() {
        val handler = synchronized(this) {
            state = State.Closed
            completion.also { completion = null }
        }
        handler?.dispose()
        owner.remove(this)
    }

    override fun toString(): String = "ProviderAuthorityWatch"
}

/** Store-owned bounded registrations; job callbacks run outside this short registry monitor. */
internal class ProviderAuthorityWatches {
    private val watches = mutableSetOf<ProviderAuthorityWatch>()

    fun register(provider: UUID, client: Job): ProviderAuthorityWatch {
        client.ensureActive()
        val watch = synchronized(this) {
            if (watches.size >= 8) throw ProviderWatchLimitReached()
            ProviderAuthorityWatch(this, provider, client).also(watches::add)
        }
        watch.start()
        return watch
    }

    @Synchronized fun remove(watch: ProviderAuthorityWatch) { watches.remove(watch) }

    fun invalidate(provider: UUID? = null) {
        val selected = synchronized(this) { watches.filter { provider == null || it.provider == provider } }
        selected.forEach(ProviderAuthorityWatch::invalidate)
    }
}
