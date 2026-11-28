/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scan-root page against the real store.
 *
 * `availableScanRoots` is keyset pagination — `rootId > ?` with a `LIMIT` one larger than the
 * page, the extra row existing only to decide `hasMore`. Every caller-level test substitutes it,
 * and a double returns whatever its author intended, so the boundaries it cannot check are
 * exactly the ones that matter: whether the cursor row repeats, whether a root is skipped, and
 * whether `hasMore` agrees with what is actually left.
 *
 * The page bound is observed rather than hard-coded, because it is a private production detail
 * and a test that restates it would keep passing if the two drifted apart.
 *
 * This lives in its own file deliberately: a call inside the file that declares the double is
 * the double's own call and proves nothing about the query.
 */
@RunWith(AndroidJUnit4::class)
class StoreLibraryFolderRootsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var roots: StoreLibraryFolderRoots

    private fun id(index: Int) = "root-%04d".format(index)

    @Before fun setup() = runBlocking {
        name = "persistence-test-scan-roots-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        store.snapshot()
        roots = StoreLibraryFolderRoots(store)
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    private suspend fun insert(index: Int, availability: String) = store.assetTransaction {
        execSQL("INSERT INTO library_root VALUES ('${id(index)}', NULL, 'grant-${id(index)}', " +
            "'$availability', ${index + 1}, 'profile', 'authority', 'tree-${id(index)}')")
    }

    @Test fun pagingWalksEveryRootExactlyOnceAndStopsHonestly() = runBlocking {
        val total = 300
        for (index in 0 until total) insert(index, "available")

        val seen = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            val page = roots.availableScanRoots(cursor)
            pages++
            assertTrue("a bounded page cannot return everything", page.roots.size < total)
            seen += page.roots.map { it.rootId }
            if (!page.hasMore) break
            assertTrue("a page claiming more must have returned something", page.roots.isNotEmpty())
            cursor = page.roots.last().rootId
            assertTrue("paging must terminate", pages < total)
        }
        assertEquals("every root appears exactly once, in order", (0 until total).map(::id), seen)
    }

    @Test fun aPageThatExactlyFillsTheBoundReportsNothingRemaining() = runBlocking {
        for (index in 0 until 300) insert(index, "available")
        // The bound is whatever production uses; trim the table to exactly that many rows so the
        // off-by-one in the extra probe row is what the assertion actually exercises.
        val bound = roots.availableScanRoots(null).roots.size
        store.assetTransaction { execSQL("DELETE FROM library_root WHERE rootId > '${id(bound - 1)}'") }

        val exact = roots.availableScanRoots(null)
        assertEquals(bound, exact.roots.size)
        assertFalse("a page that exactly fills the bound has nothing after it", exact.hasMore)

        insert(bound, "available")
        val overflowing = roots.availableScanRoots(null)
        assertEquals(bound, overflowing.roots.size)
        assertTrue("one row beyond the bound must report more", overflowing.hasMore)
        assertEquals(id(bound - 1), overflowing.roots.last().rootId)
    }

    @Test fun onlyAvailableRootsAreOfferedAndTheirEvidenceIsCarried() = runBlocking {
        insert(0, "available")
        insert(1, "permission_lost")
        insert(2, "temporary_unavailable")
        insert(3, "available")

        val page = roots.availableScanRoots(null)
        assertEquals(listOf(id(0), id(3)), page.roots.map { it.rootId })
        assertFalse(page.hasMore)
        // The scheduler binds work to the revision and tree identity, never to a grant URI.
        assertEquals(1L, page.roots.first().availabilityRevision)
        assertEquals("tree-${id(0)}", page.roots.first().treeDocumentId)
    }

    /**
     * `readiness` counts in SQL, and SQLite's `SUM` over zero rows is NULL rather than 0. The
     * empty-table branch is therefore the one a double can never exercise, and it is also the
     * first state every new installation is in.
     */
    @Test fun readinessDistinguishesNoFoldersFromNoneAvailable() = runBlocking {
        assertEquals(LibraryFolderReadiness.NoFolders, roots.readiness())

        insert(0, "available")
        insert(1, "available")
        assertEquals(LibraryFolderReadiness.Ready(2), roots.readiness())

        insert(2, "permission_lost")
        assertEquals(LibraryFolderReadiness.PartiallyUnavailable(2, 3), roots.readiness())

        // Every root unavailable is still not the same as owning no folders: the library must
        // stay visible and recoverable rather than look empty.
        store.assetTransaction { execSQL("UPDATE library_root SET availability = 'temporary_unavailable'") }
        assertEquals(LibraryFolderReadiness.PartiallyUnavailable(0, 3), roots.readiness())
    }

    @Test fun aCursorPastTheLastRootYieldsAnEmptyFinalPage() = runBlocking {
        insert(0, "available")
        val page = roots.availableScanRoots(id(9999))
        assertTrue(page.roots.isEmpty())
        assertFalse(page.hasMore)
    }
}
