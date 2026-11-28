/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-658 (baseline 1059): the Apps page keeps its actions on one scrolling line in a short window, so the apps keep the
 * height. Window heights are real ones: a 1080 x 1920 phone at 420 dpi turned sideways is about 411 dp tall (emulator,
 * where the wrapped actions left the grid a sliver); the Thor's top screen sideways about 469 dp.
 */
class AppsShortWindowTest {
    @Test fun aPhoneTurnedSidewaysKeepsTheActionsOnOneLine() {
        assertTrue(oneLineActions(411f))
        assertTrue(oneLineActions(469f))
    }

    @Test fun tallWindowsStillWrapTheActions() {
        assertFalse(oneLineActions(914f)) // the same phone upright
        assertFalse(oneLineActions(540f)) // a 1080-pixel-high screen at 320 dpi
    }
}
