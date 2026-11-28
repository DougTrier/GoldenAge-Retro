/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spoken choice from the shown numbered results (IMP-28.03, baseline 114; INV-12/161/163/165/166): only an exact number or
 * command, bound to the list and highlight captured when that hold began, acts, and at most once.
 */
class VoiceChoiceTest {
    private val ids = (1..12).map { "game-%02d".format(it) }
    private fun shown(occurrence: Long = 7, list: List<String> = ids, highlighted: String? = ids[0]) = ShownResults(occurrence, list, highlighted)

    /** A hold that began on [atStart] (session [session]) and heard [text] while [now] is shown. */
    private fun say(text: String, atStart: ShownResults? = shown(), now: ShownResults? = atStart, session: Long = 3,
        titleMatch: Boolean = false, lastSeen: Int = 3, state: VoiceChoiceState = VoiceChoiceState()): VoiceChoiceStep =
        VoiceChoice.heard(VoiceChoice.begin(state, session, atStart), session, text, titleMatch, now, lastSeen)
    private fun decide(text: String, atStart: ShownResults? = shown(), now: ShownResults? = atStart) = say(text, atStart, now).decision

    @Test fun digitNumbersChooseTheirGlobalPlaceInTheList() {
        for ((spoken, n) in listOf("1" to 1, "2" to 2, "9" to 9, "10" to 10, "12" to 12, " 4. " to 4, "７" to 7)) {
            assertEquals(spoken, VoiceDecision.Choose(ids[n - 1]), decide(spoken))
        }
        assertEquals(VoiceCommand.Number(12), VoiceChoice.command("12"))
    }

    @Test fun englishAndPrefixedNumberWordsChooseLikeDigits() {
        val words = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
        words.forEachIndexed { i, word ->
            assertEquals(word, VoiceDecision.Choose(ids[i]), decide(word))
            assertEquals("number $word", VoiceDecision.Choose(ids[i]), decide("number $word"))
            assertEquals("Number $word.", VoiceDecision.Choose(ids[i]), decide("Number ${word.replaceFirstChar { it.uppercase() }}."))
        }
        assertEquals(VoiceDecision.Choose(ids[1]), decide("number 2"))
        val long = (1..40).map { "id-$it" }
        for ((spoken, n) in listOf("ten" to 10, "eleven" to 11, "twelve" to 12, "twenty" to 20, "twenty one" to 21, "twenty-one" to 21,
            "number thirty four" to 34, "forty" to 40)) {
            assertEquals(spoken, VoiceDecision.Choose(long[n - 1]), decide(spoken, shown(list = long, highlighted = null)))
            assertEquals(spoken, VoiceCommand.Number(n), VoiceChoice.command(spoken))
        }
    }

    @Test fun zeroNegativeFractionOverflowAndOutOfRangeNeverSelect() {
        for (bad in listOf("0", "00", "01", "zero", "number zero", "-2", "−2", "+2", "minus two", "negative three", "2.5", "2,5",
            "two point five", "99999999999", "2147483648")) {
            assertEquals(bad, VoiceCommand.InvalidNumber, VoiceChoice.command(bad))
            assertEquals(bad, VoiceDecision.Ignore, decide(bad))
        }
        for (outside in listOf("13", "thirteen", "number 20", "ninety nine")) assertEquals(outside, VoiceDecision.Ignore, decide(outside))
        assertEquals("the last number is in range", VoiceDecision.Choose(ids[11]), decide("twelve"))
    }

    @Test fun yesChoosesTheHighlightCapturedAtTheStartOfTheHold() {
        val highlighted = shown(highlighted = ids[4])
        assertEquals(VoiceDecision.Choose(ids[4]), decide("yes", highlighted))
        assertEquals(VoiceDecision.Choose(ids[4]), decide("Yes.", highlighted))
    }

    @Test fun yesWithNoHighlightChoosesNothing() {
        assertEquals(VoiceDecision.Ignore, decide("yes", shown(highlighted = null)))
        assertEquals("a highlight that is not in the list is no highlight", VoiceDecision.Ignore, decide("yes", shown(highlighted = "elsewhere")))
    }

    @Test fun yesAfterTheHighlightChangedChoosesNothing() {
        assertEquals(VoiceDecision.Ignore, decide("yes", shown(highlighted = ids[0]), shown(highlighted = ids[1])))
        assertEquals(VoiceDecision.Ignore, decide("yes", shown(highlighted = ids[0]), shown(highlighted = null)))
        assertEquals(VoiceDecision.Ignore, decide("yes", shown(highlighted = null), shown(highlighted = ids[1])))
    }

    @Test fun aChangedListOccurrenceOrOrderChoosesNothing() {
        assertEquals(VoiceDecision.Ignore, decide("two", shown(occurrence = 7), shown(occurrence = 8)))
        assertEquals(VoiceDecision.Ignore, decide("two", shown(), shown(list = ids.reversed())))
        assertEquals(VoiceDecision.Ignore, decide("two", shown(), shown(list = ids.take(1))))
        assertEquals(VoiceDecision.Ignore, decide("yes", shown(), null))
        assertEquals(VoiceDecision.Ignore, decide("more", shown(), shown(occurrence = 8)))
    }

    @Test fun aResultFromAnOldOrReplacedSessionChoosesNothing() {
        val first = VoiceChoice.begin(VoiceChoiceState(), 3, shown())
        assertEquals(VoiceDecision.Ignore, VoiceChoice.heard(first, 2, "two", false, shown(), 3).decision)
        assertEquals(VoiceDecision.Ignore, VoiceChoice.heard(first, 4, "two", false, shown(), 3).decision)
        val replaced = VoiceChoice.begin(first, 4, shown())
        assertEquals(VoiceDecision.Ignore, VoiceChoice.heard(replaced, 3, "two", false, shown(), 3).decision)
        assertEquals(VoiceDecision.Choose(ids[1]), VoiceChoice.heard(replaced, 4, "two", false, shown(), 3).decision)
        assertEquals("no hold began", VoiceDecision.Ignore, VoiceChoice.heard(VoiceChoiceState(), 3, "two", false, shown(), 3).decision)
        val stray = VoiceChoice.heard(replaced, 3, "cancel", false, shown(), 3)
        assertEquals("a stray late result leaves the live hold's capture alone", replaced, stray.state)
    }

    @Test fun aRepeatedResultIsConsumedOnce() {
        val once = say("two")
        assertEquals(VoiceDecision.Choose(ids[1]), once.decision)
        assertEquals(VoiceDecision.Ignore, VoiceChoice.heard(once.state, 3, "two", false, shown(), 3).decision)
        assertEquals(VoiceDecision.Ignore, VoiceChoice.heard(VoiceChoice.begin(once.state, 3, shown()), 3, "two", false, shown(), 3).decision)
        assertEquals("an older session after a newer one is used", VoiceDecision.Ignore,
            VoiceChoice.heard(VoiceChoice.begin(once.state, 2, shown()), 2, "two", false, shown(), 3).decision)
        assertNull("the capture closes with its result", once.state.captured)
    }

    @Test fun searchAndPlayWordsOnlySearch() {
        for (words in listOf("play star racer", "start two", "play 2", "find number two", "show me racing games", "star racer"))
            assertEquals(words, VoiceDecision.Search, decide(words))
        assertEquals("a number with no list shown is a search", VoiceDecision.Search, decide("two", atStart = null, now = null))
        assertEquals(VoiceDecision.Search, decide("yes", atStart = null, now = null))
    }

    @Test fun aStrongTitleMatchOutranksEveryCommandWord() {
        for (words in listOf("two", "number two", "yes", "more", "cancel", "1", "zero")) {
            assertEquals(words, VoiceDecision.Search, say(words, titleMatch = true).decision)
        }
    }

    @Test fun onlyExactCommandTextActsNeverNoisyOrSoundAlikeWords() {
        for (noisy in listOf("to", "too", "for", "won", "tree", "ate", "yeah", "yep", "yes please", "two please", "um two", "the two",
            "more games", "show more", "cancel that", "council", "number", "go", "")) {
            assertNull(noisy, VoiceChoice.command(noisy))
            assertEquals(noisy, VoiceDecision.Search, decide(noisy))
        }
        assertEquals(VoiceCommand.Yes, VoiceChoice.command("yes"))
        assertEquals(VoiceCommand.More, VoiceChoice.command("More!"))
        assertEquals(VoiceCommand.Cancel, VoiceChoice.command(" cancel "))
    }

    @Test fun moreRevealsTheNextUnseenRowWithoutChoosingAndStaysAtTheEnd() {
        assertEquals(VoiceDecision.Reveal(ids[4]), say("more", lastSeen = 3).decision)
        assertEquals(VoiceDecision.Reveal(ids[0]), say("more", lastSeen = -1).decision)
        assertEquals(VoiceDecision.Reveal(ids[11]), say("more", lastSeen = 10).decision)
        assertEquals(VoiceDecision.AtEnd, say("more", lastSeen = 11).decision)
        assertEquals(VoiceDecision.AtEnd, say("more", lastSeen = 40).decision)
        assertTrue((0..11).none { say("more", lastSeen = it).decision is VoiceDecision.Choose })
    }

    @Test fun cancelClosesTheListAndRevokesTheCapture() {
        val cancelled = say("cancel")
        assertEquals(VoiceDecision.Close, cancelled.decision)
        assertNull(cancelled.state.captured)
        assertEquals("a late result for the cancelled hold", VoiceDecision.Ignore,
            VoiceChoice.heard(cancelled.state, 3, "two", false, shown(), 3).decision)
        assertEquals("cancel with nothing shown still closes", VoiceDecision.Close, decide("cancel", null, null))
    }

    @Test fun leavingHidingOrRecreationRevokesAcceptance() {
        val began = VoiceChoice.begin(VoiceChoiceState(), 3, shown())
        val left = VoiceChoice.revoke(began)
        assertNull(left.captured)
        for (words in listOf("two", "yes", "more")) {
            assertEquals(words, VoiceDecision.Ignore, VoiceChoice.heard(left, 3, words, false, shown(), 3).decision)
        }
        assertEquals("recreated: a fresh state never captured the hold", VoiceDecision.Ignore,
            VoiceChoice.heard(VoiceChoiceState(), 3, "two", false, shown(), 3).decision)
        assertEquals("a later hold still works", VoiceDecision.Choose(ids[2]),
            VoiceChoice.heard(VoiceChoice.begin(left, 4, shown()), 4, "three", false, shown(), 3).decision)
    }

    @Test fun theSameInputsAlwaysGiveTheSameDecisionForStableIds() {
        val stable = listOf("4f0c-☆-α", "a/b:c", "00000000-0000-0000-0000-000000000001", "x")
        val list = shown(list = stable, highlighted = stable[3])
        val inputs = listOf("1", "two", "number three", "yes", "more", "cancel", "4", "five", "play x")
        val first = inputs.map { say(it, list) }
        repeat(3) { assertEquals(first, inputs.map { say(it, list) }) }
        assertEquals(listOf(VoiceDecision.Choose(stable[0]), VoiceDecision.Choose(stable[1]), VoiceDecision.Choose(stable[2]),
            VoiceDecision.Choose(stable[3]), VoiceDecision.AtEnd, VoiceDecision.Close, VoiceDecision.Choose(stable[3]),
            VoiceDecision.Ignore, VoiceDecision.Search), first.map { it.decision })
        assertEquals(VoiceChoice.command("twenty-one"), VoiceChoice.command("twenty one"))
    }
}
