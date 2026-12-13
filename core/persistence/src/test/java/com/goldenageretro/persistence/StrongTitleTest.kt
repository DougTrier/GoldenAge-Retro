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
import org.junit.Test

class StrongTitleTest {
    @Test fun literalShortcutAgreesWithFullScoringAcrossNormalizedKeysAndAliases() {
        val queries = listOf(
            "", "!!!", "Mario", "mario mario", "kart mario", "maria", "market night", "racer",
            "phone", "phone dash", "go to settings", "ＧＯ—ＴＯ Settings", "USA", "cloud & sky",
        )
        val titles = listOf(
            "", "Super Mario Kart (USA)", "Mario Golf", "Night Market Racer", "Fone Dash",
            "Cloud & Sky", "Go To Settings", "Go To Setting", "Kart",
        )
        for (title in titles) {
            val game = SearchGame("id", title, "gba", alternateTitles = listOf("Launch Pad [Europe]"))
            val pool = SearchPool(listOf(game))
            for (query in queries + listOf("launch", "launch pad europe", "Europe")) {
                val key = SearchInterpreter.normalise(query)
                val expected = pool.keySet.any { SearchMatcher.score(key, it) > SearchMatcher.SOUND_ALIKE }
                assertEquals("$query / $title", expected, SearchInterpreter.isStrongTitle(query, pool))
            }
        }
    }

    @Test fun prefixAndAllWordsKeepTheirDifferentStrictPenaltyBoundaries() {
        for (extra in listOf(199, 200, 299, 300)) {
            val padding = "word ".repeat(extra)
            for (title in listOf("mario " + padding.trim(), padding + "mario")) {
                val pool = SearchPool(listOf(SearchGame("id", title, "nds")))
                val expected = SearchMatcher.score("mario", title) > SearchMatcher.SOUND_ALIKE
                assertEquals("$extra / ${title.take(5)}", expected, SearchInterpreter.isStrongTitle("Mario", pool))
            }
        }
    }
}
