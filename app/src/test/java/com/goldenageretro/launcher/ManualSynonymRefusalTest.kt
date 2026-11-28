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
import com.goldenageretro.launcher.ManualSearchFixture.many
import com.goldenageretro.launcher.ManualSynonymFixture.four
import com.goldenageretro.launcher.ManualSynonymFixture.ids
import com.goldenageretro.launcher.ManualSynonymFixture.never
import com.goldenageretro.launcher.ManualSynonymFixture.phrases
import com.goldenageretro.launcher.ManualSynonymFixture.readOnDemand
import com.goldenageretro.launcher.ManualSynonymFixture.ready
import com.goldenageretro.launcher.ManualSynonymFixture.refusal
import com.goldenageretro.launcher.ManualSynonymFixture.untouchable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the Manual's phrase aliases are refused, and what the search answers besides matches (baseline 177;
 * INV-48/49/50/130): each problem has its own reason and is found before anything is published, never an empty
 * stand-in; every bound is exact (128 topics, 16 phrases a topic, 512 in all, 256 code points a phrase, 32,768 in
 * all), counted in code points and checked before a list is copied or a string walked past its bound; unknown ids,
 * malformed, word-less and repeated phrases are refused; NoQuery, TooLong and InvalidQuery are the literal search's.
 * Input is read only as far as the answer needs (baseline 177 C1): an unknown topic's phrases are never read, and
 * nothing after the first problem is read; lists and entries that fail the case when read show it. Every bound and
 * reason is written out here, not read from the code.
 */
class ManualSynonymRefusalTest {
    private val unknown = ManualAliasProblem.UNKNOWN_ID

    // 01
    @Test fun aHundredAndTwentyEightTopicsAreAcceptedAndOneMoreIsRefusedByCount() {
        val index = ManualSearchFixture.ready(many(128))
        val full = (0 until 128).associate { "t$it" to listOf("phrase") }
        assertNull("128 topics are accepted", refusal(index, full))
        assertEquals("129 are refused by their count before any id is looked up", ManualAliasProblem.TOO_MANY_TOPICS,
            refusal(index, full + ("t128" to listOf("phrase"))))
    }

    // 02
    @Test fun anIdNotInTheCatalogIsRefused() {
        for (id in listOf("a.missing", "A.home", "a.home ", "")) {
            assertEquals("'$id' is no topic", unknown, refusal(mapOf(id to listOf("help"))))
            assertEquals("'$id' is refused without reading its phrase list", unknown,
                refusal(mapOf(id to untouchable(1, "an unknown topic's list"))))
            assertEquals("'$id' is refused without reading its entry's value", unknown,
                refusal(readOnDemand(id to never("an unknown topic's entry value"))))
        }
    }

    // 03
    @Test fun anOverlongIdIsUnknown() {
        assertEquals("an id longer than any topic's is unknown", unknown,
            refusal(mapOf("a." + "x".repeat(400) to listOf("help"))))
        assertEquals("its phrase list is never read", unknown,
            refusal(mapOf("a." + "x".repeat(400) to untouchable(17, "an overlong id's list"))))
        assertEquals("nor are the topics after it", unknown,
            refusal(readOnDemand("a." + "x".repeat(400) to never("its list"),
                "a.home" to never("a later topic's phrases"))))
    }

    // 04
    @Test fun sixteenPhrasesATopicAreAcceptedAndSeventeenRefused() {
        assertNull("16 are accepted", refusal(mapOf("a.home" to phrases(16, 10))))
        assertEquals("17 are refused", ManualAliasProblem.TOO_MANY_PHRASES, refusal(mapOf("a.home" to phrases(17, 10))))
        assertEquals("the topics after the refusal are never read", ManualAliasProblem.TOO_MANY_PHRASES,
            refusal(readOnDemand("a.home" to { phrases(17, 10) }, "a.voice" to never("a later topic's phrases"))))
    }

    // 05
    @Test fun fiveHundredAndTwelvePhrasesInAllAreAcceptedAndOneMoreRefused() {
        val index = ManualSearchFixture.ready(many(40))
        val full = (0 until 32).associate { "t$it" to phrases(16, 10, from = it * 16) }
        assertNull("512 in all are accepted", refusal(index, full))
        assertEquals("513 in all are refused", ManualAliasProblem.TOO_MANY_IN_ALL,
            refusal(index, full + ("t32" to listOf("one more"))))
        val suppliers = full.map { (id, list) -> id to { list } }.toTypedArray()
        assertEquals("the topic after the 513th phrase is never read", ManualAliasProblem.TOO_MANY_IN_ALL,
            refusal(index, readOnDemand(*suppliers, "t32" to { listOf("one more") }, "t33" to never("t33's phrases"))))
    }

    // 06
    @Test fun aPhraseOf256CodePointsIsAcceptedAnd257Refused() {
        assertNull("256 are accepted", refusal(mapOf("a.home" to phrases(1, 256))))
        assertEquals("257 are refused", ManualAliasProblem.PHRASE_TOO_LONG, refusal(mapOf("a.home" to phrases(1, 257))))
    }

    // 07
    @Test fun phraseLengthIsCountedInCodePoints() {
        assertNull("256 two-unit letters are 256 code points",
            refusal(mapOf("a.home" to listOf(GOTHIC_AHSA.repeat(256)))))
        assertEquals("257 are too long", ManualAliasProblem.PHRASE_TOO_LONG,
            refusal(mapOf("a.home" to listOf(GOTHIC_AHSA.repeat(257)))))
    }

    // 08
    @Test fun anUnpairedSurrogateIsMalformed() {
        for (phrase in listOf("second \uD800 screen", "\uDC00 screen", "screen \uD800")) {
            assertEquals("an unpaired surrogate is refused", ManualAliasProblem.MALFORMED_PHRASE,
                refusal(mapOf("a.home" to listOf(phrase))))
        }
    }

    // 09
    @Test fun aSurrogatePastTheBoundIsNeverReached() {
        assertEquals("past 256 code points the phrase is too long, whatever follows",
            ManualAliasProblem.PHRASE_TOO_LONG, refusal(mapOf("a.home" to listOf("a".repeat(257) + "\uD800"))))
        assertEquals("within the bound it is malformed", ManualAliasProblem.MALFORMED_PHRASE,
            refusal(mapOf("a.home" to listOf("a".repeat(255) + "\uD800"))))
    }

    // 10
    @Test fun phraseTextUpTo32768CodePointsInAllIsAcceptedAndOneMoreRefused() {
        val index = ManualSearchFixture.ready(many(9))
        val full = (0 until 8).associate { "t$it" to phrases(16, 256, from = it * 16) }
        assertNull("8 × 16 × 256 = 32,768 are accepted", refusal(index, full))
        assertEquals("one more code point is refused", ManualAliasProblem.TOO_MUCH_TEXT,
            refusal(index, full + ("t8" to listOf("b"))))
    }

    // 11
    @Test fun aPhraseWithoutWordsIsRefused() {
        for (phrase in listOf("", "   ", "!!! --", "…")) {
            assertEquals("'$phrase' has no words", ManualAliasProblem.EMPTY_PHRASE,
                refusal(mapOf("a.home" to listOf(phrase))))
        }
    }

    // 12
    @Test fun aTopicMayNotHoldTheSameWordsTwice() {
        for (pair in listOf(listOf("Second Screen", "second-screen"), listOf("ＳＤ card", "sd card"))) {
            assertEquals("$pair are the same words", ManualAliasProblem.DUPLICATE_PHRASE,
                refusal(mapOf("a.home" to pair)))
        }
        assertNull("talk and talk talk are different phrases", refusal(mapOf("a.home" to listOf("talk", "talk talk"))))
        assertEquals("a repeat in an earlier topic leaves later topics unread", ManualAliasProblem.DUPLICATE_PHRASE,
            refusal(readOnDemand("a.home" to { listOf("sd card", "SD-Card") },
                "a.art" to never("a later topic's phrases"))))
    }

    // 13
    @Test fun twoTopicsMayShareAPhrase() {
        val search = ready(linkedMapOf("a.home" to listOf("help"), "a.art" to listOf("help")))
        assertEquals("both are found, in reading order", listOf("a.home", "a.art"), ids(search, "help"))
    }

    // 14
    @Test fun theFirstProblemInOrderIsTheOneReported() {
        assertEquals("the empty phrase comes first", ManualAliasProblem.EMPTY_PHRASE,
            refusal(linkedMapOf("a.home" to listOf(""), "a.missing" to listOf("x"))))
        assertEquals("the unknown topic comes first", unknown,
            refusal(linkedMapOf("a.missing" to listOf("x"), "a.home" to listOf(""))))
        assertEquals("within a topic, the empty phrase first", ManualAliasProblem.EMPTY_PHRASE,
            refusal(mapOf("a.home" to listOf("", "\uD800"))))
        assertEquals("within a topic, the malformed phrase first", ManualAliasProblem.MALFORMED_PHRASE,
            refusal(mapOf("a.home" to listOf("\uD800", ""))))
        assertEquals("the empty phrase is reported and the later topic is never read", ManualAliasProblem.EMPTY_PHRASE,
            refusal(readOnDemand("a.home" to { listOf("") }, "a.voice" to never("a later topic's phrases"))))
        assertEquals("the unknown topic is reported and neither list is read", unknown,
            refusal(readOnDemand("a.missing" to never("the unknown topic's phrases"),
                "a.home" to never("a later topic's phrases"))))
        assertEquals("an accepted topic before the problem is read; the one after is not",
            ManualAliasProblem.EMPTY_PHRASE,
            refusal(readOnDemand("a.home" to { listOf("help") }, "a.art" to { listOf("!!!") },
                "a.voice" to never("a later topic's phrases"))))
    }

    // 15
    @Test fun aQueryWithoutWordsIsNoQuery() {
        val search = ready(mapOf("a.home" to listOf("help")))
        for (query in listOf("", "   ", "!!!", "“”")) {
            assertEquals("'$query' has nothing to look for", ManualSearchResult.NoQuery, search.search(query))
        }
    }

    // 16
    @Test fun aQueryOver512CodePointsIsTooLong() {
        val search = ready(mapOf("a.home" to listOf("help")))
        assertEquals("512 code points are searched", ManualSearchResult.Matches(emptyList()),
            search.search(GOTHIC_AHSA.repeat(512)))
        assertEquals("513 are too long", ManualSearchResult.TooLong, search.search(GOTHIC_AHSA.repeat(513)))
        assertEquals("a phrase after 512 code points is still too long", ManualSearchResult.TooLong,
            search.search(" ".repeat(511) + "help"))
    }

    // 17
    @Test fun aMalformedQueryIsInvalidEvenWhenItsWordsAreAPhrase() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        for (query in listOf("second \uD800screen", "second screen\uDC00")) {
            assertEquals("an unpaired surrogate is refused", ManualSearchResult.InvalidQuery, search.search(query))
        }
    }

    // 18
    @Test fun aRefusalIsAReasonNeverAnEmptySearch() {
        val index = four()
        val bad = listOf(mapOf("a.missing" to listOf("x")), mapOf("a.home" to listOf("")),
            mapOf("a.home" to listOf("x", "X")), mapOf("a.home" to listOf("\uD800")))
        for (aliases in bad) {
            val built = ManualSynonymSearch.build(index, aliases)
            assertTrue("$aliases is refused with a reason, not made ready",
                built is ManualSynonymCatalog.AliasesInvalid)
        }
        assertEquals("the literal index answers as before", listOf("a.screens", "a.art"),
            (index.search("screens") as ManualSearchResult.Matches).topics.map { it.id })
        val refused = ManualSynonymSearch.build(index, readOnDemand("a.missing" to never("an unknown topic's phrases"),
            "a.home" to never("a later topic's phrases")))
        assertEquals("a refusal before any phrase is read is still a reason",
            ManualSynonymCatalog.AliasesInvalid(unknown), refused)
    }

    // 19
    @Test fun countsAreCheckedBeforeAnythingIsRead() {
        val tooManyTopics = object : AbstractMap<String, List<String>>() {
            override val size: Int get() = 129
            override val entries: Set<Map.Entry<String, List<String>>> get() = throw AssertionError("topics were read")
        }
        assertEquals("129 topics are refused unread", ManualAliasProblem.TOO_MANY_TOPICS, refusal(tooManyTopics))
        val tooManyPhrases = object : AbstractList<String>() {
            override val size: Int get() = 17
            override fun get(index: Int): String = throw AssertionError("phrases were read")
        }
        assertEquals("17 phrases are refused unread", ManualAliasProblem.TOO_MANY_PHRASES,
            refusal(mapOf("a.home" to tooManyPhrases)))
        assertEquals("an unknown id comes before its list's count, which is never read", unknown,
            refusal(linkedMapOf("a.missing" to untouchable(17, "the unknown topic's list"),
                "a.home" to tooManyPhrases)))
    }

    // 20
    @Test fun lengthAndMalformationAreCheckedBeforeWords() {
        assertEquals("257 punctuation marks are too long, not word-less", ManualAliasProblem.PHRASE_TOO_LONG,
            refusal(mapOf("a.home" to listOf("!".repeat(257)))))
        assertEquals("malformed punctuation is malformed, not word-less", ManualAliasProblem.MALFORMED_PHRASE,
            refusal(mapOf("a.home" to listOf("!! \uD800 !!"))))
    }
}
