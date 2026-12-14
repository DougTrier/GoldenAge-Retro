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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies CJK substring/prefix search, Latin diacritic folding without corrupting Japanese dakuten,
 * and supplementary Unicode code-point handling (DEF-05).
 */
class SearchUnicodeCjkTest {

    @Test
    fun cjkSubstringAndPrefixSearchMatchWithoutSpaces() {
        val title = SearchInterpreter.normalise("スーパーマリオブラザーズ")
        assertEquals("スーパーマリオブラザーズ", title)
        val prefix = SearchInterpreter.normalise("スーパーマリオ")
        val sub = SearchInterpreter.normalise("マリオ")
        assertTrue("Expected prefix match for CJK title", SearchMatcher.score(prefix, title) > 0)
        assertTrue("Expected substring match for CJK title", SearchMatcher.score(sub, title) > 0)
        assertTrue("Prefix should outrank non-prefix substring", SearchMatcher.score(prefix, title) > SearchMatcher.score(sub, title))
    }

    @Test
    fun latinDiacriticsFoldCleanlyForUnaccentedQueries() {
        assertEquals("epee", SearchInterpreter.normalise("Épée"))
        assertEquals("okami", SearchInterpreter.normalise("Ōkami"))
        assertEquals("ete", SearchInterpreter.normalise("Été"))
        assertTrue(SearchMatcher.score(SearchInterpreter.normalise("epee"), SearchInterpreter.normalise("Épée du Dragon")) > 0)
        assertTrue(SearchMatcher.score(SearchInterpreter.normalise("okami"), SearchInterpreter.normalise("Ōkami")) > 0)
    }

    @Test
    fun foldingLatinAccentsPreservesDistinctCyrillicLetters() {
        assertEquals("pokemon май мои", SearchInterpreter.normalise("Pokémon МАЙ МОИ"))
        assertEquals("май", SearchInterpreter.normalise("МАИ\u0306"))
        assertTrue(SearchMatcher.titleKey("Май") != SearchMatcher.titleKey("Маи"))
    }

    @Test
    fun supplementaryCjkCodePointsSurviveNormalisationWithoutSurrogateSplit() {
        val extB = "\uD840\uDC00" // U+20000 CJK Extension B ideograph
        val norm = SearchInterpreter.normalise("${extB}伝説")
        assertTrue("Supplementary ideograph preserved", norm.contains(extB))
        assertTrue(SearchMatcher.score(SearchInterpreter.normalise(extB), norm) > 0)
    }
}
