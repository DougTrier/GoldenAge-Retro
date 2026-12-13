/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryPlatformFilter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchKeyTest {
    @Test fun everyViewAndRevisionIsDistinctButUnrelatedScreenStateCanReuseThePool() {
        val state = LibraryBrowserUiState(sync = LibrarySyncState(reload = 1, selectionRead = 2, genreReload = 3))
        val art = Int.MAX_VALUE.toLong() + 1
        fun key(view: PlatformLibraryView = ALL_VIEW, sync: LibrarySyncState = state.sync, revision: Long = art) =
            LibrarySearchKey(view, state.copy(sync = sync), revision)
        assertEquals(LibrarySearchKey(ALL_VIEW, 1, 2, art, 3), key())
        assertEquals(key(), key(sync = state.sync.copy(genreRefreshPending = true)))
        val variants = listOf(
            key(), key(FAVORITES_VIEW), key(HIDDEN_VIEW), key(ALL_VIEW.copy(filter = LibraryPlatformFilter(null))),
            key(ALL_VIEW.copy(filter = LibraryPlatformFilter("nds"))),
            key(ALL_VIEW.copy(collection = LibraryCollectionSelector(UUID(1L, 2L)))),
            key(ALL_VIEW.copy(collection = LibraryCollectionSelector(UUID(1L, 3L)))),
            key(sync = state.sync.copy(reload = 2)), key(sync = state.sync.copy(selectionRead = 3)),
            key(sync = state.sync.copy(genreReload = 4)), key(revision = art + 1),
        )
        assertEquals(variants.size, variants.toSet().size)
    }

    @Test fun disposingThePreviousRevisionCannotRetireItsReplacement() = runBlocking {
        val pool = OwnedPreparation<LibrarySearchKey, Any>(this, Dispatchers.Unconfined)
        val old = LibrarySearchKey(ALL_VIEW, LibraryBrowserUiState(), artRevision = 0L)
        val next = old.copy(selectionRead = 1)
        val first = pool.prepare(old) { awaitCancellation() }
        val replacement = pool.prepare(next) { Any() }
        assertTrue(first.isCancelled)
        pool.retire(old)
        assertSame(replacement, pool.prepare(next.copy()) { error("Replacement should be reused") })
    }
}
