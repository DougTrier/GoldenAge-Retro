/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryBrowseTitlesTest {
    @Test fun exactSourceLabelIsNotRewrittenIntoAnInferredTitle() {
        val titles=LibraryBrowseTitles("en-US")
        val original="Éclair Disc 2.cue"
        val title=titles.source(original)
        assertEquals(original,title.display)
        assertEquals("source-label",title.origin)
        assertEquals("éclair disc 2.cue",title.normalized)
        assertEquals("E",title.alphaGroup)
        assertEquals(0L,title.unknownOrder)
        assertNotNull(title.sortKey)
        assertTrue(titles.sortVersion.contains("icu"))
    }

    @Test fun nullAndEmptyRemainUnknownWhileWhitespaceIsStillAnExactLabel() {
        val titles=LibraryBrowseTitles("en-US")
        for(value in listOf(null,"")) {
            val title=titles.source(value)
            assertNull(title.display); assertEquals("unknown",title.origin)
            assertNull(title.normalized); assertNull(title.alphaGroup)
            assertNull(title.sortKey); assertEquals(1L,title.unknownOrder)
        }
        assertEquals(" ",titles.source(" ").display)
        assertEquals("#",titles.source(" ").alphaGroup)
    }

    @Test fun requestedInitialAlphabetHandlesDigitsAccentsOtherScriptsAndPunctuation() {
        val titles=LibraryBrowseTitles("en-US")
        assertEquals("7",titles.source("７ Wonders").alphaGroup)
        assertEquals("A",titles.source("A\u030Aland").alphaGroup)
        assertEquals("#",titles.source("日本語").alphaGroup)
        assertEquals("#",titles.source(".hidden.m3u").alphaGroup)
    }

    @Test fun duplicateDisplayNamesKeepEqualKeysForStableGameIdTieBreaking() {
        val titles=LibraryBrowseTitles("en-US")
        assertArrayEquals(titles.source("Same Title").sortKey,titles.source("Same Title").sortKey)
    }

    @Test fun malformedLocaleAndOversizedSourceRefuseBeforeIndexing() {
        for(locale in listOf("","not_a_locale","en-us")) try {
            LibraryBrowseTitles(locale); fail(locale)
        } catch(_: LibraryBrowseTitles.InvalidLocale) { }
        try { LibraryBrowseTitles("en-US").source("a".repeat(4_097)); fail("oversized") }
        catch(_: LibraryBrowseTitles.LimitReached) { }
    }

    /** INV-421: the browse files a title by the Library's one rule, so its group is the same in every language. */
    @Test fun aTitlesGroupIsTheLibrarysOneRuleInEveryLanguage() {
        for (tag in listOf("en-US","tr-TR","az-AZ","ja-JP")) {
            val titles=LibraryBrowseTitles(tag)
            for ((label,group) in listOf("iCarly" to "I","Ōkami" to "O","Ōkami" to "O","Ｍario" to "M",
                "ﬁfa Street" to "F","Тетрис" to "#")) {
                assertEquals("$label in $tag",group,titles.source(label).alphaGroup)
                assertEquals("$label in $tag",group,LibraryTitleInitial.latin(label)?.toString() ?: "#")
            }
        }
    }
}
