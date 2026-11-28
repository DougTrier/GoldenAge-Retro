/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Title A–Z projection a game query's alphabet sorts and jumps with (IMPLEMENTATION-BASELINE-255, 507; INV-04,
 * INV-09, INV-117, INV-124, INV-128, INV-166), through the production [LibraryMatchOrder] itself. Every game is an
 * explicit constructed input; titles are file labels as the store holds them, never a real library entry. Groups are #
 * then A to Z, each title is compared on its cleaned name, then its exact label, then its stable ID, each key on its own.
 */
class LibraryMatchOrderTest {
    private fun game(title: String?, id: UUID, favorite: Boolean = false) = LibraryGamePreview(id, "gbc", title,
        LibraryTitleSource.SOURCE_LABEL, false, favorite, false, 0L, 0L, 0L, true)

    /** IDs whose order is plain: the high half is positive, so the low half alone decides. */
    private fun id(n: Long) = UUID(0x1000L, n)

    private fun order(games: List<LibraryGamePreview>, locale: String = EN): LibraryOrderedMatches =
        runBlocking { LibraryMatchOrder.title(games, locale) }

    private fun ids(ordered: LibraryOrderedMatches) = ordered.games.map { it.gameId }
    private fun titles(ordered: LibraryOrderedMatches) = ordered.games.map { it.title }

    /** Each game's group as the projection itself reports it: the key whose first game is the nearest at or before it. */
    private fun groups(ordered: LibraryOrderedMatches): Map<UUID, String> {
        val starts = ordered.initials.associateWith { checkNotNull(ordered.first(it)) { "known group $it has a first" } }
            .entries.sortedBy { it.value }
        return ordered.games.withIndex().associate { (index, game) ->
            game.gameId to starts.last { it.value <= index }.key
        }
    }

    // 01
    @Test fun equalTitlesKeepEveryGameAndEndInTheStableIdWhateverOrderTheyArrive() {
        val a = game("Tetris.gbc", id(1)); val b = game("Tetris.gbc", id(2)); val c = game("Tetris.gbc", id(3))
        for (arrival in listOf(listOf(a, b, c), listOf(a, c, b), listOf(b, a, c), listOf(b, c, a), listOf(c, a, b),
            listOf(c, b, a))) {
            assertEquals("three equal titles are three games, last broken by the stable ID, for arrival " +
                arrival.map { it.gameId }, listOf(id(1), id(2), id(3)), ids(order(arrival)))
        }
    }

    // 02
    @Test fun theExactLabelBreaksATieBetweenEqualCleanTitlesBeforeTheId() {
        // All three clean to "Tetris"; the IDs run against the labels, so only the label can put them in this order.
        val plain = game("Tetris", id(3))
        val gb = game("Tetris.gb", id(2))
        val zip = game("Tetris.zip", id(1))
        assertEquals("equal clean titles are ordered by the exact label, then the ID", listOf("Tetris", "Tetris.gb",
            "Tetris.zip"), titles(order(listOf(zip, gb, plain))))
    }

    // 03
    @Test fun aTitleSortsBeforeEveryLongerTitleItBegins() {
        // Keys compared one at a time, never concatenated: "Mario" joined to its ID would follow "Mario 2" joined to its.
        val games = listOf(game("Mario 2", UUID.fromString("00000000-0000-4000-8000-000000000001")),
            game("Mario Party", id(7)), game("Mario", UUID.fromString("90000000-0000-4000-8000-000000000001")),
            game("Mar", id(5)), game("Mario Kart", id(6)))
        assertEquals("a shorter title comes before the longer titles it begins",
            listOf("Mar", "Mario", "Mario 2", "Mario Kart", "Mario Party"), titles(order(games)))
    }

    // 04
    @Test fun hashComesFirstThenEachLetterInOrderWithItsGamesTogether() {
        val games = listOf(game("Zelda", id(1)), game("007 GoldenEye", id(2)), game("Asteroids", id(3)),
            game("de Blob", id(4)), game("Dig Dug", id(5)), game("Bomberman", id(6)), game("[BIOS] Tester", id(7)),
            game("Yoshi", id(8)), game("Ys", id(9)))
        val ordered = order(games)
        assertEquals("a digit or other first character is #, and # comes first", setOf("007 GoldenEye", "[BIOS] Tester"),
            titles(ordered).take(2).toSet())
        assertEquals("then the letters A to Z, a lower-case first letter in its own letter's group",
            listOf("Asteroids", "Bomberman", "de Blob", "Dig Dug", "Yoshi", "Ys", "Zelda"), titles(ordered).drop(2))
        assertEquals("exactly the groups the games start with", setOf("#", "A", "B", "D", "Y", "Z"), ordered.initials)
        assertEquals("each group's first game", mapOf("#" to 0, "A" to 2, "B" to 3, "D" to 4, "Y" to 6, "Z" to 8),
            ordered.initials.associateWith { ordered.first(it) })
    }

    // 05
    @Test fun nonLatinAstralCombiningBlankAndBrokenTitlesAreHashAndNeverThrow() {
        val odd = listOf(game("東方紅魔郷", id(1)), game("Тетрис", id(2)), game("😀 Party", id(3)),
            game("́Accent", id(4)), game("\uD83D broken", id(5)), game("", id(6)), game(null, id(7)),
            game("   ", id(8)))
        val ordered = order(odd + game("Asteroids", id(9)))
        assertEquals("every game is kept", (1L..9L).map(::id).toSet(), ids(ordered).toSet())
        assertEquals("only # and A are groups", setOf("#", "A"), ordered.initials)
        assertEquals("# holds the eight and starts the list", 0, ordered.first("#"))
        assertEquals("the one Latin title follows them", 8, ordered.first("A"))
        assertEquals("Asteroids is that A game", "Asteroids", ordered.games[8].title)
    }

    // 06
    @Test fun unknownAndEmptyGroupsHaveNoFirstGame() {
        val ordered = order(listOf(game("Asteroids", id(1)), game("Bomberman", id(2))))
        for (key in listOf("C", "#", "Q", "", "a", "AB", "?")) {
            assertNull("no game starts group \"$key\", so a jump has nowhere to go", ordered.first(key))
        }
        val none = order(emptyList())
        assertTrue("no matches is a known empty projection", none.games.isEmpty() && none.initials.isEmpty())
        assertNull(none.first("A"))
        assertNull(none.first("#"))
    }

    // 07
    @Test fun aRepeatedIdIsRefusedRatherThanOrderedTwice() {
        val twice = listOf(game("Asteroids", id(1)), game("Bomberman", id(1)))
        assertThrows(IllegalArgumentException::class.java) { order(twice) }
    }

    // 08
    @Test fun theProjectionHoldsTheSameGameObjectsAndNeverChangesItsInput() {
        val input = (0 until 250).map { n ->
            game("Game ${n % 37}.gbc", UUID.nameUUIDFromBytes("goldenage-507-$n".toByteArray()), favorite = n % 5 == 0)
        }
        val before = ArrayList(input)
        val ordered = order(input)
        assertEquals("the input list is left in its order", before, input)
        assertTrue("the input holds the same objects", before.indices.all { before[it] === input[it] })
        assertEquals("the same number of games, so a count cannot change with the order", input.size, ordered.games.size)
        val byId = input.associateBy { it.gameId }
        assertTrue("each ordered game is the very object it was given, Favorite and revisions included",
            ordered.games.all { byId[it.gameId] === it })
        assertEquals("the same identities, so Select all's targets cannot change with the order", byId.keys,
            ids(ordered).toSet())
        assertThrows(UnsupportedOperationException::class.java) {
            (ordered.games as MutableList<LibraryGamePreview>).add(input[0])
        }
        assertThrows(UnsupportedOperationException::class.java) { (ordered.initials as MutableSet<String>).add("Q") }
    }

    // 09
    @Test fun theSameMatchesInAnyArrivalOrderGiveOneOrder() {
        val games = (0 until 300).map { n ->
            game("${listOf("Zelda", "Tetris", "Mario", "Asteroids", "007")[n % 5]} ${n % 7}.gbc",
                UUID.nameUUIDFromBytes("goldenage-507-arrival-$n".toByteArray()))
        }
        val expected = ids(order(games))
        for (seed in 1..5) {
            assertEquals("the same games shuffled (seed $seed) give the same order", expected,
                ids(order(games.shuffled(Random(seed)))))
        }
    }

    // 10
    @Test fun aLocaleChangeKeepsEveryGameAndEveryCapitalLatinInitialInItsGroup() {
        val games = listOf(game("Ice Climber", id(1)), game("Zelda", id(2)), game("de Blob", id(3)),
            game("Wario", id(4)), game("Vectorman", id(5)), game("Ys", id(6)),
            game("007 GoldenEye", id(7)), game("東方紅魔郷", id(8)), game("Asteroids", id(9)))
        val english = groups(order(games, EN))
        for (locale in listOf("de-DE", "sv-SE", "tr-TR", "ja-JP")) {
            val ordered = order(games, locale)
            assertEquals("$locale keeps every game", games.map { it.gameId }.toSet(), ids(ordered).toSet())
            assertEquals("$locale puts every game in the same group as English", english, groups(ordered))
        }
    }

    // 11
    @Test fun aCancelledCallerGetsNoOrderAndTheCancellationIsNotAFailure() {
        val games = (0 until 120).map { game("Game $it.gbc", id(it.toLong())) }
        var ordered: LibraryOrderedMatches? = null
        var caught: Throwable? = null
        runBlocking {
            val caller = launch(start = CoroutineStart.UNDISPATCHED) {
                coroutineContext.job.cancel()
                try { ordered = LibraryMatchOrder.title(games, EN) } catch (failure: Throwable) { caught = failure; throw failure }
            }
            caller.join()
            assertTrue("the caller ended cancelled", caller.isCancelled)
        }
        assertNull("a cancelled caller is handed no order", ordered)
        assertTrue("the cancellation is rethrown as such, never an ordinary failure: $caught", caught is CancellationException)
    }

    // 12
    /**
     * INV-421: a title is in the group the browse files it under whatever the phone's language or the Unicode form its
     * name arrived in (found 2026-10-10, baseline 507 F2: "iCarly" was # in Turkish and a precomposed "Ōkami" was #).
     */
    @Test fun aTitleIsInTheBrowsesGroupWhateverTheLanguageOrUnicodeForm() {
        val cases = listOf("iCarly" to "I", "Ōkami" to "O", "Ōkami" to "O", "Éclair" to "E",
            "Éclair" to "E", "Ｍario" to "M", "ﬁfa Street" to "F", "ßeta" to "S", "007" to "#")
        val games = cases.mapIndexed { n, (title, _) -> game(title, id(n + 1L)) }
        for (locale in listOf(EN, "tr-TR", "az-AZ", "de-DE", "ja-JP")) {
            val grouped = groups(order(games, locale))
            cases.forEachIndexed { n, (title, group) -> assertEquals("$title in $locale", group, grouped[id(n + 1L)]) }
        }
    }

    // 13
    /**
     * INV-421: the browse's letter keys come from the same rule, so a key is never dimmed while its seek finds a game
     * (found 2026-10-10: the keys upper-cased one UTF-16 unit, so "Éclair" lit # and left E dark).
     */
    @Test fun theBrowsesLetterKeysUseTheSameRule() {
        assertEquals(setOf("E", "O", "M", "I", "#"), jumpKeys(listOf("Éclair.gbc", "Ōkami", "Ｍario",
            "iCarly", "007", "東方", "", null)))
        assertEquals("an empty or missing name starts no key", emptySet<String>(), jumpKeys(listOf("", null)))
    }

    private companion object {
        const val EN = "en-US"
    }
}
