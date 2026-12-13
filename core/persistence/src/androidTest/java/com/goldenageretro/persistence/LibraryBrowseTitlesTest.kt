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

    @Test fun scanCacheKeepsExactUnicodeLabelsAndSortOrderWithinEachLocale() {
        val labels = listOf(null, "", " ", "I", "i", "İ", "ı", "Å", "A\u030A", "７", "ﬁ", "fi", "日本語", "🚀", "I")
        for (tag in listOf("en-US", "tr-TR", "sv-SE")) {
            val ordinary = LibraryBrowseTitles(tag)
            val scan = LibraryBrowseTitles.forScan(tag)
            assertEquals(0, scan.cachedScanTitleCount)
            labels.asReversed().forEach { scan.source(it) }
            for (label in labels) {
                val expected = ordinary.source(label)
                val actual = scan.source(label)
                assertEquals(expected.copy(sortKey = null), actual.copy(sortKey = null))
                // Exact bytes preserve SQLite BLOB order, including ties for equivalent forms.
                assertArrayEquals(expected.sortKey, actual.sortKey)
            }
            assertEquals(if (tag == "tr-TR") "ı" else "i", scan.source("I").normalized)
            assertEquals(labels.filterNotNull().filter(String::isNotEmpty).distinct().size, scan.cachedScanTitleCount)
            assertEquals(0, ordinary.cachedScanTitleCount)
            assertEquals(0, LibraryBrowseTitles.forScan(tag).cachedScanTitleCount)
        }
    }

    @Test fun scanCacheOwnsItsSortKeysAndEvictsAfterTwoPages() {
        val scan = LibraryBrowseTitles.forScan("en-US")
        val label = "Éclair"
        val expected = LibraryBrowseTitles("en-US").source(label)
        val first = checkNotNull(scan.source(label).sortKey)
        first.fill(0)
        val hit = checkNotNull(scan.source(label).sortKey)
        assertArrayEquals(expected.sortKey, hit)
        hit.fill(-1)
        assertArrayEquals(expected.sortKey, scan.source(label).sortKey)
        val limit = 2 * UnifiedLibrarySourceQueries.PAGE_SIZE
        repeat(limit - 1) { scan.source("Label $it") }
        assertEquals(limit, scan.cachedScanTitleCount)
        // A fresh equal string distinguishes the retained immutable display from a recomputed title.
        val equalLabel = String(label.toCharArray())
        assertSame(label, scan.source(equalLabel).display)
        scan.source("Overflow")
        assertEquals(limit, scan.cachedScanTitleCount)
        val recomputed = scan.source(equalLabel)
        assertSame(equalLabel, recomputed.display)
        assertArrayEquals(expected.sortKey, recomputed.sortKey)
        assertEquals(limit, scan.cachedScanTitleCount)
    }

    @Test fun scanCacheRejectsInvalidLocaleAndOversizedLabelsWithoutChangingValidEntries() {
        for (tag in listOf("", "en-us", "not_a_locale")) {
            val error = runCatching { LibraryBrowseTitles.forScan(tag) }.exceptionOrNull()
            assertTrue(error is LibraryBrowseTitles.InvalidLocale)
        }
        val scan = LibraryBrowseTitles.forScan("en-US")
        val original = scan.source("Valid")
        for (label in listOf("a".repeat(4097), "é".repeat(2049), "\uFDFA".repeat(1000))) {
            val error = runCatching { scan.source(label) }.exceptionOrNull()
            assertTrue(error is LibraryBrowseTitles.LimitReached)
            assertEquals(1, scan.cachedScanTitleCount)
            assertArrayEquals(original.sortKey, scan.source("Valid").sortKey)
        }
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
