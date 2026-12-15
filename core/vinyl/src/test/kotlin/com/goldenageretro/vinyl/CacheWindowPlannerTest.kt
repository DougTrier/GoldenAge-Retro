/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheWindowPlannerTest {
    /** Runs the decoder's own loop against the planner: decode what is wanted, evicting what it names. */
    private fun settle(planner: CacheWindowPlanner, cursor: Int, direction: Int): Int {
        var decoded = 0
        while (true) {
            val wanted = planner.nextWanted(cursor, direction)
            if (wanted < 0) return decoded
            val victim = planner.victim(cursor, direction, wanted)
            if (victim >= 0) { assertTrue(planner.isCached(victim)); planner.markEvicted(victim) }
            planner.markCached(wanted)
            assertTrue("The cache never exceeds its slots", planner.cachedCount <= planner.slotCount)
            decoded++
            assertTrue("The loop terminates", decoded <= planner.chunkCount * 4)
        }
    }

    @Test fun `a track that fits is decoded whole and never evicted`() {
        val planner = CacheWindowPlanner(chunkCount = 10, slotCount = 16)
        assertEquals(0..9, planner.window(4, 1))
        assertEquals(10, settle(planner, 4, 1))
        assertEquals(-1, planner.victim(4, 1, 0))
        assertEquals(0, settle(planner, 9, -1))
    }

    @Test fun `the chunk under the stylus is decoded first, then mostly ahead`() {
        val planner = CacheWindowPlanner(chunkCount = 100, slotCount = 16)
        assertEquals(50, planner.nextWanted(50, 1))
        planner.markCached(50)
        assertEquals(51, planner.nextWanted(50, 1))
        planner.markCached(51); planner.markCached(52)
        // Three ahead cost what one behind costs.
        assertEquals(53, planner.nextWanted(50, 1))
        planner.markCached(53)
        assertEquals(49, planner.nextWanted(50, 1))
    }

    @Test fun `three quarters of the window leads the direction of travel`() {
        val planner = CacheWindowPlanner(chunkCount = 100, slotCount = 16)
        assertEquals(46..61, planner.window(50, 1))
        assertEquals(39..54, planner.window(50, -1))
        assertEquals(0..15, planner.window(0, 1))
        assertEquals(84..99, planner.window(99, 1))
        assertEquals(0..15, planner.window(3, -1))
    }

    @Test fun `moving forward slides the window and evicts the farthest chunk behind`() {
        val planner = CacheWindowPlanner(chunkCount = 100, slotCount = 16)
        settle(planner, 10, 1)
        assertEquals(16, planner.cachedCount)
        for (cursor in 11..80) {
            assertEquals("One step forward needs one new chunk", 1, settle(planner, cursor, 1))
            assertEquals(16, planner.cachedCount)
            for (chunk in planner.window(cursor, 1)) assertTrue(planner.isCached(chunk))
        }
        assertFalse(planner.isCached(10))
    }

    @Test fun `reversing finds audio already behind the stylus and refills in the new direction`() {
        val planner = CacheWindowPlanner(chunkCount = 100, slotCount = 16)
        settle(planner, 50, 1)
        // The trailing quarter is what makes an instant reversal audible without a decode.
        for (chunk in 46..50) assertTrue(planner.isCached(chunk))
        assertEquals(45, planner.nextWanted(50, -1))
        settle(planner, 50, -1)
        for (chunk in planner.window(50, -1)) assertTrue(planner.isCached(chunk))
        for (cursor in 49 downTo 0) {
            settle(planner, cursor, -1)
            assertTrue(planner.isCached(cursor))
            assertEquals(16, planner.cachedCount)
        }
    }

    @Test fun `a seek far away replaces the whole window without exceeding the budget`() {
        val planner = CacheWindowPlanner(chunkCount = 1000, slotCount = 32)
        settle(planner, 100, 1)
        assertEquals(32, settle(planner, 900, 1))
        assertEquals(32, planner.cachedCount)
        for (chunk in planner.window(900, 1)) assertTrue(planner.isCached(chunk))
    }

    @Test fun `the victim is never the incoming chunk and never inside the window while one is outside`() {
        val planner = CacheWindowPlanner(chunkCount = 100, slotCount = 8)
        settle(planner, 20, 1)
        val window = planner.window(60, 1)
        repeat(8) {
            val wanted = planner.nextWanted(60, 1)
            val victim = planner.victim(60, 1, wanted)
            assertTrue(victim >= 0 && victim != wanted && victim !in window)
            planner.markEvicted(victim); planner.markCached(wanted)
        }
        assertEquals(-1, planner.nextWanted(60, 1))
    }

    @Test fun `trimming to the real end of the track drops chunks that do not exist`() {
        val planner = CacheWindowPlanner(chunkCount = 12, slotCount = 16)
        settle(planner, 0, 1)
        planner.trim(9)
        assertEquals(9, planner.chunkCount)
        assertEquals(9, planner.cachedCount)
        assertFalse(planner.isCached(10))
        assertEquals(-1, planner.nextWanted(8, 1))
        assertEquals(0..8, planner.window(20, 1))
    }

    @Test fun `a cursor outside the track is clamped instead of planned for`() {
        val planner = CacheWindowPlanner(chunkCount = 40, slotCount = 8)
        assertEquals(0, planner.nextWanted(-5, 1))
        assertEquals(39, planner.nextWanted(400, -1))
    }
}
