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
private fun SearchGame.searchAliases(primary: String = SearchMatcher.titleKey(title)): List<String> {
    val keys = linkedSetOf(primary)
    // Without a possible tag opener, titleKey already normalised the entire filename.
    if ('(' in title || '[' in title) keys.add(SearchInterpreter.normalise(title))
    for (alias in alternateTitles) {
        keys.add(SearchMatcher.titleKey(alias))
        if ('(' in alias || '[' in alias) keys.add(SearchInterpreter.normalise(alias))
    }
    keys.remove("")
    return keys.toList()
}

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

    private fun isCombiningDiacritic(cp: Int): Boolean =
        cp in 0x0300..0x036F || cp in 0x1AB0..0x1AFF || cp in 0x1DC0..0x1DFF

    /** Lower case, NFKC, Latin diacritics folded, code-point safe, "&" read as "and", spaces collapsed (DEF-05). */
    fun normalise(text: String): String {
        val decomposed = Normalizer.normalize(Normalizer.normalize(text, Normalizer.Form.NFKC), Normalizer.Form.NFD)
        val stripped = buildString(decomposed.length) {
            var i = 0
            var base = 0
            while (i < decomposed.length) {
                val cp = decomposed.codePointAt(i)
                i += Character.charCount(cp)
                // NFD also decomposes letters such as Cyrillic Й. Preserve their marks for NFC.
                if (isCombiningDiacritic(cp)) {
                    if (Character.UnicodeScript.of(base) == Character.UnicodeScript.LATIN) continue
                } else {
                    base = cp
                }
                appendCodePoint(cp)
            }
        }
        val folded = Normalizer.normalize(stripped, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace("&", " and ")
        return buildString(folded.length) {
            var gap = false
            var i = 0
            while (i < folded.length) {
                val cp = folded.codePointAt(i)
                i += Character.charCount(cp)
                if (Character.isLetterOrDigit(cp)) {
                    if (gap) append(' ')
                    appendCodePoint(cp)
                    gap = false
                } else if (cp != '\''.code && cp != '’'.code) {
                    gap = isNotEmpty()
                }
            }
        }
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
    private fun strongTitle(key: String, titleKeys: Set<String>): Boolean {
        if (key.isEmpty()) return false
        if (key in titleKeys) return true
        val query = key.split(' ')
        val prefix = "$key "
        // Only the three literal score branches can exceed SOUND_ALIKE. Keep the same extra-word penalty
        // even for very long titles, without computing sound keys or edit distances for unrelated names.
        return titleKeys.any { title ->
            val words = title.split(' ')
            val extra = maxOf(0, words.size - query.size)
            if (title.startsWith(prefix)) SearchMatcher.PREFIX - extra > SearchMatcher.SOUND_ALIKE
            else SearchMatcher.ALL_WORDS - extra > SearchMatcher.SOUND_ALIKE && words.containsAll(query)
        }
    }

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
    internal val alternateKeys: List<List<String>> = this.games.mapIndexed { i, game -> game.searchAliases(keys[i]) }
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

    private fun scored(query: SearchQuery, pool: SearchPool, includeHidden: Boolean): List<Pair<SearchGame, Int>> {
        val prepared = PreparedTitle(query.title)
        return pool.games.indices.asSequence()
            .map { i ->
                i to matchScore(query, pool.games[i], includeHidden, pool.keys[i], pool.alternateKeys[i], prepared)
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { pool.keys[it.first] }
                .thenBy { pool.games[it.first].platformId }.thenBy { pool.games[it.first].gameId })
            .map { pool.games[it.first] to it.second }
            .toList()
    }

    /** The same membership policy for ranked search and bounded frozen-query capture; zero excludes a game. */
    internal fun matchScore(query: SearchQuery, game: SearchGame, includeHidden: Boolean, key: String,
        alternateKeys: List<String> = game.searchAliases()): Int =
        matchScore(query, game, includeHidden, key, alternateKeys, null)

    private fun matchScore(query: SearchQuery, game: SearchGame, includeHidden: Boolean, key: String,
        alternateKeys: List<String>, prepared: PreparedTitle?): Int = when {
        !includeHidden && game.hidden -> 0
        query.platformIds.isNotEmpty() && game.platformId !in query.platformIds -> 0
        !query.genreIds.all { GenreWords.matches(it, game.genreIds) } -> 0
        query.title.isEmpty() -> 1
        else -> {
            val scorer = prepared ?: PreparedTitle(query.title)
            val primary = scorer.score(key)
            maxOf(primary, alternateKeys.maxOfOrNull { if (it == key) primary else scorer.score(it) } ?: 0)
        }
    }

    /** Integer score of normalised [query] against a [titleKey]; 0 means no match. */
    fun score(query: String, title: String): Int = when {
        query.isEmpty() || title.isEmpty() -> 0
        query == title -> EXACT
        else -> PreparedTitle(query).score(title)
    }

    private fun isCjkCodePoint(cp: Int): Boolean =
        Character.isIdeographic(cp) ||
            cp in 0x3040..0x30FF || // Hiragana & Katakana
            cp in 0x31F0..0x31FF || // Katakana Phonetic Extensions
            cp in 0xAC00..0xD7AF || // Hangul Syllables
            cp in 0xFF66..0xFF9F    // Halfwidth Katakana

    private fun hasCjk(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (isCjkCodePoint(cp)) return true
        }
        return false
    }

    private class PreparedTitle(private val query: String) {
        private val prefix = "$query "
        private val words = query.split(' ')
        private val cjkQuery = hasCjk(query)
        private val sounds = words.map(SearchMatcher::soundKey)
        private val anySounds = sounds.any { it.length >= MIN_SOUND_KEY }
        private val allSounds = sounds.all { it.length >= MIN_SOUND_KEY }

        fun score(title: String): Int {
            if (query.isEmpty() || title.isEmpty()) return 0
            if (query == title) return EXACT
            val parts = title.split(' ')
            val extra = maxOf(0, parts.size - words.size)
            if (title.startsWith(prefix)) return PREFIX - extra
            if (parts.containsAll(words)) return ALL_WORDS - extra
            if (cjkQuery) {
                if (title.startsWith(query)) return PREFIX - extra
                if (words.all { it in title }) return ALL_WORDS - extra
            }
            // Short keys like "mr" for "mario" never count, even inside a mixed query.
            val titleSounds = if (anySounds) parts.map(SearchMatcher::soundKey) else emptyList()
            if (allSounds && titleSounds.containsAll(sounds)) return SOUND_ALIKE - extra
            var distance = 0
            for (i in words.indices) {
                val word = words[i]
                if (word in parts || (sounds[i].length >= MIN_SOUND_KEY && sounds[i] in titleSounds)) continue
                val limit = maxOf(1, word.length / 4)
                var best = limit + 1
                for (part in parts) {
                    // A length difference alone costs that many edits. Sound matches were checked first.
                    if (kotlin.math.abs(word.length - part.length) >= best) continue
                    best = minOf(best, edit(word, part, best))
                    if (best == 1) break // Exact spelling was already checked.
                }
                if (best > limit) return 0
                distance += best
            }
            return NEAR - distance * 10 - extra
        }
    }

    /** A fixed sound-alike key: c/k/q→k, ph→f, z→s, then vowels after the first letter and doubled letters removed. */
    internal fun soundKey(word: String): String {
        val s = word.replace("ph", "f")
        val out = StringBuilder()
        for ((i, raw) in s.withIndex()) {
            val c = when (raw) {
                'c', 'q' -> 'k'
                'z' -> 's'
                else -> raw
            }
            if (i > 0 && c in "aeiouy") continue
            if (out.isNotEmpty() && out.last() == c) continue
            out.append(c)
        }
        return out.toString()
    }

    private fun edit(a: String, b: String, cutoff: Int): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = row[0]
            row[0] = i
            var minimum = i
            for (j in 1..b.length) {
                val temp = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                minimum = minOf(minimum, row[j])
                prev = temp
            }
            // No continuation of an edit path can improve the smallest cost in its current row.
            if (minimum >= cutoff) return cutoff
        }
        return row[b.length]
    }
}
