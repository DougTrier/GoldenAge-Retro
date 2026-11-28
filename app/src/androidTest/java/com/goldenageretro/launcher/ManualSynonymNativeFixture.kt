/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * The Manual's English phrase aliases on Android itself (baseline 177): the app's own resources, the real
 * `ManualSearchTopics` and `ManualSynonymTopics`, and Android's own Normalizer, Character and case mapping. No
 * activity, screen, setting, file, store, grant or network is touched.
 *
 * Every expected phrase and ranked answer is written out in the tests. The answers were worked out by the host
 * reference model `analysis/review177.py` (the reviewed 169/175 literal policy plus the 177 whole-phrase rule) over
 * the bundled English text, never by running this search.
 */
internal object ManualSynonymNativeFixture {
    /** The phrase search over [from]; a refused topics or alias catalog fails by name. */
    fun bundled(from: Resources = ManualSearchNativeFixture.resources): ManualSynonymSearch {
        val built = ManualSynonymTopics.catalog(from)
        assertTrue("prerequisite: the bundled phrase catalog is ready, but was $built",
            built is ManualSynonymCatalog.Ready)
        return (built as ManualSynonymCatalog.Ready).search
    }

    /**
     * The ids [query] matched, in order; any other answer fails by name. The October topics are left out unless
     * [withOctober], as in [ManualSearchNativeFixture.ids].
     */
    fun ids(search: ManualSynonymSearch, query: String, withOctober: Boolean = false): List<String> {
        val result = search.search(query)
        assertTrue("'$query' answers Matches, but was $result", result is ManualSearchResult.Matches)
        return (result as ManualSearchResult.Matches).topics.map { it.id }
            .filter { withOctober || it !in ManualSearchNativeFixture.OCTOBER }
    }

    /**
     * [id]'s phrases are exactly [phrases], and each answers exactly its expected ids. The case's own expected
     * answers must be one per phrase (baseline 177 C1), so an omitted answer cannot silently skip its phrase.
     */
    fun assertBinding(search: ManualSynonymSearch, id: String, phrases: List<String>, answers: List<List<String>>) {
        assertEquals("$id's case writes one expected answer for each phrase", phrases.size, answers.size)
        assertEquals("$id's phrases are the reviewed ones, in order", phrases, search.aliases[id])
        phrases.zip(answers).forEach { (phrase, expected) ->
            assertEquals("'$phrase' finds $expected", expected, ids(search, phrase))
        }
    }
}
