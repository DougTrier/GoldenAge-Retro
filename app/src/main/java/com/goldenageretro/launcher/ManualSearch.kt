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

/** One bundled help topic: a stable id, independent of its label, and its exact title and text. */
internal data class ManualTopic(val id: String, val title: String, val body: String)

/** Building the index: a ready index, or the one reason the catalog was refused; never an empty stand-in. */
internal sealed interface ManualCatalog {
    data class Ready(val index: ManualSearch) : ManualCatalog
    data class Invalid(val reason: ManualCatalogProblem) : ManualCatalog
}

internal enum class ManualCatalogProblem {
    TOO_MANY_TOPICS, BAD_ID, DUPLICATE_ID, MALFORMED_TEXT, BLANK_TITLE, TITLE_TOO_LONG, BODY_TOO_LONG, TOO_MUCH_TEXT,
}

/** A search's answer: no words to look for, a query too long or malformed, or the topics matching (maybe none). */
internal sealed interface ManualSearchResult {
    data object NoQuery : ManualSearchResult
    data object TooLong : ManualSearchResult
    data object InvalidQuery : ManualSearchResult
    data class Matches(val topics: List<ManualTopic>) : ManualSearchResult
}

/**
 * The bundled Manual's offline literal search (baseline 169; INV-49/50/52/130). Help text and queries are data, never
 * a query language, pattern, URL or command: words are runs of letters and digits after NFKC and root-locale lower
 * case, so quotes, punctuation and words such as OR or NEAR are only ever text. A topic matches when every distinct
 * query word is a whole word of its title or text; no prefixes, fuzziness, accent folding or synonyms. Matches rank an
 * exact title first (its whole word sequence, repeats included, is the query's distinct words in order), then topics
 * whose title holds every word, then the rest, each group in reading order, at most [MAX_RESULTS]. Searching reads
 * the index only: it opens, changes and dispatches nothing.
 */
internal class ManualSearch private constructor(topics: List<ManualTopic>) {
    /** The catalog in reading order, exactly as given. */
    val topics: List<ManualTopic> = Collections.unmodifiableList(ArrayList(topics))
    private val entries = this.topics.map { Entry(it, tokens(it.title), words(it.title) + words(it.body)) }

    /** A topic's whole title word sequence (repeats kept), and every distinct word of its title and text. */
    private class Entry(val topic: ManualTopic, val title: List<String>, val all: Set<String>)

    /** Freeze and validate the localized text now. A caller can build the word index later without Resources. */
    class Snapshot(source: List<ManualTopic>) {
        val topics: List<ManualTopic>
        private val problem: ManualCatalogProblem?

        init {
            val frozen = if (source.size > MAX_TOPICS) null else ArrayList(source)
            problem = if (frozen == null) ManualCatalogProblem.TOO_MANY_TOPICS else problemIn(frozen)
            topics = if (problem == null) Collections.unmodifiableList(checkNotNull(frozen)) else emptyList()
        }

        fun catalog(): ManualCatalog = if (problem == null) ManualCatalog.Ready(ManualSearch(topics))
        else ManualCatalog.Invalid(problem)
    }

    fun search(query: String): ManualSearchResult {
        val size = codePoints(query, MAX_QUERY)
        val wanted = if (size == null || size > MAX_QUERY) emptySet() else words(query)
        return when {
            size == null -> ManualSearchResult.InvalidQuery
            size > MAX_QUERY -> ManualSearchResult.TooLong
            wanted.isEmpty() -> ManualSearchResult.NoQuery
            else -> ManualSearchResult.Matches(ranked(wanted))
        }
    }

    /** Every topic holding all of [wanted], best first, ties in reading order, at most [MAX_RESULTS]; unmodifiable. */
    private fun ranked(wanted: Set<String>): List<ManualTopic> {
        val found = entries.withIndex().filter { (_, entry) -> entry.all.containsAll(wanted) }
            .sortedWith(compareByDescending<IndexedValue<Entry>> { score(it.value, wanted) }.thenBy { it.index })
            .take(MAX_RESULTS).map { it.value.topic }
        return Collections.unmodifiableList(ArrayList(found))
    }

    private fun score(entry: Entry, wanted: Set<String>) = when {
        entry.title == wanted.toList() -> EXACT_TITLE
        entry.title.containsAll(wanted) -> TITLE_HOLDS_ALL
        else -> TEXT_HOLDS_ALL
    }

    companion object {
        const val MAX_TOPICS = 128
        const val MAX_ID = 96
        const val MAX_TITLE = 256
        const val MAX_BODY = 16_384
        const val MAX_TEXT = 262_144
        const val MAX_QUERY = 512
        // Every matching topic is shown (decision 2, October 13); the bound only guards against a runaway catalog.
        const val MAX_RESULTS = 512
        private const val EXACT_TITLE = 3
        private const val TITLE_HOLDS_ALL = 2
        private const val TEXT_HOLDS_ALL = 1
        private val ID = Regex("[a-z][a-z0-9_.-]*")

        /** Checks every bound before copying anything, then indexes a snapshot of [topics]. */
        fun build(topics: List<ManualTopic>): ManualCatalog = Snapshot(topics).catalog()

        /** The first topic's problem, in reading order, or null; text is only totalled once a topic is in bounds. */
        private fun problemIn(snapshot: List<ManualTopic>): ManualCatalogProblem? {
            var total = 0
            val ids = HashSet<String>()
            return snapshot.firstNotNullOfOrNull { topic ->
                problem(topic) ?: if (!ids.add(topic.id)) ManualCatalogProblem.DUPLICATE_ID else {
                    total += topic.title.codePointCount(0, topic.title.length) +
                        topic.body.codePointCount(0, topic.body.length)
                    if (total > MAX_TEXT) ManualCatalogProblem.TOO_MUCH_TEXT else null
                }
            }
        }

        /**
         * A topic's first problem, cheapest and bounded checks first: the id (its length before its pattern), then the
         * title's bounded walk (malformed within the bound, then too long), and only then whether that bounded title
         * is blank; then the body's bounded walk. No string is walked past its bound + 1.
         */
        private fun problem(topic: ManualTopic): ManualCatalogProblem? =
            if (topic.id.length > MAX_ID || !ID.matches(topic.id)) ManualCatalogProblem.BAD_ID else titleProblem(topic)

        private fun titleProblem(topic: ManualTopic): ManualCatalogProblem? {
            val title = codePoints(topic.title, MAX_TITLE)
            return when {
                title == null -> ManualCatalogProblem.MALFORMED_TEXT
                title > MAX_TITLE -> ManualCatalogProblem.TITLE_TOO_LONG
                topic.title.isBlank() -> ManualCatalogProblem.BLANK_TITLE
                else -> bodyProblem(topic.body)
            }
        }

        private fun bodyProblem(body: String): ManualCatalogProblem? {
            val size = codePoints(body, MAX_BODY)
            return when {
                size == null -> ManualCatalogProblem.MALFORMED_TEXT
                size > MAX_BODY -> ManualCatalogProblem.BODY_TOO_LONG
                else -> null
            }
        }

        /**
         * [text]'s code points, counted no further than one past [bound] (so an over-long input is never walked or
         * copied whole), or null when it holds an unpaired surrogate within that span.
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

        /** The distinct words of [text], in order. */
        private fun words(text: String): Set<String> = LinkedHashSet(tokens(text))

        /** Every word of [text] in order, repeats kept: runs of letters and digits after NFKC and root lower case. */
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
