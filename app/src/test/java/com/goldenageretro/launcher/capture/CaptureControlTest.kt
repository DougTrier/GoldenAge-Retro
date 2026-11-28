/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-537 (baseline 616): the lower-screen control can never be moved out of reach. */
class CaptureControlTest {
    @Test fun anyNumberOfMovesStaysInsideTheScreen() {
        var x = CaptureControl.DEFAULT_X
        var y = CaptureControl.DEFAULT_Y
        repeat(100) { x = CaptureControl.clamp(x, CaptureControl.STEP); y = CaptureControl.clamp(y, CaptureControl.STEP) }
        assertEquals(1f, x)
        assertEquals(1f, y)
        repeat(100) { x = CaptureControl.clamp(x, -CaptureControl.STEP) }
        assertEquals(0f, x)
        // A touch drag far past the edge lands on the edge, never beyond it.
        assertEquals(0f, CaptureControl.clamp(0.4f, -7.5f))
        assertEquals(1f, CaptureControl.clamp(0.4f, 12f))
    }

    @Test fun eachModeHasItsOwnKeptName() {
        assertEquals(ControlMode.entries.size, ControlMode.entries.map { it.key }.toSet().size)
        assertTrue("the start is in reach from its corner", CaptureControl.DEFAULT_X in 0f..1f && CaptureControl.DEFAULT_Y in 0f..1f)
    }
}
