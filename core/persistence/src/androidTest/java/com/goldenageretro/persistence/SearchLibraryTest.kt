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

/** The published library as voice/typed search input (IMPLEMENTATION-BASELINE-29). */
@RunWith(AndroidJUnit4::class)
class SearchLibraryTest {
    @Test fun everyPublishedGameIsSearchInputAndHiddenGamesStayHidden() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 50; f.roots(1); publishSource(f); publishBrowse(f)
            val hidden = (LibraryBrowseCatalog.forTesting(f.store, "en-US").firstPage() as LibraryBrowseView.Page).games[0]
            val snapshot = f.store.snapshot()
            val write = f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), hidden.gameId,
                GameStateField.Hidden, hidden.identityLinkRevision, 0, true))
            assertTrue("$write", write is GameStateWrite.Durable)

            val read = SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")) as SearchLibraryRead.Ready
            val total = (LibraryBrowseCatalog.forTesting(f.store, "en-US").firstFiltered(LibraryBrowseScope.SOURCE_ALL)
                as LibraryBrowseView.Page).summary.visibleCount
            assertEquals("every page is read, not only the first", total, read.games.size.toLong())
            assertTrue(read.games.size > 49)
            assertEquals(read.games.size, read.games.map { it.gameId }.toSet().size)
            assertEquals(listOf(hidden.gameId.toString()), read.games.filter { it.hidden }.map { it.gameId })

            val titles = read.games.map { it.title }
            val target = read.games.first { !it.hidden && it.title.isNotBlank() }
            val found = SearchMatcher.page(SearchInterpreter.parse(target.title, titles), read.games)
            assertEquals(target.gameId, found.results.first().game.gameId)
            val hiddenTitle = requireNotNull(hidden.title)
            assertTrue(SearchMatcher.page(SearchInterpreter.parse(hiddenTitle, titles), read.games).results
                .none { it.game.gameId == hidden.gameId.toString() })
        }
    }

    /** Doug, 2026-09-27 ("Hide them at once"): removing a folder takes its games out of search at once, with no scan. */
    @Test fun aRemovedFoldersGamesLeaveSearchAtOnceAndComeBackWithIt() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 10; f.roots(2); publishSource(f); publishBrowse(f)
            val before = SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")) as SearchLibraryRead.Ready
            val second = f.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-1'") { check(it.step()); it.getText(0) }
            }
            val fromSecond = f.store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
                    "JOIN scan_generation g ON g.generationId=e.sourceGenerationId WHERE g.rootId=?") { it.bindText(1, second); check(it.step()); it.getLong(0) }
            }
            assertTrue("the second folder has games of its own", fromSecond > 0)
            LibraryFolderScopes(f.store, object : LibraryFolderProvider {
                override fun contains(parentGrant: android.net.Uri, parentDocument: String, childGrant: android.net.Uri, childDocument: String) = false
                override fun displayName(grant: android.net.Uri, document: String): String? = null
                override fun subfolders(grant: android.net.Uri, document: String): List<Pair<String, String>>? = emptyList()
            }).remove(second)
            val after = SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")) as SearchLibraryRead.Ready
            assertEquals("only that folder's games left search", before.games.size - fromSecond, after.games.size.toLong())
            assertEquals(fromSecond, LibraryBrowseCatalog.forTesting(f.store, "en-US").outOfViewGames().size.toLong())
            // Adding the same folder back brings its games back at once, as they were.
            val authority = if (f.separateAuthorities) "fixture-1" else "fixture"
            checkNotNull(StoreLibraryFolderRoots(f.store).register(LibraryFolderCandidate("content://$authority/tree/root-1", "personal", authority, "root-1")))
            val back = SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")) as SearchLibraryRead.Ready
            assertEquals(before.games.map { it.gameId }.toSet(), back.games.map { it.gameId }.toSet())
        }
    }

    @Test fun beforeAnythingIsPublishedThereIsNoLibrary() = runBlocking {
        withLibraryScanFixture { f ->
            assertEquals(SearchLibraryRead.NoLibrary, SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")))
        }
    }

    @Test fun systemsAreNamedFromTheShippedTable() {
        val entry = PlatformTable.ENTRIES.first()
        assertEquals(entry.displayName, SearchLibrary.systemName(entry.platformId))
        assertEquals(SearchLibrary.systemName("mega-drive"), SearchLibrary.systemName("genesis"))
        assertEquals("not-a-system", SearchLibrary.systemName("not-a-system"))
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
