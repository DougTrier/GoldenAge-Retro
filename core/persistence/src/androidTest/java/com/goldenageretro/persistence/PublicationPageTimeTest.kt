/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-173 (IMPLEMENTATION-BASELINE-49): a publication entries page also ends when its work has taken too long, because
 * its commit holds the write lock a user's own edit waits behind. With a clock that jumps a second per reading, every
 * page commits one file; the published library must not change, and the number of pages must.
 */
@RunWith(AndroidJUnit4::class)
class PublicationPageTimeTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private class Built(val entries: List<String>, val advances: Int)

    private suspend fun publish(clock: () -> Long): Built {
        var built: Built? = null
        withLibraryScanFixture { f ->
            f.flatFiles = (0 until 40).associate { "Game $it.gbc" to ByteArray(64) }
            f.roots(1)
            assertEquals(LibraryScanStatus.PreparationFinished,
                f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) }).scanGames())
            val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
            val progress = LibraryProjectionProgress.forTesting(f.store, clock = clock)
            var result = progress.begin(action.actionId)
            var advances = 0
            while (true) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") break
                result = progress.advance(UUID.fromString(state.buildId), state.buildRevision)
                advances++
                assertTrue("publication did not finish", advances < 10_000)
            }
            val entries = f.store.assetTransaction {
                usePrepared("SELECT e.documentId,e.disposition,e.classification,e.platformId FROM library_projection_head h " +
                    "JOIN library_projection_entry e ON e.buildId=h.buildId ORDER BY e.documentId") {
                    buildList { while (it.step()) add((0..3).joinToString("|") { i -> if (it.isNull(i)) "-" else it.getText(i) }) }
                }
            }
            built = Built(entries, advances)
        }
        return requireNotNull(built)
    }

    @Test fun aSlowEntriesPageEndsEarlyAndPublishesExactlyTheSame() = runBlocking {
        val seconds = AtomicLong()
        val slow = publish { seconds.addAndGet(1_000_000_000L) }
        val normal = publish(System::nanoTime)
        assertEquals("the same published library", normal.entries, slow.entries)
        assertTrue("every file and the playlist are published: ${slow.entries.size}", slow.entries.size >= 40)
        // 40 files and a playlist fit one normal page; one file per page adds dozens of commits.
        assertTrue("a slow clock makes many more pages: ${slow.advances} vs ${normal.advances}", slow.advances >= normal.advances + 30)
    }
}
