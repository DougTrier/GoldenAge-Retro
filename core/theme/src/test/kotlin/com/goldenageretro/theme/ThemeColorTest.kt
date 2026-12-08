/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [ThemeColor] hex parsing, HSV conversion, WCAG contrast, and readability adjustments. */
class ThemeColorTest {
    @Test fun hexAndParseRoundTripOpaqueColorsAndRejectMalformedStrings() {
        assertEquals("#00FF80", ThemeColor.hex(0xFF00FF80L))
        assertEquals(0xFF00FF80L, ThemeColor.parse("#00ff80"))
        assertEquals(0xFFABCDEF, ThemeColor.parse("#ABCDEF"))
        assertNull(ThemeColor.parse("00FF80"))
        assertNull(ThemeColor.parse("#12345G"))
        assertNull(ThemeColor.parse("#12345678"))
    }

    @Test fun hsvRoundTripsAcrossAllSixHueSectorsAndAchromaticGrays() {
        val samples = listOf(
            0xFFFF0000L, 0xFFFFFF00L, 0xFF00FF00L, 0xFF00FFFFL, 0xFF0000FFL, 0xFFFF00FFL,
            0xFF000000L, 0xFF808080L, 0xFFFFFFFFL, 0xFF3A7BD5L,
        )
        for (color in samples) {
            val hsv = ThemeColor.toHsv(color)
            val roundTrip = ThemeColor.fromHsv(hsv[0], hsv[1], hsv[2])
            assertEquals("HSV round-trip for ${ThemeColor.hex(color)}", color, roundTrip)
        }
        // Negative and >360 hues wrap cleanly.
        assertEquals(ThemeColor.fromHsv(30f, 1f, 1f), ThemeColor.fromHsv(390f, 1f, 1f))
        assertEquals(ThemeColor.fromHsv(300f, 1f, 1f), ThemeColor.fromHsv(-60f, 1f, 1f))
    }

    @Test fun contrastAndReadableSatisfyWcagThresholds() {
        assertEquals(21.0, ThemeColor.contrast(0xFFFFFFFFL, 0xFF000000L), 0.05)
        assertEquals(1.0, ThemeColor.contrast(0xFF336699L, 0xFF336699L), 0.001)

        // Already-readable color stays unchanged.
        assertEquals(0xFFFFFFFFL, ThemeColor.readable(0xFFFFFFFFL, 0xFF000000L, 4.5))

        // Low-contrast gray on dark navy adjusts to reach >= 4.5 contrast.
        val darkBg = 0xFF101828L
        val adjusted = ThemeColor.readable(0xFF283040L, darkBg, 4.5)
        assertTrue(ThemeColor.contrast(adjusted, darkBg) >= 4.5)

        // readableOnAll satisfies contrast against multiple backgrounds when reachable.
        val multi = ThemeColor.readableOnAll(0xFF444444L, listOf(0xFF0A0A0AL, 0xFF1A1A2EL), 4.5)
        assertTrue(ThemeColor.contrast(multi, 0xFF0A0A0AL) >= 4.5)
        assertTrue(ThemeColor.contrast(multi, 0xFF1A1A2EL) >= 4.5)

        // Impossible target (white + black simultaneously at 10:1) picks best extreme (black or white).
        val extreme = ThemeColor.readableOnAll(0xFF808080L, listOf(0xFF000000L, 0xFFFFFFFFL), 10.0)
        assertTrue(extreme == 0xFFFFFFFFL || extreme == 0xFF000000L)
    }
}
