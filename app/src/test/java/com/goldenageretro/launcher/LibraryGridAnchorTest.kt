/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869 (closure 327, INV-21): the Library grid's saved anchor and the decisions of its restore. */
class LibraryGridAnchorTest {
    private val card = "00000000-0000-0001-0000-000000000001"
    private val other = "00000000-0000-0001-0000-000000000002"

    @Test
    fun childFocusMovesTheLiveDeckWithoutChangingTheRestoreTarget() {
        val anchor = LibraryGridAnchor()
        anchor.pageFocused = true
        val highlight = derivedStateOf {
            val target = LibraryDeckTarget(0, 200, anchor.deckFocusedCard)
            target.consider(0, card, card, 0, 150)
            target.consider(1, other, other, 150, 150)
            target.index
        }
        anchor.cardFocus(card, focused = true)
        assertEquals(0, highlight.value)
        anchor.cardFocus(other, focused = false, hasFocus = true)
        anchor.cardFocus(card, focused = false) // The old card can lose focus after the new one gains it.
        assertEquals(1, highlight.value)
        assertNull(anchor.focusedCard)
        assertNull(anchor.sample(card, 0, 0, heard = false).focus)
        anchor.cardFocus(other, focused = true)
        assertEquals(other, anchor.focusedCard)
        anchor.cardFocus(other, focused = false, hasFocus = true)
        assertNull(anchor.focusedCard)
        assertEquals(1, highlight.value)
        anchor.cardFocus(other, focused = false)
        assertNull(anchor.deckFocusedCard)
        assertEquals(0, highlight.value)
    }

    @Test
    fun theFocusedCardAnchorsTheSample() {
        val anchor = LibraryGridAnchor()
        anchor.pageFocused = true
        anchor.cardFocus(card, focused = true)
        assertEquals(GridAnchor("first", 4, 12, card), anchor.sample("first", 4, 12, heard = false))
        anchor.cardFocus(other, focused = true)
        anchor.cardFocus(card, focused = false)
        assertEquals(other, anchor.focusedCard)
        assertEquals(other, anchor.sample("first", 4, 12, heard = false).focus)
    }

    @Test
    fun focusLeavingThePageKeepsTheLastCardAndFocusInsideItClearsIt() {
        val anchor = LibraryGridAnchor()
        anchor.pageFocused = true
        anchor.cardFocus(card, focused = true)
        anchor.cardFocus(card, focused = false)
        // Focus moved to something else inside the page: no card anchors focus.
        assertNull(anchor.sample("first", 0, 0, heard = false).focus)
        // Focus left the page (a header tab, another window): the last card still anchors it.
        anchor.pageFocused = false
        assertEquals(card, anchor.sample("first", 0, 0, heard = false).focus)
    }

    @Test
    fun recordingASampleWithoutFocusForgetsTheLastCard() {
        val anchor = LibraryGridAnchor()
        anchor.cardFocus(card, focused = true)
        anchor.cardFocus(card, focused = false)
        anchor.pageFocused = true
        anchor.record(anchor.sample("first", 2, 5, heard = false))
        assertEquals("first", anchor.key)
        assertEquals(2, anchor.index)
        assertEquals(5, anchor.offset)
        assertNull(anchor.focus)
        // Focus leaving the page afterwards no longer brings the forgotten card back.
        anchor.pageFocused = false
        assertNull(anchor.sample("first", 2, 5, heard = false).focus)
    }

    @Test
    fun heardWordsKeepNoGame() {
        val anchor = LibraryGridAnchor()
        anchor.cardFocus(card, focused = true)
        assertEquals(GridAnchor(null, 7, 3, null), anchor.sample("first", 7, 3, heard = true))
    }

    @Test
    fun onlyTheFourScalarsAreSaved() {
        val anchor = LibraryGridAnchor()
        anchor.cardFocus(card, focused = true)
        anchor.pageFocused = true
        anchor.record(anchor.sample(card, 9, 21, heard = false))
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val saved = with(LibraryGridAnchor.Saver) { scope.save(anchor) }
        assertEquals(listOf(card, 9, 21, card), saved)
        val restored = LibraryGridAnchor.Saver.restore(saved!!)!!
        assertEquals(listOf(card, 9, 21, card), listOf(restored.key, restored.index, restored.offset, restored.focus))
        // What holds focus now is memory only: a restored anchor has no focused card and focus outside the page.
        assertNull(restored.focusedCard)
        assertNull(restored.deckFocusedCard)
        assertFalse(restored.pageFocused)
        assertNull(restored.sample("first", 0, 0, heard = false).focus)
    }

    @Test
    fun aSavedKeyRestoresToItsCardOrTheHeaderAndNeverAGuess() {
        assertEquals(5, LibraryGridAnchor.restoreIndex(card, position = 3, lead = 2))
        assertEquals(3, LibraryGridAnchor.restoreIndex(card, position = 3, lead = 0))
        assertEquals(1, LibraryGridAnchor.restoreIndex(LibraryGridAnchor.HEADER, position = -1, lead = 2))
        assertEquals(-1, LibraryGridAnchor.restoreIndex(LibraryGridAnchor.HEADER, position = -1, lead = 0))
        assertEquals(-1, LibraryGridAnchor.restoreIndex(card, position = -1, lead = 2))
    }

    @Test
    fun aMissingCardReadsOnOnlyWhileBrowsingWithinTheSavedBound() {
        assertTrue(LibraryGridAnchor.readsOn(browse = true, hasNext = true, failed = false, shown = 40, bound = 40))
        assertFalse(LibraryGridAnchor.readsOn(browse = false, hasNext = true, failed = false, shown = 40, bound = 80))
        assertFalse(LibraryGridAnchor.readsOn(browse = true, hasNext = false, failed = false, shown = 40, bound = 80))
        assertFalse(LibraryGridAnchor.readsOn(browse = true, hasNext = true, failed = true, shown = 40, bound = 80))
        assertFalse(LibraryGridAnchor.readsOn(browse = true, hasNext = true, failed = false, shown = 41, bound = 40))
    }
}
