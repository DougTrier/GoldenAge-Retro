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
import java.util.UUID
import kotlinx.coroutines.Job

/**
 * Concrete provider-only view of the existing shared ordinary store. No separate database,
 * secret storage or action authority. All views for one path share the same writer/lifecycle.
 * Close only when the owning application has finished with that shared store.
 */
class ProviderStore private constructor(private val owner: DurableStore) {
    /** Opaque local namespace identity, derived by the actual owner; not an access capability. */
    val authority: String get() = owner.providerAuthority
    /** Current provider lane identity; failures propagate rather than fabricate empty state. */
    suspend fun status(): ProviderStatus = owner.providerStatus()
    /** Bounded current configuration/reference observation; not permission to use a secret. */
    suspend fun read(id: UUID): ProviderRead = owner.provider(id)
    /** Exact ordinary configuration/reference CAS; success is not vault activation. */
    suspend fun change(command: ProviderCommand): ProviderResult = owner.changeProvider(command)

    /** Source metadata shares this ordinary owner; this handle is neither secret-use nor network authority (434). */
    fun sourceGenres(): SourceGameGenres = SourceGameGenres(owner)

    /**
     * The ids of the games first seen most recently, newest first (IMP-26.07's Recently added). Read-only; a caller shows
     * only those still visible in the Library, so hidden or removed games never appear.
     */
    suspend fun newestGames(limit: Int = 50): List<String> {
        require(limit in 1..500)
        return owner.assetTransaction {
            usePrepared("SELECT gameId FROM game_library_birth ORDER BY firstSeenMillis DESC, gameId ASC LIMIT ?") {
                it.bindLong(1, limit.toLong())
                buildList { while (it.step()) add(it.getText(0)) }
            }
        }
    }

    /**
     * Trusted vault cleanup after its durable revocation fence. Clears only this row's exact
     * [expected] handle, preserving its current configuration and every different reference.
     * Retry is conditional and may return NotCurrent after a lost committed reply; no new
     * ordinary operation receipt is created. Exceptions leave the outcome uncertain, never absent.
     * The caller must still prove complete reference absence and released leases before key deletion.
     * Lock order is vault→ordinary; do not invoke from an existing ordinary admission callback.
     */
    suspend fun clearCredentialReference(id: UUID, expected: ProviderCredentialReference): ProviderReferenceClear =
        owner.clearProviderReference(id, expected)

    /**
     * Trusted cross-store reconciliation only. Holds the ordinary writer admission, but no
     * SQLite transaction, while [action] validates/commits the corresponding vault state.
     * Lock order is vault then ordinary. Action must be bounded, must not reenter this store,
     * and must not launch external work. Later mutations cannot cross this observation.
     * Exceptions propagate honestly; admitted work completes independently of cancellation.
     */
    suspend fun <T> withCurrent(id: UUID, action: suspend (ProviderRead) -> T): T =
        owner.withCurrentProvider(id, action)

    /**
     * Registers cancellation against this actual row under ordinary admission. The dedicated
     * client job must cooperate with cancellation. The bounded action follows [withCurrent]'s
     * lock order and must not reenter the store or run external work. On success its owner must
     * close the watch; action failure and job completion also release it. A watch is no secret
     * authority. Throws [ProviderWatchLimitReached] at8 outstanding registrations.
     */
    suspend fun <T> withWatchedCurrent(id: UUID, client: Job,
        action: suspend (ProviderRead, ProviderAuthorityWatch) -> T): T = owner.withWatchedProvider(id, client, action)

    /**
     * Trusted cleanup observation under the same admission guard as [withCurrent]. Validates
     * every bounded provider row; true means at least one names this vault/generation, even
     * with a different claimed revision. Malformed state throws, never becomes absence.
     * Action must be bounded, follow vault→ordinary lock order and never reenter this store.
     */
    suspend fun <T> withCredentialReferences(reference: ProviderCredentialReference, action: suspend (Boolean) -> T): T =
        withCredentialReferences(listOf(reference), action)

    /**
     * One coherent cleanup observation for1–32 references. Copies input before suspension;
     * validates every provider row and holds the same bounded, non-reentrant guard as [withCurrent].
     */
    suspend fun <T> withCredentialReferences(references: List<ProviderCredentialReference>, action: suspend (Boolean) -> T): T {
        require(references.size in 1..32)
        val owned = references.toList()
        return withCredentialInventory { inventory -> action(owned.any { inventory.references(it.vault, it.generation) }) }
    }

    /**
     * Coherent maintenance observation of every validated provider row, bounded to128 entries.
     * Malformed/unavailable state throws before [action]; it never becomes an empty inventory.
     * Holds ordinary writer admission, with its SQL transaction ended before the callback.
     * Action must be bounded, follow vault→ordinary lock order and never reenter this store or
     * start external work. Observation is cleanup authority only during this callback, not afterward.
     * Pre-admission cancellation refuses work; admitted callbacks finish independently of cancellation.
     */
    suspend fun <T> withCredentialInventory(action: suspend (ProviderCredentialInventory) -> T): T =
        owner.withProviderInventory(action)

    /** Drains admitted work and closes the shared owner; this does not erase any data. */
    suspend fun close() { owner.close() }

    /** Concrete Android storage entry point; shares the existing per-path lifecycle. */
    companion object {
        /** Uses the existing path-validated, application-context, single-owner store factory. */
        fun open(context: Context, name: String): ProviderStore = ProviderStore(DurableStore.open(context, name))
    }
}
