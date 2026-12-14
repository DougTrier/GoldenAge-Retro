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
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The Manual search's place rules (baseline 178; INV-21/96/131): which view a place shows for the real engine's answer,
 * and how typing, clearing, opening, Back and scrolling change it. Selection, the reading anchor and the article
 * anchor stay three separate things. Every expected place is written out here.
 */
class ManualPlaceTest {
    private val two = ManualSearchFixture.ready(topic("a.screens", "Arrange screens", "Identify each screen."),
        topic("a.voice", "Voice search", "Hold the button and talk."))
    private val readingAt = ManualAnchor("a.voice", 400)

    // 01
    @Test fun aBlankQueryShowsTheReadingPage() {
        assertEquals(ManualView.Reading, ManualPlaceRules.view(ManualPlace(), two.search("")))
        assertEquals("spaces alone are no words", ManualView.Reading, ManualPlaceRules.view(ManualPlace(query = "  "),
            two.search("  ")))
    }

    // 02
    @Test fun wordsThatMatchShowResultsAndWordsThatDoNotShowNoResults() {
        assertEquals(ManualView.Results, ManualPlaceRules.view(ManualPlace(query = "talk"), two.search("talk")))
        assertEquals(ManualView.NoResults, ManualPlaceRules.view(ManualPlace(query = "wifi"), two.search("wifi")))
    }

    // 03
    @Test fun tooLongAndMalformedQueriesAreTheirOwnViewsNotNoResults() {
        assertEquals(ManualView.TooLong, ManualPlaceRules.view(ManualPlace(query = "x"), two.search("x".repeat(513))))
        assertEquals(ManualView.InvalidQuery, ManualPlaceRules.view(ManualPlace(query = "x"), two.search("a\uD800")))
    }

    // 04
    @Test fun anOpenTopicShowsTheArticleWhateverTheWords() {
        assertEquals(ManualView.Article, ManualPlaceRules.view(ManualPlace(query = "wifi", open = "a.voice"),
            two.search("wifi")))
    }

    // 05
    @Test fun typingKeepsTheReadingAnchorButDropsTheOldSelectionAndArticle() {
        val before = ManualPlace("talk", "a.voice", readingAt, "a.voice", ManualAnchor("a.voice", 10))
        assertEquals(ManualPlace("talk more", null, readingAt, null, null), ManualPlaceRules.typed(before, "talk more"))
    }

    // 06
    @Test fun typingTheSameWordsChangesNothing() {
        val before = ManualPlace("talk", "a.voice", readingAt)
        assertSame("the same place, so nothing is written", before, ManualPlaceRules.typed(before, "talk"))
    }

    // 07
    @Test fun clearReturnsToReadingWhereTheReaderWas() {
        val before = ManualPlace("talk", "a.voice", readingAt, "a.voice", ManualAnchor("a.voice", 10))
        assertEquals(ManualPlace(reading = readingAt), ManualPlaceRules.cleared(before))
    }

    // 08
    @Test fun openingATopicSelectsItAndStartsItsArticleAtTheTop() {
        assertEquals(ManualPlace("talk", "a.voice", readingAt, "a.voice", null),
            ManualPlaceRules.opened(ManualPlace("talk", reading = readingAt), "a.voice"))
    }

    // 09
    @Test fun backFromAnArticleKeepsTheWordsAndTheSelection() {
        val open = ManualPlace("talk", "a.voice", readingAt, "a.voice", ManualAnchor("a.voice", 700))
        assertEquals(ManualPlace("talk", "a.voice", readingAt), ManualPlaceRules.back(open))
    }

    // 10
    @Test fun backWithNoArticleIsLeftToThePage() {
        assertNull("results have no Back of their own",
            ManualPlaceRules.back(ManualPlace("talk", "a.voice", readingAt)))
        assertNull("reading has no Back of its own", ManualPlaceRules.back(ManualPlace(reading = readingAt)))
    }

    // 11
    @Test fun scrollingTheReadingPageMovesOnlyTheReadingAnchor() {
        val moved = ManualAnchor("a.screens", 250)
        assertEquals(ManualPlace(reading = moved), ManualPlaceRules.moved(ManualPlace(reading = readingAt), moved,
            ManualView.Reading))
    }

    // 12
    @Test fun scrollingAnArticleMovesOnlyThatArticlesAnchor() {
        val open = ManualPlace("talk", "a.voice", readingAt, "a.voice", null)
        assertEquals(ManualPlace("talk", "a.voice", readingAt, "a.voice", ManualAnchor("a.voice", 900)),
            ManualPlaceRules.moved(open, ManualAnchor("a.voice", 900), ManualView.Article))
        assertEquals("another topic's anchor is not this article's", open,
            ManualPlaceRules.moved(open, ManualAnchor("a.screens", 900), ManualView.Article))
    }

    // 13 (178C1: the result list's own documented anchor may move; nothing else may)
    @Test fun scrollingResultsMovesNoAnchor() {
        val results = ManualPlace("talk", reading = readingAt)
        val moved = ManualAnchor("a.screens", 1)
        for (view in listOf(ManualView.Results, ManualView.NoResults)) {
            val after = ManualPlaceRules.moved(results, moved, view)
            assertEquals("$view moves only the result list's own place", results.copy(results = moved), after)
            assertEquals("$view keeps the reading anchor", readingAt, after.reading)
            assertEquals("$view keeps the words", "talk", after.query)
            assertNull("$view keeps no selection it did not have", after.selected)
            assertNull("$view opens no article", after.open)
            assertNull("$view has no article anchor", after.article)
        }
        for (view in listOf(ManualView.TooLong, ManualView.InvalidQuery)) {
            assertEquals("$view keeps the reading anchor", results, ManualPlaceRules.moved(results, moved, view))
        }
    }

    // 14
    @Test fun anArticleAnchorMustBelongToTheOpenTopic() {
        assertThrows(IllegalArgumentException::class.java) {
            ManualPlace(open = "a.voice", article = ManualAnchor("a.screens", 0))
        }
        assertThrows(IllegalArgumentException::class.java) { ManualPlace(article = ManualAnchor("a.voice", 0)) }
    }

    // 15
    @Test fun anAnchorIsAFractionFromNoneToAll() {
        assertEquals(1000, ManualAnchor("a.voice", 1000).fraction)
        assertThrows(IllegalArgumentException::class.java) { ManualAnchor("a.voice", 1001) }
        assertThrows(IllegalArgumentException::class.java) { ManualAnchor("a.voice", -1) }
    }

    // 16
    @Test fun theContentRevisionTracksReviewedTopicChanges() {
        assertEquals("revised setup, scanning and PS3 guidance require fresh anchors", 3,
            MANUAL_CONTENT_REVISION)
    }

    // 17 (178C1)
    @Test fun newWordsDropTheOldResultListsPlace() {
        val before = ManualPlace("talk", "a.voice", readingAt, results = ManualAnchor("a.voice", 300))
        assertEquals(ManualPlace("talk more", null, readingAt, null, null, null),
            ManualPlaceRules.typed(before, "talk more"))
    }

    // 18 (178C1)
    @Test fun clearDropsTheResultListsPlaceButKeepsReading() {
        val before = ManualPlace("talk", "a.voice", readingAt, "a.voice", null, ManualAnchor("a.voice", 300))
        assertEquals(ManualPlace(reading = readingAt), ManualPlaceRules.cleared(before))
    }

    // 19 (178C1)
    @Test fun openingAndBackKeepTheResultListsPlace() {
        val list = ManualAnchor("a.screens", 450)
        val opened = ManualPlaceRules.opened(ManualPlace("talk", reading = readingAt, results = list), "a.voice")
        assertEquals(ManualPlace("talk", "a.voice", readingAt, "a.voice", null, list), opened)
        assertEquals(ManualPlace("talk", "a.voice", readingAt, null, null, list), ManualPlaceRules.back(opened))
    }

    // 20 (178C1)
    @Test fun theResultListsPlaceIsNeverTheSelection() {
        val before = ManualPlace("talk", "a.voice", readingAt, results = ManualAnchor("a.voice", 0))
        val after = ManualPlaceRules.moved(before, ManualAnchor("a.screens", 900), ManualView.Results)
        assertEquals("the selection stays the topic opened", "a.voice", after.selected)
        assertEquals("only the list's place moved", ManualAnchor("a.screens", 900), after.results)
        assertEquals("the reading page's place is apart", readingAt, after.reading)
    }
}
