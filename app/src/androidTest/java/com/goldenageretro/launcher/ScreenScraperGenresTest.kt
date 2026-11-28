/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ScrapedFile
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScreenScraperGenres
import com.goldenageretro.persistence.ScreenScraperGenreMap.Observation
import com.goldenageretro.persistence.ScreenScraperGenreMap.Reason
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ScreenScraper's `genres` in a game answer, read by Android's own JSON (baseline 122; INV-09/47/48/89/90/152/166/332):
 * absent, a complete list and a refused one stay distinct; only each entry's numeric `id` counts, through the shipped
 * reviewed map, and its names, short name, parent and main flag are ignored and never kept; any malformed entry refuses
 * the whole list; ScrapedGame carries the observation without changing anything else it reads. Synthetic JSON only.
 */
@RunWith(AndroidJUnit4::class)
class ScreenScraperGenresTest {
    /** A game answer with [genres] as its raw JSON, or without the property when null. */
    private fun read(genres: String?) =
        ScreenScraperGenres.read(JSONObject(if (genres == null) "{}" else """{"genres":$genres}"""))

    /** One genre entry as ScreenScraper sends it, with [id] as raw JSON. */
    private fun entry(id: String, name: String = "Synthetic genre", parent: String = "0") =
        """{"id":$id,"nomcourt":"short","noms":[{"langue":"en","text":"$name"},{"langue":"fr","text":"$name fr"}],""" +
            """"parentid":"$parent","principale":"1"}"""
    private fun quoted(id: String) = "\"$id\""
    private fun list(vararg entries: String) = entries.joinToString(",", "[", "]")
    private fun complete(sources: Set<Int>, canonical: Set<String>, unknown: Set<Int>) =
        Observation.Complete(1, 1, sources.toSortedSet(), canonical.toSortedSet(), unknown.toSortedSet())
    private val malformed = Observation.Rejected(Reason.MalformedPayload)
    private val invalid = Observation.Rejected(Reason.InvalidId)

    /**
     * A finite parsed list whose length changes after it is first asked (baseline 122 C1): [first], then [later].
     * Entries below [present] are synthetic genre objects with IDs 10 001 upward; the rest are missing. It counts each
     * entry handed out. No thread or timing: the change is fixed by the number of length calls.
     */
    private class ChangingList(private val first: Int, private val later: Int, private val present: Int) :
        org.json.JSONArray() {
        private var lengths = 0
        var visits = 0
            private set
        override fun length(): Int = if (lengths++ == 0) first else later
        override fun opt(index: Int): Any? {
            visits++
            return if (index in 0 until present) JSONObject().put("id", "${10_001 + index}") else null
        }
    }
    private fun read(genres: org.json.JSONArray) = ScreenScraperGenres.read(JSONObject().put("genres", genres))

    @Test fun anAnswerWithoutGenresIsAbsent() {
        assertEquals(Observation.Absent, read(null))
    }

    @Test fun anEmptyGenreListIsCompleteAndEmpty() {
        assertEquals(complete(emptySet(), emptySet(), emptySet()), read("[]"))
    }

    @Test fun aNullGenreListIsRefused() {
        assertEquals(malformed, read("null"))
    }

    @Test fun genresThatAreNotAListAreRefused() {
        for (wrong in listOf(entry(quoted("7")), quoted("7"), "7", "true", "{}")) {
            assertEquals(wrong, malformed, read(wrong))
        }
    }

    @Test fun aStringIdIsRead() {
        assertEquals(complete(setOf(7), setOf("platform"), emptySet()), read(list(entry(quoted("7")))))
    }

    @Test fun aNumericIdIsReadTheSameWay() {
        assertEquals(complete(setOf(7), setOf("platform"), emptySet()), read(list(entry("7"))))
        assertEquals(read(list(entry(quoted("2913")))), read(list(entry("2913"))))
    }

    @Test fun aChangedOrTranslatedNameChangesNothingAndIsNeverKept() {
        val results = listOf("Role Playing Game", "Jeu de rôle", "Shooter", "ロールプレイング").map { name ->
            read(list(entry(quoted("8"), name = name)))
        }
        for (result in results) assertEquals(complete(setOf(8), setOf("role-playing"), emptySet()), result)
        assertFalse(results.joinToString().contains("Jeu de rôle"))
        assertFalse(results.joinToString().contains("short"))
    }

    @Test fun aParentClaimGrantsNoGenre() {
        assertEquals("an unknown ID never inherits its claimed parent",
            complete(setOf(5_000), emptySet(), setOf(5_000)),
            read(list(entry(quoted("5000"), name = "Role Playing Game", parent = "8"))))
        assertEquals("a known ID keeps only its own row", complete(setOf(2913), setOf("golf"), emptySet()),
            read(list(entry(quoted("2913"), name = "Shooter", parent = "2646"))))
    }

    @Test fun anUnknownIdIsKeptUnmapped() {
        assertEquals(complete(setOf(99_999), emptySet(), setOf(99_999)), read(list(entry(quoted("99999")))))
    }

    @Test fun aRepeatedIdIsOneGenre() {
        assertEquals(complete(setOf(8), setOf("role-playing"), emptySet()),
            read(list(entry(quoted("8"), name = "RPG"), entry("8", name = "Jeu de rôle"), entry(quoted("8")))))
    }

    @Test fun severalGenresAreAllRead() {
        assertEquals(complete(setOf(8, 2913, 28585, 7_777), setOf("golf", "music", "role-playing"), setOf(7_777)),
            read(list(entry(quoted("28585")), entry("8"), entry(quoted("7777")), entry(quoted("2913")))))
    }

    @Test fun anEntryThatIsNotAnObjectRefusesTheList() {
        for (wrong in listOf(quoted("7"), "7", "null", "[]", "true")) {
            assertEquals(wrong, malformed, read(list(entry(quoted("8")), wrong)))
        }
    }

    @Test fun anEntryWithoutAnIdRefusesTheList() {
        assertEquals(malformed, read(list("""{"nomcourt":"short","parentid":"8"}""")))
        assertEquals(malformed, read(list(entry("null"))))
    }

    @Test fun aBooleanIdIsRefused() {
        assertEquals(malformed, read(list(entry("true"))))
        assertEquals(malformed, read(list(entry("false"))))
    }

    @Test fun aFractionalIdIsRefused() {
        assertEquals(malformed, read(list(entry("7.5"))))
        assertEquals("a whole number written as a fraction is not an ID", malformed, read(list(entry("7.0"))))
        assertEquals(invalid, read(list(entry(quoted("7.0")))))
        assertEquals(invalid, read(list(entry(quoted("1e3")))))
    }

    @Test fun anIdBeyondTheLargestIntegerIsRefused() {
        assertEquals(invalid, read(list(entry("2147483648"))))
        assertEquals(invalid, read(list(entry(quoted("2147483648")))))
        assertEquals(complete(setOf(Int.MAX_VALUE), emptySet(), setOf(Int.MAX_VALUE)),
            read(list(entry(quoted("2147483647")))))
    }

    @Test fun anIdLongerThanTenDigitsIsRefused() {
        assertEquals(invalid, read(list(entry(quoted("12345678901")))))
        assertEquals(invalid, read(list(entry(quoted("9".repeat(400))))))
    }

    @Test fun zeroAndNegativeIdsAreRefused() {
        for (id in listOf("0", "-3", quoted("0"), quoted("-3"))) assertEquals(id, invalid, read(list(entry(id))))
    }

    @Test fun signedSpacedPaddedOrNonAsciiIdsAreRefused() {
        for (id in listOf("+7", " 7", "7 ", "07", "", "٧", "7a", "0x7")) {
            assertEquals("'$id'", invalid, read(list(entry(quoted(id)))))
        }
    }

    @Test fun sixtyFourEntriesAreRead() {
        val ids = (1..64).map { 10_000 + it }
        assertEquals(complete(ids.toSet(), emptySet(), ids.toSet()),
            read(list(*ids.map { entry(quoted("$it")) }.toTypedArray())))
        val growing = ChangingList(first = 64, later = 1_000, present = 1_000)
        assertEquals("the length first given is the one read", complete(ids.toSet(), emptySet(), ids.toSet()),
            read(growing))
        assertTrue("at most sixty four entries are taken: ${growing.visits}", growing.visits <= 64)
    }

    @Test fun sixtyFiveEntriesAreRefused() {
        val ids = (1..65).map { 10_000 + it }
        assertEquals(Observation.Rejected(Reason.TooManyEntries),
            read(list(*ids.map { entry(quoted("$it")) }.toTypedArray())))
    }

    @Test fun oneMalformedEntryRefusesTheWholeListNeverItsValidPart() {
        assertEquals(malformed, read(list(entry(quoted("8")), entry(quoted("2913")), entry("true"))))
        assertEquals(invalid, read(list(entry(quoted("8")), entry(quoted("2913")), entry(quoted("-1")))))
        assertEquals(malformed, read(list(entry(quoted("8")), "{}", entry(quoted("2913")))))
        assertEquals("a list that loses its entries is refused, never its first one alone", malformed,
            read(ChangingList(first = 64, later = 1, present = 1)))
    }

    /** A synthetic game answer with every field ScrapedGame reads, and [genres] as raw JSON when given. */
    private fun game(genres: String?) = JSONObject("""{"id":"424242","noms":[{"region":"jp","text":"Synthetic JP"},""" +
        """{"region":"us","text":"Synthetic Quest"}],"synopsis":[{"langue":"fr","text":"Texte"},""" +
        """{"langue":"en","text":"  A synthetic story. "}],"dates":[{"region":"us","text":"1994-05-01"}],""" +
        """"editeur":{"id":"1","text":"Synthetic Soft"},"medias":[""" +
        """{"type":"box-2D","region":"jp","url":"https://neoclone.screenscraper.fr/box-jp","size":"10",""" +
        """"format":"png"},{"type":"box-2D","region":"us","url":"https://neoclone.screenscraper.fr/box-us",""" +
        """"size":"20","format":"png"},""" +
        """{"type":"ss","region":"wor","url":"https://neoclone.screenscraper.fr/ss","size":"","format":""}]""" +
        (if (genres == null) "" else ""","genres":$genres""") + "}")

    private fun assertOldFields(scraped: ScrapedGame) {
        assertEquals("424242", scraped.id)
        assertEquals("Synthetic Quest", scraped.title)
        assertEquals("A synthetic story.", scraped.description)
        assertEquals("1994", scraped.year)
        assertEquals("Synthetic Soft", scraped.publisher)
        assertEquals(mapOf(MediaKind.BOX to ScrapedFile("https://neoclone.screenscraper.fr/box-us", 20, "png"),
            MediaKind.SCREENSHOT to ScrapedFile("https://neoclone.screenscraper.fr/ss", null, null)), scraped.media)
    }

    @Test fun aScrapedGameCarriesItsGenreObservation() {
        val scraped = ScrapedGame.read(game(list(entry(quoted("8")), entry("2913"), entry(quoted("39")))))
        assertEquals(complete(setOf(8, 39, 2913), setOf("golf", "role-playing"), setOf(39)), scraped.genres)
        assertOldFields(scraped)
    }

    @Test fun aScrapedGameKeepsEverythingElseWhenGenresAreAbsentOrRefused() {
        val absent = ScrapedGame.read(game(null))
        assertEquals(Observation.Absent, absent.genres)
        assertOldFields(absent)
        val refused = ScrapedGame.read(game(list(entry(quoted("8")), entry("true"))))
        assertEquals(malformed, refused.genres)
        assertOldFields(refused)
        assertEquals("only the genre observation differs", absent, refused.copy(genres = Observation.Absent))
        assertEquals("an old six-field construction still means no genre observation", Observation.Absent,
            ScrapedGame(null, "Synthetic", null, null, null, emptyMap()).genres)
    }
}
