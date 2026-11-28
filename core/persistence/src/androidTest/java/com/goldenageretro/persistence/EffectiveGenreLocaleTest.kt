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
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline452 Task3 native (INV-47/157/164–166/332): actual effective Library input (436) under tr-TR/az-AZ and the
 * other tested process defaults, through the unchanged shared interpreter and matcher. Observations come only from the
 * public source/user writers on the existing published synthetic library; the effective input is read under each
 * default. Expected game sets are fixed by which fixture game received which write, never derived from effective
 * output. Process-default environment tests only: no system setting, translation, microphone or live OS-locale claim.
 * Run serially; every Locale category is restored in finally.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreLocaleTest {
    private fun library(extra: Int, test: suspend (LibraryScanFixture, LibraryBrowseCatalog) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = extra
            fixture.roots(1)
            publishLibrary(fixture)
            val catalog = LibraryBrowseCatalog.forTesting(fixture.store, "en-US")
            try { test(fixture, catalog) } finally { catalog.close() }
        }
    }

    private suspend fun inLocales(tags: List<String>, check: suspend (String) -> Unit) {
        val original = Locale.getDefault()
        val display = Locale.getDefault(Locale.Category.DISPLAY)
        val format = Locale.getDefault(Locale.Category.FORMAT)
        try {
            for (tag in tags) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                if (tag == "tr-TR" || tag == "az-AZ") {
                    assertEquals("dotless casing precondition under $tag", "fıghtıng", "FIGHTING".lowercase(Locale.getDefault()))
                }
                check(tag)
            }
        } finally {
            Locale.setDefault(original)
            Locale.setDefault(Locale.Category.DISPLAY, display)
            Locale.setDefault(Locale.Category.FORMAT, format)
        }
        assertEquals("default restored", original, Locale.getDefault())
    }

    /** The actual effective input read now, as searchable games; [hidden] marks caller-hidden entries. */
    private suspend fun searchable(catalog: LibraryBrowseCatalog, selected: LibrarySearchRead.Ready<LibraryGamePreview>,
        hidden: Set<UUID> = emptySet()): List<SearchGame> {
        val ready = flowShaped<LibraryEffectiveGenreSearchRead.Ready>(LibraryEffectiveGenreSearchInput.complete(catalog,
            checkNotNull(catalog.effectiveGenreStamp()), selected))
        return ready.scoped.games.map { game ->
            SearchGame(game.gameId.toString(), game.title.orEmpty(), game.platformId.orEmpty(),
                ready.genres.getValue(game.gameId), hidden = game.gameId in hidden)
        }
    }

    private fun matches(text: String, games: List<SearchGame>, includeHidden: Boolean = false): List<String> =
        SearchMatcher.all(SearchInterpreter.parse(text, games.map { it.title }), games, includeHidden).map { it.game.gameId }

    @Test fun uppercaseFightingUnderTurkishMatchesOnlyTheEffectiveFightingGame() = library(extra = 3) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue("fixture prerequisite: three games", selected.games.size >= 3)
        val (fighter, racer, unknown) = selected.games
        effectiveEnable(f.store)
        effectiveSource(f.store, racer.flow(), setOf(2884))
        effectiveUser(f.store, fighter.flow(), listOf("fighting"))
        val expected = listOf(fighter.gameId.toString())
        inLocales(listOf("tr-TR")) { tag ->
            val games = searchable(catalog, selected)
            assertEquals(tag, SearchQuery(SearchIntent.Find, "", emptySet(), setOf("fighting"), "fighting games"),
                SearchInterpreter.parse("FIGHTING GAMES", games.map { it.title }))
            assertEquals(tag, expected, matches("FIGHTING GAMES", games))
            assertTrue("unknown genre stays excluded", unknown.gameId.toString() !in matches("FIGHTING GAMES", games))
        }
    }

    @Test fun racingParentChildAndPrecedenceAreExactUnderTurkishAndAzerbaijani() = library(extra = 6) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue("fixture prerequisite: six games", selected.games.size >= 6)
        val (source, child, overridden, emptied, unknown, completeEmpty) = selected.games.take(6).let {
            Six(it[0], it[1], it[2], it[3], it[4], it[5]) }
        effectiveEnable(f.store)
        effectiveSource(f.store, source.flow(), setOf(2884))
        effectiveSource(f.store, overridden.flow(), setOf(2884))
        effectiveSource(f.store, emptied.flow(), setOf(2884))
        effectiveSource(f.store, completeEmpty.flow(), emptySet())
        effectiveUser(f.store, child.flow(), listOf("kart-racing"))
        effectiveUser(f.store, overridden.flow(), listOf("puzzle"))
        effectiveUser(f.store, emptied.flow(), emptyList())
        // Fixed by the writes above: source racing and the user kart-racing child only.
        val racing = setOf(source.gameId.toString(), child.gameId.toString())
        val excluded = setOf(overridden, emptied, unknown, completeEmpty).map { it.gameId.toString() }.toSet()
        assertTrue("no game assigned to the platform used for narrowing",
            selected.games.none { it.platformId == "gamecube" })
        inLocales(listOf("tr-TR", "az-AZ")) { tag ->
            val games = searchable(catalog, selected)
            val found = matches("RACING GAMES", games)
            assertEquals(tag, racing, found.toSet())
            assertEquals("$tag no duplicates", racing.size, found.size)
            assertTrue(tag, excluded.none { it in found })
            assertEquals(tag, listOf(child.gameId.toString()), matches("KART RACING GAMES", games))
            assertEquals("$tag platform narrowing", emptyList<String>(), matches("RACING GAMES ON GAMECUBE", games))
            val hiddenSource = searchable(catalog, selected, hidden = setOf(source.gameId))
            assertEquals("$tag hidden excluded", listOf(child.gameId.toString()), matches("RACING GAMES", hiddenSource))
            assertEquals("$tag hidden included on request", racing,
                matches("RACING GAMES", hiddenSource, includeHidden = true).toSet())
        }
    }

    @Test fun typedAndHeardWordsEachEqualTheLiteralOracleInEveryTestedDefault() = library(extra = 4) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue("fixture prerequisite: four games", selected.games.size >= 4)
        val (racing, overridden, emptied, unknown) = selected.games
        effectiveEnable(f.store)
        for (game in listOf(racing, overridden, emptied)) effectiveSource(f.store, game.flow(), setOf(2884))
        effectiveUser(f.store, overridden.flow(), listOf("puzzle"))
        effectiveUser(f.store, emptied.flow(), emptyList())
        val expected = listOf(racing.gameId.toString())
        val oracle = SearchQuery(SearchIntent.Find, "", emptySet(), setOf("racing"), "racing games")
        inLocales(listOf("en-US", "tr-TR", "az-AZ", "de-DE", "ja-JP")) { tag ->
            val games = searchable(catalog, selected)
            val titles = games.map { it.title }
            val typed = SearchInterpreter.parse("RACING GAMES", titles)
            val heard = SearchInterpreter.parse(typed.heard, titles)
            assertEquals("$tag typed", oracle, typed)
            assertEquals("$tag heard", oracle, heard)
            assertEquals("$tag typed matches", expected, SearchMatcher.all(typed, games).map { it.game.gameId })
            assertEquals("$tag heard matches", expected, SearchMatcher.all(heard, games).map { it.game.gameId })
            // The no-source/empty-user negatives are proved by the fixed one-game expectation above, not by output.
            assertEquals("$tag unknown stays unknown, not a genre", emptySet<String>(),
                games.single { it.gameId == unknown.gameId.toString() }.genreIds)
        }
    }

    private data class Six(val a: LibraryGamePreview, val b: LibraryGamePreview, val c: LibraryGamePreview,
        val d: LibraryGamePreview, val e: LibraryGamePreview, val f: LibraryGamePreview)
}
