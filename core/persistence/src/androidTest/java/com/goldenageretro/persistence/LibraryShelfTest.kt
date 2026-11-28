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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The game browser's reads and its Favorite write (IMPLEMENTATION-BASELINE-55): sidebar counts are the games the browser
 * shows (INV-180, INV-181), the typed search reads every page, and Favorite is durable and revision-checked (INV-80).
 */
@RunWith(AndroidJUnit4::class)
class LibraryShelfTest {
    private suspend fun catalog(f: LibraryScanFixture) = LibraryBrowseCatalog.forTesting(f.store, "en-US")

    private suspend fun visible(f: LibraryScanFixture, scope: LibraryBrowseScope, platformId: String? = null) =
        (catalog(f).firstFiltered(scope, platformId) as LibraryBrowseView.Page).summary.visibleCount

    @Test fun sidebarCountsAreTheCatalogsAndLeaveOutHiddenGames() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 60; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val (total, platforms) = shelf.platforms()
            assertEquals("the total is the library's visible games", visible(f, LibraryBrowseScope.LIBRARY_VISIBLE), total)
            assertEquals("the rows add up to the total", total, platforms.sumOf { it.games })
            platforms.forEach { row ->
                val expected = row.platformId?.let { visible(f, LibraryBrowseScope.LIBRARY_VISIBLE, it) }
                    ?: visible(f, LibraryBrowseScope.LIBRARY_UNRESOLVED)
                assertEquals("${row.platformId}", expected, row.games)
            }
            assertEquals("most games first", platforms.sortedByDescending { it.games }.map { it.games }, platforms.map { it.games })

            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            val snapshot = f.store.snapshot()
            assertTrue(f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game.gameId,
                GameStateField.Hidden, game.identityLinkRevision, 0, true)) is GameStateWrite.Durable)
            val (after, rows) = shelf.platforms()
            assertEquals("a hidden game leaves the counts", total - 1, after)
            assertEquals(total - 1, rows.sumOf { it.games })
        }
    }

    /**
     * INV-271 (found 2026-09-29: right after a scan, the first of 1,000 games hidden failed as busy while the scan's last
     * step held the store). A busy store is waited out: the edit is tried again and saved; a store that stays busy says
     * not saved, never a false saved.
     */
    @Test fun anEditMeetingABusyStoreIsTriedAgainAndSaved() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            try { busyStore(f, game) } finally {
                // A failing check must never leave the writer held: the fixture's close would wait for it forever.
                if (f.store.writerHeldForTesting) f.store.releaseWriterForTesting()
            }
        }
    }

    private suspend fun busyStore(f: LibraryScanFixture, game: LibraryGamePreview) {
        run {
            var snapshots = 0
            var waits = 0
            // A background writer takes the store right after the first snapshot; the first wait lets it finish.
            val shelf = LibraryShelf.forTesting(f.store,
                wait = { waits++; if (waits == 1) f.store.releaseWriterForTesting() },
                snapshot = { f.store.snapshot().also { if (++snapshots == 1) f.store.holdWriterForTesting() } })
            assertEquals(ShelfWrite.Saved, shelf.hide(game, true))
            assertEquals("tried again once", 1, waits)
            assertEquals(1L, shelf.hidden())

            val fresh = (catalog(f).firstPage() as LibraryBrowseView.Page).games.first { it.gameId != game.gameId }
            var tries = 0
            // A writer that keeps the store after every snapshot: never a false Saved.
            val stuck = LibraryShelf.forTesting(f.store, wait = { tries++; f.store.releaseWriterForTesting() },
                snapshot = { f.store.snapshot().also { f.store.holdWriterForTesting() } })
            assertEquals("a store that stays busy is not saved", ShelfWrite.NotSaved, stuck.favorite(fresh, true))
            assertEquals(LibraryShelf.BUSY_TRIES - 1, tries)
            f.store.releaseWriterForTesting()
            assertEquals(0L, stuck.favorites())
        }
    }

    /** Doug, 2026-09-27: a removed folder's games leave the browser at once, counts included (INV-181). */
    @Test fun aRemovedFoldersGamesLeaveTheCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 10; f.roots(2); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val before = shelf.platforms().first
            val second = f.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-1'") { check(it.step()); it.getText(0) }
            }
            LibraryFolderScopes(f.store, object : LibraryFolderProvider {
                override fun contains(parentGrant: android.net.Uri, parentDocument: String, childGrant: android.net.Uri, childDocument: String) = false
                override fun displayName(grant: android.net.Uri, document: String): String? = null
                override fun subfolders(grant: android.net.Uri, document: String): List<Pair<String, String>>? = emptyList()
            }).remove(second)
            val removed = catalog(f).outOfViewGames().size.toLong()
            assertTrue("the second folder had games", removed > 0)
            assertEquals(before - removed, shelf.platforms().first)
        }
    }

    @Test fun favoriteIsDurableAndAStaleRevisionIsNeverWritten() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            assertEquals(ShelfWrite.Saved, shelf.favorite(game, true))
            val stored = LibraryShelf.every(catalog(f), LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null)
            assertEquals("the favorite is in the store, read back fresh", listOf(game.gameId), stored.map { it.gameId })
            // The same card pressed again with its old revision: the store refuses it rather than overwrite (INV-80).
            assertEquals(ShelfWrite.ChangedElsewhere, shelf.favorite(game, false))
            assertEquals(1, LibraryShelf.every(catalog(f), LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).size)
            val fresh = stored.single()
            assertEquals(ShelfWrite.Saved, shelf.favorite(fresh, false))
            assertTrue(LibraryShelf.every(catalog(f), LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).isEmpty())
        }
    }

    /** Doug, 2026-09-27: long press, Hide. A hidden game leaves the counts, is listed under Hidden, and comes back. */
    @Test fun hideIsDurableAndShowAgainBringsTheGameBack() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1); publishSource(f); publishBrowse(f)
            val shelf = LibraryShelf.forTesting(f.store)
            val total = shelf.platforms().first
            val game = (catalog(f).firstPage() as LibraryBrowseView.Page).games[0]
            assertEquals(0L, shelf.hidden())
            assertEquals(ShelfWrite.Saved, shelf.hide(game, true))
            assertEquals(1L, shelf.hidden())
            assertEquals(total - 1, shelf.platforms().first)
            val listed = LibraryShelf.every(catalog(f), LibraryBrowseScope.LOCAL_HIDDEN, null)
            assertEquals(listOf(game.gameId), listed.map { it.gameId })
            assertEquals("a stale card never overwrites", ShelfWrite.ChangedElsewhere, shelf.hide(game, false))
            assertEquals(ShelfWrite.Saved, shelf.hide(listed.single(), false))
            assertEquals(0L, shelf.hidden())
            assertEquals(total, shelf.platforms().first)
        }
    }

    @Test fun searchReadsEveryPageOfTheView() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 120; f.roots(1); publishSource(f); publishBrowse(f)
            val all = LibraryShelf.every(catalog(f), LibraryBrowseScope.LIBRARY_VISIBLE, null)
            val first = catalog(f).firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page
            assertNotNull("the fixture spans more than one page", first.nextToken)
            assertEquals(first.summary.visibleCount, all.size.toLong())
            assertEquals(all.size, all.map { it.gameId }.toSet().size)
        }
    }

    @Test fun beforeAnythingIsPublishedTheShelfIsEmpty() = runBlocking {
        withLibraryScanFixture { f ->
            assertEquals(0L to emptyList<ShelfPlatform>(), LibraryShelf.forTesting(f.store).platforms())
            assertTrue(LibraryShelf.every(catalog(f), LibraryBrowseScope.LIBRARY_VISIBLE, null).isEmpty())
        }
    }

    private suspend fun publishSource(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }
}
