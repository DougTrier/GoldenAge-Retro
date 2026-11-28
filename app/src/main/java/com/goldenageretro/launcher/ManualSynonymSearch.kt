/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.text.Normalizer
import java.util.Collections
import java.util.Locale

/** Building the phrase aliases: a ready search, or the one reason the topics or the aliases were refused. */
internal sealed interface ManualSynonymCatalog {
    data class Ready(val search: ManualSynonymSearch) : ManualSynonymCatalog

    /** The literal catalog itself was refused; no alias search is built over it. */
    data class TopicsInvalid(val reason: ManualCatalogProblem) : ManualSynonymCatalog

    data class AliasesInvalid(val reason: ManualAliasProblem) : ManualSynonymCatalog
}

internal enum class ManualAliasProblem {
    TOO_MANY_TOPICS, UNKNOWN_ID, TOO_MANY_PHRASES, TOO_MANY_IN_ALL, MALFORMED_PHRASE, PHRASE_TOO_LONG, TOO_MUCH_TEXT,
    EMPTY_PHRASE, DUPLICATE_PHRASE,
}

/**
 * The bundled Manual's reviewed task phrases over its literal search (baseline 177; INV-09/48/50/130). A phrase is
 * an exact whole question someone may type, bound to existing topic ids: a query finds the phrase's topics only when
 * its whole ordered word sequence, repeats kept, is the phrase's, under the literal search's own words (NFKC, root
 * lower case, runs of letters and digits). Nothing else widens: no word replacement, partial phrase, prefix,
 * fuzziness, accent folding or chaining one alias into another. The literal answer comes first, unchanged; topics
 * found only by a phrase follow in reading order, each id once, at most [ManualSearch.MAX_RESULTS] in all. NoQuery,
 * TooLong and InvalidQuery are the literal search's own. No topic's title or text changes, and searching opens,
 * changes and dispatches nothing.
 */
internal class ManualSynonymSearch private constructor(
    private val index: ManualSearch,
    checked: List<Pair<String, List<String>>>,
) {
    /** The aliases as given, topic by topic in the order given; unmodifiable. */
    val aliases: Map<String, List<String>> = Collections.unmodifiableMap(checked.associateTo(LinkedHashMap()) {
        (id, phrases) -> id to Collections.unmodifiableList(ArrayList(phrases))
    })

    /** Each phrase's whole word sequence, and the reading positions of the topics it names, in reading order. */
    private val byPhrase: Map<List<String>, List<Int>> = phrasePositions(index, checked)

    fun search(query: String): ManualSearchResult {
        val literal = index.search(query)
        val named = (literal as? ManualSearchResult.Matches)?.let { byPhrase[tokens(query)] }
        return if (literal !is ManualSearchResult.Matches || named == null) literal
        else ManualSearchResult.Matches(withAliases(literal.topics, named))
    }

    /** [literal] unchanged, then the topics at [named] it lacks, in reading order, at most the result limit. */
    private fun withAliases(literal: List<ManualTopic>, named: List<Int>): List<ManualTopic> {
        val combined = ArrayList(literal)
        val seen = literal.mapTo(HashSet()) { it.id }
        for (position in named) {
            val topic = index.topics[position]
            if (combined.size < ManualSearch.MAX_RESULTS && seen.add(topic.id)) combined += topic
        }
        return Collections.unmodifiableList(combined)
    }

    companion object {
        const val MAX_TOPICS = 128
        const val MAX_PHRASES = 16
        const val MAX_ALL_PHRASES = 512
        const val MAX_PHRASE = 256
        const val MAX_TEXT = 32_768

        /**
         * Checks every alias before publishing anything, reading the input only as far as needed: the topic count
         * before any entry, then entry by entry in the order given, each topic's id before its phrase list, the
         * list's size before copying it, then each copied phrase in order; nothing after the first problem is read.
         * Builds over [index], an already ready literal search, which is used unchanged; a refusal publishes nothing.
         */
        fun build(index: ManualSearch, aliases: Map<String, List<String>>): ManualSynonymCatalog {
            val checked = if (aliases.size > MAX_TOPICS) null else ArrayList<Pair<String, List<String>>>()
            val problem =
                if (checked == null) ManualAliasProblem.TOO_MANY_TOPICS else problemIn(index, aliases, checked)
            return if (problem == null) ManualSynonymCatalog.Ready(ManualSynonymSearch(index, checkNotNull(checked)))
            else ManualSynonymCatalog.AliasesInvalid(problem)
        }

        /**
         * The first topic's problem in the order given, or null; each accepted topic's copy is added to [checked]. The
         * entries are visited one at a time and the visit stops at the first problem, so later entries stay unread.
         */
        private fun problemIn(index: ManualSearch, aliases: Map<String, List<String>>,
            checked: MutableList<Pair<String, List<String>>>): ManualAliasProblem? {
            val ids = index.topics.mapTo(HashSet()) { it.id }
            val tally = Tally()
            return aliases.entries.firstNotNullOfOrNull { entryProblem(it, ids, tally, checked) }
        }

        /**
         * One topic's first problem: an unknown id (its phrase list never read), too many phrases (counted before the
         * list is copied), too many in all, then each copied phrase's. An accepted topic's copy is added to [checked].
         */
        private fun entryProblem(entry: Map.Entry<String, List<String>>, ids: Set<String>, tally: Tally,
            checked: MutableList<Pair<String, List<String>>>): ManualAliasProblem? {
            val id = entry.key
            val known = id.length <= ManualSearch.MAX_ID && id in ids
            val phrases = if (known) entry.value else null
            val copy = if (phrases == null || phrases.size > MAX_PHRASES) null else ArrayList(phrases)
            val problem = when {
                !known -> ManualAliasProblem.UNKNOWN_ID
                copy == null -> ManualAliasProblem.TOO_MANY_PHRASES
                tally.morePhrases(copy.size) > MAX_ALL_PHRASES -> ManualAliasProblem.TOO_MANY_IN_ALL
                else -> HashSet<List<String>>().let { seen ->
                    copy.firstNotNullOfOrNull { phraseProblem(it, tally) ?: duplicate(it, seen) }
                }
            }
            if (problem == null) checked += id to checkNotNull(copy)
            return problem
        }

        /** Running totals across every topic's phrases. */
        private class Tally {
            var phrases = 0
            var text = 0

            /** Counts [count] more phrases and answers the new total. */
            fun morePhrases(count: Int): Int {
                phrases += count
                return phrases
            }
        }

        /** A phrase's bounded walk (malformed, then too long), the running text total, then whether it has words. */
        private fun phraseProblem(phrase: String, tally: Tally): ManualAliasProblem? {
            val size = codePoints(phrase, MAX_PHRASE)
            if (size != null && size <= MAX_PHRASE) tally.text += size
            return when {
                size == null -> ManualAliasProblem.MALFORMED_PHRASE
                size > MAX_PHRASE -> ManualAliasProblem.PHRASE_TOO_LONG
                tally.text > MAX_TEXT -> ManualAliasProblem.TOO_MUCH_TEXT
                tokens(phrase).isEmpty() -> ManualAliasProblem.EMPTY_PHRASE
                else -> null
            }
        }

        private fun duplicate(phrase: String, seen: MutableSet<List<String>>): ManualAliasProblem? =
            if (seen.add(tokens(phrase))) null else ManualAliasProblem.DUPLICATE_PHRASE

        private fun phrasePositions(index: ManualSearch,
            checked: List<Pair<String, List<String>>>): Map<List<String>, List<Int>> {
            val position = index.topics.withIndex().associate { it.value.id to it.index }
            val found = HashMap<List<String>, MutableSet<Int>>()
            for ((id, phrases) in checked) {
                for (phrase in phrases) found.getOrPut(tokens(phrase)) { sortedSetOf() } += checkNotNull(position[id])
            }
            return found.mapValues { (_, positions) -> Collections.unmodifiableList(ArrayList(positions)) }
        }

        /**
         * [text]'s code points, counted no further than one past [bound], or null when it holds an unpaired surrogate
         * within that span: the literal search's own bounded walk, repeated here so that file stays unchanged.
         */
        private fun codePoints(text: String, bound: Int): Int? {
            var count = 0
            var at = 0
            var malformed = false
            while (!malformed && at < text.length && count <= bound) {
                val unit = text[at]
                val paired = Character.isHighSurrogate(unit) && at + 1 < text.length &&
                    Character.isLowSurrogate(text[at + 1])
                malformed = Character.isSurrogate(unit) && !paired
                at += if (paired) 2 else 1
                count++
            }
            return if (malformed) null else count
        }

        /**
         * Every word of [text] in order, repeats kept: runs of letters and digits after NFKC and root lower case, the
         * literal search's own words, repeated here so that file stays unchanged.
         */
        private fun tokens(text: String): List<String> {
            val normal = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            val found = ArrayList<String>()
            val word = StringBuilder()
            var at = 0
            while (at < normal.length) {
                val point = normal.codePointAt(at)
                if (Character.isLetterOrDigit(point)) word.appendCodePoint(point)
                else if (word.isNotEmpty()) { found += word.toString(); word.setLength(0) }
                at += Character.charCount(point)
            }
            if (word.isNotEmpty()) found += word.toString()
            return found
        }
    }
}
