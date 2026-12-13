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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-162, baseline 248 C1: the Library's search words keep where they came from. */
class LibrarySearchWordsTest {
    private val typed = mutableStateOf("")
    private val heard = mutableStateOf<String?>(null)
    private val words = LibrarySearchWords(typed, heard)

    @Test fun providerRefreshOnlyRetainsANonblankTypedQuery() {
        assertFalse(words.hasTypedQuery)
        words.edit("  ")
        assertFalse(words.hasTypedQuery)
        words.edit("Mario")
        assertTrue(words.hasTypedQuery)
        words.hear("Football")
        assertFalse(words.hasTypedQuery)
        words.edit("Football 2")
        assertFalse(words.hasTypedQuery)
        words.clear()
        assertFalse(words.hasTypedQuery)
    }

    @Test
    fun typedWordsAreTheSavedField() {
        words.edit("zelda")
        assertEquals("zelda", words.words)
        assertEquals("zelda", typed.value)
        assertFalse(words.isHeard)
        assertNull(words.heardWords)
    }

    @Test
    fun heardWordsNeverReachTheSavedField() {
        words.edit("mario")
        words.hear("sonic")
        assertEquals("sonic", words.words)
        assertTrue(words.isHeard)
        assertEquals("the typed words are cleared so they cannot come back", "", typed.value)
        words.edit("sonic 2")
        assertEquals("sonic 2", words.words)
        assertEquals("an edit of heard words stays in memory", "", typed.value)
        assertEquals("sonic 2", heard.value)
    }

    @Test
    fun clearingHeardWordsMakesTheNextWordsTyped() {
        words.hear("kirby")
        words.edit("")
        assertFalse(words.isHeard)
        assertEquals("", words.words)
        words.edit("metroid")
        assertFalse("words typed after clearing are typed", words.isHeard)
        assertEquals("metroid", typed.value)
    }

    @Test
    fun onlyTheWordsJustHeardSearchAtOnce() {
        assertFalse("typed words settle", words.searchesAtOnce(""))
        words.hear("castlevania")
        assertTrue(words.searchesAtOnce("castlevania"))
        words.edit("castlevania 2")
        assertFalse("edited heard words settle", words.searchesAtOnce(words.words))
        words.clear()
        assertFalse("show all forgets the heard words", words.searchesAtOnce("castlevania"))
    }

    @Test fun returningToAnEarlierDictationByHandStillCountsAsAnEdit() {
        words.hear("Mario")
        words.edit("Mari")
        words.edit("Mario")
        assertFalse(words.searchesAtOnce("Mario"))
        words.hear("Mario")
        assertTrue(words.searchesAtOnce("Mario"))
        words.edit("")
        words.edit("Mario")
        assertTrue(words.hasTypedQuery)
        assertFalse(words.searchesAtOnce("Mario"))
    }

    @Test
    fun showAllClearsTypedAndHeard() {
        words.edit("tetris")
        words.hear("pac-man")
        words.clear()
        assertEquals("", words.words)
        assertEquals("", typed.value)
        assertNull(heard.value)
    }

    @Test
    fun aBackRestoresHeardWordsToMemoryOnly() {
        words.restore("donkey kong", wasHeard = true)
        assertEquals("donkey kong", words.words)
        assertTrue(words.isHeard)
        assertEquals("", typed.value)
        words.clear()
        words.restore("galaga", wasHeard = false)
        assertEquals("galaga", typed.value)
        assertFalse(words.isHeard)
        words.restore(null, wasHeard = false)
        assertEquals("a Back without words leaves the field empty", "", words.words)
    }
}
