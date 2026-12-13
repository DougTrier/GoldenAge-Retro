/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanServiceStartsTest {
    @Test fun finishingBeforePromotionStillWaitsForForegroundAndStopsOnlyOnce() {
        val starts = ScanServiceStarts()
        val stopped = mutableListOf<Int>()
        fun finish() = starts.stopIfIdle(running = false) { stopped += it; true }
        assertFalse(finish())
        starts.promoted(4, "short")
        assertTrue(finish())
        assertFalse(finish())
        assertFalse(starts.stopAction(5))
        assertEquals(listOf(4), stopped)
    }

    @Test fun queuedIdleCallbackCannotStopANewerScanOrAnUndeliveredStart() {
        val starts = ScanServiceStarts()
        starts.promoted(10, "old")
        assertFalse(starts.stopIfIdle(running = true) { error("The next scan already owns the session") })
        val attempted = mutableListOf<Int>()
        // Android already accepted start 11 on another thread. Its command has yet to arrive on Main.
        fun finish() = starts.stopIfIdle(running = false) { attempted += it; it == 11 }
        assertFalse(finish())
        starts.promoted(11, "new")
        assertFalse(starts.stopIfIdle(running = true) { error("Delivered start must keep running") })
        assertTrue(finish())
        assertEquals(listOf(10, 11), attempted)
    }

    @Test fun oldProgressAndStopActionsAreRejectedButTheNewCommandIdStillOwnsShutdown() {
        val starts = ScanServiceStarts()
        starts.promoted(1, "old")
        assertTrue(starts.current("old", "old"))
        assertFalse(starts.current("old", null))
        assertFalse(starts.current("old", "new"))
        starts.promoted(2, "new")
        assertTrue(starts.stopAction(3))
        assertFalse(starts.current("old", "new"))
        assertTrue(starts.current("new", "new"))
        assertTrue(starts.stopIfIdle(running = false) { it == 3 })
        assertFalse(starts.current("new", "new"))
    }
}
