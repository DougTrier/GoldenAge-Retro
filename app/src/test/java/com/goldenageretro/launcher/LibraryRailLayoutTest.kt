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
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRailLayoutTest {

    @Test fun portraitNarrowAlwaysUsesSingleColumn() {
        assertEquals(1, libraryListCardColumns(narrow = true, availableWidthDp = 412f, railCollapsed = false))
        assertEquals(1, libraryListCardColumns(narrow = true, availableWidthDp = 412f, railCollapsed = true))
        assertEquals(1, libraryListCardColumns(narrow = true, availableWidthDp = 640f, railCollapsed = true))
    }

    @Test fun landscapeHandheldExpandsFromTwoToThreeCardsWhenRailCollapsed() {
        // Typical 16:9 handheld (AYN Thor / Retroid Pocket Flip 2): ~440dp with rail open, ~640dp when collapsed.
        assertEquals(2, libraryListCardColumns(narrow = false, availableWidthDp = 440f, railCollapsed = false))
        assertEquals(3, libraryListCardColumns(narrow = false, availableWidthDp = 640f, railCollapsed = true))
        // Dense 480dpi 16:9 handheld (~578dp when 38dp collapsed handle is docked): cleanly shows 3 full cards across.
        assertEquals(3, libraryListCardColumns(narrow = false, availableWidthDp = 578f, railCollapsed = true))
    }

    @Test fun compactThreeColumnFooterFitsSingleRowAtThresholdAnd480dpiHandhelds() {
        val gapDp = 12f
        val frameHorizontalPaddingDp = 16f
        val innerAtMinThreshold = (560f - gapDp * 2f) / 3f - frameHorizontalPaddingDp
        val innerAt480dpi = (578f - gapDp * 2f) / 3f - frameHorizontalPaddingDp
        assertTrue(
            "Polished sprite buttons must fit single row at 560dp threshold ($innerAtMinThreshold dp)",
            compactCardFooterRequiredWidthDp(useSprites = true) <= innerAtMinThreshold,
        )
        assertTrue(
            "Classic text buttons must fit single row at 560dp threshold ($innerAtMinThreshold dp)",
            compactCardFooterRequiredWidthDp(useSprites = false) <= innerAtMinThreshold,
        )
        assertTrue(
            "Polished sprite buttons must fit single row on 480dpi handheld ($innerAt480dpi dp)",
            compactCardFooterRequiredWidthDp(useSprites = true) <= innerAt480dpi,
        )
    }

    @Test fun compactFourByThreeAvoidsCrampedThreeColumnCards() {
        assertEquals(2, libraryListCardColumns(narrow = false, availableWidthDp = 500f, railCollapsed = true))
        assertEquals(2, libraryListCardColumns(narrow = false, availableWidthDp = 559f, railCollapsed = true))
    }

    @Test fun ultraWideTabletUsesThreeCardsEvenWithRailExpanded() {
        assertEquals(3, libraryListCardColumns(narrow = false, availableWidthDp = 760f, railCollapsed = false))
    }
}
