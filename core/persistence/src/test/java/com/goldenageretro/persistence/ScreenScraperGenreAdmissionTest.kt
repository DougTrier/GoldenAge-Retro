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
import com.goldenageretro.persistence.GenreProvenance.Resolution
import com.goldenageretro.persistence.GenreProvenance.SourceAuthorization
import com.goldenageretro.persistence.GenreProvenance.UserGenres
import com.goldenageretro.persistence.GenreSearchCoverage.Coverage
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Admission
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Ignore
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Refusal
import com.goldenageretro.persistence.ScreenScraperGenreAdmission.Stamp
import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** [value] as a [T], or an assertion failure naming what it was: a wrong shape is a red, never a cast error. */
private inline fun <reified T> shaped(value: Any?): T =
    value as? T ?: throw AssertionError("expected ${T::class.simpleName}, got $value")

/**
 * A finite set that reports [reported] items but offers every one of [items] in order, repeats included, counting
 * each iterator made and each item handed out: how far an admission reads a collection whose size is wrong.
 */
private class Counted<T>(private val items: List<T>, private val reported: Int = items.size) : AbstractSet<T>() {
    var visits = 0
        private set
    var iterators = 0
        private set
    override val size: Int get() = reported
    override fun iterator(): Iterator<T> {
        iterators++
        val inner = items.iterator()
        return object : Iterator<T> {
            override fun hasNext() = inner.hasNext()
            override fun next(): T {
                if (!inner.hasNext()) throw NoSuchElementException()
                visits++
                return inner.next()
            }
        }
    }
}

/** A fatal test error planted in an iterator; it must escape the admission as this very object. */
private class PlantedFault : Error("planted test fault")

/** A set whose iterator hands out [first] and then throws [fault]. */
private class Faulting(private val first: Int, private val fault: Error) : AbstractSet<Int>() {
    override val size: Int get() = 2
    override fun iterator(): Iterator<Int> = object : Iterator<Int> {
        var handed = 0
        override fun hasNext() = handed < 2
        override fun next(): Int = when {
            !hasNext() -> throw NoSuchElementException()
            handed++ == 0 -> first
            else -> throw fault
        }
    }
}

/**
 * ScreenScraper genre observations admitted into canonical provenance (baseline 130; INV-47/89/90/152/157/159/166/332):
 * only a current, consistent, fully mapped observation for the exact game, under the fixed ScreenScraper source and its
 * current authorization epoch, becomes source genres; absence, explicit empty, malformed and unmapped stay distinct,
 * and the user's explicit choice still wins downstream. Expected mappings are written out here, never read back from
 * the mapper under test. Fixed values only; nothing is read or written.
 */
class ScreenScraperGenreAdmissionTest {
    private val game = "3f2b8c1e-6a4d-4e2f-9b7a-0c5d1e8f2a64"
    private val other = "7c1d9e2a-4b3f-4a6e-8d2c-1f0e9b8a7c65"

    private fun stamp(gameId: String = game, epoch: Long = 3, revision: Long = 2, at: Long = 4_000) =
        Stamp(gameId, epoch, revision, at)
    private fun current(id: String = "screenscraper", epoch: Long = 3) = SourceAuthorization(id, epoch)
    private fun complete(sources: Set<Int>, canonical: Set<String>, unmapped: Set<Int> = emptySet(), mapping: Int = 1,
        catalog: Int = 1) = Observation.Complete(mapping, catalog, sources, canonical, unmapped)
    private fun admit(observation: Observation, stamp: Stamp = stamp(),
        authorization: SourceAuthorization? = current(), expected: String = game) =
        ScreenScraperGenreAdmission.admit(expected, stamp, observation, authorization)
    private fun accepted(admission: Admission) = shaped<Admission.Accepted>(admission)
    private fun unavailable(refusal: Refusal, provenance: GenreProvenance.Reason? = null,
        mapping: ScreenScraperGenreMap.Reason? = null) = Admission.Unavailable(refusal, provenance, mapping)
    private fun source(genres: Set<String>, stamp: Stamp = stamp()) = GenreProvenance.SourceGenres("screenscraper",
        stamp.epoch, stamp.gameId, GenreWords.VERSION, genres, stamp.revision, stamp.atMillis)

    /** Sixty-four reviewed, mapped ScreenScraper IDs of baseline 122, written out with their canonical genres. */
    private val sixtyFour = mapOf(
        1 to "beat-em-up", 7 to "platform", 8 to "role-playing", 10 to "action", 13 to "adventure", 14 to "fighting",
        26 to "puzzle", 27 to "strategy", 28 to "racing", 30 to "educational", 31 to "pinball", 32 to "light-gun",
        33 to "board-card", 34 to "compilation", 40 to "simulation", 42 to "board-card", 79 to "shoot-em-up",
        320 to "casino", 425 to "music", 685 to "sports", 2646 to "shooter", 2647 to "board-card", 2650 to "sports",
        2846 to "american-football", 2847 to "football", 2851 to "shoot-em-up", 2852 to "basketball",
        2853 to "baseball", 2860 to "casino", 2861 to "wrestling", 2864 to "puzzle", 2867 to "tennis",
        2869 to "board-card", 2870 to "shoot-em-up", 2871 to "racing", 2872 to "casino", 2874 to "fighting",
        2875 to "skating", 2876 to "shooter", 2877 to "sports", 2878 to "sports", 2881 to "shooter",
        2882 to "board-card", 2883 to "sports", 2884 to "racing", 2885 to "fighting", 2887 to "platform",
        2888 to "racing", 2889 to "shooter", 2891 to "puzzle", 2892 to "shooter", 2893 to "racing",
        2896 to "platform", 2897 to "platform", 2899 to "shooter", 2900 to "shooter", 2901 to "sports",
        2902 to "sports", 2903 to "run-and-gun", 2906 to "sports", 2909 to "action", 2910 to "shooter",
        2911 to "racing", 2912 to "puzzle",
    )

    // Absence, explicit empty and mapped genres.

    @Test fun `an absent observation is ignored as absent`() {
        assertEquals(Admission.Ignored(Ignore.Absent), admit(Observation.Absent))
    }

    @Test fun `an explicitly empty observation is accepted as no genres, never as absent`() {
        val result = accepted(admit(complete(emptySet(), emptySet())))
        assertEquals(source(emptySet()), result.source)
        assertTrue(result.source.genreIds.isEmpty())
        assertEquals(emptySet<Int>(), result.sourceIds)
        assertNotEquals(Admission.Ignored(Ignore.Absent), result)
    }

    @Test fun `one mapped ID is accepted as its canonical genre`() {
        val result = accepted(admit(complete(setOf(28), setOf("racing"))))
        assertEquals(source(setOf("racing")), result.source)
        assertEquals(setOf(28), result.sourceIds)
        assertEquals(1, result.mappingVersion)
    }

    @Test fun `IDs mapping to one genre collapse to it`() {
        val result = accepted(admit(complete(setOf(28, 2871, 2884), setOf("racing"))))
        assertEquals(setOf("racing"), result.source.genreIds)
        assertEquals(listOf(28, 2871, 2884), result.sourceIds.toList())
    }

    @Test fun `an explicit empty user choice still wins over admitted genres`() {
        val admitted = accepted(admit(complete(setOf(28), setOf("racing")))).source
        val user = UserGenres(game, GenreWords.VERSION, emptyList(), 9, 9_000)
        assertEquals(Resolution.Resolved(game, emptySet(), Provenance.User(9, 9_000)),
            GenreProvenance.resolve(game, user, listOf(admitted), listOf(current())))
        assertEquals(Resolution.Resolved(game, setOf("racing"), Provenance.Source("screenscraper", 3, 2, 4_000)),
            GenreProvenance.resolve(game, null, listOf(admitted), listOf(current())))
    }

    // Unmapped IDs withhold the whole observation.

    @Test fun `an unknown ID withholds the observation`() {
        assertEquals(unavailable(Refusal.Unmapped), admit(complete(setOf(99_999), emptySet(), setOf(99_999))))
    }

    @Test fun `one unmapped ID among mapped ones withholds all of them`() {
        assertEquals(unavailable(Refusal.Unmapped), admit(complete(setOf(28, 99_999), setOf("racing"), setOf(99_999))))
    }

    @Test fun `a deliberately unmapped ID withholds the observation`() {
        assertEquals(unavailable(Refusal.Unmapped), admit(complete(setOf(39), emptySet(), setOf(39))))
        assertEquals(unavailable(Refusal.Unmapped), admit(complete(setOf(28, 2648), setOf("racing"), setOf(2648))))
    }

    // Source scope.

    @Test fun `a disabled source is ignored without reading the observation`() {
        val sources = Counted(listOf(28))
        val canonical = Counted(listOf("racing"))
        val unmapped = Counted(emptyList<Int>())
        val body = Observation.Complete(1, 1, sources, canonical, unmapped)
        assertEquals(Admission.Ignored(Ignore.Disabled), admit(body, authorization = null))
        assertEquals(listOf(0, 0, 0), listOf(sources.iterators, canonical.iterators, unmapped.iterators))
    }

    @Test fun `another provider's authorization is ignored`() {
        val sources = Counted(listOf(28))
        val body = Observation.Complete(1, 1, sources, setOf("racing"), emptySet())
        assertEquals(Admission.Ignored(Ignore.WrongSource), admit(body, authorization = current("thegamesdb")))
        assertEquals(0, sources.iterators)
    }

    @Test fun `an older authorization epoch is stale`() {
        assertEquals(Admission.Ignored(Ignore.StaleEpoch),
            admit(complete(setOf(28), setOf("racing")), stamp(epoch = 5), current(epoch = 4)))
    }

    @Test fun `a newer authorization epoch is stale`() {
        assertEquals(Admission.Ignored(Ignore.StaleEpoch),
            admit(complete(setOf(28), setOf("racing")), stamp(epoch = 5), current(epoch = 6)))
    }

    // Stamp and authorization validation.

    @Test fun `a malformed requested game ID is refused`() {
        for (bad in listOf("", "not-a-uuid", game.uppercase())) {
            assertEquals(bad, unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidGame),
                admit(complete(setOf(28), setOf("racing")), expected = bad))
        }
    }

    @Test fun `a malformed stamp game ID is refused`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidGame),
            admit(complete(setOf(28), setOf("racing")), stamp(gameId = "3f2b8c1e")))
    }

    @Test fun `a stamp for another game is refused`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.WrongGame),
            admit(complete(setOf(28), setOf("racing")), stamp(gameId = other)))
    }

    @Test fun `a zero stamp epoch is refused`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidEpoch),
            admit(complete(setOf(28), setOf("racing")), stamp(epoch = 0), current(epoch = 0)))
    }

    @Test fun `a zero current authorization epoch is refused`() {
        assertEquals(unavailable(Refusal.InvalidAuthorization, GenreProvenance.Reason.InvalidEpoch),
            admit(complete(setOf(28), setOf("racing")), authorization = current(epoch = 0)))
    }

    @Test fun `a zero revision is refused`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidRevision),
            admit(complete(setOf(28), setOf("racing")), stamp(revision = 0)))
    }

    @Test fun `a negative time is refused`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidTime),
            admit(complete(setOf(28), setOf("racing")), stamp(at = -1)))
    }

    @Test fun `a malformed current source ID is refused`() {
        for (bad in listOf("Screen Scraper", "", "screenscraper/", "-screenscraper")) {
            assertEquals(bad, unavailable(Refusal.InvalidAuthorization, GenreProvenance.Reason.InvalidSource),
                admit(complete(setOf(28), setOf("racing")), authorization = current(bad)))
        }
    }

    // Versions.

    @Test fun `an older mapping version is refused`() {
        assertEquals(unavailable(Refusal.MappingVersion), admit(complete(setOf(28), setOf("racing"), mapping = 0)))
    }

    @Test fun `a future mapping version is refused`() {
        assertEquals(unavailable(Refusal.MappingVersion), admit(complete(setOf(28), setOf("racing"), mapping = 2)))
    }

    @Test fun `a different catalog version is refused`() {
        assertEquals(unavailable(Refusal.CatalogVersion), admit(complete(setOf(28), setOf("racing"), catalog = 2)))
        assertEquals(unavailable(Refusal.CatalogVersion), admit(complete(setOf(28), setOf("racing"), catalog = 0)))
    }

    // Consistency with the reviewed table.

    @Test fun `an extra canonical genre is refused as inconsistent`() {
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(28), setOf("puzzle", "racing"))))
    }

    @Test fun `canonical genres that do not match the source IDs are refused`() {
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(28), setOf("puzzle"))))
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(28, 26), setOf("racing"))))
    }

    @Test fun `unmapped IDs that do not match the source IDs are refused`() {
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(28), setOf("racing"), setOf(99_999))))
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(28, 99_999), setOf("racing"))))
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(setOf(39), emptySet())))
    }

    @Test fun `a rejected observation is unavailable, never empty or absent`() {
        for (reason in ScreenScraperGenreMap.Reason.entries) {
            val result = admit(Observation.Rejected(reason))
            assertEquals(unavailable(Refusal.Rejected, mapping = reason), result)
            assertNotEquals(Admission.Ignored(Ignore.Absent), result)
        }
    }

    // Snapshots.

    @Test fun `accepted sets cannot be changed`() {
        val result = accepted(admit(complete(setOf(28, 26), setOf("puzzle", "racing"))))
        for (change in listOf<() -> Unit>({ (result.source.genreIds as MutableCollection<String>).add("action") },
            { (result.sourceIds as MutableSet<Int>).add(1) }, { (result.sourceIds as MutableSet<Int>).clear() })) {
            assertTrue(runCatching(change).exceptionOrNull() is UnsupportedOperationException)
        }
        assertEquals(setOf("puzzle", "racing"), result.source.genreIds)
        assertEquals(setOf(26, 28), result.sourceIds)
    }

    @Test fun `changing the inputs afterwards changes nothing accepted`() {
        val sources = hashSetOf(28)
        val canonical = hashSetOf("racing")
        val result = accepted(admit(complete(sources, canonical)))
        sources += 26
        canonical += "puzzle"
        assertEquals(setOf("racing"), result.source.genreIds)
        assertEquals(setOf(28), result.sourceIds)
    }

    // Bounds.

    @Test fun `sixty-five source IDs reported as one are refused within bounds`() {
        val sources = Counted((1..65).toList(), reported = 1)
        assertEquals(unavailable(Refusal.InvalidSourceIds, mapping = ScreenScraperGenreMap.Reason.TooManyEntries),
            admit(Observation.Complete(1, 1, sources, emptySet(), emptySet())))
        assertTrue("${sources.visits}", sources.visits <= ScreenScraperGenreMap.MAX_ENTRIES + 1)
    }

    @Test fun `one more canonical genre than the catalog, reported as one, is refused within bounds`() {
        val ids = GenreWords.IDS.sorted()
        val canonical = Counted(ids + ids.first(), reported = 1)
        assertEquals(unavailable(Refusal.InvalidCanonicalIds, GenreProvenance.Reason.TooManyGenres),
            admit(Observation.Complete(1, 1, setOf(28), canonical, emptySet())))
        assertTrue("${canonical.visits}", canonical.visits <= GenreWords.IDS.size + 1)
    }

    @Test fun `sixty-five unmapped IDs reported as one are refused within bounds`() {
        val unmapped = Counted((100_001..100_065).toList(), reported = 1)
        assertEquals(unavailable(Refusal.InvalidUnmappedIds, mapping = ScreenScraperGenreMap.Reason.TooManyEntries),
            admit(Observation.Complete(1, 1, setOf(28), setOf("racing"), unmapped)))
        assertTrue("${unmapped.visits}", unmapped.visits <= ScreenScraperGenreMap.MAX_ENTRIES + 1)
    }

    @Test fun `exactly sixty-four mapped IDs are accepted`() {
        assertEquals(64, sixtyFour.size)
        val result = accepted(admit(complete(sixtyFour.keys, sixtyFour.values.toSet())))
        assertEquals(sixtyFour.values.toSortedSet().toList(), result.source.genreIds.toList())
        assertEquals(sixtyFour.keys.sorted(), result.sourceIds.toList())
    }

    @Test fun `a source ID below one is refused`() {
        for (bad in listOf(0, -1, Int.MIN_VALUE)) {
            val expected = unavailable(Refusal.InvalidSourceIds, mapping = ScreenScraperGenreMap.Reason.InvalidId)
            assertEquals("$bad", expected, admit(complete(setOf(28, bad), setOf("racing"))))
        }
    }

    @Test fun `an unmapped ID below one is refused`() {
        assertEquals(unavailable(Refusal.InvalidUnmappedIds, mapping = ScreenScraperGenreMap.Reason.InvalidId),
            admit(complete(setOf(28), setOf("racing"), setOf(-1))))
        assertEquals(unavailable(Refusal.InvalidUnmappedIds, mapping = ScreenScraperGenreMap.Reason.InvalidId),
            admit(complete(setOf(28), setOf("racing"), setOf(0))))
    }

    @Test fun `numeric IDs offered twice count once`() {
        val sources = Counted(listOf(28, 7, 28, 7, 2871))
        val result = accepted(admit(Observation.Complete(1, 1, sources, setOf("platform", "racing"), emptySet())))
        assertEquals(listOf(7, 28, 2871), result.sourceIds.toList())
        assertEquals(setOf("platform", "racing"), result.source.genreIds)
        val unmapped = Counted(listOf(99_999, 99_999))
        assertEquals(unavailable(Refusal.Unmapped),
            admit(Observation.Complete(1, 1, setOf(28, 99_999), setOf("racing"), unmapped)))
    }

    // Determinism, isolation and exact fields.

    @Test fun `the largest epoch, revision and time are kept exactly`() {
        val top = stamp(epoch = Long.MAX_VALUE, revision = Long.MAX_VALUE, at = Long.MAX_VALUE)
        val result = accepted(admit(complete(setOf(28), setOf("racing")), top, current(epoch = Long.MAX_VALUE)))
        assertEquals(source(setOf("racing"), top), result.source)
    }

    @Test fun `sixteen identical calls give identical answers`() {
        val cases = listOf(complete(setOf(28, 7), setOf("platform", "racing")),
            complete(setOf(39), emptySet(), setOf(39)), Observation.Absent, complete(setOf(28), setOf("puzzle")))
        val first = cases.map { admit(it) }
        repeat(16) { round -> assertEquals("round $round", first, cases.map { admit(it) }) }
    }

    @Test fun `inputs and the authorization are left as they were`() {
        val sources = hashSetOf(28, 26)
        val canonical = hashSetOf("racing", "puzzle")
        val unmapped = hashSetOf<Int>()
        val stamp = stamp()
        val authorization = current()
        accepted(admit(complete(sources, canonical, unmapped), stamp, authorization))
        assertEquals(setOf(26, 28), sources)
        assertEquals(setOf("puzzle", "racing"), canonical)
        assertTrue(unmapped.isEmpty())
        assertEquals(stamp(), stamp)
        assertEquals(current(), authorization)
    }

    @Test fun `the fixed source, stamp and versions are kept exactly`() {
        val exact = stamp(epoch = 7, revision = 11, at = 13)
        val result = accepted(admit(complete(setOf(26), setOf("puzzle")), exact, current(epoch = 7)))
        val source = result.source
        assertEquals("screenscraper", ScreenScraperGenreAdmission.SOURCE_ID)
        assertEquals("screenscraper", source.sourceId)
        assertEquals(listOf<Any>(7L, game, GenreWords.VERSION, 11L, 13L),
            listOf(source.epoch, source.gameId, source.catalogVersion, source.revision, source.atMillis))
        assertEquals(ScreenScraperGenreMap.VERSION, result.mappingVersion)
    }

    @Test fun `canonical genres without any source ID are refused`() {
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(emptySet(), setOf("racing"))))
        assertEquals(unavailable(Refusal.Inconsistent), admit(complete(emptySet(), emptySet(), setOf(99_999))))
    }

    @Test fun `wrong versions are refused before any set is read`() {
        for ((mapping, catalog) in listOf(0 to 1, 2 to 1, 1 to 0, 1 to 2)) {
            val sources = Counted(listOf(28))
            val canonical = Counted(listOf("racing"))
            val unmapped = Counted(emptyList<Int>())
            val result = admit(Observation.Complete(mapping, catalog, sources, canonical, unmapped))
            assertTrue("$result", result is Admission.Unavailable)
            assertEquals(listOf(0, 0, 0), listOf(sources.iterators, canonical.iterators, unmapped.iterators))
        }
    }

    @Test fun `a fatal error while reading escapes as itself`() {
        val planted = PlantedFault()
        assertSame(planted, runCatching {
            admit(Observation.Complete(1, 1, Faulting(28, planted), setOf("racing"), emptySet()))
        }.exceptionOrNull())
        assertSame(planted, runCatching {
            admit(Observation.Complete(1, 1, setOf(28), setOf("racing"), Faulting(99_999, planted)))
        }.exceptionOrNull())
    }

    @Test fun `absence never hides a malformed stamp`() {
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.WrongGame),
            admit(Observation.Absent, stamp(gameId = other)))
        assertEquals(unavailable(Refusal.InvalidStamp, GenreProvenance.Reason.InvalidRevision),
            admit(Observation.Absent, stamp(revision = 0), authorization = null))
    }

    @Test fun `a canonical genre offered twice is refused`() {
        val canonical = Counted(listOf("racing", "racing"))
        assertEquals(unavailable(Refusal.InvalidCanonicalIds, GenreProvenance.Reason.DuplicateGenre),
            admit(Observation.Complete(1, 1, setOf(28), canonical, emptySet())))
        assertEquals(unavailable(Refusal.InvalidCanonicalIds, GenreProvenance.Reason.UnknownGenre),
            admit(complete(setOf(28), setOf("Racing"))))
    }

    @Test fun `absence never hides a malformed current authorization`() {
        assertEquals(unavailable(Refusal.InvalidAuthorization, GenreProvenance.Reason.InvalidEpoch),
            admit(Observation.Absent, authorization = current(epoch = -1)))
        assertEquals(unavailable(Refusal.InvalidAuthorization, GenreProvenance.Reason.InvalidSource),
            admit(Observation.Absent, authorization = current("Screen Scraper")))
    }

    @Test fun `the admission API reaches nothing beyond its inputs`() {
        val methods = ScreenScraperGenreAdmission::class.java.declaredMethods
            .filter { !it.isSynthetic && Modifier.isPublic(it.modifiers) }
        assertEquals(listOf("admit"), methods.map { it.name })
        assertEquals(listOf(String::class.java, Stamp::class.java, Observation::class.java,
            SourceAuthorization::class.java), methods.single().parameterTypes.toList())
        assertEquals(Admission::class.java, methods.single().returnType)
        val fields = ScreenScraperGenreAdmission::class.java.declaredFields.filter { !it.isSynthetic }
        assertTrue("$fields", fields.all { it.name == "INSTANCE" || it.name == "SOURCE_ID" })
        assertEquals(listOf("atMillis", "epoch", "gameId", "revision"),
            Stamp::class.java.declaredFields.filter { !it.isSynthetic }.map { it.name }.sorted())
    }

    @Test fun `admitted genres feed the shared matcher and coverage, and the user's choice still wins`() {
        val admitted = accepted(admit(complete(setOf(28), setOf("racing")))).source
        val bySource =
            shaped<Resolution.Resolved>(GenreProvenance.resolve(game, null, listOf(admitted), listOf(current())))
        val games = listOf(SearchGame(game, "Sunset Karts", "super-nintendo", bySource.genreIds),
            SearchGame(other, "Deep Orbit", "super-nintendo"))
        val racing = SearchInterpreter.parse("racing games", games.map { it.title })
        assertEquals(listOf(game), SearchMatcher.all(racing, games).map { it.game.gameId })
        assertEquals(Coverage.Counted(eligible = 2, missing = 1), GenreSearchCoverage.of(racing, games))
        val user = UserGenres(game, GenreWords.VERSION, listOf("puzzle"), 9, 9_000)
        val byUser =
            shaped<Resolution.Resolved>(GenreProvenance.resolve(game, user, listOf(admitted), listOf(current())))
        assertEquals(Provenance.User(9, 9_000), byUser.provenance)
        val chosen = listOf(SearchGame(game, "Sunset Karts", "super-nintendo", byUser.genreIds),
            SearchGame(other, "Deep Orbit", "super-nintendo"))
        val titles = chosen.map { it.title }
        assertTrue(SearchMatcher.all(SearchInterpreter.parse("racing games", titles), chosen).isEmpty())
        assertEquals(listOf(game),
            SearchMatcher.all(SearchInterpreter.parse("puzzle games", titles), chosen).map { it.game.gameId })
    }
}
