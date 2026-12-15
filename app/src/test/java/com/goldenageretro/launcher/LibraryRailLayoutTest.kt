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
        // Dense 480dpi 16:9 handheld (~582dp when collapsed): cleanly shows 3 full cards across.
        assertEquals(3, libraryListCardColumns(narrow = false, availableWidthDp = 582f, railCollapsed = true))
    }

    @Test fun compactFourByThreeAvoidsCrampedThreeColumnCards() {
        assertEquals(2, libraryListCardColumns(narrow = false, availableWidthDp = 500f, railCollapsed = true))
        assertEquals(2, libraryListCardColumns(narrow = false, availableWidthDp = 559f, railCollapsed = true))
    }

    @Test fun ultraWideTabletUsesThreeCardsEvenWithRailExpanded() {
        assertEquals(3, libraryListCardColumns(narrow = false, availableWidthDp = 760f, railCollapsed = false))
    }
}
