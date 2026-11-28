/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ManualSearchFixture.many
import com.goldenageretro.launcher.ManualSearchFixture.topic
import com.goldenageretro.launcher.ManualSynonymFixture.FOUR
import com.goldenageretro.launcher.ManualSynonymFixture.four
import com.goldenageretro.launcher.ManualSynonymFixture.ids
import com.goldenageretro.launcher.ManualSynonymFixture.readOnDemand
import com.goldenageretro.launcher.ManualSynonymFixture.ready
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * How the Manual's phrase aliases match (baseline 177; INV-09/48/49/50/52/130): only a query whose whole ordered word
 * sequence, repeats kept, is a phrase's finds that phrase's topics; the literal answer comes first and unchanged, then
 * phrase-only topics in reading order, each once, at most 16 in all. Parts, longer queries, other orders, prefixes,
 * accents and chained aliases find nothing more; snapshots and answers cannot be changed. Every expected list was
 * worked out by hand from the four-topic catalog in `ManualSynonymFixture`.
 */
class ManualSynonymMatchTest {
    // 01
    @Test fun aWholePhraseFindsItsTopic() {
        val search = ready(mapOf("a.screens" to listOf("second screen")))
        assertEquals("'second screen' finds Arrange screens", listOf("a.screens"), ids(search, "second screen"))
    }

    // 02
    @Test fun theLiteralAnswerComesFirstThenThePhraseOnlyTopic() {
        val search = ready(mapOf("a.home" to listOf("screens")))
        assertEquals("title holder, then text holder, then the phrase's topic", listOf("a.screens", "a.art", "a.home"),
            ids(search, "screens"))
    }

    // 03
    @Test fun phraseOnlyTopicsFollowReadingOrderNotTableOrder() {
        val search = ready(linkedMapOf("a.art" to listOf("lost"), "a.home" to listOf("lost")))
        assertEquals("home reads before artwork", listOf("a.home", "a.art"), ids(search, "lost"))
    }

    // 04
    @Test fun aTopicFoundBothWaysAppearsOnceAtItsLiteralPlace() {
        val search = ready(mapOf("a.art" to listOf("screens"), "a.screens" to listOf("screens")))
        assertEquals("each id once, literal order kept", listOf("a.screens", "a.art"), ids(search, "screens"))
    }

    // 05
    @Test fun aPartOfAPhraseFindsNothingMore() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        assertEquals("'second' alone is no phrase and no word", emptyList<String>(), ids(search, "second"))
        assertEquals("'screen' alone finds only its literal topic", listOf("a.screens"), ids(search, "screen"))
    }

    // 06
    @Test fun aLongerQueryHoldingThePhraseFindsNothingMore() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        assertEquals("a word before", emptyList<String>(), ids(search, "my second screen"))
        assertEquals("a word after", emptyList<String>(), ids(search, "second screen please"))
    }

    // 07
    @Test fun wordOrderIsPartOfThePhrase() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        assertEquals("the other order is not the phrase", emptyList<String>(), ids(search, "screen second"))
    }

    // 08
    @Test fun repeatedWordsArePartOfThePhrase() {
        val search = ready(mapOf("a.home" to listOf("second screen", "talk talk")))
        assertEquals("an extra repeat is not the phrase", emptyList<String>(), ids(search, "second second screen"))
        assertEquals("one talk is not 'talk talk'", listOf("a.voice"), ids(search, "talk"))
        assertEquals("'talk talk' is: literal voice, then home", listOf("a.voice", "a.home"), ids(search, "talk talk"))
    }

    // 09
    @Test fun caseWidthAndPunctuationFollowTheLiteralWords() {
        val search = ready(mapOf("a.home" to listOf("sd card")))
        for (query in listOf("SD-Card", "ＳＤ ＣＡＲＤ", "  sd   card!", "\"sd\" card")) {
            assertEquals("'$query' is the words sd card", listOf("a.home"), ids(search, query))
        }
    }

    // 10
    @Test fun accentsAreNotFoldedButCompositionIsNormalized() {
        val search = ready(mapOf("a.home" to listOf("cafe"), "a.art" to listOf("café")))
        assertEquals("café is not cafe", listOf("a.art"), ids(search, "café"))
        assertEquals("a decomposed é is the same café", listOf("a.art"), ids(search, "café"))
        assertEquals("CAFÉ lower-cases to café", listOf("a.art"), ids(search, "CAFÉ"))
        assertEquals("cafe is not café", listOf("a.home"), ids(search, "cafe"))
    }

    // 11
    @Test fun noPrefixSubstringOrPlural() {
        val search = ready(mapOf("a.home" to listOf("gamepad")))
        for (query in listOf("gamep", "pad", "gamepads", "agamepad")) {
            assertEquals("'$query' is not gamepad", emptyList<String>(), ids(search, query))
        }
        assertEquals("game is not gamepad; no topic says game", emptyList<String>(), ids(search, "game"))
    }

    // 12
    @Test fun aliasesDoNotChain() {
        val search = ready(linkedMapOf("a.voice" to listOf("artwork"), "a.home" to listOf("voice search")))
        assertEquals("artwork: the literal topic, then voice; never home through voice's title",
            listOf("a.art", "a.voice"), ids(search, "artwork"))
    }

    // 13
    @Test fun phrasesNeverBecomeTopicText() {
        val index = four()
        val search = ready(index, mapOf("a.home" to listOf("second screen")))
        assertEquals("the literal index is unchanged", FOUR, index.topics)
        val result = search.search("second screen") as ManualSearchResult.Matches
        assertEquals("the topic found is the literal one, title and text unchanged", listOf(FOUR[0]), result.topics)
        assertEquals("the phrase's words are not in its text", emptyList<String>(), ids(search, "second"))
    }

    // 14
    // Decision 2 (October 13): no cut-off at sixteen; literal matches come first, then the phrase topics.
    @Test fun theCombinedAnswerKeepsEveryTopic() {
        val index = ManualSearchFixture.ready(many(15) + topic("x1", "Extra one") + topic("x2", "Extra two"))
        val search = ready(index, linkedMapOf("x1" to listOf("shared"), "x2" to listOf("shared")))
        assertEquals("fifteen literal, then both phrase topics in reading order",
            (0 until 15).map { "t$it" } + "x1" + "x2", ids(search, "shared"))
    }

    // 15
    @Test fun withoutAPhraseTheLiteralAnswerIsReturnedItself() {
        val index = four()
        val search = ready(index, mapOf("a.home" to listOf("second screen")))
        for (query in listOf("screens", "and", "nothing here", "!!!", "x".repeat(513))) {
            assertEquals("'${query.take(12)}' answers as the literal search", index.search(query), search.search(query))
        }
        val literal = search.search("screens") as ManualSearchResult.Matches
        assertEquals("the literal list is unchanged", listOf("a.screens", "a.art"), literal.topics.map { it.id })
    }

    // 16
    @Test fun noAliasesChangeNothing() {
        val index = four()
        val search = ready(index, emptyMap())
        assertEquals("no aliases", emptyMap<String, List<String>>(), search.aliases)
        for (query in listOf("screens", "and", "talk", "second screen")) {
            assertEquals("'$query' is the literal answer", index.search(query), search.search(query))
        }
    }

    // 17
    @Test fun theSnapshotIsTheInputInItsOrder() {
        val input = linkedMapOf("a.voice" to listOf("talk to me", "speak"), "a.home" to listOf("help"),
            "a.art" to emptyList())
        val search = ready(input)
        assertEquals("the same topics in the same order", listOf("a.voice", "a.home", "a.art"),
            search.aliases.keys.toList())
        assertEquals("the same phrases, as written", input, search.aliases)
    }

    // 18
    @Test fun laterChangesToTheInputDoNotReachTheSearch() {
        val phrases = mutableListOf("second screen")
        val input = linkedMapOf<String, List<String>>("a.home" to phrases)
        val search = ready(input)
        phrases.clear()
        phrases += "something else"
        input["a.art"] = listOf("second screen")
        input.remove("a.home")
        assertEquals("the phrase still finds home only", listOf("a.home"), ids(search, "second screen"))
        assertEquals("the new phrase finds nothing", emptyList<String>(), ids(search, "something else"))
        assertEquals("the snapshot is as built", mapOf("a.home" to listOf("second screen")), search.aliases)
        var supplied = listOf("second screen")
        val fromEntries = ready(readOnDemand("a.home" to { supplied }))
        supplied = listOf("something else")
        assertEquals("an entry whose value later differs leaves the snapshot as built",
            mapOf("a.home" to listOf("second screen")), fromEntries.aliases)
        assertEquals("and the search as built", listOf("a.home"), ids(fromEntries, "second screen"))
    }

    // 19
    @Test fun theSnapshotAndAnswersCannotBeChanged() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        val map = search.aliases as MutableMap<*, *>
        assertThrows("the snapshot map refuses change", UnsupportedOperationException::class.java) { map.clear() }
        val list = search.aliases.getValue("a.home") as MutableList<*>
        assertThrows("a topic's phrases refuse change", UnsupportedOperationException::class.java) { list.clear() }
        val topics = (search.search("second screen") as ManualSearchResult.Matches).topics as MutableList<*>
        assertThrows("an answer refuses change", UnsupportedOperationException::class.java) { topics.clear() }
        assertEquals("the same answer still", listOf("a.home"), ids(search, "second screen"))
        assertEquals("the same snapshot still", mapOf("a.home" to listOf("second screen")), search.aliases)
    }

    // 20
    @Test fun quotesAndOrAreOnlyText() {
        val search = ready(mapOf("a.home" to listOf("second screen")))
        assertEquals("quotes are not part of the words", listOf("a.home"), ids(search, "\"second screen\""))
        assertEquals("OR is a word, so this is no phrase", emptyList<String>(), ids(search, "second OR screen"))
    }
}
