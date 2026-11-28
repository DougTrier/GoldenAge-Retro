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

/** Shared-store collection boundary; read snapshots never grant mutation or reconstruct execution. */
class LibraryCollections internal constructor(private val store: DurableStore) {
    /** Returns Durable only after the existing qualified transaction commits; exceptions remain exceptions. */
    suspend fun execute(request: CollectionCommand): CollectionWrite {
        val frozen = LibraryCollectionCommands.freeze(request) ?: return CollectionWrite.InvalidCommand
        val result = store.callerBoundTransaction { meta ->
            LibraryCollectionTransactions.execute(this, meta, frozen).also {
                TransactionProbe.reached(TransactionStep.BeforeCommit)
            }
        }
        TransactionProbe.reached(TransactionStep.AfterCommitBeforeReply)
        return result
    }

    /** Exact retained shared and typed receipt, never inferred from the collection's later current value. */
    suspend fun receipt(request: CollectionCommand): CollectionWrite.Durable? {
        val frozen = LibraryCollectionCommands.freeze(request) ?: return null
        return store.assetTransaction { meta -> LibraryCollectionTransactions.receipt(this, meta, frozen) }
    }

    suspend fun list(includeInactive: Boolean = false, after: CollectionListCursor? = null): CollectionListRead =
        store.assetTransaction { meta -> LibraryCollectionReader.list(this, meta, includeInactive, after) }

    suspend fun get(id: UUID): CollectionOneRead =
        store.assetTransaction { meta -> LibraryCollectionReader.get(this, meta, id) }

    suspend fun members(expected: LibraryCollectionView, after: CollectionMemberCursor? = null): CollectionMembersRead =
        store.assetTransaction { meta -> LibraryCollectionReader.members(this, meta, expected, after) }

    companion object {
        /** The most collections this store keeps; a create beyond it is refused as capacity (INV-614 names it). */
        const val MAX_COLLECTIONS: Long = LibraryCollectionTransactions.MAX_COLLECTIONS
        suspend fun open(context: Context): LibraryCollections =
            LibraryCollections(DurableStore.open(context.applicationContext, "goldenage-retro.db"))
        internal fun forTesting(store: DurableStore): LibraryCollections = LibraryCollections(store)
    }
}
