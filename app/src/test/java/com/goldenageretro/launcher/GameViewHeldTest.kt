/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.art.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * INV-659 (baseline 1060): a game view's open dialogs and presentation are held by game while Android rebuilds the
 * screen, wherever the rebuilt view is laid out, and dropped when the view closes for real.
 */
class GameViewHeldTest {
    private fun id() = UUID.randomUUID().toString()

    @Test fun aRebuiltViewOfTheSameGameFindsWhatWasOpen() {
        val game = id()
        val before = GameViewHeld.of(game)
        before.controls.value = true
        before.genresEditor.value = true
        before.expanded.value = MediaKind.BOX
        before.tab.intValue = 2
        val after = GameViewHeld.of(game)
        assertSame(before, after)
        assertTrue(after.controls.value)
        assertTrue(after.genresEditor.value)
        assertEquals(MediaKind.BOX, after.expanded.value)
        assertEquals(2, after.tab.intValue)
    }

    @Test fun aViewClosedForRealStartsFreshNextTime() {
        val game = id()
        GameViewHeld.of(game).collections.value = true
        GameViewHeld.drop(game)
        val next = GameViewHeld.of(game)
        assertFalse(next.collections.value)
    }

    @Test fun eachGameKeepsItsOwn() {
        val a = GameViewHeld.of(id())
        val b = GameViewHeld.of(id())
        assertNotSame(a, b)
        a.genres.value = true
        assertFalse(b.genres.value)
    }

    @Test fun theScrapeOfferIsHeldUntilCleared() {
        val game = id()
        assertNull(OpenScrapeOffers.get(game))
        OpenScrapeOffers.set(game, null)
        assertNull(OpenScrapeOffers.get(game))
    }
}
