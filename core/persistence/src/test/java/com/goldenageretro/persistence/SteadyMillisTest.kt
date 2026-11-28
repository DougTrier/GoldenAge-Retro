/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The clock Undo history is stamped and aged on, under a wall clock set back and forward (IMPLEMENTATION-BASELINE-530;
 * INV-322). Both clocks are virtual, so every jump is exact (INV-265).
 */
class SteadyMillisTest {
    private var wall = 1_800_000_000_000L
    private var elapsed = 5_000L
    private val clock = SteadyMillis({ wall }, { elapsed })
    private val day = 86_400_000L

    @Test fun aClockSetForwardNeverAgesUndoEarly() {
        val stamped = clock.now()
        wall += 365 * day
        elapsed += 1_000
        val later = clock.now()
        assertEquals("set forward a year: one second passed, not a year", stamped + 1_000, later)
        assertTrue("so an entry made then is nowhere near the fourteen-day limit", later - stamped < UndoJournal.MAX_AGE)
    }

    @Test fun aClockSetBackNeverStampsHistoryInThePastAndAgingGoesOn() {
        val stamped = clock.now()
        wall -= 365 * day
        elapsed += UndoJournal.MAX_AGE
        assertEquals("set back a year: fourteen days still pass", stamped + UndoJournal.MAX_AGE, clock.now())
    }

    @Test fun itIsNeverBelowTheNewestEntryAlreadyKept() {
        val kept = clock.now() + day // an entry stamped when the clock read a day ahead
        assertEquals("never undercut", kept, clock.now(kept))
        elapsed += 2 * day
        assertEquals("and the floor no longer matters once time has passed it", clock.now(), clock.now(kept))
        assertTrue(clock.now(kept) > kept)
    }

    @Test fun theFirstUseTakesTheWallClock() {
        wall -= day
        val fresh = SteadyMillis({ wall }, { elapsed })
        assertEquals(wall, fresh.now())
    }
}
