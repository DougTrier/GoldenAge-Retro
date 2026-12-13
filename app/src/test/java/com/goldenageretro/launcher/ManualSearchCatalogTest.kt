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
import com.goldenageretro.launcher.ManualSearchFixture.refusal
import com.goldenageretro.launcher.ManualSearchFixture.topic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Building the Manual's search index (baseline 169; INV-09/49/50/52/127/130/164/165): a valid catalog, even an empty
 * one, is ready and keeps its reading order and exact text; every bound (128 topics, 96-character ids, 256 code point
 * titles, 16,384 code point texts, 262,144 in all) admits its limit and refuses one more; ids are stable, unique and
 * plain; malformed text is refused, never merged or emptied; and nothing a caller changes afterwards alters the index.
 * Bounds and expectations are written out here, never read from the index.
 */
class ManualSearchCatalogTest {
    private val nine = listOf(
        topic("manual.home", "Make yourself at home", "This help is stored on your device."),
        topic("manual.leaving", "Leaving a game", "Each emulator has its own way to quit a game."),
        topic("manual.arrange", "Arrange your screens", "Identify shows a large number on each screen."),
        topic("manual.keep", "Keep or Undo", "A new layout is a preview for 15 seconds."),
        topic("manual.remembering", "Remembering your choice…", "Your previous layout stays in use."),
        topic("manual.not_remembered", "Your choice wasn’t remembered.", "Try again reads your saved layout afresh."),
        topic("manual.unconfirmed", "We couldn’t confirm your choice.", "The result is unknown."),
        topic("manual.unavailable", "When storage or a screen isn’t available", "A saved layout that can’t be read."),
        topic("manual.artwork", "Artwork from the platform menu", "Hold a platform or press Select on it."),
    )

    private fun text(count: Int, unit: String = "a") = unit.repeat(count)

    @Test fun deferredIndexKeepsOnlyTheCheckedTextAndTheOriginalRefusal() {
        val source = nine.toMutableList()
        val checked = ManualSearch.Snapshot(source)
        source.add(nine.first())
        val refused = ManualSearch.Snapshot(source)
        source.clear()
        assertEquals(nine, checked.topics)
        assertThrows(UnsupportedOperationException::class.java) {
            (checked.topics as MutableList<ManualTopic>).clear()
        }
        val index = (checked.catalog() as ManualCatalog.Ready).index
        assertEquals(listOf("manual.leaving"), ids(index, "emulator"))
        assertTrue(refused.topics.isEmpty())
        assertEquals(ManualCatalog.Invalid(ManualCatalogProblem.DUPLICATE_ID), refused.catalog())
    }

    // 01
    @Test fun aValidCatalogKeepsItsReadingOrderAndExactText() {
        val index = ready(nine)
        assertEquals("the nine topics stay in reading order", listOf("manual.home", "manual.leaving", "manual.arrange",
            "manual.keep", "manual.remembering", "manual.not_remembered", "manual.unconfirmed", "manual.unavailable",
            "manual.artwork"), index.topics.map { it.id })
        assertEquals("every title and text is kept exactly", nine, index.topics)
    }

    // 02
    @Test fun anEmptyCatalogIsReadyAndFindsNothingRatherThanBeingRefused() {
        val built = ManualSearch.build(emptyList())
        assertTrue("an empty catalog is ready, not invalid", built is ManualCatalog.Ready)
        assertEquals("an empty catalog has no topics", 0, (built as ManualCatalog.Ready).index.topics.size)
        assertEquals("a word in an empty catalog matches nothing", emptyList<String>(), ids(built.index, "keep"))
    }

    // 03
    @Test fun oneHundredTwentyEightTopicsAreAccepted() =
        assertNull("128 topics are accepted", refusal(ManualSearchFixture.many(128)))

    // 04
    @Test fun oneHundredTwentyNineTopicsAreRefused() = assertEquals("129 topics are refused",
        ManualCatalogProblem.TOO_MANY_TOPICS, refusal(ManualSearchFixture.many(129)))

    // 05
    @Test fun aNinetySixCharacterIdIsAccepted() =
        assertNull("a 96-character id is accepted", refusal(listOf(topic("m" + text(95), "Title"))))

    // 06
    @Test fun aNinetySevenCharacterIdIsRefused() = assertEquals("a 97-character id is refused",
        ManualCatalogProblem.BAD_ID, refusal(listOf(topic("m" + text(96), "Title"))))

    // 07
    @Test fun idsMustBePlainLowerCaseAsciiStartingWithALetter() {
        val bad =
            listOf("", "Manual.home", "9manual", ".manual", "manual home", "manuál", "manual/home", "manual\nhome")
        for (id in bad) {
            assertEquals("'$id' is refused as an id", ManualCatalogProblem.BAD_ID, refusal(listOf(topic(id, "Title"))))
        }
        assertNull("letters, digits, dot, dash and underscore are accepted",
            refusal(listOf(topic("manual.not_remembered-2", "Title"))))
    }

    // 08
    @Test fun aRepeatedIdIsRefusedNotMerged() = assertEquals("a repeated id is refused",
        ManualCatalogProblem.DUPLICATE_ID,
        refusal(listOf(topic("manual.keep", "Keep or Undo"), topic("manual.keep", "Keep or Undo", "Other text"))))

    // 09
    @Test fun twoTopicsWithTheSameLabelKeepTheirOwnIds() {
        val index =
            ready(topic("manual.keep", "Keep or Undo", "first"), topic("manual.keep2", "Keep or Undo", "second"))
        assertEquals("the same label under two ids stays two topics", listOf("manual.keep", "manual.keep2"),
            ids(index, "keep or undo"))
        assertEquals("each id keeps its own text", listOf("manual.keep2"), ids(index, "second"))
    }

    // 10
    @Test fun aTitleOf256CodePointsIsAcceptedEvenAt512Units() {
        val title = GOTHIC_AHSA.repeat(256)
        assertEquals("prerequisite: 256 code points take 512 UTF-16 units", 512, title.length)
        assertNull("a 256 code point title is accepted", refusal(listOf(topic("manual.wide", title))))
    }

    // 11
    @Test fun aTitleOf257CodePointsIsRefused() {
        assertEquals("a 257 code point title is refused", ManualCatalogProblem.TITLE_TOO_LONG,
            refusal(listOf(topic("manual.wide", text(257)))))
        // Its length is refused before its blankness is ever looked at, however much whitespace it holds.
        assertEquals("257 spaces are too long, not blank", ManualCatalogProblem.TITLE_TOO_LONG,
            refusal(listOf(topic("manual.wide", text(257, " ")))))
        assertEquals("a hundred thousand spaces and tabs are too long, not blank", ManualCatalogProblem.TITLE_TOO_LONG,
            refusal(listOf(topic("manual.wide", text(50_000, " \t")))))
    }

    // 12
    @Test fun aBlankTitleIsRefused() {
        for (title in listOf("", " ", "\t\n ")) {
            assertEquals("a blank title is refused", ManualCatalogProblem.BLANK_TITLE,
                refusal(listOf(topic("manual.x", title))))
        }
    }

    // 13
    @Test fun aTextOf16384CodePointsIsAccepted() =
        assertNull("a 16,384 code point text is accepted", refusal(listOf(topic("manual.long", "Long", text(16_384)))))

    // 14
    @Test fun aTextOf16385CodePointsIsRefused() = assertEquals("a 16,385 code point text is refused",
        ManualCatalogProblem.BODY_TOO_LONG, refusal(listOf(topic("manual.long", "Long", text(16_385)))))

    // 15
    @Test fun aCatalogOf262144CodePointsInAllIsAccepted() {
        // Sixteen topics, each a one-letter title and a 16,383 code point text: 16 × 16,384 = 262,144.
        val topics = (0 until 16).map { topic("t$it", "t", text(16_383)) }
        assertNull("262,144 code points in all are accepted", refusal(topics))
    }

    // 16
    @Test fun aCatalogOf262145CodePointsInAllIsRefused() {
        val topics = (0 until 16).map { topic("t$it", "t", text(if (it == 15) 16_384 else 16_383)) }
        assertEquals("262,145 code points in all are refused", ManualCatalogProblem.TOO_MUCH_TEXT, refusal(topics))
    }

    // 17
    @Test fun anUnpairedSurrogateInTitleOrTextIsRefused() {
        val cases = listOf(topic("manual.a", "Keep \uD800"), topic("manual.b", "Keep", "Undo \uDC00 now"),
            topic("manual.c", "\uDF30 Keep"), topic("manual.d", "Keep", "ends badly \uD800"))
        for (case in cases) {
            assertEquals("${case.id}'s malformed text is refused", ManualCatalogProblem.MALFORMED_TEXT,
                refusal(listOf(case)))
        }
    }

    // 18
    @Test fun changingTheCallersListAfterwardsChangesNothing() {
        val given = mutableListOf(topic("manual.keep", "Keep or Undo"), topic("manual.arrange", "Arrange your screens"))
        val index = ready(given)
        given.clear()
        given += topic("manual.other", "Keep everything")
        assertEquals("the index keeps the catalog it was given", listOf("manual.keep", "manual.arrange"),
            index.topics.map { it.id })
        assertEquals("a later search sees the original catalog", listOf("manual.keep"), ids(index, "keep"))
    }

    // 19
    @Test fun aResultCannotBeChangedByTheCaller() {
        val index = ready(topic("manual.keep", "Keep or Undo"), topic("manual.undo", "Undo"))
        val found = index.search("undo") as ManualSearchResult.Matches
        assertThrows("a result list refuses changes", UnsupportedOperationException::class.java) {
            (found.topics as MutableList<ManualTopic>).clear()
        }
        assertThrows("the catalog list refuses changes", UnsupportedOperationException::class.java) {
            (index.topics as MutableList<ManualTopic>).clear()
        }
        assertEquals("a later search is unaffected", listOf("manual.undo", "manual.keep"), ids(index, "undo"))
    }

    // 20
    @Test fun matchesShowTheExactSourceText() {
        val title = "Your choice wasn’t remembered."
        val body = "Try again…  reads your\nsaved layout ＡＦＲＥＳＨ; it never resends."
        val index = ready(topic("manual.not_remembered", title, body))
        val hit = (index.search("afresh") as ManualSearchResult.Matches).topics.single()
        assertSame("the title shown is the source title itself", title, hit.title)
        assertSame("the text shown is the source text itself", body, hit.body)
    }
}
