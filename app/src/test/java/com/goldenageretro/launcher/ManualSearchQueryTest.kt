/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ManualSearchFixture.GOTHIC_AHSA
import com.goldenageretro.launcher.ManualSearchFixture.ids
import com.goldenageretro.launcher.ManualSearchFixture.ready
import com.goldenageretro.launcher.ManualSearchFixture.topic
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Searching the Manual (baseline 169; INV-19/23/40/48/49/50/51/52/127/130/131): a query is literal text, never a
 * query language: empty or punctuation-only finds nothing to look for, quotes and OR are ordinary text, and SQL-like
 * input is only words. Words are whole, case-folded by the root locale whatever the device's, NFKC-equal, with accents
 * kept; every distinct word must appear in a topic's title or text. An exact title ranks first, then a title holding
 * every word, ties in reading order, at most 16. Searching changes nothing. Expectations are written out here.
 */
class ManualSearchQueryTest {
    private val help = ready(
        topic("manual.home", "Make yourself at home", "This help is stored on your device. No account is needed."),
        topic("manual.leaving", "Leaving a game", "Press Home at any time, or open the emulator's menu to quit."),
        topic("manual.arrange", "Arrange your screens", "Identify shows a large number on each screen."),
        topic("manual.keep", "Keep or Undo",
            "Choose Keep this layout to keep it. Undo brings the previous layout back."),
        topic("manual.remembering", "Remembering your choice…", "Your previous layout stays in use while remembered."),
        topic("manual.unconfirmed", "We couldn’t confirm your choice.",
            "The result is unknown. Check again only reads."),
        topic("manual.artwork", "Artwork from the platform menu", "Hide platform only changes the list."),
    )

    private fun answer(query: String) = help.search(query)

    // 01
    @Test fun anEmptyOrBlankQueryHasNothingToLookFor() {
        for (query in listOf("", " ", "\t\n  ", " ")) {
            assertEquals("'$query' has nothing to look for", ManualSearchResult.NoQuery, answer(query))
        }
    }

    // 02
    @Test fun aPunctuationOnlyQueryHasNothingToLookFor() {
        for (query in listOf("!!!", "\"\"", "'", "…", "’", "*", "--", "(*)", "\"\" ; --")) {
            assertEquals("'$query' has nothing to look for", ManualSearchResult.NoQuery, answer(query))
        }
    }

    // 03
    @Test fun aQueryOf512CodePointsIsSearched() {
        assertEquals("512 letters are searched and match nothing", emptyList<String>(), ids(help, "k".repeat(512)))
        val wide = GOTHIC_AHSA.repeat(512)
        assertEquals("prerequisite: 512 code points take 1,024 UTF-16 units", 1_024, wide.length)
        assertEquals("512 code points in 1,024 units are searched", emptyList<String>(), ids(help, wide))
    }

    // 04
    @Test fun aQueryOf513CodePointsIsTooLong() {
        assertEquals("513 letters are too long", ManualSearchResult.TooLong, answer("k".repeat(513)))
        assertEquals("513 spaces are too long, not empty", ManualSearchResult.TooLong, answer(" ".repeat(513)))
    }

    // 05
    @Test fun aMalformedQueryIsInvalidNotEmpty() {
        for (query in listOf("keep \uD800", "\uDC00", "undo\uD800x")) {
            assertEquals("an unpaired surrogate makes the query invalid", ManualSearchResult.InvalidQuery,
                answer(query))
        }
    }

    // 06
    @Test fun quotesAreOrdinaryText() {
        assertEquals("a quoted word is the word", listOf("manual.keep"), ids(help, "\"undo\""))
        assertEquals("single quotes are text too", listOf("manual.keep"), ids(help, "'undo'"))
        assertEquals("an unterminated quote is text", listOf("manual.keep"), ids(help, "\"undo"))
    }

    // 07
    @Test fun orIsALiteralWordNotAnOperator() {
        assertEquals("'keep OR undo' needs the word or as well", listOf("manual.keep"), ids(help, "keep OR undo"))
        assertEquals("OR never widens to either word", emptyList<String>(), ids(help, "undo OR artwork"))
        assertEquals("NEAR is a word", emptyList<String>(), ids(help, "keep NEAR undo"))
    }

    // 08
    @Test fun sqlLikeInputIsOnlyWords() {
        assertEquals("SQL-like text is only words, which match nothing here", emptyList<String>(),
            ids(help, "undo'; DROP TABLE topics; --"))
        assertEquals("the index is unchanged afterwards", listOf("manual.keep"), ids(help, "undo"))
        assertEquals("every topic is still there", 7, help.topics.size)
    }

    // 09
    @Test fun caseFoldingUsesTheRootLocaleWhateverTheDevicesIs() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val index = ready(topic("manual.identify", "IDENTIFY YOUR SCREENS"))
            assertEquals("a Turkish device still matches 'identify' to 'IDENTIFY'", listOf("manual.identify"),
                ids(index, "identify"))
            assertEquals("and 'IDENTIFY' to itself", listOf("manual.identify"), ids(index, "IDENTIFY"))
        } finally {
            Locale.setDefault(before)
        }
        assertEquals("the device's locale is restored", before, Locale.getDefault())
    }

    // 10
    @Test fun lettersBeyondTheBasicPlaneAreWholeWords() {
        val deseretUpper = "𐐀"
        val deseretLower = "𐐨"
        val index = ready(topic("manual.deseret", "Word $deseretLower$GOTHIC_AHSA here"))
        assertEquals("an upper-case Deseret letter finds its lower case", listOf("manual.deseret"),
            ids(index, "$deseretUpper$GOTHIC_AHSA"))
        assertEquals("half the word is not the word", emptyList<String>(), ids(index, deseretLower))
    }

    // 11
    @Test fun compatibilityFormsMatchTheirPlainEquals() {
        val index = ready(topic("manual.file", "Your ﬁle", "ＫＥＥＰ it ① time"))
        assertEquals("the ﬁ ligature is fi", listOf("manual.file"), ids(index, "file"))
        assertEquals("full-width letters are plain", listOf("manual.file"), ids(index, "keep"))
        assertEquals("a circled one is 1", listOf("manual.file"), ids(index, "1"))
    }

    // 12
    @Test fun accentsAreKeptDistinct() {
        val index = ready(topic("manual.cafe", "Café"), topic("manual.plain", "Cafe"))
        assertEquals("café finds only café", listOf("manual.cafe"), ids(index, "café"))
        assertEquals("cafe finds only cafe", listOf("manual.plain"), ids(index, "cafe"))
        assertEquals("a decomposed é is the same café", listOf("manual.cafe"), ids(index, "cafe\u0301"))
    }

    // 13
    @Test fun everyWordMustAppearInTitleOrText() {
        assertEquals("one word in the title and one in the text match together", listOf("manual.arrange"),
            ids(help, "arrange identify"))
        assertEquals("a word found nowhere excludes the topic", emptyList<String>(), ids(help, "arrange artwork"))
    }

    // 14
    @Test fun onlyWholeWordsMatch() {
        assertEquals("a prefix is not a word", emptyList<String>(), ids(help, "rememb"))
        assertEquals("a word inside another is not a word", emptyList<String>(), ids(help, "art"))
        assertEquals("the whole word matches", listOf("manual.artwork"), ids(help, "artwork"))
    }

    // 15
    @Test fun aRepeatedWordCountsOnce() =
        assertEquals("'undo undo UNDO' is 'undo'", ids(help, "undo"), ids(help, "undo undo UNDO"))

    // 16
    @Test fun anExactTitleRanksFirst() {
        val index = ready(topic("manual.a", "Undo and keep", "keep or undo"), topic("manual.b", "Keep or Undo first"),
            topic("manual.c", "Keep or Undo"))
        assertEquals("the exact title first, then titles holding every word, in reading order",
            listOf("manual.c", "manual.b", "manual.a"), ids(index, "keep or undo"))
        val repeated = ready(topic("manual.twice", "Keep Keep"), topic("manual.once", "Keep"))
        assertEquals("a title saying a word twice is not exactly that word", listOf("manual.once", "manual.twice"),
            ids(repeated, "keep"))
        val reordered = ready(topic("manual.reordered", "Undo or Keep"), topic("manual.ordered", "Keep, or Undo!"))
        assertEquals("an exact title has the query's words in the query's order", listOf("manual.ordered",
            "manual.reordered"), ids(reordered, "keep or undo"))
    }

    // 17
    @Test fun aTitleHoldingEveryWordRanksAboveText() {
        val index = ready(topic("manual.text", "Layouts", "previous layout comes back"),
            topic("manual.title", "Previous layout back", "nothing more"))
        assertEquals("the title holding every word comes before the text holding them",
            listOf("manual.title", "manual.text"), ids(index, "previous layout"))
    }

    // 18
    @Test fun tiesKeepReadingOrder() {
        val index = ready(topic("manual.z", "Zed", "layout"), topic("manual.a", "Aye", "layout"),
            topic("manual.m", "Em", "layout"))
        assertEquals("equal matches stay in reading order, not by id or title",
            listOf("manual.z", "manual.a", "manual.m"), ids(index, "layout"))
    }

    // 19
    // Decision 2 (October 13): every matching topic is shown; the old cut-off at sixteen is gone.
    @Test fun everyMatchIsReturnedInReadingOrder() {
        val index = ready(ManualSearchFixture.many(20))
        assertEquals("all twenty in reading order", (0 until 20).map { "t$it" }, ids(index, "shared"))
    }

    // 20
    @Test fun searchingChangesNothingAndRepeatsTheSame() {
        val first = answer("layout")
        answer("zzz unknown")
        answer("!!!")
        answer("k".repeat(513))
        assertEquals("a repeated search answers the same", first, answer("layout"))
        val keep = help.topics.single { it.id == "manual.keep" }
        val found = (help.search("undo") as ManualSearchResult.Matches).topics.single()
        assertSame("a match is the catalog's own topic", keep, found)
        assertEquals("an unknown word matches nothing, which is not 'nothing to look for'", emptyList<String>(),
            ids(help, "zzz"))
    }
}
