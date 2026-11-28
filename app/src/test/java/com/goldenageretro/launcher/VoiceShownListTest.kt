/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SearchGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-163: the game list voice search shows. */
class VoiceShownListTest {
    private val list = VoiceShownList()
    private val racer = SearchGame("1", "Star Racer", "snes")
    private val kirby = SearchGame("2", "Kirby", "nes")

    @Test
    fun everyListShownOrClosedIsAnotherList() {
        list.published(sameResults = false)
        list.found()
        list.noGames()
        list.closed()
        assertEquals(4L, list.occurrence)
    }

    @Test
    fun closingTheListLeavesNoCardAndNothingRevealed() {
        list.reveal(racer)
        list.closed()
        assertNull(list.card)
        assertNull(list.revealed)
    }

    @Test
    fun aScopeWithNoGamesForgetsTheRevealedRowButNotTheCard() {
        list.reveal(racer)
        list.noGames()
        assertNull(list.revealed)
        assertSame("the card is left as it was", racer, list.card)
    }

    @Test
    fun theSameResultsAgainKeepThePlaceAndNewOnesStartAtTheTop() {
        list.reveal(racer)
        list.published(sameResults = true)
        assertEquals("1", list.revealed)
        list.published(sameResults = false)
        assertNull(list.revealed)
    }

    @Test
    fun aRowShowsItsCardOnlyWhenItsPressIsAdmitted() {
        list.focus(racer, admitted = false)
        assertNull(list.card)
        list.focus(racer, admitted = true)
        assertSame(racer, list.card)
        list.choose(kirby)
        assertSame(kirby, list.card)
    }

    @Test
    fun theCardFollowsTheFirstResultExceptDuringAHold() {
        list.follow(racer, holding = false)
        assertSame(racer, list.card)
        list.follow(kirby, holding = true)
        assertSame("a hold keeps the list as it was", racer, list.card)
        list.follow(null, holding = false)
        assertNull(list.card)
    }

    @Test
    fun theCardShowsWhileAHoldListensOrWithResultsAndNoCaptureOpen() {
        assertFalse("no card", list.showsCard(holding = true, open = true, first = racer))
        list.choose(racer)
        assertTrue(list.showsCard(holding = true, open = true, first = null))
        assertTrue(list.showsCard(holding = false, open = false, first = racer))
        assertFalse("a capture open", list.showsCard(holding = false, open = true, first = racer))
        assertFalse("no results", list.showsCard(holding = false, open = false, first = null))
    }
}
