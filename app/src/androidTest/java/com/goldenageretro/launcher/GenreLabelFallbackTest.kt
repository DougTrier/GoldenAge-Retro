/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline452 Task3 (INV-152/164/166/332): canonical genre labels resolve to the accepted English fallback under
 * en-US, tr-TR, az-AZ, de-DE and ja-JP configuration contexts made with createConfigurationContext. The system locale
 * is never changed. The 45 ID/label pairs are frozen literals copied from the accepted baseline141 values/strings.xml
 * definitions; no expected value comes from the production mapper or another resource lookup. English fallback and
 * configuration-context evidence only: not translation approval, pseudolocale, UI or system-locale qualification.
 */
@RunWith(AndroidJUnit4::class)
class GenreLabelFallbackTest {
    private val tags = listOf("en-US", "tr-TR", "az-AZ", "de-DE", "ja-JP")

    /** Accepted catalog order with its literal English label, independently enumerated. */
    private val accepted = listOf(
        "action" to "Action",
        "beat-em-up" to "Beat ’em up",
        "hack-and-slash" to "Hack and slash",
        "adventure" to "Adventure",
        "point-and-click" to "Point and click",
        "action-adventure" to "Action adventure",
        "visual-novel" to "Visual novel",
        "fighting" to "Fighting",
        "platform" to "Platform games",
        "shooter" to "Shooting",
        "shoot-em-up" to "Shoot ’em up",
        "first-person-shooter" to "First-person shooter",
        "light-gun" to "Light gun",
        "run-and-gun" to "Run and gun",
        "racing" to "Racing and driving",
        "kart-racing" to "Kart racing",
        "sports" to "Sports",
        "football" to "Football / soccer",
        "american-football" to "American football",
        "basketball" to "Basketball",
        "baseball" to "Baseball",
        "golf" to "Golf",
        "tennis" to "Tennis",
        "hockey" to "Hockey",
        "wrestling" to "Wrestling",
        "boxing" to "Boxing",
        "skating" to "Skating",
        "role-playing" to "Role-playing games",
        "action-rpg" to "Action role-playing",
        "tactical-rpg" to "Tactical role-playing",
        "dungeon-crawler" to "Dungeon crawler",
        "strategy" to "Strategy",
        "real-time-strategy" to "Real-time strategy",
        "turn-based-strategy" to "Turn-based strategy",
        "puzzle" to "Puzzle",
        "simulation" to "Simulation",
        "flight" to "Flight simulation",
        "life-sim" to "Life simulation",
        "music" to "Music and rhythm",
        "pinball" to "Pinball",
        "board-card" to "Board and card games",
        "casino" to "Casino",
        "party" to "Party",
        "educational" to "Educational",
        "compilation" to "Compilation",
    )

    private val unavailable = "Genre unavailable"

    /** [check] with resources of a configuration context for each tag; the system configuration is untouched. */
    private fun inEachConfiguration(check: (String, Resources) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val system = Locale.getDefault()
        for (tag in tags) {
            val configuration = Configuration(target.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val resources = target.createConfigurationContext(configuration).resources
            assertEquals("configuration context uses $tag", tag, resources.configuration.locales[0].toLanguageTag())
            check(tag, resources)
        }
        assertEquals("process default untouched", system, Locale.getDefault())
    }

    @Test fun everyAcceptedCanonicalIdHasItsLiteralEnglishLabelInEveryConfiguration() {
        assertEquals("independent table size", 45, accepted.size)
        assertEquals("independent IDs are distinct", 45, accepted.map { it.first }.toSet().size)
        assertEquals("catalog order and membership", accepted.map { it.first }, GenreLabels.rows.map { it.id })
        inEachConfiguration { tag, resources ->
            for ((id, label) in accepted) {
                assertEquals("$tag $id", label, resources.getString(GenreLabels.resource(id)))
                assertEquals("$tag $id choice", label, GenreLabels.choice(resources, listOf(id)))
            }
        }
    }

    @Test fun unknownAndHostileLookingIdsAreNeverShownAndResolveToGenreUnavailable() {
        val hostile = listOf("", " ", "unknown", "RACING", "Racing", "racıng", "İ", "racing ", " racing",
            "racing\u0000", "kart racing", "kart_racing", "genre_label_racing", "../racing", "<b>racing</b>",
            "%1\$s", "run-and-gun\n", "x".repeat(65))
        inEachConfiguration { tag, resources ->
            for (id in hostile) {
                assertEquals("$tag [$id]", R.string.genre_label_unavailable, GenreLabels.resource(id))
                assertEquals("$tag [$id]", unavailable, resources.getString(GenreLabels.resource(id)))
                assertEquals("$tag [$id] choice", unavailable, GenreLabels.choice(resources, listOf(id)))
            }
        }
    }

    @Test fun resetExplicitEmptyAndMultiChoiceKeepTheirLiteralFallbacks() {
        inEachConfiguration { tag, resources ->
            assertEquals("$tag reset", "Use metadata", GenreLabels.choice(resources, null))
            assertEquals("$tag explicit empty", "No genre", GenreLabels.choice(resources, emptyList()))
            assertEquals("$tag multi", "Kart racing, Genre unavailable",
                GenreLabels.choice(resources, listOf("kart-racing", "not-a-genre")))
            assertEquals("$tag order kept", "Racing and driving, Platform games, Fighting",
                GenreLabels.choice(resources, listOf("racing", "platform", "fighting")))
        }
    }
}
