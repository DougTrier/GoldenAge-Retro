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

/**
 * The effective-genre mutation authority (baseline 436; INV-117/118/159/166): store generation, the retained user
 * marker, the independent source marker and the current source/provider authorization, all read in one transaction.
 * Source-only provider revocation changes it even when the shared revision does not. It is neither a read fence by
 * itself nor launch, network or secret authority.
 */
@ConsistentCopyVisibility
data class LibraryEffectiveGenreAuthority internal constructor(val generation: String, val userRevision: Long,
    val sourceRevision: Long, val sourceEpoch: Long, val providerRevision: Long, val enabled: Boolean,
    val authorized: Boolean, val offlineRevision: Long = VerifiedGenrePack.RELEASE)

/** One search read's whole-read fence: the full shared [user] stamp and the effective [authority], read together. */
internal data class EffectiveGenreStamp(val user: UserGenreStamp, val authority: LibraryEffectiveGenreAuthority)

/** Read-only effective authority; it never initializes the source namespace (436). */
internal object LibraryEffectiveGenreAuthorities {
    suspend fun read(store: DurableStore): LibraryEffectiveGenreAuthority? =
        store.assetTransaction { meta -> read(this, meta) }

    /**
     * Same-connection entry for an existing transaction or fixed capture reader. Null when the user marker is
     * refused or source metadata is malformed: a missing authority never means unchanged. Storage failures and
     * cancellation propagate.
     */
    suspend fun read(db: PooledConnection, meta: StoreMeta): LibraryEffectiveGenreAuthority? {
        val user = LibraryUserGenreAuthority.read(db, meta) ?: return null
        val source = try { SourceGenreRows.observedState(db, meta) } catch (_: SourceGenreCorrupt) { return null }
        return LibraryEffectiveGenreAuthority(meta.generation, user.revision, source.sourceRevision, source.sourceEpoch,
            source.providerRevision, source.enabled, source.authorized)
    }

    /** Both fences from one transaction, or null when the authority is refused. */
    suspend fun stamp(store: DurableStore): EffectiveGenreStamp? = store.assetTransaction { meta ->
        read(this, meta)?.let { EffectiveGenreStamp(UserGenreStamp(meta.generation, meta.revision), it) }
    }
}
