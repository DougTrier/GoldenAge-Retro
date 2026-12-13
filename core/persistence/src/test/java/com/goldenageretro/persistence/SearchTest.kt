/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.util.Locale

/** Golden corpus for typed and spoken search (IMPLEMENTATION-BASELINE-26). Titles are fictional. */
class SearchTest {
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
        // A second dump of the same game on the same system: only the stable ID can order the two.
        SearchGame("g14", "Deep Orbit (Europe)", "playstation", setOf("shooter")),
        // No genre of its own: its title must never make it a racing game.
        SearchGame("g15", "Turbo Racer Classic", "super-nintendo"),
    )
    private val titles = library.map { it.title }

    private fun search(text: String, page: Int = 0, hidden: Boolean = false, games: List<SearchGame> = library) =
        SearchMatcher.page(SearchInterpreter.parse(text, games.map { it.title }), games, page, hidden)

    private fun ids(text: String) = search(text).results.map { it.game.gameId }

    @Test
    fun `play with a partial title lists every system's match in a fixed order`() {
        val page = search("Play Cloud Harbor")
        assertEquals(SearchIntent.Play, page.query.intent); assertEquals("cloud harbor", page.query.title)
        assertEquals(listOf("g01", "g03", "g04", "g02"), page.results.map { it.game.gameId })
        assertEquals(listOf(1, 2, 3, 4), page.results.map { it.number })
    }

    @Test
    fun `misheard and differently spelled titles still match, deterministically`() {
        assertEquals(listOf("g01", "g03", "g04", "g02"), ids("clowd harber"))
        assertEquals(listOf("g01", "g04", "g02"), ids("find Cloud Harbour Dash"))
    }

    /** Found on the Odin: "mario" (sound key "mr") matched hundreds of unrelated titles through short sound keys. */
    @Test
    fun `a short name matches its own titles, not every word that sounds a little like it`() {
        val games = listOf("Dario Dash", "Dario Kart 64", "Ore Quest", "Air Ride", "Deer Hunter", "Me and My Kart", "Daria Dash")
            .mapIndexed { i, title -> SearchGame("d$i", title, "nes") }
        val found = search("dario", games = games).let { page -> (0 until (page.totalMatches + 3) / 4).flatMap { search("dario", it, games = games).results } }
            .map { it.game.title }
        assertEquals("the titles, then the one-letter slip", listOf("Dario Dash", "Dario Kart 64", "Daria Dash"), found)
    }

    private data class ApprovedGenre(val id: String, val phrase: String, val parent: String?)

    @Test
    fun approvedTaxonomyFindsExactMembershipFromTypedAndSpokenPhrases() {
        // Independent expectations transcribed from the approved GENRE-CONTRACT v1 table.
        val approved = listOf(
            ApprovedGenre("action", "Action", null),
            ApprovedGenre("beat-em-up", "Beat 'em up", "action"),
            ApprovedGenre("hack-and-slash", "Hack and slash", "action"),
            ApprovedGenre("adventure", "Adventure", null),
            ApprovedGenre("point-and-click", "Point and click", "adventure"),
            ApprovedGenre("action-adventure", "Action adventure", "adventure"),
            ApprovedGenre("visual-novel", "Visual novel", "adventure"),
            ApprovedGenre("fighting", "Fighting", null),
            ApprovedGenre("platform", "Platformer", null),
            ApprovedGenre("shooter", "Shooter", null),
            ApprovedGenre("shoot-em-up", "Shoot 'em up", "shooter"),
            ApprovedGenre("first-person-shooter", "First-person shooter", "shooter"),
            ApprovedGenre("light-gun", "Light gun", "shooter"),
            ApprovedGenre("run-and-gun", "Run and gun", "shooter"),
            ApprovedGenre("racing", "Racing", null),
            ApprovedGenre("kart-racing", "Kart racing", "racing"),
            ApprovedGenre("sports", "Sports", null),
            ApprovedGenre("football", "Soccer", "sports"),
            ApprovedGenre("american-football", "American football", "sports"),
            ApprovedGenre("basketball", "Basketball", "sports"),
            ApprovedGenre("baseball", "Baseball", "sports"),
            ApprovedGenre("golf", "Golf", "sports"),
            ApprovedGenre("tennis", "Tennis", "sports"),
            ApprovedGenre("hockey", "Hockey", "sports"),
            ApprovedGenre("wrestling", "Wrestling", "sports"),
            ApprovedGenre("boxing", "Boxing", "sports"),
            ApprovedGenre("skating", "Skating", "sports"),
            ApprovedGenre("role-playing", "RPG", null),
            ApprovedGenre("action-rpg", "Action RPG", "role-playing"),
            ApprovedGenre("tactical-rpg", "Tactical RPG", "role-playing"),
            ApprovedGenre("dungeon-crawler", "Dungeon crawler", "role-playing"),
            ApprovedGenre("strategy", "Strategy", null),
            ApprovedGenre("real-time-strategy", "Real-time strategy", "strategy"),
            ApprovedGenre("turn-based-strategy", "Turn-based strategy", "strategy"),
            ApprovedGenre("puzzle", "Puzzle", null),
            ApprovedGenre("simulation", "Simulation", null),
            ApprovedGenre("flight", "Flight", "simulation"),
            ApprovedGenre("life-sim", "Life Sim", "simulation"),
            ApprovedGenre("music", "Music", null),
            ApprovedGenre("pinball", "Pinball", null),
            ApprovedGenre("board-card", "Board games", null),
            ApprovedGenre("casino", "Casino", "board-card"),
            ApprovedGenre("party", "Party", null),
            ApprovedGenre("educational", "Educational", null),
            ApprovedGenre("compilation", "Compilation", null),
        )
        val games = approved.mapIndexed { index, genre ->
            SearchGame(genre.id, "Copper Coast $index", "nes", setOf(genre.id))
        } + SearchGame("unclassified", "Copper Coast Extra", "nes")
        val pool = SearchPool(games)
        for (genre in approved) {
            val expected = approved.filter { it.id == genre.id || it.parent == genre.id }.map { it.id }.toSet()
            val listing = if (genre.phrase.endsWith(" games")) genre.phrase else "${genre.phrase} games"
            for (phrase in listOf(genre.phrase, "${genre.phrase} on NES", "show me $listing on NES")) {
                val query = SearchInterpreter.parse(phrase, pool)
                val actual = SearchMatcher.all(query, pool).map { it.game.gameId }.toSet()
                assertEquals(phrase, expected, actual)
            }
        }
    }

    @Test
    fun scopedTitleWithAGenreWordAndKnownSystemSuffixRemainsATitle() {
        val games = listOf(
            SearchGame("title", "Copper Coast Golf (USA).n64", "nintendo-64"),
            SearchGame("genre", "Quiet Meadow", "nintendo-64", setOf("golf")),
            SearchGame("other-platform", "Copper Coast Golf (USA).n64", "nes")
        )
        val pool = SearchPool(games)
        val title = SearchInterpreter.parse("find Copper Coast Golf n64 games on Nintendo 64", pool)
        assertEquals(setOf("nintendo-64"), title.platformIds)
        assertEquals(emptySet<String>(), title.genreIds)
        assertEquals(listOf("title"), SearchMatcher.all(title, pool).map { it.game.gameId })
        val category = SearchInterpreter.parse("Golf games on Nintendo 64", pool)
        assertEquals(listOf("genre"), SearchMatcher.all(category, pool).map { it.game.gameId })

        val otherPlatformOnly = SearchPool(games.filter { it.gameId != "title" })
        val scoped = SearchInterpreter.parse("Copper Coast Golf n64 games on Nintendo 64", otherPlatformOnly)
        assertEquals(setOf("golf"), scoped.genreIds)

        val hiddenTitle = SearchPool(games.map { it.copy(hidden = it.gameId == "title") })
        val withoutHidden = SearchInterpreter.parse("Copper Coast Golf n64 games on Nintendo 64", hiddenTitle)
        assertEquals(setOf("golf"), withoutHidden.genreIds)
    }

    @Test
    fun standaloneGenreVocabularyFindsVerifiedGamesWithoutGenreWordsInTheirTitles() {
        val games = listOf(
            SearchGame("nes", "Tecmo Super Bowl", "nes", setOf("american-football")),
            SearchGame("snes", "Tecmo Super Bowl", "super-nintendo", setOf("american-football")),
            SearchGame("soccer", "Pitch Legends", "nes", setOf("football")),
            SearchGame("sports", "Arena Classic", "nes", setOf("sports")),
            SearchGame("unknown", "ABC Monday Night Football", "nes"),
            SearchGame("rpg", "Phantasy Star", "master-system", setOf("role-playing")),
            SearchGame("racing", "F-Zero", "super-nintendo", setOf("racing")),
            SearchGame("nfl", "NFL '95", "mega-drive", setOf("american-football")),
            SearchGame("ncaa", "NCAA Football", "mega-drive", setOf("american-football")),
            SearchGame("college-basketball", "NCAA Basketball", "super-nintendo", setOf("basketball")),
            SearchGame("backyard", "Backyard Football", "gameboy-advance", setOf("american-football")),
        )
        fun match(phrase: String): List<String> =
            SearchMatcher.all(SearchInterpreter.parse(phrase, games.map { it.title }), games).map { it.game.gameId }
        assertEquals(listOf("backyard", "ncaa", "nfl", "soccer", "nes", "snes"), match("Football"))
        assertEquals(match("Football"), match("show me football games"))
        assertEquals(listOf("backyard", "ncaa", "nfl", "nes", "snes"), match("American Football"))
        assertEquals(listOf("soccer"), match("Soccer"))
        assertEquals(listOf("sports", "backyard", "college-basketball", "ncaa", "nfl", "soccer", "nes", "snes"), match("Sports"))
        assertEquals(listOf("nes"), match("American Football on NES"))
        assertEquals(listOf("snes"), match("American Football on SNES"))
        assertEquals(listOf("rpg"), match("RPG"))
        assertEquals(listOf("racing"), match("Racing"))
        assertEquals(listOf("unknown"), match("Monday Night Football"))
        assertEquals(listOf("nfl"), match("NFL"))
        assertEquals(listOf("college-basketball", "ncaa"), match("NCAA"))
        assertEquals(listOf("backyard"), match("Backyard Football"))
    }

    /** Found on the Odin: a title containing a genre word, plus a word not said, was read as a genre search. */
    @Test
    fun `words that are all in a longer title find it, even when one is a genre word`() {
        val games = listOf(SearchGame("f1", "ABC Monday Night Football (USA)", "super-nintendo"), SearchGame("f2", "Quiet Meadow", "nes"))
        assertEquals(listOf("f1"), search("monday night football", games = games).results.map { it.game.gameId })
        assertEquals(listOf("f1"), search("play monday night football", games = games).results.map { it.game.gameId })
    }

    @Test
    fun `genre and system narrowing uses only the games' own genres`() {
        val page = search("racing games on snes")
        assertEquals(setOf("super-nintendo"), page.query.platformIds); assertEquals(setOf("racing"), page.query.genreIds)
        // Kart racing is a child of racing; the hidden racer and the genre-less game are not listed.
        assertEquals(listOf("g01", "g07", "g06", "g08"), page.results.map { it.game.gameId })
        assertEquals(listOf("g09"), ids("wrestling"))
        assertEquals(listOf("g09"), ids("sports games"))
        assertEquals(listOf("g05"), ids("puzzle"))
        val gc = search("show me GameCube wrestling games").query
        assertEquals(setOf("gamecube"), gc.platformIds); assertEquals(setOf("wrestling"), gc.genreIds)
    }

    @Test
    fun `a title outranks a command word or a genre word`() {
        val stars = search("Search for the Stars")
        assertEquals(SearchIntent.Find, stars.query.intent); assertEquals(listOf("g10"), stars.results.map { it.game.gameId })
        assertEquals(SearchMatcher.EXACT, stars.results.single().score)
        val racer = search("play night market racer")
        assertEquals(SearchIntent.Play, racer.query.intent); assertTrue(racer.query.genreIds.isEmpty())
        assertEquals("g06", racer.results.first().game.gameId)
    }

    /** Found on the Odin 2026-09-27: "tekken" listed 143 games, through near spellings of "ten" and "tin". */
    @Test
    fun `near spellings are left out once a title has the words`() {
        val games = listOf(SearchGame("k1", "Tekken 6", "psp"), SearchGame("k2", "Tekken", "playstation"),
            SearchGame("k3", "Ten Pin Alley", "playstation"), SearchGame("k4", "Tin Star", "super-nintendo"))
        assertEquals(listOf("k2", "k1"), search("tekken", games = games).results.map { it.game.gameId })
        assertEquals("with no title having the words, a near spelling still helps", listOf("k1"),
            search("tekken 6", games = listOf(SearchGame("k1", "Teken 6", "psp"), SearchGame("k4", "Tin Star", "super-nintendo")))
                .results.map { it.game.gameId })
    }

    /** Found by the browser test 2026-09-27: "Game 512" among "Game 1" to "Game 1000" listed "Game 12" first. */
    @Test
    fun `a numbered title is found by its number first`() {
        val games = (1..1000).map { SearchGame("n$it", "Game $it.gbc", "gameboy-color") }
        assertEquals("n512", search("Game 512", games = games).results.first().game.gameId)
    }

    @Test
    fun `an unknown system name is not guessed`() {
        val page = search("racing games on zzyzx")
        assertTrue(page.query.platformIds.isEmpty()); assertEquals(0, page.totalMatches)
    }

    @Test
    fun `hidden games are listed only when the caller includes them`() {
        assertEquals(0, search("secret harbor").totalMatches)
        assertEquals(listOf("g13"), search("secret harbor", hidden = true).results.map { it.game.gameId })
    }

    @Test
    fun `results page four at a time and numbers belong to the page`() {
        val tiles = (1..12).map { SearchGame("t%02d".format(it), "Tile Match %02d".format(it), "nes") }
        val first = search("tile match", games = tiles)
        assertEquals(4, first.results.size); assertTrue(first.hasMore); assertEquals(12, first.totalMatches)
        val second = search("tile match", page = 1, games = tiles)
        assertEquals(listOf(1, 2, 3, 4), second.results.map { it.number }); assertTrue(second.hasMore)
        val last = search("tile match", page = 2, games = tiles)
        assertEquals(listOf(1, 2, 3, 4), last.results.map { it.number }); assertFalse(last.hasMore)
        assertEquals(listOf("t05", "t06", "t07", "t08"), second.results.map { it.game.gameId })
        assertEquals(listOf("t09", "t10", "t11", "t12"), last.results.map { it.game.gameId })
    }

    @Test
    fun `the same words and library always give the same page, whatever the library order`() {
        assertEquals(listOf("g11", "g14"), ids("deep orbit"))
        for (text in listOf("play cloud harbor", "racing games on snes", "clowd harber", "wrestling", "deep orbit")) {
            val expected = search(text)
            repeat(6) { seed ->
                val shuffled = library.shuffled(kotlin.random.Random(seed))
                assertEquals(text, expected, SearchMatcher.page(SearchInterpreter.parse(text, shuffled.map { it.title }), shuffled))
            }
        }
    }

    @Test
    fun `genre words are one table and every word points at a listed genre`() {
        assertTrue(GenreWords.WORDS.values.all { it in GenreWords.IDS || it in GenreWords.QUERY_GROUPS })
        assertTrue(GenreWords.QUERY_GROUPS.keys.none { it in GenreWords.IDS })
        assertTrue(GenreWords.QUERY_GROUPS.values.all { members -> members.isNotEmpty() && members.all { it in GenreWords.IDS } })
        assertTrue(GenreWords.PARENT.values.all { it in GenreWords.IDS })
        assertEquals(1, GenreWords.VERSION)
        assertFalse(titles.isEmpty())
    }
}

/** String-only regression checks against the original unbounded scorer. */
class SearchScoreEquivalenceTest {
    @Test
    fun normalisationAndSoundKeysPreserveCharacterAndSeparatorRules() {
        val unicodeOverrides = mapOf(
            "L'été d’été" to "lete dete",
            "İﬃ & e\u0301" to "iffi and e",
            "𐐀a😀b" to "𐐨a b",
        )
        for (raw in listOf(
            "", " ", "’'", "  ('A--'’  B) ’ ", "L'été d’été", "a\u0000b", "a&b", "＆ＦＵＬＬ＆",
            "İﬃ & e\u0301", "ß ΑΣΣ Σ", "月・星", "𐐀a😀b", "yoyoyo", "pphphf", "zsz", "cacaqky", "PHph"
        )) {
            val folded = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace("&", " and ")
            val original = unicodeOverrides[raw] ?: folded.map {
                if (it.isLetterOrDigit()) it else if (it == '\'' || it == '’') '\u0000' else ' '
            }.filter { it != '\u0000' }.joinToString("").trim().replace(Regex(" +"), " ")
            assertEquals(raw, original, SearchInterpreter.normalise(raw))
            assertEquals(raw, originalSound(raw), SearchMatcher.soundKey(raw))
            assertEquals(raw, originalSound(original), SearchMatcher.soundKey(original))
        }
    }

    @Test
    fun scoresAgreeForEmptyRepeatedMixedAndPhoneticWords() {
        val samples = listOf(
            "", " ", "  ", " a ", "a", "b", "a b", "a  b", "b a", "a a",
            "mario", "mario mario", "more", "maria", "mario 2", "mario 3", "3 mario",
            "tekken", "ten", "tkn", "teeeeeeken", "teken 6", "tekken 6", "tekken 7",
            "mario tekken", "maria teeeeeeken", "teeeeeeken maria", "more teeeeeeken",
            "photon quiz", "fotan quizz", "𐐀", "月", "明", "e\u0301", "é"
        )
        for (query in samples) for (title in samples) checkScore(query, title)
    }

    @Test
    fun scoresAgreeAtEditAndPenaltyBoundaries() {
        for (word in listOf("abc", "abcd", "abcdefg", "abcdefgh", "abcdefghijkl")) {
            val limit = maxOf(1, word.length / 4)
            for (n in 0..limit + 1) {
                val changed = "x".repeat(n) + word.drop(n)
                checkScore(word, changed)
                checkScore(word, word.drop(n))
                checkScore(word, word + "x".repeat(n))
                checkScore(word, "$changed z$word")
                checkScore(word, "z$word $changed")
            }
        }
        for (count in listOf(299, 300, 301, 899, 900, 901)) {
            checkScore("a", "a" + " b".repeat(count))
        }
    }

    private fun checkScore(query: String, title: String) {
        assertEquals("[$query] / [$title]", originalScore(query, title), SearchMatcher.score(query, title))
    }

    private fun originalScore(query: String, title: String): Int {
        if (query.isEmpty() || title.isEmpty()) return 0
        if (query == title) return 1000
        val q = query.split(' ')
        val t = title.split(' ')
        val extra = maxOf(0, t.size - q.size)
        if (title.startsWith("$query ")) return 900 - extra
        if (t.containsAll(q)) return 800 - extra
        val tk = t.map(::originalSound)
        if (q.all { originalSound(it).length >= 3 } && q.map(::originalSound).all { it in tk }) return 600 - extra
        var distance = 0
        for (word in q) {
            val key = originalSound(word)
            val best = t.minOf { if (key.length >= 3 && key == originalSound(it)) 0 else originalEdit(word, it) }
            if (best > maxOf(1, word.length / 4)) return 0
            distance += best
        }
        return 400 - distance * 10 - extra
    }

    private fun originalSound(word: String): String {
        val s = word.replace("ph", "f").map {
            when (it) { 'c', 'q' -> 'k'; 'z' -> 's'; else -> it }
        }.joinToString("")
        val out = StringBuilder()
        for ((i, c) in s.withIndex()) {
            if (i > 0 && c in "aeiouy") continue
            if (out.isNotEmpty() && out.last() == c) continue
            out.append(c)
        }
        return out.toString()
    }

    private fun originalEdit(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = row[0]
            row[0] = i
            for (j in 1..b.length) {
                val temp = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = temp
            }
        }
        return row[b.length]
    }
}
