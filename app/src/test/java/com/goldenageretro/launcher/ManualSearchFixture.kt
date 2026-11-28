/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertTrue

/**
 * Small helpers for the Manual search host tests (baseline 169). Every bound and expected id in the tests is written
 * out literally; nothing here reads the index's own limits.
 */
internal object ManualSearchFixture {
    /** A Gothic letter (U+10330): one code point, two UTF-16 units. */
    const val GOTHIC_AHSA = "𐌰"

    fun topic(id: String, title: String, body: String = "") = ManualTopic(id, title, body)

    /** The ready index over [topics]; anything else fails by name. */
    fun ready(topics: List<ManualTopic>): ManualSearch {
        val built = ManualSearch.build(topics)
        assertTrue("prerequisite: the catalog is ready, but was $built", built is ManualCatalog.Ready)
        return (built as ManualCatalog.Ready).index
    }

    fun ready(vararg topics: ManualTopic) = ready(topics.toList())

    /** The refusal reason for [topics], or null when the catalog was accepted. */
    fun refusal(topics: List<ManualTopic>): ManualCatalogProblem? =
        (ManualSearch.build(topics) as? ManualCatalog.Invalid)?.reason

    /** The ids a search matched, in order; a search that did not answer Matches fails by name. */
    fun ids(index: ManualSearch, query: String): List<String> {
        val result = index.search(query)
        assertTrue("'$query' answers Matches, but was $result", result is ManualSearchResult.Matches)
        return (result as ManualSearchResult.Matches).topics.map { it.id }
    }

    /** [count] topics t0, t1, … whose titles and texts share the word [word]. */
    fun many(count: Int, word: String = "shared") = (0 until count).map { topic("t$it", "Topic $it $word", "Text $it") }
}
