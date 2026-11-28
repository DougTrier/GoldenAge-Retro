/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.GenreProvenance.Provenance
import com.goldenageretro.persistence.GenreProvenance.Reason
import com.goldenageretro.persistence.GenreProvenance.Resolution
import com.goldenageretro.persistence.GenreProvenance.SourceAuthorization
import com.goldenageretro.persistence.GenreProvenance.SourceGenres
import com.goldenageretro.persistence.GenreProvenance.UserGenres
import com.goldenageretro.persistence.GenreSearchCoverage.Coverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One game's canonical genres and their authority (baseline 120; INV-47/89/90/152/166/332): the user's explicit choice,
 * an empty one included, outranks every source; otherwise the first enabled, current source in the explicit
 * authorization order; malformed, ambiguous or unbounded input fails closed with a reason and never a guessed winner.
 * Pure: fixed values only, nothing read or written. Game IDs are fixed canonical UUIDs; titles are fictional.
 */
class GenreProvenanceTest {
    private val game = "3f2b8c1e-6a4d-4e2f-9b7a-0c5d1e8f2a64"
    private val other = "9a1c4e7b-2d5f-4a8c-b3e6-7f0d2c9a1b58"

    private fun user(vararg genres: String, gameId: String = game, catalog: Int = GenreWords.VERSION,
        revision: Long = 3, at: Long = 5_000) = UserGenres(gameId, catalog, genres.toList(), revision, at)
    private fun source(id: String, vararg genres: String, epoch: Long = 1, gameId: String = game,
        catalog: Int = GenreWords.VERSION, revision: Long = 2, at: Long = 4_000) =
        SourceGenres(id, epoch, gameId, catalog, genres.toList(), revision, at)
    private fun allow(id: String, epoch: Long = 1) = SourceAuthorization(id, epoch)
    private fun resolve(user: UserGenres? = null, sources: Collection<SourceGenres> = emptyList(),
        authorizations: List<SourceAuthorization> = emptyList(), gameId: String = game) =
        GenreProvenance.resolve(gameId, user, sources, authorizations)
    private fun resolved(genres: Set<String>, provenance: Provenance) =
        Resolution.Resolved(game, genres.toSortedSet(), provenance)
    private fun fromUser(revision: Long = 3, at: Long = 5_000) = Provenance.User(revision, at)
    private fun fromSource(id: String, epoch: Long = 1, revision: Long = 2, at: Long = 4_000) =
        Provenance.Source(id, epoch, revision, at)
    private fun unavailable(reason: Reason) = Resolution.Unavailable(reason)

    @Test fun `no user choice and no source observation is none, not an empty set`() {
        assertEquals(Resolution.None, resolve())
        assertEquals("an authorized source without an observation", Resolution.None,
            resolve(authorizations = listOf(allow("arcade-db"))))
    }

    @Test fun `a user choice of one genre resolves with user provenance`() {
        assertEquals(resolved(setOf("racing"), fromUser()), resolve(user("racing")))
    }

    @Test fun `a user choice of several genres resolves all of them`() {
        assertEquals(resolved(setOf("racing", "kart-racing", "party"), fromUser()),
            resolve(user("party", "kart-racing", "racing")))
    }

    @Test fun `an explicit empty user choice resolves empty and is not treated as absent`() {
        val result = resolve(user(), listOf(source("arcade-db", "racing")), listOf(allow("arcade-db")))
        assertEquals(resolved(emptySet(), fromUser()), result)
        assertTrue((result as Resolution.Resolved).genreIds.isEmpty())
    }

    @Test fun `the user choice beats an authorized source`() {
        assertEquals(resolved(setOf("puzzle"), fromUser()),
            resolve(user("puzzle"), listOf(source("arcade-db", "racing")), listOf(allow("arcade-db"))))
    }

    @Test fun `the user choice beats a newer and higher revision source`() {
        val newer = source("arcade-db", "shooter", revision = 99, at = 9_999_999)
        assertEquals(resolved(setOf("puzzle"), fromUser(revision = 1, at = 0)),
            resolve(user("puzzle", revision = 1, at = 0), listOf(newer), listOf(allow("arcade-db"))))
    }

    @Test fun `a current authorized source resolves with its exact provenance`() {
        assertEquals(resolved(setOf("fighting"), fromSource("arcade-db", epoch = 4, revision = 7, at = 1_234)),
            resolve(sources = listOf(source("arcade-db", "fighting", epoch = 4, revision = 7, at = 1_234)),
                authorizations = listOf(allow("arcade-db", epoch = 4))))
    }

    @Test fun `a source that is not authorized contributes nothing`() {
        assertEquals(Resolution.None, resolve(sources = listOf(source("arcade-db", "racing"))))
        assertEquals("only the enabled one counts", resolved(setOf("puzzle"), fromSource("home-list")),
            resolve(sources = listOf(source("arcade-db", "racing"), source("home-list", "puzzle")),
                authorizations = listOf(allow("home-list"))))
    }

    @Test fun `a source observed under an older or other epoch contributes nothing`() {
        val stale = source("arcade-db", "racing", epoch = 1)
        assertEquals(Resolution.None,
            resolve(sources = listOf(stale), authorizations = listOf(allow("arcade-db", epoch = 2))))
        assertEquals("a newer observation than the authorization is not current either", Resolution.None,
            resolve(sources = listOf(source("arcade-db", "racing", epoch = 3)),
                authorizations = listOf(allow("arcade-db", epoch = 2))))
        assertEquals("the next current source is used instead", resolved(setOf("puzzle"), fromSource("home-list")),
            resolve(sources = listOf(stale, source("home-list", "puzzle")),
                authorizations = listOf(allow("arcade-db", epoch = 2), allow("home-list"))))
    }

    @Test fun `the explicit authorization order selects the source`() {
        val sources = listOf(source("arcade-db", "racing"), source("home-list", "puzzle"))
        assertEquals(resolved(setOf("racing"), fromSource("arcade-db")),
            resolve(sources = sources, authorizations = listOf(allow("arcade-db"), allow("home-list"))))
        assertEquals(resolved(setOf("puzzle"), fromSource("home-list")),
            resolve(sources = sources, authorizations = listOf(allow("home-list"), allow("arcade-db"))))
    }

    @Test fun `the order observations arrive in never matters`() {
        val a = source("arcade-db", "racing", revision = 9, at = 9_000)
        val b = source("home-list", "puzzle", revision = 1, at = 1)
        val order = listOf(allow("home-list"), allow("arcade-db"))
        val expected = resolved(setOf("puzzle"), fromSource("home-list", revision = 1, at = 1))
        assertEquals(expected, resolve(sources = listOf(a, b), authorizations = order))
        assertEquals(expected, resolve(sources = listOf(b, a), authorizations = order))
    }

    @Test fun `resolved genres iterate in canonical order whatever order they were given in`() {
        val forward = resolve(user("shooter", "action", "racing"))
        val backward = resolve(user("racing", "action", "shooter"))
        assertEquals(resolved(setOf("action", "racing", "shooter"), fromUser()), forward)
        assertEquals(forward, backward)
        assertEquals(listOf("action", "racing", "shooter"), (forward as Resolution.Resolved).genreIds.toList())
        assertEquals(forward.genreIds.toList(), (backward as Resolution.Resolved).genreIds.toList())
    }

    @Test fun `two observations from one source fail closed rather than choosing one`() {
        val twice = listOf(source("arcade-db", "racing", revision = 1), source("arcade-db", "puzzle", revision = 2))
        assertEquals(unavailable(Reason.DuplicateSource),
            resolve(sources = twice, authorizations = listOf(allow("arcade-db"))))
        assertEquals("even when the user has chosen", unavailable(Reason.DuplicateSource),
            resolve(user("party"), twice, listOf(allow("arcade-db"))))
    }

    @Test fun `a source authorized twice fails closed`() {
        assertEquals(unavailable(Reason.DuplicateAuthorization),
            resolve(sources = listOf(source("arcade-db", "racing")),
                authorizations = listOf(allow("arcade-db"), allow("arcade-db"))))
        assertEquals("at different epochs too", unavailable(Reason.DuplicateAuthorization),
            resolve(authorizations = listOf(allow("arcade-db", 1), allow("arcade-db", 2))))
    }

    @Test fun `a user choice for another game fails closed`() {
        assertEquals(unavailable(Reason.WrongGame), resolve(user("racing", gameId = other)))
    }

    @Test fun `a source observation for another game fails closed even when unauthorized`() {
        assertEquals(unavailable(Reason.WrongGame),
            resolve(sources = listOf(source("arcade-db", "racing", gameId = other)),
                authorizations = listOf(allow("arcade-db"))))
        assertEquals(unavailable(Reason.WrongGame),
            resolve(user("party"), listOf(source("home-list", "racing", gameId = other))))
    }

    @Test fun `a requested game ID that is not a canonical UUID is refused`() {
        for (bad in listOf("", game.uppercase(), game.replace("-", ""), "$game ", "{$game}", "not-a-game")) {
            assertEquals(bad, unavailable(Reason.InvalidGame), resolve(user("racing", gameId = bad), gameId = bad))
        }
    }

    @Test fun `a user choice with a non canonical game ID is refused`() {
        assertEquals(unavailable(Reason.InvalidGame), resolve(user("racing", gameId = game.uppercase())))
        assertEquals(unavailable(Reason.InvalidGame), resolve(user("racing", gameId = "")))
    }

    @Test fun `an unknown genre in the user choice is refused, never dropped`() {
        for (bad in listOf("Racing", "racer", "", " racing", "sci-fi")) {
            assertEquals(bad, unavailable(Reason.UnknownGenre), resolve(user("racing", bad)))
        }
    }

    @Test fun `an unknown genre from a source is refused even when the user has chosen`() {
        assertEquals(unavailable(Reason.UnknownGenre),
            resolve(sources = listOf(source("arcade-db", "Racing Games")), authorizations = listOf(allow("arcade-db"))))
        assertEquals(unavailable(Reason.UnknownGenre),
            resolve(user("puzzle"), listOf(source("arcade-db", "racing", "kart"))))
    }

    @Test fun `a user choice made against another catalog version is refused`() {
        for (version in listOf(GenreWords.VERSION - 1, GenreWords.VERSION + 1, 0)) {
            assertEquals("$version", unavailable(Reason.CatalogMismatch), resolve(user("racing", catalog = version)))
        }
    }

    @Test fun `a source observation against another catalog version is refused`() {
        assertEquals(unavailable(Reason.CatalogMismatch),
            resolve(sources = listOf(source("arcade-db", "racing", catalog = GenreWords.VERSION + 1)),
                authorizations = listOf(allow("arcade-db"))))
    }

    @Test fun `a revision below one is refused for user and source`() {
        assertEquals(unavailable(Reason.InvalidRevision), resolve(user("racing", revision = 0)))
        assertEquals(unavailable(Reason.InvalidRevision), resolve(user("racing", revision = -1)))
        assertEquals(unavailable(Reason.InvalidRevision),
            resolve(sources = listOf(source("arcade-db", "racing", revision = 0)),
                authorizations = listOf(allow("arcade-db"))))
        assertEquals("one is the first valid revision", resolved(setOf("racing"), fromUser(revision = 1)),
            resolve(user("racing", revision = 1)))
    }

    @Test fun `a negative timestamp is refused and zero is accepted`() {
        assertEquals(unavailable(Reason.InvalidTime), resolve(user("racing", at = -1)))
        assertEquals(unavailable(Reason.InvalidTime),
            resolve(sources = listOf(source("arcade-db", "racing", at = Long.MIN_VALUE)),
                authorizations = listOf(allow("arcade-db"))))
        assertEquals(resolved(setOf("racing"), fromUser(at = 0)), resolve(user("racing", at = 0)))
    }

    @Test fun `an observation or authorization epoch below one is refused`() {
        assertEquals(unavailable(Reason.InvalidEpoch),
            resolve(sources = listOf(source("arcade-db", "racing", epoch = 0)),
                authorizations = listOf(allow("arcade-db", 0))))
        assertEquals("an unauthorized observation is still checked", unavailable(Reason.InvalidEpoch),
            resolve(user("party"), listOf(source("arcade-db", "racing", epoch = -1))))
        assertEquals(unavailable(Reason.InvalidEpoch), resolve(authorizations = listOf(allow("arcade-db", 0))))
    }

    @Test fun `a source ID outside its grammar is refused in observations and authorizations`() {
        val longest = "a" + "b".repeat(63)
        for (bad in listOf("", "-arcade", "Arcade", "arcade_db", "arcade db", "arcade.db", "ärcade", longest + "c")) {
            assertEquals(bad, unavailable(Reason.InvalidSource), resolve(sources = listOf(source(bad, "racing"))))
            assertEquals(bad, unavailable(Reason.InvalidSource), resolve(authorizations = listOf(allow(bad))))
        }
        assertEquals("sixty-four characters is the limit", resolved(setOf("racing"), fromSource(longest)),
            resolve(sources = listOf(source(longest, "racing")), authorizations = listOf(allow(longest))))
        assertEquals(resolved(setOf("racing"), fromSource("0-db")),
            resolve(sources = listOf(source("0-db", "racing")), authorizations = listOf(allow("0-db"))))
    }

    @Test fun `more than eight source observations are refused`() {
        val eight = (1..8).map { source("db-$it", "racing") }
        assertEquals(resolved(setOf("racing"), fromSource("db-8")),
            resolve(sources = eight, authorizations = listOf(allow("db-8"))))
        assertEquals(unavailable(Reason.TooManySources),
            resolve(sources = eight + source("db-9", "racing"), authorizations = listOf(allow("db-8"))))
        val lying = UnderReported(OFFERED) { source("db-$it", "racing") }
        assertEquals("a size that lies is not trusted", unavailable(Reason.TooManySources),
            resolve(sources = lying, authorizations = listOf(allow("db-1"))))
        assertTrue("at most nine are taken: ${lying.visits}", lying.visits <= GenreProvenance.MAX_SOURCES + 1)
    }

    @Test fun `more than eight authorizations are refused`() {
        val eight = (1..8).map { allow("db-$it") }
        assertEquals(Resolution.None, resolve(authorizations = eight))
        assertEquals(unavailable(Reason.TooManyAuthorizations),
            resolve(user("racing"), authorizations = eight + allow("db-9")))
        val lying = UnderReported(OFFERED) { allow("db-$it") }
        assertEquals("a size that lies is not trusted", unavailable(Reason.TooManyAuthorizations),
            resolve(user("racing"), authorizations = lying))
        assertTrue("at most nine are taken: ${lying.visits}", lying.visits <= GenreProvenance.MAX_SOURCES + 1)
    }

    @Test fun `more genre IDs than the catalog holds are refused and repeats are not merged`() {
        val all = GenreWords.IDS.sorted()
        assertEquals(resolved(all.toSet(), fromUser()), resolve(user(*all.toTypedArray())))
        assertEquals(unavailable(Reason.TooManyGenres), resolve(user(*(all + "racing").toTypedArray())))
        assertEquals(unavailable(Reason.DuplicateGenre), resolve(user("racing", "racing")))
        // Every catalog ID once, then repeats: well over the catalog, while reporting a single item.
        val lying = UnderReported(OFFERED + all.size) { all[it % all.size] }
        assertEquals("a size that lies is not trusted", unavailable(Reason.TooManyGenres),
            resolve(UserGenres(game, GenreWords.VERSION, lying, 3, 5_000)))
        assertTrue("at most the catalog plus one are taken: ${lying.visits}", lying.visits <= all.size + 1)
    }

    @Test fun `inputs are neither changed nor aliased by the result`() {
        val genres = mutableListOf("racing", "action")
        val sources = mutableListOf(source("home-list", "puzzle"), source("arcade-db", "shooter"))
        val order = mutableListOf(allow("arcade-db"), allow("home-list"))
        val choice = UserGenres(game, GenreWords.VERSION, genres, 3, 5_000)
        val resolution = GenreProvenance.resolve(game, choice, sources, order)
        assertEquals(resolved(setOf("action", "racing"), fromUser()), resolution)
        val result = resolution as Resolution.Resolved
        assertEquals("inputs untouched and in their order", listOf("racing", "action"), genres)
        assertEquals(listOf("home-list", "arcade-db"), sources.map { it.sourceId })
        assertEquals(listOf("arcade-db", "home-list"), order.map { it.sourceId })
        genres += "puzzle"
        genres.remove("racing")
        assertEquals("the result is a snapshot", listOf("action", "racing"), result.genreIds.toList())
        val exposed = result.genreIds as MutableSet<String>
        assertTrue("the result cannot be changed",
            runCatching { exposed.add("puzzle") }.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(listOf("action", "racing"), result.genreIds.toList())
        val bySource = GenreProvenance.resolve(game, null, sources, order)
        assertEquals(resolved(setOf("shooter"), fromSource("arcade-db")), bySource)
        sources.clear()
        order.reverse()
        assertEquals(resolved(setOf("shooter"), fromSource("arcade-db")), bySource)
    }

    @Test fun `resolved IDs work with the shared parent and child matcher`() {
        val resolution = resolve(user("kart-racing", "beat-em-up"))
        assertEquals(resolved(setOf("beat-em-up", "kart-racing"), fromUser()), resolution)
        val result = resolution as Resolution.Resolved
        assertTrue(GenreWords.matches("racing", result.genreIds))
        assertTrue(GenreWords.matches("kart-racing", result.genreIds))
        assertTrue(GenreWords.matches("action", result.genreIds))
        assertFalse(GenreWords.matches("puzzle", result.genreIds))
        val games = listOf(SearchGame(game, "Sunset Karts", "super-nintendo", result.genreIds, false),
            SearchGame(other, "Deep Orbit", "super-nintendo", emptySet(), false))
        val query = SearchInterpreter.parse("racing games", games.map { it.title })
        assertEquals(listOf(game), SearchMatcher.all(query, games).map { it.game.gameId })
    }

    @Test fun `nothing is inferred from a title, system or file name`() {
        assertEquals("the resolver takes no title, system or file", Resolution.None, resolve())
        val empty = resolve(sources = listOf(source("arcade-db")), authorizations = listOf(allow("arcade-db")))
        assertEquals("a mapped empty selection stays empty", resolved(emptySet(), fromSource("arcade-db")), empty)
        val games = listOf(SearchGame(game, "Kart Racer Turbo", "racing-arcade",
            (empty as Resolution.Resolved).genreIds, false))
        val query = SearchInterpreter.parse("racing games", emptyList())
        assertTrue("no genre is guessed from the words in its title", SearchMatcher.all(query, games).isEmpty())
        assertEquals(Coverage.Counted(eligible = 1, missing = 1), GenreSearchCoverage.of(query, games))
    }

    /**
     * A finite list that reports one item but offers [offered], counting each one handed out: how many items a
     * resolution takes from an input whose size is wrong.
     */
    private class UnderReported<T>(private val offered: Int, private val item: (Int) -> T) :
        java.util.AbstractList<T>() {
        var visits = 0
            private set
        override val size: Int get() = 1
        override fun get(index: Int): T = item(index)
        override fun iterator(): MutableIterator<T> = object : MutableIterator<T> {
            private var next = 0
            override fun hasNext() = next < offered
            override fun next(): T {
                if (!hasNext()) throw NoSuchElementException()
                visits++
                return item(next++)
            }
            override fun remove() = throw UnsupportedOperationException()
        }
    }

    private companion object {
        /** Far more than any limit, and still finite. */
        const val OFFERED = 1_000
    }
}
