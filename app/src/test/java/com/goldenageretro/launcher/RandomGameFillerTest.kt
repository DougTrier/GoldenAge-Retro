/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline 679 (INV-582): the reels carry Doug's period sprites as filler, the rows around a result are of its own
 * decade, and no card is ever shown twice in a row (Doug: "on the stopped Wheel it repeated cards they should all be
 * different").
 */
class RandomGameFillerTest {
    @Test fun eachSystemBelongsToItsDecade() {
        assertEquals(Decade.Seventies, Decade.of("atari-2600"))
        assertEquals(Decade.Eighties, Decade.of("nes"))
        assertEquals(Decade.Eighties, Decade.of("gameboy"))
        assertEquals(Decade.Nineties, Decade.of("super-nintendo"))
        assertEquals(Decade.Nineties, Decade.of("playstation"))
        assertEquals(Decade.Noughties, Decade.of("playstation-2"))
        assertEquals(Decade.Noughties, Decade.of("switch"))
    }

    @Test fun aStoppedReelNeverShowsTheSameCardTwice() {
        val random = Random(17)
        repeat(2_000) {
            val strip = ReelFiller.strip("Modern", "128-bit", "Modern", Decade.Noughties, count = random.nextInt(0, 40), random = random)
            val rows = strip.rows
            for (i in 1 until rows.size) assertNotEquals("neighbouring rows differ: $rows", rows[i - 1], rows[i])
            val below = rows[strip.landing - 1]
            val above = rows[strip.landing + 1]
            assertNotEquals("the rows around the result differ", below, above)
            assertEquals("below is of the result's decade", Decade.Noughties, ReelFiller.sprite(below)?.first)
            assertEquals("above is of the result's decade", Decade.Noughties, ReelFiller.sprite(above)?.first)
        }
    }

    @Test fun theRowsRollingPastAreSpritesFromEveryDecadeNeverRepeatedInARow() {
        val rows = ReelFiller.passing(4_000, after = "SNES", before = ReelFiller.row(Decade.Eighties, 3), random = Random(5))
        assertEquals(4_000, rows.size)
        for (i in 1 until rows.size) assertNotEquals(rows[i - 1], rows[i])
        assertEquals("every decade rolls past", Decade.entries.toSet(), rows.mapNotNull { ReelFiller.sprite(it)?.first }.toSet())
        assertNotEquals("the last never matches the row after it", ReelFiller.row(Decade.Eighties, 3), rows.last())
    }

    @Test fun aRealValueIsNeverTakenForASprite() {
        assertNull(ReelFiller.sprite("Super Mario Bros. Wonder"))
        assertNull(ReelFiller.sprite("70s:3"))
        val row = ReelFiller.row(Decade.Seventies, 7)
        assertEquals(Decade.Seventies to 7, ReelFiller.sprite(row))
        assertTrue("each decade sheet has 18 sprites", ReelFiller.PER_DECADE == 18)
    }
}
