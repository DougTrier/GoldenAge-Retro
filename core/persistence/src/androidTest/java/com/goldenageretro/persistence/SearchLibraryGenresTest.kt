/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The user's durable genres in search input (baseline 125; INV-90/164/166/181/267/332): each search session reads the
 * current choices of the games it lists, in bounded page batches, without a rescan; a choice made for another identity
 * link never attaches; malformed stored choices make the whole read unavailable; and a choice committed while the read
 * is under way makes the whole read unavailable rather than mixing revisions. Real published fixture libraries, real
 * baseline 124 writes and the real interpreter and matcher; uniquely named disposable stores only.
 */
@RunWith(AndroidJUnit4::class)
class SearchLibraryGenresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withLibrary(extra: Int = 0, roots: Int = 1,
        test: suspend (LibraryScanFixture, List<UserGenreLookup>) -> Unit) =
        runBlocking {
            withLibraryScanFixture { f ->
                f.extraOrdinaryDocuments = extra; f.roots(roots); publishLibrary(f)
                test(f, games(f.store))
            }
        }

    /** Every listed game with its identity link, in the browse's order. */
    private suspend fun games(store: DurableStore): List<UserGenreLookup> {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            val all = mutableListOf<UserGenreLookup>()
            var view = catalog.firstFiltered(LibraryBrowseScope.SOURCE_ALL)
            while (view is LibraryBrowseView.Page) {
                all += view.games.map { UserGenreLookup(it.gameId, it.identityLinkRevision) }
                view = view.nextToken?.let { catalog.next(it) } ?: break
            }
            return all
        } finally { catalog.close() }
    }

    private suspend fun search(store: DurableStore,
        boundary: suspend (SearchReadBoundary) -> Unit = {}): SearchLibraryRead {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try { return SearchLibrary.read(catalog, boundary) } finally { catalog.close() }
    }

    private suspend fun ready(store: DurableStore) = search(store) as SearchLibraryRead.Ready

    private suspend fun choose(store: DurableStore, game: UserGenreLookup, expected: Long,
        ids: Collection<String>?): Long =
        (chooseGenres(store, game, expected, ids) as UserGenreWrite.Durable).revision

    private fun genresOf(read: SearchLibraryRead.Ready, game: UserGenreLookup) =
        read.games.single { it.gameId == "${game.gameId}" }.genreIds

    private fun matches(read: SearchLibraryRead.Ready, words: String): List<String> {
        val query = SearchInterpreter.parse(words, read.games.map { it.title })
        return SearchMatcher.all(query, read.games).map { it.game.gameId }
    }

    @Test fun beforeAnyLibraryThereIsNoLibrary() = runBlocking {
        withLibraryScanFixture { f -> assertEquals(SearchLibraryRead.NoLibrary, search(f.store)) }
    }

    @Test fun withoutChoicesNoGameHasAGenre() = withLibrary(extra = 3) { f, games ->
        val read = ready(f.store)
        assertEquals(games.size, read.games.size)
        assertTrue("no genre is inferred from titles or files", read.games.all { it.genreIds.isEmpty() })
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun aDurableChoiceReachesSearch() = withLibrary(extra = 3) { f, games ->
        choose(f.store, games[1], 0, listOf("racing"))
        val read = ready(f.store)
        assertEquals(setOf("racing"), genresOf(read, games[1]))
        assertEquals(listOf("${games[1].gameId}"), matches(read, "racing games"))
        assertTrue(read.games.filter { it.gameId != "${games[1].gameId}" }.all { it.genreIds.isEmpty() })
    }

    @Test fun severalGenresAllReachSearch() = withLibrary(extra = 2) { f, games ->
        choose(f.store, games[0], 0, listOf("puzzle", "racing"))
        val read = ready(f.store)
        assertEquals(setOf("puzzle", "racing"), genresOf(read, games[0]))
        assertEquals(listOf("${games[0].gameId}"), matches(read, "puzzle games"))
        assertEquals(listOf("${games[0].gameId}"), matches(read, "racing games"))
    }

    @Test fun anExplicitEmptyChoiceMatchesNoGenre() = withLibrary(extra = 2) { f, games ->
        choose(f.store, games[0], 0, emptyList())
        val read = ready(f.store)
        assertEquals(emptySet<String>(), genresOf(read, games[0]))
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun aResetChoiceMatchesNoGenre() = withLibrary(extra = 2) { f, games ->
        val first = choose(f.store, games[0], 0, listOf("racing"))
        choose(f.store, games[0], first, null)
        val read = ready(f.store)
        assertEquals(emptySet<String>(), genresOf(read, games[0]))
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun choicesSurviveReopeningTheStore() = runBlocking {
        val name = "persistence-test-search-genres-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val f = LibraryScanFixture(store, name)
            f.extraOrdinaryDocuments = 2; f.roots(1); publishLibrary(f)
            val game = games(store)[1]
            choose(store, game, 0, listOf("music"))
            store.close()
            store = DurableStore.open(context, name)
            assertEquals(setOf("music"), genresOf(ready(store), game))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun theNextSearchSeesAChangedChoiceWithoutARescan() = withLibrary(extra = 2) { f, games ->
        val first = choose(f.store, games[0], 0, listOf("racing"))
        assertEquals(setOf("racing"), genresOf(ready(f.store), games[0]))
        choose(f.store, games[0], first, listOf("puzzle"))
        val read = ready(f.store)
        assertEquals(setOf("puzzle"), genresOf(read, games[0]))
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun aParentGenreFindsAChildChoice() = withLibrary(extra = 2) { f, games ->
        choose(f.store, games[2], 0, listOf("kart-racing"))
        assertEquals(listOf("${games[2].gameId}"), matches(ready(f.store), "racing games"))
    }

    @Test fun aSystemScopeKeepsItsRule() = withCartridges { f, games ->
        choose(f.store, games[0], 0, listOf("racing"))
        val read = ready(f.store)
        val platform = read.games.single { it.gameId == "${games[0].gameId}" }.platformId
        assertTrue("the cartridge is classified", platform.isNotEmpty())
        val query = SearchInterpreter.parse("racing games", read.games.map { it.title })
        assertEquals(listOf("${games[0].gameId}"),
            SearchMatcher.all(query.copy(platformIds = setOf(platform)), read.games).map { it.game.gameId })
        assertEquals(emptyList<String>(),
            SearchMatcher.all(query.copy(platformIds = setOf("not-$platform")), read.games).map { it.game.gameId })
    }

    @Test fun aHiddenGameKeepsItsGenreButStaysHidden() = withLibrary(extra = 2) { f, games ->
        choose(f.store, games[0], 0, listOf("racing"))
        val snapshot = f.store.snapshot()
        assertTrue(f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
            games[0].gameId,
            GameStateField.Hidden, games[0].identityLinkRevision, 0, true)) is GameStateWrite.Durable)
        val read = ready(f.store)
        val hidden = read.games.single { it.gameId == "${games[0].gameId}" }
        assertTrue(hidden.hidden)
        assertEquals(setOf("racing"), hidden.genreIds)
        assertEquals("the hidden-games rule is unchanged", emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun aStrongTitleStillOutranksAGenre() =
        withCartridges(names = listOf("Racing", "Harbor Lights")) { f, games ->
        // The published title is the file's own label; its words include the genre word "racing".
        val titled = ready(f.store).games.single { it.title.startsWith("Racing") }
        val other = games.single { "${it.gameId}" != titled.gameId }
        choose(f.store, other, 0, listOf("racing"))
        val read = ready(f.store)
        val query = SearchInterpreter.parse(titled.title, read.games.map { it.title })
        assertTrue("the title is heard as a title: $query", query.title.isNotEmpty())
        val found = SearchMatcher.all(query, read.games).map { it.game.gameId }
        assertEquals("the titled game first, never displaced by the genre choice", titled.gameId, found.first())
    }

    @Test fun aRemovedFoldersGamesLeaveWithTheirGenres() = withLibrary(extra = 2, roots = 2) { f, _ ->
        val second = f.store.assetTransaction {
            usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-1'") {
                check(it.step()); it.getText(0)
            }
        }
        val fromSecond = f.store.assetTransaction {
            usePrepared("SELECT e.gameId FROM library_browse_head h " +
                "JOIN library_browse_entry e ON e.browseId=h.browseId " +
                "JOIN scan_generation g ON g.generationId=e.sourceGenerationId WHERE g.rootId=?") {
                it.bindText(1, second); buildList { while (it.step()) add(it.getText(0)) }
            }
        }
        val all = games(f.store)
        val gone = all.first { "${it.gameId}" in fromSecond }
        val kept = all.first { "${it.gameId}" !in fromSecond }
        choose(f.store, gone, 0, listOf("racing"))
        choose(f.store, kept, 0, listOf("puzzle"))
        LibraryFolderScopes(f.store, NoSubfolders).remove(second)
        val read = ready(f.store)
        assertTrue(read.games.none { it.gameId in fromSecond })
        assertEquals(setOf("puzzle"), genresOf(read, kept))
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun anUntickedSubfoldersGamesLeaveWithTheirGenres() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to (0..2).flatMap { s ->
                (0..1).map { "System $s/Game $s-$it.gbc" to cartridge(s * 2 + it) }
            }
                .toMap())
            f.roots(1)
            val folders = LibraryFolderSelection.forTesting(TestGrants(), StoreLibraryFolderRoots(f.store),
                LibraryFolderScopes(f.store, Systems)) { "personal" }
            assertTrue(scanCartridges(f) is LibraryScanStatus.Published)
            assertTrue(LibraryBrowseProgress.forStore(f.store, "en-US").publish() is LibraryBrowseResult.Published)
            val all = games(f.store)
            all.forEach { choose(f.store, it, 0, listOf("racing")) }
            val rootId = f.store.assetTransaction {
                usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId='root-0'") {
                    check(it.step()); it.getText(0)
                }
            }
            assertTrue(folders.setTicked(rootId, "root-0-dir-System 1", false))
            val out = LibraryBrowseCatalog.forTesting(f.store, "en-US").outOfViewGames()
            assertEquals(2, out.size)
            val read = ready(f.store)
            assertEquals(all.size - 2, read.games.size)
            assertTrue(read.games.none { it.gameId in out })
            assertEquals(read.games.map { it.gameId }.toSet(), matches(read, "racing games").toSet())
        }
    }

    @Test fun everyPageCarriesItsOwnGamesChoicesOnce() = withLibrary(extra = 60) { f, games ->
        assertTrue("more than one page", games.size > LibraryBrowseReader.PAGE_SIZE)
        val picked = listOf(games.first(), games[LibraryBrowseReader.PAGE_SIZE], games.last())
        val genres = listOf("racing", "puzzle", "music")
        picked.forEachIndexed { index, game -> choose(f.store, game, 0, listOf(genres[index])) }
        val read = ready(f.store)
        assertEquals(games.size, read.games.size)
        assertEquals(read.games.size, read.games.map { it.gameId }.toSet().size)
        assertEquals(setOf("racing"), genresOf(read, picked[0]))
        assertEquals(setOf("puzzle"), genresOf(read, picked[1]))
        assertEquals(setOf("music"), genresOf(read, picked[2]))
        assertEquals(3, read.games.count { it.genreIds.isNotEmpty() })
    }

    @Test fun aChoiceForAnotherLinkNeverAttaches() = withLibrary(extra = 2) { f, games ->
        val game = games[0]
        f.store.assetTransaction {
            execSQL("INSERT INTO user_game_genre(gameId,present,catalogVersion,identityLinkRevision,genreRevision," +
                "committedAtMillis) VALUES ('${game.gameId}',1,1,${game.identityLinkRevision + 1},3,5000)")
            execSQL("INSERT INTO user_game_genre_member(gameId,genreId) VALUES ('${game.gameId}','racing')")
        }
        val read = ready(f.store)
        assertEquals(emptySet<String>(), genresOf(read, game))
        assertEquals(emptyList<String>(), matches(read, "racing games"))
    }

    @Test fun aMalformedStoredChoiceMakesTheWholeReadUnavailable() = withLibrary(extra = 2) { f, games ->
        choose(f.store, games[1], 0, listOf("puzzle"))
        f.store.assetTransaction {
            execSQL("INSERT INTO user_game_genre(gameId,present,catalogVersion,identityLinkRevision,genreRevision," +
                "committedAtMillis) VALUES ('${games[0].gameId}',2,1,${games[0].identityLinkRevision},3,5000)")
        }
        assertEquals(SearchLibraryRead.Unavailable, search(f.store))
    }

    @Test fun aChoiceCommittedBetweenPagesMakesTheWholeReadUnavailable() = withLibrary(extra = 60) { f, games ->
        assertTrue(games.size > LibraryBrowseReader.PAGE_SIZE)
        var pages = 0
        val read = search(f.store) { boundary ->
            if (boundary == SearchReadBoundary.Page && ++pages == 1) choose(f.store, games.last(), 0, listOf("racing"))
        }
        assertEquals("never a Ready mixing two revisions", SearchLibraryRead.Unavailable, read)
        assertEquals(setOf("racing"), genresOf(ready(f.store), games.last()))
    }

    @Test fun aChoiceCommittedBeforeTheFinalCheckMakesTheWholeReadUnavailable() = withLibrary { f, games ->
        assertEquals("a one-page library", 1, games.size)
        val read = search(f.store) { boundary ->
            if (boundary == SearchReadBoundary.Final) choose(f.store, games[0], 0, listOf("racing"))
        }
        assertEquals(SearchLibraryRead.Unavailable, read)
        assertEquals(setOf("racing"), genresOf(ready(f.store), games[0]))
    }

    @Test fun searchingWritesNothing() = withLibrary(extra = 3) { f, games ->
        choose(f.store, games[0], 0, listOf("racing"))
        choose(f.store, games[1], 0, emptyList())
        val before = fingerprint(f.store)
        repeat(2) { ready(f.store) }
        assertEquals("rows, receipts, revision and source are unchanged", before, fingerprint(f.store))
    }

    /** A library of Game Boy Color cartridges named [names] in one folder, so each game has a classified system. */
    private fun withCartridges(names: List<String> = listOf("Night Market", "Harbor Lights"),
        test: suspend (LibraryScanFixture, List<UserGenreLookup>) -> Unit) = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to names.withIndex().associate { (i, name) -> "$name.gbc" to cartridge(i) })
            f.roots(1)
            assertTrue(scanCartridges(f) is LibraryScanStatus.Published)
            assertTrue(LibraryBrowseProgress.forStore(f.store, "en-US").publish() is LibraryBrowseResult.Published)
            test(f, games(f.store))
        }
    }
}

/** A folder provider that offers no subfolders and relates no folders. */
private object NoSubfolders : LibraryFolderProvider {
    override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = false
    override fun displayName(grant: Uri, document: String): String? = null
    override fun subfolders(grant: Uri, document: String): List<Pair<String, String>>? = emptyList()
}

/** A folder provider whose one folder holds the three system subfolders of the unticked fixture. */
private object Systems : LibraryFolderProvider {
    override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
        parentDocument == childDocument
    override fun displayName(grant: Uri, document: String) = "name-$document"
    override fun subfolders(grant: Uri, document: String) = (0..2).map { "root-0-dir-System $it" to "System $it" }
}

private class TestGrants : LibraryFolderGrants {
    private val persisted = mutableSetOf<Uri>()
    override fun hasPersistedRead(uri: Uri) = uri in persisted
    override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
    override fun releasePersistedRead(uri: Uri) { persisted -= uri }
}

/** A distinct valid Game Boy Color cartridge header for [seed]. */
private fun cartridge(seed: Int): ByteArray {
    val bytes = ByteArray(32 * 1024)
    "T$seed".padEnd(4, 'X').forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
    bytes[0x143] = 0xC0.toByte()
    bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
    return bytes
}

private suspend fun scanCartridges(f: LibraryScanFixture) = f.controller(
    preparation = {
        LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("single folder") })
    },
    publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
    fastPath = true).scanGames()

/** Every user genre row, receipt, the store revision and the published browse entries, as text. */
private suspend fun fingerprint(store: DurableStore): List<String> = store.assetTransaction {
    listOf("SELECT * FROM user_game_genre ORDER BY gameId",
        "SELECT * FROM user_game_genre_member ORDER BY gameId,genreId",
        "SELECT * FROM user_game_genre_receipt ORDER BY operationId",
        "SELECT * FROM operation_receipt ORDER BY operationId",
        "SELECT revision,epoch,receiptCount,receiptBytes FROM store_meta",
        "SELECT * FROM library_browse_entry ORDER BY browseId,gameId").flatMap { query ->
        usePrepared(query) { s ->
            buildList {
                while (s.step()) add((0 until s.getColumnCount()).joinToString("|") {
                    if (s.isNull(it)) "∅" else s.getText(it)
                })
            }
        }
    }
}
