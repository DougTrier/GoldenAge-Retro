/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Baseline452 Task3 (INV-164/165/166): the shipped English genre words and canonical IDs interpret identically under
 * en-US, tr-TR, az-AZ, de-DE and ja-JP process defaults. These are environment tests of the unchanged parser, not
 * translations. Every expected query, ID and order is a literal fixed from the accepted SearchTest corpus and
 * GENRE-CONTRACT words; none is computed by the code under test. Turkish and Azerbaijani lowercase "I" to dotless
 * "ı", so a default-locale casing regression must turn these red. Defaults are always restored in finally.
 */
class GenreLocaleStabilityTest {
    private val locales = listOf("en-US", "tr-TR", "az-AZ", "de-DE", "ja-JP")

    /** The accepted SearchTest fictional library, copied literally. */
    private val library = listOf(
        SearchGame("g01", "Cloud Harbor Dash", "super-nintendo", setOf("racing")),
        SearchGame("g02", "Cloud Harbor Dash Turbo", "arcade", setOf("racing")),
        SearchGame("g03", "Cloud Harbor Rally (USA)", "gameboy-color", setOf("racing")),
        SearchGame("g04", "Cloud Harbor Dash DX", "gameboy", setOf("racing")),
        SearchGame("g05", "Harbor Lights", "super-nintendo", setOf("puzzle")),
        SearchGame("g06", "Night Market Racer", "super-nintendo", setOf("racing")),
        SearchGame("g07", "Neon Tunnel Rush", "super-nintendo", setOf("kart-racing")),
        SearchGame("g08", "Sunset Karts", "super-nintendo", setOf("kart-racing")),
        SearchGame("g09", "Iron Ring Legends", "gamecube", setOf("wrestling")),
        SearchGame("g10", "Search for the Stars", "nes", setOf("adventure")),
        SearchGame("g11", "Deep Orbit", "playstation", setOf("shooter")),
        SearchGame("g12", "Quiet Meadow", "super-nintendo"),
        SearchGame("g13", "Secret Harbor", "super-nintendo", setOf("racing"), hidden = true),
        SearchGame("g14", "Deep Orbit (Europe)", "playstation", setOf("shooter")),
        SearchGame("g15", "Turbo Racer Classic", "super-nintendo"),
    )
    private val titles = library.map { it.title }

    /** Runs [check] once under each default; every Locale category is restored afterwards, even on failure. */
    private fun inEachLocale(check: (String) -> Unit) {
        val original = Locale.getDefault()
        val display = Locale.getDefault(Locale.Category.DISPLAY)
        val format = Locale.getDefault(Locale.Category.FORMAT)
        try {
            for (tag in locales) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                check(tag)
            }
        } finally {
            Locale.setDefault(original)
            Locale.setDefault(Locale.Category.DISPLAY, display)
            Locale.setDefault(Locale.Category.FORMAT, format)
        }
        assertEquals("default restored", original, Locale.getDefault())
    }

    private fun ids(text: String) = SearchMatcher.all(SearchInterpreter.parse(text, titles), library).map { it.game.gameId }

    @Test fun theTurkishAndAzerbaijaniDefaultsReallyUseDottedAndDotlessCasing() = inEachLocale { tag ->
        val expected = if (tag == "tr-TR" || tag == "az-AZ") "fıghtıng" else "fighting"
        assertEquals("environment precondition under $tag", expected, "FIGHTING".lowercase(Locale.getDefault()))
    }

    @Test fun uppercaseFightingGamesIsFightingFindWithNoTitle() = inEachLocale { tag ->
        assertEquals(tag, SearchQuery(SearchIntent.Find, "", emptySet(), setOf("fighting"), "fighting games"),
            SearchInterpreter.parse("FIGHTING GAMES"))
    }

    @Test fun uppercasePlayRpgIsRolePlayingWithThePlayIntent() = inEachLocale { tag ->
        assertEquals(tag, SearchQuery(SearchIntent.Play, "", emptySet(), setOf("role-playing"), "play rpg"),
            SearchInterpreter.parse("PLAY RPG"))
    }

    @Test fun uppercaseShowMeKartRacingGamesIsKartRacingFind() = inEachLocale { tag ->
        assertEquals(tag, SearchQuery(SearchIntent.Find, "", emptySet(), setOf("kart-racing"),
            "show me kart racing games"), SearchInterpreter.parse("SHOW ME KART RACING GAMES"))
    }

    @Test fun uppercasePinballIsPinball() = inEachLocale { tag ->
        assertEquals(tag, SearchQuery(SearchIntent.Find, "", emptySet(), setOf("pinball"), "pinball"),
            SearchInterpreter.parse("PINBALL"))
    }

    @Test fun racingGamesOnSnesListsTheLiteralFictionalIds() = inEachLocale { tag ->
        for (text in listOf("racing games on snes", "RACING GAMES ON SNES")) {
            val query = SearchInterpreter.parse(text, titles)
            assertEquals("$tag $text", SearchIntent.Find, query.intent)
            assertEquals("$tag $text", setOf("super-nintendo"), query.platformIds)
            assertEquals("$tag $text", setOf("racing"), query.genreIds)
            // Kart racing children included; hidden g13 and genre-less g15 "Turbo Racer Classic" excluded.
            assertEquals("$tag $text", listOf("g01", "g07", "g06", "g08"), ids(text))
        }
    }

    @Test fun sportsGamesListsOnlyTheWrestlingChild() = inEachLocale { tag ->
        assertEquals(tag, listOf("g09"), ids("sports games"))
        assertEquals(tag, listOf("g09"), ids("SPORTS GAMES"))
        assertEquals(tag, listOf("g09"), ids("WRESTLING"))
    }

    @Test fun fullwidthRacingGamesIsRacing() = inEachLocale { tag ->
        val fullwidth = "ＲＡＣＩＮＧ ＧＡＭＥＳ" // ＲＡＣＩＮＧ ＧＡＭＥＳ
        assertEquals(tag, SearchQuery(SearchIntent.Find, "", emptySet(), setOf("racing"), "racing games"),
            SearchInterpreter.parse(fullwidth))
        assertEquals(tag, listOf("g01", "g02", "g03", "g04", "g06", "g07", "g08").sorted(), ids(fullwidth).sorted())
    }

    /**
     * Typed and already-heard words each equal the same independent literal oracle, so two equally wrong paths cannot
     * agree with each other and still pass.
     */
    @Test fun typedAndHeardWordsEachMatchTheLiteralOracle() = inEachLocale { tag ->
        val cases = listOf(
            Triple("Racing Games on SNES", SearchQuery(SearchIntent.Find, "", setOf("super-nintendo"), setOf("racing"),
                "racing games on snes"), listOf("g01", "g07", "g06", "g08")),
            Triple("KART RACING GAMES", SearchQuery(SearchIntent.Find, "", emptySet(), setOf("kart-racing"),
                "kart racing games"), listOf("g07", "g08")),
            Triple("Fighting Games", SearchQuery(SearchIntent.Find, "", emptySet(), setOf("fighting"),
                "fighting games"), emptyList()),
        )
        for ((typed, query, expected) in cases) {
            val fromTyped = SearchInterpreter.parse(typed, titles)
            val fromHeard = SearchInterpreter.parse(fromTyped.heard, titles)
            assertEquals("$tag typed $typed", query, fromTyped)
            assertEquals("$tag heard $typed", query, fromHeard)
            assertEquals("$tag typed $typed", expected, SearchMatcher.all(fromTyped, library).map { it.game.gameId })
            assertEquals("$tag heard $typed", expected, SearchMatcher.all(fromHeard, library).map { it.game.gameId })
        }
    }
}
