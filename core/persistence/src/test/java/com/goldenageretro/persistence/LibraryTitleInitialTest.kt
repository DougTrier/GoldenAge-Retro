/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Library's one A to Z rule (IMPLEMENTATION-BASELINE-509, INV-421): the letter a title is filed under never depends
 * on the phone's language or on the Unicode form its name arrived in. Titles are explicit inputs.
 */
class LibraryTitleInitialTest {
    /** INV-421: "iCarly" is I on a Turkish or Azeri phone too, where upper-casing i gives a dotted capital (JDK-6208680). */
    @Test fun aTitlesLetterNeverDependsOnThePhonesLanguage() {
        val saved = Locale.getDefault()
        try {
            for (tag in listOf("tr-TR", "az-AZ", "lt-LT", "en-US")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, 'I', LibraryTitleInitial.latin("iCarly"))
                assertEquals(tag, 'I', LibraryTitleInitial.latin("Ice Climber"))
                assertEquals(tag, 'Z', LibraryTitleInitial.latin("zelda"))
            }
        } finally {
            Locale.setDefault(saved)
        }
    }

    /**
     * INV-421: a name stored precomposed and the same name stored decomposed (as some computers hand file names over)
     * share one letter, and compatibility forms (fullwidth, ligatures) are filed under the letter they stand for.
     */
    @Test fun canonicalAndCompatibilityFormsOfOneNameShareItsLetter() {
        val cases = listOf("Ōkami" to 'O', "Ōkami" to 'O', "Éclair" to 'E', "Éclair" to 'E',
            "Åland" to 'A', "Åland" to 'A', "Ｍario" to 'M', "ﬁfa Street" to 'F', "ßeta" to 'S',
            "éclair" to 'E')
        for ((title, letter) in cases) assertEquals(title, letter, LibraryTitleInitial.latin(title))
    }

    /**
     * INV-421: anything but a Latin letter has none, so it goes under #: digits, other scripts (a Cyrillic Т that looks
     * like a T is not one), symbols, a leading combining mark, an empty name and a broken one, without throwing.
     */
    @Test fun anythingButALatinLetterHasNone() {
        for (title in listOf("007", "７ Wonders", "東方", "Тетрис",
            "Δelta", "🎮 Party", "́abc", ".hidden.m3u", "", " ", "\uD800x")) {
            assertNull(title, LibraryTitleInitial.latin(title))
        }
    }
}
