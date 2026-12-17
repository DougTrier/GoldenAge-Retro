/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionMemberCursor
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryCollectionView

/** Typed read-only boundary; invalidation stays a result and never grants write or execution authority. */
internal class BackupCollectionReads(
    val list: suspend (CollectionListCursor?) -> CollectionListRead,
    val members: suspend (LibraryCollectionView, CollectionMemberCursor?) -> CollectionMembersRead,
) {
    companion object {
        /** Default uses the ordinary process store and its existing revision-bound page readers. */
        suspend fun open(context: Context): BackupCollectionReads {
            val store = LibraryCollections.open(context)
            return BackupCollectionReads({ cursor -> store.list(after = cursor) },
                { collection, cursor -> store.members(collection, cursor) })
        }

        /** Includes soft-deleted collections so restore can reactivate matching UUIDs without conflict (INV-FA-05). */
        suspend fun openIncludingInactive(context: Context): BackupCollectionReads {
            val store = LibraryCollections.open(context)
            return BackupCollectionReads({ cursor -> store.list(includeInactive = true, after = cursor) },
                { collection, cursor -> store.members(collection, cursor) })
        }
    }
}
