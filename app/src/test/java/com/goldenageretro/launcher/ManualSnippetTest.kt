/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ManualSearchFixture.topic
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Result snippets and the copied word policy (baseline 178, D-E): the first sentence holding a whole query word, else
 * the first sentence; a 140-character word-boundary cut ending in a real "…"; semibold ranges on whole words only; and
 * `ManualWords` agreeing with the literal search's own private policy, checked through that search's public answers.
 * Every expected sentence and range is written out.
 */
class ManualSnippetTest {
    /** U+10330 GOTHIC LETTER AHSA, a supplementary character: two UTF-16 units. */
    private val ahsa = "\uD800\uDF30"

    private val body =
        "Open Settings. Identify shows a number on each screen! Is it saved? The numbers remember nothing."

    /** Whether the literal engine finds [query] in [text]: its own word policy, through its public answer. */
    private fun engineFinds(text: String, query: String) =
        ManualSearchFixture.ids(ManualSearchFixture.ready(topic("a.t", "Title", text)), query).isNotEmpty()

    // 01
    @Test fun theFirstSentenceHoldingAQueryWordIsTheSnippet() =
        assertEquals("Identify shows a number on each screen!", ManualSnippets.of(body, "screen").text)

    // 02
    @Test fun aPhraseOnlyHitShowsTheFirstSentence() =
        assertEquals("Open Settings.", ManualSnippets.of(body, "dual display").text)

    // 03
    @Test fun aLongSentenceIsCutAtAWordWithARealEllipsis() {
        val long = "word ".repeat(40).trim() + " screen."
        val cut = ManualSnippets.of(long, "word").text
        assertEquals("28 whole words and their 27 spaces, then the ellipsis", 139 + 1, cut.length)
        assertTrue("ends with the ellipsis character", cut.endsWith("…"))
        assertTrue("the cut falls after a whole word", cut.removeSuffix("…").endsWith("word"))
    }

    // 04
    @Test fun aSentenceOfExactlyTheLimitIsKeptWhole() {
        val exact = "a".repeat(139) + "."
        assertEquals(exact, ManualSnippets.of(exact, "zzz").text)
    }

    // 05
    @Test fun wordsAreMatchedThroughWidthAndCaseAsTheSearchDoes() =
        assertEquals("Is it saved?", ManualSnippets.of(body, "ＳＡＶＥＤ").text)

    // 06
    @Test fun accentsAreNotFolded() =
        assertEquals("The first sentence: café is not cafe", "Open Settings.",
            ManualSnippets.of(body + " Café open.", "cafe").text)

    // 07
    @Test fun semiboldRangesCoverWholeMatchingWordsOnly() {
        val snippet = ManualSnippets.of("Screens and screen, screenshot.", "screen")
        assertEquals(listOf(12 until 18), snippet.words)
        assertEquals("screen", snippet.text.substring(12, 18))
    }

    // 08
    @Test fun everyRepeatOfAMatchingWordIsMarked() =
        assertEquals(listOf(0 until 4, 9 until 13), ManualSnippets.of("Hold and hold.", "HOLD").words)

    // 09
    @Test fun sentencesSplitAtStopsAndLineBreaks() {
        assertEquals("Second line", ManualSnippets.of("First line\nSecond line", "second").text)
        assertEquals("Then this?", ManualSnippets.of("Not this. Then this? And not this!", "then").text)
    }

    // 10
    @Test fun anEmptyBodyGivesAnEmptySnippetNotAnError() = assertEquals(ManualSnippet("", emptyList()),
        ManualSnippets.of("", "x"))

    // 11
    @Test fun theCopiedWordPolicyAgreesWithTheLiteralSearch() {
        val texts = listOf("Café screen", "ＳＣＲＥＥＮ", "ﬁles", "Hold-Y", "screen ②", "naïve", "x1 y2", "İstanbul")
        for (text in texts) for (query in listOf("cafe", "café", "screen", "files", "hold", "y", "2", "naïve", "x1",
            "istanbul", "i̇stanbul")) {
            val copied = ManualWords.tokens(query).all { it in ManualWords.tokens(text) }
            assertEquals("'$query' in '$text'", engineFinds(text, query), copied)
        }
    }

    // 13 (178C1)
    @Test fun aSupplementaryCharacterAtTheLimitIsNeverSplit() {
        val sentence = "a".repeat(139) + ahsa
        assertEquals("139 letters, no space: cut before the pair, never inside it", "a".repeat(139) + "\u2026",
            ManualSnippets.of(sentence, "zzz").text)
    }

    // 14 (178C1)
    @Test fun aCutBeforeASupplementaryPairStillEndsAtTheLastSpace() {
        val sentence = "x".repeat(136) + " " + ahsa + ahsa + "y"
        assertEquals("x".repeat(136) + "\u2026", ManualSnippets.of(sentence, "zzz").text)
    }

    // 15 (178C1)
    @Test fun everyCutSnippetIsWellFormedText() {
        // Every sentence here is longer than the limit (141 to 147 units), so every one is cut.
        for (letters in 135..141) for (spaced in listOf(false, true)) {
            val head = "b".repeat(letters)
            val words = if (spaced) head.substring(0, letters - 4) + " " + head.substring(letters - 3) else head
            val text = ManualSnippets.of(words + ahsa.repeat(3), "zzz").text
            assertTrue("'$letters/$spaced' ends in the ellipsis", text.endsWith("\u2026"))
            assertTrue("'$letters/$spaced' is at most the limit and its ellipsis",
                text.length <= ManualSnippets.LIMIT + 1)
            val unpaired = text.indices.any { at ->
                val unit = text[at]
                val pairedAfter = at + 1 < text.length && Character.isLowSurrogate(text[at + 1])
                val pairedBefore = at > 0 && Character.isHighSurrogate(text[at - 1])
                (Character.isHighSurrogate(unit) && !pairedAfter) || (Character.isLowSurrogate(unit) && !pairedBefore)
            }
            assertFalse("'$letters/$spaced' holds no unpaired surrogate", unpaired)
        }
    }

    // 12
    @Test fun theWordPolicyIgnoresATurkishProcessLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(listOf("missing", "screen"), ManualWords.tokens("MISSING SCREEN"))
            assertEquals("Is it saved?", ManualSnippets.of(body, "IS IT SAVED").text)
        } finally {
            Locale.setDefault(before)
        }
    }
}
