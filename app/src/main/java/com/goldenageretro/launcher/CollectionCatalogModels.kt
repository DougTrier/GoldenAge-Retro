/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.CollectionReadStamp
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryPlatformRead
import java.util.Collections
import java.util.UUID

/** Read ownership only; previous presentation cannot authorize selection or successful counts. */
internal sealed interface CollectionCatalogState {
    data class Loading(val previous: Ready? = null) : CollectionCatalogState
    class Ready(val stamp: CollectionReadStamp, val includeInactive: Boolean,
        items: List<LibraryCollectionView>, val next: CollectionListCursor?) : CollectionCatalogState {
        val items: List<LibraryCollectionView> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= 256) }
    }
    data class Unavailable(val reason: CollectionCatalogRefusal, val previous: Ready? = null) : CollectionCatalogState
}

internal enum class CollectionCatalogRefusal { UNREADABLE, CHANGED, CAPACITY, CLOSED }
internal enum class CollectionChooseRefusal { UNAVAILABLE, CHANGED, INACTIVE, NOT_FOUND, CLOSED }

/** A chosen view is a read-only explicit navigation result, never a launch or content-access grant. */
internal sealed interface CollectionCatalogChoice {
    data class Chosen(val view: PlatformLibraryView, val stamp: CollectionReadStamp) : CollectionCatalogChoice
    data class Refused(val reason: CollectionChooseRefusal) : CollectionCatalogChoice
}

/** Narrow public-store adapter; controlled suspension fixtures are distinct from real-store evidence. */
internal interface CollectionCatalogAccess {
    suspend fun list(includeInactive: Boolean, after: CollectionListCursor?): CollectionListRead
    suspend fun one(id: UUID): CollectionOneRead
    suspend fun platforms(selector: LibraryCollectionSelector): LibraryPlatformRead
}
