/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-692 (baseline 1075): scanlines fall on whole device pixels at one period, and their strength stays bounded. */
class Scanlines1075Test {
    @Test fun everyScanlineIsOneWholeDevicePixelAtTheSamePeriod() {
        val rows = scanlineRows(1080).toList()
        assertEquals(360, rows.size)
        assertEquals(0, rows.first())
        assertTrue("one period between every two lines", rows.zipWithNext().all { (a, b) -> b - a == SCANLINE_PERIOD_PX })
        assertEquals(listOf(0, 3, 6), scanlineRows(9).toList())
        assertTrue(scanlineRows(0).toList().isEmpty())
        assertTrue(scanlineRows(-5).toList().isEmpty())
    }

    @Test fun theStrengthDrawnStaysWithinTheReadableBound() {
        assertEquals(0f, scanlineStrength(0f))
        assertEquals(0.28f, scanlineStrength(0.28f))
        assertEquals(0.4f, scanlineStrength(0.9f))
        assertEquals(0f, scanlineStrength(-1f))
        assertEquals(0f, scanlineStrength(Float.NaN))
    }
}
