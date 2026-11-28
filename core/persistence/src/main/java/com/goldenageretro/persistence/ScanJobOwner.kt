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

/** Opaque, process-local authority to run exactly one admitted root query. */
internal class ScanJobPermit internal constructor(val rootId: String, val generationId: UUID,
    internal val token: UUID)
internal enum class ScanJobRequestResult { Queued, AlreadyQueued, Active, Busy, Closed }
internal enum class ScanJobRetryResult { Requeued, Exhausted, Cancelled, InvalidPermit, Closed }
internal enum class ScanJobStopResult { CancelledQueued, CancellingActive, Missing, Closed }
internal enum class ScanJobFinishResult { Released, InvalidPermit, Closed }

/** Bounded, injected retry delay policy; it never interprets a provider error or a wall clock. */
internal class ScanRetryPolicy(private val maxAttempts: Int = 5, private val baseDelayMillis: Long = 1_000,
    private val maxDelayMillis: Long = 30_000, private val jitter: (attempt: Int, capMillis: Long) -> Long = { _, _ -> 0 }) {
    init { require(maxAttempts in 1..64 && baseDelayMillis >= 0 && maxDelayMillis >= baseDelayMillis) }
    fun nextDelayMillis(attempt: Int): Long? {
        require(attempt in 1..64)
        if (attempt >= maxAttempts) return null
        var cap = baseDelayMillis
        repeat(attempt - 1) { cap = minOf(maxDelayMillis, cap.saturatingTimes(2)) }
        val headroom = minOf(cap / 4, maxDelayMillis - cap)
        return cap + jitter(attempt, cap).coerceIn(0, headroom)
    }
    private fun Long.saturatingTimes(multiplier: Int): Long = if (this > Long.MAX_VALUE / multiplier) Long.MAX_VALUE else this * multiplier
}

/**
 * App-local owner of scan admission only. It has no provider, grant, staging or publication authority.
 * A cancelled active permit remains occupied until the query owner reports [quiesced].
 */
internal class ScanJobOwner(private val clockMillis: () -> Long, private val retryPolicy: ScanRetryPolicy = ScanRetryPolicy(),
    private val maxPermits: Int = 4) {
    private data class Pending(val rootId: String, val generationId: UUID, val attempt: Int, val eligibleAt: Long)
    private data class Active(val permit: ScanJobPermit, val attempt: Int, var cancelling: Boolean)
    private val lock = Any()
    private val pending = ArrayDeque<Pending>()
    private val active = mutableMapOf<String, Active>()
    private var closed = false

    init { require(maxPermits in 1..4) }

    fun request(rootId: String, generationId: UUID): ScanJobRequestResult = synchronized(lock) {
        require(rootId.isNotBlank() && rootId.length <= 256)
        if (closed) return@synchronized ScanJobRequestResult.Closed
        if (rootId in active) return@synchronized ScanJobRequestResult.Active
        if (pending.any { it.rootId == rootId }) return@synchronized ScanJobRequestResult.AlreadyQueued
        if (pending.size + active.size >= MAX_RESIDENT_REQUESTS) return@synchronized ScanJobRequestResult.Busy
        pending.addLast(Pending(rootId, generationId, 1, now()))
        ScanJobRequestResult.Queued
    }

    /** FIFO among currently eligible roots; a retry is appended, never inserted ahead of a newer request. */
    fun acquire(): ScanJobPermit? = synchronized(lock) {
        if (closed || active.size >= maxPermits) return@synchronized null
        val observedNow = now()
        val index = pending.indexOfFirst { it.eligibleAt <= observedNow }
        if (index < 0) return@synchronized null
        val next = pending.removeAt(index)
        val permit = ScanJobPermit(next.rootId, next.generationId, UUID.randomUUID())
        active[next.rootId] = Active(permit, next.attempt, false)
        permit
    }

    /** Releases one quiesced active attempt and re-enters it at the FIFO tail when retries remain. */
    fun retry(permit: ScanJobPermit): ScanJobRetryResult = synchronized(lock) {
        if (closed) return@synchronized ScanJobRetryResult.Closed
        val current = active[permit.rootId] ?: return@synchronized ScanJobRetryResult.InvalidPermit
        if (current.permit != permit) return@synchronized ScanJobRetryResult.InvalidPermit
        if (current.cancelling) return@synchronized ScanJobRetryResult.Cancelled
        // Policy/clock failure must not consume the only record of an admitted attempt.
        val delay = retryPolicy.nextDelayMillis(current.attempt)
        val eligibleAt = delay?.let { Math.addExact(now(), it) }
        if (closed) return@synchronized ScanJobRetryResult.Closed
        if (active[permit.rootId] !== current) return@synchronized ScanJobRetryResult.InvalidPermit
        if (current.cancelling) return@synchronized ScanJobRetryResult.Cancelled
        active.remove(permit.rootId)
        if (eligibleAt == null) return@synchronized ScanJobRetryResult.Exhausted
        pending.addLast(Pending(permit.rootId, permit.generationId, current.attempt + 1, eligibleAt))
        ScanJobRetryResult.Requeued
    }

    /** Stop is acknowledged immediately but never fabricates a permit release before provider quiescence. */
    fun stop(rootId: String): ScanJobStopResult = synchronized(lock) {
        if (closed) return@synchronized ScanJobStopResult.Closed
        if (pending.removeAll { it.rootId == rootId }) return@synchronized ScanJobStopResult.CancelledQueued
        val current = active[rootId] ?: return@synchronized ScanJobStopResult.Missing
        current.cancelling = true
        ScanJobStopResult.CancellingActive
    }

    fun quiesced(permit: ScanJobPermit): ScanJobFinishResult = synchronized(lock) {
        val current = active[permit.rootId] ?: return@synchronized ScanJobFinishResult.InvalidPermit
        if (current.permit != permit) return@synchronized ScanJobFinishResult.InvalidPermit
        active.remove(permit.rootId)
        ScanJobFinishResult.Released
    }

    fun close() = synchronized(lock) {
        closed = true
        pending.clear()
        active.values.forEach { it.cancelling = true }
    }

    private fun now(): Long = clockMillis().also { require(it >= 0) }

    private companion object { const val MAX_RESIDENT_REQUESTS = 128 }
}
