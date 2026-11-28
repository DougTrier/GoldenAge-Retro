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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One page's user genres for search (baseline 125; INV-89/90/117–119/164/166/332): at most 48 game and identity-link
 * pairs, read in one transaction with two bounded, parameterized SELECTs after the store's generation and revision are
 * checked; only a well-formed choice at the game's current canonical link gives genres, and any malformed stored
 * choice refuses the whole batch. Absent, reset and explicit-empty choices all give no genres here, unchanged in
 * storage. Synthetic identities and uniquely named disposable stores only.
 */
@RunWith(AndroidJUnit4::class)
class UserGenreSearchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A disposable store with no library: genre rows stand on synthetic identities. */
    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        val name = "persistence-test-user-genre-search-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { test(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    /** Every SQL text the batch ran, in order. */
    private class Recorder {
        val queries = mutableListOf<String>()
        val record: (String, List<Any>) -> Unit = { sql, _ -> queries += sql }
    }

    private suspend fun batch(store: DurableStore, lookups: Collection<UserGenreLookup>,
        stamp: UserGenreStamp? = null, recorder: Recorder = Recorder()): UserGenreBatch =
        UserGenreSearch.batch(store, stamp ?: UserGenreSearch.stamp(store), lookups, record = recorder.record)

    private suspend fun ready(store: DurableStore, vararg lookups: UserGenreLookup): Map<UUID, Set<String>> =
        (batch(store, lookups.toList()) as UserGenreBatch.Ready).genres

    @Test fun aGameWithoutAChoiceHasNoGenres() = withStore { store ->
        val game = identity(store)
        assertEquals(mapOf(game.gameId to emptySet<String>()), ready(store, game))
    }

    @Test fun oneStoredGenreIsGiven() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", listOf("racing"))
        assertEquals(mapOf(game.gameId to setOf("racing")), ready(store, game))
    }

    @Test fun severalGenresAreGivenSorted() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", listOf("shooter", "action", "puzzle"))
        assertEquals(listOf("action", "puzzle", "shooter"), ready(store, game).getValue(game.gameId).toList())
    }

    @Test fun anExplicitEmptyChoiceGivesNoGenresAndStaysStored() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", emptyList())
        val before = raw(store, game)
        assertEquals(mapOf(game.gameId to emptySet<String>()), ready(store, game))
        assertEquals("explicit empty is still stored as present", before, raw(store, game))
        assertTrue(before.first().startsWith("1,"))
    }

    @Test fun aResetGivesNoGenresAndStaysStored() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "0,1,${game.identityLinkRevision},7,5000", emptyList())
        val before = raw(store, game)
        assertEquals(mapOf(game.gameId to emptySet<String>()), ready(store, game))
        assertEquals(before, raw(store, game))
    }

    @Test fun aChoiceForAnotherLinkNeverAttaches() = withStore { store ->
        val game = identity(store, link = 4)
        storeChoice(store, game, "1,1,3,5,5000", listOf("racing"))
        assertEquals("a choice made for link 3 gives nothing at link 4", mapOf(game.gameId to emptySet<String>()),
            ready(store, game))
        assertEquals("nor when the page asks with the stored link", mapOf(game.gameId to emptySet<String>()),
            ready(store, game.copy(identityLinkRevision = 3)))
    }

    @Test fun anAliasIdentityGivesNoGenres() = withStore { store ->
        val canonical = identity(store)
        val alias = identity(store, canonical = canonical.gameId.toString())
        storeChoice(store, alias, "1,1,${alias.identityLinkRevision},3,5000", listOf("racing"))
        assertEquals(mapOf(alias.gameId to emptySet<String>()), ready(store, alias))
    }

    @Test fun aTombstonedIdentityGivesNoGenres() = withStore { store ->
        val gone = identity(store, tombstoned = 1)
        storeChoice(store, gone, "1,1,${gone.identityLinkRevision},3,5000", listOf("racing"))
        assertEquals(mapOf(gone.gameId to emptySet<String>()), ready(store, gone))
    }

    /** Stores each corrupt row in turn and requires a whole-batch refusal with the row kept exactly. */
    private suspend fun assertMalformed(store: DurableStore, cases: List<Pair<String, List<String>>>) {
        val game = identity(store)
        val other = identity(store)
        storeChoice(store, other, "1,1,${other.identityLinkRevision},3,5000", listOf("puzzle"))
        for ((values, members) in cases) {
            storeChoice(store, game, values.replace("LINK", "${game.identityLinkRevision}"), members)
            val before = raw(store, game)
            assertEquals(values, UserGenreBatch.Malformed, batch(store, listOf(other, game)))
            assertEquals("$values: kept exactly", before, raw(store, game))
            clear(store, game)
        }
        assertEquals("the well-formed game alone still reads", mapOf(other.gameId to setOf("puzzle")),
            ready(store, other))
    }

    @Test fun aMalformedPresenceRefusesTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("2,1,LINK,3,5000" to emptyList(), "-1,1,LINK,3,5000" to emptyList(),
            "'yes',1,LINK,3,5000" to emptyList(), "0.5,1,LINK,3,5000" to emptyList()))
    }

    @Test fun aWrappingCatalogVersionRefusesTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("1,4294967297,LINK,3,5000" to listOf("racing"),
            "1,2,LINK,3,5000" to emptyList(), "1,0,LINK,3,5000" to emptyList()))
    }

    @Test fun nonIntegerStoredNumbersRefuseTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("1,'1x',LINK,3,5000" to emptyList(), "1,1,LINK,2.5,5000" to emptyList(),
            "1,1,LINK,3,X'01'" to emptyList(), "1,1,LINK,'soon',5000" to emptyList(),
            "1,1.5,LINK,3,5000" to emptyList()))
    }

    @Test fun nonPositiveStoredNumbersRefuseTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("1,1,0,3,5000" to emptyList(), "1,1,LINK,0,5000" to emptyList(),
            "1,1,LINK,3,0" to emptyList(), "1,1,LINK,-3,5000" to emptyList()))
    }

    @Test fun anUnknownStoredGenreRefusesTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("1,1,LINK,3,5000" to listOf("sci-fi"),
            "1,1,LINK,3,5000" to listOf("racing", "Racing")))
        // A BLOB whose bytes spell a known ID is not that ID: the raw type is checked before it is read (C1).
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", emptyList())
        store.assetTransaction {
            execSQL("INSERT INTO user_game_genre_member(gameId,genreId) VALUES ('${game.gameId}',X'726163696e67')")
        }
        val before = raw(store, game)
        assertEquals(listOf("1,1,${game.identityLinkRevision},3,5000", "X'726163696E67'"), before)
        assertEquals(UserGenreBatch.Malformed, batch(store, listOf(game)))
        assertEquals("the stored bytes are kept exactly", before, raw(store, game))
    }

    @Test fun aResetWithMembersRefusesTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("0,1,LINK,3,5000" to listOf("racing")))
    }

    @Test fun moreMembersThanTheCatalogRefuseTheWholeBatch() = withStore { store ->
        assertMalformed(store, listOf("1,1,LINK,3,5000" to GenreWords.IDS.sorted() + "zz-extra"))
        // The whole catalog and a thousand more rows: refused at the game's forty-sixth row, before it is kept (C1).
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000",
            GenreWords.IDS.sorted() + List(1_000) { "zz-%04d".format(it) })
        val before = raw(store, game)
        assertEquals(1 + 45 + 1_000, before.size)
        val counts = mutableListOf<UserGenreMemberCounts>()
        val recorder = Recorder()
        val result = UserGenreSearch.batch(store, UserGenreSearch.stamp(store), listOf(game),
            observeMembers = { counts += it }, record = recorder.record)
        assertEquals(UserGenreBatch.Malformed, result)
        assertEquals("observed once", 1, counts.size)
        assertEquals("the forty-sixth row is the last one visited", 46, counts.single().visited)
        assertEquals("and no more than the catalog is kept", 45, counts.single().retained)
        assertEquals("still exactly two queries", 2, recorder.queries.size)
        assertEquals(before, raw(store, game))
    }

    @Test fun fortyEightGamesAreReadInOneBatch() = withStore { store ->
        val games = List(48) { identity(store) }
        storeChoice(store, games[0], "1,1,${games[0].identityLinkRevision},3,5000", listOf("racing"))
        storeChoice(store, games[47], "1,1,${games[47].identityLinkRevision},4,5000", listOf("puzzle"))
        val genres = (batch(store, games) as UserGenreBatch.Ready).genres
        assertEquals(games.map { it.gameId }.toSet(), genres.keys)
        assertEquals(setOf("racing"), genres[games[0].gameId])
        assertEquals(setOf("puzzle"), genres[games[47].gameId])
        assertEquals(46, genres.values.count { it.isEmpty() })
    }

    @Test fun fortyNineGamesAreRefusedBeforeAnySql() = withStore { store ->
        val recorder = Recorder()
        assertEquals(UserGenreBatch.Invalid, batch(store, List(49) { lookup() }, recorder = recorder))
        assertEquals("nothing was read", emptyList<String>(), recorder.queries)
    }

    @Test fun repeatedGamesOrInvalidLinksAreRefusedBeforeAnySql() = withStore { store ->
        val game = lookup()
        val recorder = Recorder()
        for (bad in listOf(listOf(game, game), listOf(game, game.copy(identityLinkRevision = 2)),
            listOf(lookup(link = 0)), listOf(lookup(link = -1)))) {
            assertEquals("$bad", UserGenreBatch.Invalid, batch(store, bad, recorder = recorder))
        }
        assertEquals(emptyList<String>(), recorder.queries)
    }

    /** A finite list that reports one lookup but offers [offered], counting each one handed out. */
    private class UnderReported(private val offered: Int) : java.util.AbstractList<UserGenreLookup>() {
        var visits = 0
            private set
        override val size: Int get() = 1
        override fun get(index: Int): UserGenreLookup = UserGenreLookup(UUID.randomUUID(), 1)
        override fun iterator(): MutableIterator<UserGenreLookup> = object : MutableIterator<UserGenreLookup> {
            private var next = 0
            override fun hasNext() = next < offered
            override fun next(): UserGenreLookup {
                if (!hasNext()) throw NoSuchElementException()
                visits++
                next++
                return UserGenreLookup(UUID.randomUUID(), 1)
            }
            override fun remove() = throw UnsupportedOperationException()
        }
    }

    @Test fun aListHidingMoreThanFortyEightIsReadNoFurtherThanFortyNine() = withStore { store ->
        val lying = UnderReported(1_000)
        val recorder = Recorder()
        assertEquals(UserGenreBatch.Invalid, batch(store, lying, recorder = recorder))
        assertTrue("at most forty nine are taken: ${lying.visits}", lying.visits <= 49)
        assertEquals(emptyList<String>(), recorder.queries)
    }

    @Test fun changingTheCallersListAfterFreezingChangesNothing() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", listOf("racing"))
        val lookups = mutableListOf(game)
        val stamp = UserGenreSearch.stamp(store)
        // The batch's first SQL runs after the list was frozen: changing the list then reaches nothing.
        val result = UserGenreSearch.batch(store, stamp, lookups) { _, _ -> lookups.clear(); lookups += lookup() }
        assertEquals(UserGenreBatch.Ready(mapOf(game.gameId to setOf("racing"))), result)
    }

    @Test fun resultsCannotBeChanged() = withStore { store ->
        val game = identity(store)
        storeChoice(store, game, "1,1,${game.identityLinkRevision},3,5000", listOf("racing"))
        val genres = ready(store, game)
        assertTrue(runCatching { (genres as MutableMap<UUID, Set<String>>).clear() }.exceptionOrNull()
            is UnsupportedOperationException)
        assertTrue(runCatching { (genres.getValue(game.gameId) as MutableSet<String>).add("puzzle") }.exceptionOrNull()
            is UnsupportedOperationException)
        assertEquals(mapOf(game.gameId to setOf("racing")), ready(store, game))
    }

    @Test fun anotherGenerationsStampIsRefusedBeforeAnySql() = withStore { store ->
        val game = identity(store)
        val stamp = UserGenreSearch.stamp(store)
        val recorder = Recorder()
        assertEquals(UserGenreBatch.Changed, batch(store, listOf(game), stamp.copy(generation = "${UUID.randomUUID()}"),
            recorder))
        assertEquals(emptyList<String>(), recorder.queries)
    }

    @Test fun aChangedRevisionIsRefusedBeforeAnySql() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.roots(1); publishLibrary(fixture)
            val card = (LibraryBrowseReader.forStore(fixture.store, "en-US").begin() as LibraryBrowseRead.Page)
                .cards.single()
            val game = UserGenreLookup(card.gameId, card.identityLinkRevision)
            val stamp = UserGenreSearch.stamp(fixture.store)
            assertTrue(chooseGenres(fixture.store, game, 0, listOf("racing")) is UserGenreWrite.Durable)
            val recorder = Recorder()
            assertEquals("a write after the stamp", UserGenreBatch.Changed,
                batch(fixture.store, listOf(game), stamp, recorder))
            assertEquals(emptyList<String>(), recorder.queries)
            assertEquals(mapOf(game.gameId to setOf("racing")), ready(fixture.store, game))
        }
    }

    @Test fun aFullBatchRunsTwoKeyedQueries() = withStore { store ->
        val games = List(48) { identity(store) }
        games.forEachIndexed { index, game ->
            storeChoice(store, game, "1,1,${game.identityLinkRevision},${index + 1},5000",
                GenreWords.IDS.sorted().take(45))
        }
        val recorder = Recorder()
        val bound = mutableListOf<List<Any>>()
        val result = UserGenreSearch.batch(store, UserGenreSearch.stamp(store), games) { sql, args ->
            recorder.queries += sql; bound += args
        }
        assertEquals(48, (result as UserGenreBatch.Ready).genres.values.count { it.size == 45 })
        assertEquals("one master and one member query for the whole page", 2, recorder.queries.size)
        assertTrue("bound parameters only", recorder.queries.none { query -> games.any { "${it.gameId}" in query } })
        val plans = recorder.queries.zip(bound).map { (sql, args) -> plan(store, sql, args) }
        for ((sql, plan) in recorder.queries.zip(plans)) {
            assertFalse("$sql\n$plan", plan.any { it.startsWith("SCAN user_game_genre") || it.startsWith("SCAN g ") ||
                it == "SCAN g" || it.startsWith("SCAN m") })
            assertTrue("$sql\n$plan", plan.any { it.startsWith("SEARCH") })
        }
    }
}

/** A synthetic canonical local-library identity, or an alias/tombstone, at [link]; not published by any browse. */
private suspend fun identity(store: DurableStore, link: Long = 1, canonical: String? = null,
    tombstoned: Int = 0): UserGenreLookup {
    val id = UUID.randomUUID()
    store.assetTransaction {
        usePrepared("INSERT INTO game_identity VALUES (?,'local_library',?,?,?)") {
            it.bindText(1, "$id")
            if (canonical == null) it.bindNull(2) else it.bindText(2, canonical)
            it.bindLong(3, link); it.bindLong(4, tombstoned.toLong()); it.step()
        }
    }
    return UserGenreLookup(id, link)
}

private fun lookup(link: Long = 1) = UserGenreLookup(UUID.randomUUID(), link)

/** Stores a raw master row ([values] as SQL literals after gameId) and its [members], bypassing the writer. */
private suspend fun storeChoice(store: DurableStore, game: UserGenreLookup, values: String, members: List<String>) =
    store.assetTransaction {
        execSQL("INSERT INTO user_game_genre(gameId,present,catalogVersion,identityLinkRevision,genreRevision," +
            "committedAtMillis) VALUES ('${game.gameId}',$values)")
        members.forEach {
            execSQL("INSERT INTO user_game_genre_member(gameId,genreId) VALUES ('${game.gameId}','$it')")
        }
    }

private suspend fun clear(store: DurableStore, game: UserGenreLookup) = store.assetTransaction {
    execSQL("DELETE FROM user_game_genre WHERE gameId='${game.gameId}'")
}

/** The master row and members of [game] as SQL literals, each value with its stored type. */
private suspend fun raw(store: DurableStore, game: UserGenreLookup): List<String> = store.assetTransaction {
    val master = usePrepared("SELECT quote(present)||','||quote(catalogVersion)||','||" +
        "quote(identityLinkRevision)||','||quote(genreRevision)||','||quote(committedAtMillis) " +
        "FROM user_game_genre WHERE gameId=?") { s ->
        s.bindText(1, "${game.gameId}"); if (s.step()) s.getText(0) else "absent"
    }
    listOf(master) + usePrepared(
        "SELECT quote(genreId) FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
        s.bindText(1, "${game.gameId}"); buildList { while (s.step()) add(s.getText(0)) }
    }
}

/** SQLite's own plan for [sql] with [args], one detail line per step. */
private suspend fun plan(store: DurableStore, sql: String, args: List<Any>): List<String> = store.assetTransaction {
    usePrepared("EXPLAIN QUERY PLAN $sql") { s ->
        s.bindUserGenreValues(*args.toTypedArray())
        buildList { while (s.step()) add(s.getText(3)) }
    }
}

/** A real baseline 124 write of [ids] for [game] at [expected]. */
internal suspend fun chooseGenres(store: DurableStore, game: UserGenreLookup, expected: Long,
    ids: Collection<String>?): UserGenreWrite {
    val snapshot = store.snapshot()
    return UserGameGenres.forTesting(store).set(UserGenreRequest(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
        game.gameId, game.identityLinkRevision, expected, GenreWords.VERSION, ids, 5_000))
}

/** Scans and publishes the fixture's library, as the existing search tests do. */
internal suspend fun publishLibrary(f: LibraryScanFixture) {
    val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
    assertEquals(LibraryScanStatus.PreparationFinished,
        f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
    val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
    val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
    try {
        var result = writer.begin(action.actionId)
        var published = false
        repeat(1000) {
            if (published) return@repeat
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            published = state.phase == "published"
            if (!published) result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("source publication finished", published)
    } finally { writer.close() }
    val browse = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
    assertTrue("$browse", browse is LibraryBrowseResult.Published)
}
