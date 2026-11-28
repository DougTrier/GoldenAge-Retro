/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import com.goldenageretro.persistence.LibraryGameQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 255: the Library's alphabet over a game search. */
class LibraryMatchSortStateTest {
    // The screen's saved scalars, as rememberSaveable hands them over; read back to see what a rebuild keeps.
    private val sorted = mutableStateOf(false)
    private val group = mutableStateOf<String?>(null)
    private val letters = mutableStateOf(false)
    private val sort = LibraryMatchSort(sorted, group, letters)

    @Test
    fun aSearchIsRankedUntilAGroupIsChosen() {
        assertFalse(sort.titleOrder)
        assertEquals(LibraryGameQuery.Order.Ranking, sort.order(searching = true))
        sort.choose("M")
        assertTrue(sort.titleOrder)
        assertEquals("M", sort.chosenGroup)
        assertEquals(LibraryGameQuery.Order.Title, sort.order(searching = true))
        assertEquals("the saved scalars", true to "M", sorted.value to group.value)
    }

    @Test
    fun browsingWithNoSearchIsAlwaysTitleOrder() {
        assertEquals(LibraryGameQuery.Order.Title, sort.order(searching = false))
    }

    @Test
    fun rankByMatchReturnsToTheRankingWithNoGroup() {
        sort.choose("M")
        sort.ranking()
        assertFalse(sort.titleOrder)
        assertNull(sort.chosenGroup)
        assertEquals(LibraryGameQuery.Order.Ranking, sort.order(searching = true))
    }

    @Test
    fun aSearchNeedsItsMatchesOrderedOnlyWithTheLettersUpOrTitleOrder() {
        assertFalse(sort.wantsOrder(searching = true))
        sort.showLetters()
        assertTrue(sort.wantsOrder(searching = true))
        assertFalse("no search, no match order", sort.wantsOrder(searching = false))
        sort.hideLetters()
        assertFalse(sort.lettersShown)
        assertFalse(letters.value)
        sort.choose("A")
        assertTrue(sort.wantsOrder(searching = true))
    }

    @Test
    fun theLettersRowIsSavedState() {
        sort.showLetters()
        assertTrue(letters.value)
        assertTrue(sort.lettersShown)
    }
}
