/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for TASK-012 (U-013 / GA-IND-008):
 * atomic listed-game snapshot publication and bounded offset/limit pagination.
 */
class TransferLibraryConcurrencyTest {
    private fun preview(index: Int): LibraryGamePreview = LibraryGamePreview(
        UUID(0L, index.toLong() + 1L),
        "nes",
        "Game $index",
        LibraryTitleSource.SOURCE_LABEL,
        false,
        null,
        null,
        0L,
        0L,
        1L,
        true,
    )

    @Test fun concurrentPublishAndLookupNeverProducesSpuriousNotFound() {
        val snapshot = TransferLibrarySnapshot()
        val stable = (1..200).map(::preview)
        snapshot.publish(stable, offset = 0)
        val stableIds = stable.map { it.gameId.toString() }

        val pool = Executors.newFixedThreadPool(8)
        val running = AtomicBoolean(true)
        val misses = AtomicInteger(0)
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        try {
            repeat(2) {
                pool.execute {
                    start.await()
                    try {
                        repeat(300) { snapshot.publish(stable, offset = 0) }
                    } finally {
                        running.set(false)
                        done.countDown()
                    }
                }
            }
            repeat(6) { worker ->
                pool.execute {
                    start.await()
                    try {
                        var i = worker
                        while (running.get()) {
                            val id = stableIds[i % stableIds.size]
                            if (snapshot.lookup(id) == null) misses.incrementAndGet()
                            i++
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS))
            assertEquals("atomic snapshot replacement must never expose empty map", 0, misses.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun paginationSlicesBeyondPageLimitAndRetainsEarlierPages() = runBlocking {
        val all = (0 until 7).map(::preview)
        val pages = all.chunked(3)
        val snapshot = TransferLibrarySnapshot(maxRetained = 20)

        suspend fun readPage(offset: Int, limit: Int): TransferLibrarySnapshot.PageSlice =
            TransferLibrarySnapshot.slice(
                request = TransferLibrarySnapshot.PageRequest(offset, limit),
                firstPage = { pages.firstOrNull()?.let { it to (if (pages.size > 1) 1 else null) } },
                nextPage = { idx ->
                    pages.getOrNull(idx)?.let { it to (if (idx + 1 < pages.size) idx + 1 else null) }
                },
            )

        val p1 = readPage(offset = 0, limit = 3)
        assertEquals(listOf("Game 0", "Game 1", "Game 2"), p1.games.map { it.title })
        assertTrue(p1.more)
        snapshot.publish(p1.games, p1.offset)

        val p2 = readPage(offset = 3, limit = 3)
        assertEquals(listOf("Game 3", "Game 4", "Game 5"), p2.games.map { it.title })
        assertTrue(p2.more)
        snapshot.publish(p2.games, p2.offset)

        val p3 = readPage(offset = 6, limit = 3)
        assertEquals(listOf("Game 6"), p3.games.map { it.title })
        assertFalse(p3.more)
        snapshot.publish(p3.games, p3.offset)

        // Games from page 1 and page 3 are both still editable in the same session.
        assertNotNull(snapshot.lookup(all[0].gameId.toString()))
        assertNotNull(snapshot.lookup(all[6].gameId.toString()))
    }

    @Test fun invalidPagingParametersAreRejectedAndRetentionStaysBounded() {
        assertNull(TransferLibrarySnapshot.parsePaging("-1", null))
        assertNull(TransferLibrarySnapshot.parsePaging("abc", null))
        assertNull(TransferLibrarySnapshot.parsePaging((TransferLibrarySnapshot.MAX_OFFSET + 1).toString(), null))
        assertNull(TransferLibrarySnapshot.parsePaging("0", "0"))
        assertNull(TransferLibrarySnapshot.parsePaging("0", "-5"))
        assertNull(TransferLibrarySnapshot.parsePaging("0", (TransferLibrary.MAX + 1).toString()))
        assertNull(TransferLibrarySnapshot.parsePaging("0", "nan"))

        val valid = TransferLibrarySnapshot.parsePaging("2000", "500")
        assertEquals(TransferLibrarySnapshot.PageRequest(2000, 500), valid)

        val bounded = TransferLibrarySnapshot(maxRetained = 5)
        bounded.publish((0 until 4).map(::preview), offset = 0)
        val merged = bounded.publish((4 until 9).map(::preview), offset = 4)
        assertEquals(5, merged.size)
        assertNull(bounded.lookup(preview(0).gameId.toString()))
        assertNotNull(bounded.lookup(preview(8).gameId.toString()))
    }
}
