/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.ProviderAuthorityWatch
import com.goldenageretro.persistence.ProviderConnection
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/** Owned by the outer use scope until its structured callback and every child have finished. */
internal class ProviderSecretLease(
    private val owner: ProviderSecretLeases,
    val context: VaultContext,
    val configuration: ProviderConnection,
    val secret: ByteArray,
    private val watch: ProviderAuthorityWatch,
    private val client: Job,
) : AutoCloseable {
    private val released = AtomicBoolean()

    fun ensureCurrent() {
        client.ensureActive()
        if (released.get() || !watch.isCurrent) throw CancellationException("Provider authority changed")
    }

    fun cancel() { client.cancel(CancellationException("Credential authority changed")) }

    /** Cancellation alone never calls this: the callback must first relinquish its bytes. */
    override fun close() {
        if (!released.compareAndSet(false, true)) return
        secret.fill(0)
        try { watch.close() } finally { owner.remove(this) }
    }

    override fun toString(): String = "ProviderSecretLease"
}

/** Runtime ownership only. Durable authority remains in the real vault and ordinary stores. */
internal class ProviderSecretLeases {
    private val leases = mutableSetOf<ProviderSecretLease>()

    @Synchronized fun requireCapacity() {
        if (leases.size >= 8) throw VaultJournalProblem(VaultJournalFailure.Busy)
    }

    @Synchronized fun add(lease: ProviderSecretLease) {
        requireCapacity()
        leases.add(lease)
    }

    @Synchronized fun remove(lease: ProviderSecretLease) { leases.remove(lease) }
    @Synchronized fun hasOutstanding(): Boolean = leases.isNotEmpty()
    @Synchronized fun hasGeneration(generation: UUID): Boolean = leases.any { it.context.generation == generation }

    fun cancelGeneration(generation: UUID) {
        val selected = synchronized(this) { leases.filter { it.context.generation == generation } }
        selected.forEach(ProviderSecretLease::cancel)
    }

    fun cancelAll() {
        val selected = synchronized(this) { leases.toList() }
        selected.forEach(ProviderSecretLease::cancel)
    }
}
