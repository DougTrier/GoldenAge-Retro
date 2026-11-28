/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ManualSearchFixture.topic
import org.junit.Assert.assertTrue

/**
 * Small helpers for the Manual phrase-alias host tests (baseline 177). The four-topic catalog and every bound and
 * expected id in the tests are written out literally; nothing here reads the search's own limits or output.
 */
internal object ManualSynonymFixture {
    /** Four topics in reading order: a.home, a.screens, a.voice, a.art. */
    val FOUR = listOf(
        topic("a.home", "Welcome", "Start here."),
        topic("a.screens", "Arrange screens", "Identify each screen by number."),
        topic("a.voice", "Voice search", "Hold the button and talk."),
        topic("a.art", "Artwork", "Covers and screens for games."),
    )

    /** The literal index over [FOUR]. */
    fun four(): ManualSearch = ManualSearchFixture.ready(FOUR)

    /** The ready phrase search over [index] and [aliases]; anything else fails by name. */
    fun ready(index: ManualSearch, aliases: Map<String, List<String>>): ManualSynonymSearch {
        val built = ManualSynonymSearch.build(index, aliases)
        assertTrue("prerequisite: the aliases are ready, but were $built", built is ManualSynonymCatalog.Ready)
        return (built as ManualSynonymCatalog.Ready).search
    }

    fun ready(aliases: Map<String, List<String>>) = ready(four(), aliases)

    /** The alias refusal for [aliases] over [index], or null when they were accepted. */
    fun refusal(index: ManualSearch, aliases: Map<String, List<String>>): ManualAliasProblem? =
        (ManualSynonymSearch.build(index, aliases) as? ManualSynonymCatalog.AliasesInvalid)?.reason

    fun refusal(aliases: Map<String, List<String>>) = refusal(four(), aliases)

    /** The ids a search matched, in order; a search that did not answer Matches fails by name. */
    fun ids(search: ManualSynonymSearch, query: String): List<String> {
        val result = search.search(query)
        assertTrue("'$query' answers Matches, but was $result", result is ManualSearchResult.Matches)
        return (result as ManualSearchResult.Matches).topics.map { it.id }
    }

    /**
     * A map over [pairs], in order, whose phrase lists are produced only when an entry's value is read: a supplier
     * from [never] fails the case by name if its entry is read at all (baseline 177 C1).
     */
    fun readOnDemand(vararg pairs: Pair<String, () -> List<String>>): Map<String, List<String>> =
        object : AbstractMap<String, List<String>>() {
            override val entries: Set<Map.Entry<String, List<String>>> = pairs.mapTo(LinkedHashSet()) { (id, supply) ->
                object : Map.Entry<String, List<String>> {
                    override val key: String = id
                    override val value: List<String> get() = supply()
                }
            }
        }

    /** A phrase-list supplier that must never be called: reading it fails the case, naming [what]. */
    fun never(what: String): () -> List<String> = { throw AssertionError("$what was read") }

    /** A phrase list of [size] that fails the case, naming [what], if anything reads its size or a phrase. */
    fun untouchable(size: Int, what: String): List<String> = object : AbstractList<String>() {
        override val size: Int get() = throw AssertionError("$what's size was read (it holds $size)")
        override fun get(index: Int): String = throw AssertionError("$what's phrase $index was read")
    }

    /** [count] distinct phrases of exactly [length] code points: "w<n> " then letter a. */
    fun phrases(count: Int, length: Int, from: Int = 0) = (from until from + count).map {
        val head = "w$it "
        head + "a".repeat(length - head.length)
    }
}
