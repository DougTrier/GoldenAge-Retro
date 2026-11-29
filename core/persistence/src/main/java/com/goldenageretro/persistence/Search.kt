/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.text.Normalizer
import java.util.Locale

/** One searchable game. [genreIds] are only the game's own genres (GENRE-CONTRACT.md); none is ever inferred. */
data class SearchGame(val gameId: String, val title: String, val platformId: String, val genreIds: Set<String> = emptySet(),
    val hidden: Boolean = false, val alternateTitles: List<String> = emptyList())

/** Keep exact filenames, including region tags, alongside the cleaned names used for normal title matching. */
private fun SearchGame.searchAliases(): List<String> =
    (listOf(title) + alternateTitles).flatMap { listOf(SearchMatcher.titleKey(it), SearchInterpreter.normalise(it)) }
        .filter { it.isNotEmpty() }.distinct()

/** Whether the words ask to play a game or only to find it. */
enum class SearchIntent { Play, Find }

/** What the words meant; [heard] is the normalised text shown back to the user ("Heard: …"). */
data class SearchQuery(val intent: SearchIntent, val title: String, val platformIds: Set<String>, val genreIds: Set<String>,
    val heard: String)

/** One matching game, its match score, and its number on the page. */
data class SearchResult(val game: SearchGame, val score: Int, val number: Int)

/** One page of at most [SearchMatcher.PAGE_SIZE] numbered results; numbers belong to this page only (INV-163). */
data class SearchPage(val query: SearchQuery, val results: List<SearchResult>, val page: Int, val totalMatches: Int) {
    val hasMore: Boolean get() = (page + 1) * SearchMatcher.PAGE_SIZE < totalMatches
}

/** Genre list version 1 and its English word table (GENRE-CONTRACT.md). Shipped, versioned, never learned. */
object GenreWords {
    const val VERSION: Int = 1

    /** Child genre → parent genre. */
    val PARENT: Map<String, String> = buildMap {
        fun children(parent: String, vararg ids: String) = ids.forEach { put(it, parent) }
        children("action", "beat-em-up", "hack-and-slash")
        children("adventure", "point-and-click", "action-adventure", "visual-novel")
        children("shooter", "shoot-em-up", "first-person-shooter", "light-gun", "run-and-gun")
        children("racing", "kart-racing")
        children("sports", "football", "american-football", "basketball", "baseball", "golf", "tennis", "hockey", "wrestling", "boxing", "skating")
        children("role-playing", "action-rpg", "tactical-rpg", "dungeon-crawler")
        children("strategy", "real-time-strategy", "turn-based-strategy")
        children("simulation", "flight", "life-sim")
        children("board-card", "casino")
    }

    val IDS: Set<String> = setOf("action", "adventure", "fighting", "platform", "shooter", "racing", "sports", "role-playing", "strategy",
        "puzzle", "simulation", "music", "pinball", "board-card", "party", "educational", "compilation") + PARENT.keys

    /** Search-only groups contain canonical product genres. They never become stored game metadata. */
    internal val QUERY_GROUPS = mapOf("football-family" to setOf("football", "american-football"))

    /** Normalised phrase → canonical genre or a query group. */
    val WORDS: Map<String, String> = buildMap {
        fun words(id: String, vararg phrases: String) = phrases.forEach { check(put(it, id) == null) { "Genre word twice: $it" } }
        words("racing", "racing", "racer", "racers", "driving", "car", "cars")
        words("kart-racing", "kart", "karts", "kart racing")
        words("wrestling", "wrestling", "wrestler", "wrestlers")
        words("fighting", "fighting", "fighter", "fighters", "fight")
        words("shooter", "shooter", "shooters", "shooting")
        words("shoot-em-up", "shoot em up", "shoot em ups", "shmup", "shmups")
        words("first-person-shooter", "fps", "first person shooter")
        words("light-gun", "light gun")
        words("role-playing", "rpg", "rpgs", "role playing")
        words("puzzle", "puzzle", "puzzles", "puzzler")
        words("platform", "platformer", "platformers", "platforming")
        words("sports", "sports", "sport")
        words("football-family", "football")
        words("football", "soccer", "association football")
        words("american-football", "american football")
        words("basketball", "basketball"); words("baseball", "baseball"); words("golf", "golf"); words("tennis", "tennis")
        words("hockey", "hockey"); words("boxing", "boxing")
        words("strategy", "strategy"); words("simulation", "simulation", "sim", "sims"); words("flight", "flight")
        words("music", "music", "rhythm"); words("pinball", "pinball"); words("adventure", "adventure", "adventures")
        words("action", "action"); words("party", "party"); words("educational", "educational")
        words("beat-em-up", "beat em up", "beat em ups", "brawler", "brawlers")
        words("board-card", "board", "card", "cards"); words("casino", "casino")
        // Existing phrase overrides, including the Football family, keep their meaning.
        IDS.forEach { id -> putIfAbsent(id.replace('-', ' '), id) }
    }

    /** True when [genre] is the game's genre or a parent of it. */
    fun matches(genre: String, gameGenres: Set<String>): Boolean {
        val group = QUERY_GROUPS[genre].orEmpty()
        return gameGenres.any { it == genre || PARENT[it] == genre || it in group }
    }
}

/** Words → [SearchQuery] (VOICE-SEARCH.md, IMPLEMENTATION-BASELINE-26). Pure and deterministic (INV-166). */
object SearchInterpreter {
    private val START = listOf("play", "start", "launch", "open", "run")
    private val FIND = listOf("search for", "look for", "where is", "show me", "search", "find", "show")

    /** Lower case, NFKC, apostrophes and punctuation removed, "&" read as "and", spaces collapsed. */
    private val SPACES = Regex(" +")

    fun normalise(text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace("&", " and ")
        return folded.map { if (it.isLetterOrDigit()) it else if (it == '\'' || it == '’') '\u0000' else ' ' }
            .filter { it != '\u0000' }.joinToString("").trim().replace(SPACES, " ")
    }

    /** [titles] are the library's titles: a title match outranks a command word or genre word. */
    fun parse(text: String, titles: Collection<String> = emptyList()): SearchQuery =
        parseKeys(text, titles.map(SearchMatcher::titleKey).toSet())

    /** [parse] against a prepared [pool], whose title keys were worked out once. */
    fun parse(text: String, pool: SearchPool): SearchQuery = parseKeys(text, pool.keySet, pool::hasTitleOnPlatform)

    /**
     * The strong-title policy [parse] applies before command, platform or genre words: [text]'s words already name one of
     * [pool]'s titles. Spoken choice uses the same policy, so "two" with "Two Worlds" in the library is that title, never
     * the number two (baseline 114; INV-165).
     */
    fun isStrongTitle(text: String, pool: SearchPool): Boolean = strongTitle(normalise(text), pool.keySet)

    // Strong means every word is in the title, however many other words the title has: "monday night football" is
    // "ABC Monday Night Football", not football games (found on the Odin 2026-09-27; the extra word scored it 799).
    private fun strongTitle(key: String, titleKeys: Set<String>): Boolean =
        titleKeys.any { SearchMatcher.score(key, it) > SearchMatcher.SOUND_ALIKE }

    private fun parseKeys(text: String, titleKeys: Set<String>,
        hasScopedTitle: (String, String) -> Boolean = { _, _ -> false }): SearchQuery {
        val heard = normalise(text)
        if (heard in titleKeys) return SearchQuery(SearchIntent.Find, heard, emptySet(), emptySet(), heard)
        var intent = SearchIntent.Find
        var rest = heard
        // Complete category phrases can start with a command word. Preserve them through prefix parsing.
        if (!explicitCategory(heard)) {
            START.firstOrNull { rest == it || rest.startsWith("$it ") }?.let {
                intent = SearchIntent.Play
                rest = rest.removePrefix(it).trim()
            } ?: FIND.firstOrNull { rest == it || rest.startsWith("$it ") }?.let {
                rest = rest.removePrefix(it).trim()
            }
        }
        // A remainder that is already a strong title match is a title, whatever words it contains ("night market racer").
        val category = rest.removeSuffix(" games").removeSuffix(" game") in GenreWords.WORDS
        if (rest in titleKeys || (!category && strongTitle(rest, titleKeys))) {
            return SearchQuery(intent, rest, emptySet(), emptySet(), heard)
        }
        val platforms = LinkedHashSet<String>(); val genres = LinkedHashSet<String>()
        var words = rest.split(' ').filter { it.isNotEmpty() }
        var listing = false
        if (words.lastOrNull() in setOf("games", "game")) { words = words.dropLast(1); listing = true }
        repeat(3) {
            if (words.lastOrNull() in setOf("games", "game")) { words = words.dropLast(1); listing = true }
            val on = words.lastIndexOf("on")
            if (on >= 0 && on < words.lastIndex) {
                PlatformRecognition.folderPlatform(words.drop(on + 1).joinToString(" "))?.let { platform ->
                    platforms += platform
                    words = words.take(on)
                    val scopedPhrase = words.joinToString(" ")
                    val scopedTitle = scopedPhrase.removeSuffix(" games").removeSuffix(" game")
                    if (scopedTitle !in GenreWords.WORDS) {
                        val exactTitle = when {
                            hasScopedTitle(scopedPhrase, platform) -> scopedPhrase
                            hasScopedTitle(scopedTitle, platform) -> scopedTitle
                            else -> null
                        }
                        if (exactTitle != null) return SearchQuery(intent, exactTitle, platforms, emptySet(), heard)
                    }
                }
            }
            genreTail(words)?.let { (id, size) -> genres += id; words = words.dropLast(size) }
            if (listing || genres.isNotEmpty()) systemTail(words)?.let { (id, size) -> platforms += id; words = words.dropLast(size) }
        }
        return SearchQuery(intent, words.joinToString(" "), platforms, genres, heard)
    }

    private fun explicitCategory(words: String): Boolean {
        val on = words.lastIndexOf(" on ")
        val phrase = if (on >= 0 && PlatformRecognition.folderPlatform(words.substring(on + 4)) != null) {
            words.substring(0, on)
        } else words
        return phrase.removeSuffix(" games").removeSuffix(" game") in GenreWords.WORDS
    }

    private fun genreTail(words: List<String>): Pair<String, Int>? {
        for (k in minOf(3, words.size) downTo 1) GenreWords.WORDS[words.takeLast(k).joinToString(" ")]?.let { return it to k }
        return null
    }

    private fun systemTail(words: List<String>): Pair<String, Int>? {
        for (k in minOf(4, words.size) downTo 1) PlatformRecognition.folderPlatform(words.takeLast(k).joinToString(" "))?.let { return it to k }
        return null
    }
}

/**
 * A library prepared for repeated searches: each title's comparable key worked out once, so a screen that searches as the
 * user types or talks keeps one and every search gives the same results as [SearchMatcher.all] over the same games.
 */
class SearchPool(games: Collection<SearchGame>) {
    val games: List<SearchGame> = games.toList()
    internal val keys: List<String> = this.games.map { SearchMatcher.titleKey(it.title) }
    internal val alternateKeys: List<List<String>> = this.games.map { it.searchAliases() }
    internal val keySet: Set<String> = (keys + alternateKeys.flatten()).toSet()

    internal fun hasTitleOnPlatform(key: String, platform: String): Boolean =
        games.indices.any { !games[it].hidden && games[it].platformId == platform &&
            (keys[it] == key || key in alternateKeys[it]) }
}

/** Deterministic ranking (INV-166): score, then title, then system, then stable game ID. */
object SearchMatcher {
    /** Four to a page, as approved in concept R001 (IMPLEMENTATION-BASELINE-50). */
    const val PAGE_SIZE: Int = 4
    const val EXACT = 1000
    const val PREFIX = 900
    const val ALL_WORDS = 800
    const val SOUND_ALIKE = 600
    const val NEAR = 400
    /** The shortest sound-alike key that is compared; shorter words match by spelling only. */
    const val MIN_SOUND_KEY = 3

    /** A title's comparable form: bracketed region and dump tags removed, then [SearchInterpreter.normalise]. */
    fun titleKey(title: String): String = SearchInterpreter.normalise(title.replace(TAGS, " "))
    private val TAGS = Regex("[(\\[][^)\\]]*[)\\]]")

    fun page(query: SearchQuery, games: Collection<SearchGame>, page: Int = 0, includeHidden: Boolean = false): SearchPage {
        val scored = scored(query, games, includeHidden)
        val slice = scored.drop(page * PAGE_SIZE).take(PAGE_SIZE)
        return SearchPage(query, slice.mapIndexed { i, (g, s) -> SearchResult(g, s, i + 1) }, page, scored.size)
    }

    /**
     * Every match in [page]'s order, numbered through the whole list: voice results are one scrolling list (Doug,
     * 2026-09-27), so a game's number is its place in that list.
     */
    fun all(query: SearchQuery, games: Collection<SearchGame>, includeHidden: Boolean = false): List<SearchResult> =
        all(query, SearchPool(games), includeHidden)

    /** [all] over a prepared [pool]: the same results, without working out every title's key again. */
    fun all(query: SearchQuery, pool: SearchPool, includeHidden: Boolean = false): List<SearchResult> =
        scored(query, pool, includeHidden).mapIndexed { i, (g, s) -> SearchResult(g, s, i + 1) }

    private fun scored(query: SearchQuery, games: Collection<SearchGame>, includeHidden: Boolean): List<Pair<SearchGame, Int>> =
        scored(query, SearchPool(games), includeHidden)

    private fun scored(query: SearchQuery, pool: SearchPool, includeHidden: Boolean): List<Pair<SearchGame, Int>> =
        pool.games.indices.asSequence()
            .map { it to matchScore(query, pool.games[it], includeHidden, pool.keys[it], pool.alternateKeys[it]) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { pool.keys[it.first] }
                .thenBy { pool.games[it.first].platformId }.thenBy { pool.games[it.first].gameId })
            .map { pool.games[it.first] to it.second }
            .toList()

    /** The same membership policy for ranked search and bounded frozen-query capture; zero excludes a game. */
    internal fun matchScore(query: SearchQuery, game: SearchGame, includeHidden: Boolean, key: String,
        alternateKeys: List<String> = game.searchAliases()): Int = when {
        !includeHidden && game.hidden -> 0
        query.platformIds.isNotEmpty() && game.platformId !in query.platformIds -> 0
        !query.genreIds.all { GenreWords.matches(it, game.genreIds) } -> 0
        query.title.isEmpty() -> 1
        else -> maxOf(score(query.title, key),
            alternateKeys.maxOfOrNull { score(query.title, it) } ?: 0)
    }


    /** Integer score of normalised [query] against a [titleKey]; 0 means no match. */
    fun score(query: String, title: String): Int {
        if (query.isEmpty() || title.isEmpty()) return 0
        if (query == title) return EXACT
        val q = query.split(' '); val t = title.split(' ')
        val extra = maxOf(0, t.size - q.size)
        if (title.startsWith("$query ")) return PREFIX - extra
        if (t.containsAll(q)) return ALL_WORDS - extra
        // A sound-alike key of one or two letters ("mario" is "mr") says almost nothing: it matched "more", "ore", "air" and
        // "me", so "mario" listed 918 of the Odin's 4,779 games (Doug, 2026-09-27). Short keys only count when spelled out.
        val tk = t.map(::soundKey)
        if (q.all { soundKey(it).length >= MIN_SOUND_KEY } && q.map(::soundKey).all { it in tk }) return SOUND_ALIKE - extra
        var distance = 0
        for (word in q) {
            val key = soundKey(word)
            // A word counts as near when spelled within a slip, or when it sounds the same. A sound key one letter off is not
            // near: "tekken" (tkn) was near "ten" (tn) and "tin", listing 143 of the Odin's games (Doug, 2026-09-27).
            val best = t.minOf { if (key.length >= MIN_SOUND_KEY && key == soundKey(it)) 0 else edit(word, it) }
            if (best > maxOf(1, word.length / 4)) return 0
            distance += best
        }
        return NEAR - distance * 10 - extra
    }

    /** A fixed sound-alike key: c/k/q→k, ph→f, z→s, then vowels after the first letter and doubled letters removed. */
    internal fun soundKey(word: String): String {
        val s = word.replace("ph", "f").map { when (it) { 'c', 'q' -> 'k'; 'z' -> 's'; else -> it } }.joinToString("")
        val out = StringBuilder()
        for ((i, c) in s.withIndex()) {
            if (i > 0 && c in "aeiouy") continue
            if (out.isNotEmpty() && out.last() == c) continue
            out.append(c)
        }
        return out.toString()
    }

    private fun edit(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = row[0]; row[0] = i
            for (j in 1..b.length) {
                val temp = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = temp
            }
        }
        return row[b.length]
    }
}
